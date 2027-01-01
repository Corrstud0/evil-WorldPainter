package org.pepsoft.worldpainter.sync;

import org.pepsoft.minecraft.Chunk;
import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.exporting.JavaChunkStore;

import java.awt.*;
import java.util.List;
import java.util.*;
import java.util.function.ToIntFunction;

import static org.pepsoft.worldpainter.sync.BlockKind.*;

/**
 * Finds the rooms in the ground next to the holes in which buildings stand, like a cellar at the bottom of a shaft. Caves
 * are not included: those are larger, or nothing was built in them.
 */
final class Rooms {
    /**
     * @param chunks What is on and just below the ground.
     * @param tiles  The tiles on which to look for buildings with rooms next to them.
     * @param getId  Provides the numbers of the materials.
     */
    Rooms(Map<Long, ChunkObjects> chunks, Set<Point> tiles, JavaChunkStore store, int minHeight, ToIntFunction<Material> getId) {
        this.chunks = chunks;
        this.store = store;
        this.minHeight = minHeight;
        this.getId = getId;
        for (ChunkObjects chunk: chunks.values()) {
            if (chunk.built && (chunk.gaps != null) && tiles.contains(new Point(chunk.x >> 3, chunk.z >> 3))) {
                search(chunk);
            }
        }
        store.flush();
    }

    /**
     * Look next to the holes in the ground above which something stands in a chunk.
     */
    private void search(ChunkObjects chunk) {
        final BitSet covered = new BitSet(256);
        for (int i = 0; i < chunk.size(); i++) {
            if (chunk.getKind(i) == BUILDING) {
                covered.set(chunk.positions[i] & 0xff);
            }
        }
        for (int column = covered.nextSetBit(0); column >= 0; column = covered.nextSetBit(column + 1)) {
            final int x = (chunk.x << 4) | (column & 0xf), z = (chunk.z << 4) | (column >> 4), ground = chunk.ground[column];
            for (int direction = 0; direction < 4; direction++) {
                final int neighbourX = x + DX[direction], neighbourZ = z + DZ[direction], neighbourColumn = (neighbourX & 0xf) | ((neighbourZ & 0xf) << 4);
                final ChunkObjects neighbour = chunks.get(ObjectGroups.getKey(neighbourX >> 4, neighbourZ >> 4));
                if ((neighbour == null) || (neighbour.ground[neighbourColumn] < ground + 2)) {
                    continue;
                }
                for (int y = neighbour.ground[neighbourColumn]; y > ground; y--) {
                    if (getContents(neighbourX, neighbourZ, y) != SOLID) {
                        findRoom(neighbourX, neighbourZ, y);
                    }
                }
            }
        }
    }

    /**
     * Find everything that is connected to a block in the ground.
     */
    private void findRoom(int startX, int startZ, int startY) {
        if (! visited.add(getKey(startX, startZ, startY))) {
            return;
        }
        final List<int[]> found = new ArrayList<>();
        found.add(new int[] {startX, startZ, startY});
        boolean built = false;
        for (int next = 0; next < found.size(); next++) {
            final int[] block = found.get(next);
            final int contents = getContents(block[0], block[1], block[2]);
            built |= contents != OPEN;
            if ((found.size() > MAX_SIZE) || (Math.abs(block[0] - startX) > MAX_DISTANCE) || (Math.abs(block[1] - startZ) > MAX_DISTANCE)) {
                // Most likely a cave or a mine
                return;
            }
            for (int n = 0; n < 27; n++) {
                final int dx = n % 3 - 1, dz = n / 3 % 3 - 1, dy = n / 9 - 1;
                final int neighbour = getContents(block[0] + dx, block[1] + dz, block[2] + dy);
                if ((neighbour == BUILT) || (neighbour == BUILT_OPEN) || ((neighbour == OPEN) && (contents != BUILT) && (Math.abs(dx) + Math.abs(dz) + Math.abs(dy) == 1))) {
                    if (visited.add(getKey(block[0] + dx, block[1] + dz, block[2] + dy))) {
                        found.add(new int[] {block[0] + dx, block[1] + dz, block[2] + dy});
                    }
                }
            }
        }
        if (built) {
            for (int[] block: found) {
                final Material material = (getContents(block[0], block[1], block[2]) == OPEN) ? null : getMaterial(block[0], block[1], block[2]);
                blocks.computeIfAbsent(ObjectGroups.getKey(block[0] >> 4, block[1] >> 4), key -> new TreeMap<>())
                        .put(((block[2] - minHeight) << 8) | ((block[1] & 0xf) << 4) | (block[0] & 0xf), (material != null) ? getId.applyAsInt(material) : -1);
            }
        }
    }

    /**
     * Determine what is in some location. Everything above the ground, and what is not known, counts as solid.
     */
    private int getContents(int x, int z, int y) {
        final ChunkObjects objects = chunks.get(ObjectGroups.getKey(x >> 4, z >> 4));
        if ((objects == null) || (y <= minHeight) || (y > objects.ground[(x & 0xf) | ((z & 0xf) << 4)])) {
            return SOLID;
        }
        final Material material = getMaterial(x, z, y);
        if (material == null) {
            return SOLID;
        }
        final BlockKind kind = BlockKind.of(material);
        if (((kind == BUILDING) && (material.category != Material.CATEGORY_UNKNOWN)) || (kind == LOG)) {
            return BlockKind.isOpen(material) ? BUILT_OPEN : BUILT;
        }
        return ((kind == FLUID) || BlockKind.isOpen(material)) ? OPEN : SOLID;
    }

    private Material getMaterial(int x, int z, int y) {
        final long key = ObjectGroups.getKey(x >> 4, z >> 4);
        if (key != lastKey) {
            // The store does not keep them for long
            lastChunk = chunkCache.computeIfAbsent(key, k -> Optional.ofNullable(store.getChunk(x >> 4, z >> 4, true))).orElse(null);
            lastKey = key;
            if (chunkCache.size() > MAX_CHUNKS) {
                chunkCache.clear();
            }
        }
        return (lastChunk != null) ? lastChunk.getMaterial(x & 0xf, y, z & 0xf) : null;
    }

    private long getKey(int x, int z, int y) {
        return ((x & 0x3ffffffL) << 38) | ((z & 0x3ffffffL) << 12) | ((y - minHeight) & 0xfff);
    }

    /** By the coordinates of the chunk, per position the number of the material, or -1 if nothing is there. */
    final Map<Long, TreeMap<Integer, Integer>> blocks = new HashMap<>();
    private final Map<Long, ChunkObjects> chunks;
    private final JavaChunkStore store;
    private final int minHeight;
    private final ToIntFunction<Material> getId;
    private final Set<Long> visited = new HashSet<>();
    private final Map<Long, Optional<Chunk>> chunkCache = new HashMap<>();
    private long lastKey = Long.MIN_VALUE;
    private Chunk lastChunk;

    /** The number of blocks, including the open ones, and the size from where it starts, above which it is not a room. */
    private static final int MAX_SIZE = 20_000, MAX_DISTANCE = 48;
    private static final int MAX_CHUNKS = 256;
    private static final int SOLID = 0, OPEN = 1, BUILT = 2, BUILT_OPEN = 3;
    private static final int[] DX = {1, -1, 0, 0}, DZ = {0, 0, 1, -1};
}
