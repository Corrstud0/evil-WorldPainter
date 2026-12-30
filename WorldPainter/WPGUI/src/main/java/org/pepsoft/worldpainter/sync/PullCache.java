package org.pepsoft.worldpainter.sync;

import org.pepsoft.util.AttributeKey;
import org.pepsoft.worldpainter.Configuration;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.WorldIO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.*;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.List;
import java.util.stream.Stream;

import static org.pepsoft.worldpainter.Dimension.Anchor.NORMAL_DETAIL;

/**
 * Remembers the worlds that were pulled from a server the most recently, as they were before the user changed anything, and
 * for each chunk where it was in its region file and when the server had saved it. That makes it possible to tell exactly
 * which chunks may have changed since, so that only those have to be received and processed the next time.
 *
 * <p>Nothing depends on this: if anything is wrong with it the whole world is received again.
 */
final class PullCache {
    private PullCache(World2 world, Map<Point, long[]> chunks, String warnings) {
        this.world = world;
        this.chunks = chunks;
        this.warnings = warnings;
    }

    /**
     * Get what was remembered when a world was last pulled.
     *
     * @param server The address of the server.
     * @param area   The part of the world that is being pulled, or {@code null} for all of it.
     * @return What was remembered, or {@code null} if there is nothing that can be used.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    static PullCache load(String server, String serverWorld, MapArea area) {
        final Path file = getFile(server, serverWorld, area);
        if (! Files.isRegularFile(file)) {
            return null;
        }
        try {
            // The format of worlds does not notice all damage by itself
            final byte[] hash;
            final MessageDigest digest = createDigest();
            try (InputStream in = Files.newInputStream(file)) {
                hash = in.readNBytes(digest.getDigestLength());
                in.transferTo(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
            }
            if (! MessageDigest.isEqual(hash, digest.digest())) {
                throw new IOException("The file is damaged");
            }
            final WorldIO worldIO = new WorldIO();
            final InputStream in = Files.newInputStream(file);
            in.skipNBytes(hash.length);
            worldIO.load(in);
            final World2 world = worldIO.getWorld();
            final HashMap<String, Object> info = world.getAttribute(ATTRIBUTE_INFO).orElse(null);
            // Another version may recognise other things in the same map
            if ((info != null) && (info.get("version") instanceof String) && COMPATIBLE_VERSIONS.contains((String) info.get("version")) && getKey(server, serverWorld, area).equals(info.get("key"))
                    && (ExistingMap.get(world) != null) && (world.getDimension(NORMAL_DETAIL) != null)) {
                world.setAttribute(ATTRIBUTE_INFO, null);
                return new PullCache(world, (Map<Point, long[]>) info.get("chunks"), (String) info.get("warnings"));
            }
            logger.info("Not using what was remembered of {}, because it is from another version", serverWorld);
        } catch (Exception | StackOverflowError | OutOfMemoryError e) {
            logger.warn("Could not read what was remembered of {}; receiving all of it", serverWorld, e);
        }
        return null;
    }

    /**
     * Remember a world that has just been pulled. If that is not possible it is not a problem.
     *
     * @param world    The world, which may not have been changed yet.
     * @param chunks   What the server reported about the chunks; see {@link #parseHeader(byte[], Point, MapArea)}.
     * @param warnings The problems that were found in the world, or {@code null} if there were none.
     */
    static void save(String server, String serverWorld, MapArea area, World2 world, Map<Point, long[]> chunks, String warnings) {
        final Path file = getFile(server, serverWorld, area);
        Path newFile = null;
        try {
            Files.createDirectories(file.getParent());
            if (Files.getFileStore(file.getParent()).getUsableSpace() < MIN_FREE_SPACE) {
                logger.info("Not remembering {}, because there is not much free disk space", serverWorld);
                Files.deleteIfExists(file);
                return;
            }
            final HashMap<String, Object> info = new HashMap<>();
            info.put("version", VERSION);
            info.put("key", getKey(server, serverWorld, area));
            info.put("chunks", new HashMap<>(chunks));
            info.put("warnings", warnings);
            newFile = Files.createTempFile(file.getParent(), "new", ".tmp");
            world.setAttribute(ATTRIBUTE_INFO, info);
            final MessageDigest digest = createDigest();
            try {
                final OutputStream out = Files.newOutputStream(newFile);
                out.write(new byte[digest.getDigestLength()]);
                new WorldIO(world).save(new BufferedOutputStream(new DigestOutputStream(out, digest), 65536));
            } finally {
                world.setAttribute(ATTRIBUTE_INFO, null);
            }
            try (FileChannel channel = FileChannel.open(newFile, StandardOpenOption.WRITE)) {
                channel.write(ByteBuffer.wrap(digest.digest()), 0);
            }
            Files.move(newFile, file, StandardCopyOption.REPLACE_EXISTING);
            cleanUp(file);
        } catch (IOException | RuntimeException | StackOverflowError | OutOfMemoryError e) {
            logger.warn("Could not remember {}", serverWorld, e);
            try {
                if (newFile != null) {
                    Files.deleteIfExists(newFile);
                }
            } catch (IOException e2) {
                logger.warn("Could not delete {}", newFile, e2);
            }
        }
    }

    /**
     * Record that what is remembered of a world is still correct.
     */
    static void touch(String server, String serverWorld, MapArea area) {
        try {
            Files.setLastModifiedTime(getFile(server, serverWorld, area), FileTime.fromMillis(System.currentTimeMillis()));
        } catch (IOException e) {
            logger.warn("Could not update what was remembered of {}", serverWorld, e);
        }
    }

    /**
     * Read the header of a region file.
     *
     * @param area The part of the world to look at, or {@code null} for all of it.
     * @return For each chunk where it is and when it was saved, or 0 if it does not exist or is not in the area.
     */
    static long[] parseHeader(byte[] header, Point region, MapArea area) {
        final ByteBuffer buffer = ByteBuffer.wrap(header);
        final long[] chunks = new long[1024];
        for (int i = 0; i < 1024; i++) {
            final int location = buffer.getInt(i * 4);
            if ((location != 0) && ((area == null) || area.contains((region.x << 5) | (i & 31), (region.y << 5) | (i >> 5)))) {
                chunks[i] = ((long) location << 32) | (buffer.getInt(4096 + i * 4) & 0xffffffffL);
            }
        }
        return chunks;
    }

    /**
     * Get the number of bytes that a chunk takes up in its region file.
     */
    static long getSize(long chunk) {
        return ((chunk >>> 32) & 0xff) * 4096;
    }

    /**
     * Find the tiles for which something may be different now. That includes tiles near a chunk that has changed, because
     * things may stand on more than one tile.
     */
    Set<Point> getChangedTiles(Map<Point, long[]> newChunks) {
        final Set<Point> regions = new HashSet<>(chunks.keySet()), tiles = new HashSet<>();
        regions.addAll(newChunks.keySet());
        final long[] none = new long[1024];
        for (Point region: regions) {
            final long[] before = chunks.getOrDefault(region, none), after = newChunks.getOrDefault(region, none);
            for (int i = 0; i < 1024; i++) {
                if (before[i] != after[i]) {
                    final int x = (region.x << 5) | (i & 31), z = (region.y << 5) | (i >> 5);
                    for (int tileX = (x - ExistingMap.SCAN_MARGIN) >> 3; tileX <= (x + ExistingMap.SCAN_MARGIN) >> 3; tileX++) {
                        for (int tileY = (z - ExistingMap.SCAN_MARGIN) >> 3; tileY <= (z + ExistingMap.SCAN_MARGIN) >> 3; tileY++) {
                            tiles.add(new Point(tileX, tileY));
                        }
                    }
                }
            }
        }
        return tiles;
    }

    /**
     * Get which chunks are needed to process a number of tiles, per region.
     */
    static Map<Point, BitSet> getNeededChunks(Set<Point> tiles, Map<Point, long[]> chunks) {
        final Map<Point, BitSet> needed = new HashMap<>();
        for (Point tile: tiles) {
            for (int x = (tile.x << 3) - ExistingMap.SCAN_MARGIN; x < (tile.x << 3) + 8 + ExistingMap.SCAN_MARGIN; x++) {
                for (int z = (tile.y << 3) - ExistingMap.SCAN_MARGIN; z < (tile.y << 3) + 8 + ExistingMap.SCAN_MARGIN; z++) {
                    final Point region = new Point(x >> 5, z >> 5);
                    final long[] present = chunks.get(region);
                    final int index = (x & 31) | ((z & 31) << 5);
                    if ((present != null) && (present[index] != 0)) {
                        needed.computeIfAbsent(region, key -> new BitSet(1024)).set(index);
                    }
                }
            }
        }
        return needed;
    }

    /**
     * Get all chunks, per region.
     */
    static Map<Point, BitSet> getAllChunks(Map<Point, long[]> chunks) {
        final Map<Point, BitSet> result = new HashMap<>();
        chunks.forEach((region, present) -> {
            final BitSet set = new BitSet(1024);
            for (int i = 0; i < 1024; i++) {
                set.set(i, present[i] != 0);
            }
            if (! set.isEmpty()) {
                result.put(region, set);
            }
        });
        return result;
    }

    Dimension getDimension() {
        return world.getDimension(NORMAL_DETAIL);
    }

    ExistingMap getExistingMap() {
        return ExistingMap.get(world);
    }

    /**
     * Only keep the worlds that were pulled the most recently.
     */
    private static void cleanUp(Path current) throws IOException {
        final List<Path> files;
        try (Stream<Path> stream = Files.list(current.getParent())) {
            files = new ArrayList<>(stream.filter(Files::isRegularFile).toList());
        }
        final Map<Path, FileTime> times = new HashMap<>();
        for (Path file: files) {
            times.put(file, Files.getLastModifiedTime(file));
        }
        files.sort(Comparator.<Path, FileTime>comparing(times::get).reversed());
        int count = 1;
        long size = Files.size(current);
        for (Path file: files) {
            if (file.equals(current)) {
                continue;
            } else if (file.getFileName().toString().endsWith(".tmp")) {
                // From when the program was closed halfway, unless another copy of it is busy right now
                if (times.get(file).toMillis() < System.currentTimeMillis() - 3_600_000L) {
                    Files.deleteIfExists(file);
                }
            } else if (file.getFileName().toString().endsWith(EXTENSION)) {
                size += Files.size(file);
                if ((++count > MAX_COUNT) || (size > MAX_SIZE)) {
                    Files.deleteIfExists(file);
                }
            }
        }
    }

    private static Path getFile(String server, String serverWorld, MapArea area) {
        final byte[] hash = createDigest().digest(getKey(server, serverWorld, area).getBytes(StandardCharsets.UTF_8));
        return Configuration.getConfigDir().toPath().resolve(FOLDER).resolve(HexFormat.of().formatHex(hash, 0, 16) + EXTENSION);
    }

    private static MessageDigest createDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException(e);
        }
    }

    private static String getKey(String server, String serverWorld, MapArea area) {
        return server.toLowerCase(Locale.ROOT) + "\n" + serverWorld + "\n" + ((area != null) ? area : "");
    }

    private final World2 world;
    private final Map<Point, long[]> chunks;
    final String warnings;

    private static final String FOLDER = "pulled", EXTENSION = ".pulled";
    /**
     * Change this if the result of pulling the same map changes, or the way in which it is stored, to have everything
     * received again. It is not the current release on purpose, because that would happen after every update then.
     */
    private static final String VERSION = "1/2.27.2-SNAPSHOT/1.3.0";
    /** The versions of which the result is the same as that of the current one. */
    private static final Set<String> COMPATIBLE_VERSIONS = Set.of(VERSION, "1/2.27.2-SNAPSHOT/1.3.1");
    private static final int MAX_COUNT = 5;
    private static final long MAX_SIZE = 4L << 30, MIN_FREE_SPACE = 2L << 30;
    /** Classes from the JDK only. It is never present in the world of the user. */
    private static final AttributeKey<HashMap<String, Object>> ATTRIBUTE_INFO = new AttributeKey<>("org.pepsoft.worldpainter.sync.pullCache");
    private static final Logger logger = LoggerFactory.getLogger(PullCache.class);
}
