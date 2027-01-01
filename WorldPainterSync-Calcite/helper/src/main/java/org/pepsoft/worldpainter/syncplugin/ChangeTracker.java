package org.pepsoft.worldpainter.syncplugin;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Keeps track of what has changed in the worlds that are used in WorldPainter, from what the server reports about every
 * block that is changed.
 */
final class ChangeTracker extends ChangeLog implements Link.Listener {
    /**
     * @param file        Where to remember it.
     * @param levelFolder The folder with the files of all worlds.
     */
    ChangeTracker(Link link, Path file, Path levelFolder, Logger logger) {
        super(file, logger);
        this.link = link;
        this.levelFolder = levelFolder;
        this.logger = logger;
        executor.scheduleWithFixedDelay(this::save, SAVE_INTERVAL, SAVE_INTERVAL, TimeUnit.SECONDS);
    }

    /**
     * Start keeping track of a world, if that isn't already happening.
     */
    void track(String name, Link.World world) throws IOException {
        getTracked(name);
        link.watch(world.id());
    }

    /**
     * Make sure that everything that is known to have changed in some chunks is in the files of the world.
     */
    void save(String name, List<int[]> chunks) throws IOException, SyncException, InterruptedException {
        final TrackedWorld tracked = worlds.get(name);
        long changed = (tracked != null) ? 0 : Long.MAX_VALUE;
        if (tracked != null) {
            final Set<Long> regions = new HashSet<>();
            for (int[] chunk: chunks) {
                for (Map<Long, Change> changes: List.of(tracked.changes, tracked.touched)) {
                    final Change change = changes.get(getKey(chunk[0], chunk[1]));
                    changed = Math.max(changed, (change != null) ? change.time() : 0);
                }
                regions.add(getKey(chunk[0] >> 5, chunk[1] >> 5));
            }
            for (Map.Entry<MergeKey, Change> merge: tracked.merges.entrySet()) {
                changed = Math.max(changed, regions.contains(merge.getKey().region()) ? merge.getValue().time() : 0);
            }
        }
        synchronized (saving) {
            if (changed >= lastSaved) {
                // Saving takes time in which the server does nothing else, so don't do it all the time
                Thread.sleep(Math.max(0, lastSaved + MIN_SAVE_INTERVAL - System.currentTimeMillis()));
                final long time = System.currentTimeMillis();
                link.save();
                lastSaved = time;
            }
        }
    }

    @Override
    void merged(TrackedWorld tracked, int x, int z, int count, String client) {
        super.merged(tracked, x, z, count, client);
        worlds.forEach((name, world) -> {
            if (world == tracked) {
                // It has a different height now
                executor.execute(() -> surfaces.remove(new ChunkKey(name, x, z)));
            }
        });
    }

    @Override
    public void connected() throws IOException {
        // The server has forgotten it if it was restarted
        for (Map.Entry<String, Link.World> entry: link.getWorlds().entrySet()) {
            if (worlds.containsKey(entry.getKey())) {
                link.watch(entry.getValue().id());
            }
        }
    }

    @Override
    public void changed(String world, String chunks) {
        final long time = System.currentTimeMillis();
        executor.execute(() -> {
            try {
                record(world, chunks, time);
            } catch (IOException | RuntimeException e) {
                logger.log(Level.WARNING, "Could not record what was changed in " + world, e);
            }
        });
    }

    @Override
    public void missed(String world, long count) {
        // While nobody is on the server that can only have been a merge
        if ((count > 0) && (link.getPlayers() > 0)) {
            logger.warning("So much was changed in " + world + " that the server did not remember all of it. Pull the world again in WorldPainter to be sure to have everything");
        }
    }

    void close() {
        executor.shutdown();
        try {
            executor.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        save();
    }

    /**
     * @param chunks For every chunk, separated by semicolons, its coordinates and the columns in which something was
     *               changed, with the highest level at which that was, times two. If that is odd it only counts if it was at the surface.
     */
    private void record(String id, String chunks, long time) throws IOException {
        for (Map.Entry<String, Link.World> entry: link.getWorlds().entrySet()) {
            final TrackedWorld tracked = worlds.get(entry.getKey());
            if ((! entry.getValue().id().equals(id)) || (tracked == null)) {
                continue;
            }
            for (String chunk: chunks.split(";")) {
                final String[] parts = chunk.split(",");
                final int x = Integer.parseInt(parts[0]), z = Integer.parseInt(parts[1]);
                final int[] surface = getSurface(entry.getKey(), entry.getValue(), x, z);
                int count = 0;
                boolean touched = false;
                for (int i = 2; i < parts.length; i++) {
                    final int p = parts[i].indexOf(':'), column = Integer.parseInt(parts[i].substring(0, p)), level = Integer.parseInt(parts[i].substring(p + 1));
                    if ((level >> 1) >= surface[column]) {
                        count++;
                    } else if ((level & 1) == 0) {
                        touched = true;
                    }
                }
                if (count > 0) {
                    tracked.changes.merge(getKey(x, z), new Change(time, count, 0), Change::add);
                    changed = true;
                } else if (touched) {
                    tracked.touched.put(getKey(x, z), new Change(time, 0, 0));
                    changed = true;
                }
            }
        }
    }

    /**
     * Get the level of the highest block of each column of a chunk, as it was when it was saved.
     */
    private int[] getSurface(String name, Link.World world, int x, int z) throws IOException {
        final ChunkKey key = new ChunkKey(name, x, z);
        int[] surface = surfaces.get(key);
        if (surface == null) {
            final int p = world.id().indexOf(':');
            final Map<String, Object> contents = new ChunkFiles(levelFolder.resolve("dimensions").resolve(world.id().substring(0, p)).resolve(world.id().substring(p + 1)).resolve("region")).read(x, z);
            surface = new int[256];
            Arrays.fill(surface, Integer.MIN_VALUE);
            if (contents != null) {
                final ChunkData chunk = new ChunkData(contents, world.minHeight(), world.maxHeight());
                for (int i = 0; i < 256; i++) {
                    surface[i] = chunk.getSurface(i);
                }
            }
            surfaces.put(key, surface);
        }
        return surface;
    }

    private final Link link;
    private final Path levelFolder;
    private final Logger logger;
    private final Object saving = new Object();
    /** When the world was saved by this the last time. */
    private long lastSaved;
    /** Reading chunks takes too long for the thread that reads the connection. */
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(task -> {
        final Thread thread = new Thread(task, "Change Tracker");
        thread.setDaemon(true);
        return thread;
    });
    /** Only used by that thread. Those that have not been used the longest are dropped. */
    private final Map<ChunkKey, int[]> surfaces = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<ChunkKey, int[]> eldest) {
            return size() > 4096;
        }
    };

    /** In seconds. */
    private static final int SAVE_INTERVAL = 60;
    /** In milliseconds. */
    private static final long MIN_SAVE_INTERVAL = 5000;

    private record ChunkKey(String world, int x, int z) {}
}
