package org.pepsoft.worldpainter.syncplugin;

import java.util.UUID;

/**
 * What the helper is doing for WorldPainter. Only one thing can be done at the same time.
 */
final class SyncStatus {
    /**
     * @return The number by which WorldPainter can recognise it.
     */
    synchronized String begin() throws SyncException {
        // If the connection was lost silently the previous upload will never end
        final boolean abandoned = (state == State.RECEIVING) && (System.nanoTime() - lastActivity > UPLOAD_TIMEOUT);
        if (((state == State.RECEIVING) || (state == State.MERGING)) && (! abandoned)) {
            throw new SyncException("Another sync is still in progress.");
        }
        if (readers > 0) {
            throw new SyncException("A world is being pulled from the server; try again when that is done.");
        }
        id = UUID.randomUUID().toString();
        state = State.RECEIVING;
        message = "Receiving the map";
        lastActivity = System.nanoTime();
        return id;
    }

    /**
     * Report that something of an upload has arrived.
     */
    synchronized void report(String id) throws SyncException {
        if (! this.id.equals(id) || (state == State.FAILED)) {
            throw new SyncException("The upload was cancelled.");
        }
        lastActivity = System.nanoTime();
    }

    synchronized void setBusy(String id, String message) throws SyncException {
        report(id);
        state = State.MERGING;
        this.message = message;
    }

    synchronized void succeed(String id, String message) {
        end(id, State.DONE, message);
    }

    synchronized void fail(String id, String message) {
        end(id, State.FAILED, message);
    }

    /**
     * Stop an upload. Once the world is being changed it is too late for that.
     */
    synchronized void cancel(String id) {
        if (state == State.RECEIVING) {
            end(id, State.FAILED, "The upload was cancelled.");
        }
    }

    synchronized void beginReading() throws SyncException {
        if (state == State.MERGING) {
            throw new SyncException("The server is merging changes into a world; try again when that is done.");
        }
        readers++;
    }

    synchronized void endReading() {
        readers--;
    }

    synchronized String getId() {
        return id;
    }

    synchronized String getState() {
        return state.name();
    }

    synchronized String getMessage() {
        return message;
    }

    private void end(String id, State state, String message) {
        if (this.id.equals(id)) {
            this.state = state;
            this.message = message;
        }
    }

    private String id = "", message = "none since the server was started";
    private State state = State.IDLE;
    private long lastActivity;
    private int readers;

    /** In nanoseconds. */
    private static final long UPLOAD_TIMEOUT = 120_000_000_000L;

    private enum State {IDLE, RECEIVING, MERGING, DONE, FAILED}
}
