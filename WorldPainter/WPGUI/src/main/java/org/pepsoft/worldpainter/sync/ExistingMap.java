package org.pepsoft.worldpainter.sync;

import org.pepsoft.minecraft.Chunk;
import org.pepsoft.minecraft.MC118AnvilChunk;
import org.pepsoft.minecraft.Material;
import org.pepsoft.util.AttributeKey;
import org.pepsoft.util.ProgressReceiver;
import org.pepsoft.util.ProgressReceiver.OperationCancelled;
import org.pepsoft.util.SubProgressReceiver;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.exporting.JavaChunkStore;
import org.pepsoft.worldpainter.layers.*;
import org.pepsoft.worldpainter.selection.SelectionBlock;
import org.pepsoft.worldpainter.selection.SelectionChunk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.*;
import java.io.*;
import java.util.List;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.ToIntFunction;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.groupingBy;
import static java.util.stream.Collectors.toConcurrentMap;
import static java.util.stream.Collectors.toSet;
import static org.pepsoft.worldpainter.Constants.*;
import static org.pepsoft.worldpainter.util.ChunkUtils.skipChunk;

/**
 * What was known about the map on the server when a world was pulled, stored inside that world: the landscape, to be able
 * to tell afterwards which parts have been edited, and what is on and just below the ground, to be able to show it.
 *
 * <p>It is stored as classes from the JDK only, so that the world can still be opened by versions of WorldPainter without
 * this class.
 */
public final class ExistingMap {
    private ExistingMap(HashMap<String, Object> data) {
        this.data = data;
    }

    /**
     * Get what is known about the map from which a world was pulled.
     *
     * @return The existing map, or {@code null} if the world was not pulled from a server.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    public static ExistingMap get(World2 world) {
        final HashMap<String, Object> data = (world != null) ? world.getAttribute(ATTRIBUTE_EXISTING_MAP).orElse(null) : null;
        return ((data != null) && Integer.valueOf(VERSION).equals(data.get("version"))) ? new ExistingMap(data) : null;
    }

    static void remove(World2 world) {
        if (world.getAttribute(ATTRIBUTE_EXISTING_MAP).isPresent()) {
            world.setAttribute(ATTRIBUTE_EXISTING_MAP, null);
        }
    }

    static ExistingMap create(Dimension dimension) {
        final HashMap<String, Object> data = new HashMap<>();
        data.put("version", VERSION);
        data.put("minHeight", dimension.getMinHeight());
        data.put("maxHeight", dimension.getMaxHeight());
        data.put("palette", new ArrayList<String>());
        data.put("landscape", new HashMap<Point, byte[]>());
        data.put("objects", new HashMap<Point, byte[]>());
        data.put("caves", new HashMap<Point, byte[]>());
        data.put("rooms", new HashMap<Point, byte[]>());
        return new ExistingMap(data);
    }

    /**
     * Whether a world still has the same height as the map on the server.
     */
    boolean isCompatible(Dimension dimension) {
        return data.get("minHeight").equals(dimension.getMinHeight()) && data.get("maxHeight").equals(dimension.getMaxHeight());
    }

    /**
     * Record that something has been built in some chunks, possibly deeper than would normally be noticed, so that they
     * can be merged once the user has unlocked them. Or that nothing is left of it.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    void setBuilt(Set<Point> chunks, boolean built) {
        final Map<Point, byte[]> landscapes = (Map<Point, byte[]>) data.get("landscape");
        for (Point coords: chunks) {
            final Landscape landscape = getLandscape(coords.x >> 3, coords.y >> 3);
            if (landscape != null) {
                landscape.built[(coords.x & 7) | ((coords.y & 7) << 3)] = built;
                landscapes.put(new Point(coords.x >> 3, coords.y >> 3), landscape.toBytes());
            }
        }
    }

    /**
     * Record that it is not known what stands on some tiles.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    void forgetObjects(Set<Point> tiles) {
        ((Map<Point, byte[]>) data.get("objects")).keySet().removeAll(tiles);
        ((Set<Point>) data.computeIfAbsent("missingObjects", key -> new HashSet<Point>())).addAll(tiles);
    }

    /** Whether this is still what is stored in a world. */
    boolean isCurrent(World2 world) {
        return world.getAttribute(ATTRIBUTE_EXISTING_MAP).orElse(null) == data;
    }

    void store(World2 world) {
        world.setAttribute(ATTRIBUTE_EXISTING_MAP, data);
    }

    /**
     * Get a new version of this map, in which part of it has been replaced.
     *
     * <p>What stands on the ground is processed in parts, because on a large map it may not all fit in memory at the same
     * time.
     *
     * @param world          The world to which this belongs.
     * @param current        The landscape that is on the server now, or {@code null} if that is not known.
     * @param currentStore   The map that is on the server now, or {@code null} if that is not known.
     * @param syncedChunks   The chunks for which the landscape in the world and on the server are now considered equal.
     * @param skippedColumns The columns, per chunk, to which that does not apply.
     * @param changedColumns The columns, per chunk, in which the ground is different on the server because of something else
     *                       than an edit. Those are taken from there.
     * @param builtChunks    The chunks in which something has been built will be added to this.
     */
    ExistingMap update(World2 world, Dimension current, JavaChunkStore currentStore, Set<Point> syncedChunks, Map<Point, BitSet> skippedColumns, Map<Point, BitSet> changedColumns, Set<Point> builtChunks, ProgressReceiver progressReceiver) throws OperationCancelled {
        return update(world, current, currentStore, syncedChunks, skippedColumns, changedColumns, (current != null) ? current.getTileCoords() : null, builtChunks, progressReceiver);
    }

    /**
     * Get a new version of this map, in which everything that is known about some tiles has been replaced.
     *
     * @param world       The world to which the new version will belong, which already contains the new tiles.
     * @param store       The map that is on the server now. It only has to contain the tiles, and the chunks around them
     *                    up to {@link #SCAN_MARGIN}.
     * @param tiles       The tiles to replace. They will be forgotten if the world does not contain them.
     * @param builtChunks The chunks on those tiles in which something has been built will be added to this.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    ExistingMap refresh(World2 world, JavaChunkStore store, Set<Point> tiles, Set<Point> builtChunks, ProgressReceiver progressReceiver) throws OperationCancelled {
        final HashMap<String, Object> newData = new HashMap<>(data);
        for (String key: new String[] {"landscape", "objects", "caves", "rooms"}) {
            final Map<Point, byte[]> map = new HashMap<>((Map<Point, byte[]>) data.getOrDefault(key, Collections.emptyMap()));
            map.keySet().removeAll(tiles);
            newData.put(key, map);
        }
        for (String key: new String[] {"missingObjects", "missingCaves"}) {
            final Set<Point> set = new HashSet<>((Set<Point>) data.getOrDefault(key, Collections.emptySet()));
            set.removeAll(tiles);
            newData.put(key, set);
        }
        final Set<Point> chunks = new HashSet<>();
        for (Point coords: tiles) {
            for (int i = 0; i < 64; i++) {
                chunks.add(getChunkCoords(coords, i));
            }
        }
        return new ExistingMap(newData).update(world, world.getDimension(Dimension.Anchor.NORMAL_DETAIL), store, chunks, Collections.emptyMap(), Collections.emptyMap(), tiles, builtChunks, progressReceiver);
    }

    /**
     * @param scanTiles The tiles on which to look for what is on and just below the ground.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    private ExistingMap update(World2 world, Dimension current, JavaChunkStore currentStore, Set<Point> syncedChunks, Map<Point, BitSet> skippedColumns, Map<Point, BitSet> changedColumns, Set<Point> scanTiles, Set<Point> builtChunks, ProgressReceiver progressReceiver) throws OperationCancelled {
        final Dimension dimension = world.getDimension(Dimension.Anchor.NORMAL_DETAIL);
        final HashMap<String, Object> newData = new HashMap<>(data);
        newData.put("palette", new ArrayList<>((List<String>) data.get("palette")));
        newData.put("landscape", new HashMap<>((Map<Point, byte[]>) data.get("landscape")));
        newData.put("objects", new HashMap<>((Map<Point, byte[]>) data.get("objects")));
        newData.put("missingObjects", new HashSet<>(getMissingObjects()));
        // This does not exist if it was created by an older version
        newData.put("rooms", new HashMap<>((Map<Point, byte[]>) data.getOrDefault("rooms", Collections.emptyMap())));
        if (hasCaves()) {
            // Otherwise it was created by an older version, and the caves would only be known for part of the map
            newData.put("caves", new HashMap<>((Map<Point, byte[]>) data.get("caves")));
            newData.put("missingCaves", new HashSet<>(getMissingCaves()));
        }
        final ExistingMap result = new ExistingMap(newData);

        // First all of the landscape, because things may stand on more than one tile
        final Set<Point> syncedTiles = new HashSet<>();
        syncedChunks.forEach(coords -> syncedTiles.add(new Point(coords.x >> 3, coords.y >> 3)));
        final Map<Point, byte[]> landscapes = syncedTiles.parallelStream().filter(coords -> dimension.isTilePresent(coords.x, coords.y)).collect(toConcurrentMap(identity(), coords -> {
            final Tile tile = dimension.getTile(coords);
            final Landscape landscape = result.getLandscapeOrEmpty(coords);
            for (int i = 0; i < 64; i++) {
                final Point chunkCoords = getChunkCoords(coords, i);
                if (syncedChunks.contains(chunkCoords) && (! tile.getBitLayerValue(NotPresent.INSTANCE, (i & 7) << 4, (i >> 3) << 4))) {
                    landscape.read(tile, i, skippedColumns.getOrDefault(chunkCoords, new BitSet()));
                }
                final BitSet columns = changedColumns.get(chunkCoords);
                if ((columns != null) && landscape.present[i] && (current != null) && current.isTilePresent(coords.x, coords.y)) {
                    final BitSet otherColumns = new BitSet();
                    otherColumns.set(0, 256);
                    otherColumns.andNot(columns);
                    landscape.read(current.getTile(coords), i, otherColumns);
                }
            }
            return landscape.toBytes();
        }));
        ((Map<Point, byte[]>) newData.get("landscape")).putAll(landscapes);
        if (current == null) {
            return result;
        }

        final Map<Point, Set<Point>> parts = new TreeMap<>(Comparator.<Point>comparingInt(coords -> coords.y).thenComparingInt(coords -> coords.x));
        for (Point coords: scanTiles) {
            if (dimension.isTilePresent(coords.x, coords.y)) {
                parts.computeIfAbsent(new Point(Math.floorDiv(coords.x, SCAN_SIZE), Math.floorDiv(coords.y, SCAN_SIZE)), key -> new HashSet<>()).add(coords);
            }
        }
        int done = 0;
        for (Set<Point> tiles: parts.values()) {
            result.updateObjects(dimension, current, currentStore, tiles, Collections.emptySet(), SCAN_SIZE, builtChunks, new SubProgressReceiver(progressReceiver, (float) done++ / parts.size(), 1.0f / parts.size()));
        }
        return result;
    }

    /**
     * Replace what stands on the ground on some tiles by what is on the server now.
     *
     * @param incompleteTiles The tiles of which part could not be read, so that what is known about them should be kept.
     * @param size            The size in tiles of the square in which the tiles are.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    private void updateObjects(Dimension dimension, Dimension current, JavaChunkStore currentStore, Set<Point> tiles, Set<Point> incompleteTiles, int size, Set<Point> builtChunks, ProgressReceiver progressReceiver) throws OperationCancelled {
        final Set<Point> area = new HashSet<>();
        for (Point coords: tiles) {
            for (int x = (coords.x << 3) - SCAN_MARGIN; x < (coords.x << 3) + 8 + SCAN_MARGIN; x++) {
                for (int y = (coords.y << 3) - SCAN_MARGIN; y < (coords.y << 3) + 8 + SCAN_MARGIN; y++) {
                    area.add(new Point(x, y));
                }
            }
        }
        // Don't even try it if it would obviously be too much, going by the previous part
        final Scan scan = ((size > 1) && (density * area.size() > getScanLimit() * 1.5)) ? null
                : scan(currentStore, current, area, hasCaves() ? tiles : Collections.emptySet(), false, true, size > 1, progressReceiver);
        if (scan != null) {
            density = scan.density;
        }
        if ((scan == null) || ((! scan.complete) && (size > 1))) {
            // Try it with less at a time
            if (scan != null) {
                scan.chunks.clear();
            }
            final int half = size / 2;
            final Map<Point, Set<Point>> parts = tiles.stream().collect(groupingBy(coords -> new Point(Math.floorDiv(coords.x, half), Math.floorDiv(coords.y, half)), toSet()));
            int done = 0;
            for (Set<Point> part: parts.values()) {
                updateObjects(dimension, current, currentStore, part, incompleteTiles, half, builtChunks, new SubProgressReceiver(progressReceiver, (float) done++ / parts.size(), 1.0f / parts.size()));
            }
            return;
        }

        // Number the new materials
        final List<String> palette = (List<String>) data.get("palette");
        final Map<String, Integer> ids = new HashMap<>();
        for (String name: palette) {
            ids.put(name, ids.size());
        }
        final int[] materialIds = new int[scan.materials.size()];
        for (int i = 0; i < materialIds.length; i++) {
            Material material = scan.materials.get(i);
            if (BlockDetails.isPresent(material) && (palette.size() >= MAX_DETAILED_SIZE)) {
                // There are always enough numbers for normal blocks
                material = BlockDetails.remove(material);
            }
            final String name = toString(material);
            materialIds[i] = ids.computeIfAbsent(name, key -> {
                palette.add(key);
                return palette.size() - 1;
            });
        }

        final Map<Point, byte[]> landscapes = tiles.parallelStream().collect(toConcurrentMap(identity(), coords -> {
            final Tile tile = dimension.getTile(coords);
            final Landscape landscape = getLandscapeOrEmpty(coords);
            for (int i = 0; i < 64; i++) {
                final Point chunkCoords = getChunkCoords(coords, i);
                final ChunkObjects chunk = scan.chunks.get(ObjectGroups.getKey(chunkCoords.x, chunkCoords.y));
                if (chunk != null) {
                    // A locked chunk may have been marked because of something that is deeper than was looked at now
                    landscape.built[i] = chunk.built || (landscape.built[i] && tile.getBitLayerValue(ReadOnly.INSTANCE, (i & 7) << 4, (i >> 3) << 4));
                    for (int column = 0; column < 256; column++) {
                        landscape.caves[getIndex(i, column)] = chunk.caves[column];
                    }
                }
            }
            return landscape.toBytes();
        }));
        ((Map<Point, byte[]>) data.get("landscape")).putAll(landscapes);
        for (ChunkObjects chunk: scan.chunks.values()) {
            if (chunk.built && tiles.contains(new Point(chunk.x >> 3, chunk.z >> 3))) {
                builtChunks.add(new Point(chunk.x, chunk.z));
            }
        }

        final Set<Point> completeTiles = new HashSet<>(tiles);
        completeTiles.removeAll(incompleteTiles);
        if (hasCaves()) {
            updateCaves(completeTiles, scan, materialIds);
        }

        final Map<Point, byte[]> rooms = (Map<Point, byte[]>) data.computeIfAbsent("rooms", key -> new HashMap<Point, byte[]>());
        for (Point coords: completeTiles) {
            final byte[] bytes = createRooms(coords, scan, materialIds);
            if (bytes != null) {
                rooms.put(coords, bytes);
            } else {
                rooms.remove(coords);
            }
        }

        final Map<Point, byte[]> objects = (Map<Point, byte[]>) data.get("objects");
        final Set<Point> missingObjects = (Set<Point>) data.get("missingObjects");
        if (! scan.complete) {
            // Better nothing than something that is no longer right
            objects.keySet().removeAll(completeTiles);
            missingObjects.addAll(completeTiles);
            return;
        }
        final Map<Point, Optional<Landscape>> cache = new ConcurrentHashMap<>();
        final Map<Point, byte[]> newObjects = completeTiles.parallelStream().map(coords -> new AbstractMap.SimpleEntry<>(coords, createObjects(coords, scan, materialIds, (x, z) -> {
            final Landscape landscape = cache.computeIfAbsent(new Point(x >> TILE_SIZE_BITS, z >> TILE_SIZE_BITS), key -> Optional.ofNullable(getLandscape(key.x, key.y))).orElse(null);
            final int index = (x & TILE_SIZE_MASK) | ((z & TILE_SIZE_MASK) << TILE_SIZE_BITS);
            return ((landscape != null) && landscape.isPresent(index)) ? landscape.heights[index] : current.getIntHeightAt(x, z);
        }))).filter(entry -> entry.getValue() != null).collect(toConcurrentMap(Map.Entry::getKey, Map.Entry::getValue));
        objects.keySet().removeAll(completeTiles);
        objects.putAll(newObjects);
        missingObjects.removeAll(completeTiles);
    }

    @SuppressWarnings("unchecked") // Guaranteed by the code
    private void updateCaves(Set<Point> tiles, Scan scan, int[] materialIds) {
        final Map<Point, byte[]> caves = (Map<Point, byte[]>) data.get("caves");
        final Set<Point> missingCaves = (Set<Point>) data.get("missingCaves");
        caves.keySet().removeAll(tiles);
        missingCaves.removeAll(tiles);
        final int maxHeight = (int) data.get("maxHeight");
        final Map<Point, byte[]> newCaves = tiles.parallelStream().map(coords -> new AbstractMap.SimpleEntry<>(coords, createCaves(coords, scan, materialIds, maxHeight)))
                .filter(entry -> entry.getValue() != null).collect(toConcurrentMap(Map.Entry::getKey, Map.Entry::getValue));
        // Leave most of the memory for the rest of the program
        final long limit = Runtime.getRuntime().maxMemory() / 16;
        long size = caves.values().stream().mapToLong(bytes -> bytes.length).sum();
        for (Map.Entry<Point, byte[]> entry: newCaves.entrySet()) {
            if (size + entry.getValue().length <= limit) {
                size += entry.getValue().length;
                caves.put(entry.getKey(), entry.getValue());
            } else {
                missingCaves.add(entry.getKey());
            }
        }
    }

    /**
     * Compare part of this map with what is on the server now.
     *
     * @param world        The world to which this belongs.
     * @param current      The landscape that is on the server now.
     * @param currentStore The map that is on the server now.
     * @param tiles        The tiles to compare. They may only be missing from the world if they were not on the server
     *                     before.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    LiveChanges compare(World2 world, Dimension current, JavaChunkStore currentStore, Set<Point> tiles, ProgressReceiver progressReceiver) throws OperationCancelled {
        final HashMap<String, Object> newData = new HashMap<>(data);
        for (String key: new String[] {"landscape", "objects", "caves", "rooms"}) {
            if (data.containsKey(key)) {
                newData.put(key, new HashMap<>((Map<Point, byte[]>) data.get(key)));
            }
        }
        newData.put("palette", new ArrayList<>((List<String>) data.get("palette")));
        newData.put("missingObjects", new HashSet<>(getMissingObjects()));
        newData.put("missingCaves", new HashSet<>(getMissingCaves()));
        final ExistingMap result = new ExistingMap(newData);
        final Set<Point> presentTiles = tiles.stream().filter(coords -> current.isTilePresent(coords.x, coords.y)).collect(toSet());
        final Map<Point, byte[]> landscapes = (Map<Point, byte[]>) newData.get("landscape");
        final Map<Point, TileChanges> tileChanges = new HashMap<>();
        final Set<Point> incompleteTiles = new HashSet<>();
        for (Point coords: presentTiles) {
            final Tile tile = current.getTile(coords);
            final TileChanges changes = new TileChanges(tile, getLandscape(coords.x, coords.y));
            tileChanges.put(coords, changes);
            final Landscape landscape = result.getLandscapeOrEmpty(coords);
            for (int i = 0; i < 64; i++) {
                if (! tile.getBitLayerValue(NotPresent.INSTANCE, (i & 7) << 4, (i >> 3) << 4)) {
                    landscape.read(tile, i, new BitSet());
                } else if (landscape.present[i]) {
                    // The server does not send chunks at the edge of the map that it has not finished generating
                    incompleteTiles.add(coords);
                }
            }
            landscapes.put(coords, landscape.toBytes());
        }
        final Set<Point> builtChunks = new HashSet<>();
        if (! presentTiles.isEmpty()) {
            result.updateObjects(world.getDimension(Dimension.Anchor.NORMAL_DETAIL), current, currentStore, presentTiles, incompleteTiles, SCAN_SIZE, builtChunks, progressReceiver);
        }
        for (Point coords: builtChunks) {
            final TileChanges changes = tileChanges.get(new Point(coords.x >> 3, coords.y >> 3));
            final int chunk = (coords.x & 7) | ((coords.y & 7) << 3);
            if ((changes.previous == null) || (! changes.previous.built[chunk])) {
                changes.newlyBuilt.set(chunk);
            }
        }
        return new LiveChanges(result, tileChanges.values());
    }

    /**
     * Get the tiles of which the caves and overhangs are not known, because there were too many to fit in memory.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    public Set<Point> getMissingCaves() {
        return Collections.unmodifiableSet((Set<Point>) data.getOrDefault("missingCaves", Collections.emptySet()));
    }

    /**
     * Whether the caves and overhangs have been looked for. They have not if the world was pulled by an older version.
     */
    public boolean hasCaves() {
        return data.containsKey("caves");
    }

    /**
     * Get the tiles for which it is not known what stands on them, because there was too much to fit in memory.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    public Set<Point> getMissingObjects() {
        // It is not there if this was created by an older version
        return Collections.unmodifiableSet((Set<Point>) data.getOrDefault("missingObjects", Collections.emptySet()));
    }

    /**
     * Record that some chunks on the server have been replaced by the ones of the world, with everything that was there.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    ExistingMap replace(World2 world, Set<Point> chunks) {
        final ExistingMap result;
        try {
            result = update(world, null, null, chunks, Collections.emptyMap(), Collections.emptyMap(), new HashSet<>(), null);
        } catch (OperationCancelled e) {
            // Not possible without a progress receiver
            throw new InternalError(e);
        }
        final Set<Point> tiles = new HashSet<>();
        for (Point coords: chunks) {
            tiles.add(new Point(coords.x >> 3, coords.y >> 3));
        }
        for (Point coords: tiles) {
            final Landscape landscape = result.getLandscape(coords.x, coords.y);
            if (landscape == null) {
                continue;
            }
            for (int i = 0; i < 64; i++) {
                if (chunks.contains(getChunkCoords(coords, i))) {
                    landscape.built[i] = false;
                    for (int column = 0; column < 256; column++) {
                        landscape.caves[getIndex(i, column)] = ChunkObjects.NONE;
                    }
                }
            }
            ((Map<Point, byte[]>) result.data.get("landscape")).put(coords, landscape.toBytes());
            // The objects are stored per tile, so what remains of the ones around the area will no longer be shown
            ((Map<Point, byte[]>) result.data.get("objects")).remove(coords);
            ((Map<Point, byte[]>) result.data.get("rooms")).remove(coords);
            if (result.hasCaves()) {
                ((Map<Point, byte[]>) result.data.get("caves")).remove(coords);
            }
        }
        return result;
    }

    private static Point getChunkCoords(Point tileCoords, int chunk) {
        return new Point((tileCoords.x << 3) | (chunk & 7), (tileCoords.y << 3) | (chunk >> 3));
    }

    private Landscape getLandscapeOrEmpty(Point tileCoords) {
        final Landscape landscape = getLandscape(tileCoords.x, tileCoords.y);
        return (landscape != null) ? landscape : new Landscape();
    }

    /**
     * Determine what is on and just below the ground in an existing map.
     *
     * @param landscape        The landscape of that map.
     * @param area             The chunks to look at. May not be empty.
     * @param caveTiles        The tiles on which to look for caves and overhangs.
     * @param allDepths        Whether to look for constructions all the way down.
     * @param stopWhenFull     Whether to stop looking when there is too much to fit in memory. Otherwise only what stands
     *                         on the ground will be missing from the rest of the chunks.
     */
    static Scan scan(JavaChunkStore chunkStore, Dimension landscape, Set<Point> area, Set<Point> caveTiles, boolean allDepths, boolean findDetails, boolean stopWhenFull, ProgressReceiver progressReceiver) throws OperationCancelled {
        final Scan scan = new Scan();
        final Map<Material, Integer> ids = new ConcurrentHashMap<>();
        final ToIntFunction<Material> getId = material -> {
            final Integer id = ids.get(material);
            if (id != null) {
                return id;
            }
            synchronized (scan.materials) {
                return ids.computeIfAbsent(material, key -> {
                    scan.materials.add(key);
                    return scan.materials.size() - 1;
                });
            }
        };
        final int minHeight = landscape.getMinHeight(), maxHeight = landscape.getMaxHeight();
        final long limit = getScanLimit();
        final AtomicLong count = new AtomicLong();
        final AtomicInteger done = new AtomicInteger();
        final AtomicBoolean cancelled = new AtomicBoolean();
        // Per chunk instead of per region, because there may be only a few regions, or even one. Region by region, though
        final Point[] sortedArea = area.toArray(new Point[0]);
        Arrays.sort(sortedArea, Comparator.<Point>comparingInt(coords -> coords.y >> 5).thenComparingInt(coords -> coords.x >> 5).thenComparingInt(coords -> coords.y).thenComparingInt(coords -> coords.x));
        try {
            Arrays.stream(sortedArea).parallel().forEach(coords -> {
                if (cancelled.get() || (stopWhenFull && (! scan.complete))) {
                    return;
                }
                try {
                    progressReceiver.setProgress(Math.min((float) done.incrementAndGet() / area.size(), 1.0f));
                } catch (OperationCancelled e) {
                    cancelled.set(true);
                    return;
                }
                final int chunkX = coords.x, chunkZ = coords.y;
                final Tile tile = landscape.getTile(chunkX >> 3, chunkZ >> 3);
                if ((tile == null) || tile.getBitLayerValue(NotPresent.INSTANCE, (chunkX & 7) << 4, (chunkZ & 7) << 4)) {
                    return;
                }
                final Chunk chunk;
                try {
                    chunk = chunkStore.getChunk(chunkX, chunkZ, true);
                } catch (RuntimeException e) {
                    // It has been reported by the importer already
                    logger.error("{} while reading chunk {},{} (message: \"{}\")", e.getClass().getSimpleName(), chunkX, chunkZ, e.getMessage(), e);
                    return;
                }
                if ((chunk == null) || skipChunk(chunk)) {
                    return;
                }
                final short[] ground = new short[256];
                for (int column = 0; column < 256; column++) {
                    final int x = ((chunkX & 7) << 4) | (column & 0xf), y = ((chunkZ & 7) << 4) | (column >> 4);
                    ground[column] = (short) (tile.getBitLayerValue(org.pepsoft.worldpainter.layers.Void.INSTANCE, x, y) ? (minHeight - 1) : tile.getIntHeight(x, y));
                }
                final ChunkObjects objects = ChunkObjects.scan(chunk, minHeight, maxHeight, ground, getId, allDepths, caveTiles.contains(new Point(chunkX >> 3, chunkZ >> 3)), findDetails);
                if (count.addAndGet(objects.size()) > limit) {
                    scan.complete = false;
                    objects.positions = objects.materials = new int[0];
                    objects.kinds = new byte[0];
                }
                scan.chunks.put(ObjectGroups.getKey(chunkX, chunkZ), objects);
            });
        } finally {
            // Don't keep more and more files open
            chunkStore.flush();
        }
        if (cancelled.get()) {
            throw new OperationCancelled("Operation cancelled");
        }
        scan.rooms = (caveTiles.isEmpty() || (! scan.complete)) ? Collections.emptyMap() : new Rooms(scan.chunks, caveTiles, chunkStore, minHeight, getId).blocks;
        scan.density = scan.chunks.isEmpty() ? 0.0 : ((double) count.get() / scan.chunks.size());
        scan.groups = scan.complete ? new ObjectGroups(scan.chunks).groups : Collections.emptyList();
        return scan;
    }

    /**
     * Get how many blocks on the ground may be in memory at the same time.
     */
    private static long getScanLimit() {
        // Leave most of the memory for the rest of the program
        return Math.min(Runtime.getRuntime().maxMemory() / 100, 60_000_000L);
    }

    private static byte[] createObjects(Point tileCoords, Scan scan, int[] materialIds, ObjectGroups.ShiftProvider heights) {
        int count = 0;
        final Map<Integer, Integer> groupIds = new LinkedHashMap<>();
        for (int i = 0; i < 64; i++) {
            final ChunkObjects chunk = scan.chunks.get(ObjectGroups.getKey((tileCoords.x << 3) | (i & 7), (tileCoords.y << 3) | (i >> 3)));
            if (chunk != null) {
                count += chunk.size();
                for (int group: chunk.groups) {
                    if (group >= 0) {
                        groupIds.putIfAbsent(group, groupIds.size());
                    }
                }
            }
        }
        if (count == 0) {
            return null;
        }
        return compress(out -> {
            out.writeInt(groupIds.size());
            for (int id: groupIds.keySet()) {
                final ObjectGroups.Group group = scan.groups.get(id);
                out.writeBoolean(group.building);
                out.writeByte(group.contacts.length / 2);
                for (int i = 0; i < group.contacts.length; i += 2) {
                    out.writeInt(group.contacts[i]);
                    out.writeInt(group.contacts[i + 1]);
                    out.writeShort(heights.getShift(group.contacts[i], group.contacts[i + 1]));
                }
            }
            // Per property, because that compresses better
            for (int property = 0; property < 4; property++) {
                for (int i = 0; i < 64; i++) {
                    final ChunkObjects chunk = scan.chunks.get(ObjectGroups.getKey((tileCoords.x << 3) | (i & 7), (tileCoords.y << 3) | (i >> 3)));
                    final int size = (chunk != null) ? chunk.size() : 0;
                    if (property == 0) {
                        out.writeInt(size);
                    }
                    int previous = 0;
                    for (int j = 0; j < size; j++) {
                        switch (property) {
                            case 0:
                                writeNumber(out, chunk.positions[j] - previous);
                                previous = chunk.positions[j];
                                break;
                            case 1:
                                writeNumber(out, materialIds[chunk.materials[j]]);
                                break;
                            case 2:
                                out.writeByte(chunk.kinds[j]);
                                break;
                            default:
                                writeNumber(out, (chunk.groups[j] >= 0) ? (groupIds.get(chunk.groups[j]) + 1) : 0);
                                break;
                        }
                    }
                }
            }
        });
    }

    private static byte[] createRooms(Point tileCoords, Scan scan, int[] materialIds) {
        final List<TreeMap<Integer, Integer>> chunks = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            final Point coords = getChunkCoords(tileCoords, i);
            chunks.add(scan.rooms.getOrDefault(ObjectGroups.getKey(coords.x, coords.y), EMPTY_ROOMS));
        }
        if (chunks.stream().allMatch(Map::isEmpty)) {
            return null;
        }
        return compress(out -> {
            for (TreeMap<Integer, Integer> chunk: chunks) {
                writeNumber(out, chunk.size());
                int previous = 0;
                for (Map.Entry<Integer, Integer> entry: chunk.entrySet()) {
                    writeNumber(out, entry.getKey() - previous);
                    previous = entry.getKey();
                    writeNumber(out, (entry.getValue() >= 0) ? (materialIds[entry.getValue()] + 1) : 0);
                }
            }
        });
    }

    /**
     * Get the rooms in the ground on a tile that can be reached from a building; see {@link Rooms}.
     *
     * @return Per chunk the positions of the blocks and the open spaces, and the numbers of the materials for {@link
     * #getName(int)}, or -1 if there is nothing there. {@code null} if there are none.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    int[][][] getRooms(int tileX, int tileY) {
        final byte[] bytes = ((Map<Point, byte[]>) data.getOrDefault("rooms", Collections.emptyMap())).get(new Point(tileX, tileY));
        if (bytes == null) {
            return null;
        }
        try (DataInputStream in = decompress(bytes)) {
            final int[][][] result = new int[64][2][];
            for (int[][] chunk: result) {
                final int count = readNumber(in);
                chunk[0] = new int[count];
                chunk[1] = new int[count];
                int previous = 0;
                for (int i = 0; i < count; i++) {
                    chunk[0][i] = previous += readNumber(in);
                    chunk[1][i] = readNumber(in) - 1;
                }
            }
            return result;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] createCaves(Point tileCoords, Scan scan, int[] materialIds, int maxHeight) {
        final ChunkObjects[] chunks = new ChunkObjects[64];
        boolean found = false;
        for (int i = 0; i < 64; i++) {
            chunks[i] = scan.chunks.get(ObjectGroups.getKey((tileCoords.x << 3) | (i & 7), (tileCoords.y << 3) | (i >> 3)));
            found |= (chunks[i] != null) && (chunks[i].gaps != null) && (chunks[i].gaps.length > 0);
        }
        if (! found) {
            return null;
        }
        return compress(out -> {
            for (ChunkObjects chunk: chunks) {
                out.write(((chunk != null) && (chunk.gapCounts != null)) ? chunk.gapCounts : new byte[256]);
            }
            // Per property, because that compresses better
            for (int property = 0; property < ChunkObjects.GAP_LENGTH; property++) {
                for (ChunkObjects chunk: chunks) {
                    if ((chunk == null) || (chunk.gaps == null)) {
                        continue;
                    }
                    int offset = 0;
                    for (int column = 0; column < 256; column++) {
                        int previous = maxHeight;
                        for (int i = 0; i < chunk.gapCounts[column]; i++, offset += ChunkObjects.GAP_LENGTH) {
                            final int high = chunk.gaps[offset], low = chunk.gaps[offset + 1], material = chunk.gaps[offset + Math.max(property, 2)];
                            switch (property) {
                                case 0:
                                    writeNumber(out, previous - high);
                                    previous = low;
                                    break;
                                case 1:
                                    writeNumber(out, high - low);
                                    break;
                                default:
                                    writeNumber(out, (material >= 0) ? (materialIds[material] + 1) : 0);
                                    break;
                            }
                        }
                    }
                }
            }
        });
    }

    /**
     * Get the open spaces below the surface on a tile: caves, and the space below overhangs.
     *
     * @param dimension The current landscape. The surface always stays closed, like when it is merged with the server.
     * @param visitor   Will be invoked from top to bottom for each column.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    public void visitCaves(Dimension dimension, int tileX, int tileY, CaveVisitor visitor) {
        final byte[] bytes = ((Map<Point, byte[]>) data.getOrDefault("caves", Collections.emptyMap())).get(new Point(tileX, tileY));
        final Tile tile = dimension.getTile(tileX, tileY);
        if ((bytes == null) || (tile == null)) {
            return;
        }
        final List<String> palette = (List<String>) data.get("palette");
        final int maxHeight = (int) data.get("maxHeight");
        try (DataInputStream in = decompress(bytes)) {
            final byte[] counts = new byte[64 * 256];
            in.readFully(counts);
            int total = 0;
            for (byte count: counts) {
                total += count;
            }
            final int[][] values = new int[ChunkObjects.GAP_LENGTH][total];
            for (int[] plane: values) {
                for (int i = 0; i < total; i++) {
                    plane[i] = readNumber(in);
                }
            }
            for (int column = 0, i = 0; column < counts.length; column++) {
                final int index = getIndex(column >> 8, column & 0xff), x = index & TILE_SIZE_MASK, y = index >> TILE_SIZE_BITS;
                final int surface = tile.getBitLayerValue(org.pepsoft.worldpainter.layers.Void.INSTANCE, x, y) ? Integer.MIN_VALUE : tile.getIntHeight(x, y);
                int previous = maxHeight;
                for (int end = i + counts[column]; i < end; i++) {
                    final int high = previous - values[0][i], low = high - values[1][i];
                    previous = low;
                    if (low < surface) {
                        visitor.visit(index, low, Math.min(high, surface - 1), (values[2][i] > 0) ? parseMaterial(palette.get(values[2][i] - 1)) : null, (values[3][i] > 0) ? parseMaterial(palette.get(values[3][i] - 1)) : null);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Get the things that stand on the ground on a tile, at the height where they will be if the landscape is sent to the
     * server.
     *
     * @param dimension The current landscape.
     * @param builds    What has been moved, copied or deleted.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    public void visitObjects(Dimension dimension, Builds builds, int tileX, int tileY, boolean showPlants, boolean showBuildings, ObjectVisitor visitor) {
        final StandingObjects objects = getObjects(tileX, tileY);
        final Landscape landscape = getLandscape(tileX, tileY);
        final Tile tile = dimension.getTile(tileX, tileY);
        if ((objects != null) && (landscape != null) && (tile != null)) {
            final List<String> palette = (List<String>) data.get("palette");
            final int minHeight = (int) data.get("minHeight");
            final int[] shifts = objects.getShifts(dimension);
            for (int i = 0; i < 64; i++) {
                final Builds.Removed removed = builds.getRemoved((tileX << 3) | (i & 7), (tileY << 3) | (i >> 3));
                final int[] positions = objects.positions[i], materials = objects.materials[i], groups = objects.groups[i];
                final byte[] kinds = objects.kinds[i];
                for (int j = 0; j < positions.length; j++) {
                    final int group = groups[j];
                    final boolean building = (kinds[j] == BlockKind.BUILDING.ordinal()) || ((kinds[j] == BlockKind.LOG.ordinal()) && (group > 0) && objects.buildings[group - 1]);
                    if ((building ? (! showBuildings) : (! showPlants)) || ((removed != null) && removed.contains(positions[j], palette.get(materials[j])))) {
                        continue;
                    }
                    final int index = getIndex(i, positions[j] & 0xff);
                    final int shift = (group > 0) ? shifts[group - 1] : (tile.getIntHeight(index & TILE_SIZE_MASK, index >> TILE_SIZE_BITS) - landscape.heights[index]);
                    visitor.visit((tileX << TILE_SIZE_BITS) | (index & TILE_SIZE_MASK), (tileY << TILE_SIZE_BITS) | (index >> TILE_SIZE_BITS),
                            (positions[j] >> 8) + minHeight + shift, parseMaterial(palette.get(materials[j])));
                }
            }
        }
        builds.visit(dimension, tileX, tileY, showPlants, showBuildings, visitor);
    }

    /**
     * Get everything that is known about what stands on a tile.
     *
     * @return {@code null} if there is nothing there.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    StandingObjects getObjects(int tileX, int tileY) {
        final byte[] bytes = ((Map<Point, byte[]>) data.get("objects")).get(new Point(tileX, tileY));
        if (bytes == null) {
            return null;
        }
        try (DataInputStream in = decompress(bytes)) {
            return new StandingObjects(tileX, tileY, in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Get the name, with the properties, of a block from {@link StandingObjects#materials}.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    String getName(int material) {
        return ((List<String>) data.get("palette")).get(material);
    }

    /**
     * Whether something that was built stands on a tile. This is much faster than looking at all of it.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    public boolean hasBuildings(Builds builds, int tileX, int tileY) {
        if (builds.isPlacedOn(tileX, tileY)) {
            return true;
        }
        final byte[] bytes = ((Map<Point, byte[]>) data.get("objects")).get(new Point(tileX, tileY));
        if (bytes == null) {
            return false;
        }
        // Everything that was built belongs to a group, and those come first
        try (DataInputStream in = decompress(bytes)) {
            for (int i = in.readInt(); i > 0; i--) {
                if (in.readBoolean()) {
                    return true;
                }
                in.skipNBytes(in.readUnsignedByte() * 10L);
            }
            return false;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Get the landscape as it was on the server.
     *
     * @return The landscape, or {@code null} if that part of the map did not exist.
     */
    @SuppressWarnings("unchecked") // Guaranteed by the code
    public Landscape getLandscape(int tileX, int tileY) {
        final byte[] bytes = ((Map<Point, byte[]>) data.get("landscape")).get(new Point(tileX, tileY));
        return (bytes != null) ? new Landscape(bytes) : null;
    }

    /** Get the index in a tile of a column of a chunk in that tile. */
    static int getIndex(int chunk, int column) {
        return ((chunk & 7) << 4) | (column & 0xf) | (((chunk >> 3) << 4 | (column >> 4)) << TILE_SIZE_BITS);
    }

    static String toString(Material material) {
        final Map<String, String> properties = material.getProperties();
        final String name = BlockKind.getCurrentName(material.name);
        if ((properties == null) || properties.isEmpty()) {
            return name;
        }
        final StringJoiner joiner = new StringJoiner(",", name + "[", "]");
        new TreeMap<>(properties).forEach((key, value) -> joiner.add(key + "=" + value));
        return joiner.toString();
    }

    private Material parseMaterial(String string) {
        return materials.computeIfAbsent(string, ExistingMap::toMaterial);
    }

    static Material toMaterial(String string) {
        final int p = string.indexOf('[');
        if (p == -1) {
            // Servers may leave out properties that have their default value
            return MC118AnvilChunk.getMaterialWithDefaults(string, null);
        }
        final Map<String, String> properties = new HashMap<>();
        for (String property: string.substring(p + 1, string.length() - 1).split(",")) {
            final int equals = property.indexOf('=');
            properties.put(property.substring(0, equals), property.substring(equals + 1));
        }
        return MC118AnvilChunk.getMaterialWithDefaults(string.substring(0, p), properties);
    }

    static byte[] compress(Writer writer) {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final Deflater deflater = new Deflater();
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new DeflaterOutputStream(bytes, deflater, 8192), 8192))) {
            writer.write(out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            deflater.end();
        }
        return bytes.toByteArray();
    }

    static DataInputStream decompress(byte[] bytes) {
        return new DataInputStream(new BufferedInputStream(new InflaterInputStream(new ByteArrayInputStream(bytes)), 8192));
    }

    static void writeNumber(DataOutputStream out, int number) throws IOException {
        while ((number & ~0x7f) != 0) {
            out.writeByte(number | 0x80);
            number >>>= 7;
        }
        out.writeByte(number);
    }

    static int readNumber(DataInputStream in) throws IOException {
        int result = 0;
        for (int shift = 0; ; shift += 7) {
            final int b = in.readUnsignedByte();
            result |= (b & 0x7f) << shift;
            if ((b & 0x80) == 0) {
                return result;
            }
        }
    }

    private final HashMap<String, Object> data;
    private final Map<String, Material> materials = new HashMap<>();
    /** The average number of blocks on the ground per chunk in the part that was last looked at. */
    private double density;

    private static final AttributeKey<HashMap<String, Object>> ATTRIBUTE_EXISTING_MAP = new AttributeKey<>(World2.ATTRIBUTE_NAME_EXISTING_MAP);
    private static final Logger logger = LoggerFactory.getLogger(ExistingMap.class);
    private static final int VERSION = 1;
    /** The number of different blocks above which signs etc. are not told apart any more. */
    private static final int MAX_DETAILED_SIZE = 30000;
    private static final TreeMap<Integer, Integer> EMPTY_ROOMS = new TreeMap<>();
    /** The number of tiles in each direction for which to look what stands on the ground at the same time. */
    private static final int SCAN_SIZE = 16;
    /** How many chunks to look around that, to recognise what is partly outside it. */
    static final int SCAN_MARGIN = 3;

    /**
     * What stands on one tile.
     */
    static final class StandingObjects {
        private StandingObjects(int x, int y, DataInputStream in) throws IOException {
            this.x = x;
            this.y = y;
            final int groupCount = in.readInt();
            buildings = new boolean[groupCount];
            contacts = new int[groupCount][];
            heights = new short[groupCount][];
            for (int i = 0; i < groupCount; i++) {
                buildings[i] = in.readBoolean();
                heights[i] = new short[in.readUnsignedByte()];
                contacts[i] = new int[heights[i].length * 2];
                for (int j = 0; j < heights[i].length; j++) {
                    contacts[i][j * 2] = in.readInt();
                    contacts[i][j * 2 + 1] = in.readInt();
                    heights[i][j] = in.readShort();
                }
            }
            for (int property = 0; property < 4; property++) {
                for (int i = 0; i < 64; i++) {
                    if (property == 0) {
                        final int size = in.readInt();
                        positions[i] = new int[size];
                        materials[i] = new int[size];
                        kinds[i] = new byte[size];
                        groups[i] = new int[size];
                    } else if (property == 2) {
                        in.readFully(kinds[i]);
                        continue;
                    }
                    final int[] values = (property == 0) ? positions[i] : ((property == 1) ? materials[i] : groups[i]);
                    int previous = 0;
                    for (int j = 0; j < values.length; j++) {
                        values[j] = readNumber(in) + previous;
                        if (property == 0) {
                            previous = values[j];
                        }
                    }
                }
            }
        }

        /**
         * Get how far each group goes up because of how the ground has been changed.
         */
        int[] getShifts(Dimension dimension) {
            final int[] result = new int[buildings.length];
            for (int i = 0; i < result.length; i++) {
                final int[] shifts = new int[heights[i].length];
                for (int j = 0; j < shifts.length; j++) {
                    final int contactX = contacts[i][j * 2], contactZ = contacts[i][j * 2 + 1];
                    final Tile contactTile = dimension.getTile(contactX >> TILE_SIZE_BITS, contactZ >> TILE_SIZE_BITS);
                    shifts[j] = (contactTile != null) ? (contactTile.getIntHeight(contactX & TILE_SIZE_MASK, contactZ & TILE_SIZE_MASK) - heights[i][j]) : 0;
                }
                Arrays.sort(shifts);
                result[i] = shifts[shifts.length / 2];
            }
            return result;
        }

        /** The coordinates of the tile. */
        final int x, y;
        /** Per group whether it was built, or only consists of trees. */
        final boolean[] buildings;
        /** Per group the alternating x and z coordinates of (a sample of) the columns in which it touches the ground. */
        final int[][] contacts;
        /** Per group how high the ground is there on the server. */
        final short[][] heights;
        /** Per chunk and block the level above the bottom of the world, times 256, plus the column. Ascending. */
        final int[][] positions = new int[64][];
        /** Per chunk and block the number of the material, for {@link #getName(int)}. */
        final int[][] materials = new int[64][];
        /** Per chunk and block the {@link BlockKind}. */
        final byte[][] kinds = new byte[64][];
        /** Per chunk and block the number of the group plus one, or zero if it does not belong to one. */
        final int[][] groups = new int[64][];
    }

    /**
     * The landscape of one tile.
     */
    public static final class Landscape {
        private Landscape() {
            Arrays.fill(caves, ChunkObjects.NONE);
        }

        private Landscape(byte[] bytes) {
            try (DataInputStream in = decompress(bytes)) {
                for (int i = 0; i < 64; i++) {
                    present[i] = in.readBoolean();
                    built[i] = in.readBoolean();
                }
                for (short[] plane: getPlanes()) {
                    for (int i = 0; i < plane.length; i++) {
                        plane[i] = in.readShort();
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        private byte[] toBytes() {
            return compress(out -> {
                for (int i = 0; i < 64; i++) {
                    out.writeBoolean(present[i]);
                    out.writeBoolean(built[i]);
                }
                for (short[] plane: getPlanes()) {
                    for (short value: plane) {
                        out.writeShort(value);
                    }
                }
            });
        }

        private short[][] getPlanes() {
            return new short[][] {heights, waterLevels, terrains, biomes, caves};
        }

        private void read(Tile tile, int chunk, BitSet skippedColumns) {
            for (int column = 0; column < 256; column++) {
                final int index = getIndex(chunk, column), x = index & TILE_SIZE_MASK, y = index >> TILE_SIZE_BITS;
                if (skippedColumns.get(column)) {
                    if (! present[chunk]) {
                        terrains[index] = FLAG_VOID;
                    }
                    continue;
                }
                heights[index] = (short) tile.getIntHeight(x, y);
                waterLevels[index] = (short) tile.getWaterLevel(x, y);
                terrains[index] = (short) (tile.getTerrain(x, y).ordinal() | getFlags(tile, x, y));
                biomes[index] = (short) tile.getLayerValue(Biome.INSTANCE, x, y);
            }
            present[chunk] = true;
        }

        /**
         * Determine what has been edited in a column, apart from the layers. When this was created there weren't any
         * except the {@link #PERMANENT_LAYERS}, so all others have been added since.
         *
         * @return A combination of the constants of {@link Edits}, or zero if nothing has been edited.
         */
        int getEdits(Tile tile, int index) {
            final int x = index & TILE_SIZE_MASK, y = index >> TILE_SIZE_BITS;
            final int flags = getFlags(tile, x, y), oldFlags = isPresent(index) ? (terrains[index] & FLAGS) : FLAG_VOID;
            if ((flags & FLAG_VOID) != 0) {
                // There is nothing to put there. Creating holes is not supported
                return ((oldFlags & FLAG_VOID) != 0) ? 0 : Edits.VOID;
            } else if ((oldFlags & FLAG_VOID) != 0) {
                return Edits.ALL;
            }
            int edits = 0;
            if (tile.getIntHeight(x, y) != heights[index]) {
                edits |= Edits.HEIGHT;
            }
            if ((tile.getWaterLevel(x, y) != waterLevels[index]) || (((flags ^ oldFlags) & FLAG_LAVA) != 0)) {
                edits |= Edits.WATER;
            }
            if (tile.getTerrain(x, y).ordinal() != (terrains[index] & ~FLAGS)) {
                edits |= Edits.TERRAIN;
            }
            if (((flags ^ oldFlags) & FLAG_FROST) != 0) {
                edits |= Edits.FROST;
            }
            if (tile.getLayerValue(Biome.INSTANCE, x, y) != biomes[index]) {
                edits |= Edits.BIOME;
            }
            return edits;
        }

        /**
         * Whether anything at all is different in a column. Other than with {@link #getEdits}, that includes what is hidden
         * because there is a hole.
         */
        private boolean isDifferent(Tile tile, int index) {
            final int x = index & TILE_SIZE_MASK, y = index >> TILE_SIZE_BITS;
            return (tile.getIntHeight(x, y) != heights[index]) || (tile.getWaterLevel(x, y) != waterLevels[index])
                    || ((short) (tile.getTerrain(x, y).ordinal() | getFlags(tile, x, y)) != terrains[index]) || (tile.getLayerValue(Biome.INSTANCE, x, y) != biomes[index]);
        }

        private static int getFlags(Tile tile, int x, int y) {
            return (tile.getBitLayerValue(Frost.INSTANCE, x, y) ? FLAG_FROST : 0)
                    | (tile.getBitLayerValue(FloodWithLava.INSTANCE, x, y) ? FLAG_LAVA : 0)
                    | (tile.getBitLayerValue(org.pepsoft.worldpainter.layers.Void.INSTANCE, x, y) ? FLAG_VOID : 0);
        }

        int getBiome(int index) {
            return biomes[index];
        }

        int getWaterLevel(int index) {
            return waterLevels[index];
        }

        boolean isPresent(int index) {
            return present[((index & TILE_SIZE_MASK) >> 4) | ((index >> (TILE_SIZE_BITS + 4)) << 3)];
        }

        /**
         * Get the thickness of the ground above the highest cave in a column.
         *
         * @param height The current height of the ground.
         * @return The number of blocks, or -1 if there is no cave near the surface.
         */
        public int getCaveDepth(int index, int height) {
            if (caves[index] == ChunkObjects.NONE) {
                return -1;
            }
            final int depth = height - caves[index];
            return (depth <= ChunkObjects.CAVE_DEPTH) ? Math.max(depth, 0) : -1;
        }

        /** Per chunk whether it existed. */
        final boolean[] present = new boolean[64];
        /** Per chunk whether something had been built in it, on or just below the surface. */
        final boolean[] built = new boolean[64];
        final short[] heights = new short[TILE_SIZE * TILE_SIZE];
        private final short[] waterLevels = new short[TILE_SIZE * TILE_SIZE], terrains = new short[TILE_SIZE * TILE_SIZE], biomes = new short[TILE_SIZE * TILE_SIZE], caves = new short[TILE_SIZE * TILE_SIZE];

        private static final int FLAG_FROST = 0x1000, FLAG_LAVA = 0x2000, FLAG_VOID = 0x4000, FLAGS = 0x7000;
    }

    /**
     * What has changed on the server, and has not been changed here yet.
     */
    static final class LiveChanges {
        LiveChanges(ExistingMap existingMap, Collection<TileChanges> tiles) {
            this.existingMap = existingMap;
            this.tiles = tiles;
        }

        /**
         * Change everything that the user has not edited. Has to be invoked on the event dispatch thread, and the existing map
         * of the world must not have been changed in the meantime.
         */
        void apply(World2 world) {
            final Dimension dimension = world.getDimension(Dimension.Anchor.NORMAL_DETAIL);
            for (TileChanges changes: tiles) {
                final Point coords = new Point(changes.current.getX(), changes.current.getY());
                final Tile tile = dimension.getTile(coords);
                if (tile != null) {
                    changes.apply(tile);
                } else if (changes.previous == null) {
                    // The map has grown on the server
                    final Tile newTile = new Tile(coords.x, coords.y, dimension.getMinHeight(), dimension.getMaxHeight());
                    newTile.setBitLayerValue(NotPresent.INSTANCE);
                    changes.apply(newTile);
                    dimension.addTile(newTile);
                }
            }
            existingMap.store(world);
        }

        final ExistingMap existingMap;
        final Collection<TileChanges> tiles;
    }

    /**
     * What has changed on the server on one tile.
     */
    static final class TileChanges {
        TileChanges(Tile current, Landscape previous) {
            this.current = current;
            this.previous = previous;
            for (int i = 0; i < 64; i++) {
                if (current.getBitLayerValue(NotPresent.INSTANCE, (i & 7) << 4, (i >> 3) << 4)) {
                    continue;
                } else if ((previous == null) || (! previous.present[i])) {
                    newChunks.set(i);
                    continue;
                }
                for (int column = 0; column < 256; column++) {
                    final int index = getIndex(i, column);
                    if (previous.isDifferent(current, index)) {
                        columns.set(index);
                    }
                }
            }
        }

        void apply(Tile tile) {
            final BitSet addedChunks = new BitSet();
            for (int i = newChunks.nextSetBit(0); i >= 0; i = newChunks.nextSetBit(i + 1)) {
                if (tile.getBitLayerValue(NotPresent.INSTANCE, (i & 7) << 4, (i >> 3) << 4)) {
                    addedChunks.set(i);
                }
            }
            if (columns.isEmpty() && addedChunks.isEmpty() && newlyBuilt.isEmpty()) {
                return;
            }
            tile.changeAllVersions(version -> {
                for (int index = columns.nextSetBit(0); index >= 0; index = columns.nextSetBit(index + 1)) {
                    change(version, index, false);
                }
                for (int i = addedChunks.nextSetBit(0); i >= 0; i = addedChunks.nextSetBit(i + 1)) {
                    for (int column = 0; column < 256; column++) {
                        change(version, getIndex(i, column), true);
                    }
                    version.setBitLayerValue(NotPresent.INSTANCE, (i & 7) << 4, (i >> 3) << 4, false);
                }
                // Protect what has been built, like when the world is pulled
                for (int i = newlyBuilt.nextSetBit(0); i >= 0; i = newlyBuilt.nextSetBit(i + 1)) {
                    version.setBitLayerValue(ReadOnly.INSTANCE, (i & 7) << 4, (i >> 3) << 4, true);
                }
            });
        }

        /**
         * Change a column of a tile, except what the user has edited. This may not be all of the same version of the tile, so
         * everything is considered separately.
         */
        void change(Tile tile, int index, boolean all) {
            final int x = index & TILE_SIZE_MASK, y = index >> TILE_SIZE_BITS;
            // Not if only the fraction is different, because that can't be seen on the server
            if (all || ((tile.getIntHeight(x, y) == previous.heights[index]) && (current.getIntHeight(x, y) != previous.heights[index]))) {
                tile.setHeight(x, y, current.getHeight(x, y));
            }
            if (all || ((tile.getWaterLevel(x, y) == previous.waterLevels[index]) && (current.getWaterLevel(x, y) != previous.waterLevels[index]))) {
                tile.setWaterLevel(x, y, current.getWaterLevel(x, y));
            }
            final int terrain = all ? -1 : (previous.terrains[index] & ~Landscape.FLAGS);
            if (all || ((tile.getTerrain(x, y).ordinal() == terrain) && (current.getTerrain(x, y).ordinal() != terrain))) {
                tile.setTerrain(x, y, current.getTerrain(x, y));
            }
            if (all || ((tile.getLayerValue(Biome.INSTANCE, x, y) == previous.biomes[index]) && (current.getLayerValue(Biome.INSTANCE, x, y) != previous.biomes[index]))) {
                tile.setLayerValue(Biome.INSTANCE, x, y, current.getLayerValue(Biome.INSTANCE, x, y));
            }
            final int flags = Landscape.getFlags(tile, x, y), previousFlags = all ? flags : (previous.terrains[index] & Landscape.FLAGS), currentFlags = Landscape.getFlags(current, x, y);
            final int changes = (previousFlags ^ currentFlags) & ~(previousFlags ^ flags);
            if ((changes & Landscape.FLAG_FROST) != 0) {
                tile.setBitLayerValue(Frost.INSTANCE, x, y, (currentFlags & Landscape.FLAG_FROST) != 0);
            }
            if ((changes & Landscape.FLAG_LAVA) != 0) {
                tile.setBitLayerValue(FloodWithLava.INSTANCE, x, y, (currentFlags & Landscape.FLAG_LAVA) != 0);
            }
            if ((changes & Landscape.FLAG_VOID) != 0) {
                tile.setBitLayerValue(org.pepsoft.worldpainter.layers.Void.INSTANCE, x, y, (currentFlags & Landscape.FLAG_VOID) != 0);
            }
        }

        final Tile current;
        /** What was there before, or {@code null} if there was nothing. */
        final Landscape previous;
        /** The columns that have changed, in chunks that were there before. */
        final BitSet columns = new BitSet();
        /** The chunks that were not there before, and those in which something has been built since. */
        final BitSet newChunks = new BitSet(), newlyBuilt = new BitSet();
    }

    /** The aspects of a column that can be edited. */
    static final class Edits {
        static final int HEIGHT = 1, WATER = 2, TERRAIN = 4, FROST = 8, BIOME = 16, LAYERS = 32, ALL = 64, VOID = 128;
    }

    /** The layers which do not (only) create blocks, and are therefore not used up when they are sent to the server. */
    static final Set<Layer> PERMANENT_LAYERS = new HashSet<>(Arrays.asList(Biome.INSTANCE, Frost.INSTANCE, FloodWithLava.INSTANCE, org.pepsoft.worldpainter.layers.Void.INSTANCE, ReadOnly.INSTANCE,
            NotPresent.INSTANCE, NotPresentBlock.INSTANCE, Populate.INSTANCE, Annotations.INSTANCE, SelectionChunk.INSTANCE, SelectionBlock.INSTANCE, GardenCategory.INSTANCE));

    /**
     * What is on and just below the ground in an existing map.
     */
    static final class Scan {
        /** By their coordinates, as encoded by {@link ObjectGroups#getKey(int, int)}. */
        final Map<Long, ChunkObjects> chunks = new ConcurrentHashMap<>();
        final List<Material> materials = new ArrayList<>();
        List<ObjectGroups.Group> groups;
        /** See {@link Rooms#blocks}. Only if caves were looked for too. */
        Map<Long, TreeMap<Integer, Integer>> rooms = Collections.emptyMap();
        /** Whether everything fitted in memory. */
        volatile boolean complete = true;
        /** The average number of blocks on the ground per chunk. */
        double density;
    }

    @FunctionalInterface
    public interface ObjectVisitor {
        void visit(int x, int y, int height, Material material);
    }

    @FunctionalInterface
    public interface CaveVisitor {
        /**
         * @param index   The index of the column in the tile.
         * @param low     The level of the lowest open block.
         * @param high    The level of the highest open block.
         * @param ceiling The block above it.
         * @param floor   The block below it, or {@code null} if that is the bottom of the world.
         */
        void visit(int index, int low, int high, Material ceiling, Material floor);
    }

    @FunctionalInterface
    interface Writer {
        void write(DataOutputStream out) throws IOException;
    }
}
