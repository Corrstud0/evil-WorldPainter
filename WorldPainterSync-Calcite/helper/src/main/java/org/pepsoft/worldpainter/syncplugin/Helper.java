package org.pepsoft.worldpainter.syncplugin;

import java.io.IOException;
import java.io.Reader;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The part of WorldPainter Sync for Calcite to which WorldPainter connects. It is started by the plugin, and stops by itself
 * a minute after the Minecraft server has stopped.
 */
public final class Helper {
    private Helper() {
        // Prevent instantiation
    }

    /**
     * @param args The folder of the plugin, the port and the address on which to listen for WorldPainter.
     */
    public static void main(String[] args) throws IOException {
        System.setProperty("java.util.logging.SimpleFormatter.format", "[%1$tF %1$tT] [%4$s] %5$s%6$s%n");
        final Logger logger = Logger.getLogger("WorldPainterSync");
        // Absolute, because the plugin was started from the folder of the server
        final Path folder = Path.of(args[0]).toAbsolutePath().normalize(), files = folder.resolve("files");
        final int port = Integer.parseInt(args[1]);
        Files.createDirectories(files);
        try (FileChannel channel = FileChannel.open(folder.resolve("helper.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE); FileLock lock = channel.tryLock()) {
            if (lock == null) {
                logger.info("Another helper is still running");
                return;
            }
            deleteOldFiles(files);
            final String key = getKey(files.resolve("key.txt"));
            if (key.length() < 20) {
                logger.severe("The key in " + files.resolve("key.txt") + " is too short to be safe. Delete the file to have a new one generated");
                return;
            }
            final Path serverFolder = folder.getParent().getParent();
            final Properties settings = new Properties();
            try (Reader in = Files.newBufferedReader(serverFolder.resolve("server.properties"))) {
                settings.load(in);
            }
            final Path levelFolder = serverFolder.resolve(settings.getProperty("level-name", "world")).normalize();
            if (! Files.exists(levelFolder.resolve("level.dat"))) {
                logger.severe("There is no world in " + levelFolder);
                return;
            }
            final Link link = new Link(files, VERSION, port, args[2], key, levelFolder.getFileName().toString(), logger);
            final ChangeTracker tracker = new ChangeTracker(link, files.resolve("changes.dat"), levelFolder, logger);
            link.setListener(tracker);
            final Live live = new Live(link, serverFolder.resolve("logs").resolve("latest.log"), logger);
            link.setLive(live);
            final HelperServer server;
            try {
                server = new HelperServer(args[2], port, key, link, settings, levelFolder, files, tracker, live, logger);
            } catch (IOException e) {
                logger.log(Level.SEVERE, "Could not listen on port " + port + "; is something else using it? Choose another one in " + folder.resolve("config.toml"), e);
                return;
            }
            logger.info("Listening for WorldPainter on port " + port);
            try {
                link.run();
            } finally {
                server.close();
                live.close();
                tracker.close();
                Files.deleteIfExists(files.resolve("link.txt"));
            }
        }
    }

    private static String getKey(Path file) throws IOException {
        try {
            return Files.readString(file).trim();
        } catch (NoSuchFileException e) {
            final String key = createKey();
            Link.writePrivately(file, key + "\n");
            return key;
        }
    }

    static String createKey() {
        final byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static void deleteOldFiles(Path folder) throws IOException {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(folder, "{download-,upload-,edit-,states.txt}*")) {
            for (Path file: stream) {
                Files.delete(file);
            }
        }
    }

    /** The same as in worldpaintersync.calx, plugin.toml and calx.toml. */
    private static final String VERSION = "0.3.1";
}
