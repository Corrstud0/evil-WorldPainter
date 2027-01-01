package org.pepsoft.worldpainter.operations;

import java.awt.*;
import java.awt.geom.AffineTransform;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.util.Collections.singletonList;
import static java.util.stream.Collectors.toList;

/**
 * Repeats what a tool does on the other side of a line or around a point. This only keeps track of the settings; the
 * repeating itself is done by {@link MouseOrTabletOperation}. Should only be changed on the event thread.
 */
public final class Symmetry {
    private Symmetry() {
        // Singleton
    }

    public static Symmetry getInstance() {
        return INSTANCE;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        if (enabled != this.enabled) {
            this.enabled = enabled;
            changed();
        }
    }

    public Mode getMode() {
        return mode;
    }

    public void setMode(Mode mode) {
        if (mode != this.mode) {
            this.mode = mode;
            changed();
        }
    }

    /** Get the block in the centre, or if the centre is between blocks the one to the south east of it. */
    public Point getCentre() {
        return new Point(centreX, centreY);
    }

    /** Whether the centre is the corner between four blocks, instead of the middle of one. */
    public boolean isBetweenBlocks() {
        return betweenBlocks;
    }

    public void setCentre(int x, int y, boolean betweenBlocks) {
        if ((x != centreX) || (y != centreY) || (betweenBlocks != this.betweenBlocks)) {
            centreX = x;
            centreY = y;
            this.betweenBlocks = betweenBlocks;
            changed();
        }
    }

    /**
     * Get where everything should be done: always first the original location, followed by the others, if any.
     */
    public List<Turn> getTurns() {
        return turns;
    }

    /**
     * Get where to show the mirrors, or {@code null} if there is no symmetry. Can be invoked on any thread.
     */
    public Lines getLines() {
        return lines;
    }

    /**
     * Get the turn to the one of all the copies of a location, including itself, that should be used for calculating
     * something that has to be the same for all of them, such as noise. It is always the same one.
     */
    public Turn getTurnToSource(int x, int y) {
        final List<Turn> turns = this.turns;
        Turn result = turns.get(0);
        for (int i = 1; i < turns.size(); i++) {
            final Turn turn = turns.get(i);
            final int difference = turn.getX(x, y) - result.getX(x, y);
            if ((difference < 0) || ((difference == 0) && (turn.getY(x, y) < result.getY(x, y)))) {
                result = turn;
            }
        }
        return result;
    }

    public void addListener(Runnable listener) {
        listeners.add(listener);
    }

    public void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    /** Another tool has been selected, with which the mirrors may or may not have to be shown. */
    public void toolChanged() {
        listeners.forEach(Runnable::run);
    }

    private void changed() {
        turns = enabled ? createTurns(mode, centreX, centreY, betweenBlocks) : singletonList(Turn.NONE);
        lines = enabled ? new Lines(mode, centreX + (betweenBlocks ? 0.0 : 0.5), centreY + (betweenBlocks ? 0.0 : 0.5)) : null;
        listeners.forEach(Runnable::run);
    }

    static List<Turn> createTurns(Mode mode, int centreX, int centreY, boolean betweenBlocks) {
        // Twice the location of the centre, so that it is always a whole number. Both are even or both are odd, which is
        // necessary for quarter turns
        final int x = centreX * 2 - (betweenBlocks ? 1 : 0), y = centreY * 2 - (betweenBlocks ? 1 : 0);
        return mode.turns.stream().map(turn -> new Turn(turn.xx, turn.xy, turn.yx, turn.yy,
                (x - turn.xx * x - turn.xy * y) / 2,
                (y - turn.yx * x - turn.yy * y) / 2)).collect(toList());
    }

    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private boolean enabled, betweenBlocks = true;
    private Mode mode = Mode.LEFT_RIGHT;
    private int centreX, centreY;
    private volatile List<Turn> turns = singletonList(Turn.NONE);

    private volatile Lines lines;

    private static final Symmetry INSTANCE = new Symmetry();

    public enum Mode {
        LEFT_RIGHT("Mirror left and right", true, false, Turn.NONE, new Turn(-1, 0, 0, 1)),
        TOP_BOTTOM("Mirror top and bottom", false, true, Turn.NONE, new Turn(1, 0, 0, -1)),
        FOUR_CORNERS("Mirror both ways (4×)", true, true, Turn.NONE, new Turn(-1, 0, 0, 1), new Turn(1, 0, 0, -1), new Turn(-1, 0, 0, -1)),
        HALF_TURN("Turn around the centre (2×)", false, false, Turn.NONE, new Turn(-1, 0, 0, -1)),
        QUARTER_TURNS("Turn around the centre (4×)", false, false, Turn.NONE, new Turn(0, -1, 1, 0), new Turn(-1, 0, 0, -1), new Turn(0, 1, -1, 0)),
        EVERYTHING("Mirror and turn (8×)", true, true, Turn.NONE, new Turn(-1, 0, 0, 1), new Turn(1, 0, 0, -1), new Turn(-1, 0, 0, -1),
                new Turn(0, -1, 1, 0), new Turn(0, 1, -1, 0), new Turn(0, 1, 1, 0), new Turn(0, -1, -1, 0));

        Mode(String description, boolean leftRight, boolean topBottom, Turn... turns) {
            this.description = description;
            this.leftRight = leftRight;
            this.topBottom = topBottom;
            this.turns = List.of(turns);
        }

        /** Whether there is a mirror which runs from north to south. */
        public boolean isLeftRight() {
            return leftRight;
        }

        /** Whether there is a mirror which runs from west to east. */
        public boolean isTopBottom() {
            return topBottom;
        }

        @Override
        public String toString() {
            return description;
        }

        private final String description;
        private final boolean leftRight, topBottom;
        private final List<Turn> turns;
    }

    /**
     * The mirrors, and the centre of them. Immutable.
     */
    public static final class Lines {
        private Lines(Mode mode, double x, double y) {
            this.x = x;
            this.y = y;
            leftRight = mode.isLeftRight();
            topBottom = mode.isTopBottom();
            diagonal = mode == Mode.EVERYTHING;
        }

        /** The location of the centre, where a block goes from its location to one higher. */
        public final double x, y;
        /** Which mirrors there are: from north to south, from west to east, and both diagonals. */
        public final boolean leftRight, topBottom, diagonal;
    }

    /**
     * Calculates from the location of a block where the copy of it is, by mirroring and/or turning it. Immutable.
     */
    public static final class Turn {
        private Turn(int xx, int xy, int yx, int yy) {
            this(xx, xy, yx, yy, 0, 0);
        }

        private Turn(int xx, int xy, int yx, int yy, int dx, int dy) {
            this.xx = xx;
            this.xy = xy;
            this.yx = yx;
            this.yy = yy;
            this.dx = dx;
            this.dy = dy;
        }

        public int getX(int x, int y) {
            return xx * x + xy * y + dx;
        }

        public int getY(int x, int y) {
            return yx * x + yy * y + dy;
        }

        /** Get the turn that puts the copies back in the original location. */
        public Turn invert() {
            return new Turn(xx, yx, xy, yy, -(xx * dx + yx * dy), -(xy * dx + yy * dy));
        }

        /** Get the transform for drawing something, for which a block goes from its location to one higher. */
        public AffineTransform toTransform() {
            return new AffineTransform(xx, yx, xy, yy, dx + (1 - xx - xy) / 2.0, dy + (1 - yx - yy) / 2.0);
        }

        /** How much x and y change for every block to the east and to the south. Always -1, 0 or 1. */
        public final int xx, xy, yx, yy;
        public final int dx, dy;

        public static final Turn NONE = new Turn(1, 0, 0, 1);
    }
}
