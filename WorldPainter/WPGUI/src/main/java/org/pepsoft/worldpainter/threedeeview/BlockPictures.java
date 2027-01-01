package org.pepsoft.worldpainter.threedeeview;

import org.pepsoft.minecraft.Material;

import java.awt.image.BufferedImage;

/**
 * Names and pictures of blocks for outside the 3D view. The first time the textures may have to be loaded, which can take a
 * while, so don't use this on the event dispatch thread.
 */
public final class BlockPictures {
    private BlockPictures() {
        // Prevent instantiation
    }

    /**
     * Get the name of a block the way Minecraft shows it.
     */
    public static String getName(Material material) {
        return BlockTextures.getName(material);
    }

    /**
     * Get a picture of a block.
     *
     * @param size The width and height of the picture.
     * @return The picture, or {@code null} if it is not known what the block looks like.
     */
    public static BufferedImage getPicture(Material material, int size) {
        // Makes sure that the textures are loaded
        BlockTextures.getName(material);
        return BlockIcon.create(material, size);
    }
}
