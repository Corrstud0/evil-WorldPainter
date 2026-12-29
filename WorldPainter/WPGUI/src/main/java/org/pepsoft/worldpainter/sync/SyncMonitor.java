package org.pepsoft.worldpainter.sync;

import org.pepsoft.util.ProgressReceiver.OperationCancelled;
import org.pepsoft.worldpainter.Configuration;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.sync.SyncClient.ServerChanges;
import org.pepsoft.worldpainter.sync.SyncClient.SyncException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * Regularly asks the server whether the world has changed there since it was pulled or sent, so that the user can be told
 * that their copy is out of date, or if they want that, so that the changes can be shown.
 */
public final class SyncMonitor {
    /**
     * @param worldSupplier Provides the current world, or {@code null} if there is none.
     * @param listener      Will be notified on the event dispatch thread.
     */
    public SyncMonitor(Supplier<World2> worldSupplier, Listener listener) {
        this.worldSupplier = worldSupplier;
        this.listener = listener;
        timer = new javax.swing.Timer(INTERVAL, e -> check());
        timer.setInitialDelay(FIRST_DELAY);
    }

    /**
     * Start checking the server. Has to be invoked on the event dispatch thread.
     */
    public void start() {
        timer.start();
    }

    /**
     * Forget what is known, because the world was changed, or exchanged with the server, and check again soon.
     */
    public void reset() {
        generation++;
        setMessage(null);
        failures = 0;
        skip = 0;
        liveSync = null;
        final World2 world = worldSupplier.get();
        if ((! live) || (world == null)) {
            listener.liveStatusChanged(null, null);
        } else if (LiveSync.isSupported(world)) {
            listener.liveStatusChanged("Live: connecting", "WorldPainter will show what changes on the server.");
        } else {
            listener.liveStatusChanged("Live: pull the world first", "Live updates only work with a world that was opened with Pull from server.");
        }
        if (timer.isRunning()) {
            timer.restart();
        }
    }

    /**
     * Set whether to change the current world when the server changes, instead of only reporting that. Has to be invoked on
     * the event dispatch thread.
     */
    public void setLive(boolean live) {
        this.live = live;
        timer.setDelay(live ? LIVE_INTERVAL : INTERVAL);
        reset();
    }

    private void check() {
        final World2 world = worldSupplier.get();
        final Configuration config = Configuration.getInstance();
        final HashMap<String, String> origin = (world != null) ? world.getAttribute(SyncClient.ATTRIBUTE_ORIGIN).orElse(null) : null;
        if ((origin == null) || checking || (config == null) || (config.getSyncServerAddress() == null) || (config.getSyncServerKey() == null)) {
            return;
        }
        if (skip > 0) {
            // It could not be reached the last time, so don't try it as often
            skip--;
            return;
        }
        final SyncClient client;
        try {
            client = new SyncClient(config.getSyncServerAddress(), config.getSyncServerKey());
        } catch (SyncException e) {
            return;
        }
        checking = true;
        final int currentGeneration = generation;
        if (live && LiveSync.isSupported(world)) {
            if (liveSync == null) {
                liveSync = new LiveSync(world, new LiveSync.Listener() {
                    @Override
                    public void updating(int done, int total) {
                        SwingUtilities.invokeLater(() -> {
                            if (generation == currentGeneration) {
                                listener.liveStatusChanged("Live: updating" + ((total > 1) ? (" (" + (done + 1) + " of " + total + ")") : ""), "Receiving what has changed on the server.");
                            }
                        });
                    }

                    @Override
                    public void updated(Set<Point> tiles) {
                        listener.tilesUpdated(tiles);
                    }
                }, () -> generation != currentGeneration);
            }
            update(client, liveSync, currentGeneration);
            return;
        }
        executor.execute(() -> {
            ServerChanges changes = null;
            try {
                changes = client.getChanges(origin);
            } catch (SyncException | RuntimeException e) {
                // The server may just not be running, or have an old version of the plugin
                logger.debug("Could not check for changes on the server: {}", e.getMessage());
            }
            final ServerChanges result = changes;
            SwingUtilities.invokeLater(() -> {
                checking = false;
                if (generation != currentGeneration) {
                    return;
                }
                if (result == null) {
                    failures = Math.min(failures + 1, MAX_FAILURES);
                    skip = failures - 1;
                } else {
                    failures = 0;
                    setMessage((result.replaced || (result.columnCount >= MIN_COLUMNS)) ? describe(result) : null);
                }
            });
        });
    }

    private void update(SyncClient client, LiveSync liveSync, int currentGeneration) {
        executor.execute(() -> {
            final long start = System.nanoTime();
            String problem = null;
            try {
                liveSync.update(client);
            } catch (SyncException e) {
                problem = e.getMessage();
            } catch (OperationCancelled | InterruptedException e) {
                logger.debug("Live update cancelled");
            } catch (IOException | RuntimeException e) {
                logger.error("Could not get what has changed on the server", e);
                problem = "There was a problem while processing what has changed on the server. See the log for details.";
            }
            final long duration = (System.nanoTime() - start - liveSync.getWaitingTime()) / 1_000_000;
            final String result = problem;
            SwingUtilities.invokeLater(() -> {
                checking = false;
                if (generation != currentGeneration) {
                    return;
                }
                if (result != null) {
                    failures = Math.min(failures + 1, MAX_LIVE_FAILURES);
                    skip = failures - 1;
                    listener.liveStatusChanged("Live: not working", result);
                } else {
                    failures = 0;
                    // Don't keep the server busy all the time if very much is changing
                    skip = (int) Math.min(duration / LIVE_INTERVAL, MAX_LIVE_FAILURES);
                    listener.liveStatusChanged("Live: up to date", "What changes on the server is shown here within about " + (LIVE_INTERVAL / 1000 + 5) + " seconds, except where you have edited something.\nNothing is sent to the server until you use Sync to server.");
                }
            });
        });
    }

    private void setMessage(String message) {
        if ((message == null) ? (this.message != null) : (! message.equals(this.message))) {
            this.message = message;
            listener.serverChanged(message);
        }
    }

    static String describe(ServerChanges changes) {
        if (changes.replaced) {
            return changes.serverWorld + " on the server has been replaced from another copy of WorldPainter since your last pull or sync.";
        }
        return changes.serverWorld + " on the server has changed since your last pull or sync:\nabout " + String.format("%,d", changes.columnCount) + " columns of blocks are different, in " + String.format("%,d", changes.chunkCount) + ((changes.chunkCount == 1) ? " chunk." : " chunks.");
    }

    private final Supplier<World2> worldSupplier;
    private final Listener listener;
    private final javax.swing.Timer timer;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        final Thread thread = new Thread(runnable, "Server Monitor");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    private boolean checking;
    private int failures, skip;
    private volatile int generation;
    private boolean live;
    private LiveSync liveSync;
    private String message;

    /** In milliseconds. */
    private static final int INTERVAL = 60000, LIVE_INTERVAL = 10000, FIRST_DELAY = 5000;
    /** Ignore a few blocks here and there. */
    private static final int MIN_COLUMNS = 200;
    private static final int MAX_FAILURES = 10, MAX_LIVE_FAILURES = 6;
    private static final Logger logger = LoggerFactory.getLogger(SyncMonitor.class);

    public interface Listener {
        /**
         * @param message A description of what has changed on the server, or {@code null} if that isn't much.
         */
        void serverChanged(String message);

        /**
         * @param status      The status of the live updates, or {@code null} if they are turned off.
         * @param explanation An explanation of the status.
         */
        void liveStatusChanged(String status, String explanation);

        /**
         * What is on some tiles, or what is known about the server, has been changed.
         */
        void tilesUpdated(Set<Point> tiles);
    }
}
