package org.pepsoft.worldpainter.syncplugin;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.HeightMap;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Keeps track of how much the surface of the worlds that are used in WorldPainter has changed, so that WorldPainter can
 * warn that its copy is out of date.
 *
 * <p>This does not depend on events, because plugins and mods with which a lot is changed at the same time usually don't
 * cause any. Instead, it looks at the height and the top block of every column of the loaded chunks, a few chunks per
 * tick, which takes a very small amount of time and memory. Changes under the ground are not noticed, but WorldPainter
 * does not show those either.
 */
final class ChangeTracker implements Listener {
    ChangeTracker(SyncPlugin plugin) {
        this.plugin = plugin;
        file = plugin.getDataFolder().toPath().resolve("changes.dat");
        load();
    }

    /**
     * Start keeping track of a world, or if that is already happening, make sure that everything that has been changed
     * until now has been noticed. Has to be invoked on the main thread.
     */
    void track(World world) {
        TrackedWorld tracked = worlds.get(world.getName());
        if (tracked == null) {
            tracked = new TrackedWorld();
            worlds.put(world.getName(), tracked);
            changed = true;
        }
        for (Chunk chunk: world.getLoadedChunks()) {
            check(world, tracked, getKey(chunk.getX(), chunk.getZ()));
        }
    }

    /**
     * Record that WorldPainter is about to change a chunk. Has to be invoked on the main thread.
     */
    void beforeMerge(World world, int x, int z) {
        final TrackedWorld tracked = worlds.get(world.getName());
        if (tracked != null) {
            check(world, tracked, getKey(x, z));
        }
    }

    /**
     * Record that WorldPainter has changed a chunk. That does not count as a change for the copy of the world from which
     * the changes came, but it does for others. Has to be invoked on the main thread.
     *
     * @param client Identifies the copy of the world.
     */
    void afterMerge(World world, int x, int z, String client) {
        final TrackedWorld tracked = worlds.get(world.getName());
        if (tracked != null) {
            final long key = getKey(x, z);
            final short[] surface = getSurface(world, x, z), previous = tracked.surfaces.put(key, surface);
            final int count = (previous != null) ? countDifferences(previous, surface) : 256;
            if (count > 0) {
                tracked.merges.merge(getKey(x >> 5, z >> 5), new Change(System.currentTimeMillis(), count, client), (change, next) -> new Change(next.time, change.count + next.count, next.client));
                changed = true;
            }
        }
    }

    /**
     * Record that WorldPainter has replaced a world.
     */
    void replaced(String world, String client, Area area) {
        final TrackedWorld tracked = worlds.computeIfAbsent(world, key -> new TrackedWorld());
        if (area == null) {
            tracked.changes.clear();
            tracked.merges.clear();
        } else {
            tracked.changes.keySet().removeIf(key -> area.contains(getX(key), getZ(key)));
            tracked.merges.keySet().removeIf(key -> area.containsRegion(getX(key), getZ(key)));
        }
        tracked.replaced = new Change(System.currentTimeMillis(), 0, client);
        changed = true;
    }

    /**
     * Describe how much has changed. May be invoked on any thread.
     *
     * @param since  The time at which WorldPainter got its copy.
     * @param client Identifies the copy.
     * @param area   The part of the world of which it is a copy, or {@code null} if it is all of it.
     */
    void describe(String world, long since, String client, Area area, Properties response) {
        final TrackedWorld tracked = worlds.get(world);
        int chunks = 0, columns = 0;
        if (tracked != null) {
            for (Map.Entry<Long, Change> entry: tracked.changes.entrySet()) {
                if ((entry.getValue().time > since) && ((area == null) || area.contains(getX(entry.getKey()), getZ(entry.getKey())))) {
                    chunks++;
                    columns += entry.getValue().count;
                }
            }
            for (Map.Entry<Long, Change> entry: tracked.merges.entrySet()) {
                final Change merge = entry.getValue();
                if ((merge.time > since) && (! merge.client.equals(client)) && ((area == null) || area.intersectsRegion(getX(entry.getKey()), getZ(entry.getKey())))) {
                    chunks += (merge.count + 255) / 256;
                    columns += merge.count;
                }
            }
            final Change replaced = tracked.replaced;
            if ((replaced != null) && (replaced.time > since) && (! replaced.client.equals(client))) {
                response.setProperty("replaced", "true");
            }
        }
        response.setProperty("tracked", Boolean.toString(tracked != null));
        response.setProperty("changedChunks", Integer.toString(chunks));
        response.setProperty("changedColumns", Integer.toString(columns));
    }

    /**
     * Check a few chunks. Has to be invoked every tick.
     */
    void tick() {
        final long end = System.nanoTime() + TIME_PER_TICK;
        for (World world: Bukkit.getWorlds()) {
            final TrackedWorld tracked = worlds.get(world.getName());
            if (tracked == null) {
                continue;
            }
            // First the chunks that have just been loaded, before anything can be changed in them
            Long key;
            while ((System.nanoTime() < end) && ((key = tracked.loaded.poll()) != null)) {
                check(world, tracked, key);
            }
            for (int i = 0; (i < CHUNKS_PER_TICK) && (System.nanoTime() < end); i++) {
                if (! tracked.queue.hasNext()) {
                    tracked.queue = Arrays.stream(world.getLoadedChunks()).map(chunk -> getKey(chunk.getX(), chunk.getZ())).iterator();
                    if (! tracked.queue.hasNext()) {
                        break;
                    }
                }
                check(world, tracked, tracked.queue.next());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        final TrackedWorld tracked = worlds.get(event.getWorld().getName());
        if (tracked != null) {
            // It is not safe to look at the blocks yet
            tracked.loaded.add(getKey(event.getChunk().getX(), event.getChunk().getZ()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(WorldUnloadEvent event) {
        final TrackedWorld tracked = worlds.get(event.getWorld().getName());
        if (tracked != null) {
            // It may come back as something completely different
            tracked.surfaces.clear();
            tracked.loaded.clear();
            tracked.queue = Collections.emptyIterator();
        }
    }

    private void check(World world, TrackedWorld tracked, long key) {
        final int x = getX(key), z = getZ(key);
        if (! world.isChunkLoaded(x, z)) {
            return;
        }
        final short[] surface = getSurface(world, x, z), previous = tracked.surfaces.put(key, surface);
        if ((previous == null) || Arrays.equals(previous, surface)) {
            return;
        }
        final int count = countDifferences(previous, surface);
        if (count > 0) {
            tracked.changes.merge(key, new Change(System.currentTimeMillis(), count, ""), Change::add);
            changed = true;
        }
    }

    /**
     * Get the height and the kind of block of the surface of each column of a chunk.
     */
    private short[] getSurface(World world, int x, int z) {
        final short[] surface = new short[512];
        for (int column = 0; column < 256; column++) {
            final int blockX = (x << 4) | (column & 0xf), blockZ = (z << 4) | (column >> 4), height = world.getHighestBlockYAt(blockX, blockZ, HeightMap.MOTION_BLOCKING_NO_LEAVES);
            surface[column] = (short) height;
            surface[column + 256] = (height >= world.getMinHeight()) ? getKind(world.getType(blockX, height, blockZ)) : 0;
        }
        return surface;
    }

    /**
     * Get a number for a kind of block, which is the same for blocks that change into each other by themselves.
     */
    private static short getKind(Material material) {
        return KINDS.computeIfAbsent(material, key -> {
            if (Tag.DIRT.isTagged(material) || (material == Material.DIRT_PATH) || (material == Material.FARMLAND)) {
                return (short) -1;
            } else if ((material == Material.ICE) || (material == Material.FROSTED_ICE) || (material == Material.WATER) || (material == Material.BUBBLE_COLUMN)) {
                return (short) -2;
            }
            return (short) material.ordinal();
        });
    }

    private static int countDifferences(short[] first, short[] second) {
        int count = 0;
        for (int column = 0; column < 256; column++) {
            if ((first[column] != second[column]) || (first[column + 256] != second[column + 256])) {
                count++;
            }
        }
        return count;
    }

    private static long getKey(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    private static int getX(long key) {
        return (int) (key >> 32);
    }

    private static int getZ(long key) {
        return (int) key;
    }

    /**
     * Store what has been noticed, if anything has changed. May be invoked on any thread.
     */
    synchronized void save() {
        if (! changed) {
            return;
        }
        changed = false;
        final Path temporaryFile = file.resolveSibling("changes.tmp");
        try {
            try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(temporaryFile))))) {
                out.writeInt(VERSION);
                final Map<String, TrackedWorld> copy = new HashMap<>(worlds);
                out.writeInt(copy.size());
                for (Map.Entry<String, TrackedWorld> entry: copy.entrySet()) {
                    out.writeUTF(entry.getKey());
                    final Change replaced = entry.getValue().replaced;
                    write(out, Collections.singletonMap(0L, (replaced != null) ? replaced : new Change(0, 0, "")));
                    write(out, new HashMap<>(entry.getValue().changes));
                    write(out, new HashMap<>(entry.getValue().merges));
                }
            }
            Files.move(temporaryFile, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Could not save which parts of the worlds have changed", e);
        }
    }

    private void load() {
        if (! Files.exists(file)) {
            return;
        }
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(new BufferedInputStream(Files.newInputStream(file))))) {
            if (in.readInt() != VERSION) {
                return;
            }
            final int count = in.readInt();
            for (int i = 0; i < count; i++) {
                final TrackedWorld tracked = new TrackedWorld();
                final String name = in.readUTF();
                tracked.replaced = read(in).get(0L);
                tracked.changes.putAll(read(in));
                tracked.merges.putAll(read(in));
                worlds.put(name, tracked);
            }
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Could not read which parts of the worlds have changed", e);
        }
    }

    private static void write(DataOutputStream out, Map<Long, Change> changes) throws IOException {
        out.writeInt(changes.size());
        for (Map.Entry<Long, Change> entry: changes.entrySet()) {
            out.writeLong(entry.getKey());
            out.writeLong(entry.getValue().time);
            out.writeInt(entry.getValue().count);
            out.writeUTF(entry.getValue().client);
        }
    }

    private static Map<Long, Change> read(DataInputStream in) throws IOException {
        final int count = in.readInt();
        final Map<Long, Change> changes = new HashMap<>();
        for (int i = 0; i < count; i++) {
            changes.put(in.readLong(), new Change(in.readLong(), in.readInt(), in.readUTF()));
        }
        return changes;
    }

    private final SyncPlugin plugin;
    private final Path file;
    private final Map<String, TrackedWorld> worlds = new ConcurrentHashMap<>();
    private volatile boolean changed;

    private static final int VERSION = 1;
    /** In nanoseconds. A chunk takes about 0.02 milliseconds. */
    private static final long TIME_PER_TICK = 1_000_000;
    private static final int CHUNKS_PER_TICK = 4;
    /** How many chunks to remember that may no longer be loaded, for each of which about a kilobyte is needed. */
    private static final int MAX_SURFACES = 16384;
    private static final Map<Material, Short> KINDS = new EnumMap<>(Material.class);

    private static final class TrackedWorld {
        /** By chunk, what has been changed on the server. */
        final Map<Long, Change> changes = new ConcurrentHashMap<>();
        /** By region, because there may be very many, what has been changed by WorldPainter. */
        final Map<Long, Change> merges = new ConcurrentHashMap<>();
        volatile Change replaced;
        /** By chunk, what the surface looked like the last time. Those that have not been used the longest are dropped. */
        final Map<Long, short[]> surfaces = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, short[]> eldest) {
                return size() > MAX_SURFACES;
            }
        };
        /** The chunks that have been loaded since the last tick. */
        final Queue<Long> loaded = new ArrayDeque<>();
        /** The chunks that still have to be checked in this round. */
        Iterator<Long> queue = Collections.emptyIterator();
    }

    /**
     * @param time   When something was changed the last time.
     * @param count  The number of columns that were changed.
     * @param client The copy of the world from which the change came, or an empty string if it wasn't WorldPainter.
     */
    private record Change(long time, int count, String client) {
        Change add(Change next) {
            return new Change(next.time, Math.min(count + next.count, 256), next.client);
        }
    }
}
