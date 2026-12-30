package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.brushes.Brush;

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
        if (bits.length != getStride(width) * height) {
            throw new IllegalArgumentException("Wrong length: " + bits.length);
        }
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
        this.bits = bits;
        this.style = style;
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
     * Get the same highlight in a different place. This is fast, no matter how large it is.
     */
    public Highlight move(int dx, int dy) {
        return new Highlight(x + dx, y + dy, width, height, bits, style);
    }

    public boolean contains(int x, int y) {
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

    public enum Style {
        BRUSH, AREA,
        /** An area that can't be changed. */
        PROBLEM
    }
}
