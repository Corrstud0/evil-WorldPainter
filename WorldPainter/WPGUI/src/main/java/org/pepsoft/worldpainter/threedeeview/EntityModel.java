package org.pepsoft.worldpainter.threedeeview;

import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.sync.BlockDetails;

import java.awt.image.BufferedImage;
import java.util.*;
import java.util.List;

/**
 * The shapes of the blocks which Minecraft doesn't describe in its files, because it draws them the way it draws creatures:
 * chests, shulker boxes, banners, heads, etc. They use the textures from the Minecraft installation of the user.
 */
final class EntityModel {
    private EntityModel(Material material, int part) {
        this.material = material;
        name = material.name.substring(material.name.indexOf(':') + 1);
        this.part = part;
    }

    /**
     * Get the sides of which a block consists.
     *
     * @param part Zero for the block itself, or the result of {@link #getOtherPart(Material)} for what sticks out of it.
     * @return The sides, or an empty list if the block is not one of these.
     */
    static List<BlockModel.Face> getFaces(Material material, int part) {
        final EntityModel model = new EntityModel(material, part);
        model.create();
        return model.faces;
    }

    /**
     * Determine whether a block sticks out of its own location: 1 if it does so at the top, -1 at the bottom, or zero if it does
     * not.
     */
    static int getOtherPart(Material material) {
        return material.name.endsWith("_wall_banner") ? -1 : (material.name.endsWith("_banner") ? 1 : 0);
    }

    private void create() {
        if (name.endsWith("chest")) {
            createChest();
        } else if (name.endsWith("shulker_box")) {
            createShulkerBox();
        } else if (name.endsWith("_banner")) {
            createBanner();
        } else if (name.endsWith("_head") || name.endsWith("_skull")) {
            createHead();
        } else if (name.equals("conduit")) {
            texture("entity/conduit/base", 32);
            box(0, 0, -3, -3, -3, 6, 6, 6);
            move(8, 8, 8);
        } else if (name.equals("decorated_pot")) {
            // Without its neck
            final double[] side = {1, 0, 15, 16};
            texture("entity/decorated_pot/decorated_pot_side", 16);
            box(-7, -16, -7, 14, 16, 14, new double[][] {null, null, side, side, side, side});
            texture("entity/decorated_pot/decorated_pot_base", 32);
            box(-7, -16, -7, 14, 16, 14, new double[][] {{0, 6.5, 7, 13.5}, {7, 6.5, 14, 13.5}, null, null, null, null});
            flip();
            move(8, 0, 8);
        }
    }

    private void createChest() {
        String kind = "normal";
        if (name.equals("trapped_chest")) {
            kind = "trapped";
        } else if (name.equals("ender_chest")) {
            kind = "ender";
        } else if (name.endsWith("copper_chest")) {
            kind = "copper";
            for (String state: new String[] {"exposed", "weathered", "oxidized"}) {
                if (name.contains(state)) {
                    kind = "copper_" + state;
                }
            }
        }
        final String type = getProperty("type", "single");
        final boolean left = type.equals("left"), right = type.equals("right");
        texture("entity/chest/" + kind + ((left || right) ? ('_' + type) : ""), 64);
        final int x = left ? 0 : 1, width = (left || right) ? 15 : 14;
        box(0, 19, x, 0, 1, width, 10, 14);
        box(0, 0, x, 9, 1, width, 5, 14);
        box(0, 0, left ? 0 : (right ? 15 : 7), 7, 15, (left || right) ? 1 : 2, 4, 1);
        turn(1, -getYaw());
    }

    private void createShulkerBox() {
        texture("entity/shulker/shulker" + (name.equals("shulker_box") ? "" : ('_' + name.substring(0, name.length() - 12))), 64);
        box(0, 28, 0, 8, 0, 16, 8, 16);
        box(0, 0, 0, 0, 0, 16, 12, 16);
        turn(0, 180);
        final String facing = getProperty("facing", "up");
        if (facing.equals("down")) {
            turn(0, 180);
        } else if (! facing.equals("up")) {
            // On its side, with the top towards the south
            turn(0, 90);
            turn(1, -getYaw());
        }
    }

    private void createBanner() {
        final boolean wall = name.endsWith("_wall_banner");
        final String colour = name.substring(0, name.length() - (wall ? 12 : 7));
        texture("entity/banner/base", 64);
        tint = DYES.getOrDefault(colour, 0xffffff);
        image = createPatterns(tint);
        box(0, 0, -10, wall ? -20.5 : -44, wall ? 8.5 : -2, 20, 40, 1);
        if (image != null) {
            final List<BlockModel.Face> pieces = new ArrayList<>();
            faces.forEach(face -> pieces.addAll(face.split()));
            faces.clear();
            faces.addAll(pieces);
            image = null;
        }
        texture("entity/banner/banner_base", 64);
        tint = 0xffffff;
        if (! wall) {
            box(44, 0, -1, -42, -1, 2, 42, 2);
        }
        box(0, 42, -10, wall ? -20.5 : -44, wall ? 9.5 : -1, 20, 2, 2);
        for (BlockModel.Face face: faces) {
            for (double[] vector: new double[][] {face.corner, face.right, face.below}) {
                vector[0] *= 2.0 / 3;
                vector[1] *= -2.0 / 3;
                vector[2] *= -2.0 / 3;
            }
        }
        move(8, part * -16, 8);
        turn(1, wall ? -getYaw() : (getRotation() * -22.5));
    }

    /**
     * Paint the patterns on a banner on top of each other.
     *
     * @return The texture, or {@code null} if it doesn't have any patterns.
     */
    private BufferedImage createPatterns(int colour) {
        final JSONObject details = BlockDetails.get(material);
        final BufferedImage base = BlockTextures.getImage(texture);
        if ((details == null) || (! (details.get("patterns") instanceof JSONArray)) || (base == null) || (base.getWidth() != 64) || (base.getHeight() != 64)) {
            return null;
        }
        final BufferedImage result = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        addLayer(result, base, colour);
        final JSONArray patterns = (JSONArray) details.get("patterns");
        for (int i = 0; i + 1 < patterns.size(); i += 2) {
            final String name = (String) patterns.get(i);
            final int colon = name.indexOf(':');
            final BufferedImage pattern = BlockTextures.getImage(name.substring(0, colon + 1) + "entity/banner/" + name.substring(colon + 1));
            if ((pattern != null) && (pattern.getWidth() == 64) && (pattern.getHeight() == 64)) {
                addLayer(result, pattern, DYES.getOrDefault((String) patterns.get(i + 1), 0xffffff));
            }
        }
        return result;
    }

    private static void addLayer(BufferedImage image, BufferedImage layer, int colour) {
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 64; x++) {
                final int pixel = BlockTextures.tint(BlockTextures.getPixel(layer, x, y), colour), alpha = pixel >>> 24, below = image.getRGB(x, y);
                if (alpha > 0) {
                    int mixed = Math.max(alpha, below >>> 24) << 24;
                    for (int shift = 0; shift <= 16; shift += 8) {
                        mixed |= (((pixel >> shift) & 0xff) * alpha + ((below >> shift) & 0xff) * (255 - alpha)) / 255 << shift;
                    }
                    image.setRGB(x, y, mixed);
                }
            }
        }
    }

    private void createHead() {
        final boolean wall = name.contains("_wall_");
        final String kind = name.replace("_wall", "").replace("_head", "").replace("_skull", "");
        switch (kind) {
            case "skeleton":
                texture("entity/skeleton/skeleton", 64);
                break;
            case "wither_skeleton":
                texture("entity/skeleton/wither_skeleton", 64);
                break;
            case "creeper":
                texture("entity/creeper/creeper", 64);
                break;
            case "zombie":
                texture("entity/zombie/zombie", 64);
                break;
            case "player":
                texture("entity/player/wide/steve", 64);
                final String skin = getSkin(material);
                image = (skin != null) ? Skins.get(skin) : null;
                if (image != null) {
                    // The hat, around the head itself
                    box(32, 0, -4, -8, -4, 8, 8, 8, 0.5);
                }
                break;
            case "piglin":
                texture("entity/piglin/piglin", 64);
                box(31, 1, -2, -4, -5, 4, 4, 1);
                break;
            default:
                return;
        }
        final int width = kind.equals("piglin") ? 10 : 8;
        box(0, 0, -width / 2.0, -8, -4, width, 8, 8);
        flip();
        move(8, wall ? 4 : 0, wall ? 12 : 8);
        turn(1, wall ? (180 - getYaw()) : (getRotation() * -22.5));
    }

    /** Get the name of the skin of a head, or {@code null} if it doesn't have one. */
    static String getSkin(Material material) {
        final JSONObject details = material.name.endsWith("head") ? BlockDetails.get(material) : null;
        return ((details != null) && (details.get("skin") instanceof String)) ? (String) details.get("skin") : null;
    }

    /** Get the direction in degrees: 0 is south, 90 is west, etc. */
    private double getYaw() {
        return Math.max(Arrays.asList("south", "west", "north", "east").indexOf(getProperty("facing", "north")), 0) * 90.0;
    }

    private int getRotation() {
        try {
            return Integer.parseInt(getProperty("rotation", "0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private String getProperty(String property, String defaultValue) {
        final String value = material.getProperty(property);
        return (value != null) ? value : defaultValue;
    }

    private void texture(String texture, int width) {
        this.texture = texture;
        scale = 16.0 / width;
    }

    /**
     * Add a box with the usual layout of the sides on the texture.
     *
     * @param u The location on the texture in pixels. Likewise for {@code v}.
     */
    private void box(int u, int v, double x, double y, double z, double width, double height, double depth) {
        box(u, v, x, y, z, width, height, depth, 0);
    }

    /**
     * @param margin How much larger to make it on all sides, without changing the texture.
     */
    private void box(int u, int v, double x, double y, double z, double width, double height, double depth, double margin) {
        final double u2 = u + depth, u3 = u2 + width, u4 = u3 + width, u5 = u3 + depth, v2 = v + depth, v3 = v2 + height;
        box(x - margin, y - margin, z - margin, width + 2 * margin, height + 2 * margin, depth + 2 * margin, new double[][] {
                {u2 * scale, v * scale, u3 * scale, v2 * scale},
                {u3 * scale, v2 * scale, u4 * scale, v * scale},
                {u * scale, v2 * scale, u2 * scale, v3 * scale},
                {u2 * scale, v2 * scale, u3 * scale, v3 * scale},
                {u3 * scale, v2 * scale, u5 * scale, v3 * scale},
                {u5 * scale, v2 * scale, (u5 + width) * scale, v3 * scale}});
    }

    /**
     * @param sides The parts of the texture for the sides with the lowest and highest Y, the lowest X, the lowest Z, the highest X
     *              and the highest Z. The ones that are {@code null} are left out.
     */
    private void box(double x, double y, double z, double width, double height, double depth, double[][] sides) {
        final double x2 = x + width, y2 = y + height, z2 = z + depth;
        final double[][][] shapes = {
                {{x, y, z2}, {width, 0, 0}, {0, 0, -depth}},
                {{x, y2, z}, {width, 0, 0}, {0, 0, depth}},
                {{x, y, z2}, {0, 0, -depth}, {0, height, 0}},
                {{x, y, z}, {width, 0, 0}, {0, height, 0}},
                {{x2, y, z}, {0, 0, depth}, {0, height, 0}},
                {{x2, y, z2}, {-width, 0, 0}, {0, height, 0}}};
        for (int i = 0; i < 6; i++) {
            if (sides[i] != null) {
                faces.add((image != null) ? new BlockModel.Face(shapes[i][0], shapes[i][1], shapes[i][2], sides[i], image)
                        : new BlockModel.Face(shapes[i][0], shapes[i][1], shapes[i][2], sides[i], 0, texture, false, false, null, tint));
            }
        }
    }

    /** From the coordinates of creatures, where Y goes down, to those of blocks. */
    private void flip() {
        for (BlockModel.Face face: faces) {
            for (double[] vector: new double[][] {face.corner, face.right, face.below}) {
                vector[0] = -vector[0];
                vector[1] = -vector[1];
            }
        }
    }

    private void move(double x, double y, double z) {
        for (BlockModel.Face face: faces) {
            face.corner[0] += x;
            face.corner[1] += y;
            face.corner[2] += z;
        }
    }

    /** Turn everything around the centre of the block. */
    private void turn(int axis, double angle) {
        for (BlockModel.Face face: faces) {
            face.turn(axis, angle);
        }
    }

    private final Material material;
    private final String name;
    private final int part;
    private final List<BlockModel.Face> faces = new ArrayList<>();
    private String texture;
    /** What to use instead of the texture, or {@code null}. */
    private BufferedImage image;
    private double scale;
    private int tint = 0xffffff;

    private static final Map<String, Integer> DYES = new HashMap<>();

    static {
        final String[] names = {"white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray", "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black"};
        final int[] colours = {0xf9fffe, 0xf9801d, 0xc74ebd, 0x3ab3da, 0xfed83d, 0x80c71f, 0xf38baa, 0x474f52, 0x9d9d97, 0x169c9c, 0x8932b8, 0x3c44aa, 0x835432, 0x5e7c16, 0xb02e26, 0x1d1d21};
        for (int i = 0; i < names.length; i++) {
            DYES.put(names[i], colours[i]);
        }
    }
}
