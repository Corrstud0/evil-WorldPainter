package org.pepsoft.worldpainter.sync;

import org.pepsoft.worldpainter.Configuration;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.sync.SyncClient.SyncException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Tells the server where the camera of the 3D view is, so that the players there can see it, and go to it.
 */
public final class CameraSender {
    /**
     * @param cameraSupplier Provides the current camera, or {@code null} if there is none that can be shown. Will be
     *                       invoked on a background thread.
     * @param statusListener Will be notified on the event dispatch thread of the reason that the camera could not be shown,
     *                       or {@code null} when it is shown.
     */
    public CameraSender(Supplier<Camera> cameraSupplier, Consumer<String> statusListener) {
        this.cameraSupplier = cameraSupplier;
        this.statusListener = statusListener;
    }

    /**
     * Whether it is known which world on a server is the same as a world.
     */
    public static boolean isSupported(World2 world) {
        final Configuration config = Configuration.getInstance();
        return (world != null) && (config != null) && (config.getSyncServerAddress() != null) && (config.getSyncServerKey() != null) && (getServerWorld(world) != null);
    }

    /**
     * Get the id with which the camera is shown on the server, or {@code null} if it isn't. May be invoked on any thread.
     */
    public String getId() {
        final Sender sender = this.sender;
        return (sender != null) ? sender.id : null;
    }

    static String getServerWorld(World2 world) {
        final Map<String, String> origin = world.getAttribute(SyncClient.ATTRIBUTE_ORIGIN).orElse(null);
        return (origin != null) ? origin.get("world") : null;
    }

    /**
     * Leave out everything that can't be in the name of a camera. The server does the same.
     */
    public static String cleanName(String name) {
        name = name.replaceAll("[^\\p{L}\\p{M}\\p{N} _.-]", "").trim().replaceAll(" +", " ");
        return (name.codePointCount(0, name.length()) > MAX_NAME_LENGTH) ? name.substring(0, name.offsetByCodePoints(0, MAX_NAME_LENGTH)).trim() : name;
    }

    /**
     * Start or stop showing the camera. Has to be invoked on the event dispatch thread.
     */
    public void setEnabled(boolean enabled) {
        if (enabled == (sender != null)) {
            return;
        }
        if (enabled) {
            sender = new Sender();
            sender.start();
        } else {
            sender.stopped = true;
            sender.interrupt();
            sender = null;
        }
    }

    private final Supplier<Camera> cameraSupplier;
    private final Consumer<String> statusListener;
    private volatile Sender sender;

    /** In milliseconds. The server hides a camera after twenty seconds without a message. */
    private static final int SEND_INTERVAL = 200, KEEP_ALIVE_INTERVAL = 5000, RETRY_INTERVAL = 15000;
    public static final int MAX_NAME_LENGTH = 24;
    private static final Logger logger = LoggerFactory.getLogger(CameraSender.class);

    /**
     * A location and direction, in the coordinates of Minecraft.
     */
    public static final class Camera {
        /**
         * @param world The world that the camera is in.
         * @param x     The location from west to east.
         * @param y     The height.
         * @param z     The location from north to south.
         * @param yaw   The direction in degrees. Zero is south and 90 is west.
         * @param pitch The angle below the horizon in degrees.
         */
        public Camera(World2 world, double x, double y, double z, double yaw, double pitch) {
            this.world = world;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
        }

        String getQuery() {
            // Not formatted for the language of the user
            return "x=" + round(x) + "&y=" + round(y) + "&z=" + round(z) + "&yaw=" + round(yaw) + "&pitch=" + round(pitch);
        }

        private static double round(double value) {
            return Math.round(value * 100) / 100.0;
        }

        final World2 world;
        final double x, y, z, yaw, pitch;
    }

    private final class Sender extends Thread {
        Sender() {
            super("Camera Sender");
            setDaemon(true);
        }

        @Override
        public void run() {
            try {
                while (! stopped) {
                    final long start = System.nanoTime();
                    long wait = SEND_INTERVAL;
                    try {
                        update();
                    } catch (SyncException | RuntimeException e) {
                        logger.debug("Could not show the camera on the server: {}", e.getMessage());
                        // Also makes it connect again with the current settings
                        client = null;
                        lastQuery = null;
                        report((e instanceof SyncException) ? e.getMessage() : "There was a problem while sending the location of the camera.");
                        wait = RETRY_INTERVAL;
                    }
                    Thread.sleep(Math.max(wait - (System.nanoTime() - start) / 1_000_000, 20));
                }
            } catch (InterruptedException e) {
                // It has been turned off
            }
            hide();
        }

        private void update() throws SyncException {
            final Camera camera = cameraSupplier.get();
            final String world = ((camera != null) && isSupported(camera.world)) ? getServerWorld(camera.world) : null;
            if (world == null) {
                hide();
                return;
            }
            final long now = System.nanoTime();
            final String name = Configuration.getInstance().getThreeDeeCameraName();
            final String query = camera.getQuery() + ((name != null) ? ("&name=" + SyncClient.encode(cleanName(name))) : "");
            if (query.equals(lastQuery) && world.equals(lastWorld) && (now - lastSent < KEEP_ALIVE_INTERVAL * 1_000_000L)) {
                return;
            }
            if (client == null) {
                final Configuration config = Configuration.getInstance();
                client = new SyncClient(config.getSyncServerAddress(), config.getSyncServerKey(), TIMEOUT);
            }
            client.showCamera(world, id, query);
            lastWorld = world;
            lastQuery = query;
            lastSent = now;
            report(null);
        }

        private void hide() {
            if (lastQuery != null) {
                lastQuery = null;
                try {
                    client.hideCamera(lastWorld, id);
                } catch (SyncException | RuntimeException e) {
                    // The server will do it itself after a while
                    logger.debug("Could not hide the camera on the server: {}", e.getMessage());
                }
            }
        }

        private void report(String problem) {
            if (reported && ((problem == null) ? (lastProblem == null) : problem.equals(lastProblem))) {
                return;
            }
            reported = true;
            lastProblem = problem;
            SwingUtilities.invokeLater(() -> {
                if (sender == this) {
                    statusListener.accept(problem);
                }
            });
        }

        volatile boolean stopped;
        private final String id = UUID.randomUUID().toString();
        private SyncClient client;
        private String lastWorld, lastQuery, lastProblem;
        private boolean reported;
        private long lastSent;

        /** In milliseconds. */
        private static final int TIMEOUT = 10000;
    }
}
