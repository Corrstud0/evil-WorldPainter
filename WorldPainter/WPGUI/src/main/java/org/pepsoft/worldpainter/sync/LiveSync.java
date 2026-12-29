package org.pepsoft.worldpainter.sync;

import org.pepsoft.util.ProgressReceiver;
import org.pepsoft.util.ProgressReceiver.OperationCancelled;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.sync.SyncClient.ChangedChunks;
import org.pepsoft.worldpainter.sync.SyncClient.SyncException;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.List;
import java.util.*;
import java.util.function.BooleanSupplier;

import static org.pepsoft.worldpainter.Dimension.Anchor.NORMAL_DETAIL;

/**
 * Keeps a world that was pulled from a server up to date with what changes there, except for what has been edited here.
 *
 * <p>Only the tiles on which something has changed are downloaded, a few at a time, with a pause in between, so that a very
 * large change doesn't make the server or this program slow. Nothing is ever changed on the server.
 */
final class LiveSync {
    /**
     * @param cancelled Whether to stop as soon as possible. May be invoked on any thread.
     */
    LiveSync(World2 world, Listener listener, BooleanSupplier cancelled) {
        this.world = world;
        this.listener = listener;
        this.cancelled = cancelled;
    }

    /**
     * Whether a world knows what is on the server, without which it is not possible to tell what has been edited here.
     */
    static boolean isSupported(World2 world) {
        return (world.getDimension(NORMAL_DETAIL) != null) && (ExistingMap.get(world) != null) && world.getAttribute(SyncClient.ATTRIBUTE_ORIGIN).isPresent();
    }

    /**
     * Get everything that has changed since the last time. May not be invoked on the event dispatch thread.
     */
    void update(SyncClient client) throws SyncException, IOException, OperationCancelled, InterruptedException {
        final Map<String, String> origin = world.getAttribute(SyncClient.ATTRIBUTE_ORIGIN).orElse(null);
        if (origin == null) {
            return;
        }
        waitingTime = 0;
        final MapArea area = SyncClient.getPulledArea(world);
        if (time == null) {
            time = origin.get("time");
        }
        boolean more = true;
        while (more) {
            final ChangedChunks changes = client.getChangedChunks(origin, time);
            if (changes.replaced) {
                throw new SyncException(origin.get("world") + " on the server has been replaced from another copy of WorldPainter.\nPull it again to continue.");
            } else if (! changes.tracked) {
                throw new SyncException("The server no longer knows what has changed in " + origin.get("world") + ".\nPull it again to continue.");
            }
            final Set<Point> tiles = getTiles(changes);
            final int total = tiles.size();
            while (! tiles.isEmpty()) {
                listener.updating(total - tiles.size(), total);
                final Set<Point> batch = getBatch(tiles);
                updateTiles(client, origin.get("world"), area, batch);
                tiles.removeAll(batch);
                if (! tiles.isEmpty()) {
                    Thread.sleep(PAUSE);
                }
            }
            time = changes.time;
            more = changes.more;
            if (total > 0) {
                // Only if there was something, because it means that the world has to be saved
                applyWhenPossible(() -> {
                    final HashMap<String, String> newOrigin = new HashMap<>(origin);
                    newOrigin.put("time", time);
                    world.setAttribute(SyncClient.ATTRIBUTE_ORIGIN, newOrigin);
                });
            }
        }
    }

    /**
     * Get how long the last update has had to wait for the user, in nanoseconds.
     */
    long getWaitingTime() {
        return waitingTime;
    }

    /**
     * Get the tiles on which something has changed, those that changed first at the front.
     */
    private Set<Point> getTiles(ChangedChunks changes) {
        final Dimension dimension = world.getDimension(NORMAL_DETAIL);
        final ExistingMap existingMap = ExistingMap.get(world);
        final Set<Point> tiles = new LinkedHashSet<>();
        for (Point coords: changes.chunks) {
            tiles.add(new Point(coords.x >> 3, coords.y >> 3));
            chunks.remove(coords);
        }
        for (Point coords: changes.tiles) {
            tiles.add(coords);
            for (int i = 0; i < 64; i++) {
                chunks.remove(new Point((coords.x << 3) | (i & 7), (coords.y << 3) | (i >> 3)));
            }
        }
        // Tiles that the user has removed stay that way
        tiles.removeIf(coords -> (! dimension.isTilePresent(coords.x, coords.y)) && (existingMap.getLandscape(coords.x, coords.y) != null));
        return tiles;
    }

    /**
     * Get the first tile, and those that are so close that much of the same is needed for them.
     */
    private static Set<Point> getBatch(Set<Point> tiles) {
        final Set<Point> batch = new HashSet<>();
        Point first = null;
        for (Point coords: tiles) {
            if (first == null) {
                first = coords;
            }
            if ((Math.abs(coords.x - first.x) <= 1) && (Math.abs(coords.y - first.y) <= 1)) {
                batch.add(coords);
                if (batch.size() == MAX_TILES) {
                    break;
                }
            }
        }
        return batch;
    }

    private void updateTiles(SyncClient client, String serverWorld, MapArea area, Set<Point> tiles) throws SyncException, IOException, OperationCancelled, InterruptedException {
        // What is around the tiles is only needed to recognise what stands on the edge, so it doesn't have to be as recent
        final long now = System.currentTimeMillis();
        // The server may not have noticed yet that more has changed on the tiles themselves
        chunks.entrySet().removeIf(entry -> (entry.getValue().time < now - MAX_AGE) || tiles.contains(new Point(entry.getKey().x >> 3, entry.getKey().y >> 3)));
        final Set<Point> needed = new HashSet<>(), missing = new HashSet<>();
        for (Point coords: tiles) {
            for (int x = (coords.x << 3) - ExistingMap.SCAN_MARGIN; x < (coords.x << 3) + 8 + ExistingMap.SCAN_MARGIN; x++) {
                for (int z = (coords.y << 3) - ExistingMap.SCAN_MARGIN; z < (coords.y << 3) + 8 + ExistingMap.SCAN_MARGIN; z++) {
                    if ((area == null) || area.contains(x, z)) {
                        needed.add(new Point(x, z));
                    }
                }
            }
        }
        for (Point coords: needed) {
            if (! chunks.containsKey(coords)) {
                missing.add(coords);
            }
        }
        final List<Point> list = new ArrayList<>(missing);
        list.sort(Comparator.<Point>comparingInt(coords -> coords.y).thenComparingInt(coords -> coords.x));
        final Map<Point, byte[]> contents = new HashMap<>();
        for (int i = 0; i < list.size(); i += SyncClient.MAX_CHUNKS) {
            final List<Point> part = list.subList(i, Math.min(i + SyncClient.MAX_CHUNKS, list.size()));
            info = client.downloadChunks(serverWorld, part, contents, progressReceiver);
        }
        final Dimension dimension = world.getDimension(NORMAL_DETAIL);
        if ((info == null) || (SyncClient.getInt(info, "minHeight") != dimension.getMinHeight()) || (SyncClient.getInt(info, "maxHeight") != dimension.getMaxHeight())) {
            throw new SyncException("This world does not have the same height as " + serverWorld + " on the server any more.\nPull it again to continue.");
        }
        for (Point coords: list) {
            // Including those that do not exist
            chunks.put(coords, new CachedChunk(now, contents.get(coords)));
        }
        for (Point coords: needed) {
            contents.put(coords, chunks.get(coords).contents);
        }
        contents.values().removeIf(Objects::isNull);
        long size = chunks.values().stream().mapToLong(CachedChunk::getSize).sum();
        for (Iterator<CachedChunk> i = chunks.values().iterator(); i.hasNext() && (size > MAX_CACHE_SIZE); ) {
            size -= i.next().getSize();
            i.remove();
        }
        if (contents.isEmpty()) {
            return;
        }

        final ExistingMap existingMap = ExistingMap.get(world);
        final ExistingMap.LiveChanges changes = SyncClient.compare(world, existingMap, serverWorld, info, contents, tiles, progressReceiver);
        applyWhenPossible(() -> {
            if (! existingMap.isCurrent(world)) {
                // It was exchanged with the server in the meantime
                throw new IllegalStateException("The world has been changed");
            }
            changes.apply(world);
            listener.updated(tiles);
        });
    }

    /**
     * Do something on the event dispatch thread, but not in the middle of something else, like filling the map.
     */
    private void applyWhenPossible(Runnable task) throws OperationCancelled, InterruptedException {
        final long start = System.nanoTime();
        final boolean[] done = {false};
        while (true) {
            try {
                SwingUtilities.invokeAndWait(() -> {
                    if ((! cancelled.getAsBoolean()) && (! isBusy())) {
                        task.run();
                        done[0] = true;
                    }
                });
            } catch (InvocationTargetException e) {
                throw new RuntimeException("Could not process what has changed on the server", e.getCause());
            }
            if (done[0]) {
                waitingTime += System.nanoTime() - start;
                return;
            }
            progressReceiver.checkForCancellation();
            Thread.sleep(PAUSE);
        }
    }

    private boolean isBusy() {
        if (world.getDimension(NORMAL_DETAIL).isEventsInhibited()) {
            return true;
        }
        for (Window window: Window.getWindows()) {
            if ((window instanceof Dialog) && window.isVisible() && ((Dialog) window).isModal()) {
                return true;
            }
        }
        return false;
    }

    private final World2 world;
    private final Listener listener;
    private final BooleanSupplier cancelled;
    /** What was downloaded recently, in the order in which that happened. */
    private final Map<Point, CachedChunk> chunks = new LinkedHashMap<>();
    private Properties info;
    private long waitingTime;
    /** Until when all changes have been processed, according to the clock of the server. */
    private String time;
    private final ProgressReceiver progressReceiver = new ProgressReceiver() {
        @Override
        public void setProgress(float progress) throws OperationCancelled {
            checkForCancellation();
        }

        @Override
        public void exceptionThrown(Throwable exception) {
            throw new RuntimeException(exception);
        }

        @Override
        public void done() {
            // Do nothing
        }

        @Override
        public void setMessage(String message) throws OperationCancelled {
            checkForCancellation();
        }

        @Override
        public void checkForCancellation() throws OperationCancelled {
            if (cancelled.getAsBoolean()) {
                throw new OperationCancelled("No longer needed");
            }
        }

        @Override
        public void reset() {
            // Do nothing
        }

        @Override
        public void subProgressStarted(org.pepsoft.util.SubProgressReceiver subProgressReceiver) {
            // Do nothing
        }
    };

    /** How many tiles to update at the same time. */
    private static final int MAX_TILES = 4;
    /** In milliseconds. */
    private static final int PAUSE = 300, MAX_AGE = 600_000;
    private static final long MAX_CACHE_SIZE = Math.min(Runtime.getRuntime().maxMemory() / 64, 100_000_000L);

    private static final class CachedChunk {
        CachedChunk(long time, byte[] contents) {
            this.time = time;
            this.contents = contents;
        }

        int getSize() {
            return (contents != null) ? contents.length : 0;
        }

        final long time;
        /** The compressed contents, or {@code null} if the chunk does not exist. */
        final byte[] contents;
    }

    interface Listener {
        /** May be invoked on any thread. */
        void updating(int done, int total);

        /** Will be invoked on the event dispatch thread. */
        void updated(Set<Point> tiles);
    }
}
