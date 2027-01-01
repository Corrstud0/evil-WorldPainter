package org.pepsoft.worldpainter.brushes;

import java.awt.*;
import java.awt.geom.Path2D;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * The outline of the part of a brush that does something, for showing on the map where it will be used. Immutable.
 */
public final class BrushOutline {
    public BrushOutline(Brush brush) {
        this.brush = brush;
        radius = brush.getRadius();
        final int effectiveRadius = brush.getEffectiveRadius();
        // With large brushes single blocks can't be seen anyway, and would make it slow
        final int cellSize = (effectiveRadius * 2 + MAX_CELLS) / MAX_CELLS, size = (effectiveRadius * 2 + cellSize) / cellSize;
        // With an empty edge around it
        final boolean[][] cells = new boolean[size + 2][size + 2];
        for (int y = -effectiveRadius; y <= effectiveRadius; y++) {
            for (int x = -effectiveRadius; x <= effectiveRadius; x++) {
                if (brush.getFullStrength(x, y) >= THRESHOLD) {
                    cells[(x + effectiveRadius) / cellSize + 1][(y + effectiveRadius) / cellSize + 1] = true;
                }
            }
        }
        final boolean[][] outside = findOutside(cells);
        final Path2D.Float path = new Path2D.Float();
        for (int y = 1; y <= size + 1; y++) {
            addLines(path, outside, y, true, cellSize, effectiveRadius);
            addLines(path, outside, y, false, cellSize, effectiveRadius);
        }
        int count = 0;
        for (int y = 1; y <= size; y++) {
            for (int x = 1; x <= size; x++) {
                if (! outside[x][y]) {
                    count++;
                }
            }
        }
        empty = count == 0;
        shape = path;
        final Rectangle bounds = path.getBounds();
        rectangular = (count > 0) && (count * cellSize * cellSize >= 0.95f * bounds.width * bounds.height);
    }

    /** Whether this is still the outline of a brush. Its size can have been changed. */
    public boolean isFor(Brush brush) {
        return (brush == this.brush) && (brush.getRadius() == radius);
    }

    /** Get the outline relative to the top left corner of the block in the centre of the brush. */
    public Shape getShape() {
        return shape;
    }

    /** Whether the shape is or looks like a rectangle, so that it is not clear how it is turned. */
    public boolean isRectangular() {
        return rectangular;
    }

    public boolean isEmpty() {
        return empty;
    }

    /** Find everything that is not part of the brush and not a hole in it. */
    private static boolean[][] findOutside(boolean[][] cells) {
        final int size = cells.length;
        final boolean[][] outside = new boolean[size][size];
        final Deque<Point> queue = new ArrayDeque<>();
        outside[0][0] = true;
        queue.add(new Point(0, 0));
        while (! queue.isEmpty()) {
            final Point cell = queue.remove();
            for (int i = 0; i < 4; i++) {
                final int x = cell.x + ((i == 0) ? -1 : ((i == 1) ? 1 : 0)), y = cell.y + ((i == 2) ? -1 : ((i == 3) ? 1 : 0));
                if ((x >= 0) && (y >= 0) && (x < size) && (y < size) && (! outside[x][y]) && (! cells[x][y])) {
                    outside[x][y] = true;
                    queue.add(new Point(x, y));
                }
            }
        }
        return outside;
    }

    /** Add the lines between two rows or columns, as long as possible. */
    private static void addLines(Path2D.Float path, boolean[][] outside, int index, boolean horizontal, int cellSize, int radius) {
        final int size = outside.length, offset = -radius - cellSize, position = Math.min(index * cellSize + offset, radius + 1);
        int start = -1;
        for (int i = 0; i < size; i++) {
            final boolean line = (i < size - 1) && (horizontal ? (outside[i][index - 1] != outside[i][index]) : (outside[index - 1][i] != outside[index][i]));
            if (line && (start < 0)) {
                start = i;
            } else if ((! line) && (start >= 0)) {
                final int from = start * cellSize + offset, to = Math.min(i * cellSize + offset, radius + 1);
                path.moveTo(horizontal ? from : position, horizontal ? position : from);
                path.lineTo(horizontal ? to : position, horizontal ? position : to);
                start = -1;
            }
        }
    }

    private final Brush brush;
    private final int radius;
    private final Shape shape;
    private final boolean rectangular, empty;

    /** Less than this can't be seen in the result. */
    private static final float THRESHOLD = 0.02f;
    private static final int MAX_CELLS = 128;
}
