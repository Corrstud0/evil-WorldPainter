package org.pepsoft.worldpainter.syncplugin;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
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
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * A small web server to which WorldPainter connects. This is the part which does not depend on the type of Minecraft server,
 * and is also used by the version of the plugin for Calcite.
 *
 * <p>Every request, except the one for a challenge, has to be signed with the secret key. The signature covers a
 * challenge which can be used only once and the hash of the contents. This way the key is never transmitted, and requests
 * cannot be forged, altered or repeated by others.
 */
abstract class WebServer {
    WebServer(String bindAddress, int port, String key, Logger logger) throws IOException {
        this.logger = logger;
        this.key = new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null) {
            // By default connections on which nothing arrives are kept forever. In seconds
            System.setProperty("sun.net.httpserver.maxReqTime", "3600");
        }
        server = HttpServer.create(new InetSocketAddress(bindAddress, port), 10);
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
        on("/wpsync/challenge", "GET", false, this::challenge);
    }

    /**
     * Start answering, after everything has been prepared for it.
     */
    final void start() {
        server.start();
    }

    void close() {
        server.stop(0);
        executor.shutdownNow();
    }

    /**
     * Answer requests for a path.
     *
     * @param signed Whether they have to be signed with the key.
     */
    final void on(String path, String method, boolean signed, Handler handler) {
        server.createContext(path, exchange -> handle(exchange, method, signed, handler));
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
                    logger.log(Level.WARNING, "Sending a world to WorldPainter was interrupted (" + e + ")");
                    return;
                }
                status = 500;
                logger.log(Level.WARNING, "Error while processing a request from WorldPainter", e);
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
            logger.fine("Connection lost: " + e);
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

    final void challenge(HttpExchange exchange, Properties response) throws SyncException {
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

    static String getName(HttpExchange exchange, String pathPrefix) {
        final String path = exchange.getRequestURI().getPath();
        return path.startsWith(pathPrefix) ? path.substring(pathPrefix.length()) : "";
    }

    static Map<String, String> getQuery(HttpExchange exchange) {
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

    static String getClient(Map<String, String> query) throws SyncException {
        final String client = query.getOrDefault("client", "");
        if (client.length() > 100) {
            throw new SyncException("Invalid client");
        }
        return client;
    }

    /**
     * Send the map of a world, followed by a signature of all of it.
     *
     * @param request      What to send.
     * @param info         Describes the world.
     * @param regionFolder The folder with the region files.
     * @param copy         A file that does not exist yet, for temporary use.
     */
    final void sendMap(HttpExchange exchange, String name, MapRequest request, Properties info, Path regionFolder, Path copy) throws IOException, SyncException, InterruptedException {
        final Area area = request.area;
        final Map<Long, BitSet> chunks = request.chunks;
        final Path selection = copy.resolveSibling(copy.getFileName() + ".part");
        try {
            final List<Path> files;
            try (Stream<Path> stream = Files.list(regionFolder)) {
                files = stream.filter(file -> FILE_NAME.matcher(file.getFileName().toString()).matches())
                        .filter(file -> (request.regions == null) || request.regions.contains(file.getFileName().toString()))
                        .filter(file -> (area == null) || isInArea(file, area))
                        .filter(file -> (chunks == null) || isIncluded(file, chunks))
                        .filter(file -> (! request.headersOnly) || file.getFileName().toString().startsWith("r")).sorted().toList();
            }
            long total = 0;
            for (Path file: files) {
                total += request.headersOnly ? RegionFiles.HEADER_SIZE : (long) (Files.size(file) * getFraction(file, area, chunks));
            }
            if ((total == 0) && (request.regions == null) && (chunks == null)) {
                throw new SyncException((area != null) ? "There is nothing in that area on the server." : ("The world " + name + " is empty."));
            }

            if (chunks == null) {
                logger.info("Sending " + name + " to WorldPainter");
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
                    if (request.headersOnly) {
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
        } catch (GeneralSecurityException e) {
            throw new IOException("Error while sending " + name, e);
        } finally {
            Files.deleteIfExists(copy);
            Files.deleteIfExists(selection);
        }
    }

    /**
     * Start the signature of a file that is sent, which is only valid for the current request.
     */
    final Mac startSignature(HttpExchange exchange) throws GeneralSecurityException {
        final Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(key);
        mac.update(("world\n" + exchange.getRequestHeaders().getFirst("X-Sync-Challenge") + "\n").getBytes(StandardCharsets.UTF_8));
        return mac;
    }

    static void sendProperties(ZipOutputStream out, Properties info, Mac mac) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        info.store(bytes, null);
        sendEntry(out, "sync.properties", new ByteArrayInputStream(bytes.toByteArray()), mac);
    }

    static void sendSignature(ZipOutputStream out, Mac mac) throws IOException {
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

    static void sendEntry(ZipOutputStream out, String name, InputStream in, Mac mac) throws IOException {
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

    final Logger logger;
    /**
     * Get the coordinates of the chunks that WorldPainter asks for.
     */
    static List<int[]> getChunks(HttpExchange exchange) throws SyncException {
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
        return chunks;
    }

    static long getUploadSize(HttpExchange exchange) {
        return Long.parseLong(Objects.requireNonNullElse(exchange.getRequestHeaders().getFirst("Content-Length"), "-1"));
    }

    /**
     * Store what WorldPainter sends, and check that it is what it should be.
     *
     * @param activity Is invoked every time something has arrived, and may refuse to go on.
     */
    static void receiveFile(HttpExchange exchange, Path file, Activity activity) throws IOException, SyncException {
        final String hash = Objects.requireNonNullElse(exchange.getRequestHeaders().getFirst("X-Sync-Hash"), "");
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
        try (InputStream in = exchange.getRequestBody(); OutputStream out = Files.newOutputStream(file)) {
            final byte[] buffer = new byte[65536];
            int read;
            while ((read = in.read(buffer)) != -1) {
                activity.report();
                digest.update(buffer, 0, read);
                out.write(buffer, 0, read);
            }
        }
        if (! HexFormat.of().formatHex(digest.digest()).equals(hash)) {
            throw new SyncException("The map was damaged during the upload. Please try again.");
        }
    }

    private final SecretKeySpec key;
    private final HttpServer server;
    private final ThreadPoolExecutor executor;
    /** The outstanding challenges and when they expire. */
    private final Map<String, Long> challenges = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    private static final int MAX_CHALLENGES = 1000;
    private static final Pattern FILE_NAME = Pattern.compile("[rc]\\.-?\\d{1,7}\\.-?\\d{1,7}\\.mc[ac]");

    /**
     * Which part of a map to send.
     *
     * @param area        The area, or {@code null} for everything.
     * @param regions     The names of the region files, which is what older versions of WorldPainter use, or {@code null}.
     * @param headersOnly Whether to send only the headers of the region files, from which can be told exactly which chunks
     *                    have been saved since an earlier time.
     * @param chunks      The chunks, as they were when the world was last saved, or {@code null}.
     * @param track       Whether to keep track of changes from now on.
     */
    record MapRequest(Area area, Set<String> regions, boolean headersOnly, Map<Long, BitSet> chunks, boolean track) {
        static MapRequest parse(HttpExchange exchange) throws SyncException {
            final String rawQuery = exchange.getRequestURI().getQuery();
            final Map<String, String> query = getQuery(exchange);
            return new MapRequest(query.containsKey("area") ? Area.parse(query.get("area")) : null,
                    ((rawQuery != null) && query.isEmpty()) ? Arrays.stream(rawQuery.split(";")).map(region -> "r." + region + ".mca").collect(Collectors.toSet()) : null,
                    query.containsKey("headers"),
                    query.containsKey("chunks") ? parseChunks(query.get("chunks")) : null,
                    query.containsKey("track"));
        }
    }

    @FunctionalInterface
    interface Handler {
        void handle(HttpExchange exchange, Properties response) throws IOException, SyncException;
    }

    private static final int MAX_CHUNKS = 512;

    @FunctionalInterface
    interface Activity {
        void report() throws SyncException;
    }
}
