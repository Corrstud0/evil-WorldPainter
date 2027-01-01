package org.pepsoft.worldpainter.syncplugin;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the 3D view shows of what happens on the server right now: the players, the cameras of others, and the chat.
 */
final class Live {
    /**
     * @param log The log of the Minecraft server, in which it writes everything that it tells all players.
     */
    Live(Link link, Path log, Logger logger) {
        this.link = link;
        this.log = log;
        this.logger = logger;
        try {
            final BasicFileAttributes attributes = Files.readAttributes(log, BasicFileAttributes.class);
            logKey = getKey(attributes);
            logPosition = attributes.size();
        } catch (IOException e) {
            // There is none yet, so read all of it
        }
        executor.scheduleWithFixedDelay(() -> {
            try {
                cameras.removeOld();
                updateCameras();
                readLog();
            } catch (IOException | RuntimeException e) {
                if (! failed) {
                    failed = true;
                    logger.log(Level.WARNING, "Could not update the cameras or the chat", e);
                }
            }
        }, 1000, 500, TimeUnit.MILLISECONDS);
    }

    void close() {
        executor.shutdownNow();
    }

    /**
     * Report where the players and the other cameras are.
     *
     * @param client The 3D view that asks for them.
     */
    void describe(String name, Link.World world, String client, Properties response) throws IOException {
        int count = 0;
        if (link.mayShowPlayers()) {
            link.look();
            // Nothing arrives any more when the last player has left
            if (System.nanoTime() - positionsTime < MAX_AGE) {
                for (String position: positions) {
                    final String[] parts = position.split(",", 9);
                    if ((parts.length != 9) || (! parts[0].equals(world.id()))) {
                        continue;
                    }
                    final String player = parts[8];
                    final Details about = details.getOrDefault(player, Details.NONE);
                    final int flags = Integer.parseInt(parts[7]);
                    final String posture;
                    if (Integer.parseInt(parts[6]) == SPECTATOR) {
                        posture = "SPECTATING";
                    } else if (about.posture != null) {
                        posture = about.posture;
                    } else {
                        posture = ((flags & SNEAKING) != 0) ? "SNEAKING" : "STANDING";
                    }
                    final double yaw = round(parts[4]);
                    // The server doesn't tell which way the body is turned, so that is the same as the head
                    response.setProperty("player." + count, round(parts[1]) + " " + round(parts[2]) + " " + round(parts[3]) + " " + yaw + " " + yaw + " " + round(parts[5]) + " " + posture + " " + player);
                    if (about.scale != 1.0) {
                        response.setProperty("player." + count + ".scale", Double.toString(about.scale));
                    }
                    if (about.skin != null) {
                        response.setProperty("player." + count + ".skin", about.skin);
                    }
                    count++;
                }
            }
        }
        response.setProperty("players", Integer.toString(count));
        cameras.describe(name, client, response);
    }

    private static double round(String number) {
        return CameraList.round(Double.parseDouble(number));
    }

    /**
     * Report what has been said.
     */
    void describeChat(String position, Properties response) {
        if (link.mayChat()) {
            chat.describe(position, response);
        }
    }

    /**
     * Say something to everyone on the server.
     */
    void say(String name, String text) throws IOException, SyncException {
        if (! link.mayChat()) {
            throw new SyncException("The chat is turned off for WorldPainter in the config.toml of the plugin.");
        }
        name = CameraList.cleanName(name);
        text = chat.check(text);
        final String line = name.isEmpty() ? text : ("<" + name + "> " + text);
        link.say(line);
        chat.add(ChatLog.Type.WORLDPAINTER, ChatLog.PREFIX + line);
    }

    /**
     * Show the camera of a 3D view.
     *
     * @return The name under which it is shown.
     */
    String showCamera(String client, String name, String worldName, double x, double y, double z, float yaw, float pitch) throws IOException, SyncException {
        if (cameras.get(client) == null) {
            logger.info("Showing a camera of WorldPainter in " + worldName);
        }
        final String label = cameras.show(client, name, worldName, x, y, z, yaw, pitch).label();
        updateCameras();
        return label;
    }

    void hideCamera(String client) throws IOException {
        cameras.hide(client);
        updateCameras();
    }

    /**
     * Tell the server about everything that is different from what it knows.
     */
    private synchronized void updateCameras() throws IOException {
        final Map<String, CameraList.Camera> all = cameras.getAll();
        if (! link.isConnected()) {
            sent.clear();
            return;
        }
        final Map<String, Link.World> worlds = link.getWorlds();
        for (Iterator<Map.Entry<String, Sent>> i = sent.entrySet().iterator(); i.hasNext(); ) {
            final Map.Entry<String, Sent> entry = i.next();
            final CameraList.Camera camera = all.get(entry.getKey());
            if ((camera == null) || (! worlds.containsKey(camera.world()))) {
                link.hideCamera(entry.getValue().number);
                i.remove();
            }
        }
        for (Map.Entry<String, CameraList.Camera> entry: all.entrySet()) {
            final CameraList.Camera camera = entry.getValue();
            final Link.World world = worlds.get(camera.world());
            final Sent previous = sent.get(entry.getKey());
            if ((world == null) || ((previous != null) && (previous.moved == camera.moved()) && previous.label.equals(camera.label()))) {
                continue;
            }
            final int number = (previous != null) ? previous.number : ++lastNumber;
            link.showCamera(number, world.id(), camera);
            sent.put(entry.getKey(), new Sent(number, camera.moved(), camera.label()));
        }
    }

    /**
     * The plugin has connected again, and may have forgotten everything.
     */
    synchronized void connected() {
        sent.clear();
        positions = List.of();
        details.clear();
    }

    /**
     * @param text What a player has said, with their name, or what happened.
     */
    void said(ChatLog.Type type, String text) {
        chat.add(type, text);
    }

    /**
     * Someone has died. What the server says about that may have been written in its log already, or may still have to be.
     */
    void died(String player) {
        synchronized (deaths) {
            deaths.put(player, System.nanoTime());
        }
    }

    /**
     * @param text The players, separated by spaces: their world, coordinates, which way they look, game mode, what they are
     *             doing, and name.
     */
    void setPositions(String text) {
        positions = text.isEmpty() ? List.of() : List.of(text.split(" "));
        positionsTime = System.nanoTime();
    }

    /**
     * @param text The players, separated by spaces: their size, whether they are sitting or lying, their skin, and name.
     */
    void setDetails(String text) {
        final Set<String> names = new HashSet<>();
        for (String player: text.split(" ")) {
            final String[] parts = player.split(",", 4);
            if (parts.length == 4) {
                names.add(parts[3]);
                final double scale = Math.round(Double.parseDouble(parts[0]) * 10000) / 10000.0;
                final Details previous = details.get(parts[3]);
                final String skin = ((previous != null) && previous.textures.equals(parts[2])) ? previous.skin : getSkin(parts[2]);
                details.put(parts[3], new Details(scale, parts[1].isEmpty() ? null : parts[1], parts[2], skin));
            }
        }
        details.keySet().retainAll(names);
    }

    /**
     * Get the last part of the address of a skin on the server of Minecraft, and the shape of the arms.
     *
     * @param textures What the server of Minecraft says about it, in base 64.
     */
    private static String getSkin(String textures) {
        try {
            final String json = new String(Base64.getDecoder().decode(textures), StandardCharsets.UTF_8);
            final int start = json.indexOf("\"SKIN\"");
            final Matcher address = SKIN_ADDRESS.matcher(json);
            if ((start == -1) || (! address.find(start))) {
                return null;
            }
            // It is about the skin and not the cape if it comes before the next address
            final Matcher model = SLIM.matcher(json);
            final int cape = json.indexOf("\"CAPE\"", start);
            return address.group(1) + ((model.find(start) && ((cape == -1) || (model.start() < cape))) ? " slim" : " wide");
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Read what the server has told all players about deaths and advancements since the last time. The plugin isn't told
     * that, but the server writes it in its log, among other things.
     */
    private void readLog() throws IOException {
        final BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(log, BasicFileAttributes.class);
        } catch (NoSuchFileException e) {
            return;
        }
        final long now = System.nanoTime();
        synchronized (deaths) {
            deaths.values().removeIf(time -> now - time > MAX_AGE);
        }
        messages.removeIf(message -> now - message.time > MAX_AGE);
        addDeaths();
        final String key = getKey(attributes);
        if ((! key.equals(logKey)) || (attributes.size() < logPosition)) {
            // The server starts a new one every day and every time it is started
            logKey = key;
            logPosition = 0;
        }
        final long size = attributes.size();
        if (size == logPosition) {
            return;
        } else if (size - logPosition > MAX_LOG) {
            logPosition = size - MAX_LOG;
        }
        final byte[] bytes = new byte[(int) (size - logPosition)];
        try (RandomAccessFile in = new RandomAccessFile(log.toFile(), "r")) {
            in.seek(logPosition);
            in.readFully(bytes);
        }
        int end = bytes.length;
        while ((end > 0) && (bytes[end - 1] != '\n')) {
            end--;
        }
        // The rest of the last line is read the next time
        logPosition += end;
        for (String line: new String(bytes, 0, end, StandardCharsets.UTF_8).split("\n")) {
            final Matcher matcher = SYSTEM_MESSAGE.matcher(line);
            if (! matcher.matches()) {
                continue;
            } else if (ADVANCEMENT.matcher(matcher.group(1)).matches()) {
                chat.add(ChatLog.Type.EVENT, matcher.group(1));
            } else {
                messages.add(new Message(matcher.group(1), now));
            }
        }
        addDeaths();
    }

    /**
     * Find what the server has said about those who have died.
     */
    private void addDeaths() {
        synchronized (deaths) {
            deaths.keySet().removeIf(player -> {
                // The first one that is about them: the other ones may be the answers to commands
                final Message found = messages.stream().filter(message -> message.text.startsWith(player + " ") && (! message.text.endsWith(" the game"))).findFirst().orElse(null);
                if (found != null) {
                    messages.remove(found);
                    chat.add(ChatLog.Type.EVENT, found.text);
                }
                return found != null;
            });
        }
    }

    private static String getKey(BasicFileAttributes attributes) {
        return (attributes.fileKey() != null) ? attributes.fileKey().toString() : attributes.creationTime().toString();
    }

    private final Link link;
    private final Path log;
    private final Logger logger;
    private final CameraList cameras = new CameraList();
    private final ChatLog chat = new ChatLog();
    /** By 3D view, the cameras that the plugin knows. */
    private final Map<String, Sent> sent = new HashMap<>();
    /** By the name of the player. */
    private final Map<String, Details> details = new ConcurrentHashMap<>();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(task -> {
        final Thread thread = new Thread(task, "live");
        thread.setDaemon(true);
        return thread;
    });
    /** When players have died of whom the message has not been found yet. */
    private final Map<String, Long> deaths = new LinkedHashMap<>();
    /** The latest messages in the log of which it isn't known what they are about. */
    private final List<Message> messages = new ArrayList<>();
    private volatile List<String> positions = List.of();
    private volatile long positionsTime;
    private int lastNumber;
    private String logKey = "";
    private long logPosition;
    private boolean failed;

    /** In nanoseconds. */
    private static final long MAX_AGE = TimeUnit.SECONDS.toNanos(3);
    /** In bytes. */
    private static final int MAX_LOG = 1 << 20;
    private static final int SPECTATOR = 3, SNEAKING = 2;
    /** A player can't imitate these, because their name is between < and > before everything they say. */
    private static final Pattern ADVANCEMENT = Pattern.compile("[^ ]+ has (made the advancement|completed the challenge|reached the goal) \\[.*\\]");
    private static final Pattern SYSTEM_MESSAGE = Pattern.compile("\\[[^\\]]*\\] \\[[^\\]]*/INFO\\]: System chat: (.*?)\\r?");
    private static final Pattern SKIN_ADDRESS = Pattern.compile("\"url\"\\s*:\\s*\"https?://textures\\.minecraft\\.net/texture/([0-9a-fA-F]+)\""), SLIM = Pattern.compile("\"model\"\\s*:\\s*\"slim\"");

    private record Message(String text, long time) {}

    private record Sent(int number, long moved, String label) {}

    /**
     * @param posture  SITTING or LYING, or {@code null} if neither.
     * @param textures What the skin was found in.
     * @param skin     As WorldPainter expects it, or {@code null} if it is not known.
     */
    private record Details(double scale, String posture, String textures, String skin) {
        static final Details NONE = new Details(1.0, null, "", null);
    }
}
