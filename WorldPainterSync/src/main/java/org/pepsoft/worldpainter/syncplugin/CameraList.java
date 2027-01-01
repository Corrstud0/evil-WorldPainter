package org.pepsoft.worldpainter.syncplugin;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * The cameras of the 3D views of WorldPainter, for as long as they are reported. Does not depend on the kind of server, and
 * may be used on any thread.
 */
final class CameraList {
    /**
     * Report where a camera is.
     *
     * @param client Identifies the 3D view.
     * @param name   The name that the user has chosen. May be empty.
     * @return The camera, with the name under which it is shown, which is different from that of all the others.
     */
    synchronized Camera show(String client, String name, String world, double x, double y, double z, float yaw, float pitch) throws SyncException {
        if (! (Math.max(Math.abs(x), Math.abs(z)) < 30000000) || ! (Math.abs(y) < 10000) || (! Float.isFinite(yaw)) || (! Float.isFinite(pitch))) {
            throw new SyncException("Invalid location");
        }
        if (client.isEmpty()) {
            throw new SyncException("Invalid client");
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
        return camera;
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
     * Stop showing a camera.
     */
    synchronized void hide(String client) {
        cameras.remove(client);
    }

    /**
     * Forget the cameras that have not been reported for a while.
     */
    void removeOld() {
        final long now = System.nanoTime();
        cameras.values().removeIf(camera -> now - camera.time > MAX_AGE);
    }

    void clear() {
        cameras.clear();
    }

    /**
     * Get a camera, or {@code null} if it is not shown.
     */
    Camera get(String client) {
        return cameras.get(client);
    }

    /**
     * Get all cameras, by the 3D view that they belong to.
     */
    Map<String, Camera> getAll() {
        return Map.copyOf(cameras);
    }

    /**
     * Get the names of all cameras that are shown.
     */
    List<String> getLabels() {
        return cameras.values().stream().map(Camera::label).sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    /**
     * Find a camera by its name, or if there is none with that name, the only one of which the name starts with it.
     *
     * @param label The name, or an empty string for the camera that was moved last.
     * @return The 3D view that it belongs to, or {@code null} if there is none.
     */
    String find(String label) {
        if (label.isEmpty()) {
            return cameras.entrySet().stream().max(Comparator.comparingLong(entry -> entry.getValue().moved)).map(Map.Entry::getKey).orElse(null);
        }
        final List<Map.Entry<String, Camera>> matches = cameras.entrySet().stream().filter(entry -> entry.getValue().label.regionMatches(true, 0, label, 0, label.length())).toList();
        return matches.stream().filter(entry -> entry.getValue().label.equalsIgnoreCase(label)).findFirst().or(() -> (matches.size() == 1) ? Optional.of(matches.getFirst()) : Optional.empty()).map(Map.Entry::getKey).orElse(null);
    }

    /**
     * Report where the cameras in a world are.
     *
     * @param client The 3D view that asks for them, of which the own camera is left out.
     */
    void describe(String world, String client, Properties response) {
        int count = 0;
        for (Map.Entry<String, Camera> entry: cameras.entrySet()) {
            final Camera camera = entry.getValue();
            if (camera.world.equals(world) && (! entry.getKey().equals(client))) {
                response.setProperty("camera." + count++, round(camera.x) + " " + round(camera.y) + " " + round(camera.z) + " " + round(camera.yaw) + " " + round(camera.pitch) + " " + Integer.toHexString(camera.colour) + " " + camera.label);
            }
        }
        response.setProperty("cameras", Integer.toString(count));
    }

    static double round(double value) {
        return Math.round(value * 100) / 100.0;
    }

    private final Map<String, Camera> cameras = new ConcurrentHashMap<>();

    static final String DEFAULT_NAME = "WorldPainter camera";
    private static final int MAX_CAMERAS = 10, MAX_NAME_LENGTH = 24;
    /** In nanoseconds. WorldPainter reports every camera at least every five seconds, also if it doesn't move. */
    private static final long MAX_AGE = TimeUnit.SECONDS.toNanos(20);
    /** As many as there can be cameras. */
    private static final List<Integer> COLOURS = List.of(0xff5555, 0x55c8ff, 0xffee55, 0x80ff20, 0xff66ee, 0xffaa33, 0xffffff, 0x33cccc, 0xbb88ff, 0xffb6d0);

    /**
     * @param name  The name that the user has chosen, or an empty string.
     * @param label The name that is shown.
     * @param time  When it was last reported.
     * @param moved When it last moved.
     */
    record Camera(String name, String label, int colour, String world, double x, double y, double z, float yaw, float pitch, long time, long moved) {
        private boolean isAt(String world, double x, double y, double z, float yaw, float pitch) {
            return this.world.equals(world) && (this.x == x) && (this.y == y) && (this.z == z) && (this.yaw == yaw) && (this.pitch == pitch);
        }
    }
}
