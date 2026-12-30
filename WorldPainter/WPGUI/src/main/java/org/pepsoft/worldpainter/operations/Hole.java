package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Terrain;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.layers.NotPresent;
import org.pepsoft.worldpainter.layers.NotPresentBlock;
import org.pepsoft.worldpainter.layers.ReadOnly;
import org.pepsoft.worldpainter.layers.Void;

import java.awt.*;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.function.BooleanSupplier;

import static org.pepsoft.worldpainter.Constants.*;

/**
 * An area that is completely surrounded by higher ground. Only the columns that may be changed are part of the area itself.
 */
final class Hole extends ConnectedArea {
    private Hole(int[] columns, int level, Heights heights) {
        this.columns = columns;
        this.level = level;
        this.heights = heights;
    }

    /**
     * Find the largest hole that a column is in, by letting water rise from that column until it runs over the edge of the
     * largest hole that is allowed, or off the map.
     *
     * @param maxSize   The largest size of the hole from west to east, and from north to south.
     * @param filter    Determines which columns may be changed, or {@code null} for all of them. The others still count as
     *                  part of the landscape.
     * @param cancelled Checked regularly to determine whether to stop.
     * @return The hole, or {@code null} if the column is not in one, nothing of it may be changed, or it was cancelled.
     */
    static Hole find(Dimension dimension, int x, int y, int maxSize, Filter filter, BooleanSupplier cancelled) {
        final Heights heights = new Heights(dimension, x - maxSize, y - maxSize, maxSize * 2 + 1);
        final int firstHeight = heights.get(x, y);
        if (firstHeight == OPEN) {
            return null;
        }
        final int size = heights.size;
        // The height in the highest bits, so that the lowest column always comes first
        final PriorityQueue<Long> queue = new PriorityQueue<>();
        final BitSet seen = new BitSet(size * size);
        final int first = heights.getIndex(x, y);
        queue.add(toEntry(firstHeight, first));
        seen.set(first);
        int[] found = new int[256];
        int count = 0, holeCount = 0, holeLevel = 0, level = firstHeight;
        int lowestX = x, lowestY = y, highestX = x, highestY = y;
        search:
        while (! queue.isEmpty()) {
            if (((count & 0xfff) == 0) && cancelled.getAsBoolean()) {
                return null;
            }
            final long entry = queue.poll();
            final int height = (int) (entry >> 32), index = (int) entry;
            if (height > level) {
                // Everything around what was found so far is at least this high
                holeCount = count;
                holeLevel = height;
                level = height;
            }
            final int columnX = heights.x + index % size, columnY = heights.y + index / size;
            lowestX = Math.min(lowestX, columnX);
            lowestY = Math.min(lowestY, columnY);
            highestX = Math.max(highestX, columnX);
            highestY = Math.max(highestY, columnY);
            if ((highestX - lowestX >= maxSize) || (highestY - lowestY >= maxSize)) {
                break;
            }
            if (count == found.length) {
                found = Arrays.copyOf(found, count * 2);
            }
            found[count++] = index;
            for (int[] direction: DIRECTIONS) {
                final int nextX = columnX + direction[0], nextY = columnY + direction[1], nextIndex = heights.getIndex(nextX, nextY);
                if (! seen.get(nextIndex)) {
                    final int nextHeight = heights.get(nextX, nextY);
                    if (nextHeight == OPEN) {
                        // It would run off the map here
                        break search;
                    }
                    seen.set(nextIndex);
                    queue.add(toEntry(nextHeight, nextIndex));
                }
            }
        }
        final Hole hole = new Hole(Arrays.copyOf(found, holeCount), holeLevel, heights);
        for (int index: hole.columns) {
            final int columnX = heights.x + index % size, columnY = heights.y + index / size;
            if ((! dimension.getBitLayerValueAt(ReadOnly.INSTANCE, columnX, columnY)) && ((filter == null) || (filter.modifyStrength(columnX, columnY, 1.0f) > 0.0f))) {
                hole.add(columnX, columnY);
                hole.depth = Math.max(hole.depth, holeLevel - heights.get(columnX, columnY));
            }
        }
        return (hole.getCount() > 0) ? hole : null;
    }

    /**
     * Fill the hole.
     *
     * @param followSlope  Whether to let the ground run from one side to the other, instead of making it flat at the height
     *                     of the lowest part of the rim.
     * @param copyTerrain  Whether to use the type of ground that is around the hole.
     */
    void fill(Dimension dimension, boolean followSlope, boolean copyTerrain) {
        final int size = heights.size;
        final BitSet inside = new BitSet(size * size);
        for (int index: columns) {
            inside.set(index);
        }
        final float[] newHeights = followSlope ? getSlope(dimension, inside) : null;
        final Terrain[] terrains = copyTerrain ? getTerrains(dimension, inside) : null;
        dimension.setEventsInhibited(true);
        try {
            for (Part part: getParts()) {
                final Tile tile = dimension.getTileForEditing(part.x, part.y);
                for (int i = part.columns.nextSetBit(0); i >= 0; i = part.columns.nextSetBit(i + 1)) {
                    final int x = i & TILE_SIZE_MASK, y = i >> TILE_SIZE_BITS;
                    final int index = heights.getIndex((part.x << TILE_SIZE_BITS) | x, (part.y << TILE_SIZE_BITS) | y);
                    tile.setHeight(x, y, (newHeights != null) ? newHeights[index] : level);
                    if ((terrains != null) && (terrains[index] != null) && (tile.getTerrain(x, y) != terrains[index])) {
                        tile.setTerrain(x, y, terrains[index]);
                    }
                }
            }
        } finally {
            dimension.setEventsInhibited(false);
        }
    }

    /**
     * Get heights that change as evenly as possible from one side of the hole to the other: every column is the average of
     * those around it.
     */
    private float[] getSlope(Dimension dimension, BitSet inside) {
        final int size = heights.size;
        final float[] result = new float[size * size];
        int lowestX = size, highestX = 0, lowestY = size, highestY = 0;
        float highest = level;
        for (int index: columns) {
            result[index] = level;
            lowestX = Math.min(lowestX, index % size);
            highestX = Math.max(highestX, index % size);
            lowestY = Math.min(lowestY, index / size);
            highestY = Math.max(highestY, index / size);
            for (int[] direction: DIRECTIONS) {
                final int next = index + direction[0] + direction[1] * size;
                if (! inside.get(next)) {
                    result[next] = dimension.getHeightAt(heights.x + next % size, heights.y + next / size);
                    highest = Math.max(highest, result[next]);
                }
            }
        }
        // Successive over-relaxation, with the best factor for a square of this size
        final int width = Math.max(highestX - lowestX, highestY - lowestY) + 2;
        final float factor = (float) (2.0 / (1.0 + Math.sin(Math.PI / width)));
        final int[] sorted = columns.clone();
        Arrays.sort(sorted);
        for (int i = 0; i < width * 6 + 20; i++) {
            float largestChange = 0.0f;
            for (int index: sorted) {
                final float change = factor * ((result[index - 1] + result[index + 1] + result[index - size] + result[index + size]) / 4 - result[index]);
                result[index] += change;
                largestChange = Math.max(largestChange, Math.abs(change));
            }
            if (largestChange < 0.002f) {
                break;
            }
        }
        for (int index: columns) {
            // Never dig
            result[index] = Math.max(level, Math.min(result[index], highest));
        }
        return result;
    }

    /**
     * Get the type of ground of the nearest column around the hole, for every column in it.
     */
    private Terrain[] getTerrains(Dimension dimension, BitSet inside) {
        final int size = heights.size;
        final Terrain[] result = new Terrain[size * size];
        final int[] queue = new int[columns.length];
        int start = 0, end = 0;
        for (int index: columns) {
            for (int[] direction: DIRECTIONS) {
                final int next = index + direction[0] + direction[1] * size;
                if (! inside.get(next)) {
                    result[index] = dimension.getTerrainAt(heights.x + next % size, heights.y + next / size);
                    queue[end++] = index;
                    break;
                }
            }
        }
        while (start < end) {
            final int index = queue[start++];
            for (int[] direction: DIRECTIONS) {
                final int next = index + direction[0] + direction[1] * size;
                if (inside.get(next) && (result[next] == null)) {
                    result[next] = result[index];
                    queue[end++] = next;
                }
            }
        }
        return result;
    }

    /** The height to which it will be filled: that of the lowest part of the rim. */
    int getLevel() {
        return level;
    }

    /** The largest number of blocks that will be added to a column. */
    int getDepth() {
        return depth;
    }

    private static long toEntry(int height, int index) {
        return ((long) height << 32) | index;
    }

    /** All columns of the hole, also those that may not be changed, as indices in {@link #heights}. */
    private final int[] columns;
    private final int level;
    private final Heights heights;
    private int depth;

    /** The height of places without any ground. */
    private static final int OPEN = Integer.MIN_VALUE;
    private static final int[][] DIRECTIONS = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};

    /**
     * The heights in a square part of a dimension.
     */
    private static final class Heights {
        Heights(Dimension dimension, int x, int y, int size) {
            this.dimension = dimension;
            this.x = x;
            this.y = y;
            this.size = size;
        }

        int getIndex(int x, int y) {
            return (y - this.y) * size + x - this.x;
        }

        int get(int x, int y) {
            final Tile tile = tiles.computeIfAbsent(new Point(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS), coords -> dimension.getTile(coords.x, coords.y));
            final int xInTile = x & TILE_SIZE_MASK, yInTile = y & TILE_SIZE_MASK;
            if ((tile == null) || tile.getBitLayerValue(NotPresent.INSTANCE, xInTile, yInTile) || tile.getBitLayerValue(NotPresentBlock.INSTANCE, xInTile, yInTile)
                    || tile.getBitLayerValue(Void.INSTANCE, xInTile, yInTile)) {
                return OPEN;
            }
            return tile.getIntHeight(xInTile, yInTile);
        }

        final int x, y, size;
        private final Dimension dimension;
        private final Map<Point, Tile> tiles = new HashMap<>();
    }
}
