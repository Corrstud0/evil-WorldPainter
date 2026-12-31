package org.pepsoft.worldpainter.syncplugin;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.event.HandlerList;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Level;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * A small web server to which WorldPainter connects.
 *
 * <p>Every request, except the one for a challenge, has to be signed with the secret key. The signature covers a
 * challenge which can be used only once and the hash of the contents. This way the key is never transmitted, and requests
 * cannot be forged, altered or repeated by others.
 */
final class SyncServer {
    SyncServer(SyncPlugin plugin, WorldSwapper swapper, String key) throws IOException {
        this.plugin = plugin;
        this.swapper = swapper;
        merger = new WorldMerger(plugin, swapper);
        plugin.getServer().getPluginManager().registerEvents(merger, plugin);
        chunkReader = new ChunkReader(plugin);
        this.key = new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        maxUploadSize = plugin.getConfig().getLong("max-upload-mb") * 1024 * 1024;
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null) {
            // By default connections on which nothing arrives are kept forever. In seconds
            System.setProperty("sun.net.httpserver.maxReqTime", "3600");
        }
        server = HttpServer.create(new InetSocketAddress(plugin.getConfig().getString("bind-address", "0.0.0.0"), plugin.getConfig().getInt("port")), 10);
        // Limited, so that strangers can't use up the resources of the Minecraft server
        executor = new ThreadPoolExecutor(8, 8, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32), task -> {
            final Thread thread = new Thread(task, "WorldPainter Sync");
            thread.setDaemon(true);
            // The game is more important
            thread.setPriority(Thread.MIN_PRIORITY);
            return thread;
        });
        executor.allowCoreThreadTimeOut(true);
        server.setExecutor(executor);
        server.createContext("/wpsync/challenge", exchange -> handle(exchange, "GET", false, this::challenge));
        server.createContext("/wpsync/status", exchange -> handle(exchange, "GET", true, this::status));
        server.createContext(CHANGES_PATH, exchange -> handle(exchange, "GET", true, this::changes));
        server.createContext("/wpsync/cancel", exchange -> handle(exchange, "POST", true, this::cancel));
        server.createContext("/wpsync/world", exchange -> handle(exchange, "POST", true, this::receiveWorld));
        server.createContext("/wpsync/merge", exchange -> handle(exchange, "POST", true, this::receiveChanges));
        server.createContext(CAMERA_PATH, exchange -> handle(exchange, "POST", true, this::camera));
        server.createContext(LIVE_PATH, exchange -> handle(exchange, "GET", true, this::live));
        server.createContext("/wpsync/say", exchange -> handle(exchange, "POST", true, this::say));
        server.createContext(CHUNKS_PATH, exchange -> handle(exchange, "GET", true, this::sendChunks));
        server.createContext(DOWNLOAD_PATH, exchange -> handle(exchange, "GET", true, this::sendWorld));
        server.start();
    }

    void close() {
        server.stop(0);
        executor.shutdownNow();
        HandlerList.unregisterAll(merger);
    }

    private void handle(HttpExchange exchange, String method, boolean signed, Handler handler) {
        try (exchange) {
            final Properties response = new Properties();
            int status = 200;
            try {
                if (! exchange.getRequestMethod().equals(method)) {
                    status = 405;
                } else if (signed && (! isAuthentic(exchange))) {
                    status = 401;
                    response.setProperty("error", "The key is not correct. Type \"wpsync key\" on the server console to see it.");
                } else {
                    handler.handle(exchange, response);
                    if (exchange.getResponseCode() != -1) {
                        // It has sent its own response
                        return;
                    }
                }
            } catch (SyncException e) {
                status = 400;
                response.setProperty("error", e.getMessage());
            } catch (IOException | RuntimeException e) {
                if (exchange.getResponseCode() != -1) {
                    // Too late to report it. The other side will notice that the contents are not complete
                    plugin.getLogger().log(Level.WARNING, "Sending a world to WorldPainter was interrupted (" + e + ")");
                    return;
                }
                status = 500;
                plugin.getLogger().log(Level.WARNING, "Error while processing a request from WorldPainter", e);
                response.setProperty("error", "Error on the server; see the server log for details.");
            }
            final StringWriter writer = new StringWriter();
            response.store(writer, null);
            final byte[] bytes = writer.toString().getBytes(StandardCharsets.ISO_8859_1);
            exchange.getResponseHeaders().set("Content-Type", "text/plain");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        } catch (IOException e) {
            // The other side has disconnected
            plugin.getLogger().fine("Connection lost: " + e);
        }
    }

    private boolean isAuthentic(HttpExchange exchange) {
        final String challenge = exchange.getRequestHeaders().getFirst("X-Sync-Challenge"), signature = exchange.getRequestHeaders().getFirst("X-Sync-Signature");
        if ((challenge == null) || (signature == null)) {
            return false;
        }
        final Long expires = challenges.remove(challenge);
        if ((expires == null) || (expires < System.nanoTime())) {
            return false;
        }
        final String hash = exchange.getRequestHeaders().getFirst("X-Sync-Hash");
        final String text = String.join("\n", exchange.getRequestMethod(), exchange.getRequestURI().toString(), challenge, (hash != null) ? hash : "");
        try {
            final Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return MessageDigest.isEqual(HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8))).getBytes(StandardCharsets.UTF_8), signature.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new RuntimeException(e);
        }
    }

    private void challenge(HttpExchange exchange, Properties response) throws SyncException {
        final long now = System.nanoTime();
        challenges.values().removeIf(expires -> expires < now);
        if (challenges.size() >= MAX_CHALLENGES) {
            throw new SyncException("The server is busy; try again in a minute.");
        }
        final byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        final String challenge = HexFormat.of().formatHex(bytes);
        challenges.put(challenge, now + TimeUnit.MINUTES.toNanos(1));
        response.setProperty("challenge", challenge);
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

    private static String getName(HttpExchange exchange, String pathPrefix) {
        final String path = exchange.getRequestURI().getPath();
        return path.startsWith(pathPrefix) ? path.substring(pathPrefix.length()) : "";
    }

    private static Map<String, String> getQuery(HttpExchange exchange) {
        final Map<String, String> result = new HashMap<>();
        final String query = exchange.getRequestURI().getRawQuery();
        if (query != null) {
            for (String parameter: query.split("&")) {
                final int p = parameter.indexOf('=');
                if (p != -1) {
                    // Only now, because a value may contain the same characters. A plus is not a space here
                    result.put(parameter.substring(0, p), URLDecoder.decode(parameter.substring(p + 1).replace("+", "%2B"), StandardCharsets.UTF_8));
                }
            }
        }
        return result;
    }

    private static String getClient(Map<String, String> query) throws SyncException {
        final String client = query.getOrDefault("client", "");
        if (client.length() > 100) {
            throw new SyncException("Invalid client");
        }
        return client;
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
        final String name = getName(exchange, DOWNLOAD_PATH), rawQuery = exchange.getRequestURI().getQuery();
        final Map<String, String> query = getQuery(exchange);
        final Area area = query.containsKey("area") ? Area.parse(query.get("area")) : null;
        final Set<String> regions = ((rawQuery != null) && query.isEmpty()) ? Arrays.stream(rawQuery.split(";")).map(region -> "r." + region + ".mca").collect(Collectors.toSet()) : null;
        final boolean headersOnly = query.containsKey("headers");
        final Map<Long, BitSet> chunks = query.containsKey("chunks") ? parseChunks(query.get("chunks")) : null;
        final World world = Bukkit.getWorld(name);
        if (world == null) {
            throw new SyncException("There is no world named " + name + " loaded on the server.");
        }
        swapper.beginReading();
        final Path copy = plugin.getDataFolder().toPath().resolve("download-" + UUID.randomUUID() + ".tmp"), selection = copy.resolveSibling(copy.getFileName() + ".part");
        try {
            final Properties info = new Properties();
            // Everything that was changed recently is still only in memory
            Bukkit.getScheduler().callSyncMethod(plugin, () -> {
                if (query.containsKey("track")) {
                    plugin.getTracker().track(world);
                }
                info.setProperty("time", Long.toString(System.currentTimeMillis()));
                if (chunks == null) {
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

            final Path regionFolder = world.getWorldPath().resolve("region");
            final List<Path> files;
            try (Stream<Path> stream = Files.list(regionFolder)) {
                files = stream.filter(file -> WorldSwapper.ENTRY_NAME.matcher("region/" + file.getFileName()).matches())
                        .filter(file -> (regions == null) || regions.contains(file.getFileName().toString()))
                        .filter(file -> (area == null) || isInArea(file, area))
                        .filter(file -> (chunks == null) || isIncluded(file, chunks))
                        .filter(file -> (! headersOnly) || file.getFileName().toString().startsWith("r")).sorted().toList();
            }
            long total = 0;
            for (Path file: files) {
                total += headersOnly ? RegionFiles.HEADER_SIZE : (long) (Files.size(file) * getFraction(file, area, chunks));
            }
            if ((total == 0) && (regions == null) && (chunks == null)) {
                throw new SyncException((area != null) ? "There is nothing in that area on the server." : ("The world " + name + " is empty."));
            }

            if (chunks == null) {
                plugin.getLogger().info("Sending " + name + " to WorldPainter");
            }
            exchange.getResponseHeaders().set("Content-Type", "application/zip");
            exchange.getResponseHeaders().set("X-Sync-Size", Long.toString(total));
            exchange.sendResponseHeaders(200, 0);
            final Mac mac = startSignature(exchange);
            try (ZipOutputStream out = new ZipOutputStream(exchange.getResponseBody())) {
                // Most of the data is already compressed
                out.setLevel(Deflater.BEST_SPEED);
                sendProperties(out, info, mac);
                for (Path file: files) {
                    if (headersOnly) {
                        final byte[] header = RegionFiles.getHeader(file);
                        if (header != null) {
                            sendEntry(out, "header/" + file.getFileName(), new ByteArrayInputStream(header), mac);
                        }
                        continue;
                    } else if (! copyUnchanged(file, copy)) {
                        continue;
                    }
                    final boolean whole = getFraction(file, area, chunks) == 1.0;
                    if (! whole) {
                        final int[] region = RegionFiles.getCoordinates(file.getFileName().toString());
                        if (! RegionFiles.combine(List.of(copy), (x, z) -> (((area == null) || area.contains((region[0] << 5) | x, (region[1] << 5) | z))
                                && ((chunks == null) || chunks.get(getRegionKey(region[0], region[1])).get(x | (z << 5)))) ? 0 : -1, selection)) {
                            continue;
                        }
                    }
                    try (InputStream in = Files.newInputStream(whole ? copy : selection)) {
                        sendEntry(out, "region/" + file.getFileName(), in, mac);
                    }
                }
                sendSignature(out, mac);
            }
        } catch (GeneralSecurityException | ExecutionException | TimeoutException e) {
            throw new IOException("Error while sending " + name, e);
        } catch (InterruptedException e) {
            throw new InterruptedIOException("The plugin is being disabled");
        } finally {
            swapper.endReading();
            Files.deleteIfExists(copy);
            Files.deleteIfExists(selection);
        }
    }

    /**
     * Send some chunks, as they are at this moment, followed by a signature of all of them. This is much less work for the
     * server than {@link #sendWorld}, for which it has to save the world first.
     */
    private void sendChunks(HttpExchange exchange, Properties response) throws IOException, SyncException {
        final String name = getName(exchange, CHUNKS_PATH);
        final List<int[]> chunks = new ArrayList<>();
        try {
            for (String coords: getQuery(exchange).getOrDefault("list", "").split("_")) {
                final int p = coords.indexOf('.');
                final int x = Integer.parseInt(coords.substring(0, p)), z = Integer.parseInt(coords.substring(p + 1));
                if (Math.max(Math.abs((long) x), Math.abs((long) z)) > 1875000) {
                    throw new SyncException("Invalid chunk");
                }
                chunks.add(new int[] {x, z});
            }
        } catch (IndexOutOfBoundsException | NumberFormatException e) {
            throw new SyncException("Invalid chunk");
        }
        if (chunks.size() > MAX_CHUNKS) {
            throw new SyncException("Too many chunks");
        }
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
     * Start the signature of a file that is sent, which is only valid for the current request.
     */
    private Mac startSignature(HttpExchange exchange) throws GeneralSecurityException {
        final Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(key);
        mac.update(("world\n" + exchange.getRequestHeaders().getFirst("X-Sync-Challenge") + "\n").getBytes(StandardCharsets.UTF_8));
        return mac;
    }

    private static void sendProperties(ZipOutputStream out, Properties info, Mac mac) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        info.store(bytes, null);
        sendEntry(out, "sync.properties", new ByteArrayInputStream(bytes.toByteArray()), mac);
    }

    private static void sendSignature(ZipOutputStream out, Mac mac) throws IOException {
        out.putNextEntry(new ZipEntry("signature"));
        out.write(HexFormat.of().formatHex(mac.doFinal()).getBytes(StandardCharsets.US_ASCII));
        out.closeEntry();
    }

    private static boolean isInArea(Path file, Area area) {
        final String name = file.getFileName().toString();
        final int[] coordinates = RegionFiles.getCoordinates(name);
        return name.startsWith("c") ? area.contains(coordinates[0], coordinates[1]) : area.intersectsRegion(coordinates[0], coordinates[1]);
    }

    /**
     * Parse a list of chunks: per region the coordinates, and a hexadecimal number per eight chunks, or nothing if it is
     * about all of them.
     */
    private static Map<Long, BitSet> parseChunks(String list) throws SyncException {
        final Map<Long, BitSet> result = new HashMap<>();
        try {
            for (String region: list.split("_")) {
                final String[] parts = region.split("\\.");
                final BitSet chunks;
                if (parts.length == 2) {
                    chunks = new BitSet(1024);
                    chunks.set(0, 1024);
                } else {
                    final byte[] bytes = HexFormat.of().parseHex(parts[2]);
                    if (bytes.length > 128) {
                        throw new SyncException("Invalid chunk");
                    }
                    chunks = BitSet.valueOf(bytes);
                }
                result.put(getRegionKey(Integer.parseInt(parts[0]), Integer.parseInt(parts[1])), chunks);
            }
        } catch (IndexOutOfBoundsException | IllegalArgumentException e) {
            throw new SyncException("Invalid chunk");
        }
        return result;
    }

    private static long getRegionKey(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    /**
     * Whether a region file contains any of a number of chunks, or a chunk that has its own file is one of them.
     */
    private static boolean isIncluded(Path file, Map<Long, BitSet> chunks) {
        final String name = file.getFileName().toString();
        final int[] coordinates = RegionFiles.getCoordinates(name);
        if (name.startsWith("c")) {
            final BitSet region = chunks.get(getRegionKey(coordinates[0] >> 5, coordinates[1] >> 5));
            return (region != null) && region.get((coordinates[0] & 31) | ((coordinates[1] & 31) << 5));
        }
        return chunks.containsKey(getRegionKey(coordinates[0], coordinates[1]));
    }

    /**
     * Get how much of a region file is in an area, and in a list of chunks.
     */
    private static double getFraction(Path file, Area area, Map<Long, BitSet> chunks) {
        final String name = file.getFileName().toString();
        if (((area == null) && (chunks == null)) || name.startsWith("c")) {
            return 1.0;
        }
        final int[] region = RegionFiles.getCoordinates(name);
        final double part = (chunks != null) ? (chunks.get(getRegionKey(region[0], region[1])).cardinality() / 1024.0) : 1.0;
        if (area == null) {
            return part;
        }
        final int width = Math.min(area.x2(), (region[0] << 5) | 31) - Math.max(area.x1(), region[0] << 5) + 1;
        final int depth = Math.min(area.z2(), (region[1] << 5) | 31) - Math.max(area.z1(), region[1] << 5) + 1;
        return Math.min(width * depth / 1024.0, part);
    }

    private static void sendEntry(ZipOutputStream out, String name, InputStream in, Mac mac) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        mac.update((name + "\n").getBytes(StandardCharsets.UTF_8));
        final byte[] buffer = new byte[65536];
        long size = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            mac.update(buffer, 0, read);
            out.write(buffer, 0, read);
            size += read;
        }
        mac.update(("\n" + size + "\n").getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
    }

    /**
     * Copy a file of a world that is in use, making sure that the server did not write to it in the meantime.
     *
     * @return Whether the file existed.
     */
    static boolean copyUnchanged(Path file, Path copy) throws IOException, InterruptedException {
        for (int attempt = 0; attempt < 50; attempt++) {
            try {
                final FileTime time = Files.getLastModifiedTime(file);
                final long size = Files.size(file);
                Files.copy(file, copy, StandardCopyOption.REPLACE_EXISTING);
                if (Files.getLastModifiedTime(file).equals(time) && (Files.size(file) == size) && (Files.size(copy) == size)) {
                    return true;
                }
            } catch (NoSuchFileException e) {
                return false;
            }
            Thread.sleep(100);
        }
        throw new IOException("The server keeps changing " + file);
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
        final String hash = Objects.requireNonNullElse(exchange.getRequestHeaders().getFirst("X-Sync-Hash"), "");
        if (! plugin.getWorlds().contains(name)) {
            throw new SyncException("The server does not allow this world to be changed. Add it to the list in plugins/WorldPainterSync/config.yml.");
        }
        final long size = Long.parseLong(Objects.requireNonNullElse(exchange.getRequestHeaders().getFirst("Content-Length"), "-1"));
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
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = exchange.getRequestBody(); OutputStream out = Files.newOutputStream(file)) {
                final byte[] buffer = new byte[65536];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    swapper.reportActivity(id);
                    digest.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                }
            }
            if (! HexFormat.of().formatHex(digest.digest()).equals(hash)) {
                throw new SyncException("The map was damaged during the upload. Please try again.");
            }
            receiver.receive(id, name, file);
        } catch (SyncException e) {
            swapper.fail(id, e.getMessage());
            throw e;
        } catch (GeneralSecurityException | IOException | RuntimeException e) {
            swapper.fail(id, "The upload failed.");
            throw new IOException("Error while receiving a map", e);
        }
        response.setProperty("id", id);
    }

    private final SyncPlugin plugin;
    private final WorldSwapper swapper;
    private final WorldMerger merger;
    private final ChunkReader chunkReader;
    private final SecretKeySpec key;
    private final long maxUploadSize;
    private final HttpServer server;
    private final ThreadPoolExecutor executor;
    /** The outstanding challenges and when they expire. */
    private final Map<String, Long> challenges = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    private static final String WORLD_PATH = "/wpsync/world/", MERGE_PATH = "/wpsync/merge/", DOWNLOAD_PATH = "/wpsync/download/", CHANGES_PATH = "/wpsync/changes/", CHUNKS_PATH = "/wpsync/chunks/", CAMERA_PATH = "/wpsync/camera/", LIVE_PATH = "/wpsync/live/";
    private static final int MAX_CHALLENGES = 1000, MAX_CHUNKS = 512;

    @FunctionalInterface
    private interface Starter {
        String start(String worldName) throws SyncException;
    }

    @FunctionalInterface
    private interface Receiver {
        void receive(String id, String worldName, Path file) throws IOException, SyncException;
    }

    @FunctionalInterface
    private interface Handler {
        void handle(HttpExchange exchange, Properties response) throws IOException, SyncException;
    }
}
