package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Terrain;

import java.util.List;

/**
 * A gradient between two points, from one terrain to another, with any number of others in between. Determines which
 * terrain belongs in which column. For the same column that is always the same one. Immutable.
 */
final class Gradient {
    /**
     * @param onlyBetween Whether to leave everything alone that is not between the points.
     * @param seed        Determines how the terrains are mixed.
     */
    Gradient(List<Terrain> terrains, Shape shape, Transition transition, boolean onlyBetween, long seed,
             int startX, int startY, float startHeight, int endX, int endY, float endHeight) {
        if (terrains.isEmpty()) {
            throw new IllegalArgumentException("No terrains");
        }
        this.terrains = terrains.toArray(new Terrain[0]);
        this.shape = shape;
        this.transition = transition;
        this.onlyBetween = onlyBetween;
        this.seed = seed;
        this.startX = startX;
        this.startY = startY;
        this.startHeight = startHeight;
        dx = endX - startX;
        dy = endY - startY;
        squareLength = dx * dx + dy * dy;
        heightDifference = endHeight - startHeight;
    }

    /** Whether the points are in the same place, as far as this kind of gradient is concerned. */
    boolean isEmpty() {
        return (shape == Shape.HEIGHT) ? (Math.abs(heightDifference) < 0.5) : (squareLength == 0.0);
    }

    /**
     * Get how far a column is from the start (zero) to the end (one). Can also be less or more.
     */
    double getPosition(int x, int y, float height) {
        switch (shape) {
            case LINE:
                return ((x - startX) * dx + (y - startY) * dy) / squareLength;
            case CIRCLE:
                final double distanceX = x - startX, distanceY = y - startY;
                return Math.sqrt((distanceX * distanceX + distanceY * distanceY) / squareLength);
            case HEIGHT:
                return (height - startHeight) / heightDifference;
            default:
                throw new InternalError();
        }
    }

    /**
     * Get the terrain that belongs in a column.
     *
     * @param randomX The coordinates to use for mixing the terrains, which are usually the same as the other ones.
     * @return The terrain, or {@code null} if the column should stay as it is.
     */
    Terrain getTerrain(int x, int y, float height, int randomX, int randomY) {
        final double position = getPosition(x, y, height);
        if (onlyBetween && ((position < 0.0) || (position > 1.0))) {
            return null;
        }
        final double clamped = Math.max(0.0, Math.min(1.0, position));
        if (transition == Transition.BANDS) {
            return terrains[Math.min((int) (clamped * terrains.length), terrains.length - 1)];
        }
        final double scaled = clamped * (terrains.length - 1);
        final int index = Math.min((int) scaled, terrains.length - 1);
        double share = scaled - index;
        if (transition == Transition.SMOOTH) {
            share = share * share * (3 - 2 * share);
        }
        return (getRandom(seed, randomX, randomY) < share) ? terrains[index + 1] : terrains[index];
    }

    /** Get a number from zero (inclusive) to one (exclusive) that is always the same for a column. */
    static float getRandom(long seed, int x, int y) {
        long hash = seed + x * 0x9E3779B97F4A7C15L + y * 0xC2B2AE3D27D4EB4FL;
        hash = (hash ^ (hash >>> 30)) * 0xBF58476D1CE4E5B9L;
        hash = (hash ^ (hash >>> 27)) * 0x94D049BB133111EBL;
        return ((hash ^ (hash >>> 31)) >>> 40) / (float) (1 << 24);
    }

    private final Terrain[] terrains;
    private final Shape shape;
    private final Transition transition;
    private final boolean onlyBetween;
    private final long seed;
    private final int startX, startY;
    private final float startHeight;
    private final double dx, dy, squareLength, heightDifference;

    enum Shape {
        LINE("Straight"), CIRCLE("Circle around the start"), HEIGHT("By height");

        Shape(String name) {
            this.name = name;
        }

        @Override
        public String toString() {
            return name;
        }

        private final String name;
    }

    enum Transition {
        BANDS("Sharp bands"), EVEN("Even mix"), SMOOTH("Smooth mix");

        Transition(String name) {
            this.name = name;
        }

        @Override
        public String toString() {
            return name;
        }

        private final String name;
    }
}
