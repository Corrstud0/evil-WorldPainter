package org.pepsoft.worldpainter.threedeeview;

import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.ColourScheme;

import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Assigns numbers to materials, so that blocks can be stored compactly, and remembers what they look like. Thread safe.
 */
final class BlockPalette {
    BlockPalette(ColourScheme colourScheme) {
        this.colourScheme = colourScheme;
    }

    /**
     * Get the number of a material, from 1 to 65535. Zero means no, or an unknown, material.
     */
    synchronized int getId(Material material) {
        // By identity, because calculating the hash code of a material is slow
        Integer id = ids.get(material);
        if (id == null) {
            if (count >= 0xffff) {
                return 0;
            }
            id = ++count;
            if (id >= blocks.length) {
                blocks = Arrays.copyOf(blocks, blocks.length * 2);
                textures = Arrays.copyOf(textures, textures.length * 2);
            }
            blocks[id] = (BlockShapes.getShape(material) << 24) | (getColour(material) & 0xffffff);
            textures[id] = BlockTextures.get(material);
            ids.put(material, id);
        }
        return id;
    }

    private int getColour(Material material) {
        // The colour tables contain the wrong colour for some kinds of grass
        switch (material.name) {
            case "minecraft:tall_grass":
            case "minecraft:bush":
                return colourScheme.getColour(Material.get("minecraft:short_grass"));
            case "minecraft:large_fern":
                return colourScheme.getColour(Material.get("minecraft:fern"));
            default:
                return colourScheme.getColour(material);
        }
    }

    /** Get the shape (in the highest eight bits; zero if it is not shown) and colour of a material. */
    int getBlock(int id) {
        return blocks[id];
    }

    /** Get the textures of a material, or {@code null} if they are not available. */
    BlockTextures getTextures(int id) {
        return textures[id];
    }

    /** Get the highest number that has been assigned. */
    synchronized int getCount() {
        return count;
    }

    private final ColourScheme colourScheme;
    private final Map<Material, Integer> ids = new IdentityHashMap<>();
    private int count;
    private volatile int[] blocks = new int[256];
    private volatile BlockTextures[] textures = new BlockTextures[256];
}
