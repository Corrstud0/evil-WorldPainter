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

import java.util.*;

/**
 * Keeps track of how much the surface of the worlds that are used in WorldPainter has changed, so that WorldPainter can
 * warn that its copy is out of date.
 *
 * <p>This does not depend on events, because plugins and mods with which a lot is changed at the same time usually don't
 * cause any. Instead, it looks at the height and the top block of every column of the loaded chunks, a few chunks per
 * tick, which takes a very small amount of time and memory. Under the ground only what players do by hand is noticed.
 */
final class ChangeTracker extends ChangeLog implements Listener {
    ChangeTracker(SyncPlugin plugin) {
        super(plugin.getDataFolder().toPath().resolve("changes.dat"), plugin.getLogger());
    }

    /**
     * Start keeping track of a world, or if that is already happening, make sure that everything that has been changed
     * until now has been noticed. Has to be invoked on the main thread.
     */
    void track(World world) {
        final TrackedWorld tracked = getTracked(world.getName());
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
            final short[] surface = getSurface(world, x, z), previous = getSurfaces(world).surfaces.put(key, surface);
            // It may be zero, if it was only changed under water or if only the biome was changed
            final int count = (previous != null) ? countDifferences(previous, surface) : 256;
            merged(tracked, x, z, count, client);
        }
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
            final Surfaces known = getSurfaces(world);
            while ((System.nanoTime() < end) && ((key = known.loaded.poll()) != null)) {
                check(world, tracked, key);
            }
            for (int i = 0; (i < CHUNKS_PER_TICK) && (System.nanoTime() < end); i++) {
                if (! known.queue.hasNext()) {
                    known.queue = Arrays.stream(world.getLoadedChunks()).map(chunk -> getKey(chunk.getX(), chunk.getZ())).iterator();
                    if (! known.queue.hasNext()) {
                        break;
                    }
                }
                check(world, tracked, known.queue.next());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        final TrackedWorld tracked = worlds.get(event.getWorld().getName());
        if (tracked != null) {
            // It is not safe to look at the blocks yet
            getSurfaces(event.getWorld()).loaded.add(getKey(event.getChunk().getX(), event.getChunk().getZ()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(WorldUnloadEvent event) {
        // It may come back as something completely different
        surfaces.remove(event.getWorld().getName());
    }

    private Surfaces getSurfaces(World world) {
        return surfaces.computeIfAbsent(world.getName(), key -> new Surfaces());
    }

    private void check(World world, TrackedWorld tracked, long key) {
        final int x = getX(key), z = getZ(key);
        if (! world.isChunkLoaded(x, z)) {
            return;
        }
        final short[] surface = getSurface(world, x, z), previous = getSurfaces(world).surfaces.put(key, surface);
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

    /** Everything in here happens on the main thread. */
    private final Map<String, Surfaces> surfaces = new HashMap<>();

    /** In nanoseconds. A chunk takes about 0.02 milliseconds. */
    private static final long TIME_PER_TICK = 1_000_000;
    private static final int CHUNKS_PER_TICK = 4;
    /** How many chunks to remember that may no longer be loaded, for each of which about 1.5 kilobytes are needed. */
    private static final int MAX_SURFACES = 16384;
    private static final Map<Material, Short> KINDS = new EnumMap<>(Material.class);

    /**
     * What is only known while the server is running.
     */
    private static final class Surfaces {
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
}
