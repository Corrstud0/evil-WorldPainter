package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.operations.Symmetry.Turn;
import org.pepsoft.worldpainter.brushes.Brush;

import java.awt.*;
import java.util.List;

import static java.util.Collections.singletonList;
import static java.util.stream.Collectors.toList;

/**
 * An area that the 3D view should highlight, for instance because a tool is about to change it. Immutable.
 */
public final class Highlight {
    /**
     * @param x      The lowest x coordinate, in world coordinates.
     * @param y      The lowest y coordinate, in world coordinates.
     * @param width  The number of columns from west to east.
     * @param height The number of columns from north to south.
     * @param bits   Which columns are part of the area, row by row. Every row starts with a new number, and in every number
     *               the lowest bit comes first.
     */
    public Highlight(int x, int y, int width, int height, int[] bits, Style style) {
        this(x, y, width, height, bits, style, NO_COPIES);
    }

    private Highlight(int x, int y, int width, int height, int[] bits, Style style, List<Turn> turnsBack) {
        if (bits.length != getStride(width) * height) {
            throw new IllegalArgumentException("Wrong length: " + bits.length);
        }
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.bits = bits;
        this.style = style;
        this.turnsBack = turnsBack;
    }

    /**
     * Get the outline of a brush at its current size, with its centre at 0,0.
     */
    public static Highlight of(Brush brush) {
        final int radius = brush.getEffectiveRadius(), size = radius * 2 + 1, stride = getStride(size);
        final int[] bits = new int[stride * size];
        for (int y = 0; y < size; y++) {
            int first = 0, last = size - 1;
            while ((first <= last) && (brush.getFullStrength(first - radius, y - radius) <= 0.0f)) {
                first++;
            }
            while ((last > first) && (brush.getFullStrength(last - radius, y - radius) <= 0.0f)) {
                last--;
            }
            // Leave out any holes in the middle, because only the outline matters
            for (int x = first; x <= last; x++) {
                bits[y * stride + (x >> 5)] |= 1 << (x & 31);
            }
        }
        return new Highlight(-radius, -radius, size, size, bits, Style.BRUSH);
    }

    /**
     * Get the outline of a brush, together with a line between two points, and optionally a circle around the first one
     * through the second one. What is far away from the brush is left out.
     *
     * @param brush    The brush, or {@code null} for only the line.
     * @param location Where the brush is.
     */
    static Highlight of(Brush brush, Point location, Point from, Point to, boolean circle) {
        final Highlight brushHighlight = (brush != null) ? of(brush).move(location.x, location.y) : null;
        final double radius = circle ? from.distance(to) : 0.0;
        final Rectangle area = new Rectangle(from);
        area.add(to);
        area.grow((int) Math.ceil(radius), (int) Math.ceil(radius));
        area.grow(LINE_MARGIN, LINE_MARGIN);
        if (brushHighlight != null) {
            area.add(new Rectangle(brushHighlight.x, brushHighlight.y, brushHighlight.width, brushHighlight.height));
        }
        final Rectangle visible = area.intersection(new Rectangle(location.x - MAX_DISTANCE, location.y - MAX_DISTANCE, MAX_DISTANCE * 2, MAX_DISTANCE * 2));
        if (visible.isEmpty()) {
            return null;
        }
        final Highlight result = new Highlight(visible.x, visible.y, visible.width, visible.height, new int[getStride(visible.width) * visible.height], Style.BRUSH);
        if (brushHighlight != null) {
            for (int y = 0; y < brushHighlight.height; y++) {
                for (int x = 0; x < brushHighlight.width; x++) {
                    if (brushHighlight.containsOriginal(brushHighlight.x + x, brushHighlight.y + y)) {
                        result.set(brushHighlight.x + x, brushHighlight.y + y, 0);
                    }
                }
            }
        }
        final int steps = Math.max(Math.abs(to.x - from.x), Math.abs(to.y - from.y));
        for (int step = 1; step < steps; step++) {
            result.set((int) Math.round(from.x + (to.x - from.x) * (double) step / steps), (int) Math.round(from.y + (to.y - from.y) * (double) step / steps), 1);
        }
        result.set(from.x, from.y, LINE_MARGIN);
        result.set(to.x, to.y, LINE_MARGIN);
        if (circle) {
            final int circleSteps = (int) Math.ceil(radius * 7);
            for (int step = 0; step < circleSteps; step++) {
                final double angle = step * 2 * Math.PI / circleSteps;
                result.set((int) Math.round(from.x + Math.cos(angle) * radius), (int) Math.round(from.y + Math.sin(angle) * radius), 1);
            }
        }
        return result;
    }

    /** Add a square. Only for use while creating a highlight. */
    private void set(int centreX, int centreY, int size) {
        for (int y = Math.max(centreY - size - this.y, 0); y <= Math.min(centreY + size - this.y, height - 1); y++) {
            for (int x = Math.max(centreX - size - this.x, 0); x <= Math.min(centreX + size - this.x, width - 1); x++) {
                bits[y * getStride(width) + (x >> 5)] |= 1 << (x & 31);
            }
        }
    }

    /**
     * Get the same highlight in a different place. This is fast, no matter how large it is.
     */
    public Highlight move(int dx, int dy) {
        return new Highlight(x + dx, y + dy, width, height, bits, style);
    }

    /**
     * Get the same highlight, with copies of it in other places.
     *
     * @param turns Where the copies should be, including the original. At most {@link #MAX_COPIES}.
     */
    public Highlight copy(List<Turn> turns) {
        return (turns.size() > 1) ? new Highlight(x, y, width, height, bits, style, turns.stream().map(Turn::invert).collect(toList())) : this;
    }

    /**
     * Get the same highlight, turned around the column at 0,0.
     *
     * @param turns The number of quarter turns, clockwise.
     */
    public Highlight turn(int turns) {
        Highlight result = this;
        for (int i = 0; i < (turns & 3); i++) {
            result = result.turn();
        }
        return result;
    }

    private Highlight turn() {
        // What was the bottom is on the left now
        final Highlight result = new Highlight(-(y + height - 1), x, height, width, new int[getStride(height) * width], style);
        final int stride = getStride(width), newStride = getStride(height);
        for (int dy = 0; dy < height; dy++) {
            for (int dx = 0; dx < width; dx++) {
                if ((bits[dy * stride + (dx >> 5)] & (1 << (dx & 31))) != 0) {
                    final int newX = height - 1 - dy;
                    result.bits[dx * newStride + (newX >> 5)] |= 1 << (newX & 31);
                }
            }
        }
        return result;
    }

    public boolean contains(int x, int y) {
        for (int i = 0; i < turnsBack.size(); i++) {
            final Turn turn = turnsBack.get(i);
            if (containsOriginal(turn.getX(x, y), turn.getY(x, y))) {
                return true;
            }
        }
        return false;
    }

    private boolean containsOriginal(int x, int y) {
        x -= this.x;
        y -= this.y;
        return (x >= 0) && (y >= 0) && (x < width) && (y < height) && ((bits[y * getStride(width) + (x >> 5)] & (1 << (x & 31))) != 0);
    }

    /** Get how many numbers there are per row. */
    public static int getStride(int width) {
        return (width + 31) >> 5;
    }

    public final int x, y, width, height;
    /** Should not be changed. */
    public final int[] bits;
    public final Style style;
    /** For every copy, including the original: how to get from a location in it to the one in the original. */
    public final List<Turn> turnsBack;

    public static final int MAX_COPIES = 8;
    private static final int LINE_MARGIN = 2, MAX_DISTANCE = 1024;
    private static final List<Turn> NO_COPIES = singletonList(Turn.NONE);

    public enum Style {
        BRUSH, AREA,
        /** An area that can't be changed. */
        PROBLEM
    }
}
