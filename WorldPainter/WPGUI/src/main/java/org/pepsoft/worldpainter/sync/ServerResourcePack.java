package org.pepsoft.worldpainter.sync;

import org.pepsoft.util.ProgressReceiver;
import org.pepsoft.util.ProgressReceiver.OperationCancelled;
import org.pepsoft.worldpainter.Configuration;
import org.pepsoft.worldpainter.sync.ServerDialog.Result;
import org.pepsoft.worldpainter.sync.SyncClient.SyncException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Properties;
import java.util.zip.ZipFile;

/**
 * Gets the resource pack that the server sends to players, from the address at which Minecraft would get it.
 */
public final class ServerResourcePack {
    private ServerResourcePack() {
        // Prevent instantiation
    }

    /**
     * Whether the user has set up a server.
     */
    public static boolean isServerKnown() {
        final Configuration config = Configuration.getInstance();
        return (config.getSyncServerAddress() != null) && (! config.getSyncServerAddress().trim().isEmpty()) && (config.getSyncServerKey() != null);
    }

    /**
     * Download the resource pack of the current server, unless the copy from an earlier time is still the same.
     *
     * @return The file, or {@code null} if it was cancelled or failed, in which case the user has been told why.
     */
    public static Download download(Window parent) {
        final Configuration config = Configuration.getInstance();
        final String address = config.getSyncServerAddress(), key = config.getSyncServerKey();
        final Result<Download> result = ServerDialog.execute(parent, "Resource Pack of the Server", "Getting the resource pack", null, progressReceiver -> {
            progressReceiver.setMessage("Connecting to the server");
            final Properties status = new SyncClient(address, key, 30000).getStatus();
            final String url = status.getProperty("resourcePack");
            if (url == null) {
                throw new SyncException("To tell which resource pack it uses, the server needs version " + PACK_VERSION + " or later of the WorldPainterSync plugin.\nInstall the new WorldPainterSync.jar on the server and restart it.", ServerStatus.Problem.OLD_PLUGIN);
            } else if (url.trim().isEmpty()) {
                throw new SyncException("The server does not have a resource pack.\nWorldPainter can only find it if it is set as \"resource-pack\" in server.properties.");
            }
            final String name = "Resource pack of " + address.trim().replaceAll("[^A-Za-z0-9.\\-]", "_") + ".zip";
            return download(url.trim(), status.getProperty("resourcePackHash", ""), new File(new File(Configuration.getConfigDir(), "server-packs"), name).toPath(), progressReceiver);
        });
        return (result != null) ? result.value : null;
    }

    static Download download(String url, String hash, Path file, ProgressReceiver progressReceiver) throws SyncException, IOException, OperationCancelled {
        hash = hash.trim().toLowerCase();
        if (! hash.matches("[0-9a-f]{40}")) {
            // The hash is optional
            hash = null;
        }
        final String existingHash = Files.isRegularFile(file) ? getHash(file) : null;
        if ((hash != null) && hash.equals(existingHash)) {
            return new Download(file.toFile(), false);
        }
        progressReceiver.setMessage("Downloading the resource pack");
        Files.createDirectories(file.getParent());
        final Path newFile = file.resolveSibling(file.getFileName() + ".part");
        try {
            final HttpURLConnection connection = connect(url);
            try (InputStream in = connection.getInputStream(); OutputStream out = Files.newOutputStream(newFile)) {
                final long size = connection.getContentLengthLong();
                final byte[] buffer = new byte[65536];
                long total = 0;
                int count;
                while ((count = in.read(buffer)) != -1) {
                    total += count;
                    if (total > MAX_SIZE) {
                        throw new SyncException("The resource pack is larger than " + (MAX_SIZE >> 20) + " MB, which is more than Minecraft allows.");
                    }
                    out.write(buffer, 0, count);
                    if (size > 0) {
                        progressReceiver.setProgress(Math.min((float) total / size, 1.0f));
                    } else {
                        progressReceiver.checkForCancellation();
                    }
                }
                if ((size > 0) && (total != size)) {
                    throw new IOException("the connection was lost");
                }
            } catch (IOException e) {
                logger.warn("Could not download {}", url, e);
                throw new SyncException("The resource pack could not be downloaded from\n" + shorten(url) + "\n(" + e.getMessage() + ")");
            } finally {
                connection.disconnect();
            }
            check(newFile, url);
            final String newHash = getHash(newFile);
            if ((hash != null) && (! hash.equals(newHash))) {
                // Minecraft would refuse it. That also happens to the players, so it is useful to know
                throw new SyncException("The resource pack is not the one that the server expects.\nIf it was changed recently, \"resource-pack-sha1\" in server.properties has to be changed too.\nOtherwise the download was damaged; try again.");
            }
            if (newHash.equals(existingHash)) {
                return new Download(file.toFile(), false);
            }
            Files.move(newFile, file, StandardCopyOption.REPLACE_EXISTING);
            return new Download(file.toFile(), true);
        } finally {
            Files.deleteIfExists(newFile);
        }
    }

    /** Follow redirects, which Java doesn't do from http to https. */
    private static HttpURLConnection connect(String url) throws SyncException {
        try {
            URL current = new URL(url);
            for (int i = 0; i < 10; i++) {
                if (! current.getProtocol().matches("https?")) {
                    throw new SyncException("The address of the resource pack on the server is not valid:\n" + shorten(url));
                }
                final HttpURLConnection connection = (HttpURLConnection) current.openConnection();
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(30000);
                connection.setRequestProperty("User-Agent", "evil-WorldPainter");
                final int status = connection.getResponseCode();
                final String location = connection.getHeaderField("Location");
                if ((status >= 300) && (status < 400) && (location != null)) {
                    connection.disconnect();
                    current = new URL(current, location);
                } else if (status == HttpURLConnection.HTTP_OK) {
                    return connection;
                } else {
                    connection.disconnect();
                    throw new SyncException("The resource pack could not be downloaded from\n" + shorten(url) + "\n(" + ((status == HttpURLConnection.HTTP_NOT_FOUND) ? "it is not there any more" : ("error " + status)) + ")");
                }
            }
            throw new SyncException("The resource pack could not be downloaded from\n" + shorten(url) + "\n(too many redirects)");
        } catch (IOException e) {
            logger.warn("Could not connect to {}", url, e);
            throw new SyncException("The resource pack could not be downloaded from\n" + shorten(url) + "\n(" + e + ")");
        }
    }

    /** Check that it is a resource pack, and not for example a web page with a download button. */
    private static void check(Path file, String url) throws SyncException {
        try (ZipFile zipFile = new ZipFile(file.toFile())) {
            if ((zipFile.getEntry("pack.mcmeta") != null) || zipFile.stream().anyMatch(entry -> entry.getName().startsWith("assets/"))) {
                return;
            }
        } catch (IOException e) {
            logger.warn("What was downloaded from {} is not a zip file", url, e);
        }
        throw new SyncException("What is at the address of the resource pack is not a resource pack:\n" + shorten(url));
    }

    private static String shorten(String url) {
        return (url.length() > 100) ? (url.substring(0, 97) + "...") : url;
    }

    private static String getHash(Path file) throws IOException {
        final MessageDigest digest;
        try {
            // What Minecraft uses
            digest = MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException(e);
        }
        try (InputStream in = Files.newInputStream(file)) {
            final byte[] buffer = new byte[65536];
            int count;
            while ((count = in.read(buffer)) != -1) {
                digest.update(buffer, 0, count);
            }
        }
        final StringBuilder hash = new StringBuilder();
        for (byte b: digest.digest()) {
            hash.append(String.format("%02x", b));
        }
        return hash.toString();
    }

    public static final class Download {
        Download(File file, boolean changed) {
            this.file = file;
            this.changed = changed;
        }

        public final File file;
        /** Whether it is different from what was there before. */
        public final boolean changed;
    }

    /** The first version of the plugin that tells which resource pack the server uses. */
    private static final String PACK_VERSION = "1.13.0";
    /** The same as in Minecraft. */
    private static final long MAX_SIZE = 250L << 20;
    private static final Logger logger = LoggerFactory.getLogger(ServerResourcePack.class);
}
