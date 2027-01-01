package org.pepsoft.worldpainter.operations;

import java.awt.*;
import java.util.List;

/**
 * Everything inside a line that the user has drawn, including the line itself.
 */
final class Outline extends ConnectedArea {
    /**
     * @param points The points that the line goes through. It is closed automatically.
     * @param bounds What is outside of this is left out.
     */
    Outline(List<Point> points, Rectangle bounds) {
        for (int i = 0; i < points.size(); i++) {
            addLine(points.get(i), points.get((i + 1) % points.size()), bounds);
        }
        if (points.size() > 2) {
            addInside(points, bounds);
        }
    }

    private void addLine(Point from, Point to, Rectangle bounds) {
        final int steps = Math.max(Math.max(Math.abs(to.x - from.x), Math.abs(to.y - from.y)), 1);
        for (int step = 0; step <= steps; step++) {
            final int x = (int) Math.round(from.x + (to.x - from.x) * (double) step / steps), y = (int) Math.round(from.y + (to.y - from.y) * (double) step / steps);
            if (bounds.contains(x, y)) {
                addRow(x, x, y);
            }
        }
    }

    /** Add what is inside, row by row. Where the line crosses itself everything that it goes around is inside. */
    private void addInside(List<Point> points, Rectangle bounds) {
        final int height = bounds.height;
        // First count how often the line crosses every row
        final int[] starts = new int[height + 1];
        for (int i = 0; i < points.size(); i++) {
            final Point from = points.get(i), to = points.get((i + 1) % points.size());
            for (int row = getFirstRow(from, to, bounds); row < getLastRow(from, to, bounds); row++) {
                starts[row + 1]++;
            }
        }
        for (int row = 0; row < height; row++) {
            starts[row + 1] += starts[row];
        }
        final double[] crossings = new double[starts[height]];
        final int[] directions = new int[starts[height]], counts = new int[height];
        for (int i = 0; i < points.size(); i++) {
            final Point from = points.get(i), to = points.get((i + 1) % points.size());
            for (int row = getFirstRow(from, to, bounds); row < getLastRow(from, to, bounds); row++) {
                final double x = from.x + (to.x - from.x) * (double) (bounds.y + row - from.y) / (to.y - from.y);
                // Keep them in order from west to east
                int index = starts[row] + counts[row]++;
                while ((index > starts[row]) && (crossings[index - 1] > x)) {
                    crossings[index] = crossings[index - 1];
                    directions[index] = directions[index - 1];
                    index--;
                }
                crossings[index] = x;
                directions[index] = (to.y > from.y) ? 1 : -1;
            }
        }
        for (int row = 0; row < height; row++) {
            int winding = 0;
            for (int i = starts[row]; i < starts[row + 1] - 1; i++) {
                winding += directions[i];
                if (winding != 0) {
                    final int x1 = Math.max((int) Math.ceil(crossings[i]), bounds.x), x2 = Math.min((int) Math.floor(crossings[i + 1]), bounds.x + bounds.width - 1);
                    if (x1 <= x2) {
                        addRow(x1, x2, bounds.y + row);
                    }
                }
            }
        }
    }

    private static int getFirstRow(Point from, Point to, Rectangle bounds) {
        return Math.max(Math.min(from.y, to.y) - bounds.y, 0);
    }

    /** Exclusive, so that a row that goes exactly through a point is not crossed twice. */
    private static int getLastRow(Point from, Point to, Rectangle bounds) {
        return Math.min(Math.max(from.y, to.y) - bounds.y, bounds.height);
    }
}
