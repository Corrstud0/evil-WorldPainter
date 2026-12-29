package org.pepsoft.worldpainter.sync;

import org.pepsoft.worldpainter.Configuration;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.sync.SyncClient.ServerChanges;
import org.pepsoft.worldpainter.sync.SyncClient.SyncException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.util.HashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * Regularly asks the server whether the world has changed there since it was pulled or sent, so that the user can be told
 * that their copy is out of date.
 */
public final class SyncMonitor {
    /**
     * @param worldSupplier Provides the current world, or {@code null} if there is none.
     * @param listener      Will be notified on the event dispatch thread.
     */
    public SyncMonitor(Supplier<World2> worldSupplier, Listener listener) {
        this.worldSupplier = worldSupplier;
        this.listener = listener;
        timer = new Timer(INTERVAL, e -> check());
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
        if (timer.isRunning()) {
            timer.restart();
        }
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
    private final Timer timer;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        final Thread thread = new Thread(runnable, "Server Monitor");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    private boolean checking;
    private int generation, failures, skip;
    private String message;

    /** In milliseconds. */
    private static final int INTERVAL = 60000, FIRST_DELAY = 5000;
    /** Ignore a few blocks here and there. */
    private static final int MIN_COLUMNS = 200;
    private static final int MAX_FAILURES = 10;
    private static final Logger logger = LoggerFactory.getLogger(SyncMonitor.class);

    @FunctionalInterface
    public interface Listener {
        /**
         * @param message A description of what has changed on the server, or {@code null} if that isn't much.
         */
        void serverChanged(String message);
    }
}
