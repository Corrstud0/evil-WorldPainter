package org.pepsoft.worldpainter.sync;

import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.threedeeview.DefaultProperties;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns locations and blocks in quarter turns, clockwise as seen from above.
 */
final class Turning {
    private Turning() {
        // Prevent instantiation
    }

    /**
     * Turn a location around the column at 0,0.
     *
     * @return The new x coordinate.
     */
    static int getX(int x, int z, int turns) {
        switch (turns & 3) {
            case 1:
                return -z;
            case 2:
                return -x;
            case 3:
                return z;
            default:
                return x;
        }
    }

    /**
     * @return The new z coordinate.
     */
    static int getZ(int x, int z, int turns) {
        // This is a quarter turn behind
        return getX(z, -x, turns);
    }

    /**
     * Get what a block becomes when what it belongs to is turned.
     */
    static Material turn(Material material, int turns) {
        if ((turns & 3) == 0) {
            return material;
        }
        // They may have been left out
        final Map<String, String> properties = new HashMap<>(DefaultProperties.get(material.name));
        if (material.getProperties() != null) {
            properties.putAll(material.getProperties());
        }
        final Map<String, String> result = new HashMap<>(properties);
        properties.forEach((name, value) -> {
            switch (name) {
                case "facing":
                    result.put(name, turnDirection(value, turns));
                    break;
                case "axis":
                    if ((turns & 1) != 0) {
                        result.put(name, value.equals("x") ? "z" : (value.equals("z") ? "x" : value));
                    }
                    break;
                case "rotation":
                    // Signs, banners and heads
                    try {
                        result.put(name, Integer.toString((Integer.parseInt(value) + turns * 4) & 0xf));
                    } catch (NumberFormatException e) {
                        // Something else, from a mod
                    }
                    break;
                case "orientation":
                    // The front, and the side that is up
                    final String[] directions = value.split("_");
                    for (int i = 0; i < directions.length; i++) {
                        directions[i] = turnDirection(directions[i], turns);
                    }
                    result.put(name, String.join("_", directions));
                    break;
                case "shape":
                    result.put(name, turnRail(value, turns));
                    break;
                default:
                    break;
            }
        });
        if (properties.keySet().containsAll(DIRECTIONS)) {
            // Fences, walls, vines, redstone, etc.
            for (String direction: DIRECTIONS) {
                result.put(turnDirection(direction, turns), properties.get(direction));
            }
        }
        return result.equals(properties) ? material : Material.get(material.name, result);
    }

    private static String turnDirection(String direction, int turns) {
        final int index = DIRECTIONS.indexOf(direction);
        // Leave up and down the way they are
        return (index != -1) ? DIRECTIONS.get((index + turns) & 3) : direction;
    }

    private static String turnRail(String shape, int turns) {
        if (shape.startsWith("ascending_")) {
            return "ascending_" + turnDirection(shape.substring(10), turns);
        } else if (shape.equals("north_south") || shape.equals("east_west")) {
            return ((turns & 1) == 0) ? shape : (shape.equals("north_south") ? "east_west" : "north_south");
        }
        final int index = CURVES.indexOf(shape);
        // Something else are the corners of stairs, which don't change
        return (index != -1) ? CURVES.get((index + turns) & 3) : shape;
    }

    private static final List<String> DIRECTIONS = Arrays.asList("north", "east", "south", "west"), CURVES = Arrays.asList("north_east", "south_east", "south_west", "north_west");
}
