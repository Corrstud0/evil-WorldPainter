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
            id = add(material, 0);
            ids.put(material, id);
            final int part = EntityModel.getOtherPart(material);
            if ((part != 0) && (id != 0) && (models[id] != null)) {
                final int otherId = add(material, part);
                otherParts[id] = (otherId != 0) ? (otherId * part) : 0;
            }
        }
        return id;
    }

    /**
     * @param part Zero for the block itself, or 1 or -1 for the part of it that sticks out above or below it.
     */
    private int add(Material material, int part) {
        if (count >= 0xffff) {
            return 0;
        }
        final int id = ++count;
        if (id >= blocks.length) {
            blocks = Arrays.copyOf(blocks, blocks.length * 2);
            textures = Arrays.copyOf(textures, textures.length * 2);
            models = Arrays.copyOf(models, models.length * 2);
            materials = Arrays.copyOf(materials, materials.length * 2);
            otherParts = Arrays.copyOf(otherParts, otherParts.length * 2);
            partOffsets = Arrays.copyOf(partOffsets, partOffsets.length * 2);
        }
        int colour = getColour(material) & 0xffffff;
        if (colour == UNKNOWN_COLOUR) {
            final int average = BlockTextures.getAverageColour(material);
            colour = (average != -1) ? average : colour;
        }
        int shape = BlockShapes.getShape(material);
        final BlockModel model = BlockTextures.getModel(material, part, shape, colour);
        if (model != null) {
            shape = (BlockShapes.isPlant(shape) || (shape == BlockShapes.CARPET) || model.plant) ? BlockShapes.PLANT_MODEL : BlockShapes.MODEL;
            models[id] = model;
        }
        blocks[id] = (shape << 24) | colour;
        materials[id] = material;
        partOffsets[id] = (byte) part;
        // The texture of a candle does not have the same layout as the block
        textures[id] = material.name.endsWith("candle") ? null : BlockTextures.get(material);
        return id;
    }

    /** Get the material with a particular number. */
    Material getMaterial(int id) {
        return materials[id];
    }

    /**
     * Get the number of the part of a block that sticks out above it, minus the number of the one that sticks out below it, or zero
     * if there is none.
     */
    int getOtherPart(int id) {
        return otherParts[id];
    }

    private int getColour(Material material) {
        // The colour tables contain the wrong colour for some kinds of grass, and the grey colour of the texture for some blocks
        // to which Minecraft gives another colour
        switch (material.name) {
            case "minecraft:tall_grass":
            case "minecraft:bush":
                return colourScheme.getColour(Material.get("minecraft:short_grass"));
            case "minecraft:large_fern":
                return colourScheme.getColour(Material.get("minecraft:fern"));
            case "minecraft:leaf_litter":
                return 0x875a3a;
            case "minecraft:mangrove_leaves":
                return 0x475914;
            case "minecraft:redstone_wire":
                return "0".equals((material.getProperty("power") != null) ? material.getProperty("power") : "0") ? 0x600000 : 0xd00000;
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

    /** Get the exact shape of a material, or {@code null} if it has a simple one. */
    BlockModel getModel(int id) {
        return models[id];
    }

    /** Get how much higher than the block itself this part of it is. */
    int getPartOffset(int id) {
        return partOffsets[id];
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
    private volatile BlockModel[] models = new BlockModel[256];
    private volatile Material[] materials = new Material[256];
    private volatile int[] otherParts = new int[256];
    private volatile byte[] partOffsets = new byte[256];

    /** What the colour tables contain for blocks that they do not know. */
    private static final int UNKNOWN_COLOUR = 0xff00ff;
}
