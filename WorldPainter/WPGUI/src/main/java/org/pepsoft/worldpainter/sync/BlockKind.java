package org.pepsoft.worldpainter.sync;

import org.pepsoft.minecraft.Material;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What a block in an existing map is, as far as that matters for recognising what stands on the ground.
 */
enum BlockKind {
    AIR, FLUID, ICE,
    /** A layer of snow. */
    SNOW,
    /** Small natural things which stand on the ground or hang from something else. */
    PLANT,
    LOG, LEAVES,
    /** Something that does not occur in a natural landscape, and has therefore probably been built. */
    BUILDING,
    /** Anything else that is natural. */
    GROUND;

    static BlockKind of(Material material) {
        // This is by far the most common case. Threads may overwrite each other's entries, but that is harmless
        final int slot = System.identityHashCode(material) & (RECENT.length - 1);
        final Entry recent = RECENT[slot];
        if ((recent != null) && (recent.material == material)) {
            return recent.kind;
        }
        // Unlike the other method this never has to wait for other threads
        BlockKind kind = CACHE.get(material);
        if (kind == null) {
            kind = CACHE.computeIfAbsent(material, BlockKind::determine);
        }
        RECENT[slot] = new Entry(material, kind);
        return kind;
    }

    /**
     * Whether a block needs to be in water.
     */
    static boolean isAquatic(Material material) {
        final String name = material.simpleName;
        return name.startsWith("kelp") || name.endsWith("seagrass") || name.equals("sea_pickle") || name.contains("coral") || "true".equals(material.getProperty("waterlogged"));
    }

    /**
     * Whether you can look through a block well enough to consider it part of a cave, rather than of its walls.
     */
    static boolean isOpen(Material material) {
        switch (of(material)) {
            case AIR:
            case PLANT:
            case SNOW:
                return true;
            case GROUND:
            case BUILDING:
                // Blocks that are not in the database are most likely solid
                return (! material.opaque) && (material.category != Material.CATEGORY_UNKNOWN) && (! material.simpleName.contains("glass"));
            default:
                return false;
        }
    }

    /**
     * Get the current name of a block that has been renamed since the version for which WorldPainter exports.
     */
    static String getCurrentName(String name) {
        return RENAMED.getOrDefault(name, name);
    }

    private static BlockKind determine(Material material) {
        final String name = material.simpleName;
        if (material.air || name.equals("air") || name.endsWith("_air") || name.equals("light") || name.equals("structure_void")) {
            return AIR;
        } else if (name.equals("water") || name.equals("lava") || name.equals("bubble_column")) {
            return FLUID;
        } else if (name.equals("ice") || name.equals("frosted_ice")) {
            return ICE;
        } else if (name.equals("snow")) {
            return SNOW;
        } else if (! "minecraft".equals(material.namespace)) {
            // From a mod or data pack
            return BUILDING;
        } else if (name.startsWith("potted_") || name.startsWith("stripped_") || BUILT.contains(name) || name.contains("brick") || name.startsWith("polished_") || name.startsWith("chiseled_") || name.startsWith("cut_")) {
            return BUILDING;
        } else if (name.endsWith("_leaves") || LIKE_LEAVES.contains(name)) {
            return LEAVES;
        } else if (name.endsWith("_log") || name.endsWith("_wood") || name.endsWith("_hyphae") || LIKE_LOGS.contains(name)) {
            return LOG;
        } else if (name.endsWith("_sapling") || PLANTS.contains(name) || name.startsWith("cave_vines") || name.endsWith("coral") || name.endsWith("coral_fan") || name.endsWith("coral_wall_fan")
                || (material.natural && material.vegetation && (! name.endsWith("_block")))) {
            return PLANT;
        } else {
            return (material.natural || NEW_GROUND.contains(name)) ? GROUND : BUILDING;
        }
    }

    private static final Map<Material, BlockKind> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, String> RENAMED = Map.of("minecraft:grass", "minecraft:short_grass", "minecraft:grass_path", "minecraft:dirt_path",
            "minecraft:sign", "minecraft:oak_sign", "minecraft:wall_sign", "minecraft:oak_wall_sign", "minecraft:chain", "minecraft:iron_chain");
    private static final Set<String> BUILT = Set.of("carved_pumpkin", "dried_ghast", "nether_wart", "raw_iron_block", "raw_copper_block", "raw_gold_block", "wheat", "carrots", "potatoes", "beetroots");
    private static final Set<String> LIKE_LEAVES = Set.of("nether_wart_block", "warped_wart_block", "shroomlight", "brown_mushroom_block", "red_mushroom_block", "mangrove_propagule", "pale_hanging_moss");
    private static final Set<String> LIKE_LOGS = Set.of("mushroom_stem", "crimson_stem", "warped_stem", "mangrove_roots", "creaking_heart");
    private static final Set<String> PLANTS = Set.of("short_grass", "grass", "tall_grass", "fern", "large_fern", "leaf_litter", "vine", "cocoa", "bee_nest", "bamboo", "bush", "dandelion", "golden_dandelion", "sea_pickle",
            "pumpkin", "melon", "cobweb", "pitcher_plant", "torchflower", "wither_rose", "cactus", "sugar_cane", "kelp", "kelp_plant", "seagrass", "tall_seagrass", "amethyst_cluster", "small_amethyst_bud",
            "medium_amethyst_bud", "large_amethyst_bud", "resin_clump", "sculk_vein", "frogspawn", "fire", "soul_fire", "pointed_dripstone", "turtle_egg", "sniffer_egg", "brown_mushroom", "red_mushroom",
            "icicle", "ice_crystal", "sulfur_spike", "red_shrub", "shelf_mushroom");
    /** Natural blocks from later versions of Minecraft, which WorldPainter doesn't know. */
    private static final Set<String> NEW_GROUND = Set.of("brittle_ice", "cinnabar", "sulfur", "potent_sulfur");
    private static final Entry[] RECENT = new Entry[1024];

    private static final class Entry {
        Entry(Material material, BlockKind kind) {
            this.material = material;
            this.kind = kind;
        }

        final Material material;
        final BlockKind kind;
    }
}
