package org.pepsoft.worldpainter;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

/**
 * A lock on a file, to make sure that only one instance of WorldPainter is running with autosave enabled.
 */
final class SessionLock {
    private SessionLock() {
        // Prevent instantiation
    }

    /**
     * Try to get the lock, and if successful keep it until WorldPainter exits.
     *
     * @return {@code false} if another instance of WorldPainter has the lock.
     */
    static synchronized boolean tryAcquire(File configDir) throws IOException {
        if (lock != null) {
            return true;
        }
        // The file may already exist without another instance running, if WorldPainter has crashed
        final Path path = new File(configDir, "wpsession.lock").toPath();
        final FileChannel channel = FileChannel.open(path, CREATE, WRITE);
        final FileLock newLock = channel.tryLock();
        if (newLock == null) {
            channel.close();
            return false;
        } else if (! Files.exists(path)) {
            // The other instance was just deleting the file. Leave it for the next attempt
            channel.close();
            return false;
        }
        lock = newLock;
        Runtime.getRuntime().addShutdownHook(new Thread("Lock File Eraser") {
            @Override
            public void run() {
                try {
                    newLock.release();
                    channel.close();
                    Files.delete(path);
                } catch (IOException e) {
                    logger.error("Could not delete lock file " + path, e);
                }
            }
        });
        return true;
    }

    private static FileLock lock;
    private static final Logger logger = LoggerFactory.getLogger(SessionLock.class);
}
