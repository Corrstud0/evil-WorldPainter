package org.pepsoft.worldpainter.syncplugin;

import com.sun.net.httpserver.HttpExchange;

import javax.crypto.Mac;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.zip.Deflater;
import java.util.zip.ZipOutputStream;

/**
 * Answers the requests of WorldPainter for a Calcite server.
 */
final class HelperServer extends WebServer {
    HelperServer(String bindAddress, int port, String key, Link link, Properties settings, Path levelFolder, Path folder, ChangeTracker tracker, Live live, Logger logger) throws IOException {
        super(bindAddress, port, key, logger);
        this.link = link;
        this.settings = settings;
        this.levelFolder = levelFolder;
        this.folder = folder;
        this.tracker = tracker;
        this.live = live;
        merger = new CalciteMerger(link, status, tracker, folder, logger);
        on("/wpsync/status", "GET", true, this::status);
        on(DOWNLOAD_PATH, "GET", true, this::sendWorld);
        on(CHANGES_PATH, "GET", true, this::changes);
        on(CHUNKS_PATH, "GET", true, this::sendChunks);
        on("/wpsync/cancel", "POST", true, (exchange, response) -> status.cancel(getQuery(exchange).getOrDefault("id", "")));
        on(MERGE_PATH, "POST", true, this::receiveChanges);
        on(LIVE_PATH, "GET", true, this::live);
        on(CAMERA_PATH, "POST", true, this::camera);
        on("/wpsync/say", "POST", true, this::say);
        on("/wpsync/world", "POST", true, HelperServer::refuse);
        start();
    }

    private static void refuse(HttpExchange exchange, Properties response) throws SyncException {
        throw new SyncException(NOT_SUPPORTED);
    }

    private void status(HttpExchange exchange, Properties response) throws IOException, SyncException {
        checkConnected();
        final LevelFile level = LevelFile.read(levelFolder.resolve("level.dat"));
        final Map<String, Link.World> worlds = link.getWorlds();
        synchronized (status) {
            response.setProperty("id", status.getId());
            response.setProperty("state", status.getState());
            response.setProperty("message", status.getMessage());
        }
        response.setProperty("server", "Calcite");
        response.setProperty("plugin", PROTOCOL_VERSION);
        response.setProperty("time", Long.toString(System.currentTimeMillis()));
        response.setProperty("minecraft", level.minecraft());
        response.setProperty("dataVersion", Integer.toString(level.dataVersion()));
        if (link.mayShowPlayers() && (link.getPlayers() >= 0)) {
            response.setProperty("players", Integer.toString(link.isPaused() ? 0 : link.getPlayers()));
        }
        response.setProperty("resourcePack", settings.getProperty("resource-pack", ""));
        response.setProperty("resourcePackHash", settings.getProperty("resource-pack-sha1", ""));
        response.setProperty("worlds", "");
        response.setProperty("mergeWorlds", worlds.entrySet().stream().filter(entry -> mayBeMerged(entry.getKey(), entry.getValue())).map(Map.Entry::getKey).collect(Collectors.joining("/")));
        worlds.forEach((name, world) -> {
            response.setProperty("minHeight." + name, Integer.toString(world.minHeight()));
            response.setProperty("maxHeight." + name, Integer.toString(world.maxHeight()));
        });
        response.setProperty("skippedChunks", merger.getSkippedChunks());
        response.setProperty("mergeOnly", NOT_REPLACED);
        response.setProperty("pullWorlds", worlds.entrySet().stream().filter(entry -> entry.getValue().canBePulled()).map(Map.Entry::getKey).collect(Collectors.joining("/")));
    }

    private void sendWorld(HttpExchange exchange, Properties response) throws IOException, SyncException {
        checkConnected();
        final String name = getName(exchange, DOWNLOAD_PATH);
        final MapRequest request = MapRequest.parse(exchange);
        final Link.World world = getWorld(name);
        final Properties info = new Properties();
        status.beginReading();
        try {
            if (request.track()) {
                // From before the world is saved, so that nothing is missed
                tracker.track(name, world);
            }
            info.setProperty("time", Long.toString(System.currentTimeMillis()));
            if (request.chunks() == null) {
                // Everything that was changed recently is still only in memory
                link.save();
            }
            describe(world, info);
            // To be able to tell whether the answers to several requests belong together. Worlds are never replaced yet
            info.setProperty("state", "0." + world.id());
            final Path regionFolder = getFolder(world).resolve("region");
            if (! Files.isDirectory(regionFolder)) {
                throw new SyncException("The world " + name + " is empty.");
            }
            sendMap(exchange, name, request, info, regionFolder, folder.resolve("download-" + UUID.randomUUID() + ".tmp"));
        } catch (InterruptedException e) {
            throw new InterruptedIOException("The server is stopping");
        } finally {
            status.endReading();
        }
    }

    /**
     * Send the blocks of a few chunks, which is a lot faster than sending the files in which they are.
     */
    private void sendChunks(HttpExchange exchange, Properties response) throws IOException, SyncException {
        checkConnected();
        final String name = getName(exchange, CHUNKS_PATH);
        final List<int[]> chunks = getChunks(exchange);
        final Link.World world = getWorld(name);
        final ChunkFiles files = new ChunkFiles(getFolder(world).resolve("region"));
        final Properties info = new Properties();
        describe(world, info);
        status.beginReading();
        try {
            tracker.save(name, chunks);
            exchange.getResponseHeaders().set("Content-Type", "application/zip");
            exchange.sendResponseHeaders(200, 0);
            final Mac mac = startSignature(exchange);
            try (ZipOutputStream out = new ZipOutputStream(exchange.getResponseBody())) {
                out.setLevel(Deflater.BEST_SPEED);
                sendProperties(out, info, mac);
                for (int[] chunk: chunks) {
                    final Map<String, Object> contents = files.read(chunk[0], chunk[1]);
                    final ChunkData data = (contents != null) ? new ChunkData(contents, world.minHeight(), world.maxHeight()) : null;
                    if ((data != null) && data.isComplete) {
                        sendEntry(out, "chunk/" + chunk[0] + "." + chunk[1], new ByteArrayInputStream(data.encode()), mac);
                    }
                }
                sendSignature(out, mac);
            }
        } catch (GeneralSecurityException e) {
            throw new IOException("Error while sending part of " + name, e);
        } catch (InterruptedException e) {
            throw new InterruptedIOException("The server is stopping");
        } finally {
            status.endReading();
        }
    }

    /**
     * Report how much has changed since WorldPainter got its copy of a world, and if it asks for that, where.
     */
    private void changes(HttpExchange exchange, Properties response) throws SyncException {
        final Map<String, String> query = getQuery(exchange);
        final String area = query.get("area");
        try {
            tracker.describe(getName(exchange, CHANGES_PATH), Long.parseLong(query.getOrDefault("since", "")), query.getOrDefault("client", ""), (area != null) ? Area.parse(area) : null, query.containsKey("list"), response);
        } catch (NumberFormatException e) {
            throw new SyncException("Invalid time");
        }
    }

    private void receiveChanges(HttpExchange exchange, Properties response) throws IOException, SyncException {
        checkConnected();
        final Map<String, String> query = getQuery(exchange);
        final String client = getClient(query), name = getName(exchange, MERGE_PATH);
        final Link.World world = getWorld(name);
        if (! mayBeMerged(name, world)) {
            throw new SyncException("The server does not allow this world to be changed. Add it to merge_worlds in plugins/worldpaintersync/config.toml.");
        }
        final long size = getUploadSize(exchange);
        if ((size <= 0) || (size > MAX_UPLOAD_SIZE)) {
            throw new SyncException("The changes are too large for the server (" + (size >> 20) + " MB).");
        }
        final String id = status.begin();
        final Path file = folder.resolve("upload-" + id + ".tmp");
        boolean started = false;
        try {
            // The upload, the backup, and some to spare. It is zero if the system can't tell
            final long space = folder.toFile().getUsableSpace();
            if ((space > 0) && (space < size * 2 + (1L << 30))) {
                throw new SyncException("There is not enough free disk space on the server.");
            }
            receiveFile(exchange, file, () -> status.report(id));
            merger.start(id, name, world, getFolder(world), file, query.getOrDefault("queue", ""), client);
            started = true;
        } catch (SyncException e) {
            status.fail(id, e.getMessage());
            throw e;
        } catch (IOException | RuntimeException e) {
            status.fail(id, "The upload failed.");
            throw new IOException("Error while receiving changes", e);
        } finally {
            if (! started) {
                Files.deleteIfExists(file);
            }
        }
        response.setProperty("id", id);
    }

    /**
     * Report where the players and the other cameras are, and what has been said since the last time.
     */
    private void live(HttpExchange exchange, Properties response) throws IOException, SyncException {
        checkConnected();
        final Map<String, String> query = getQuery(exchange);
        final String name = getName(exchange, LIVE_PATH);
        if (query.containsKey("players")) {
            live.describe(name, getWorld(name), getClient(query), response);
        }
        if (query.containsKey("chat")) {
            live.describeChat(query.get("chat"), response);
        }
        // For the next request, which will follow soon, so that it doesn't have to ask for one first
        challenge(exchange, response);
    }

    /**
     * Show or hide the camera of a 3D view.
     */
    private void camera(HttpExchange exchange, Properties response) throws IOException, SyncException {
        checkConnected();
        final Map<String, String> query = getQuery(exchange);
        final String client = getClient(query);
        if (query.containsKey("hide")) {
            live.hideCamera(client);
            return;
        }
        final String name = getName(exchange, CAMERA_PATH);
        getWorld(name);
        try {
            response.setProperty("label", live.showCamera(client, query.getOrDefault("name", ""), name, Double.parseDouble(query.getOrDefault("x", "")), Double.parseDouble(query.getOrDefault("y", "")), Double.parseDouble(query.getOrDefault("z", "")),
                    Float.parseFloat(query.getOrDefault("yaw", "")), Float.parseFloat(query.getOrDefault("pitch", ""))));
        } catch (NumberFormatException e) {
            throw new SyncException("Invalid location");
        }
        challenge(exchange, response);
    }

    /**
     * Say something in the chat.
     */
    private void say(HttpExchange exchange, Properties response) throws IOException, SyncException {
        checkConnected();
        final Map<String, String> query = getQuery(exchange);
        live.say(query.getOrDefault("name", ""), query.getOrDefault("text", ""));
    }

    private Link.World getWorld(String name) throws SyncException {
        final Link.World world = link.getWorlds().get(name);
        if (world == null) {
            throw new SyncException("There is no world named " + name + " loaded on the server.");
        }
        return world;
    }

    /**
     * Whether the owner of the server allows a world to be changed.
     */
    private boolean mayBeMerged(String name, Link.World world) {
        return world.canBePulled() && (link.getMergeWorlds().contains(name) || link.getMergeWorlds().contains(world.id()));
    }

    /**
     * Get the folder with the files of a world.
     */
    private Path getFolder(Link.World world) {
        final int p = world.id().indexOf(':');
        return levelFolder.resolve("dimensions").resolve(world.id().substring(0, p)).resolve(world.id().substring(p + 1));
    }

    private void describe(Link.World world, Properties info) throws IOException {
        final LevelFile level = LevelFile.read(levelFolder.resolve("level.dat"));
        info.setProperty("spawnX", Integer.toString(level.spawnX()));
        info.setProperty("spawnZ", Integer.toString(level.spawnZ()));
        info.setProperty("minHeight", Integer.toString(world.minHeight()));
        info.setProperty("maxHeight", Integer.toString(world.maxHeight()));
    }

    private void checkConnected() throws SyncException {
        if (! link.isConnected()) {
            throw new SyncException("The Minecraft server is still starting, or it has stopped. Try again in a minute.");
        }
    }

    private final Link link;
    private final Properties settings;
    private final Path levelFolder, folder;

    private final SyncStatus status = new SyncStatus();
    private final ChangeTracker tracker;
    private final CalciteMerger merger;
    private final Live live;

    private static final String DOWNLOAD_PATH = "/wpsync/download/", CHANGES_PATH = "/wpsync/changes/", CHUNKS_PATH = "/wpsync/chunks/", MERGE_PATH = "/wpsync/merge/", LIVE_PATH = "/wpsync/live/", CAMERA_PATH = "/wpsync/camera/";
    private static final long MAX_UPLOAD_SIZE = 4L << 30;
    /** The version of the plugin for Paper of which this one understands the requests, except for those it refuses. */
    private static final String PROTOCOL_VERSION = "1.14.0";
    private static final String NOT_SUPPORTED = "The WorldPainterSync plugin for Calcite can't do this yet.";
    private static final String NOT_REPLACED = "The WorldPainterSync plugin for Calcite can't replace a whole world.\nPull the world from the server and use merging instead.";
}
