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
        } else if (material.leafBlock) {
            return LEAVES;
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
        } else if (name.endsWith(":vine") || name.endsWith("glow_lichen") || name.endsWith("sculk_vein")) {
            return SHEETS + getConnections(material);
        } else if (name.endsWith("_carpet") || name.endsWith("lily_pad") || name.endsWith("_plate") || name.endsWith("rail") || name.endsWith("redstone_wire")) {
            return CARPET;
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
        } else if (name.endsWith("candle") || name.endsWith("_sign") || name.endsWith("_banner") || name.endsWith("lever") || name.endsWith("_button")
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
            SHELF = 180, STATUE = 184;
    static final int CARPET = 7;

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

    static {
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
