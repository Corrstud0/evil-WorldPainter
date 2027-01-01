package org.pepsoft.worldpainter.syncplugin;

import java.util.*;
import java.util.function.UnaryOperator;

/**
 * What is needed to know about things that aren't blocks, such as mobs, minecarts and paintings, and to move them. They are
 * in the format of the files of the server.
 */
final class Entities {
    private Entities() {
        // Prevent instantiation
    }

    static String getType(Map<String, Object> entity) {
        return (entity.get("id") instanceof String type) ? type : "";
    }

    static UUID getId(Map<String, Object> entity) {
        return ((entity.get("UUID") instanceof int[] parts) && (parts.length == 4)) ? new UUID(((long) parts[0] << 32) | (parts[1] & 0xffffffffL), ((long) parts[2] << 32) | (parts[3] & 0xffffffffL)) : null;
    }

    static double[] getLocation(Map<String, Object> entity) {
        final double[] location = new double[3];
        final List<?> list = Nbt.getList(entity.get("Pos"));
        for (int i = 0; i < Math.min(list.size(), 3); i++) {
            location[i] = ((Number) list.get(i)).doubleValue();
        }
        return location;
    }

    /**
     * Get the coordinates of the block in which it is.
     */
    static int[] getBlock(Map<String, Object> entity) {
        if ((entity.get("block_pos") instanceof int[] block) && (block.length == 3)) {
            return block;
        }
        final double[] location = getLocation(entity);
        return new int[] {(int) Math.floor(location[0]), (int) Math.floor(location[1]), (int) Math.floor(location[2])};
    }

    /**
     * Whether it hangs on a block.
     */
    static boolean isAttached(Map<String, Object> entity) {
        return FRAMES.contains(getType(entity)) || getType(entity).equals(PAINTING);
    }

    /**
     * Get the coordinates of the block on which something hangs.
     */
    static int[] getSupport(Map<String, Object> entity) {
        final int[] block = getBlock(entity).clone();
        if (getType(entity).equals(PAINTING)) {
            final int side = Nbt.getInt(entity.get("facing"), 0) & 3;
            block[0] -= SIDES[side][0];
            block[2] -= SIDES[side][1];
        } else {
            switch (Nbt.getInt(entity.get("Facing"), 0)) {
                case 0 -> block[1]++;
                case 1 -> block[1]--;
                case 2 -> block[2]++;
                case 3 -> block[2]--;
                case 4 -> block[0]++;
                case 5 -> block[0]--;
            }
        }
        return block;
    }

    static boolean isDisplay(Map<String, Object> entity) {
        return getType(entity).endsWith("_display") || getType(entity).equals("minecraft:interaction");
    }

    /**
     * Whether it is something that belongs to a building and does not live.
     */
    static boolean isDecoration(Map<String, Object> entity) {
        return isAttached(entity) || isDisplay(entity) || getType(entity).equals("minecraft:armor_stand");
    }

    static boolean isLeash(Map<String, Object> entity) {
        return getType(entity).equals("minecraft:leash_knot");
    }

    /**
     * Whether it can suffocate.
     */
    static boolean isLiving(Map<String, Object> entity) {
        return entity.containsKey("HurtTime");
    }

    /**
     * Move something, and what rides it.
     *
     * @param x     How many blocks.
     * @param y     How many blocks.
     * @param z     How many blocks.
     * @param turns How many quarter turns it is turned clockwise around the column at 0,0 before that.
     */
    static Map<String, Object> move(Map<String, Object> entity, int x, int y, int z, int turns) {
        final Map<String, Object> result = new LinkedHashMap<>(entity);
        final double[] location = getLocation(entity);
        double newX = location[0], newZ = location[2];
        // The other side of a block becomes the one with the lowest coordinates
        switch (turns) {
            case 1 -> {
                newX = 1 - location[2];
                newZ = location[0];
            }
            case 2 -> {
                newX = 1 - location[0];
                newZ = 1 - location[2];
            }
            case 3 -> {
                newX = location[2];
                newZ = 1 - location[0];
            }
        }
        result.put("Pos", new Nbt.TagList(6, List.of(newX + x, location[1] + y, newZ + z)));
        if ((entity.get("block_pos") instanceof int[] block) && (block.length == 3)) {
            final int[] newBlock = switch (turns) {
                case 1 -> new int[] {-block[2], block[1], block[0]};
                case 2 -> new int[] {-block[0], block[1], -block[2]};
                case 3 -> new int[] {block[2], block[1], -block[0]};
                default -> block.clone();
            };
            newBlock[0] += x;
            newBlock[1] += y;
            newBlock[2] += z;
            result.put("block_pos", newBlock);
        }
        if (turns != 0) {
            final List<?> rotation = Nbt.getList(entity.get("Rotation"));
            if (rotation.size() == 2) {
                result.put("Rotation", new Nbt.TagList(5, List.of((((Number) rotation.get(0)).floatValue() + turns * 90) % 360, ((Number) rotation.get(1)).floatValue())));
            }
            if (entity.get("facing") instanceof Byte side) {
                result.put("facing", (byte) ((side + turns) & 3));
            }
            if (FRAMES.contains(getType(entity)) && (entity.get("Facing") instanceof Byte side)) {
                final int index = CLOCKWISE.indexOf((int) side);
                if (index != -1) {
                    result.put("Facing", CLOCKWISE.get((index + turns) & 3).byteValue());
                } else {
                    // It lies on the floor or hangs from the ceiling. A map always turns by a quarter, other things by half of that
                    final int steps = ((side == 1) ? 1 : -1) * turns * ("minecraft:filled_map".equals(Nbt.getCompound(entity.get("Item")).get("id")) ? 1 : 2);
                    result.put("ItemRotation", (byte) ((Nbt.getInt(entity.get("ItemRotation"), 0) + steps) & 7));
                }
            }
        }
        return withPassengers(result, passenger -> move(passenger, x, y, z, turns));
    }

    /**
     * Move something that isn't attached to anything, and what rides it.
     */
    static Map<String, Object> move(Map<String, Object> entity, double x, double y, double z) {
        final double[] location = getLocation(entity);
        final Map<String, Object> result = new LinkedHashMap<>(entity);
        result.put("Pos", new Nbt.TagList(6, List.of(location[0] + x, location[1] + y, location[2] + z)));
        return withPassengers(result, passenger -> move(passenger, x, y, z));
    }

    /**
     * Make sure that something doesn't fall any more.
     */
    static Map<String, Object> stop(Map<String, Object> entity) {
        final Map<String, Object> result = new LinkedHashMap<>(entity);
        result.computeIfPresent("Motion", (key, value) -> new Nbt.TagList(6, List.of(0.0, 0.0, 0.0)));
        result.computeIfPresent("fall_distance", (key, value) -> 0.0);
        return result;
    }

    /**
     * Get what matters about something, without what changes all the time.
     */
    static Map<String, Object> getEssence(Map<String, Object> entity) {
        final Map<String, Object> result = new LinkedHashMap<>(entity);
        result.keySet().removeAll(CHANGEABLE);
        return withPassengers(result, Entities::getEssence);
    }

    /**
     * Do something with everything that rides something, if anything does.
     */
    private static Map<String, Object> withPassengers(Map<String, Object> entity, UnaryOperator<Map<String, Object>> operator) {
        if (! Nbt.getList(entity.get("Passengers")).isEmpty()) {
            entity.put("Passengers", new Nbt.TagList(10, Nbt.getList(entity.get("Passengers")).stream().map(Nbt::getCompound).map(operator).toList()));
        }
        return entity;
    }

    /**
     * Make something, and what rides it, something else that is only the same in every other way.
     */
    static Map<String, Object> withoutId(Map<String, Object> entity) {
        final Map<String, Object> result = new LinkedHashMap<>(entity);
        result.remove("UUID");
        return withPassengers(result, Entities::withoutId);
    }

    /** What changes all the time by itself, or because something is moved. */
    private static final Set<String> CHANGEABLE = Set.of("Pos", "Motion", "Rotation", "OnGround", "fall_distance", "Air", "HurtTime", "HurtByTimestamp", "Brain", "Age", "ForcedAge", "InLove", "PortalCooldown", "TicksFrozen",
            "Fire", "block_pos", "last_hurt_by_mob", "ticks_since_last_hurt_by_mob");
    private static final String PAINTING = "minecraft:painting";
    private static final Set<String> FRAMES = Set.of("minecraft:item_frame", "minecraft:glow_item_frame");
    /** South, west, north and east, which is the order in which paintings number them. */
    private static final int[][] SIDES = {{0, 1}, {-1, 0}, {0, -1}, {1, 0}};
    /** North, east, south and west, by the numbers that item frames use. */
    private static final List<Integer> CLOCKWISE = List.of(2, 5, 3, 4);
}
