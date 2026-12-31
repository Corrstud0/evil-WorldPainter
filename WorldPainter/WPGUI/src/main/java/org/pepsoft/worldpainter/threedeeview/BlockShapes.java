package org.pepsoft.worldpainter.threedeeview;

import org.pepsoft.minecraft.Material;

import java.util.*;

import static org.pepsoft.minecraft.Constants.*;
import static org.pepsoft.minecraft.Material.LAYERS;
import static org.pepsoft.minecraft.Material.TYPE;

/**
 * The shapes in which blocks are shown in the 3D view. A shape is a number from 1 to 255. Shapes other than cubes and
 * plants consist of one or more boxes.
 */
final class BlockShapes {
    private BlockShapes() {
        // Prevent instantiation
    }

    /**
     * Get the shape of a material, or zero if it should not be shown.
     */
    static int getShape(Material material) {
        final String name = material.name;
        if (material.empty || material.isNamed(MC_WATER) || name.equals("minecraft:barrier") || name.equals("minecraft:structure_void") || name.equals("minecraft:light")) {
            return 0;
        } else if (OTHERS.containsKey(name)) {
            return OTHERS.get(name);
        } else if (material.leafBlock) {
            return LEAVES;
        } else if (name.endsWith("_coral_block")) {
            // These count as plants too
            return CUBE;
        } else if (name.endsWith("_coral_wall_fan")) {
            return WALL_FAN;
        } else if (name.endsWith("_coral_fan")) {
            return PETALS + 12;
        } else if (name.endsWith(":leaf_litter")) {
            return LITTER + getSegments(material, "segment_amount");
        } else if (name.endsWith(":pink_petals") || name.endsWith(":wildflowers")) {
            return PETALS + getSegments(material, "flower_amount");
        } else if (name.startsWith("minecraft:potted_") || name.endsWith("flower_pot")) {
            return POT;
        } else if (name.endsWith("cake")) {
            return CAKE;
        } else if (name.endsWith("candle")) {
            return CANDLE;
        } else if (name.endsWith("campfire")) {
            return SNOW + 2;
        } else if (name.endsWith("anvil")) {
            return ANVIL + (getFacing(material) & 1);
        } else if (name.endsWith("_wall_head") || name.endsWith("_wall_skull")) {
            return WALL_HEAD + getFacing(material);
        } else if (name.endsWith("_skull") || (name.endsWith("_head") && (! name.endsWith("piston_head")))) {
            return HEAD;
        } else if (name.endsWith("tripwire_hook")) {
            return HOOK + getFacing(material);
        } else if (name.endsWith("nether_portal")) {
            return PANE + (get(material, "axis", "x").equals("z") ? 5 : 10);
        } else if (material.isNamed(MC_SNOW)) {
            final int layers = material.getProperty(LAYERS, 1);
            return (layers >= 8) ? CUBE : (SNOW + Math.max(layers, 1) - 1);
        } else if (name.endsWith("_slab")) {
            final String type = material.getProperty(TYPE, "bottom");
            return type.equals("double") ? CUBE : (type.equals("top") ? UPPER_HALF : LOWER_HALF);
        } else if (name.endsWith("_stairs")) {
            return STAIRS + (isTop(material) ? 20 : 0) + Math.max(STAIR_SHAPES.indexOf(get(material, "shape", "straight")), 0) * 4 + getFacing(material);
        } else if (name.endsWith("_door")) {
            int side = getFacing(material) + 2;
            if (get(material, "open", "false").equals("true")) {
                side += get(material, "hinge", "left").equals("left") ? 1 : 3;
            }
            return PANEL + (side & 3);
        } else if (name.endsWith("_trapdoor")) {
            return get(material, "open", "false").equals("true") ? (PANEL + ((getFacing(material) + 2) & 3)) : (isTop(material) ? HATCH_TOP : HATCH);
        } else if (name.endsWith("ladder")) {
            return SHEETS + (1 << ((getFacing(material) + 2) & 3));
        } else if (name.endsWith(":vine") || name.endsWith("glow_lichen") || name.endsWith("sculk_vein") || name.endsWith("resin_clump")) {
            final int connections = getConnections(material);
            return ((connections == 0) && get(material, "down", "false").equals("true")) ? (LITTER + 12) : (SHEETS + connections);
        } else if (name.endsWith("_carpet") || name.endsWith("lily_pad") || name.endsWith("_plate")) {
            return CARPET;
        } else if (name.endsWith("rail")) {
            final String shape = get(material, "shape", "north_south");
            return shape.startsWith("ascending_") ? (SLOPE + Math.max(DIRECTIONS.indexOf(shape.substring(10)), 0)) : RAIL;
        } else if (name.endsWith("redstone_wire")) {
            return LITTER + 12;
        } else if (name.endsWith("_fence")) {
            return FENCE + getConnections(material);
        } else if (name.endsWith("_bars") || name.endsWith("_pane")) {
            return PANE + getConnections(material);
        } else if (name.endsWith("_wall")) {
            return WALL + getConnections(material) + (get(material, "up", "true").equals("false") ? 16 : 0);
        } else if (name.endsWith("_fence_gate")) {
            return GATE + (getFacing(material) & 1);
        } else if (name.endsWith("torch")) {
            return TORCH;
        } else if (name.endsWith("jack_o_lantern")) {
            return CUBE;
        } else if (name.endsWith("lantern")) {
            return LANTERN;
        } else if (name.endsWith("chain") || name.endsWith("_rod")) {
            return THIN_POST;
        } else if (name.endsWith("chest")) {
            return CHEST;
        } else if (name.endsWith("_shelf")) {
            return SHELF + getFacing(material);
        } else if (name.endsWith("_golem_statue")) {
            return STATUE;
        } else if (name.endsWith("_bed")) {
            return BED;
        } else if (name.endsWith("_path") || name.endsWith("farmland")) {
            return PATH;
        } else if (name.endsWith("_sign") || name.endsWith("_banner") || name.endsWith("lever") || name.endsWith("_button")
                || name.endsWith(":bamboo") || name.endsWith("dripstone") || name.endsWith(":icicle") || name.endsWith("sulfur_spike")) {
            return POST;
        } else if (name.endsWith("cactus") || name.endsWith("melon") || name.endsWith("pumpkin") || material.isNamed(MC_LAVA)) {
            return CUBE;
        } else if (FLOWERS.contains(name) || name.endsWith("_tulip")) {
            return FLOWER;
        } else if (material.vegetation || material.insubstantial || name.endsWith("_sapling") || name.endsWith("vine") || name.endsWith("vines")
                || name.endsWith("ice_crystal") || name.endsWith("red_shrub") || name.endsWith("shelf_mushroom")) {
            return PLANT;
        } else {
            return CUBE;
        }
    }

    /**
     * Whether a shape is a plant that stands or lies on the ground.
     */
    static boolean isPlant(int shape) {
        return isUpright(shape) || isFlat(shape) || (shape == PLANT_MODEL);
    }

    /**
     * Whether a shape is a plant that consists of two crossed planes.
     */
    static boolean isUpright(int shape) {
        return (shape == PLANT) || (shape == FLOWER);
    }

    /**
     * Whether a shape is a sheet, of which only the top and bottom are shown and which doesn't cast a shadow.
     */
    static boolean isFlat(int shape) {
        return (shape >= LITTER) && (shape < SLOPE + 4);
    }

    /**
     * Get the number of a shape that consists of one to four quarters of a block.
     */
    private static int getSegments(Material material, String property) {
        return Math.max("1234".indexOf(get(material, property, "1")), 0) * 4 + getFacing(material);
    }

    private static String get(Material material, String property, String defaultValue) {
        final String value = material.getProperty(property);
        return (value != null) ? value : defaultValue;
    }

    private static boolean isTop(Material material) {
        return get(material, "half", "bottom").equals("top");
    }

    /** Get the direction in which a block is facing: 0 for north, 1 for east, 2 for south and 3 for west. */
    private static int getFacing(Material material) {
        return Math.max(DIRECTIONS.indexOf(get(material, "facing", "north")), 0);
    }

    /** Get the sides on which a block is connected, as a bit mask. */
    private static int getConnections(Material material) {
        int connections = 0;
        for (int i = 0; i < 4; i++) {
            final String value = get(material, DIRECTIONS.get(i), "false");
            if (! (value.equals("false") || value.equals("none"))) {
                connections |= 1 << i;
            }
        }
        return connections;
    }

    private static void define(int shape, double[]... boxes) {
        BOXES[shape] = boxes;
    }

    /** Create a box, with the coordinates in sixteenths of a block. */
    private static double[] box(double x1, double y1, double z1, double x2, double y2, double z2) {
        return new double[] {x1 / 16, y1 / 16, z1 / 16, x2 / 16, y2 / 16, z2 / 16};
    }

    /** Turn a box clockwise a number of quarter turns. */
    private static double[] turn(double[] box, int turns) {
        for (int i = 0; i < turns; i++) {
            box = new double[] {1 - box[4], box[0], box[2], 1 - box[1], box[3], box[5]};
        }
        return box;
    }

    static final int CUBE = 1, LEAVES = 2, PLANT = 3, FLOWER = 8;
    private static final int POST = 4, LOWER_HALF = 5, UPPER_HALF = 6, SNOW = 10, STAIRS = 20, FENCE = 60, PANE = 80, WALL = 100,
            PANEL = 132, HATCH = 140, HATCH_TOP = 141, CHEST = 142, BED = 143, PATH = 144, GATE = 145, TORCH = 150, LANTERN = 151, THIN_POST = 152, SHEETS = 160,
            SHELF = 180, STATUE = 184, POT = 185, CAKE = 186, CANDLE = 187, HEAD = 188, BREWING_STAND = 189, ANVIL = 190, WALL_HEAD = 192, EGGS = 196, LITTER = 200, PETALS = 216, WALL_FAN = 232, RAIL = 233, HOOK = 238;
    /** Rails that go up towards the north; the next three are for the other directions. */
    static final int SLOPE = 234;
    static final int CARPET = 7;
    /**
     * For blocks which have a {@link BlockModel}; the second one is for things which stand or lie on the ground, such as plants
     * and rails.
     */
    static final int MODEL = 254, PLANT_MODEL = 253;

    /**
     * The boxes of which every shape consists, or {@code null} for shapes that are drawn in another way. Every box
     * consists of the lowest X (east), Y (south) and Z (up) coordinates followed by the highest ones.
     */
    static final double[][][] BOXES = new double[256][][];

    private static final List<String> DIRECTIONS = Arrays.asList("north", "east", "south", "west");
    private static final List<String> STAIR_SHAPES = Arrays.asList("straight", "outer_left", "outer_right", "inner_left", "inner_right");
    private static final Set<String> FLOWERS = new HashSet<>(Arrays.asList("minecraft:dandelion", "minecraft:golden_dandelion", "minecraft:poppy", "minecraft:blue_orchid",
            "minecraft:allium", "minecraft:azure_bluet", "minecraft:oxeye_daisy", "minecraft:cornflower", "minecraft:lily_of_the_valley",
            "minecraft:wither_rose", "minecraft:torchflower", "minecraft:red_mushroom", "minecraft:brown_mushroom"));

    /** Blocks of which the shape can't be derived from their name or properties. */
    private static final Map<String, Integer> OTHERS = new HashMap<>();

    static {
        for (String name: new String[] {"snow_block", "bee_nest", "powder_snow", "sea_lantern", "chorus_flower"}) {
            OTHERS.put("minecraft:" + name, CUBE);
        }
        for (String name: new String[] {"small_amethyst_bud", "medium_amethyst_bud", "large_amethyst_bud", "amethyst_cluster"}) {
            OTHERS.put("minecraft:" + name, PLANT);
        }
        for (String name: new String[] {"sculk_sensor", "calibrated_sculk_sensor", "sculk_shrieker", "stonecutter"}) {
            OTHERS.put("minecraft:" + name, LOWER_HALF);
        }
        OTHERS.put("minecraft:comparator", CARPET);
        OTHERS.put("minecraft:repeater", CARPET);
        // The other heights are the same as those of layers of snow
        OTHERS.put("minecraft:daylight_detector", SNOW + 2);
        OTHERS.put("minecraft:dried_ghast", SNOW + 4);
        OTHERS.put("minecraft:enchanting_table", SNOW + 5);
        OTHERS.put("minecraft:end_portal_frame", SNOW + 5);
        OTHERS.put("minecraft:frogspawn", LITTER + 12);
        OTHERS.put("minecraft:tripwire", LITTER + 12);
        OTHERS.put("minecraft:chorus_plant", WALL + 16);
        OTHERS.put("minecraft:brewing_stand", BREWING_STAND);
        OTHERS.put("minecraft:turtle_egg", EGGS);
        OTHERS.put("minecraft:heavy_core", HEAD);
        OTHERS.put("minecraft:bubble_column", 0);
        define(POT, box(5, 5, 0, 11, 11, 6));
        define(CAKE, box(1, 1, 0, 15, 15, 8));
        define(CANDLE, box(7, 7, 0, 9, 9, 6));
        define(HEAD, box(4, 4, 0, 12, 12, 8));
        define(BREWING_STAND, box(1, 1, 0, 15, 15, 2), box(7, 7, 2, 9, 9, 14));
        define(WALL_FAN, box(0, 0, 8, 16, 16, 8.5));
        define(RAIL, box(0, 0, 0.5, 16, 16, 1));
        define(EGGS, box(4, 4, 0, 12, 12, 7));
        for (int i = 0; i < 2; i++) {
            define(ANVIL + i, turn(box(2, 2, 0, 14, 14, 4), i), turn(box(6, 4, 4, 10, 12, 10), i), turn(box(3, 0, 10, 13, 16, 16), i));
        }
        for (int i = 0; i < 4; i++) {
            define(HOOK + i, turn(box(6, 14, 1, 10, 16, 9), i));
            define(WALL_HEAD + i, turn(box(4, 8, 4, 12, 16, 12), i));
            for (int j = 0; j < 2; j++) {
                final int shape = ((j == 0) ? LITTER : PETALS) + i;
                final double bottom = (j == 0) ? 0 : 2.5, top = bottom + 0.5;
                final double[] half = turn(box(0, 0, bottom, 8, 16, top), i);
                define(shape, turn(box(0, 0, bottom, 8, 8, top), i));
                define(shape + 4, half);
                define(shape + 8, half, turn(box(8, 8, bottom, 16, 16, top), i));
                define(shape + 12, box(0, 0, bottom, 16, 16, top));
            }
        }
        define(POST, box(6, 6, 0, 10, 10, 16));
        define(LOWER_HALF, box(0, 0, 0, 16, 16, 8));
        define(UPPER_HALF, box(0, 0, 8, 16, 16, 16));
        define(CARPET, box(0, 0, 0, 16, 16, 2));
        define(HATCH, box(0, 0, 0, 16, 16, 3));
        define(HATCH_TOP, box(0, 0, 13, 16, 16, 16));
        define(CHEST, box(1, 1, 0, 15, 15, 14));
        define(BED, box(0, 0, 3, 16, 16, 9));
        define(PATH, box(0, 0, 0, 16, 16, 15));
        define(TORCH, box(7, 7, 0, 9, 9, 10));
        define(LANTERN, box(5, 5, 0, 11, 11, 9));
        define(THIN_POST, box(7, 7, 0, 9, 9, 16));
        define(STATUE, box(4, 4, 0, 12, 12, 15));
        for (int i = 0; i < 7; i++) {
            define(SNOW + i, box(0, 0, 0, 16, 16, (i + 1) * 2));
        }
        for (int i = 0; i < 4; i++) {
            define(PANEL + i, turn(box(0, 0, 0, 16, 3, 16), i));
            define(SHELF + i, turn(box(0, 13, 0, 16, 16, 16), i), turn(box(0, 11, 0, 16, 13, 4), i), turn(box(0, 11, 12, 16, 13, 16), i));
            for (int half = 0; half < 2; half++) {
                final int bottom = (half == 0) ? 8 : 0, top = bottom + 8;
                final double[] slab = box(0, 0, 8 - bottom, 16, 16, 16 - bottom);
                final double[] step = turn(box(0, 0, bottom, 16, 8, top), i);
                final int shape = STAIRS + half * 20 + i;
                define(shape, slab, step);
                define(shape + 4, slab, turn(box(0, 0, bottom, 8, 8, top), i));
                define(shape + 8, slab, turn(box(8, 0, bottom, 16, 8, top), i));
                define(shape + 12, slab, step, turn(box(0, 8, bottom, 8, 16, top), i));
                define(shape + 16, slab, step, turn(box(8, 8, bottom, 16, 16, top), i));
            }
        }
        for (int i = 0; i < 2; i++) {
            define(GATE + i, turn(box(0, 7, 5, 2, 9, 16), i), turn(box(14, 7, 5, 16, 9, 16), i), turn(box(2, 7, 6, 14, 9, 15), i));
        }
        for (int connections = 0; connections < 16; connections++) {
            final List<double[]> fence = new ArrayList<>(), pane = new ArrayList<>(), wall = new ArrayList<>(), sheets = new ArrayList<>();
            fence.add(box(6, 6, 0, 10, 10, 16));
            pane.add(box(7, 7, 0, 9, 9, 16));
            for (int i = 0; i < 4; i++) {
                if ((connections & (1 << i)) != 0) {
                    fence.add(turn(box(7, 0, 6, 9, 6, 9), i));
                    fence.add(turn(box(7, 0, 12, 9, 6, 15), i));
                    pane.add(turn(box(7, 0, 0, 9, 7, 16), i));
                    wall.add(turn(box(5, 0, 0, 11, 8, 14), i));
                    sheets.add(turn(box(0, 0.5, 0, 16, 1, 16), i));
                }
            }
            if (connections == 0) {
                sheets.add(box(0, 0, 15, 16, 16, 15.5));
            }
            define(FENCE + connections, fence.toArray(new double[0][]));
            define(PANE + connections, pane.toArray(new double[0][]));
            define(WALL + connections + 16, wall.isEmpty() ? new double[][] {box(4, 4, 0, 12, 12, 16)} : wall.toArray(new double[0][]));
            wall.add(box(4, 4, 0, 12, 12, 16));
            define(WALL + connections, wall.toArray(new double[0][]));
            define(SHEETS + connections, sheets.toArray(new double[0][]));
        }
    }
}
