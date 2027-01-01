package org.pepsoft.worldpainter.threedeeview;

import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.sync.BlockDetails;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.List;

/**
 * Puts the text on signs.
 */
final class SignText {
    private SignText() {
        // Prevent instantiation
    }

    /**
     * Get the sides to add to a sign.
     *
     * @param sign The sides of the sign itself.
     */
    static List<BlockModel.Face> getFaces(Material material, List<BlockModel.Face> sign) {
        final JSONObject details = BlockDetails.get(material);
        if ((details == null) || (! material.name.endsWith("_sign"))) {
            return Collections.emptyList();
        }
        final boolean hanging = material.name.endsWith("_hanging_sign");
        final double yaw = Math.toRadians(getYaw(material));
        final List<BlockModel.Face> result = new ArrayList<>();
        for (BlockModel.Face board: sign) {
            // The front and back are the only sides with this size
            if ((Math.abs(getLength(board.right) - (hanging ? 14 : 16)) > 0.1) || (Math.abs(getLength(board.below) - (hanging ? 10 : 8)) > 0.1) || (Math.abs(board.right[1]) > 0.1)) {
                continue;
            }
            final double[] normal = {-board.right[2] / getLength(board.right), 0, board.right[0] / getLength(board.right)};
            final boolean front = normal[0] * -Math.sin(yaw) + normal[2] * Math.cos(yaw) > 0;
            final Object text = details.get(front ? "front" : "back");
            if (text instanceof JSONObject) {
                addText((JSONObject) text, board, normal, hanging, result);
            }
        }
        return result;
    }

    private static void addText(JSONObject text, BlockModel.Face board, double[] normal, boolean hanging, List<BlockModel.Face> result) {
        final int lineHeight = hanging ? 9 : 10, maxWidth = hanging ? 60 : 90;
        // Leave space for the light around glowing letters
        final int width = maxWidth + 2, height = lineHeight * 4 + 2;
        final BufferedImage image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
        final Object lines = text.get("lines");
        if (! (lines instanceof JSONArray)) {
            return;
        }
        final boolean glowing = Boolean.TRUE.equals(text.get("glowing"));
        final int dye = DYES.getOrDefault(String.valueOf(text.get("colour")), 0);
        for (int i = 0; i < Math.min(((JSONArray) lines).size(), 4); i++) {
            paint((JSONArray) ((JSONArray) lines).get(i), glowing ? dye : darken(dye), image, width / 2, 1 + i * lineHeight + (lineHeight - 8) / 2, maxWidth);
        }
        if (glowing) {
            addOutline(image, (dye == 0) ? 0xf0ebcc : darken(dye), width, height);
        }

        // Only the part with something on it, in pieces for which the resolution is high enough
        int left = width, top = height, right = 0, bottom = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (image.getRGB(x, y) != 0) {
                    left = Math.min(left, x);
                    top = Math.min(top, y);
                    right = Math.max(right, x + 1);
                    bottom = Math.max(bottom, y + 1);
                }
            }
        }
        final double scale = hanging ? 0.225 : (1.0 / 6), boardWidth = getLength(board.right), boardHeight = getLength(board.below);
        for (int y = top; y < bottom; y += 16) {
            for (int x = left; x < right; x += 16) {
                boolean empty = true;
                for (int i = 0; i < 256; i++) {
                    empty &= image.getRGB(x + (i & 0xf), y + (i >> 4)) == 0;
                }
                if (empty) {
                    continue;
                }
                final double u = ((x - width / 2.0) * scale + boardWidth / 2) / boardWidth, v = ((y - height / 2.0) * scale + boardHeight / 2) / boardHeight;
                final double[] corner = new double[3], pieceRight = new double[3], pieceBelow = new double[3];
                for (int i = 0; i < 3; i++) {
                    corner[i] = board.corner[i] + board.right[i] * u + board.below[i] * v + normal[i] * DISTANCE;
                    pieceRight[i] = board.right[i] / boardWidth * 16 * scale;
                    pieceBelow[i] = board.below[i] / boardHeight * 16 * scale;
                }
                final double unit = SIZE / 16.0;
                result.add(new BlockModel.Face(corner, pieceRight, pieceBelow, new double[] {x / unit, y / unit, (x + 16) / unit, (y + 16) / unit}, image));
            }
        }
    }

    private static void paint(JSONArray line, int colour, BufferedImage image, int centre, int y, int maxWidth) {
        final MinecraftFont font = MinecraftFont.get();
        // The game puts what doesn't fit on the next line, which it then leaves out
        int width = 0, count = 0, widthToSpace = 0, countToSpace = 0;
        for (int i = 0; (i + 1 < line.size()) && (width <= maxWidth); i += 2) {
            for (char c: ((String) line.get(i)).toCharArray()) {
                final int letterWidth = getWidth(font, c);
                if (c == ' ') {
                    widthToSpace = width;
                    countToSpace = count;
                }
                if (width + letterWidth > maxWidth) {
                    if (countToSpace > 0) {
                        width = widthToSpace;
                        count = countToSpace;
                    }
                    i = line.size();
                    break;
                }
                width += letterWidth;
                count++;
            }
        }
        int x = centre - width / 2;
        for (int i = 0; i + 1 < line.size(); i += 2) {
            final int rgb = getColour((String) line.get(i + 1), colour) | 0xff000000;
            for (char c: ((String) line.get(i)).toCharArray()) {
                if (count-- <= 0) {
                    return;
                }
                paint(font, c, image, x, y, rgb);
                x += getWidth(font, c);
            }
        }
    }

    private static void paint(MinecraftFont font, char c, BufferedImage image, int x, int y, int rgb) {
        final boolean known = (font != null) && font.canDisplay(String.valueOf(c));
        final BufferedImage letter = known ? null : paintOther(c);
        for (int row = 0; row < 8; row++) {
            for (int column = 0; column < 8; column++) {
                if ((known ? font.isSet(c, column, row) : (letter.getRGB(column, row) != 0)) && (x + column >= 0) && (x + column < SIZE)) {
                    image.setRGB(x + column, y + row, rgb);
                }
            }
        }
    }

    private static int getWidth(MinecraftFont font, char c) {
        return ((font != null) && font.canDisplay(String.valueOf(c))) ? font.getWidth(String.valueOf(c))
                : Math.max(1, Math.min(METRICS.charWidth(c), 8));
    }

    /** Letters that are not in the font of Minecraft that is used here. */
    private static BufferedImage paintOther(char c) {
        final BufferedImage result = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        final Graphics2D g = result.createGraphics();
        try {
            g.setFont(FONT);
            g.setColor(Color.WHITE);
            g.drawString(String.valueOf(c), 0, 7);
        } finally {
            g.dispose();
        }
        return result;
    }

    private static void addOutline(BufferedImage image, int colour, int width, int height) {
        final BufferedImage text = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
        text.setData(image.getData());
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (text.getRGB(x, y) != 0) {
                    continue;
                }
                for (int i = 0; i < 9; i++) {
                    final int x2 = x + i % 3 - 1, y2 = y + i / 3 - 1;
                    if ((x2 >= 0) && (y2 >= 0) && (text.getRGB(x2, y2) != 0)) {
                        image.setRGB(x, y, colour | 0xff000000);
                        break;
                    }
                }
            }
        }
    }

    private static int getColour(String name, int defaultColour) {
        if (name.startsWith("#")) {
            return Integer.parseInt(name.substring(1), 16);
        }
        return NAMES.getOrDefault(name, defaultColour);
    }

    private static int darken(int colour) {
        return ((int) (((colour >> 16) & 0xff) * 0.4) << 16) | ((int) (((colour >> 8) & 0xff) * 0.4) << 8) | (int) ((colour & 0xff) * 0.4);
    }

    /** Get the direction of the front in degrees: 0 is south, 90 is west, etc. */
    private static double getYaw(Material material) {
        if (material.name.contains("_wall_")) {
            final String facing = BlockTextures.getProperty(material, "facing");
            return Math.max(Arrays.asList("south", "west", "north", "east").indexOf(facing), 0) * 90.0;
        }
        try {
            return Integer.parseInt(BlockTextures.getProperty(material, "rotation")) * 22.5;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static double getLength(double[] vector) {
        return Math.sqrt(vector[0] * vector[0] + vector[1] * vector[1] + vector[2] * vector[2]);
    }

    /** The size of the image, which has to be larger than the text. */
    private static final int SIZE = 128;
    /** How far the text is in front of the sign, in sixteenths of a block. */
    private static final double DISTANCE = 0.08;
    private static final Font FONT = new Font(Font.SANS_SERIF, Font.PLAIN, 8);
    private static final FontMetrics METRICS = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics().getFontMetrics(FONT);
    /** The colours of text to which a dye has been applied, and of parts of a text. */
    private static final Map<String, Integer> DYES = new HashMap<>(), NAMES = new HashMap<>();

    static {
        final String[] dyes = {"white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray", "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black"};
        final int[] dyeColours = {0xffffff, 0xff681f, 0xff00ff, 0x9ac0cd, 0xffff00, 0xbfff00, 0xff69b4, 0x808080, 0xd3d3d3, 0x00ffff, 0xa020f0, 0x0000ff, 0x8b4513, 0x00ff00, 0xff0000, 0};
        final String[] names = {"black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple", "gold", "gray", "dark_gray", "blue", "green", "aqua", "red", "light_purple", "yellow", "white"};
        final int[] colours = {0, 0xaa, 0xaa00, 0xaaaa, 0xaa0000, 0xaa00aa, 0xffaa00, 0xaaaaaa, 0x555555, 0x5555ff, 0x55ff55, 0x55ffff, 0xff5555, 0xff55ff, 0xffff55, 0xffffff};
        for (int i = 0; i < 16; i++) {
            DYES.put(dyes[i], dyeColours[i]);
            NAMES.put(names[i], colours[i]);
        }
    }
}
