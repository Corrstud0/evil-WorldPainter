package org.pepsoft.worldpainter.syncplugin;

import com.sun.net.httpserver.HttpExchange;
import org.bukkit.event.HandlerList;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;

import javax.crypto.Mac;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import java.util.zip.Deflater;
import java.util.zip.ZipOutputStream;

/**
 * Answers the requests of WorldPainter.
 */
final class SyncServer extends WebServer {
    SyncServer(SyncPlugin plugin, WorldSwapper swapper, String key) throws IOException {
        super(plugin.getConfig().getString("bind-address", "0.0.0.0"), plugin.getConfig().getInt("port"), key, plugin.getLogger());
        this.plugin = plugin;
        this.swapper = swapper;
        merger = new WorldMerger(plugin, swapper);
        plugin.getServer().getPluginManager().registerEvents(merger, plugin);
        chunkReader = new ChunkReader(plugin);
        maxUploadSize = plugin.getConfig().getLong("max-upload-mb") * 1024 * 1024;
        on("/wpsync/status", "GET", true, this::status);
        on(CHANGES_PATH, "GET", true, this::changes);
        on("/wpsync/cancel", "POST", true, this::cancel);
        on("/wpsync/world", "POST", true, this::receiveWorld);
        on("/wpsync/merge", "POST", true, this::receiveChanges);
        on(CAMERA_PATH, "POST", true, this::camera);
        on(LIVE_PATH, "GET", true, this::live);
        on("/wpsync/say", "POST", true, this::say);
        on(CHUNKS_PATH, "GET", true, this::sendChunks);
        on(DOWNLOAD_PATH, "GET", true, this::sendWorld);
        start();
    }

    @Override
    void close() {
        super.close();
        HandlerList.unregisterAll(merger);
    }

    private void status(HttpExchange exchange, Properties response) {
        final WorldSwapper.Status status = swapper.getStatus();
        response.setProperty("id", status.id());
        response.setProperty("state", status.state().name());
        response.setProperty("message", status.message());
        response.setProperty("plugin", plugin.getPluginMeta().getVersion());
        response.setProperty("time", Long.toString(System.currentTimeMillis()));
        response.setProperty("minecraft", Bukkit.getMinecraftVersion());
        // Empty if there is none
        response.setProperty("resourcePack", Objects.requireNonNullElse(Bukkit.getResourcePack(), ""));
        response.setProperty("resourcePackHash", Objects.requireNonNullElse(Bukkit.getResourcePackHash(), ""));
        plugin.getPlayers().count(response);
        response.setProperty("dataVersion", Integer.toString(swapper.getDataVersion()));
        response.setProperty("worlds", String.join("/", plugin.getWorlds()));
        for (String name: plugin.getWorlds()) {
            final World world = Bukkit.getWorld(name);
            // A new world has the default height
            response.setProperty("minHeight." + name, Integer.toString((world != null) ? world.getMinHeight() : -64));
            response.setProperty("maxHeight." + name, Integer.toString((world != null) ? world.getMaxHeight() : 320));
        }
        response.setProperty("mergeWorlds", plugin.getWorlds().stream().filter(name -> Bukkit.getWorld(name) != null).collect(Collectors.joining("/")));
        response.setProperty("skippedChunks", merger.getSkippedChunks());
        for (World world: Bukkit.getWorlds()) {
            final Area area = plugin.getSelections().get(world.getName());
            if (area != null) {
                response.setProperty("area." + world.getName(), area.toString());
            }
        }
        response.setProperty("pullWorlds", Bukkit.getWorlds().stream().filter(Worlds::canBePulled).map(World::getName).collect(Collectors.joining("/")));
    }

    /**
     * Report how much has changed since WorldPainter got its copy of a world, and if it asks for that, where.
     */
    private void changes(HttpExchange exchange, Properties response) throws SyncException {
        final Map<String, String> query = getQuery(exchange);
        final String area = query.get("area");
        try {
            plugin.getTracker().describe(getName(exchange, CHANGES_PATH), Long.parseLong(query.getOrDefault("since", "")), query.getOrDefault("client", ""), (area != null) ? Area.parse(area) : null, query.containsKey("list"), response);
        } catch (NumberFormatException e) {
            throw new SyncException("Invalid time");
        }
    }

    /**
     * Show or hide the camera of a 3D view.
     */
    private void camera(HttpExchange exchange, Properties response) throws SyncException {
        final Map<String, String> query = getQuery(exchange);
        final String client = getClient(query);
        if (query.containsKey("hide")) {
            plugin.getCameras().hide(client);
        } else {
            try {
                final String label = plugin.getCameras().show(client, query.getOrDefault("name", ""), getName(exchange, CAMERA_PATH), Double.parseDouble(query.getOrDefault("x", "")), Double.parseDouble(query.getOrDefault("y", "")), Double.parseDouble(query.getOrDefault("z", "")),
                        Float.parseFloat(query.getOrDefault("yaw", "")), Float.parseFloat(query.getOrDefault("pitch", "")));
                response.setProperty("label", label);
            } catch (NumberFormatException e) {
                throw new SyncException("Invalid location");
            }
            // For the next request, which will follow soon, so that it doesn't have to ask for one first
            challenge(exchange, response);
        }
    }

    /**
     * Report where the players and the other cameras are, and what has been said since the last time.
     */
    private void live(HttpExchange exchange, Properties response) throws SyncException {
        final Map<String, String> query = getQuery(exchange);
        final String world = getName(exchange, LIVE_PATH);
        if (query.containsKey("players")) {
            plugin.getPlayers().describe(world, response);
            plugin.getCameras().describe(world, getClient(query), response);
        }
        if (query.containsKey("chat")) {
            plugin.getChat().describe(query.get("chat"), response);
        }
        // For the next request, which will follow soon
        challenge(exchange, response);
    }

    /**
     * Say something in the chat.
     */
    private void say(HttpExchange exchange, Properties response) throws SyncException {
        final Map<String, String> query = getQuery(exchange);
        plugin.getChat().say(query.getOrDefault("name", ""), query.getOrDefault("text", ""));
    }

    private void cancel(HttpExchange exchange, Properties response) {
        swapper.cancel(getQuery(exchange).getOrDefault("id", ""));
    }

    /**
     * Send the map of a world, followed by a signature of all of it. If the query contains an area, or if it is a list of
     * regions, which is what older versions of WorldPainter use, only those parts are sent.
     *
     * <p>With {@code headers} the world is saved, but only the headers of the region files are sent, from which can be told
     * exactly which chunks have been saved since an earlier time. With {@code chunks} only the listed chunks are sent, as
     * they were when the world was last saved.
     */
    private void sendWorld(HttpExchange exchange, Properties response) throws IOException, SyncException {
        final String name = getName(exchange, DOWNLOAD_PATH);
        final MapRequest request = MapRequest.parse(exchange);
        final World world = Bukkit.getWorld(name);
        if (world == null) {
            throw new SyncException("There is no world named " + name + " loaded on the server.");
        }
        swapper.beginReading();
        try {
            final Properties info = new Properties();
            // Everything that was changed recently is still only in memory
            Bukkit.getScheduler().callSyncMethod(plugin, () -> {
                if (request.track()) {
                    plugin.getTracker().track(world);
                }
                info.setProperty("time", Long.toString(System.currentTimeMillis()));
                if (request.chunks() == null) {
                    world.save(true);
                }
                final Location spawn = world.getSpawnLocation();
                info.setProperty("spawnX", Integer.toString(spawn.getBlockX()));
                info.setProperty("spawnZ", Integer.toString(spawn.getBlockZ()));
                return null;
            }).get(5, TimeUnit.MINUTES);
            info.setProperty("minHeight", Integer.toString(world.getMinHeight()));
            info.setProperty("maxHeight", Integer.toString(world.getMaxHeight()));
            // To be able to tell whether the answers to several requests belong together
            info.setProperty("state", swapper.getReadingState() + "." + world.getUID());

            sendMap(exchange, name, request, info, world.getWorldPath().resolve("region"), plugin.getDataFolder().toPath().resolve("download-" + UUID.randomUUID() + ".tmp"));
        } catch (ExecutionException | TimeoutException e) {
            throw new IOException("Error while sending " + name, e);
        } catch (InterruptedException e) {
            throw new InterruptedIOException("The plugin is being disabled");
        } finally {
            swapper.endReading();
        }
    }

    /**
     * Send some chunks, as they are at this moment, followed by a signature of all of them. This is much less work for the
     * server than {@link #sendWorld}, for which it has to save the world first.
     */
    private void sendChunks(HttpExchange exchange, Properties response) throws IOException, SyncException {
        final String name = getName(exchange, CHUNKS_PATH);
        final List<int[]> chunks = getChunks(exchange);
        final World world = Bukkit.getWorld(name);
        if (world == null) {
            throw new SyncException("There is no world named " + name + " loaded on the server.");
        }
        swapper.beginReading();
        try {
            final Location spawn = world.getSpawnLocation();
            final Properties info = new Properties();
            info.setProperty("minHeight", Integer.toString(world.getMinHeight()));
            info.setProperty("maxHeight", Integer.toString(world.getMaxHeight()));
            info.setProperty("spawnX", Integer.toString(spawn.getBlockX()));
            info.setProperty("spawnZ", Integer.toString(spawn.getBlockZ()));
            exchange.getResponseHeaders().set("Content-Type", "application/zip");
            exchange.sendResponseHeaders(200, 0);
            final Mac mac = startSignature(exchange);
            try (ZipOutputStream out = new ZipOutputStream(exchange.getResponseBody())) {
                out.setLevel(Deflater.BEST_SPEED);
                sendProperties(out, info, mac);
                chunkReader.read(world, chunks, (x, z, contents) -> sendEntry(out, "chunk/" + x + "." + z, new ByteArrayInputStream(contents), mac));
                sendSignature(out, mac);
            }
        } catch (GeneralSecurityException | TimeoutException e) {
            throw new IOException("Error while sending part of " + name, e);
        } catch (InterruptedException e) {
            throw new InterruptedIOException("The plugin is being disabled");
        } finally {
            swapper.endReading();
        }
    }

    /**
     * Receive a map with which a world, or an area of it, will be replaced. It may consist of several parts, so that it can
     * be larger than one upload. Nothing is replaced until all of them are there.
     */
    private void receiveWorld(HttpExchange exchange, Properties response) throws IOException, SyncException {
        final Map<String, String> query = getQuery(exchange);
        final int part, partCount;
        try {
            part = Integer.parseInt(query.getOrDefault("part", "1"));
            partCount = Integer.parseInt(query.getOrDefault("parts", "1"));
        } catch (NumberFormatException e) {
            throw new SyncException("Invalid part");
        }
        final Area area = query.containsKey("area") ? Area.parse(query.get("area")) : null;
        final String client = getClient(query);
        receive(exchange, response, WORLD_PATH, name -> {
            if (part == 1) {
                return swapper.begin(name, true, client);
            } else {
                swapper.resume(query.getOrDefault("id", ""), name, part, partCount);
                return query.get("id");
            }
        }, (id, name, file) -> {
            swapper.extract(id, file, part == 1, part >= partCount, area);
            if (part >= partCount) {
                swapper.swap();
            }
        });
    }

    private void receiveChanges(HttpExchange exchange, Properties response) throws IOException, SyncException {
        final Map<String, String> query = getQuery(exchange);
        final String client = getClient(query);
        receive(exchange, response, MERGE_PATH, name -> swapper.begin(name, false, client), (id, name, file) -> merger.start(id, name, file, query.getOrDefault("queue", ""), client));
    }

    private void receive(HttpExchange exchange, Properties response, String pathPrefix, Starter starter, Receiver receiver) throws IOException, SyncException {
        // The name is in the path because that is part of the signature
        final String name = getName(exchange, pathPrefix);
        if (! plugin.getWorlds().contains(name)) {
            throw new SyncException("The server does not allow this world to be changed. Add it to the list in plugins/WorldPainterSync/config.yml.");
        }
        final long size = getUploadSize(exchange);
        if ((size <= 0) || (size > maxUploadSize)) {
            throw new SyncException("The map is too large for the server (" + (size >> 20) + " MB). The limit is max-upload-mb in plugins/WorldPainterSync/config.yml.");
        }
        final String id = starter.start(name);
        try {
            final Path folder = plugin.getDataFolder().toPath();
            // The upload, its extracted contents, and some to spare
            if (Files.getFileStore(folder).getUsableSpace() < size * 2 + (1L << 30)) {
                throw new SyncException("There is not enough free disk space on the server.");
            }
            final Path file = swapper.getUploadFile(id);
            receiveFile(exchange, file, () -> swapper.reportActivity(id));
            receiver.receive(id, name, file);
        } catch (SyncException e) {
            swapper.fail(id, e.getMessage());
            throw e;
        } catch (IOException | RuntimeException e) {
            swapper.fail(id, "The upload failed.");
            throw new IOException("Error while receiving a map", e);
        }
        response.setProperty("id", id);
    }

    private final SyncPlugin plugin;
    private final WorldSwapper swapper;
    private final WorldMerger merger;
    private final ChunkReader chunkReader;
    private final long maxUploadSize;

    private static final String WORLD_PATH = "/wpsync/world/", MERGE_PATH = "/wpsync/merge/", DOWNLOAD_PATH = "/wpsync/download/", CHANGES_PATH = "/wpsync/changes/", CHUNKS_PATH = "/wpsync/chunks/", CAMERA_PATH = "/wpsync/camera/", LIVE_PATH = "/wpsync/live/";

    @FunctionalInterface
    private interface Starter {
        String start(String worldName) throws SyncException;
    }

    @FunctionalInterface
    private interface Receiver {
        void receive(String id, String worldName, Path file) throws IOException, SyncException;
    }
}
