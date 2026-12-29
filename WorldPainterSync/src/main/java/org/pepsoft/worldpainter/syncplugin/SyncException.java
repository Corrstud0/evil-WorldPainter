package org.pepsoft.worldpainter.syncplugin;

/**
 * A problem with a message that is meant for the user of WorldPainter.
 */
final class SyncException extends Exception {
    SyncException(String message) {
        super(message);
    }
}
