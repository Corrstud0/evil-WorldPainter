package org.pepsoft.worldpainter.syncplugin;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.HeightMap;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.event.world.WorldUnloadEvent;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Keeps track of how much the surface of the worlds that are used in WorldPainter has changed, so that WorldPainter can
 * warn that its copy is out of date.
 *
 * <p>This does not depend on events, because plugins and mods with which a lot is changed at the same time usually don't
 * cause any. Instead, it looks at the height and the top block of every column of the loaded chunks, a few chunks per
 * tick, which takes a very small amount of time and memory. Under the ground only what players do by hand is noticed.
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
            // It may be zero, if it was only changed under water or if only the biome was changed
            final int count = (previous != null) ? countDifferences(previous, surface) : 256;
            tracked.merges.merge(new MergeKey(getKey(x >> 5, z >> 5), client), new Change(System.currentTimeMillis(), count, 1 << (((x & 31) >> 3) | (((z & 31) >> 3) << 2))),
                    (change, next) -> new Change(next.time, change.count + next.count, change.tiles | next.tiles));
            changed = true;
        }
    }

    /**
     * Record that WorldPainter has replaced a world.
     */
    void replaced(String world, String client, Area area) {
        final TrackedWorld tracked = worlds.computeIfAbsent(world, key -> new TrackedWorld());
        if (area == null) {
            tracked.changes.clear();
            tracked.touched.clear();
            tracked.merges.clear();
        } else {
            tracked.changes.keySet().removeIf(key -> area.contains(getX(key), getZ(key)));
            tracked.touched.keySet().removeIf(key -> area.contains(getX(key), getZ(key)));
            tracked.merges.keySet().removeIf(key -> area.containsRegion(getX(key.region), getZ(key.region)));
        }
        tracked.replaced = System.currentTimeMillis();
        tracked.replacedBy = client;
        changed = true;
    }

    /**
     * Describe how much has changed. May be invoked on any thread.
     *
     * @param since  The time at which WorldPainter got its copy.
     * @param client Identifies the copy.
     * @param area   The part of the world of which it is a copy, or {@code null} if it is all of it.
     * @param list   Whether to list what has changed, too.
     */
    void describe(String world, long since, String client, Area area, boolean list, Properties response) {
        final TrackedWorld tracked = worlds.get(world);
        int chunks = 0, columns = 0;
        if (tracked != null) {
            for (Map.Entry<Long, Change> entry: tracked.changes.entrySet()) {
                if ((entry.getValue().time > since) && ((area == null) || area.contains(getX(entry.getKey()), getZ(entry.getKey())))) {
                    chunks++;
                    columns += entry.getValue().count;
                }
            }
            for (Map.Entry<MergeKey, Change> entry: tracked.merges.entrySet()) {
                final Change merge = entry.getValue();
                final long region = entry.getKey().region;
                if ((merge.time > since) && (! entry.getKey().client.equals(client)) && ((area == null) || area.intersectsRegion(getX(region), getZ(region)))) {
                    chunks += (merge.count + 255) / 256;
                    columns += merge.count;
                }
            }
            if ((tracked.replaced > since) && (! tracked.replacedBy.equals(client))) {
                response.setProperty("replaced", "true");
            }
        }
        if (list) {
            list(tracked, since, client, area, response);
        }
        response.setProperty("tracked", Boolean.toString(tracked != null));
        response.setProperty("changedChunks", Integer.toString(chunks));
        response.setProperty("changedColumns", Integer.toString(columns));
    }

    /**
     * List the chunks, and the tiles of 8x8 chunks in which WorldPainter has made changes, that have changed. If there are many, only
     * those that have not changed for the longest time are listed, and the response contains the time from which to ask for
     * the rest.
     */
    private static void list(TrackedWorld tracked, long since, String client, Area area, Properties response) {
        // Something may still be recorded with the current time
        long time = System.currentTimeMillis() - 1;
        final Map<Long, Long> chunks = new HashMap<>(), tiles = new HashMap<>();
        if (tracked != null) {
            for (Map<Long, Change> changes: List.of(tracked.changes, tracked.touched)) {
                changes.forEach((key, change) -> {
                    if ((change.time > since) && ((area == null) || area.contains(getX(key), getZ(key)))) {
                        chunks.merge(key, change.time, Math::max);
                    }
                });
            }
            tracked.merges.forEach((key, merge) -> {
                if ((merge.time > since) && (! key.client.equals(client))) {
                    for (int i = 0; i < 16; i++) {
                        final int x = (getX(key.region) << 2) | (i & 3), z = (getZ(key.region) << 2) | (i >> 2);
                        if (((merge.tiles & (1 << i)) != 0) && ((area == null) || area.intersects(x << 3, z << 3, (x << 3) | 7, (z << 3) | 7))) {
                            tiles.merge(getKey(x, z), merge.time, Math::max);
                        }
                    }
                }
            });
        }
        final long[] times = Stream.concat(chunks.values().stream(), tiles.values().stream()).mapToLong(Long::longValue).sorted().toArray();
        if (times.length > MAX_LISTED) {
            time = Math.min(time, times[MAX_LISTED - 1]);
            response.setProperty("more", "true");
        }
        final long last = time;
        response.setProperty("time", Long.toString(time));
        response.setProperty("chunks", toString(chunks, last));
        response.setProperty("tiles", toString(tiles, last));
    }

    private static String toString(Map<Long, Long> times, long last) {
        return times.entrySet().stream().filter(entry -> entry.getValue() <= last).sorted(Map.Entry.comparingByValue()).map(entry -> getX(entry.getKey()) + "." + getZ(entry.getKey())).collect(Collectors.joining("_"));
    }

    /**
     * Record that a player, or an explosion, has changed something in a chunk, which may be somewhere that is not looked at
     * otherwise.
     */
    private void touch(Block block) {
        final TrackedWorld tracked = worlds.get(block.getWorld().getName());
        if (tracked != null) {
            tracked.touched.put(getKey(block.getX() >> 4, block.getZ() >> 4), new Change(System.currentTimeMillis(), 0, 0));
            changed = true;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        touch(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        touch(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        touch(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        touch(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().forEach(this::touch);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().forEach(this::touch);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onStructureGrow(StructureGrowEvent event) {
        event.getBlocks().forEach(state -> touch(state.getBlock()));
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
            tracked.changes.merge(key, new Change(System.currentTimeMillis(), count, 0), Change::add);
        } else {
            // Only the leaves, or the ground under water
            tracked.touched.put(key, new Change(System.currentTimeMillis(), 0, 0));
        }
        changed = true;
    }

    /**
     * Get the height and the kind of block of the surface of each column of a chunk, and the height including leaves but not
     * water.
     */
    private short[] getSurface(World world, int x, int z) {
        final short[] surface = new short[768];
        for (int column = 0; column < 256; column++) {
            final int blockX = (x << 4) | (column & 0xf), blockZ = (z << 4) | (column >> 4), height = world.getHighestBlockYAt(blockX, blockZ, HeightMap.MOTION_BLOCKING_NO_LEAVES);
            surface[column] = (short) height;
            surface[column + 256] = (height >= world.getMinHeight()) ? getKind(world.getType(blockX, height, blockZ)) : 0;
            surface[column + 512] = (short) world.getHighestBlockYAt(blockX, blockZ, HeightMap.OCEAN_FLOOR);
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
                    final TrackedWorld tracked = entry.getValue();
                    out.writeLong(tracked.replaced);
                    out.writeUTF(tracked.replacedBy);
                    write(out, new HashMap<>(tracked.changes));
                    write(out, new HashMap<>(tracked.touched));
                    final Map<MergeKey, Change> merges = new HashMap<>(tracked.merges);
                    out.writeInt(merges.size());
                    for (Map.Entry<MergeKey, Change> merge: merges.entrySet()) {
                        out.writeUTF(merge.getKey().client);
                        write(out, merge.getKey().region, merge.getValue());
                    }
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
            final int version = in.readInt();
            if ((version < 1) || (version > VERSION)) {
                return;
            }
            final int count = in.readInt();
            for (int i = 0; i < count; i++) {
                final TrackedWorld tracked = new TrackedWorld();
                final String name = in.readUTF();
                if (version == 1) {
                    readVersion1(in, tracked);
                    worlds.put(name, tracked);
                    continue;
                }
                tracked.replaced = in.readLong();
                tracked.replacedBy = in.readUTF();
                read(in, tracked.changes);
                read(in, tracked.touched);
                final int mergeCount = in.readInt();
                for (int j = 0; j < mergeCount; j++) {
                    final String client = in.readUTF();
                    tracked.merges.put(new MergeKey(in.readLong(), client), new Change(in.readLong(), in.readInt(), in.readInt()));
                }
                worlds.put(name, tracked);
            }
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Could not read which parts of the worlds have changed", e);
        }
    }

    /**
     * Read what was stored by versions 1.3 of the plugin, in which there was one client per region.
     */
    private static void readVersion1(DataInputStream in, TrackedWorld tracked) throws IOException {
        for (int i = 0; i < 3; i++) {
            final int count = in.readInt();
            for (int j = 0; j < count; j++) {
                final long key = in.readLong(), time = in.readLong();
                final int columns = in.readInt();
                final String client = in.readUTF();
                if (i == 0) {
                    tracked.replaced = time;
                    tracked.replacedBy = client;
                } else if (i == 1) {
                    tracked.changes.put(key, new Change(time, columns, 0));
                } else {
                    tracked.merges.put(new MergeKey(key, client), new Change(time, columns, 0xffff));
                }
            }
        }
    }

    private static void write(DataOutputStream out, Map<Long, Change> changes) throws IOException {
        out.writeInt(changes.size());
        for (Map.Entry<Long, Change> entry: changes.entrySet()) {
            write(out, entry.getKey(), entry.getValue());
        }
    }

    private static void write(DataOutputStream out, long key, Change change) throws IOException {
        out.writeLong(key);
        out.writeLong(change.time);
        out.writeInt(change.count);
        out.writeInt(change.tiles);
    }

    private static void read(DataInputStream in, Map<Long, Change> changes) throws IOException {
        final int count = in.readInt();
        for (int i = 0; i < count; i++) {
            changes.put(in.readLong(), new Change(in.readLong(), in.readInt(), in.readInt()));
        }
    }

    private final SyncPlugin plugin;
    private final Path file;
    private final Map<String, TrackedWorld> worlds = new ConcurrentHashMap<>();
    private volatile boolean changed;

    private static final int VERSION = 2;
    /** In nanoseconds. A chunk takes about 0.02 milliseconds. */
    private static final long TIME_PER_TICK = 1_000_000;
    private static final int CHUNKS_PER_TICK = 4, MAX_LISTED = 512;
    /** How many chunks to remember that may no longer be loaded, for each of which about 1.5 kilobytes are needed. */
    private static final int MAX_SURFACES = 16384;
    private static final Map<Material, Short> KINDS = new EnumMap<>(Material.class);

    private static final class TrackedWorld {
        /** By chunk, what has been changed on the server. */
        final Map<Long, Change> changes = new ConcurrentHashMap<>();
        /** By chunk, when a player changed something, also if that was under the ground. */
        final Map<Long, Change> touched = new ConcurrentHashMap<>();
        /** By region, because there may be very many, what has been changed by WorldPainter. */
        final Map<MergeKey, Change> merges = new ConcurrentHashMap<>();
        /** When it was replaced the last time, or zero, and by which copy. */
        volatile long replaced;
        volatile String replacedBy = "";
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
     * @param client The copy of the world from which the changes came.
     */
    private record MergeKey(long region, String client) {
    }

    /**
     * @param time  When something was changed the last time.
     * @param count The number of columns of which the surface was changed.
     * @param tiles For a region, the tiles of 8x8 chunks in which something was changed, as bits.
     */
    private record Change(long time, int count, int tiles) {
        Change add(Change next) {
            return new Change(next.time, Math.min(count + next.count, 256), 0);
        }
    }
}
