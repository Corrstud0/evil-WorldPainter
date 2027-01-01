package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.layers.Layer;

import java.awt.*;
import java.util.function.BooleanSupplier;

import static org.pepsoft.worldpainter.Constants.*;

/**
 * An even slope in a straight line between two points.
 */
final class Ramp extends ConnectedArea {
    /**
     * @param startHeight The height at the start.
     * @param endHeight   The height at the end.
     * @param width       The width in blocks of the part that is completely even.
     * @param sideWidth   The number of blocks on both sides over which it blends into the surrounding ground.
     * @param raise       Whether to raise ground that is lower than the slope.
     * @param lower       Whether to lower ground that is higher than the slope.
     */
    Ramp(Point start, float startHeight, Point end, float endHeight, int width, int sideWidth, boolean raise, boolean lower) {
        this.start = start;
        this.startHeight = startHeight;
        this.end = end;
        this.endHeight = endHeight;
        this.sideWidth = sideWidth;
        this.raise = raise;
        this.lower = lower;
        dx = end.x - start.x;
        dy = end.y - start.y;
        length = Math.sqrt(dx * dx + dy * dy);
        halfWidth = width / 2.0;
    }

    /**
     * Find the columns that can be changed.
     *
     * @param filter    The filter to apply, or {@code null}.
     * @param maxCount  Stop when this many columns have been found.
     * @param cancelled Checked regularly to determine whether to stop.
     * @return Whether it was completed, as opposed to cancelled.
     */
    boolean findColumns(Dimension dimension, Filter filter, int maxCount, BooleanSupplier cancelled) {
        final int margin = (int) Math.ceil(halfWidth + sideWidth);
        final int firstTileX = (Math.min(start.x, end.x) - margin) >> TILE_SIZE_BITS, lastTileX = (Math.max(start.x, end.x) + margin) >> TILE_SIZE_BITS;
        final int firstTileY = (Math.min(start.y, end.y) - margin) >> TILE_SIZE_BITS, lastTileY = (Math.max(start.y, end.y) + margin) >> TILE_SIZE_BITS;
        for (int tileX = firstTileX; tileX <= lastTileX; tileX++) {
            for (int tileY = firstTileY; tileY <= lastTileY; tileY++) {
                if (cancelled.getAsBoolean()) {
                    return false;
                }
                final int worldX = tileX << TILE_SIZE_BITS, worldY = tileY << TILE_SIZE_BITS;
                // Quickly skip the tiles that are too far to the side
                if (Math.abs(getOffset(worldX + TILE_SIZE / 2, worldY + TILE_SIZE / 2)) > margin + TILE_SIZE) {
                    continue;
                }
                final Tile tile = dimension.getTile(tileX, tileY);
                if (tile == null) {
                    continue;
                }
                for (int y = 0; y < TILE_SIZE; y++) {
                    for (int x = 0; x < TILE_SIZE; x++) {
                        if ((getWeight(worldX | x, worldY | y) > 0.0) && (! isBlocked(tile, x, y))
                                && ((filter == null) || (filter.modifyStrength(worldX | x, worldY | y, 1.0f) > 0.0f))) {
                            if (getCount() >= maxCount) {
                                setIncomplete();
                                return true;
                            }
                            add(worldX | x, worldY | y);
                        }
                    }
                }
            }
        }
        return true;
    }

    /**
     * Change the ground.
     *
     * @return Whether anything has changed.
     */
    boolean apply(Dimension dimension, Filter filter) {
        final float lowest = dimension.getMinHeight(), highest = dimension.getMaxHeight() - 1;
        boolean changed = false;
        final WaterFlow waterFlow = rememberHeights(dimension);
        dimension.setEventsInhibited(true);
        try {
            for (Part part: getParts()) {
                final Tile tile = dimension.getTileForEditing(part.x, part.y);
                for (int i = part.columns.nextSetBit(0); i >= 0; i = part.columns.nextSetBit(i + 1)) {
                    final int x = i & TILE_SIZE_MASK, y = i >> TILE_SIZE_BITS, worldX = (part.x << TILE_SIZE_BITS) | x, worldY = (part.y << TILE_SIZE_BITS) | y;
                    final float height = tile.getHeight(x, y);
                    double weight = getWeight(worldX, worldY);
                    if (filter != null) {
                        weight *= filter.modifyStrength(worldX, worldY, 1.0f);
                    }
                    final float newHeight = Math.max(lowest, Math.min((float) (height + (getHeight(worldX, worldY) - height) * weight), highest));
                    if ((newHeight > height) ? raise : (lower && (newHeight < height))) {
                        tile.setHeight(x, y, newHeight);
                        changed = true;
                    }
                }
            }
        } finally {
            dimension.setEventsInhibited(false);
        }
        if (waterFlow != null) {
            waterFlow.flow();
        }
        return changed;
    }

    /** The horizontal distance between the two points. */
    double getLength() {
        return length;
    }

    /** Get how far along the slope a column is, from zero at the start to one at the end. */
    private double getProgress(int x, int y) {
        return ((x - start.x) * dx + (y - start.y) * dy) / (length * length);
    }

    /** Get how far to the side of the line through the two points a column is. Negative on one of the sides. */
    private double getOffset(int x, int y) {
        return ((y - start.y) * dx - (x - start.x) * dy) / length;
    }

    /** Get the height of the slope. */
    double getHeight(int x, int y) {
        return startHeight + (endHeight - startHeight) * getProgress(x, y);
    }

    /**
     * Get how much of the difference with the slope should be removed, from zero to one.
     */
    double getWeight(int x, int y) {
        final double progress = getProgress(x, y);
        if ((progress < -ROUNDING) || (progress > 1.0 + ROUNDING)) {
            return 0.0;
        }
        final double offset = getOffset(x, y);
        // Include only one of the edges, so that an even width is possible
        if ((offset > ROUNDING - halfWidth) && (offset <= halfWidth + ROUNDING)) {
            return 1.0;
        } else if (sideWidth == 0) {
            return 0.0;
        }
        final double distance = (Math.abs(offset) - halfWidth) / (sideWidth + 1);
        return (distance >= 1.0) ? 0.0 : (1.0 - distance * distance * (3.0 - 2.0 * Math.max(distance, 0.0)));
    }

    private static boolean isBlocked(Tile tile, int x, int y) {
        for (Layer layer: BLOCKING_LAYERS) {
            if (tile.getBitLayerValue(layer, x, y)) {
                return true;
            }
        }
        return false;
    }

    final float startHeight, endHeight;
    private final Point start, end;
    private final int sideWidth;
    private final boolean raise, lower;
    private final double dx, dy, length, halfWidth;

    private static final double ROUNDING = 1e-9;
}
