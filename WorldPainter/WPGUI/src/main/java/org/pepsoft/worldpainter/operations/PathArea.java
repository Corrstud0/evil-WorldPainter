package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.NoisePattern;
import org.pepsoft.worldpainter.Terrain;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.layers.Layer;
import org.pepsoft.worldpainter.operations.PointsOperation.Node;
import org.pepsoft.worldpainter.painting.Paint;

import java.awt.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

import static org.pepsoft.worldpainter.Constants.*;

/**
 * A strip of ground along a line through a number of points.
 */
final class PathArea extends ConnectedArea {
    PathArea(List<Node> nodes, Settings settings) {
        this.nodes = nodes;
        this.settings = settings;
        halfWidth = settings.width / 2.0;
        sideWidth = (settings.ground == Ground.UNCHANGED) ? 0 : settings.sideWidth;
        line = createLine();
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
        final double reach = halfWidth + sideWidth + settings.unevenness + 1;
        // With an even width the line should run between two columns
        final double shift = ((settings.width & 1) == 0) ? 0.5 : 0.0;
        final int lastPoint = Math.max(line.size() - 1, 1);
        for (int i = 0; i < lastPoint; i++) {
            if (cancelled.getAsBoolean()) {
                return false;
            }
            final double[] from = line.get(i), to = line.get(Math.min(i + 1, line.size() - 1));
            if (! measure(from[0] + shift, from[1] + shift, from[2], to[0] + shift, to[1] + shift, to[2], reach, maxCount)) {
                setIncomplete();
                break;
            }
        }
        for (Map.Entry<Point, Distances> entry: distances.entrySet()) {
            if (cancelled.getAsBoolean()) {
                return false;
            }
            final Tile tile = dimension.getTile(entry.getKey().x, entry.getKey().y);
            if (tile == null) {
                continue;
            }
            final List<Layer> blockingLayers = new ArrayList<>(BLOCKING_LAYERS);
            blockingLayers.removeIf(layer -> ! tile.hasLayer(layer));
            final int worldX = tile.getX() << TILE_SIZE_BITS, worldY = tile.getY() << TILE_SIZE_BITS;
            final float[] squareDistances = entry.getValue().squareDistances;
            for (int index = 0; index < squareDistances.length; index++) {
                if (squareDistances[index] == Float.MAX_VALUE) {
                    continue;
                }
                final int x = index & TILE_SIZE_MASK, y = index >> TILE_SIZE_BITS;
                if (getWeight(getDistance(squareDistances[index], worldX | x, worldY | y)) <= 0.0) {
                    continue;
                }
                boolean blocked = (filter != null) && (filter.modifyStrength(worldX | x, worldY | y, 1.0f) <= 0.0f);
                for (Layer layer: blockingLayers) {
                    blocked |= tile.getBitLayerValue(layer, x, y);
                }
                if (blocked) {
                    this.blocked = true;
                } else if (getCount() >= maxCount) {
                    setIncomplete();
                    return true;
                } else {
                    add(worldX | x, worldY | y);
                }
            }
        }
        return true;
    }

    /**
     * Change the ground.
     *
     * @param terrain What to cover the path with, or {@code null}.
     * @param paint   What to paint on the path, or {@code null}.
     * @return Whether anything may have changed.
     */
    boolean apply(Dimension dimension, Filter filter, Terrain terrain, Paint paint) {
        final float lowest = dimension.getMinHeight(), highest = dimension.getMaxHeight() - 1;
        boolean changed = false;
        final WaterFlow waterFlow = rememberHeights(dimension);
        dimension.setEventsInhibited(true);
        try {
            for (Part part: getParts()) {
                final Tile tile = dimension.getTileForEditing(part.x, part.y);
                final Distances distances = this.distances.get(new Point(part.x, part.y));
                for (int i = part.columns.nextSetBit(0); i >= 0; i = part.columns.nextSetBit(i + 1)) {
                    final int x = i & TILE_SIZE_MASK, y = i >> TILE_SIZE_BITS, worldX = (part.x << TILE_SIZE_BITS) | x, worldY = (part.y << TILE_SIZE_BITS) | y;
                    final double distance = getDistance(distances.squareDistances[i], worldX, worldY);
                    // Has to be determined before anything is changed, because it can depend on that
                    final double strength = (filter != null) ? filter.modifyStrength(worldX, worldY, 1.0f) : 1.0;
                    if (settings.ground != Ground.UNCHANGED) {
                        final float height = tile.getHeight(x, y);
                        final double weight = getWeight(distance) * strength;
                        final double newHeight = (settings.ground == Ground.EVEN) ? (height + (distances.heights[i] - height) * weight) : (height - settings.depth * weight);
                        final float limitedHeight = Math.max(lowest, Math.min((float) newHeight, highest));
                        if (limitedHeight != height) {
                            tile.setHeight(x, y, limitedHeight);
                            changed = true;
                        }
                    }
                    if ((distance <= halfWidth) && (strength >= 0.5)) {
                        if (terrain != null) {
                            tile.setTerrain(x, y, terrain);
                            changed = true;
                        } else if (paint != null) {
                            paint.applyPixel(dimension, worldX, worldY);
                            changed = true;
                        }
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

    /** Get the length of the line in blocks. */
    double getLength() {
        double length = 0.0;
        for (int i = 1; i < line.size(); i++) {
            length += getDistance(line.get(i - 1), line.get(i));
        }
        return length;
    }

    /** Whether there are columns that would have been changed if they were not locked, or excluded by the filter. */
    boolean isBlocked() {
        return blocked;
    }

    @Override
    void paint(Graphics2D g2) {
        PointsOperation.paintNodes(g2, nodes, false, false);
    }

    /**
     * Determine for all columns near a part of the line how far away it is, if that is less than from the previous parts.
     *
     * @return {@code false} if there are too many columns.
     */
    private boolean measure(double x1, double y1, double height1, double x2, double y2, double height2, double reach, int maxCount) {
        final double dx = x2 - x1, dy = y2 - y1, squareLength = dx * dx + dy * dy, squareReach = reach * reach;
        final int firstX = (int) Math.floor(Math.min(x1, x2) - reach), lastX = (int) Math.ceil(Math.max(x1, x2) + reach);
        final int firstY = (int) Math.floor(Math.min(y1, y2) - reach), lastY = (int) Math.ceil(Math.max(y1, y2) + reach);
        for (int tileY = firstY >> TILE_SIZE_BITS; tileY <= lastY >> TILE_SIZE_BITS; tileY++) {
            for (int tileX = firstX >> TILE_SIZE_BITS; tileX <= lastX >> TILE_SIZE_BITS; tileX++) {
                final Distances tile = distances.computeIfAbsent(new Point(tileX, tileY), coords -> new Distances(settings.ground == Ground.EVEN));
                final int worldX = tileX << TILE_SIZE_BITS, worldY = tileY << TILE_SIZE_BITS;
                for (int y = Math.max(firstY, worldY); y <= Math.min(lastY, worldY + TILE_SIZE - 1); y++) {
                    for (int x = Math.max(firstX, worldX); x <= Math.min(lastX, worldX + TILE_SIZE - 1); x++) {
                        final double progress = (squareLength > 0.0) ? Math.max(0.0, Math.min(((x - x1) * dx + (y - y1) * dy) / squareLength, 1.0)) : 0.0;
                        final double offsetX = x - x1 - dx * progress, offsetY = y - y1 - dy * progress, squareDistance = offsetX * offsetX + offsetY * offsetY;
                        final int index = (x & TILE_SIZE_MASK) | ((y & TILE_SIZE_MASK) << TILE_SIZE_BITS);
                        if ((squareDistance <= squareReach) && (squareDistance < tile.squareDistances[index])) {
                            tile.squareDistances[index] = (float) squareDistance;
                            if (tile.heights != null) {
                                tile.heights[index] = (float) (height1 + (height2 - height1) * progress);
                            }
                        }
                    }
                }
            }
        }
        return distances.size() <= (maxCount >> (2 * TILE_SIZE_BITS)) + MAX_EXTRA_TILES;
    }

    /** Get the distance to the line, changed a little if the edges should be uneven. */
    private double getDistance(float squareDistance, int x, int y) {
        return Math.sqrt(squareDistance) + ((settings.unevenness > 0) ? (settings.unevenness * Math.max(-1.0f, Math.min(EDGE_PATTERN.getValue(x, y, 0) * 1.4f, 1.0f))) : 0.0);
    }

    /** Get how much of the change should be applied, from zero to one. */
    private double getWeight(double distance) {
        if (distance <= halfWidth) {
            return 1.0;
        }
        final double side = (distance - halfWidth) / (sideWidth + 1);
        return ((sideWidth == 0) || (side >= 1.0)) ? 0.0 : (1.0 - side * side * (3.0 - 2.0 * side));
    }

    /**
     * Create the line. It consists of points that have an x coordinate, a y coordinate and a height.
     */
    private List<double[]> createLine() {
        final List<double[]> points = new ArrayList<>();
        nodes.forEach(node -> points.add(new double[] {node.x, node.y, node.height}));
        final boolean closed = settings.closed && (points.size() > 2);
        if (points.size() < 2) {
            return points;
        }
        // Wide paths don't need as many points
        final double step = Math.max(1.0, (halfWidth + sideWidth) / 8);
        final List<double[]> line = new ArrayList<>();
        if (settings.curve == Curve.LOOSE) {
            if (closed) {
                points.add(points.get(0));
            }
            double length = 0.0;
            for (int i = 1; i < points.size(); i++) {
                length += getDistance(points.get(i - 1), points.get(i));
            }
            final int steps = Math.max((int) Math.ceil(length / step), 1);
            for (int i = 0; i <= steps; i++) {
                line.add(getBezierPoint(points, i / (double) steps));
            }
            return line;
        }
        final int count = points.size(), parts = closed ? count : (count - 1);
        line.add(points.get(0));
        for (int i = 0; i < parts; i++) {
            final double[] from = points.get(i), to = points.get((i + 1) % count);
            if (settings.curve == Curve.STRAIGHT) {
                line.add(to);
                continue;
            }
            // Outside the ends, continue in the same direction
            final double[] before = ((i > 0) || closed) ? points.get((i + count - 1) % count) : extrapolate(to, from);
            final double[] after = ((i < parts - 1) || closed) ? points.get((i + 2) % count) : extrapolate(from, to);
            final int steps = Math.max((int) Math.ceil(getDistance(from, to) * 1.2 / step), 1);
            for (int j = 1; j <= steps; j++) {
                line.add((j == steps) ? to : getSplinePoint(before, from, to, after, j / (double) steps));
            }
        }
        return line;
    }

    /** Get a point on a centripetal Catmull-Rom spline between the second and third point. */
    private static double[] getSplinePoint(double[] p0, double[] p1, double[] p2, double[] p3, double progress) {
        final double t0 = 0.0, t1 = t0 + getInterval(p0, p1), t2 = t1 + getInterval(p1, p2), t3 = t2 + getInterval(p2, p3), t = t1 + (t2 - t1) * progress;
        final double[] result = new double[3];
        for (int i = 0; i < 3; i++) {
            final double a1 = mix(p0[i], p1[i], t0, t1, t), a2 = mix(p1[i], p2[i], t1, t2, t), a3 = mix(p2[i], p3[i], t2, t3, t);
            result[i] = mix(mix(a1, a2, t0, t2, t), mix(a2, a3, t1, t3, t), t1, t2, t);
        }
        // Don't go higher or lower than the points themselves
        result[2] = Math.max(Math.min(p1[2], p2[2]), Math.min(result[2], Math.max(p1[2], p2[2])));
        return result;
    }

    private static double mix(double a, double b, double from, double to, double t) {
        return a + (b - a) * (t - from) / (to - from);
    }

    private static double getInterval(double[] a, double[] b) {
        return Math.max(Math.sqrt(getDistance(a, b)), 1e-3);
    }

    private static double[] getBezierPoint(List<double[]> points, double progress) {
        final double[][] values = new double[points.size()][];
        Arrays.setAll(values, i -> points.get(i).clone());
        for (int remaining = values.length - 1; remaining > 0; remaining--) {
            for (int i = 0; i < remaining; i++) {
                for (int j = 0; j < 3; j++) {
                    values[i][j] += (values[i + 1][j] - values[i][j]) * progress;
                }
            }
        }
        return values[0];
    }

    private static double[] extrapolate(double[] from, double[] to) {
        return new double[] {2 * to[0] - from[0], 2 * to[1] - from[1], 2 * to[2] - from[2]};
    }

    private static double getDistance(double[] a, double[] b) {
        final double dx = b[0] - a[0], dy = b[1] - a[1];
        return Math.sqrt(dx * dx + dy * dy);
    }

    final List<Node> nodes;
    private final Settings settings;
    private final double halfWidth;
    private final int sideWidth;
    private final List<double[]> line;
    /** By tile. */
    private final Map<Point, Distances> distances = new HashMap<>();
    private boolean blocked;

    private static final NoisePattern EDGE_PATTERN = NoisePattern.parse("type=SIMPLEX;3d=false;scaleX=9;scaleZ=9;octaves=2;seed=7");
    /** A long path only covers a small part of every tile. */
    private static final int MAX_EXTRA_TILES = 600;

    enum Curve {
        SMOOTH("Catmull-Rom spline"), LOOSE("Bezier curve"), STRAIGHT("Straight line");

        Curve(String displayName) {
            this.displayName = displayName;
        }

        @Override
        public String toString() {
            return displayName;
        }

        private final String displayName;
    }

    enum Ground {
        UNCHANGED("Leave as it is"), EVEN("Even out"), DIG("Dig");

        Ground(String displayName) {
            this.displayName = displayName;
        }

        @Override
        public String toString() {
            return displayName;
        }

        private final String displayName;
    }

    static final class Settings {
        Settings(Curve curve, boolean closed, int width, int unevenness, Ground ground, int depth, int sideWidth) {
            this.curve = curve;
            this.closed = closed;
            this.width = width;
            this.unevenness = unevenness;
            this.ground = ground;
            this.depth = depth;
            this.sideWidth = sideWidth;
        }

        final Curve curve;
        final boolean closed;
        final int width, unevenness, depth, sideWidth;
        final Ground ground;
    }

    private static final class Distances {
        Distances(boolean withHeights) {
            Arrays.fill(squareDistances, Float.MAX_VALUE);
            heights = withHeights ? new float[TILE_SIZE * TILE_SIZE] : null;
        }

        final float[] squareDistances = new float[TILE_SIZE * TILE_SIZE], heights;
    }
}
