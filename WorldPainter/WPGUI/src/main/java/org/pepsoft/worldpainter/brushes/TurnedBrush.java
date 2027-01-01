package org.pepsoft.worldpainter.brushes;

import org.pepsoft.worldpainter.operations.Symmetry.Turn;

import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * Another brush that is mirrored and/or turned by quarter turns, for one of the copies that are made when painting
 * symmetrically. Unlike with a {@link RotatedBrush} no new brush is calculated, so that one can be made for every step.
 */
public final class TurnedBrush extends AbstractBrush {
    private TurnedBrush(Brush brush, Turn turn) {
        super(brush.getName());
        this.brush = brush;
        inverse = turn.invert();
        sourceBounds = new Rectangle(brush.getBoundingBox());
        final int x1 = sourceBounds.x, y1 = sourceBounds.y, x2 = x1 + sourceBounds.width - 1, y2 = y1 + sourceBounds.height - 1;
        bounds = new Rectangle(turn.xx * x1 + turn.xy * y1, turn.yx * x1 + turn.yy * y1, 1, 1);
        bounds.add(new Rectangle(turn.xx * x2 + turn.xy * y2, turn.yx * x2 + turn.yy * y2, 1, 1));
    }

    /** Create one copy of a brush, without taking any others into account. */
    public static Brush create(Brush brush, Turn turn) {
        return new TurnedBrush(brush, turn);
    }

    /**
     * Create the brush for every copy.
     *
     * @param x      Where the original brush is.
     * @param y      Where the original brush is.
     * @param shared Whether to make sure that every column is only painted by one of the copies, if they overlap: the one
     *               for which the brush is strongest there. Otherwise, for instance, a hill would be twice as high there.
     */
    public static List<Brush> create(Brush brush, List<Turn> turns, int x, int y, boolean shared) {
        final List<Brush> brushes = new ArrayList<>(turns.size());
        final boolean symmetric = isSymmetric(brush);
        final int size = brush.getEffectiveRadius() * 2;
        for (Turn turn: turns) {
            final TurnedBrush turnedBrush = new TurnedBrush(brush, turn);
            final int copyX = turn.getX(x, y), copyY = turn.getY(x, y);
            if (shared) {
                for (Turn otherTurn: turns) {
                    final int distanceX = copyX - otherTurn.getX(x, y), distanceY = copyY - otherTurn.getY(x, y);
                    if ((otherTurn != turn) && (Math.abs(distanceX) <= size) && (Math.abs(distanceY) <= size)) {
                        turnedBrush.others.add(new Other(otherTurn.invert(), distanceX, distanceY, turns.indexOf(otherTurn) < turns.indexOf(turn)));
                    }
                }
            }
            // The same brush is faster, and round and square brushes look the same after turning them
            brushes.add((turnedBrush.others.isEmpty() && (symmetric || (turn == turns.get(0)))) ? brush : turnedBrush);
        }
        return brushes;
    }

    /** Whether a brush looks the same after mirroring it or turning it by a quarter turn. */
    public static boolean isSymmetric(Brush brush) {
        return (brush instanceof SymmetricBrush) || (brush.getRadius() == 0);
    }

    @Override
    public float getStrength(int dx, int dy) {
        return isForOther(dx, dy) ? 0.0f : get(inverse, dx, dy, false);
    }

    @Override
    public float getFullStrength(int dx, int dy) {
        return isForOther(dx, dy) ? 0.0f : get(inverse, dx, dy, true);
    }

    private boolean isForOther(int dx, int dy) {
        if (others.isEmpty()) {
            return false;
        }
        final float strength = get(inverse, dx, dy, true);
        for (Other other: others) {
            final float otherStrength = get(other.inverse, dx + other.distanceX, dy + other.distanceY, true);
            if (other.first ? ((otherStrength >= strength) && (otherStrength > 0.0f)) : (otherStrength > strength)) {
                return true;
            }
        }
        return false;
    }

    private float get(Turn inverse, int dx, int dy, boolean full) {
        final int x = inverse.xx * dx + inverse.xy * dy, y = inverse.yx * dx + inverse.yy * dy;
        if (! sourceBounds.contains(x, y)) {
            // Not all brushes check this
            return 0.0f;
        }
        return full ? brush.getFullStrength(x, y) : brush.getStrength(x, y);
    }

    @Override
    public int getRadius() {
        return brush.getRadius();
    }

    @Override
    public void setRadius(int radius) {
        if (radius != brush.getRadius()) {
            throw new UnsupportedOperationException();
        }
    }

    @Override
    public int getEffectiveRadius() {
        return brush.getEffectiveRadius();
    }

    @Override
    public Rectangle getBoundingBox() {
        return bounds;
    }

    @Override
    public float getLevel() {
        return brush.getLevel();
    }

    @Override
    public void setLevel(float level) {
        if (level != brush.getLevel()) {
            throw new UnsupportedOperationException();
        }
    }

    @Override
    public BrushShape getBrushShape() {
        return brush.getBrushShape();
    }

    private final Brush brush;
    private final Turn inverse;
    private final Rectangle sourceBounds, bounds;
    private final List<Other> others = new ArrayList<>();

    /** Another copy that overlaps this one. */
    private static final class Other {
        Other(Turn inverse, int distanceX, int distanceY, boolean first) {
            this.inverse = inverse;
            this.distanceX = distanceX;
            this.distanceY = distanceY;
            this.first = first;
        }

        final Turn inverse;
        final int distanceX, distanceY;
        /** Whether it takes precedence if the brushes are equally strong. */
        final boolean first;
    }
}
