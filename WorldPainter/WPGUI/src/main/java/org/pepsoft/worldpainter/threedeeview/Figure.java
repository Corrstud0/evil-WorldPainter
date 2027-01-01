package org.pepsoft.worldpainter.threedeeview;

import org.pepsoft.worldpainter.sync.ServerView;
import org.pepsoft.worldpainter.sync.ServerView.Posture;
import org.pepsoft.worldpainter.threedeeview.ServerOverlay.Projection;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/**
 * The shape of a player or a camera at some location: a number of boxes or panels, each of which can be turned in any
 * direction. In the coordinates of the 3D view, so with x pointing east, y pointing south and z pointing up.
 */
final class Figure {
    /**
     * @param skin  The skin of a player, or {@code null} to make something up.
     * @param swing How far the arms and legs are moved forward and back, from -1 to 1.
     */
    static Figure create(ServerView.Entity entity, ServerView.Position position, BufferedImage skin, double swing) {
        return entity.camera ? createCamera(position) : createPlayer(entity, position, skin, swing);
    }

    private static Figure createPlayer(ServerView.Entity entity, ServerView.Position position, BufferedImage skin, double swing) {
        final boolean lying = entity.posture == Posture.LYING, sitting = entity.posture == Posture.SITTING, sneaking = entity.posture == Posture.SNEAKING;
        final Figure figure = new Figure();
        final int hash = entity.name.hashCode() * 0x9e3779b1;
        final int shirt = SHIRTS[(hash >>> 8) % SHIRTS.length], trousers = TROUSERS[(hash >>> 20) % TROUSERS.length], hair = HAIR[(hash >>> 26) % HAIR.length];
        Transform body = new Transform(position.x, position.z, position.y, position.scale).turn(position.bodyYaw);
        if (lying) {
            // Swimming, flying or sleeping
            body = body.move(0, 0.3, -0.9).tilt(90);
        } else if (sitting) {
            body = body.move(0, -10 * SCALE, 0);
        }
        // The same proportions as in the game, in which a player consists of 32 pixels
        final double lean = sneaking ? 28 : 0, hip = (sneaking ? 10 : 12) * SCALE, legSwing = swing * 40, armSwing = swing * 35;
        for (int side = -1; side <= 1; side += 2) {
            final Transform leg = body.move(side * 2 * SCALE, hip, sneaking ? (-3 * SCALE) : 0).tilt(sitting ? -80 : (side * legSwing));
            if (skin != null) {
                figure.add(leg, -2, -12, -2, 4, 12, 4, skin, (side < 0) ? 0 : 16, (side < 0) ? 16 : 48, 0, (side < 0) ? 32 : 48);
                continue;
            }
            figure.add(leg, -2, -10, -2, 2, 0, 2, trousers, null);
            figure.add(leg, -2, -12, -2, 2, -10, 2, SHOES, null);
        }
        final Transform torso = body.move(0, hip, sneaking ? (-3 * SCALE) : 0).tilt(lean);
        if (skin != null) {
            figure.add(torso, -4, 0, -2, 8, 12, 4, skin, 16, 16, 16, 32);
        } else {
            figure.add(torso, -4, 0, -2, 4, 12, 2, shirt, null);
        }
        for (int side = -1; side <= 1; side += 2) {
            final Transform arm = torso.move(side * 6 * SCALE, 11 * SCALE, 0).tilt(sitting ? -35 : (-side * armSwing));
            if (skin != null) {
                // Thin arms are still next to the body
                figure.add(arm, (entity.slim && (side < 0)) ? -1 : -2, -11, -2, entity.slim ? 3 : 4, 12, 4, skin, (side < 0) ? 40 : 32, (side < 0) ? 16 : 48, (side < 0) ? 40 : 48, (side < 0) ? 32 : 48);
                continue;
            }
            figure.add(arm, -2, -3, -2, 2, 1, 2, shirt, null);
            figure.add(arm, -2, -11, -2, 2, -3, 2, SKIN, null);
        }
        // The head points in its own direction
        final Transform neck = torso.move(0, 12 * SCALE, 0);
        final Transform head = lying ? neck.tilt(-60) : new Transform(neck.x, neck.y, neck.z, position.scale).turn(position.yaw).tilt(position.pitch);
        if (skin != null) {
            figure.add(head, -4, 0, -4, 8, 8, 8, skin, 0, 0, 32, 0);
        } else {
            figure.add(head, -4, 0, -4, 4, 8, 4, SKIN, new int[] {hair});
        }
        figure.ghost = entity.posture == Posture.SPECTATING;
        return figure;
    }

    private static Figure createCamera(ServerView.Position position) {
        final Figure figure = new Figure();
        final Transform transform = new Transform(position.x, position.z, position.y, 1.0).turn(position.yaw).tilt(position.pitch);
        CameraModel.SIDES.forEach(side -> figure.panels.add(new Panel(transform, side)));
        return figure;
    }

    private void add(Transform transform, double x1, double y1, double z1, double x2, double y2, double z2, int colour, int[] face) {
        final double scale = SCALE * transform.scale;
        boxes.add(new Box(transform, x1 * scale, y1 * scale, z1 * scale, x2 * scale, y2 * scale, z2 * scale, colour, face, null));
    }

    /**
     * Add a part of a player with a skin, and what they wear over it.
     *
     * @param u      The location on the skin, in the usual layout. Likewise for the others.
     * @param outerU The location on the skin of the outer layer.
     */
    private void add(Transform transform, double x, double y, double z, int width, int height, int depth, BufferedImage skin, int u, int v, int outerU, int outerV) {
        final double scale = SCALE * transform.scale;
        for (int layer = 0; layer < 2; layer++) {
            final double margin = (layer == 0) ? 0 : ((height == 8) ? 0.5 : 0.25);
            boxes.add(new Box(transform, (x - margin) * scale, (y - margin) * scale, (z - margin) * scale, (x + width + margin) * scale, (y + height + margin) * scale, (z + depth + margin) * scale,
                    0, null, new Texture(skin, (layer == 0) ? u : outerU, (layer == 0) ? v : outerV, width, height, depth)));
        }
    }

    /**
     * Determine which part of the screen each part is on. Has to be done before tracing any rays.
     *
     * @return The part of the screen that the figure is on, or {@code null} if it can't be seen.
     */
    Rectangle prepare(Projection projection) {
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        final List<Part> parts = new ArrayList<>(boxes);
        parts.addAll(panels);
        for (Part box: parts) {
            box.prepare(projection);
            minX = Math.min(minX, box.minX);
            minY = Math.min(minY, box.minY);
            maxX = Math.max(maxX, box.maxX);
            maxY = Math.max(maxY, box.maxY);
        }
        return projection.getArea(minX, minY, maxX, maxY);
    }

    /**
     * Find what a ray from the camera hits first.
     *
     * @param x      The location on the screen of the ray.
     * @param result The distance will be stored in the first element.
     * @return The colour, or {@code -1} if it doesn't hit anything.
     */
    int trace(double x, double y, double dx, double dy, double dz, double[] result) {
        double nearest = Double.MAX_VALUE;
        int colour = -1;
        for (Box box: boxes) {
            if ((x < box.minX) || (x > box.maxX) || (y < box.minY) || (y > box.maxY)) {
                continue;
            }
            // To the coordinates of the box
            final double[] m = box.transform.matrix;
            final double lx = box.cameraX, ly = box.cameraY, lz = box.cameraZ;
            final double ldx = dx * m[0] + dy * m[1] + dz * m[2], ldy = dx * m[3] + dy * m[4] + dz * m[5], ldz = dx * m[6] + dy * m[7] + dz * m[8];
            double tIn = 0.0, tOut = nearest;
            int axis = -1, exitAxis = -1;
            for (int i = 0; i < 3; i++) {
                final double origin = (i == 0) ? lx : ((i == 1) ? ly : lz), direction = (i == 0) ? ldx : ((i == 1) ? ldy : ldz);
                final double min = box.min[i], max = box.max[i];
                if (Math.abs(direction) < 1e-9) {
                    if ((origin < min) || (origin > max)) {
                        tOut = -1.0;
                    }
                    continue;
                }
                final double tNear = (((direction > 0) ? min : max) - origin) / direction, tFar = (((direction > 0) ? max : min) - origin) / direction;
                if (tNear > tIn) {
                    tIn = tNear;
                    axis = i;
                }
                if (tFar < tOut) {
                    tOut = tFar;
                    exitAxis = i;
                }
            }
            if ((axis == -1) || (tIn >= tOut)) {
                continue;
            }
            double direction = (axis == 0) ? ldx : ((axis == 1) ? ldy : ldz), sign = (direction > 0) ? -1 : 1;
            int boxColour = box.colour;
            if (box.texture != null) {
                boxColour = box.getColour(axis, sign, lx + ldx * tIn, ly + ldy * tIn, lz + ldz * tIn);
                if ((boxColour == -1) && (exitAxis != -1)) {
                    // Through a hole in the clothes the inside of the other side can be seen
                    axis = exitAxis;
                    direction = (axis == 0) ? ldx : ((axis == 1) ? ldy : ldz);
                    sign = (direction > 0) ? 1 : -1;
                    tIn = tOut;
                    boxColour = box.getColour(axis, sign, lx + ldx * tIn, ly + ldy * tIn, lz + ldz * tIn);
                }
                if (boxColour == -1) {
                    continue;
                }
            }
            nearest = tIn;
            if (box.hair != null) {
                boxColour = getHeadColour(box, axis, sign, (lx + ldx * tIn) / box.transform.scale, (ly + ldy * tIn) / box.transform.scale, (lz + ldz * tIn) / box.transform.scale);
            }
            final double nx = m[axis * 3] * sign, ny = m[axis * 3 + 1] * sign, nz = m[axis * 3 + 2] * sign;
            colour = shade(boxColour, getLight(nx, ny, nz));
        }
        for (Panel panel: panels) {
            if ((x < panel.minX) || (x > panel.maxX) || (y < panel.minY) || (y > panel.maxY)) {
                continue;
            }
            final double[] m = panel.transform.matrix, normal = panel.side.normal, corner = panel.side.corner, right = panel.side.right, down = panel.side.down;
            final double ldx = dx * m[0] + dy * m[1] + dz * m[2], ldy = dx * m[3] + dy * m[4] + dz * m[5], ldz = dx * m[6] + dy * m[7] + dz * m[8];
            final double approach = ldx * normal[0] + ldy * normal[1] + ldz * normal[2];
            if (approach > -1e-9) {
                // Seen from behind
                continue;
            }
            final double ox = panel.cameraX - corner[0], oy = panel.cameraY - corner[1], oz = panel.cameraZ - corner[2];
            final double t = -(ox * normal[0] + oy * normal[1] + oz * normal[2]) / approach;
            if ((t <= 0.0) || (t >= nearest)) {
                continue;
            }
            final double px = ox + ldx * t, py = oy + ldy * t, pz = oz + ldz * t;
            final double u = (px * right[0] + py * right[1] + pz * right[2]) / panel.side.rightSquared, v = (px * down[0] + py * down[1] + pz * down[2]) / panel.side.downSquared;
            if ((u < 0.0) || (u > 1.0) || (v < 0.0) || (v > 1.0)) {
                continue;
            }
            final int panelColour = panel.side.getColour(u, v);
            if (panelColour != -1) {
                nearest = t;
                colour = shade(panelColour, panel.light);
            }
        }
        result[0] = nearest;
        return colour;
    }

    /** Hair, eyes and a mouth, so that it can be seen which way they are looking. */
    private static int getHeadColour(Box box, int axis, double sign, double x, double y, double z) {
        final int row = 7 - (int) Math.max(0, Math.min(y / SCALE, 7)), column = (int) Math.max(0, Math.min(x / SCALE + 4, 7)), depth = (int) Math.max(0, Math.min(z / SCALE + 4, 7));
        if (axis == 1) {
            return (sign > 0) ? box.hair[0] : box.colour;
        } else if ((axis == 2) && (sign > 0)) {
            if (row < 2) {
                return box.hair[0];
            } else if (row == 4) {
                return ((column == 1) || (column == 6)) ? 0xffffff : (((column == 2) || (column == 5)) ? 0x3a4a8c : box.colour);
            }
            return ((row == 6) && (column >= 3) && (column <= 4)) ? 0x9a5f4a : box.colour;
        } else if (axis == 2) {
            return (row < 6) ? box.hair[0] : box.colour;
        }
        return ((row < 2) || ((row < 5) && (depth < 4))) ? box.hair[0] : box.colour;
    }

    /** The direction in which a side points determines how light it is, like for blocks. */
    private static double getLight(double nx, double ny, double nz) {
        return nx * nx * 0.65 + ny * ny * 0.8 + nz * nz * ((nz > 0) ? 1.0 : 0.55);
    }

    private static int shade(int colour, double amount) {
        return ((int) (((colour >> 16) & 0xff) * amount) << 16) | ((int) (((colour >> 8) & 0xff) * amount) << 8) | (int) ((colour & 0xff) * amount);
    }

    /** Whether it should be transparent. */
    boolean ghost;
    private final List<Box> boxes = new ArrayList<>();
    private final List<Panel> panels = new ArrayList<>();

    /** The size of a pixel of a player, in blocks. */
    private static final double SCALE = 0.9375 / 16;
    private static final int SKIN = 0xd9a47e, SHOES = 0x4a4a50;
    private static final int[] SHIRTS = {0x2fa8a0, 0xb8433a, 0x3f7fc4, 0x5a9e3c, 0xc98a2c, 0x8a55b5, 0xc4588a, 0xb9b9b4};
    private static final int[] TROUSERS = {0x3b4a94, 0x4b4238, 0x3a3f46, 0x5b6d8a};
    private static final int[] HAIR = {0x3b2616, 0x5e3a1c, 0x1f1a18, 0xb58a45, 0x7a3b1e};
    /** Something flat or box shaped of which it is known where on the screen it is. */
    private abstract static class Part {
        Part(Transform transform) {
            this.transform = transform;
        }

        void prepare(Projection projection) {
            final double[] m = transform.matrix;
            final double rx = projection.camera.x - transform.x, ry = projection.camera.y - transform.y, rz = projection.camera.z - transform.z;
            cameraX = rx * m[0] + ry * m[1] + rz * m[2];
            cameraY = rx * m[3] + ry * m[4] + rz * m[5];
            cameraZ = rx * m[6] + ry * m[7] + rz * m[8];
            minX = minY = Double.MAX_VALUE;
            maxX = maxY = -Double.MAX_VALUE;
            for (double[] corner: getCorners()) {
                final double x = corner[0], y = corner[1], z = corner[2];
                final double[] point = projection.project(transform.x + x * m[0] + y * m[3] + z * m[6], transform.y + x * m[1] + y * m[4] + z * m[7], transform.z + x * m[2] + y * m[5] + z * m[8]);
                if (point == null) {
                    // Partly behind the camera, so it could be anywhere
                    minX = minY = -Double.MAX_VALUE;
                    maxX = maxY = Double.MAX_VALUE;
                    return;
                }
                minX = Math.min(minX, point[0]);
                minY = Math.min(minY, point[1]);
                maxX = Math.max(maxX, point[0]);
                maxY = Math.max(maxY, point[1]);
            }
        }

        abstract double[][] getCorners();

        final Transform transform;
        /** The part of the screen that it is on. */
        double minX, minY, maxX, maxY;
        /** The location of the camera in the coordinates of this part. */
        double cameraX, cameraY, cameraZ;
    }

    /** One side of the model of a camera. */
    private static final class Panel extends Part {
        Panel(Transform transform, CameraModel.Side side) {
            super(transform);
            this.side = side;
            final double[] m = transform.matrix, n = side.normal;
            light = getLight(n[0] * m[0] + n[1] * m[3] + n[2] * m[6], n[0] * m[1] + n[1] * m[4] + n[2] * m[7], n[0] * m[2] + n[1] * m[5] + n[2] * m[8]);
        }

        @Override
        double[][] getCorners() {
            final double[][] corners = new double[4][3];
            for (int i = 0; i < 4; i++) {
                for (int j = 0; j < 3; j++) {
                    corners[i][j] = side.corner[j] + (((i & 1) != 0) ? side.right[j] : 0) + (((i & 2) != 0) ? side.down[j] : 0);
                }
            }
            return corners;
        }

        final CameraModel.Side side;
        final double light;
    }

    private static final class Box extends Part {
        Box(Transform transform, double x1, double y1, double z1, double x2, double y2, double z2, int colour, int[] hair, Texture texture) {
            super(transform);
            this.colour = colour;
            this.hair = hair;
            this.texture = texture;
            min = new double[] {x1, y1, z1};
            max = new double[] {x2, y2, z2};
        }

        @Override
        double[][] getCorners() {
            final double[][] corners = new double[8][];
            for (int i = 0; i < 8; i++) {
                corners[i] = new double[] {((i & 1) == 0) ? min[0] : max[0], ((i & 2) == 0) ? min[1] : max[1], ((i & 4) == 0) ? min[2] : max[2]};
            }
            return corners;
        }

        /**
         * Get the colour of the skin.
         *
         * @param sign Whether it is the side with the highest coordinate along the axis (1) or the lowest one (-1).
         * @return The colour, or {@code -1} if there is nothing there.
         */
        int getColour(int axis, double sign, double x, double y, double z) {
            return texture.getColour(axis, sign > 0, (x - min[0]) / (max[0] - min[0]), (y - min[1]) / (max[1] - min[1]), (z - min[2]) / (max[2] - min[2]));
        }

        final double[] min, max;
        final int colour;
        /** The part of the skin, or {@code null} if it has one colour. */
        final Texture texture;
        /** The colour of the hair if this is a head. */
        final int[] hair;
    }

    /**
     * The part of a skin that belongs to a box, in the layout that the game uses for all creatures.
     */
    private static final class Texture {
        Texture(BufferedImage image, int u, int v, int width, int height, int depth) {
            this.image = image;
            this.u = u;
            this.v = v;
            this.width = width;
            this.height = height;
            this.depth = depth;
        }

        /** Get the colour at a location, from zero to one towards the left, the top and the front, or {@code -1}. */
        int getColour(int axis, boolean highest, double left, double up, double front) {
            final int column, row;
            if (axis == 1) {
                column = u + depth + (highest ? 0 : width) + toPixel(left, width);
                row = v + toPixel(front, depth);
            } else {
                row = v + depth + toPixel(1 - up, height);
                if (axis == 0) {
                    column = highest ? (u + depth + width + toPixel(1 - front, depth)) : (u + toPixel(front, depth));
                } else {
                    column = highest ? (u + depth + toPixel(left, width)) : (u + 2 * depth + width + toPixel(1 - left, width));
                }
            }
            final int pixel = image.getRGB(column, row);
            return ((pixel >>> 24) >= 128) ? (pixel & 0xffffff) : -1;
        }

        private static int toPixel(double location, int size) {
            return Math.max(0, Math.min((int) (location * size), size - 1));
        }

        private final BufferedImage image;
        private final int u, v, width, height, depth;
    }

    /**
     * A location and direction. In its own coordinates x points to the left of the figure, y up and z forward, like in
     * models for the game. Immutable.
     */
    private static final class Transform {
        Transform(double x, double y, double z, double scale) {
            // Facing south, with a yaw of zero: left is east
            this(x, y, z, scale, new double[] {1, 0, 0, 0, 0, 1, 0, 1, 0});
        }

        private Transform(double x, double y, double z, double scale, double[] matrix) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.scale = scale;
            this.matrix = matrix;
        }

        /** Move along its own axes. The distances are for a player of normal size. */
        Transform move(double left, double up, double forward) {
            left *= scale;
            up *= scale;
            forward *= scale;
            return new Transform(x + left * matrix[0] + up * matrix[3] + forward * matrix[6], y + left * matrix[1] + up * matrix[4] + forward * matrix[7], z + left * matrix[2] + up * matrix[5] + forward * matrix[8], scale, matrix);
        }

        /** Turn clockwise, as seen from above. */
        Transform turn(double degrees) {
            return combine(0, 2, degrees);
        }

        /** Bend forward. */
        Transform tilt(double degrees) {
            return combine(1, 2, degrees);
        }

        /** Turn two of the axes: the second one towards the opposite of the first one. */
        private Transform combine(int first, int second, double degrees) {
            final double sin = Math.sin(Math.toRadians(degrees)), cos = Math.cos(Math.toRadians(degrees));
            final double[] result = matrix.clone();
            for (int i = 0; i < 3; i++) {
                final double a = matrix[first * 3 + i], b = matrix[second * 3 + i];
                result[first * 3 + i] = a * cos + b * sin;
                result[second * 3 + i] = b * cos - a * sin;
            }
            return new Transform(x, y, z, scale, result);
        }

        final double x, y, z;
        /** How large everything is compared to normal. */
        final double scale;
        /** Its own axes, in the coordinates of the world. */
        final double[] matrix;
    }
}
