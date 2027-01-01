package org.pepsoft.worldpainter.operations;

import org.pepsoft.util.ProgressReceiver;
import org.pepsoft.util.ProgressReceiver.OperationCancelled;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.layers.FloodWithLava;
import org.pepsoft.worldpainter.layers.ReadOnly;

import java.awt.*;
import java.util.List;
import java.util.*;

import static org.pepsoft.worldpainter.Constants.*;

/**
 * Lets water (and lava) flow to ground that has been lowered next to it. Without this there would be a dry hole with walls
 * of water around it in Minecraft, if that ground was dry. The idea is from the version of WorldPainter by M-U-C-K-A.
 *
 * <p>Water only flows to columns which were high enough to hold it back before they were lowered, so that places which were
 * already dry on purpose stay that way.
 *
 * <p>This class is not thread safe.
 */
public final class WaterFlow {
    public WaterFlow(Dimension dimension) {
        this.dimension = dimension;
    }

    /**
     * Remember the heights of an area. Should be invoked before changing anything in it. Does nothing for the tiles which
     * have already been remembered.
     */
    public void remember(int x1, int y1, int x2, int y2) {
        for (int tileX = x1 >> TILE_SIZE_BITS; tileX <= x2 >> TILE_SIZE_BITS; tileX++) {
            for (int tileY = y1 >> TILE_SIZE_BITS; tileY <= y2 >> TILE_SIZE_BITS; tileY++) {
                rememberTile(tileX, tileY);
            }
        }
    }

    /** Remember the heights of a tile. Should be invoked before changing anything on it. */
    public void rememberTile(int tileX, int tileY) {
        final Point coords = new Point(tileX, tileY);
        if ((previousHeights.size() >= MAX_TILES) || previousHeights.containsKey(coords)) {
            return;
        }
        final Tile tile = dimension.getTile(tileX, tileY);
        if (tile == null) {
            return;
        }
        final short[] heights = new short[TILE_SIZE * TILE_SIZE];
        for (int i = 0; i < heights.length; i++) {
            heights[i] = (short) tile.getIntHeight(i & TILE_SIZE_MASK, i >> TILE_SIZE_BITS);
        }
        previousHeights.put(coords, heights);
    }

    /**
     * Let the water flow to the ground that has been lowered since it was remembered, and forget it.
     *
     * @return The number of columns to which it has flowed.
     */
    public int flow() {
        final List<Source> sources = new ArrayList<>();
        previousHeights.forEach((coords, heights) -> {
            final Tile tile = dimension.getTile(coords.x, coords.y);
            if (tile == null) {
                return;
            }
            for (int i = 0; i < heights.length; i++) {
                final int x = i & TILE_SIZE_MASK, y = i >> TILE_SIZE_BITS, height = tile.getIntHeight(x, y);
                if ((height < heights[i]) && (tile.getWaterLevel(x, y) <= height)) {
                    final Source source = findSource((coords.x << TILE_SIZE_BITS) | x, (coords.y << TILE_SIZE_BITS) | y, height, heights[i]);
                    if (source != null) {
                        sources.add(source);
                    }
                }
            }
        });
        int count = 0;
        if (! sources.isEmpty()) {
            dimension.setEventsInhibited(true);
            try {
                count = flow(sources, null);
            } catch (OperationCancelled e) {
                // Can't happen without a progress receiver
                throw new InternalError(e);
            } finally {
                dimension.setEventsInhibited(false);
            }
        }
        previousHeights.clear();
        return count;
    }

    /**
     * Let water flow to all dry ground that is lower than the water next to it.
     *
     * @param onlyWhere Which columns may be changed, or {@code null} for all of them.
     * @return The number of columns to which it has flowed.
     */
    public static int flowEverywhere(Dimension dimension, ColumnFilter onlyWhere, ProgressReceiver progressReceiver) throws OperationCancelled {
        final WaterFlow waterFlow = new WaterFlow(dimension);
        waterFlow.everywhere = (onlyWhere != null) ? onlyWhere : (x, y) -> true;
        final List<Source> sources = new ArrayList<>();
        final Collection<? extends Tile> tiles = dimension.getTiles();
        int tileCount = 0;
        for (Tile tile: tiles) {
            for (int y = 0; y < TILE_SIZE; y++) {
                for (int x = 0; x < TILE_SIZE; x++) {
                    final int height = tile.getIntHeight(x, y);
                    if (tile.getWaterLevel(x, y) <= height) {
                        final Source source = waterFlow.findSource((tile.getX() << TILE_SIZE_BITS) | x, (tile.getY() << TILE_SIZE_BITS) | y, height, Integer.MAX_VALUE);
                        if ((source != null) && waterFlow.everywhere.test(source.x, source.y)) {
                            sources.add(source);
                        }
                    }
                }
            }
            if (progressReceiver != null) {
                progressReceiver.setProgress((float) ++tileCount / tiles.size());
            }
        }
        dimension.setEventsInhibited(true);
        try {
            return waterFlow.flow(sources, progressReceiver);
        } finally {
            dimension.setEventsInhibited(false);
        }
    }

    public static boolean isEnabled() {
        return enabled;
    }

    /** Set whether water should flow to ground that is lowered with the tools. */
    public static void setEnabled(boolean enabled) {
        WaterFlow.enabled = enabled;
    }

    /**
     * Find the highest water next to a dry column which can flow to it.
     *
     * @param previousHeight The height of the column before it was lowered.
     */
    private Source findSource(int x, int y, int height, int previousHeight) {
        int level = height;
        boolean lava = false;
        for (int i = 0; i < 4; i++) {
            final int sourceX = x + DX[i], sourceY = y + DY[i];
            final Tile tile = dimension.getTile(sourceX >> TILE_SIZE_BITS, sourceY >> TILE_SIZE_BITS);
            if (tile == null) {
                continue;
            }
            final int xInTile = sourceX & TILE_SIZE_MASK, yInTile = sourceY & TILE_SIZE_MASK, sourceLevel = tile.getWaterLevel(xInTile, yInTile);
            if ((sourceLevel > level) && (sourceLevel <= previousHeight) && (sourceLevel > tile.getIntHeight(xInTile, yInTile))) {
                level = sourceLevel;
                lava = tile.getBitLayerValue(FloodWithLava.INSTANCE, xInTile, yInTile);
            }
        }
        return (level > height) ? new Source(x, y, level, lava) : null;
    }

    private int flow(List<Source> sources, ProgressReceiver progressReceiver) throws OperationCancelled {
        // Start with the highest water, because that would also end up on top of the rest in Minecraft
        sources.sort(Comparator.comparingInt(source -> -source.level));
        final Deque<Source> queue = new ArrayDeque<>();
        int count = 0;
        for (Source start: sources) {
            queue.add(start);
            while (! queue.isEmpty()) {
                final Source source = queue.remove();
                if (! canFlowTo(source.x, source.y, source.level)) {
                    continue;
                }
                dimension.setWaterLevelAt(source.x, source.y, source.level);
                if (dimension.getBitLayerValueAt(FloodWithLava.INSTANCE, source.x, source.y) != source.lava) {
                    dimension.setBitLayerValueAt(FloodWithLava.INSTANCE, source.x, source.y, source.lava);
                }
                count++;
                for (int i = 0; i < 4; i++) {
                    if (canFlowTo(source.x + DX[i], source.y + DY[i], source.level)) {
                        queue.add(new Source(source.x + DX[i], source.y + DY[i], source.level, source.lava));
                    }
                }
                if ((progressReceiver != null) && ((count & 0xffff) == 0)) {
                    progressReceiver.checkForCancellation();
                }
            }
        }
        return count;
    }

    private boolean canFlowTo(int x, int y, int level) {
        final int tileX = x >> TILE_SIZE_BITS, tileY = y >> TILE_SIZE_BITS, xInTile = x & TILE_SIZE_MASK, yInTile = y & TILE_SIZE_MASK;
        final Tile tile = dimension.getTile(tileX, tileY);
        if (tile == null) {
            return false;
        }
        final int height = tile.getIntHeight(xInTile, yInTile);
        if ((height >= level) || (tile.getWaterLevel(xInTile, yInTile) > height) || tile.getBitLayerValue(ReadOnly.INSTANCE, xInTile, yInTile)) {
            return false;
        } else if (everywhere != null) {
            return everywhere.test(x, y);
        } else {
            final short[] heights = previousHeights.get(new Point(tileX, tileY));
            // It must have been held back here before
            return (heights != null) && (heights[xInTile | (yInTile << TILE_SIZE_BITS)] >= level);
        }
    }

    private final Dimension dimension;
    private final Map<Point, short[]> previousHeights = new HashMap<>();
    private ColumnFilter everywhere;

    private static volatile boolean enabled = true;

    /** To limit the memory usage. This is an area of 8192 by 8192 blocks. */
    private static final int MAX_TILES = 4096;
    private static final int[] DX = {-1, 1, 0, 0}, DY = {0, 0, -1, 1};

    public interface ColumnFilter {
        boolean test(int x, int y);
    }

    /** Water that flows to a column. */
    private static final class Source {
        Source(int x, int y, int level, boolean lava) {
            this.x = x;
            this.y = y;
            this.level = level;
            this.lava = lava;
        }

        final int x, y, level;
        final boolean lava;
    }
}
