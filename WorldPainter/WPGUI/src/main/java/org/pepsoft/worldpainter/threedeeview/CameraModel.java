package org.pepsoft.worldpainter.threedeeview;

import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * The model of a camera, with its texture. In blocks, with the camera at the origin; x points to the left of the camera, y
 * up and z forward.
 */
final class CameraModel {
    private CameraModel() {
        // Prevent instantiation
    }

    private static List<Side> load() {
        final List<Side> sides = new ArrayList<>();
        try (InputStream textureIn = CameraModel.class.getResourceAsStream("camera.png"); BufferedReader in = new BufferedReader(new InputStreamReader(CameraModel.class.getResourceAsStream("camera.txt"), UTF_8))) {
            final BufferedImage texture = ImageIO.read(textureIn);
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                if (! line.startsWith("#")) {
                    addPart(line.trim().split(" +"), texture, sides);
                }
            }
        } catch (IOException | RuntimeException e) {
            // Not worth not showing anything else for
            LoggerFactory.getLogger(CameraModel.class).error("Could not load the model of the camera", e);
        }
        return Collections.unmodifiableList(sides);
    }

    private static void addPart(String[] parts, BufferedImage texture, List<Side> sides) {
        final double[] n = new double[12];
        for (int i = 0; i < 12; i++) {
            n[i] = Double.parseDouble(parts[i]);
        }
        final double x1 = n[0], y1 = n[1], z1 = n[2], x2 = n[3], y2 = n[4], z2 = n[5];
        // Of each side the corner where its part of the texture starts, and those to the right of and below it, in the order
        // north, east, south, west, up, down. The same as in Minecraft
        final double[][][] corners = {
                {{x2, y2, z1}, {x1, y2, z1}, {x2, y1, z1}},
                {{x2, y2, z2}, {x2, y2, z1}, {x2, y1, z2}},
                {{x1, y2, z2}, {x2, y2, z2}, {x1, y1, z2}},
                {{x1, y2, z1}, {x1, y2, z2}, {x1, y1, z1}},
                {{x1, y2, z1}, {x2, y2, z1}, {x1, y2, z2}},
                {{x1, y1, z2}, {x2, y1, z2}, {x1, y1, z1}}};
        int index = 12;
        for (double[][] side: corners) {
            if (parts[index].equals("-")) {
                index++;
                continue;
            }
            final int[] uv = new int[4];
            for (int i = 0; i < 4; i++) {
                uv[i] = Integer.parseInt(parts[index++]);
            }
            if ((uv[0] == uv[2]) || (uv[1] == uv[3])) {
                // The edge of something flat
                continue;
            }
            for (double[] corner: side) {
                rotate(corner, n);
            }
            sides.add(new Side(side[0], subtract(side[1], side[0]), subtract(side[2], side[0]), texture.getSubimage(uv[0], uv[1], uv[2] - uv[0], uv[3] - uv[1])));
        }
    }

    /** Turn a point around the origin of the part, first around the x axis and last around the z axis, and convert it to blocks. */
    private static void rotate(double[] point, double[] part) {
        for (int i = 0; i < 3; i++) {
            point[i] -= part[6 + i];
        }
        for (int axis = 0; axis < 3; axis++) {
            final double angle = Math.toRadians(part[9 + axis]), sin = Math.sin(angle), cos = Math.cos(angle);
            final int first = (axis + 1) % 3, second = (axis + 2) % 3;
            final double a = point[first], b = point[second];
            point[first] = a * cos - b * sin;
            point[second] = a * sin + b * cos;
        }
        for (int i = 0; i < 3; i++) {
            point[i] = (point[i] + part[6 + i] - ORIGIN[i]) * SCALE;
        }
    }

    private static double[] subtract(double[] a, double[] b) {
        return new double[] {a[0] - b[0], a[1] - b[1], a[2] - b[2]};
    }

    /** The size of a pixel of the model, in blocks. The plugin uses the same. */
    private static final double SCALE = 1.4 / 16;
    /** The middle of the front of the body, in which the lens is. */
    private static final double[] ORIGIN = {7, 4, 12};

    static final List<Side> SIDES = load();

    /**
     * One side of a part of the model, which can only be seen from the front.
     */
    static final class Side {
        Side(double[] corner, double[] right, double[] down, BufferedImage texture) {
            this.corner = corner;
            this.right = right;
            this.down = down;
            width = texture.getWidth();
            height = texture.getHeight();
            colours = texture.getRGB(0, 0, width, height, null, 0, width);
            final double x = down[1] * right[2] - down[2] * right[1], y = down[2] * right[0] - down[0] * right[2], z = down[0] * right[1] - down[1] * right[0], length = Math.sqrt(x * x + y * y + z * z);
            normal = new double[] {x / length, y / length, z / length};
            rightSquared = right[0] * right[0] + right[1] * right[1] + right[2] * right[2];
            downSquared = down[0] * down[0] + down[1] * down[1] + down[2] * down[2];
        }

        /**
         * Get the colour at a location, from 0 to 1 in each direction, or {@code -1} if it is transparent there.
         */
        int getColour(double u, double v) {
            final int colour = colours[Math.min((int) (u * width), width - 1) + Math.min((int) (v * height), height - 1) * width];
            return ((colour >>> 24) >= 128) ? (colour & 0xffffff) : -1;
        }

        /** The top left corner, and from there to the top right and the bottom left ones. */
        final double[] corner, right, down;
        /** Points towards where it can be seen from. */
        final double[] normal;
        final double rightSquared, downSquared;
        private final int width, height;
        private final int[] colours;
    }
}
