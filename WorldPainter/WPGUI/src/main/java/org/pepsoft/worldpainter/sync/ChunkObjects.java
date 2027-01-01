package org.pepsoft.worldpainter.sync;

import org.pepsoft.minecraft.Chunk;
import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.exporting.SurfaceSmoother;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Map;
import java.util.function.ToIntFunction;

import static org.pepsoft.worldpainter.sync.BlockKind.*;

/**
 * What stands on the ground in one chunk of an existing map.
 */
final class ChunkObjects {
    private ChunkObjects(int x, int z, int minHeight, short[] ground) {
        this.x = x;
        this.z = z;
        this.minHeight = minHeight;
        this.ground = ground;
    }

    /**
     * @param ground    The height of the ground per column (x changing fastest).
     * @param getId     Provides the numbers of the materials.
     * @param allDepths Whether to look for constructions all the way down.
     * @param findCaves Whether to look for caves and overhangs; see {@link #gaps}.
     * @param findDetails Whether to add the {@link BlockDetails}.
     */
    static ChunkObjects scan(Chunk chunk, int minHeight, int maxHeight, short[] ground, ToIntFunction<Material> getId, boolean allDepths, boolean findCaves, boolean findDetails) {
        final BitSet halfSteps = findHalfSteps(chunk, maxHeight, ground);
        final ChunkObjects result = scan(chunk, minHeight, maxHeight, ground, getId, allDepths, findCaves, findDetails, halfSteps);
        // If anything else has been built in the chunk the slabs could be part of that
        return (result.built && (! halfSteps.isEmpty())) ? scan(chunk, minHeight, maxHeight, ground, getId, allDepths, findCaves, findDetails, new BitSet()) : result;
    }

    /**
     * Find the columns where the ground is finished with a slab, like the {@link SurfaceSmoother} does.
     */
    private static BitSet findHalfSteps(Chunk chunk, int maxHeight, short[] ground) {
        final BitSet result = new BitSet();
        for (int column = 0; column < 256; column++) {
            final int x = column & 0xf, y = ground[column], z = column >> 4;
            if ((y >= chunk.getMinHeight()) && (y + 1 < maxHeight) && SurfaceSmoother.isHalfStep(chunk.getMaterial(x, y + 1, z), chunk.getMaterial(x, y, z))) {
                result.set(column);
            }
        }
        return result;
    }

    private static ChunkObjects scan(Chunk chunk, int minHeight, int maxHeight, short[] ground, ToIntFunction<Material> getId, boolean allDepths, boolean findCaves, boolean findDetails, BitSet halfSteps) {
        final ChunkObjects result = new ChunkObjects(chunk.getxPos(), chunk.getzPos(), minHeight, ground);
        result.halfSteps = halfSteps;
        int highest = minHeight - 1, lowest = maxHeight;
        final int[] tops = new int[256];
        for (int column = 0; column < 256; column++) {
            tops[column] = Math.min(chunk.getHighestNonAirBlock(column & 0xf, column >> 4), maxHeight - 1);
            if (tops[column] > ground[column]) {
                highest = Math.max(highest, tops[column]);
                lowest = Math.min(lowest, ground[column] + 1);
            }
            result.scanUnderground(chunk, column, allDepths);
        }
        if (findCaves) {
            result.findGaps(chunk, getId);
        }
        int[] positions = new int[256], materials = new int[256];
        byte[] kinds = new byte[256];
        int count = 0;
        Material previous = null;
        BlockKind previousKind = null;
        final Map<Integer, String> details = findDetails ? BlockDetails.find(chunk, minHeight) : Collections.emptyMap();
        for (int y = lowest; y <= highest; y++) {
            for (int column = 0; column < 256; column++) {
                if ((y <= ground[column]) || (y > tops[column])) {
                    continue;
                }
                final Material material = chunk.getMaterial(column & 0xf, y, column >> 4);
                if (material != previous) {
                    previous = material;
                    previousKind = BlockKind.of(material);
                }
                BlockKind kind = previousKind;
                if ((kind == AIR) || (kind == FLUID) || (kind == ICE) || (((kind == SNOW) || halfSteps.get(column)) && (y == ground[column] + 1))) {
                    continue;
                } else if (kind == SNOW) {
                    // It lies on something else than the ground, so it belongs to that
                    kind = PLANT;
                } else if (kind == BUILDING) {
                    result.built = true;
                }
                if (count == positions.length) {
                    positions = Arrays.copyOf(positions, count * 2);
                    materials = Arrays.copyOf(materials, count * 2);
                    kinds = Arrays.copyOf(kinds, count * 2);
                }
                final int position = ((y - minHeight) << 8) | column;
                final String blockDetails = details.isEmpty() ? null : details.get(position);
                positions[count] = position;
                materials[count] = getId.applyAsInt((blockDetails != null) ? BlockDetails.add(material, blockDetails) : material);
                kinds[count++] = (byte) kind.ordinal();
            }
        }
        result.positions = Arrays.copyOf(positions, count);
        result.materials = Arrays.copyOf(materials, count);
        result.kinds = Arrays.copyOf(kinds, count);
        return result;
    }

    private void scanUnderground(Chunk chunk, int column, boolean allDepths) {
        final int height = ground[column];
        caves[column] = NONE;
        highestBuilt[column] = NONE;
        int airCount = 0;
        Material previous = null;
        BlockKind kind = null;
        for (int y = height; (y >= minHeight) && (allDepths || (y >= height - Math.max(CAVE_DEPTH, BUILT_DEPTH))); y--) {
            final Material material = chunk.getMaterial(column & 0xf, y, column >> 4);
            if (material != previous) {
                previous = material;
                kind = BlockKind.of(material);
            }
            if (caves[column] == NONE) {
                airCount = (kind == AIR) ? (airCount + 1) : 0;
                if ((airCount == 2) && (y + 1 >= height - CAVE_DEPTH)) {
                    caves[column] = (short) (y + 1);
                }
            }
            // Blocks that are not in the database may be natural ones from a later version of Minecraft
            if ((kind == BUILDING) && (highestBuilt[column] == NONE) && (material.category != Material.CATEGORY_UNKNOWN)) {
                highestBuilt[column] = (short) y;
                if (y >= height - BUILT_DEPTH) {
                    built = true;
                }
            }
        }
    }

    /**
     * Find all open spaces below the surface.
     */
    private void findGaps(Chunk chunk, ToIntFunction<Material> getId) {
        gapCounts = new byte[256];
        int[] found = new int[256];
        int length = 0;
        for (int column = 0; column < 256; column++) {
            final int x = column & 0xf, z = column >> 4;
            int high = NONE;
            Material previous = null, ceiling = null;
            boolean previousOpen = false;
            for (int y = ground[column]; (y >= minHeight - 1) && (gapCounts[column] < MAX_GAPS); y--) {
                // There is nothing below the bottom of the world
                final Material material = (y >= minHeight) ? chunk.getMaterial(x, y, z) : null;
                // The surface itself is never open
                final boolean open = (material != null) && (y < ground[column]) && ((material == previous) ? previousOpen : BlockKind.isOpen(material));
                if (open && (! previousOpen)) {
                    high = y;
                    ceiling = previous;
                } else if ((! open) && previousOpen) {
                    if (length + GAP_LENGTH > found.length) {
                        found = Arrays.copyOf(found, found.length * 2);
                    }
                    found[length++] = high;
                    found[length++] = y + 1;
                    found[length++] = getId.applyAsInt(ceiling);
                    found[length++] = (material != null) ? getId.applyAsInt(material) : -1;
                    gapCounts[column]++;
                }
                previous = material;
                previousOpen = open;
            }
        }
        gaps = Arrays.copyOf(found, length);
    }

    int size() {
        return positions.length;
    }

    /**
     * Find a block.
     *
     * @return Its index, or a negative number if there is nothing there.
     */
    int find(int column, int level) {
        final Index index = this.index;
        if (index != null) {
            return index.find(column, level);
        }
        return Arrays.binarySearch(positions, (level << 8) | column);
    }

    /**
     * Make {@link #find(int, int)} faster for as long as it is used a lot, if that doesn't take too much memory.
     */
    void createIndex() {
        final int size = size();
        if (size > 0) {
            final int lowest = positions[0] >> 8, levels = (positions[size - 1] >> 8) - lowest + 1;
            if (levels * 48L <= size * 4L + 2048) {
                index = new Index(positions, lowest, levels);
            }
        }
    }

    BlockKind getKind(int index) {
        return KINDS[kinds[index]];
    }

    int getHeight(int index) {
        return (positions[index] >> 8) + minHeight;
    }

    final int x, z;
    private final int minHeight;
    final short[] ground;
    /** Per column the height of the ceiling of the highest cave near the surface, or {@link #NONE}. */
    final short[] caves = new short[256];
    /** Per column the height of the highest block in the ground that was put there by someone, or {@link #NONE}. */
    final short[] highestBuilt = new short[256];
    /** Per block the level above the lowest height, times 256, plus the column. Ascending. */
    int[] positions;
    int[] materials;
    byte[] kinds;
    /** Per block the number of the group to which it belongs, or -1. */
    int[] groups;
    /** Whether something has been built in this chunk, on or just below the surface. */
    boolean built;
    /** The columns where the ground is finished with a slab, which is not among the blocks. */
    BitSet halfSteps;
    /** Per column the number of open spaces below the surface, or {@code null} if they have not been looked for. */
    byte[] gapCounts;
    /**
     * The open spaces below the surface, by column and from top to bottom. Of each the highest and lowest level, and the
     * materials of the ceiling and the floor (-1 if there is nothing below it).
     */
    int[] gaps;
    /** The number of the first block of this chunk among all blocks. For {@link ObjectGroups}. */
    int offset;
    /** This chunk and the ones around it, while the blocks are being grouped. */
    ChunkObjects[] neighbours;
    /** Only present while the blocks are being grouped. */
    Index index;

    static final short NONE = Short.MIN_VALUE;
    static final int CAVE_DEPTH = 16, GAP_LENGTH = 4;
    private static final int MAX_GAPS = 64;
    private static final int BUILT_DEPTH = 16;
    private static final BlockKind[] KINDS = BlockKind.values();

    /**
     * Knows per level in which columns there is a block, and how many blocks come before them.
     */
    static final class Index {
        Index(int[] positions, int lowest, int levels) {
            this.lowest = lowest;
            present = new long[levels * 4];
            counts = new int[levels * 4];
            for (int position: positions) {
                present[(position >> 6) - lowest * 4] |= 1L << (position & 0x3f);
            }
            int count = 0;
            for (int i = 0; i < counts.length; i++) {
                counts[i] = count;
                count += Long.bitCount(present[i]);
            }
        }

        int find(int column, int level) {
            final int i = ((level - lowest) << 2) | (column >> 6);
            if ((i < 0) || (i >= present.length)) {
                return -1;
            }
            final long word = present[i], bit = 1L << (column & 0x3f);
            return ((word & bit) != 0) ? (counts[i] + Long.bitCount(word & (bit - 1))) : -1;
        }

        private final int lowest;
        private final long[] present;
        private final int[] counts;
    }
}
