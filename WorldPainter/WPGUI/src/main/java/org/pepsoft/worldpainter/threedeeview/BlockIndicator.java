package org.pepsoft.worldpainter.threedeeview;

import org.pepsoft.minecraft.Material;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Shows what a block is, in the style of the Jade mod for Minecraft: a picture of the block, its name, and the mod it belongs to.
 */
final class BlockIndicator {
    /**
     * @param repaint Will be invoked, on any thread, when more is known about a block which has been painted.
     */
    BlockIndicator(Runnable repaint) {
        this.repaint = repaint;
    }

    /**
     * @param centreX  The location of the middle.
     * @param top      The location of the top.
     * @param location Where the block is, or {@code null} to leave that out.
     */
    void paint(Graphics2D g, Material material, String location, int centreX, int top, Font font, float uiScale) {
        // The size of a pixel in the game
        final int pixel = Math.max(Math.round(uiScale * 2 - 0.1f), 1);
        if (descriptionsPixel != pixel) {
            descriptions.clear();
            descriptionsPixel = pixel;
        }
        final Description description = getDescription(material, pixel);
        minecraftFont = description.font;
        final String[] lines = (location != null) ? new String[] {description.name, description.modName, location}
                : new String[] {description.name, description.modName};
        final BufferedImage icon = description.icon;
        final int textX = (icon != null) ? (MARGIN + ICON_SIZE + 4) : (MARGIN + 1);
        final int lineHeight = 10, height = (lines.length * lineHeight + 6) * pixel;
        int width = 0;
        for (int i = 0; i < lines.length; i++) {
            width = Math.max(width, getWidth(g, lines[i], i, font, pixel));
        }
        width += (textX + MARGIN) * pixel;

        final Graphics2D g2 = (Graphics2D) g.create(centreX - width / 2, top, width, height);
        try {
            // The corners are left out
            g2.setColor(BACKGROUND);
            g2.fillRect(pixel, 0, width - 2 * pixel, height);
            g2.fillRect(0, pixel, pixel, height - 2 * pixel);
            g2.fillRect(width - pixel, pixel, pixel, height - 2 * pixel);
            g2.setColor(BORDER);
            g2.fillRect(pixel, pixel, width - 2 * pixel, pixel);
            g2.fillRect(pixel, height - 2 * pixel, width - 2 * pixel, pixel);
            g2.fillRect(pixel, 2 * pixel, pixel, height - 4 * pixel);
            g2.fillRect(width - 2 * pixel, 2 * pixel, pixel, height - 4 * pixel);
            if (icon != null) {
                g2.drawImage(icon, MARGIN * pixel, (height - ICON_SIZE * pixel) / 2, null);
            }
            for (int i = 0; i < lines.length; i++) {
                paintLine(g2, lines[i], i, textX * pixel, (4 + i * lineHeight) * pixel, font, pixel);
            }
        } finally {
            g2.dispose();
        }
    }

    /**
     * Get what is known about a block. Looking that up can take long while the mods and resource packs are still being read, so don't
     * keep the user interface waiting for that.
     */
    private Description getDescription(Material material, int pixel) {
        CompletableFuture<Description> future = descriptions.get(material);
        if (future == null) {
            future = CompletableFuture.supplyAsync(() -> new Description(BlockTextures.getName(material), BlockTextures.getModName(material), BlockIcon.create(material, ICON_SIZE * pixel), MinecraftFont.get()));
            descriptions.put(material, future);
            try {
                // Usually it is there immediately
                return future.get(MAX_WAIT, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                future.whenComplete((description, exception) -> repaint.run());
            } catch (ExecutionException e) {
                logger.warn("Could not look up the name and picture of {}", material, e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (future.isDone() && (! future.isCompletedExceptionally())) {
            return future.join();
        }
        return new Description(BlockTextures.toName(material.simpleName), (material.namespace != null) ? BlockTextures.toName(material.namespace) : "Minecraft", null, null);
    }

    private int getWidth(Graphics2D g, String text, int line, Font font, int pixel) {
        return ((minecraftFont != null) && minecraftFont.canDisplay(text)) ? (minecraftFont.getWidth(text) * pixel) : g.getFontMetrics(getFont(font, line, pixel)).stringWidth(text);
    }

    private void paintLine(Graphics2D g, String text, int line, int x, int y, Font font, int pixel) {
        final Color colour = COLOURS[line], shadow = new Color(colour.getRed() / 4, colour.getGreen() / 4, colour.getBlue() / 4);
        if ((minecraftFont != null) && minecraftFont.canDisplay(text)) {
            minecraftFont.paint(g, text, x + pixel, y + pixel, pixel, line == 1, shadow);
            minecraftFont.paint(g, text, x, y, pixel, line == 1, colour);
        } else {
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setFont(getFont(font, line, pixel));
            final int baseline = y + 7 * pixel;
            g.setColor(shadow);
            g.drawString(text, x + pixel / 2.0f, baseline + pixel / 2.0f);
            g.setColor(colour);
            g.drawString(text, x, baseline);
        }
    }

    /** Get the font to use if that of Minecraft does not have all letters, or is not available. */
    private static Font getFont(Font font, int line, int pixel) {
        return font.deriveFont((line == 1) ? Font.ITALIC : Font.PLAIN, 9.0f * pixel);
    }

    private final Runnable repaint;
    private final Map<Material, CompletableFuture<Description>> descriptions = new IdentityHashMap<>();
    private int descriptionsPixel;
    private MinecraftFont minecraftFont;

    /** All sizes are in pixels of the game. */
    private static final int MARGIN = 5, ICON_SIZE = 16;
    private static final Color BACKGROUND = new Color(0xb2131313, true), BORDER = new Color(0x22ffffff, true);
    private static final Color[] COLOURS = {Color.WHITE, new Color(0x5555ff), new Color(0xaaaaaa)};
    /** In ms. */
    private static final int MAX_WAIT = 50;
    private static final Logger logger = LoggerFactory.getLogger(BlockIndicator.class);

    private static final class Description {
        Description(String name, String modName, BufferedImage icon, MinecraftFont font) {
            this.name = name;
            this.modName = modName;
            this.icon = icon;
            this.font = font;
        }

        final String name, modName;
        /** {@code null} if it is not known what the block looks like. */
        final BufferedImage icon;
        /** {@code null} if it is not available. */
        final MinecraftFont font;
    }

    /**
     * The font of Minecraft, from the installation of the user. It only contains the letters without accents.
     */
    private static final class MinecraftFont {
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

        /** The width and height of a letter in the image. */
        private final int size;
        private final boolean[][][] glyphs = new boolean[LAST - FIRST + 1][][];
        private final int[] widths = new int[LAST - FIRST + 1];

        private static BufferedImage lastImage;
        private static MinecraftFont lastFont;

        private static final char FIRST = ' ', LAST = '~';
    }
}
