package org.pepsoft.worldpainter.threedeeview;

import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.pepsoft.minecraft.Material;

import java.awt.image.BufferedImage;
import java.util.*;
import java.util.List;

/**
 * The exact shape of a kind of block, from the Minecraft installation of the user. It consists of flat rectangles, which can
 * have any orientation. Immutable.
 */
final class BlockModel {
    private BlockModel(List<Quad> quads, boolean plant) {
        this.plant = plant;
        this.quads = quads.toArray(new Quad[0]);
    }

    /**
     * Get the model of a material.
     *
     * @param part   See {@link EntityModel}.
     * @param colour The colour of the material.
     * @return The model, or {@code null} if it is not available, or if the block can be shown just as well as a cube or a plant
     * that consists of two crossed planes, which is faster.
     */
    static BlockModel get(Material material, int part, int shape, int colour) {
        final List<JSONObject> variants = BlockTextures.getVariants(material);
        if (variants.isEmpty()) {
            return null;
        }
        final List<Face> faces = getFaces(variants);
        boolean cross = ! faces.isEmpty();
        for (JSONObject variant: variants) {
            if (! (variant.get("model") instanceof String)) {
                continue;
            }
            final Map<String, String> variables = new HashMap<>();
            final JSONArray elements = BlockTextures.getElements((String) variant.get("model"), variables);
            if (elements != null) {
                for (Object element: elements) {
                    cross &= isCross((JSONObject) element, variant);
                }
            }
        }
        if (faces.isEmpty()) {
            faces.addAll(EntityModel.getFaces(material, part));
            cross = false;
        }
        if (faces.isEmpty() || (faces.size() > MAX_QUADS) || (cross && BlockShapes.isUpright(shape)) || ((shape == BlockShapes.CUBE) && isSimpleCube(faces))) {
            return null;
        }

        final Set<String> textures = new HashSet<>();
        boolean allTinted = true;
        for (Face face: faces) {
            textures.add(face.texture);
            allTinted &= face.tinted;
        }
        // If the block has one texture, stick to the colour that it has on the map, unless that is completely different
        final boolean mapColour = allTinted || ((textures.size() == 1) && (! BlockTextures.isCustomTexture(faces.get(0).texture)) && BlockTextures.isSimilar(faces.get(0).texture, colour));
        final List<Quad> quads = new ArrayList<>();
        for (Face face: faces) {
            final int tint;
            if (face.tinted && (! allTinted)) {
                switch (material.name) {
                    case "minecraft:water_cauldron":
                        tint = WATER_TINT;
                        break;
                    case "minecraft:redstone_wire":
                        tint = colour;
                        break;
                    case "minecraft:grass_block":
                    case "minecraft:pink_petals":
                    case "minecraft:potted_fern":
                    case "minecraft:wildflowers":
                        tint = GRASS_TINT;
                        break;
                    default:
                        // Minecraft ignores it. Mods use it mostly for grass
                        tint = material.namespace.equals("minecraft") ? 0xffffff : GRASS_TINT;
                        break;
                }
            } else {
                tint = face.colour;
            }
            final Quad quad = face.toQuad(mapColour, tint);
            if (quad != null) {
                quads.add(quad);
            }
        }
        final List<Face> text = SignText.getFaces(material, faces);
        if (faces.size() + text.size() <= MAX_QUADS) {
            text.forEach(face -> quads.add(face.toQuad(false, 0xffffff)));
        }
        return quads.isEmpty() ? null : new BlockModel(quads, cross);
    }

    /**
     * Get the sides of which a block consists.
     *
     * @param variants The descriptions of the parts of the block.
     */
    static List<Face> getFaces(List<JSONObject> variants) {
        final List<Face> faces = new ArrayList<>();
        for (JSONObject variant: variants) {
            if (variant.get("model") instanceof String) {
                final Map<String, String> variables = new HashMap<>();
                final JSONArray elements = BlockTextures.getElements((String) variant.get("model"), variables);
                if (elements != null) {
                    for (Object element: elements) {
                        addFaces((JSONObject) element, variant, variables, faces);
                    }
                }
            }
        }
        return faces;
    }

    /** Whether an element is one of the two planes of which most plants consist. */
    private static boolean isCross(JSONObject element, JSONObject variant) {
        final double[] from = getVector(element.get("from")), to = getVector(element.get("to"));
        final Object rotation = element.get("rotation");
        return (rotation instanceof JSONObject) && "y".equals(((JSONObject) rotation).get("axis")) && (Math.abs(getDouble(((JSONObject) rotation).get("angle"))) == 45.0)
                && (from[1] <= 0) && (to[1] >= 16) && (Math.max(to[0] - from[0], to[2] - from[2]) > 14) && (getDouble(variant.get("x")) == 0.0);
    }

    /** Whether a model is a cube of which opposite sides are the same. */
    private static boolean isSimpleCube(List<Face> faces) {
        final Map<Integer, String> sides = new HashMap<>();
        for (Face face: faces) {
            final int side = face.getSide();
            if (side == -1) {
                return false;
            }
            // Something on top of the side, such as the grass on the side of a grass block, is taken care of elsewhere
            sides.putIfAbsent(side, face.texture);
        }
        return (sides.size() == 6) && sides.get(0).equals(sides.get(1)) && sides.get(2).equals(sides.get(3));
    }

    private static void addFaces(JSONObject element, JSONObject variant, Map<String, String> variables, List<Face> result) {
        if (! (element.get("faces") instanceof JSONObject)) {
            return;
        }
        final double[] from = getVector(element.get("from")), to = getVector(element.get("to"));
        for (Object entry: ((JSONObject) element.get("faces")).entrySet()) {
            final String direction = (String) ((Map.Entry<?, ?>) entry).getKey();
            final JSONObject description = (JSONObject) ((Map.Entry<?, ?>) entry).getValue();
            final String texture = BlockTextures.resolve((String) description.get("texture"), variables);
            final int side = DIRECTIONS.indexOf(direction);
            if ((texture == null) || (side == -1)) {
                continue;
            }
            // The corner where the texture starts, and the edges to the right of and below it, as seen from the outside
            final double[] corner, right, below;
            final double width = to[0] - from[0], height = to[1] - from[1], depth = to[2] - from[2];
            double[] uv = (description.get("uv") instanceof JSONArray) ? getVector(description.get("uv")) : null;
            final double[] defaultUV;
            switch (direction) {
                case "up":
                    corner = new double[] {from[0], to[1], from[2]};
                    right = new double[] {width, 0, 0};
                    below = new double[] {0, 0, depth};
                    defaultUV = new double[] {from[0], from[2], to[0], to[2]};
                    break;
                case "down":
                    corner = new double[] {from[0], from[1], to[2]};
                    right = new double[] {width, 0, 0};
                    below = new double[] {0, 0, -depth};
                    defaultUV = new double[] {from[0], 16 - to[2], to[0], 16 - from[2]};
                    break;
                case "north":
                    corner = new double[] {to[0], to[1], from[2]};
                    right = new double[] {-width, 0, 0};
                    below = new double[] {0, -height, 0};
                    defaultUV = new double[] {16 - to[0], 16 - to[1], 16 - from[0], 16 - from[1]};
                    break;
                case "south":
                    corner = new double[] {from[0], to[1], to[2]};
                    right = new double[] {width, 0, 0};
                    below = new double[] {0, -height, 0};
                    defaultUV = new double[] {from[0], 16 - to[1], to[0], 16 - from[1]};
                    break;
                case "west":
                    corner = new double[] {from[0], to[1], from[2]};
                    right = new double[] {0, 0, depth};
                    below = new double[] {0, -height, 0};
                    defaultUV = new double[] {from[2], 16 - to[1], to[2], 16 - from[1]};
                    break;
                default:
                    corner = new double[] {to[0], to[1], to[2]};
                    right = new double[] {0, 0, -depth};
                    below = new double[] {0, -height, 0};
                    defaultUV = new double[] {16 - to[2], 16 - to[1], 16 - from[2], 16 - from[1]};
                    break;
            }
            uv = (uv != null) ? uv : defaultUV;
            final double[] normal = cross(below, right);
            if (length(normal) < 1e-6) {
                continue;
            }
            if (element.get("rotation") instanceof JSONObject) {
                rotate((JSONObject) element.get("rotation"), corner, right, below);
            }
            for (int axis: new int[] {2, 0, 1}) {
                final double angle = -getDouble(variant.get(AXES.get(axis)));
                if (angle != 0) {
                    rotate(corner, CENTRE, axis, angle);
                    rotate(right, ORIGIN, axis, angle);
                    rotate(below, ORIGIN, axis, angle);
                }
            }
            result.add(new Face(corner, right, below, uv, (int) getDouble(description.get("rotation")), texture, description.containsKey("tintindex"),
                    Boolean.TRUE.equals(variant.get("uvlock")), (String) element.get("shade_direction_override"), 0xffffff));
        }
    }

    /** Rotate a face the way an element specifies. */
    private static void rotate(JSONObject rotation, double[] corner, double[] right, double[] below) {
        final double[] origin = getVector(rotation.get("origin")), angles = new double[3];
        if (rotation.get("axis") instanceof String) {
            angles[AXES.indexOf(rotation.get("axis"))] = getDouble(rotation.get("angle"));
        } else {
            for (int axis = 0; axis < 3; axis++) {
                angles[axis] = getDouble(rotation.get(AXES.get(axis)));
            }
        }
        final boolean rescale = Boolean.TRUE.equals(rotation.get("rescale"));
        for (int axis = 0; axis < 3; axis++) {
            if (angles[axis] == 0) {
                continue;
            }
            rotate(corner, origin, axis, angles[axis]);
            rotate(right, ORIGIN, axis, angles[axis]);
            rotate(below, ORIGIN, axis, angles[axis]);
            if (rescale) {
                // Make it reach the sides of the block again
                final double radians = Math.toRadians(angles[axis]), scale = 1.0 / Math.max(Math.abs(Math.cos(radians)), Math.abs(Math.sin(radians)));
                for (int i = 0; i < 3; i++) {
                    if (i != axis) {
                        corner[i] = origin[i] + (corner[i] - origin[i]) * scale;
                        right[i] *= scale;
                        below[i] *= scale;
                    }
                }
            }
        }
    }

    private static void rotate(double[] vector, double[] origin, int axis, double angle) {
        final int i = (axis + 1) % 3, j = (axis + 2) % 3;
        final double cos = Math.cos(Math.toRadians(angle)), sin = Math.sin(Math.toRadians(angle)), a = vector[i] - origin[i], b = vector[j] - origin[j];
        vector[i] = origin[i] + a * cos - b * sin;
        vector[j] = origin[j] + a * sin + b * cos;
    }

    private static double[] cross(double[] a, double[] b) {
        return new double[] {a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    private static double dot(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    private static double length(double[] vector) {
        return Math.sqrt(dot(vector, vector));
    }

    private static double getDouble(Object value) {
        return (value instanceof Number) ? ((Number) value).doubleValue() : 0.0;
    }

    private static double[] getVector(Object array) {
        if (! (array instanceof JSONArray)) {
            return new double[] {8, 8, 8};
        }
        return ((JSONArray) array).stream().mapToDouble(BlockModel::getDouble).toArray();
    }

    final Quad[] quads;
    /** Whether it is a plant that consists of two crossed planes. */
    final boolean plant;

    /** In the order of {@link Face#getSide()}. */
    private static final List<String> DIRECTIONS = Arrays.asList("west", "east", "north", "south", "down", "up"), AXES = Arrays.asList("x", "y", "z");
    private static final double[] ORIGIN = {0, 0, 0}, CENTRE = {8, 8, 8};
    private static final int MAX_QUADS = 255, WATER_TINT = 0x3f76e4;
    static final int GRASS_TINT = 0x71b353;

    /**
     * A side of an element, in the coordinates of Minecraft: Y is up, Z is south, and a block is 16 units wide.
     */
    static final class Face {
        Face(double[] corner, double[] right, double[] below, double[] uv, int rotation, String texture, boolean tinted, boolean uvLock, String shadeDirection, int colour) {
            this.corner = corner;
            this.right = right;
            this.below = below;
            this.uv = uv;
            this.rotation = rotation;
            this.texture = texture;
            this.tinted = tinted;
            this.uvLock = uvLock;
            this.shadeDirection = shadeDirection;
            this.colour = colour;
            image = null;
        }

        /** Create a side with a texture that is not in a file of Minecraft. */
        Face(double[] corner, double[] right, double[] below, double[] uv, BufferedImage image) {
            this.corner = corner;
            this.right = right;
            this.below = below;
            this.uv = uv;
            this.image = image;
            rotation = 0;
            texture = "";
            tinted = uvLock = false;
            shadeDirection = null;
            colour = 0xffffff;
        }

        /**
         * Divide it into pieces with at most 16 by 16 pixels, because that is the highest resolution of a texture. Only for one with an
         * image, and with a texture that has not been turned.
         */
        List<Face> split() {
            final double unit = image.getWidth() / 16.0;
            final int columns = Math.max((int) Math.ceil(Math.abs(uv[2] - uv[0]) * unit / 16 - 0.01), 1), rows = Math.max((int) Math.ceil(Math.abs(uv[3] - uv[1]) * unit / 16 - 0.01), 1);
            final List<Face> result = new ArrayList<>();
            for (int i = 0; i < columns * rows; i++) {
                final double u = (double) (i % columns) / columns, v = (double) (i / columns) / rows;
                final double[] pieceCorner = new double[3], pieceRight = new double[3], pieceBelow = new double[3];
                for (int j = 0; j < 3; j++) {
                    pieceCorner[j] = corner[j] + right[j] * u + below[j] * v;
                    pieceRight[j] = right[j] / columns;
                    pieceBelow[j] = below[j] / rows;
                }
                final double width = (uv[2] - uv[0]) / columns, height = (uv[3] - uv[1]) / rows, left = uv[0] + (i % columns) * width, top = uv[1] + (i / columns) * height;
                result.add(new Face(pieceCorner, pieceRight, pieceBelow, new double[] {left, top, left + width, top + height}, image));
            }
            return result;
        }

        /** Turn it around the centre of the block. */
        void turn(int axis, double angle) {
            rotate(corner, CENTRE, axis, angle);
            rotate(right, ORIGIN, axis, angle);
            rotate(below, ORIGIN, axis, angle);
        }

        /** Get the direction in which it points. */
        private double[] getNormal() {
            final double[] normal = cross(below, right);
            final double length = length(normal);
            return new double[] {normal[0] / length, normal[1] / length, normal[2] / length};
        }

        /** Get the side of the block that this face covers completely, or -1 if there is none. */
        int getSide() {
            final double[] normal = getNormal();
            for (int axis = 0; axis < 3; axis++) {
                if (Math.abs(normal[axis]) > 0.999) {
                    final int side = SIDES[axis] + ((normal[axis] > 0) ? 1 : 0);
                    final boolean outside = Math.abs(corner[axis] - ((normal[axis] > 0) ? 16 : 0)) < 0.01;
                    return (outside && (Math.abs(length(right) * length(below) - 256) < 0.01)) ? side : -1;
                }
            }
            return -1;
        }

        Quad toQuad(boolean mapColour, int tint) {
            final double[] normal = getNormal();
            // The part of the texture as a function of the location on the face, from zero to one in both directions
            double[] start = {uv[0], uv[1]}, alongRight = {uv[2] - uv[0], 0}, alongBelow = {0, uv[3] - uv[1]};
            for (int i = 0; i < ((rotation / 90) & 3); i++) {
                // A clockwise quarter turn
                final double[] previousRight = alongRight, previousBelow = alongBelow;
                start = new double[] {start[0] + previousBelow[0], start[1] + previousBelow[1]};
                alongRight = new double[] {-previousBelow[0], -previousBelow[1]};
                alongBelow = previousRight;
            }
            final int axis = (Math.abs(normal[0]) > 0.999) ? 0 : ((Math.abs(normal[1]) > 0.999) ? 1 : ((Math.abs(normal[2]) > 0.999) ? 2 : -1));
            if (uvLock && (axis != -1)) {
                // The texture stays in place when the block is turned
                start = getLockedUV(corner, axis, normal[axis] > 0);
                alongRight = getLockedUV(add(corner, right), axis, normal[axis] > 0);
                alongBelow = getLockedUV(add(corner, below), axis, normal[axis] > 0);
                for (int i = 0; i < 2; i++) {
                    alongRight[i] -= start[i];
                    alongBelow[i] -= start[i];
                }
            }
            // The part of the texture that is used
            final double u1 = Math.min(start[0], Math.min(start[0] + alongRight[0] + alongBelow[0], Math.min(start[0] + alongRight[0], start[0] + alongBelow[0])));
            final double v1 = Math.min(start[1], Math.min(start[1] + alongRight[1] + alongBelow[1], Math.min(start[1] + alongRight[1], start[1] + alongBelow[1])));
            final double[] region = {u1, v1, u1 + Math.abs(alongRight[0]) + Math.abs(alongBelow[0]), v1 + Math.abs(alongRight[1]) + Math.abs(alongBelow[1])};
            final BlockTextures.Texture pixels = (image != null) ? BlockTextures.getImageTexture(image, region) : BlockTextures.getModelTexture(texture, region, mapColour, tint);
            if (pixels == null) {
                return null;
            }

            final float[] data = new float[Quad.LENGTH];
            putPlane(data, 0, normal, corner);
            putPlane(data, 4, getInverse(right, below), corner);
            putPlane(data, 8, getInverse(below, right), corner);
            for (int i = 0; i < 2; i++) {
                final double size = pixels.isPart() ? Math.max(region[i + 2] - region[i], 1e-3) : 16.0, first = pixels.isPart() ? region[i] : 0.0;
                data[12 + i * 3] = (float) ((start[i] - first) / size);
                data[13 + i * 3] = (float) (alongRight[i] / size);
                data[14 + i * 3] = (float) (alongBelow[i] / size);
            }
            float shade = (float) (normal[0] * normal[0] * PerspectiveRenderer.SHADE_EAST_WEST + normal[2] * normal[2] * PerspectiveRenderer.SHADE_NORTH_SOUTH
                    + normal[1] * normal[1] * ((normal[1] > 0) ? 1.0f : PerspectiveRenderer.SHADE_BOTTOM));
            if ("up".equals(shadeDirection) && (normal[1] < 0.9)) {
                // Plants
                shade = 0.92f;
            }
            data[18] = shade;
            final int face;
            if (Math.abs(normal[1]) > 0.7) {
                face = (normal[1] > 0) ? BlockTextures.FACE_TOP : BlockTextures.FACE_BOTTOM;
            } else {
                face = (axis == 0) ? BlockTextures.FACE_EAST_WEST : ((axis == 2) ? BlockTextures.FACE_NORTH_SOUTH : BlockTextures.FACE_PLANT);
            }
            // The scale of the texture relative to a normal one, on which the resolution to use depends
            final double used = pixels.isPart() ? 16.0 : (region[2] - region[0]);
            data[19] = (float) (used / Math.max((alongRight[0] != 0) ? length(right) : length(below), 0.1));
            return new Quad(data, pixels, face, pixels.isMostlyOpaque(region));
        }

        /** Get the location on the texture of a point on a side of the block, for a block that has not been turned. */
        private static double[] getLockedUV(double[] point, int axis, boolean positive) {
            switch (axis) {
                case 0:
                    return new double[] {positive ? (16 - point[2]) : point[2], 16 - point[1]};
                case 1:
                    return new double[] {point[0], positive ? point[2] : (16 - point[2])};
                default:
                    return new double[] {positive ? point[0] : (16 - point[0]), 16 - point[1]};
            }
        }

        private static double[] add(double[] a, double[] b) {
            return new double[] {a[0] + b[0], a[1] + b[1], a[2] + b[2]};
        }

        /** Get the vector of which the dot product with a location goes from zero to one along the edge. */
        private static double[] getInverse(double[] edge, double[] otherEdge) {
            // The edges are perpendicular, except after rescaling
            final double[] normal = cross(edge, otherEdge), result = cross(otherEdge, normal);
            final double size = dot(result, edge);
            return new double[] {result[0] / size, result[1] / size, result[2] / size};
        }

        /** Store a function of the location in the coordinates of the renderers: X is east, Y is south, Z is up. */
        private static void putPlane(float[] data, int offset, double[] vector, double[] origin) {
            final boolean unit = offset == 0;
            final double scale = unit ? 1.0 : 16.0;
            data[offset] = (float) (vector[0] * scale);
            data[offset + 1] = (float) (vector[2] * scale);
            data[offset + 2] = (float) (vector[1] * scale);
            data[offset + 3] = (float) (-dot(vector, origin) * scale / 16.0);
        }

        final double[] corner, right, below;
        private final double[] uv;
        private final int rotation;
        private final boolean uvLock;
        private final String shadeDirection;
        final String texture;
        final boolean tinted;
        /** The colour by which to multiply the texture. */
        final int colour;
        /** The texture if it is not in a file of Minecraft, or {@code null}. */
        private final BufferedImage image;

        /** Per axis (X, Y and Z in Minecraft) the number of the first of the two sides. */
        private static final int[] SIDES = {0, 4, 2};
    }

    /**
     * A rectangle with a texture. Only the front of it can be seen.
     */
    static final class Quad {
        Quad(float[] data, BlockTextures.Texture texture, int face, boolean castsShadow) {
            this.data = data;
            this.texture = texture;
            this.face = face;
            this.castsShadow = castsShadow;
        }

        /**
         * The numbers that the renderers need, all as a function of the location in the block (from zero to one):
         * <ul><li>0 to 3: the normal, and the distance of the plane
         * <li>4 to 7 and 8 to 11: how far along the first and second edge it is, from zero to one
         * <li>12 to 14 and 15 to 17: the horizontal and vertical location on the texture as a function of the previous two
         * <li>18: the brightness
         * <li>19: the scale of the texture</ul>
         */
        final float[] data;
        final BlockTextures.Texture texture;
        /** What kind of side it is most like, for the shadows. */
        final int face;
        final boolean castsShadow;

        static final int LENGTH = 20;
    }
}
