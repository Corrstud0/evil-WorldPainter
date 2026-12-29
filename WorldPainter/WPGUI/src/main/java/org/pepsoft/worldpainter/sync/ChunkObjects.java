package org.pepsoft.worldpainter.sync;

import org.pepsoft.minecraft.Chunk;
import org.pepsoft.minecraft.Material;

import java.util.Arrays;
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
     */
    static ChunkObjects scan(Chunk chunk, int minHeight, int maxHeight, short[] ground, ToIntFunction<Material> getId, boolean allDepths) {
        final ChunkObjects result = new ChunkObjects(chunk.getxPos(), chunk.getzPos(), minHeight, ground);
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
        int[] positions = new int[256], materials = new int[256];
        byte[] kinds = new byte[256];
        int count = 0;
        for (int y = lowest; y <= highest; y++) {
            for (int column = 0; column < 256; column++) {
                if ((y <= ground[column]) || (y > tops[column])) {
                    continue;
                }
                final Material material = chunk.getMaterial(column & 0xf, y, column >> 4);
                BlockKind kind = BlockKind.of(material);
                if ((kind == AIR) || (kind == FLUID) || (kind == ICE) || ((kind == SNOW) && (y == ground[column] + 1))) {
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
                positions[count] = ((y - minHeight) << 8) | column;
                materials[count] = getId.applyAsInt(material);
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
        for (int y = height; (y >= minHeight) && (allDepths || (y >= height - Math.max(CAVE_DEPTH, BUILT_DEPTH))); y--) {
            final Material material = chunk.getMaterial(column & 0xf, y, column >> 4);
            final BlockKind kind = BlockKind.of(material);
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

    int size() {
        return positions.length;
    }

    /**
     * Find a block.
     *
     * @return Its index, or a negative number if there is nothing there.
     */
    int find(int column, int level) {
        return Arrays.binarySearch(positions, (level << 8) | column);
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
    /** The number of the first block of this chunk among all blocks. For {@link ObjectGroups}. */
    int offset;

    static final short NONE = Short.MIN_VALUE;
    static final int CAVE_DEPTH = 16;
    private static final int BUILT_DEPTH = 16;
    private static final BlockKind[] KINDS = BlockKind.values();
}
