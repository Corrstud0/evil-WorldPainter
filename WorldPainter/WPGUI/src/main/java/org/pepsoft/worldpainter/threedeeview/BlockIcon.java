package org.pepsoft.worldpainter.threedeeview;

import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.pepsoft.minecraft.Material;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.util.*;

/**
 * Creates small pictures of blocks, the way they look in the inventory of the player.
 */
final class BlockIcon {
    private BlockIcon() {
        // Prevent instantiation
    }

    /**
     * Create a picture of a block.
     *
     * @param size The width and height of the picture.
     * @return The picture, or {@code null} if it is not known what the block looks like.
     */
    static BufferedImage create(Material material, int size) {
        synchronized (BlockTextures.class) {
            if ((! BlockTextures.isLoaded()) || (material.namespace == null)) {
                return null;
            }
            try {
                final BufferedImage image = createFromItem(material, size);
                return (image != null) ? image : createFromBlock(material, size);
            } catch (RuntimeException e) {
                logger.warn("Could not create a picture of {}", material, e);
                return null;
            }
        }
    }

    /** Create the picture that the game uses for the item with which the block is placed. */
    private static BufferedImage createFromItem(Material material, int size) {
        for (String id: getItems(material)) {
            final JSONObject item = BlockTextures.getJson("items", id);
            final JSONObject description = (item != null) ? getModel(item.get("model")) : null;
            final String model;
            if (description != null) {
                model = (String) description.get("model");
            } else if ((item == null) && (BlockTextures.getJson("models/item", id) != null)) {
                // The way it was done before Minecraft 1.21.4
                model = id.substring(0, id.indexOf(':') + 1) + "item/" + id.substring(id.indexOf(':') + 1);
            } else {
                continue;
            }
            final Object tints = (description != null) ? description.get("tints") : null;
            final Map<String, String> variables = new HashMap<>();
            final JSONArray elements = BlockTextures.getElements(model, variables);
            final BufferedImage image;
            if (elements != null) {
                final JSONObject variant = new JSONObject();
                variant.put("model", model);
                image = paint(BlockModel.getFaces(Collections.singletonList(variant)), getTint(tints, 0), getDisplay(model), size);
            } else {
                image = paintLayers(variables, tints, size);
            }
            if (image != null) {
                return image;
            }
        }
        return null;
    }

    /** Create a picture of the block itself, for blocks which have no item, or an item with a special shape. */
    private static BufferedImage createFromBlock(Material material, int size) {
        // So that you see the front
        final Material block = (material.getProperty("facing") != null) ? material.withProperty("facing", "north") : material;
        List<BlockModel.Face> faces = BlockModel.getFaces(BlockTextures.getVariants(block));
        if (faces.isEmpty()) {
            faces = EntityModel.getFaces(block, 0);
        }
        return paint(faces, BlockModel.GRASS_TINT, null, size);
    }

    /** Get the names of the items that a block may have. */
    private static Collection<String> getItems(Material material) {
        final Set<String> items = new LinkedHashSet<>();
        items.add(ITEMS.containsKey(material.name) ? ITEMS.get(material.name) : material.name);
        items.add(material.name.replace("wall_", ""));
        items.add(material.name.replaceAll("_plant$", ""));
        return items;
    }

    /** Find the normal model in the description of an item, which can depend on all kinds of things. */
    private static JSONObject getModel(Object description) {
        for (int i = 0; (i < 10) && (description instanceof JSONObject); i++) {
            final JSONObject object = (JSONObject) description;
            if (object.get("model") instanceof String) {
                return object;
            }
            description = null;
            for (String key: new String[] {"fallback", "on_false"}) {
                if (object.get(key) instanceof JSONObject) {
                    description = object.get(key);
                    break;
                }
            }
            for (String key: new String[] {"cases", "entries", "models"}) {
                if ((description == null) && (object.get(key) instanceof JSONArray) && (! ((JSONArray) object.get(key)).isEmpty())) {
                    description = ((JSONArray) object.get(key)).get(0);
                    if ((! key.equals("models")) && (description instanceof JSONObject)) {
                        description = ((JSONObject) description).get("model");
                    }
                }
            }
        }
        return null;
    }

    /** Get the colour by which to multiply the parts of a model with a particular number. */
    private static int getTint(Object tints, int index) {
        if (! (tints instanceof JSONArray)) {
            return BlockModel.GRASS_TINT;
        }
        final Object tint = (index < ((JSONArray) tints).size()) ? ((JSONArray) tints).get(index) : null;
        if (! (tint instanceof JSONObject)) {
            return 0xffffff;
        }
        final Object value = ((JSONObject) tint).getOrDefault("value", ((JSONObject) tint).get("default"));
        return (value instanceof Number) ? (((Number) value).intValue() & 0xffffff) : BlockModel.GRASS_TINT;
    }

    /** Find out how a model is placed in the inventory, or {@code null} if that is not specified. */
    private static JSONObject getDisplay(String modelName) {
        for (int i = 0; (i < 20) && (modelName != null); i++) {
            final JSONObject model = BlockTextures.getJson("models", modelName);
            if (model == null) {
                break;
            }
            if ((model.get("display") instanceof JSONObject) && (((JSONObject) model.get("display")).get("gui") instanceof JSONObject)) {
                return (JSONObject) ((JSONObject) model.get("display")).get("gui");
            }
            modelName = (model.get("parent") instanceof String) ? (String) model.get("parent") : null;
        }
        return null;
    }

    /** Paint a flat item. */
    private static BufferedImage paintLayers(Map<String, String> variables, Object tints, int size) {
        BufferedImage result = null;
        for (int layer = 0; layer < 5; layer++) {
            final String name = BlockTextures.resolve("#layer" + layer, variables);
            final BufferedImage texture = (name != null) ? BlockTextures.getImage(name) : null;
            if (texture == null) {
                break;
            }
            final int tint = (tints instanceof JSONArray) ? getTint(tints, layer) : 0xffffff, width = texture.getWidth();
            if (result == null) {
                result = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
            }
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    final int pixel = BlockTextures.getPixel(texture, x * width / size, Math.min(y * width / size, texture.getHeight() - 1));
                    if ((pixel >>> 24) >= 26) {
                        result.setRGB(x, y, 0xff000000 | BlockTextures.tint(pixel, tint));
                    }
                }
            }
        }
        return result;
    }

    /**
     * Paint a block at an angle.
     *
     * @param display How to place it, or {@code null} for the normal way.
     */
    private static BufferedImage paint(List<BlockModel.Face> faces, int tint, JSONObject display, int size) {
        final List<BlockModel.Quad> quads = new ArrayList<>();
        for (BlockModel.Face face: faces) {
            final BlockModel.Quad quad = face.toQuad(false, face.tinted ? tint : face.colour);
            if (quad != null) {
                quads.add(quad);
            }
        }
        if (quads.isEmpty()) {
            return null;
        }
        final double[] rotation = getVector(display, "rotation", (display != null) ? 0 : Double.NaN), scale = getVector(display, "scale", (display != null) ? 1 : 0.625);
        final double[] translation = getVector(display, "translation", 0);
        if (display == null) {
            rotation[0] = 30;
            rotation[1] = 225;
            rotation[2] = 0;
        }
        for (double value: scale) {
            if (value == 0) {
                return null;
            }
        }
        final double[] direction = toBlock(new double[] {0, 0, -1}, rotation, scale, false);
        // How bright every side is
        final float[] shades = new float[quads.size()];
        for (int i = 0; i < shades.length; i++) {
            final float[] data = quads.get(i).data;
            final double[] normal = {data[0], data[2], data[1]};
            rotate(normal, rotation, false);
            final double side = (LEFT_SHADE + RIGHT_SHADE) / 2 + (RIGHT_SHADE - LEFT_SHADE) / 2 * Math.max(-1, Math.min(normal[0] / Math.sqrt(0.5), 1));
            shades[i] = (float) (data[2] * data[2] * ((data[2] > 0) ? 1.0 : RIGHT_SHADE) + (1 - data[2] * data[2]) * side);
        }
        final BufferedImage result = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int red = 0, green = 0, blue = 0, count = 0;
                for (int i = 0; i < SAMPLES * SAMPLES; i++) {
                    final double[] origin = {(x + (i % SAMPLES + 0.5) / SAMPLES) / size - 0.5 - translation[0] / 16,
                            0.5 - (y + (i / SAMPLES + 0.5) / SAMPLES) / size - translation[1] / 16, 10};
                    final int colour = trace(quads, shades, toBlock(origin, rotation, scale, true), direction);
                    if (colour != -1) {
                        red += (colour >> 16) & 0xff;
                        green += (colour >> 8) & 0xff;
                        blue += colour & 0xff;
                        count++;
                    }
                }
                if (count > 0) {
                    result.setRGB(x, y, ((count * 255 / (SAMPLES * SAMPLES)) << 24) | ((red / count) << 16) | ((green / count) << 8) | (blue / count));
                }
            }
        }
        return result;
    }

    /** Find the colour of what is hit by a ray, or {@code -1} if nothing is hit. */
    private static int trace(List<BlockModel.Quad> quads, float[] shades, double[] origin, double[] direction) {
        double closest = Double.MAX_VALUE;
        int result = -1;
        for (int i = 0; i < shades.length; i++) {
            final float[] data = quads.get(i).data;
            final double slope = data[0] * direction[0] + data[1] * direction[1] + data[2] * direction[2];
            if (slope > -1e-6) {
                continue;
            }
            final double distance = -(data[0] * origin[0] + data[1] * origin[1] + data[2] * origin[2] + data[3]) / slope;
            // Something at the same location is on top of it
            if (distance > closest + 1e-5) {
                continue;
            }
            final double x = origin[0] + direction[0] * distance, y = origin[1] + direction[1] * distance, z = origin[2] + direction[2] * distance;
            final double right = data[4] * x + data[5] * y + data[6] * z + data[7], below = data[8] * x + data[9] * y + data[10] * z + data[11];
            if ((right < 0) || (right > 1) || (below < 0) || (below > 1)) {
                continue;
            }
            final int colour = quads.get(i).texture.apply(0xffffff, data[12] + data[13] * right + data[14] * below, data[15] + data[16] * right + data[17] * below, 0);
            if (colour != -1) {
                closest = distance;
                final float shade = shades[i];
                result = ((int) (((colour >> 16) & 0xff) * shade) << 16) | ((int) (((colour >> 8) & 0xff) * shade) << 8) | (int) ((colour & 0xff) * shade);
            }
        }
        return result;
    }

    /**
     * Convert a location or direction in the picture to the coordinates that the renderers use for a block: X is east, Y is
     * south and Z is up.
     */
    private static double[] toBlock(double[] vector, double[] rotation, double[] scale, boolean location) {
        rotate(vector, rotation, true);
        final double offset = location ? 0.5 : 0;
        return new double[] {vector[0] / scale[0] + offset, vector[2] / scale[2] + offset, vector[1] / scale[1] + offset};
    }

    /** Rotate a vector in the coordinates of Minecraft: first around the Z axis, then around the Y axis and then around the X axis. */
    private static void rotate(double[] vector, double[] rotation, boolean inverse) {
        for (int i = 0; i < 3; i++) {
            final int axis = inverse ? i : (2 - i), a = (axis + 1) % 3, b = (axis + 2) % 3;
            final double angle = Math.toRadians(inverse ? -rotation[axis] : rotation[axis]), cos = Math.cos(angle), sin = Math.sin(angle), previous = vector[a];
            vector[a] = previous * cos - vector[b] * sin;
            vector[b] = previous * sin + vector[b] * cos;
        }
    }

    private static double[] getVector(JSONObject object, String key, double defaultValue) {
        final double[] result = {defaultValue, defaultValue, defaultValue};
        final Object value = (object != null) ? object.get(key) : null;
        if ((value instanceof JSONArray) && (((JSONArray) value).size() == 3)) {
            for (int i = 0; i < 3; i++) {
                result[i] = (((JSONArray) value).get(i) instanceof Number) ? ((Number) ((JSONArray) value).get(i)).doubleValue() : defaultValue;
            }
        }
        return result;
    }

    private static final double LEFT_SHADE = 0.66, RIGHT_SHADE = 0.42;
    private static final int SAMPLES = 2;
    /** The blocks of which the item has a completely different name. */
    private static final Map<String, String> ITEMS = new HashMap<>();
    private static final Logger logger = LoggerFactory.getLogger(BlockIcon.class);

    static {
        for (String names: new String[] {"redstone_wire redstone", "tripwire string", "carrots carrot", "potatoes potato", "beetroots beetroot", "cocoa cocoa_beans",
                "sweet_berry_bush sweet_berries", "water water_bucket", "lava lava_bucket", "powder_snow powder_snow_bucket", "tall_seagrass seagrass", "piston_head piston",
                "melon_stem melon_seeds", "attached_melon_stem melon_seeds", "pumpkin_stem pumpkin_seeds", "attached_pumpkin_stem pumpkin_seeds", "cave_vines glow_berries",
                "cave_vines_plant glow_berries", "bamboo_sapling bamboo", "torchflower_crop torchflower_seeds", "pitcher_crop pitcher_pod"}) {
            final String[] parts = names.split(" ");
            ITEMS.put("minecraft:" + parts[0], "minecraft:" + parts[1]);
        }
    }
}
