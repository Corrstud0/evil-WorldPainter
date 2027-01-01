package org.pepsoft.worldpainter.sync;

import org.pepsoft.worldpainter.Configuration;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.sync.SyncClient.SyncException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * Keeps track of where the players and the cameras of other 3D views are on the server, and of what is said there, while a
 * 3D view is open.
 */
public final class ServerView {
    public ServerView(Host host) {
        this.host = host;
    }

    /**
     * Start asking the server for news. Has to be invoked on the event dispatch thread.
     */
    public void start() {
        if (receiver == null) {
            receiver = new Receiver();
            receiver.start();
        }
    }

    public void stop() {
        if (receiver != null) {
            receiver.stopped = true;
            receiver.interrupt();
            receiver = null;
        }
        entities = Collections.emptyList();
    }

    /**
     * Apply a change to the settings without waiting for the next time that the server is asked.
     */
    public void update() {
        synchronized (lock) {
            changed = true;
            lock.notifyAll();
        }
    }

    /**
     * Get the players and cameras in the same world. May be invoked on any thread.
     */
    public List<Entity> getEntities() {
        return entities;
    }

    /**
     * Get what has been said, the latest last.
     */
    public List<Message> getMessages() {
        synchronized (messages) {
            return new ArrayList<>(messages);
        }
    }

    /**
     * Get the reason that nothing can be shown, or {@code null} if there is no problem.
     */
    public String getProblem() {
        return problem;
    }

    /**
     * Say something to everyone on the server. If that is not possible the reason will appear between the messages.
     */
    public void say(String text) {
        if (text.startsWith("/")) {
            // It would be shown to everyone, which could be a problem if it contains a password
            addMessage(new Message(Message.Type.PROBLEM, "Commands can't be used from WorldPainter. This was not sent.", false));
            host.updated();
            return;
        }
        synchronized (lock) {
            outgoing.add(text);
        }
        update();
    }

    private void addMessage(Message message) {
        synchronized (messages) {
            messages.addLast(message);
            if (messages.size() > MAX_MESSAGES) {
                messages.removeFirst();
            }
        }
    }

    private final Host host;
    private volatile List<Entity> entities = Collections.emptyList();
    private final Deque<Message> messages = new ArrayDeque<>();
    private volatile String problem;
    private Receiver receiver;
    /** Guards the fields below. */
    private final Object lock = new Object();
    private final Deque<String> outgoing = new ArrayDeque<>();
    private boolean changed;

    /** In milliseconds. */
    private static final int MOVING_INTERVAL = 200, INTERVAL = 500, HIDDEN_INTERVAL = 2000, RETRY_INTERVAL = 10000;
    private static final int MAX_MESSAGES = 200;
    /** The longest message that the server accepts. */
    public static final int MAX_MESSAGE_LENGTH = 256;
    private static final Logger logger = LoggerFactory.getLogger(ServerView.class);

    /**
     * The 3D view. The methods are invoked on a background thread.
     */
    public interface Host {
        /** Get the world that is shown, or {@code null} if it is not the surface of a world. */
        World2 getWorld();

        /** Get the id with which the camera of this view is shown on the server, or {@code null} if it isn't. */
        String getCameraId();

        /** Whether the user can see the view. */
        boolean isVisible();

        /** Something has changed. */
        void updated();
    }

    public enum Posture {STANDING, SNEAKING, SITTING, LYING, SPECTATING}

    public static final class Message {
        Message(Type type, String text, boolean old) {
            this.type = type;
            this.text = text;
            time = old ? (System.nanoTime() - 3_600_000_000_000L) : System.nanoTime();
        }

        public final Type type;
        public final String text;
        /** When it was received, according to {@link System#nanoTime()}. Long ago if it was said before the view was opened. */
        public final long time;

        public enum Type {
            /** What a player says. */
            CHAT,
            /** What happens to a player. */
            EVENT,
            /** What is said from WorldPainter. */
            WORLDPAINTER,
            /** Only for the user. */
            PROBLEM
        }
    }

    /**
     * A location and directions, in the coordinates of Minecraft and in degrees, and a size.
     */
    public static final class Position {
        Position(double x, double y, double z, double bodyYaw, double yaw, double pitch, double scale) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.bodyYaw = bodyYaw;
            this.yaw = yaw;
            this.pitch = pitch;
            this.scale = scale;
        }

        private Position approach(Position target, double part) {
            return new Position(x + (target.x - x) * part, y + (target.y - y) * part, z + (target.z - z) * part,
                    bodyYaw + Math.IEEEremainder(target.bodyYaw - bodyYaw, 360) * part, yaw + Math.IEEEremainder(target.yaw - yaw, 360) * part, pitch + (target.pitch - pitch) * part, scale + (target.scale - scale) * part);
        }

        private boolean isSame(Position position) {
            return (x == position.x) && (y == position.y) && (z == position.z) && (bodyYaw == position.bodyYaw) && (yaw == position.yaw) && (pitch == position.pitch) && (scale == position.scale);
        }

        public double getDistance(Position position) {
            return Math.sqrt((x - position.x) * (x - position.x) + (y - position.y) * (y - position.y) + (z - position.z) * (z - position.z));
        }

        public final double x, y, z, bodyYaw, yaw, pitch;
        /** How large a player is compared to normal. */
        public final double scale;
    }

    /**
     * A player or a camera. Immutable, but it moves smoothly to where the server last saw it.
     */
    public static final class Entity {
        private Entity(boolean camera, String name, int colour, Posture posture, String skin, boolean slim, Position position, Entity previous, long now) {
            this.camera = camera;
            this.name = name;
            this.colour = colour;
            this.posture = posture;
            this.skin = skin;
            this.slim = slim;
            if ((previous != null) && previous.target.isSame(position)) {
                // Finish the current movement, if any
                target = previous.target;
                origin = previous.origin;
                start = previous.start;
                return;
            }
            target = position;
            Position origin = position;
            if (previous != null) {
                origin = previous.getPosition(now);
                if (origin.getDistance(position) > MAX_STEP) {
                    // It was teleported
                    origin = position;
                }
            }
            this.origin = origin;
            start = now;
        }

        public Position getPosition(long now) {
            final double part = (now - start) / (double) MOVE_TIME;
            return ((origin == target) || (part >= 1.0)) ? target : origin.approach(target, Math.max(part, 0.0));
        }

        /** Whether it has not arrived yet at the location where the server last saw it. */
        public boolean isMoving(long now) {
            return (origin != target) && (now - start < MOVE_TIME);
        }

        /** Get how fast it moves over the ground, in blocks per second. */
        public double getSpeed(long now) {
            return isMoving(now) ? (Math.hypot(target.x - origin.x, target.z - origin.z) / (MOVE_TIME / 1e9)) : 0.0;
        }

        /** A camera, or else a player. */
        public final boolean camera;
        public final String name;
        /** Only for a camera. */
        public final int colour;
        /** Only for a player. */
        public final Posture posture;
        /** The skin of a player, or {@code null} if it is not known; see {@link BlockDetails#isSkin(String)}. */
        public final String skin;
        /** Whether the arms of a player are a bit thinner than normal. */
        public final boolean slim;
        private final Position origin, target;
        private final long start;

        /** A bit longer than the interval, so that it doesn't stop every time. In nanoseconds. */
        private static final long MOVE_TIME = (MOVING_INTERVAL + 120) * 1_000_000L;
        /** In blocks. */
        private static final double MAX_STEP = 40.0;
    }

    private final class Receiver extends Thread {
        Receiver() {
            super("Server View");
            setDaemon(true);
        }

        @Override
        public void run() {
            try {
                while (! stopped) {
                    final long start = System.nanoTime();
                    long wait;
                    try {
                        wait = receive();
                        problem = null;
                    } catch (SyncException | RuntimeException e) {
                        if (stopped) {
                            return;
                        }
                        logger.debug("Could not get the players and the chat from the server: {}", e.getMessage());
                        // Also makes it connect again with the current settings
                        client = null;
                        problem = (e instanceof SyncException) ? e.getMessage() : "There was a problem while processing what the server sent.";
                        clear();
                        wait = RETRY_INTERVAL;
                    }
                    synchronized (lock) {
                        if (! changed) {
                            lock.wait(Math.max(wait - (System.nanoTime() - start) / 1_000_000, 20));
                        }
                        changed = false;
                    }
                }
            } catch (InterruptedException e) {
                // The view has been closed
            }
        }

        /**
         * @return How long to wait before the next time, in milliseconds.
         */
        private long receive() throws SyncException {
            final Configuration config = Configuration.getInstance();
            final World2 world = host.getWorld();
            final String serverWorld = CameraSender.isSupported(world) ? CameraSender.getServerWorld(world) : null;
            final boolean players = (serverWorld != null) && config.isThreeDeePlayers(), chat = (serverWorld != null) && config.isThreeDeeChat();
            if (! serverWorldEquals(serverWorld)) {
                clear();
                lastWorld = serverWorld;
            }
            if ((! players) && (! chat)) {
                clear();
                return INTERVAL;
            }
            if (client == null) {
                client = new SyncClient(config.getSyncServerAddress(), config.getSyncServerKey(), TIMEOUT);
            }
            final String cameraId = host.getCameraId();
            final Properties response = client.getLive(serverWorld, (players ? ("&players=1" + ((cameraId != null) ? ("&client=" + cameraId) : "")) : "") + (chat ? ("&chat=" + position) : ""));
            if (stopped) {
                return 0;
            }
            boolean updated = false;
            if (players) {
                updated = updateEntities(response);
            } else if (! entities.isEmpty()) {
                entities = Collections.emptyList();
                updated = true;
            }
            if (chat) {
                updated |= updateMessages(response);
            }
            if (updated) {
                host.updated();
            }
            // Now that it is certain that the plugin supports it
            if (chat && sayAll(config)) {
                return 0;
            }
            return host.isVisible() ? (entities.isEmpty() ? INTERVAL : MOVING_INTERVAL) : HIDDEN_INTERVAL;
        }

        private boolean serverWorldEquals(String serverWorld) {
            return Objects.equals(serverWorld, lastWorld);
        }

        private void clear() {
            final boolean updated = ! entities.isEmpty();
            entities = Collections.emptyList();
            synchronized (lock) {
                if (! outgoing.isEmpty()) {
                    outgoing.clear();
                    addMessage(new Message(Message.Type.PROBLEM, "Your message was not sent. " + ((problem != null) ? problem.replace('\n', ' ') : ""), false));
                }
            }
            if (updated) {
                host.updated();
            }
        }

        /**
         * @return Whether anything was said, which the server will report back next time.
         */
        private boolean sayAll(Configuration config) {
            boolean said = false;
            while (true) {
                final String text;
                synchronized (lock) {
                    text = outgoing.poll();
                }
                if (text == null) {
                    return said;
                }
                try {
                    final String name = config.getThreeDeeCameraName();
                    client.say((name != null) ? CameraSender.cleanName(name) : "", text);
                    said = true;
                } catch (SyncException e) {
                    addMessage(new Message(Message.Type.PROBLEM, "Your message was not sent. " + e.getMessage().replace('\n', ' '), false));
                    host.updated();
                }
            }
        }

        private boolean updateEntities(Properties response) {
            final long now = System.nanoTime();
            final Map<String, Entity> previous = new HashMap<>();
            for (Entity entity: entities) {
                previous.put(entity.camera + entity.name, entity);
            }
            final List<Entity> newEntities = new ArrayList<>();
            for (int i = 0; i < SyncClient.getInt(response, "players"); i++) {
                final String[] parts = response.getProperty("player." + i, "").split(" ", 8);
                // Older plugins don't report it, and neither is it known on a server in offline mode
                final String[] skin = response.getProperty("player." + i + ".skin", "").split(" ", 2);
                newEntities.add(new Entity(false, parts[7], 0xffffff, Posture.valueOf(parts[6]), BlockDetails.isSkin(skin[0]) ? skin[0] : null, (skin.length > 1) && skin[1].equals("slim"),
                        new Position(parse(parts[0]), parse(parts[1]), parse(parts[2]), parse(parts[3]), parse(parts[4]), parse(parts[5]), getScale(response, i)), previous.get(false + parts[7]), now));
            }
            for (int i = 0; i < SyncClient.getInt(response, "cameras"); i++) {
                final String[] parts = response.getProperty("camera." + i, "").split(" ", 7);
                newEntities.add(new Entity(true, parts[6], Integer.parseInt(parts[5], 16), null, null, false,
                        new Position(parse(parts[0]), parse(parts[1]), parse(parts[2]), parse(parts[3]), parse(parts[3]), parse(parts[4]), 1.0), previous.get(true + parts[6]), now));
            }
            final boolean updated = (! entities.isEmpty()) || (! newEntities.isEmpty());
            entities = Collections.unmodifiableList(newEntities);
            return updated;
        }

        private double getScale(Properties response, int player) {
            // Older plugins don't report it. The limits are those of the game
            return Math.max(0.0625, Math.min(parse(response.getProperty("player." + player + ".scale", "1")), 16.0));
        }

        private double parse(String number) {
            final double value = Double.parseDouble(number);
            if (Double.isNaN(value) || Double.isInfinite(value)) {
                throw new NumberFormatException(number);
            }
            return value;
        }

        private boolean updateMessages(Properties response) {
            final String newPosition = response.getProperty("chat");
            if (newPosition == null) {
                return false;
            }
            // What was said before is only shown when the user opens the chat
            final boolean old = position.isEmpty() || (! position.split("\\.")[0].equals(newPosition.split("\\.")[0]));
            position = newPosition;
            final int count = SyncClient.getInt(response, "messages");
            for (int i = 0; i < count; i++) {
                final String[] parts = response.getProperty("message." + i, "").split(" ", 2);
                addMessage(new Message(Message.Type.valueOf(parts[0]), parts[1], old));
            }
            return count > 0;
        }

        volatile boolean stopped;
        private SyncClient client;
        private String lastWorld;
        /** Up to where the chat has been received. */
        private String position = "";

        /** In milliseconds. */
        private static final int TIMEOUT = 10000;
    }
}
