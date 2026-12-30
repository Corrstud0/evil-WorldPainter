package org.pepsoft.worldpainter.syncplugin;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Shows where the cameras of the 3D views of WorldPainter are, so that players can see them and go there. The markers only
 * exist in memory: they are never saved in the world, and disappear when WorldPainter stops reporting where the camera is.
 */
final class Cameras {
    Cameras(SyncPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Report where a camera is. May be invoked on any thread.
     *
     * @param client Identifies the 3D view.
     * @param name   The name that the user has chosen. May be empty.
     * @return The name under which it is shown, which is different from that of all the others.
     */
    synchronized String show(String client, String name, String world, double x, double y, double z, float yaw, float pitch) throws SyncException {
        if (! (Math.max(Math.abs(x), Math.abs(z)) < 30000000) || ! (Math.abs(y) < 10000) || (! Float.isFinite(yaw)) || (! Float.isFinite(pitch))) {
            throw new SyncException("Invalid location");
        }
        if (client.isEmpty()) {
            throw new SyncException("Invalid client");
        }
        if (Bukkit.getWorld(world) == null) {
            throw new SyncException("There is no world named " + world + " loaded on the server.");
        }
        final Camera previous = cameras.get(client);
        if ((previous == null) && (cameras.size() >= MAX_CAMERAS)) {
            throw new SyncException("Too many cameras are shown on the server already.");
        }
        name = cleanName(name);
        pitch = Math.clamp(pitch, -90.0f, 90.0f);
        final long now = System.nanoTime();
        final boolean moved = (previous == null) || (! previous.isAt(world, x, y, z, yaw, pitch));
        final Camera camera = new Camera(name, ((previous != null) && previous.name.equals(name)) ? previous.label : createLabel(client, name), (previous != null) ? previous.colour : chooseColour(client, name),
                world, x, y, z, yaw, pitch, now, moved ? now : previous.moved);
        cameras.put(client, camera);
        if (previous == null) {
            plugin.getLogger().info("Showing the camera of WorldPainter in " + world + ": " + camera.label);
        }
        return camera.label;
    }

    /**
     * Leave out everything that does not belong in a name. WorldPainter does the same.
     */
    static String cleanName(String name) {
        name = name.replaceAll("[^\\p{L}\\p{M}\\p{N} _.-]", "").trim().replaceAll(" +", " ");
        return (name.codePointCount(0, name.length()) > MAX_NAME_LENGTH) ? name.substring(0, name.offsetByCodePoints(0, MAX_NAME_LENGTH)).trim() : name;
    }

    private String createLabel(String client, String name) {
        final String base = name.isEmpty() ? DEFAULT_NAME : name;
        String label = base;
        for (int i = 2; isLabelUsed(client, label); i++) {
            label = base + " " + i;
        }
        return label;
    }

    private boolean isLabelUsed(String client, String label) {
        return cameras.entrySet().stream().anyMatch(entry -> (! entry.getKey().equals(client)) && entry.getValue().label.equalsIgnoreCase(label));
    }

    /**
     * Choose a colour that is not used yet, and that is the same every time for the same name if possible.
     */
    private int chooseColour(String client, String name) {
        final int first = Math.floorMod((name.isEmpty() ? client : name.toLowerCase(Locale.ROOT)).hashCode(), COLOURS.size());
        for (int i = 0; i < COLOURS.size(); i++) {
            final int colour = COLOURS.get((first + i) % COLOURS.size());
            if (cameras.values().stream().noneMatch(camera -> camera.colour == colour)) {
                return colour;
            }
        }
        return COLOURS.get(first);
    }

    /**
     * Get the names of all cameras that are shown.
     */
    List<String> getLabels() {
        return cameras.values().stream().map(Camera::label).sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    /**
     * Report where the cameras in a world are. May be invoked on any thread.
     *
     * @param client The 3D view that asks for them, of which the own camera is left out.
     */
    void describe(String world, String client, Properties response) {
        int count = 0;
        for (Map.Entry<String, Camera> entry: cameras.entrySet()) {
            final Camera camera = entry.getValue();
            if (camera.world.equals(world) && (! entry.getKey().equals(client))) {
                response.setProperty("camera." + count++, Players.round(camera.x) + " " + Players.round(camera.y) + " " + Players.round(camera.z) + " " + Players.round(camera.yaw) + " " + Players.round(camera.pitch) + " " + Integer.toHexString(camera.colour) + " " + camera.label);
            }
        }
        response.setProperty("cameras", Integer.toString(count));
    }

    /**
     * Find a camera for a player, who is told if there is none.
     *
     * @param label The name of the camera, or an empty string for the one that was moved last.
     * @return The 3D view that it belongs to, or {@code null}.
     */
    String findClient(Player player, String label) {
        final Camera camera = label.isEmpty() ? cameras.values().stream().max(Comparator.comparingLong(Camera::moved)).orElse(null) : find(label);
        if ((camera == null) && (! cameras.isEmpty())) {
            player.sendMessage("There is no camera named " + label + ". These are shown now: " + String.join(", ", getLabels()));
            return null;
        }
        final String client = (camera != null) ? cameras.entrySet().stream().filter(entry -> entry.getValue().label.equals(camera.label)).map(Map.Entry::getKey).findFirst().orElse(null) : null;
        if ((client == null) || (Bukkit.getWorld(camera.world) == null)) {
            player.sendMessage("No WorldPainter camera is shown now. It is turned on in the 3D view, with Options > Show my camera on the server");
            return null;
        }
        return client;
    }

    /** Get where a camera is, or {@code null} if it is not shown any more. */
    Location getLocation(String client) {
        final Camera camera = cameras.get(client);
        final World world = (camera != null) ? Bukkit.getWorld(camera.world) : null;
        return (world != null) ? camera.getLocation(world) : null;
    }

    String getLabel(String client) {
        final Camera camera = cameras.get(client);
        return (camera != null) ? camera.label : DEFAULT_NAME;
    }

    /** Get the entities that represent a camera. Has to be invoked on the main thread. */
    List<Entity> getMarker(String client) {
        final Marker marker = markers.get(client);
        return (marker != null) ? marker.entities : List.of();
    }

    /**
     * Get the camera with a name, or if there is none, the only one of which the name starts with it.
     */
    private Camera find(String label) {
        final List<Camera> matches = cameras.values().stream().filter(camera -> camera.label.regionMatches(true, 0, label, 0, label.length())).toList();
        return matches.stream().filter(camera -> camera.label.equalsIgnoreCase(label)).findFirst().orElse((matches.size() == 1) ? matches.getFirst() : null);
    }

    /**
     * Stop showing a camera. May be invoked on any thread.
     */
    synchronized void hide(String client) {
        cameras.remove(client);
    }

    /**
     * Update the markers. Has to be invoked regularly, on the main thread.
     */
    void tick() {
        if (cameras.isEmpty() && markers.isEmpty()) {
            return;
        }
        final long now = System.nanoTime();
        cameras.values().removeIf(camera -> now - camera.time > MAX_AGE);
        for (Iterator<Map.Entry<String, Marker>> i = markers.entrySet().iterator(); i.hasNext(); ) {
            final Map.Entry<String, Marker> entry = i.next();
            if (! cameras.containsKey(entry.getKey())) {
                entry.getValue().remove();
                i.remove();
            }
        }
        cameras.forEach((client, camera) -> markers.computeIfAbsent(client, key -> new Marker()).update(camera, now));
    }

    /**
     * Remove everything. Has to be invoked on the main thread.
     */
    void clear() {
        cameras.clear();
        markers.values().forEach(Marker::remove);
        markers.clear();
    }

    /**
     * Take a player to a camera: to the camera itself if they can fly, and to the ground below it if not.
     *
     * @param label The name of the camera, or an empty string for the one that was moved last.
     */
    void teleport(Player player, String label) {
        final String client = findClient(player, label);
        final Camera camera = (client != null) ? cameras.get(client) : null;
        final World world = (camera != null) ? Bukkit.getWorld(camera.world) : null;
        if (world == null) {
            return;
        }
        final Location location = camera.getLocation(world);
        // A bit behind it, so that they can see the camera, and what it is looking at
        final Location behind = location.clone().subtract(location.getDirection().multiply(DISTANCE));
        CompletableFuture.allOf(world.getChunkAtAsync(location), world.getChunkAtAsync(behind)).whenComplete((result, exception) -> {
            // Loading chunks may have taken a while
            if ((! player.isOnline()) || (Bukkit.getWorld(world.getUID()) == null)) {
                return;
            }
            if (exception != null) {
                player.sendMessage("The part of the world where the camera is could not be loaded");
                return;
            }
            final boolean flying = canFly(player);
            final Location origin = player.getLocation();
            final Location target;
            if (flying) {
                final double eyeHeight = player.getEyeHeight(true);
                final Location feet = behind.clone().subtract(0, eyeHeight, 0);
                target = (isFree(behind) && isFree(feet)) ? feet : location.clone().subtract(0, eyeHeight, 0);
            } else {
                target = findGround(location);
                if (target == null) {
                    player.sendMessage("There is no safe ground below the camera. You can go there in creative or spectator mode");
                    return;
                }
            }
            player.teleportAsync(target).thenAccept(success -> {
                if (! success) {
                    player.sendMessage("You could not be teleported to the camera");
                    return;
                }
                if (flying) {
                    player.setFlying(true);
                    if (! origin.getWorld().equals(world)) {
                        catchFalling(player, location, origin, 1);
                    }
                } else {
                    player.sendMessage("You are on the ground below the camera, because you can't fly");
                }
                if (label.isEmpty() && (cameras.size() > 1)) {
                    player.sendMessage("This is " + camera.label + ". To choose another one, type /wpcamera <name>: " + getLabels().stream().filter(other -> ! other.equals(camera.label)).collect(Collectors.joining(", ")));
                }
            });
        });
    }

    private static boolean canFly(Player player) {
        return player.getAllowFlight() || (player.getGameMode() == GameMode.SPECTATOR);
    }

    /**
     * Put a player on the ground if they can't fly any more. Multiverse and other plugins may give players a different game
     * mode when they enter a world, and then they would fall.
     *
     * @param origin Where to take them if there is no safe ground.
     * @param tick   How many ticks ago they arrived.
     */
    private void catchFalling(Player player, Location location, Location origin, int tick) {
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if ((! player.isOnline()) || (! player.getWorld().equals(location.getWorld()))) {
                return;
            }
            if (canFly(player)) {
                if (tick < 20) {
                    catchFalling(player, location, origin, tick + 1);
                }
                return;
            }
            final Location ground = findGround(location);
            player.setFallDistance(0.0f);
            player.teleportAsync((ground != null) ? ground : origin);
            player.sendMessage((ground != null) ? "You are on the ground below the camera, because you can't fly in this world"
                    : "There is no safe ground below the camera, and you can't fly in this world");
        }, 1);
    }

    private static boolean isFree(Location location) {
        final Block block = location.getBlock();
        return block.isPassable() && (! block.isLiquid());
    }

    /**
     * Find the first place below a location where a player can stand without being hurt.
     *
     * @return The place, or {@code null} if there is none.
     */
    static Location findGround(Location location) {
        final World world = location.getWorld();
        final int x = location.getBlockX(), z = location.getBlockZ();
        for (int y = Math.min(location.getBlockY(), world.getMaxHeight() - 1); y >= world.getMinHeight(); y--) {
            final Block ground = world.getBlockAt(x, y, z);
            if (ground.isPassable() && (ground.getType() != Material.WATER)) {
                if (DANGEROUS.contains(ground.getType())) {
                    return null;
                }
                continue;
            }
            final Block feet = ground.getRelative(0, 1, 0), head = ground.getRelative(0, 2, 0);
            if ((! feet.isPassable()) || (! head.isPassable())) {
                // The camera is in the ground, or in a very low space
                continue;
            }
            if (DANGEROUS.contains(ground.getType()) || DANGEROUS.contains(feet.getType()) || DANGEROUS.contains(head.getType())) {
                return null;
            }
            // Not all blocks are a whole block high
            final double height = (ground.getType() == Material.WATER) ? 0.5 : ground.getBoundingBox().getMaxY() - y;
            return new Location(world, x + 0.5, y + Math.max(height, 0.0), z + 0.5, location.getYaw(), 0.0f);
        }
        return null;
    }

    private final SyncPlugin plugin;
    private final Map<String, Camera> cameras = new ConcurrentHashMap<>();
    /** Only used on the main thread. */
    private final Map<String, Marker> markers = new HashMap<>();

    private static final int MAX_CAMERAS = 10, MAX_NAME_LENGTH = 24;
    private static final String DEFAULT_NAME = "WorldPainter camera";
    /** In nanoseconds. WorldPainter reports every camera at least every five seconds, also if it doesn't move. */
    private static final long MAX_AGE = TimeUnit.SECONDS.toNanos(20), RETRY_INTERVAL = TimeUnit.SECONDS.toNanos(5);
    /** How many ticks to take for each movement, so that it looks smooth. */
    static final int MOVE_TICKS = 6;
    /** In blocks. */
    private static final double DISTANCE = 4.0;
    private static final List<Material> DANGEROUS = List.of(Material.LAVA, Material.FIRE, Material.SOUL_FIRE, Material.MAGMA_BLOCK, Material.CAMPFIRE, Material.SOUL_CAMPFIRE, Material.CACTUS, Material.SWEET_BERRY_BUSH, Material.WITHER_ROSE, Material.POWDER_SNOW, Material.NETHER_PORTAL, Material.END_PORTAL);
    /** As many as there can be cameras. */
    private static final List<Integer> COLOURS = List.of(0xff5555, 0x55c8ff, 0xffee55, 0x80ff20, 0xff66ee, 0xffaa33, 0xffffff, 0x33cccc, 0xbb88ff, 0xffb6d0);
    /**
     * The camera: the material, position and size of each part, in pixels, and how far it is turned around the lens. It looks
     * towards positive z, and the lens is in the middle. The same shape as in WorldPainter.
     */
    private static final List<Part> PARTS;
    static {
        final List<Part> parts = new ArrayList<>();
        parts.add(new Part(Material.CYAN_TERRACOTTA, -4.0f, -4.0f, -12.0f, 8.0f, 8.0f, 12.0f, 0));
        parts.add(new Part(Material.BLACK_CONCRETE, -2.0f, -2.0f, 0.0f, 4.0f, 4.0f, 0.15f, 0));
        parts.add(new Part(Material.REDSTONE_BLOCK, -3.0f, 2.0f, 0.0f, 1.0f, 1.0f, 0.15f, 0));
        for (int angle = 0; angle < 360; angle += 45) {
            parts.add(new Part(Material.CYAN_TERRACOTTA, -1.245f, 2.0f, 0.0f, 2.49f, 1.0f, 3.0f, angle));
        }
        parts.add(new Part(Material.GLASS, -2.05f, -2.05f, 1.9f, 4.1f, 4.1f, 0.1f, 0));
        PARTS = List.copyOf(parts);
    }
    /** The size of a pixel of the camera, in blocks. */
    private static final float PIXEL = 1.4f / 16;

    /**
     * @param name  The name that the user has chosen, or an empty string.
     * @param label The name that is shown.
     * @param time  When it was last reported.
     * @param moved When it last moved.
     */
    private record Camera(String name, String label, int colour, String world, double x, double y, double z, float yaw, float pitch, long time, long moved) {
        boolean isAt(String world, double x, double y, double z, float yaw, float pitch) {
            return this.world.equals(world) && (this.x == x) && (this.y == y) && (this.z == z) && (this.yaw == yaw) && (this.pitch == pitch);
        }

        Location getLocation(World world) {
            return new Location(world, x, y, z, yaw, pitch);
        }
    }

    private record Part(Material material, float x, float y, float z, float width, float height, float depth, int angle) {
        Transformation getTransformation() {
            final Quaternionf rotation = new Quaternionf().rotateZ((float) Math.toRadians(angle));
            return new Transformation(new Vector3f(x, y, z).mul(PIXEL).rotate(rotation), rotation, new Vector3f(width, height, depth).mul(PIXEL), new Quaternionf());
        }
    }

    /**
     * The entities that represent one camera.
     */
    private static final class Marker {
        void update(Camera camera, long now) {
            final World world = Bukkit.getWorld(camera.world);
            if ((world == null) || (! world.isChunkLoaded((int) Math.floor(camera.x) >> 4, (int) Math.floor(camera.z) >> 4))) {
                // Nobody is near enough to see it
                remove();
                return;
            }
            final Location location = camera.getLocation(world);
            if ((! entities.isEmpty()) && entities.stream().allMatch(entity -> entity.isValid() && entity.getWorld().equals(world))) {
                if (! location.equals(this.location)) {
                    entities.forEach(entity -> entity.teleport(location));
                    this.location = location;
                }
                if (! camera.label.equals(label)) {
                    ((TextDisplay) entities.getLast()).text(getText(camera));
                    label = camera.label;
                }
                return;
            }
            remove();
            if (now - lastAttempt < RETRY_INTERVAL) {
                // Another plugin does not allow it, or keeps removing it
                return;
            }
            lastAttempt = now;
            for (Part part: PARTS) {
                entities.add(world.spawn(location, BlockDisplay.class, display -> {
                    display.setBlock(part.material.createBlockData());
                    prepare(display, part.getTransformation());
                }));
            }
            entities.add(world.spawn(location, TextDisplay.class, display -> {
                display.text(getText(camera));
                display.setBillboard(Display.Billboard.CENTER);
                display.setSeeThrough(true);
                prepare(display, new Transformation(new Vector3f(0.0f, 0.6f, 0.0f), new Quaternionf(), new Vector3f(1.0f, 1.0f, 1.0f), new Quaternionf()));
            }));
            this.location = location;
            label = camera.label;
        }

        private static Component getText(Camera camera) {
            return Component.text(camera.label, TextColor.color(camera.colour));
        }

        private static void prepare(Display display, Transformation transformation) {
            display.setTransformation(transformation);
            display.setTeleportDuration(MOVE_TICKS);
            display.setBrightness(new Display.Brightness(15, 15));
            display.setViewRange(4.0f);
            display.setPersistent(false);
            display.addScoreboardTag("worldpainter_camera");
        }

        void remove() {
            entities.forEach(Entity::remove);
            entities.clear();
            location = null;
        }

        /** The last one is the text. */
        private final List<Entity> entities = new ArrayList<>();
        private String label;
        private Location location;
        private long lastAttempt = System.nanoTime() - RETRY_INTERVAL;
    }
}
