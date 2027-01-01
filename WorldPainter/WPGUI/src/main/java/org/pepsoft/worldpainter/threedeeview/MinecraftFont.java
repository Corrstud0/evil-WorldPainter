package org.pepsoft.worldpainter.threedeeview;

import java.awt.*;
import java.awt.image.BufferedImage;

/**
 * The font of Minecraft, from the installation of the user. It only contains the letters without accents.
 */
final class MinecraftFont {
    private MinecraftFont(BufferedImage image) {
        size = image.getWidth() / 16;
        for (char c = FIRST; c <= LAST; c++) {
            final boolean[][] glyph = new boolean[size][size];
            int width = 0;
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    glyph[y][x] = (image.getRGB((c & 0xf) * size + x, (c >> 4) * size + y) >>> 24) >= 128;
                    width = glyph[y][x] ? Math.max(width, x + 1) : width;
                }
            }
            glyphs[c - FIRST] = glyph;
            widths[c - FIRST] = (c == ' ') ? 4 : ((int) Math.ceil(width * 8.0 / size) + 1);
        }
    }

    /** Get the font, or {@code null} if it is not available. */
    static MinecraftFont get() {
        synchronized (BlockTextures.class) {
            if (! BlockTextures.isLoaded()) {
                return null;
            }
            final BufferedImage image = BlockTextures.getImage("font/ascii");
            if (image != lastImage) {
                lastFont = load(image);
                lastImage = image;
            }
            return lastFont;
        }
    }

    private static MinecraftFont load(BufferedImage image) {
        return ((image != null) && (image.getWidth() >= 128) && (image.getHeight() >= image.getWidth())) ? new MinecraftFont(image) : null;
    }

    boolean canDisplay(String text) {
        return text.chars().allMatch(c -> (c >= FIRST) && (c <= LAST));
    }

    int getWidth(String text) {
        return text.chars().map(c -> widths[c - FIRST]).sum();
    }

    void paint(Graphics2D g, String text, int x, int y, int pixel, boolean italic, Color colour) {
        g.setColor(colour);
        for (int i = 0; i < text.length(); i++) {
            final boolean[][] glyph = glyphs[text.charAt(i) - FIRST];
            for (int row = 0; row < size; row++) {
                final int top = row * 8 * pixel / size, bottom = (row + 1) * 8 * pixel / size;
                final int offset = italic ? (int) Math.round((1 - row * 8.0 / size / 4) * pixel) : 0;
                for (int column = 0; column < size; column++) {
                    if (glyph[row][column]) {
                        final int left = column * 8 * pixel / size, right = (column + 1) * 8 * pixel / size;
                        g.fillRect(x + offset + left, y + top, right - left, bottom - top);
                    }
                }
            }
            x += widths[text.charAt(i) - FIRST] * pixel;
        }
    }

    /**
     * Whether part of a letter is covered. The letters are 8 by 8 pixels in the game.
     */
    boolean isSet(char c, int x, int y) {
        // The image may have a higher resolution
        return glyphs[c - FIRST][(y * 2 + 1) * size / 16][(x * 2 + 1) * size / 16];
    }

    /** The width and height of a letter in the image. */
    private final int size;
    private final boolean[][][] glyphs = new boolean[LAST - FIRST + 1][][];
    private final int[] widths = new int[LAST - FIRST + 1];

    private static BufferedImage lastImage;
    private static MinecraftFont lastFont;

    private static final char FIRST = ' ', LAST = '~';
}
