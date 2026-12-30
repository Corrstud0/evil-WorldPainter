package org.pepsoft.worldpainter;

import org.pepsoft.minecraft.Material;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.pepsoft.worldpainter.Constants.*;
import static org.pepsoft.worldpainter.Dimension.Anchor.NORMAL_DETAIL;

/**
 * Small pictures of the worlds that were used recently, for the {@link StartScreen}.
 */
final class WorldPreview {
    private WorldPreview() {
        // Prevent instantiation
    }

    /**
     * Remember what a world looks like. Problems are only logged, since it is not important.
     *
     * @param key Identifies the world.
     */
    static void save(String key, World2 world, ColourScheme colourScheme) {
        try {
            final Dimension dimension = world.getDimension(NORMAL_DETAIL);
            if ((dimension == null) || (dimension.getTileCount() == 0)) {
                return;
            }
            final BufferedImage image = render(dimension, world.getPlatform(), colourScheme);
            final File file = getFile(key);
            final Thread thread = new Thread(() -> {
                try {
                    if (file.getParentFile().isDirectory() || file.getParentFile().mkdirs()) {
                        ImageIO.write(image, "png", file);
                    }
                } catch (IOException e) {
                    logger.warn("Could not save the preview of a world", e);
                }
            }, "World Preview Saver");
            thread.start();
        } catch (RuntimeException e) {
            logger.warn("Could not create the preview of a world", e);
        }
    }

    /**
     * @return The picture, or {@code null} if there is none.
     */
    static BufferedImage load(String key) {
        final File file = getFile(key);
        try {
            return file.isFile() ? ImageIO.read(file) : null;
        } catch (IOException e) {
            logger.warn("Could not load the preview of a world", e);
            return null;
        }
    }

    static void delete(String key) {
        final File file = getFile(key);
        if (file.isFile() && (! file.delete())) {
            logger.warn("Could not delete {}", file);
        }
    }

    private static File getFile(String key) {
        return new File(new File(Configuration.getConfigDir(), "previews"), UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)) + ".png");
    }

    private static BufferedImage render(Dimension dimension, Platform platform, ColourScheme colourScheme) {
        final BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB);
        // The largest part from the middle that has the right shape
        final Rectangle extent = dimension.getExtent();
        final double scale = Math.min((double) extent.width * TILE_SIZE / WIDTH, (double) extent.height * TILE_SIZE / HEIGHT);
        final double left = (extent.x + extent.width / 2.0) * TILE_SIZE - scale * WIDTH / 2, top = (extent.y + extent.height / 2.0) * TILE_SIZE - scale * HEIGHT / 2;
        final int waterColour = colourScheme.getColour(Material.WATER);
        for (int imageY = 0; imageY < HEIGHT; imageY++) {
            float previousHeight = Float.NaN;
            for (int imageX = 0; imageX < WIDTH; imageX++) {
                final int x = (int) Math.floor(left + imageX * scale), y = (int) Math.floor(top + imageY * scale);
                final Tile tile = dimension.getTile(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS);
                if (tile == null) {
                    previousHeight = Float.NaN;
                    continue;
                }
                final int xInTile = x & TILE_SIZE_MASK, yInTile = y & TILE_SIZE_MASK, height = tile.getIntHeight(xInTile, yInTile);
                final boolean flooded = tile.getWaterLevel(xInTile, yInTile) > height;
                final int colour = flooded ? waterColour : tile.getTerrain(xInTile, yInTile).getColour(dimension.getSeed(), x, y, height, height, platform, colourScheme);
                final float surface = flooded ? tile.getWaterLevel(xInTile, yInTile) : height;
                // Light from the west
                final double slope = Float.isNaN(previousHeight) ? 0.0 : ((surface - previousHeight) / Math.max(scale, 1.0));
                previousHeight = surface;
                image.setRGB(imageX, imageY, shade(colour, 1.0 + Math.max(-0.35, Math.min(slope * 0.3, 0.35))));
            }
        }
        return image;
    }

    private static int shade(int colour, double factor) {
        final int red = Math.min((int) (((colour >> 16) & 0xff) * factor), 255), green = Math.min((int) (((colour >> 8) & 0xff) * factor), 255), blue = Math.min((int) ((colour & 0xff) * factor), 255);
        return 0xff000000 | (red << 16) | (green << 8) | blue;
    }

    static final int WIDTH = 320, HEIGHT = 180;
    private static final Logger logger = LoggerFactory.getLogger(WorldPreview.class);
}
