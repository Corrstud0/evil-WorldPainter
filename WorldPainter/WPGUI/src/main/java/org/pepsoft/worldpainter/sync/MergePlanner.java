package org.pepsoft.worldpainter.sync;

import org.pepsoft.minecraft.Chunk;
import org.pepsoft.minecraft.MC118AnvilChunk;
import org.pepsoft.minecraft.Material;
import org.pepsoft.minecraft.TileEntity;
import org.pepsoft.util.ProgressReceiver;
import org.pepsoft.util.ProgressReceiver.OperationCancelled;
import org.pepsoft.util.SubProgressReceiver;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.exporting.JavaChunkStore;
import org.pepsoft.worldpainter.layers.*;
import org.pepsoft.worldpainter.layers.groundcover.GroundCoverLayer;
import org.pepsoft.worldpainter.layers.pockets.UndergroundPocketsLayer;
import org.pepsoft.worldpainter.layers.tunnel.TunnelLayer;
import org.pepsoft.worldpainter.sync.Builds.Build;
import org.pepsoft.worldpainter.sync.ExistingMap.Edits;
import org.pepsoft.worldpainter.sync.ExistingMap.Landscape;
import org.pepsoft.worldpainter.sync.ExistingMap.Scan;
import org.pepsoft.worldpainter.sync.ObjectGroups.Group;

import java.awt.*;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.*;
import java.util.function.BiPredicate;
import java.util.zip.GZIPOutputStream;

import static java.util.stream.Collectors.joining;
import static java.util.stream.Collectors.toList;
import static org.pepsoft.minecraft.Material.AIR;
import static org.pepsoft.minecraft.Material.LAVA;
import static org.pepsoft.minecraft.Material.WATER;
import static org.pepsoft.worldpainter.Constants.*;
import static org.pepsoft.worldpainter.sync.BlockKind.*;
import static org.pepsoft.worldpainter.sync.ExistingMap.writeNumber;

/**
 * Works out which blocks on a server have to be changed to apply the edits that were made to a world since it was pulled,
 * while keeping everything else.
 *
 * <p>The ground is changed in the columns that were edited. Below it, everything stays as it is on the server. Trees
 * and other things on the ground go up and down with it, as a whole. Chunks which are marked as read-only are not
 * touched, nor are chunks in which something was built since the world was pulled.
 */
final class MergePlanner {
    /**
     * Find out what has been edited.
     *
     * @param filter Which chunks should be merged, by their coordinates.
     */
    MergePlanner(World2 world, ExistingMap existingMap, BiPredicate<Integer, Integer> filter) {
        dimension = world.getDimension(Dimension.Anchor.NORMAL_DETAIL);
        minHeight = dimension.getMinHeight();
        maxHeight = dimension.getMaxHeight();
        this.existingMap = existingMap;
        whole = null;
        merger = null;
        remaining = Collections.emptySet();
        final Set<Point> buildChunks = new HashSet<>();
        for (Build build: Builds.get(dimension).list) {
            final Set<Point> chunks = build.getChangedChunks();
            if (chunks.stream().allMatch(coords -> filter.test(coords.x, coords.y))) {
                builds.add(build);
                buildChunks.addAll(chunks);
            } else {
                otherBuilds.add(build);
            }
        }
        final List<TileEdits> allEdits = dimension.getTiles().parallelStream().map(tile -> findEdits(tile, existingMap)).filter(Objects::nonNull).collect(toList());
        for (TileEdits edits: allEdits) {
            voidSkipped |= edits.voidSkipped;
            edits.editedChunks.forEach((coords, chunkEdits) -> {
                if (filter.test(coords.x, coords.y)) {
                    editedChunks.put(coords, chunkEdits);
                } else {
                    otherChunks.add(coords);
                }
            });
            edits.lockedChunks.forEach((coords, chunkEdits) -> {
                if (filter.test(coords.x, coords.y)) {
                    lockedChunks.add(coords);
                    if (buildChunks.contains(coords)) {
                        // Something in it will change, but not what was edited
                        final BitSet columns = new BitSet();
                        for (int column = 0; column < 256; column++) {
                            columns.set(column, chunkEdits[column] != 0);
                        }
                        lockedColumns.put(coords, columns);
                    }
                }
            });
        }
        // What was built always stands in a locked chunk. That protects it against changes to the ground, but not against this
        buildChunks.forEach(coords -> editedChunks.putIfAbsent(coords, new byte[256]));
    }

    /**
     * Prepare to merge only part of the edits.
     *
     * @param whole     All of the edits.
     * @param merger    What has been merged until now.
     * @param chunks    The chunks to merge.
     * @param remaining All of the chunks that still have to be merged, including these.
     */
    MergePlanner(MergePlanner whole, Merger merger, Set<Point> chunks, Set<Point> remaining) {
        dimension = whole.dimension;
        minHeight = whole.minHeight;
        maxHeight = whole.maxHeight;
        this.whole = whole;
        this.merger = merger;
        this.remaining = remaining;
        existingMap = merger.getExistingMap();
        chunks.forEach(coords -> editedChunks.put(coords, getPendingEdits(coords)));
        for (Build build: whole.builds) {
            if ((! merger.isFinished(build)) && chunks.containsAll(build.getChangedChunks())) {
                builds.add(build);
                sourceChunks.addAll(build.blocks.chunkCoords);
            }
        }
        findArea();
    }

    /**
     * Get what has been edited in a chunk and has not been merged yet.
     */
    private byte[] getPendingEdits(Point coords) {
        final byte[] edits = whole.editedChunks.get(coords).clone();
        final BitSet waitingColumns = merger.waitingColumns.get(coords);
        if (waitingColumns != null) {
            for (int column = 0; column < 256; column++) {
                if (! waitingColumns.get(column)) {
                    edits[column] = 0;
                }
            }
        }
        return edits;
    }

    /**
     * Whether a chunk has been edited too, but will be merged later, or not at all.
     */
    private boolean isForLater(Point coords) {
        return (! editedChunks.containsKey(coords)) && (remaining.contains(coords) || whole.otherChunks.contains(coords));
    }

    /**
     * Whether a column has been edited, but will be merged later, or not at all.
     */
    private boolean isForLater(int x, int z) {
        final Point coords = new Point(x >> 4, z >> 4);
        if (! isForLater(coords)) {
            return false;
        }
        return (! remaining.contains(coords)) || (laterEdits.computeIfAbsent(coords, this::getPendingEdits)[(x & 0xf) | ((z & 0xf) << 4)] != 0);
    }

    private static TileEdits findEdits(Tile tile, ExistingMap existingMap) {
        final Landscape landscape = existingMap.getLandscape(tile.getX(), tile.getY());
        final List<Layer> layers = new ArrayList<>(tile.getLayers());
        layers.removeAll(ExistingMap.PERMANENT_LAYERS);
        TileEdits result = null;
        for (int i = 0; i < 64; i++) {
            final int chunkX = (i & 7) << 4, chunkY = (i >> 3) << 4;
            if (tile.getBitLayerValue(NotPresent.INSTANCE, chunkX, chunkY)) {
                continue;
            }
            final byte[] edits = new byte[256];
            boolean edited = false;
            for (int column = 0; column < 256; column++) {
                final int index = ExistingMap.getIndex(i, column), x = index & TILE_SIZE_MASK, y = index >> TILE_SIZE_BITS;
                int value = (landscape != null) ? landscape.getEdits(tile, index)
                        : (tile.getBitLayerValue(org.pepsoft.worldpainter.layers.Void.INSTANCE, x, y) ? 0 : Edits.ALL);
                if (value == Edits.VOID) {
                    if (result == null) {
                        result = new TileEdits();
                    }
                    result.voidSkipped = true;
                    continue;
                }
                if (((value & Edits.ALL) == 0) && (! layers.isEmpty()) && (! tile.getBitLayerValue(org.pepsoft.worldpainter.layers.Void.INSTANCE, x, y))) {
                    for (Layer layer: layers) {
                        final boolean bits = (layer.getDataSize() == Layer.DataSize.BIT) || (layer.getDataSize() == Layer.DataSize.BIT_PER_CHUNK);
                        if (bits ? tile.getBitLayerValue(layer, x, y) : (tile.getLayerValue(layer, x, y) != layer.getDefaultValue())) {
                            value |= Edits.LAYERS;
                            break;
                        }
                    }
                    if (((value & Edits.LAYERS) != 0) && tile.getBitLayerValue(HalfBlocks.INSTANCE, x, y)) {
                        // The block at the surface may become a slab or layers of snow, so replace that too
                        value |= Edits.HEIGHT;
                    }
                }
                edits[column] = (byte) value;
                edited |= value != 0;
            }
            if (edited) {
                if (result == null) {
                    result = new TileEdits();
                }
                final Point coords = new Point((tile.getX() << 3) | (i & 7), (tile.getY() << 3) | (i >> 3));
                if (tile.getBitLayerValue(ReadOnly.INSTANCE, chunkX, chunkY)) {
                    result.lockedChunks.put(coords, edits);
                } else {
                    result.editedChunks.put(coords, edits);
                }
            }
        }
        return result;
    }

    private void findArea() {
        for (Point coords: editedChunks.keySet()) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dy = -2; dy <= 2; dy++) {
                    area.add(new Point(coords.x + dx, coords.y + dy));
                }
            }
        }
        area.addAll(sourceChunks);
    }

    /**
     * Get the parts in which the merge should be done: first what has to be moved, and then everything else.
     */
    List<Set<Point>> getParts() {
        final List<Set<Point>> parts = getBuildParts();
        final Set<Point> chunks = new HashSet<>(editedChunks.keySet());
        parts.forEach(chunks::removeAll);
        parts.addAll(divide(chunks, 0));
        return parts;
    }

    /**
     * Get the chunks that have to be changed at the same time, so that nothing can get lost halfway. Everything that is
     * moved from or to the same place, or next to it, is done together.
     */
    private List<Set<Point>> getBuildParts() {
        final List<Set<Point>> parts = new ArrayList<>(), surroundings = new ArrayList<>();
        for (Build build: builds) {
            final Set<Point> part = build.getChangedChunks(), surrounding = new HashSet<>();
            for (Point coords: build.getChunks()) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        surrounding.add(new Point(coords.x + dx, coords.y + dy));
                    }
                }
            }
            for (int i = parts.size() - 1; i >= 0; i--) {
                if (! Collections.disjoint(surroundings.get(i), surrounding)) {
                    part.addAll(parts.remove(i));
                    surrounding.addAll(surroundings.remove(i));
                }
            }
            parts.add(part);
            surroundings.add(surrounding);
        }
        return parts;
    }

    /**
     * Divide chunks into parts that are small enough to merge one at a time.
     *
     * @param round How many times this has been done before. Each time the borders between the parts are in different
     *              places, so that what stands on them can be merged too.
     */
    static List<Set<Point>> divide(Set<Point> chunks, int round) {
        // First on the borders, then halfway between them, and then in between those
        final int offset = (round == 0) ? 0 : (partSize >> round);
        final Map<Point, Set<Point>> cells = new TreeMap<>(Comparator.<Point>comparingInt(coords -> coords.y).thenComparingInt(coords -> coords.x));
        chunks.forEach(coords -> cells.computeIfAbsent(new Point(Math.floorDiv(coords.x + offset, partSize), Math.floorDiv(coords.y + offset, partSize)), key -> new HashSet<>()).add(coords));
        final List<Set<Point>> parts = new ArrayList<>();
        Set<Point> part = null;
        for (Set<Point> cell: cells.values()) {
            if (part != null) {
                final Set<Point> combined = new HashSet<>(part);
                combined.addAll(cell);
                if ((combined.size() <= partSize * partSize) && (getDownloadSize(combined) <= MAX_DOWNLOAD_SIZE)) {
                    part.addAll(cell);
                    continue;
                }
            }
            part = cell;
            parts.add(part);
        }
        return parts;
    }

    /**
     * Get how many chunks have to be downloaded to merge some chunks.
     */
    private static long getDownloadSize(Set<Point> chunks) {
        return Math.min(MapArea.around(chunks, 2).getChunkCount(), getRegions(chunks, 2).size() * 1024L);
    }

    private static Set<Point> getRegions(Set<Point> chunks, int margin) {
        final Set<Point> regions = new HashSet<>();
        for (Point coords: chunks) {
            for (int x = (coords.x - margin) >> 5; x <= (coords.x + margin) >> 5; x++) {
                for (int y = (coords.y - margin) >> 5; y <= (coords.y + margin) >> 5; y++) {
                    regions.add(new Point(x, y));
                }
            }
        }
        return regions;
    }

    /**
     * Get the chunks that have been edited and are not locked.
     */
    Set<Point> getEditedChunks() {
        return editedChunks.keySet();
    }

    /**
     * Get the chunks that have been edited, but which are locked.
     */
    Set<Point> getLockedChunks() {
        return lockedChunks;
    }

    /**
     * Whether nothing was edited in a chunk, apart from moving, copying or deleting something in it.
     */
    boolean isUnedited(Point coords) {
        final byte[] edits = editedChunks.get(coords);
        if (edits != null) {
            for (byte columnEdits: edits) {
                if (columnEdits != 0) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Whether there is something that has to be changed on the server.
     */
    boolean hasChanges() {
        return (chunkCount > 0) || ((buildPlan != null) && buildPlan.hasChanges());
    }

    /**
     * Get what was moved, copied or deleted and can be merged.
     */
    List<Build> getBuilds() {
        return builds;
    }

    /**
     * Get what was moved, copied or deleted, but is (partly) outside the area that should be merged.
     */
    List<Build> getOtherBuilds() {
        return otherBuilds;
    }

    /**
     * Get why some of the builds can't be merged.
     */
    Map<Build, String> getBuildProblems() {
        return (buildPlan != null) ? buildPlan.problems : Collections.emptyMap();
    }

    boolean isVoidSkipped() {
        return voidSkipped;
    }

    /**
     * Get the query that describes which part of the map is needed. It always consists of whole tiles.
     */
    String getDownloadQuery() {
        final Set<Point> chunks = new HashSet<>(editedChunks.keySet());
        chunks.addAll(sourceChunks);
        final MapArea rectangle = MapArea.around(chunks, 2);
        final Set<Point> regions = getRegions(chunks, 2);
        return (rectangle.getChunkCount() <= regions.size() * 1024L)
                ? ("area=" + rectangle)
                : regions.stream().map(coords -> coords.x + "." + coords.y).sorted().collect(joining(";"));
    }

    /**
     * Get the tiles that have to be exported.
     */
    Set<Point> getTiles() {
        final Set<Point> tiles = new HashSet<>();
        for (Point coords: area) {
            final Point tileCoords = new Point(coords.x >> 3, coords.y >> 3);
            if (dimension.isTilePresent(tileCoords.x, tileCoords.y)) {
                tiles.add(tileCoords);
            }
        }
        return tiles;
    }

    /**
     * Determine the changes and store them in a file.
     *
     * @param current      The landscape that is on the server now.
     * @param currentStore The map that is on the server now.
     * @param exportStore  The export of (part of) the world.
     */
    void plan(Dimension current, JavaChunkStore currentStore, JavaChunkStore exportStore, Path file, ProgressReceiver progressReceiver) throws IOException, SyncClient.SyncException, OperationCancelled {
        this.current = current;
        scan = ExistingMap.scan(currentStore, current, area, Collections.emptySet(), true, false, true, new SubProgressReceiver(progressReceiver, 0.0f, 0.3f));
        if (! scan.complete) {
            throw new SyncClient.SyncException("There is not enough memory to merge this.");
        }
        findConflicts();
        if (builds.isEmpty()) {
            protect();
            findShifts();
        } else {
            planBuilds(currentStore);
        }

        final Path chunksFile = file.resolveSibling(file.getFileName() + ".chunks");
        final List<Point> chunks = new ArrayList<>(area);
        chunks.sort(Comparator.<Point>comparingInt(coords -> coords.y >> 5).thenComparingInt(coords -> coords.x >> 5).thenComparingInt(coords -> coords.y).thenComparingInt(coords -> coords.x));
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(chunksFile), 65536))) {
            int done = 0;
            for (Point coords: chunks) {
                progressReceiver.setProgress(0.3f + 0.7f * done++ / chunks.size());
                final boolean fixed = isFixed(coords);
                if (fixed && ((buildPlan == null) || (! buildPlan.contains(coords)))) {
                    continue;
                }
                final ChunkPlan plan = new ChunkPlan(coords, currentStore.getChunk(coords.x, coords.y, true), exportStore.getChunk(coords.x, coords.y, true), fixed);
                plan.create();
                plan.write(out);
            }
        }
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(file), 65536), 65536))) {
            // The old format if possible, for servers with an older version of the plugin
            out.writeInt((buildPlan == null) ? MAGIC : (buildPlan.isTurned() ? MAGIC_TURNED : MAGIC_BUILDS));
            out.writeInt(minHeight);
            out.writeInt(maxHeight);
            for (List<String> names: Arrays.asList(blockNames, biomeNames)) {
                out.writeInt(names.size());
                for (String name: names) {
                    out.writeUTF(name);
                }
            }
            if (buildPlan != null) {
                buildPlan.writeHeader(out);
            }
            out.writeInt(chunkCount);
            Files.copy(chunksFile, out);
            if (buildPlan != null) {
                buildPlan.writeSources(out);
            }
        }
    }

    private void findShifts() {
        shifts = new int[scan.groups.size()];
        for (int i = 0; i < shifts.length; i++) {
            shifts[i] = frozen.get(i) ? 0 : scan.groups.get(i).getShift(this::getGroundShift);
        }
    }

    /**
     * Work out what to do with everything that has been moved, copied or deleted. If one of those is not possible after
     * all, the ground it stands on has to be protected too, so it takes several attempts.
     */
    private void planBuilds(JavaChunkStore currentStore) {
        final Map<Point, byte[]> originalEdits = new HashMap<>();
        editedChunks.forEach((coords, edits) -> originalEdits.put(coords, edits.clone()));
        buildPlan = new BuildPlan(builds, scan, existingMap, currentStore, minHeight, maxHeight);
        final Set<Point> unavailableChunks = new HashSet<>();
        for (Point coords: editedChunks.keySet()) {
            if (builtChunks.contains(coords)) {
                unavailableChunks.add(coords);
            }
        }
        buildPlan.checkSources(unavailableChunks);
        do {
            originalEdits.forEach((coords, edits) -> editedChunks.put(coords, edits.clone()));
            frozen.clear();
            skippedColumns.clear();
            waitingColumns.clear();
            buildPlan.takeAway();
            protect();
            findShifts();
        } while (! buildPlan.place(this::getFinalHeight, (x, z) -> dimension.isTilePresent(x >> TILE_SIZE_BITS, z >> TILE_SIZE_BITS) ? dimension.getIntHeightAt(x, z) : Integer.MIN_VALUE,
                (x, z) -> dimension.isTilePresent(x >> TILE_SIZE_BITS, z >> TILE_SIZE_BITS) ? dimension.getWaterLevelAt(x, z) : Integer.MIN_VALUE, this::isNew));
        whole.lockedColumns.forEach((coords, columns) -> {
            if (editedChunks.containsKey(coords) && (! columns.isEmpty())) {
                skippedColumns.computeIfAbsent(coords, key -> new BitSet()).or(columns);
            }
        });
    }

    /**
     * Whether a chunk is not on the server yet and will be created.
     */
    private boolean isNew(Point coords) {
        final byte[] edits = editedChunks.get(coords);
        if ((edits == null) || isFixed(coords)) {
            return false;
        }
        for (byte columnEdits: edits) {
            if ((columnEdits & Edits.ALL) != 0) {
                return isEntirelyNew(edits);
            }
        }
        return false;
    }

    /**
     * Get how high the ground will be on the server.
     */
    private int getFinalHeight(int x, int z) {
        final Point coords = new Point(x >> 4, z >> 4);
        final ChunkObjects chunk = scan.chunks.get(ObjectGroups.getKey(coords.x, coords.y));
        if (chunk == null) {
            return dimension.isTilePresent(x >> TILE_SIZE_BITS, z >> TILE_SIZE_BITS) ? dimension.getIntHeightAt(x, z) : Integer.MIN_VALUE;
        }
        return chunk.ground[(x & 0xf) | ((z & 0xf) << 4)] + (isFixed(coords) ? 0 : getGroundShift(x, z));
    }

    private static boolean isEntirelyNew(byte[] edits) {
        for (byte columnEdits: edits) {
            if ((columnEdits != 0) && ((columnEdits & Edits.ALL) == 0)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Find the chunks in which something has been built since the world was pulled, or in which something that was built
     * deep in the ground is in the way.
     */
    private void findConflicts() {
        for (ChunkObjects chunk: scan.chunks.values()) {
            final Point coords = new Point(chunk.x, chunk.z);
            if (merger.chunksToLock.contains(coords)) {
                // It was found while another part was merged
                builtChunks.add(coords);
                continue;
            }
            final Landscape landscape = getLandscape(chunk.x >> 3, chunk.z >> 3);
            final int index = (chunk.x & 7) | ((chunk.z & 7) << 3);
            if ((landscape != null) && landscape.built[index]) {
                // Either it's read-only, or the user has unlocked it
                continue;
            }
            boolean conflict = chunk.built;
            final byte[] edits = editedChunks.get(coords);
            if ((! conflict) && (edits != null)) {
                for (int column = 0; column < 256; column++) {
                    if (((edits[column] & (Edits.HEIGHT | Edits.ALL)) != 0) && (chunk.highestBuilt[column] != ChunkObjects.NONE)
                            && (getTargetHeight(chunk, column, edits[column]) - SURFACE_DEPTH < chunk.highestBuilt[column])) {
                        conflict = true;
                        break;
                    }
                }
            }
            if (conflict) {
                builtChunks.add(coords);
            }
        }
    }

    /**
     * Find the groups that can't be moved because part of them is in a chunk that may not be changed, and leave the
     * ground underneath as it is.
     */
    private void protect() {
        final BitSet fixedGroups = new BitSet();
        for (ChunkObjects chunk: scan.chunks.values()) {
            final Point coords = new Point(chunk.x, chunk.z);
            if (isFixed(coords) || (! isNextToEdits(coords))) {
                for (int group: chunk.groups) {
                    if (group >= 0) {
                        fixedGroups.set(group);
                    }
                }
            }
        }
        // What stands partly on ground that will be changed later has to wait until it can be moved as a whole
        final BitSet waitingGroups = new BitSet(), postponedGroups = new BitSet();
        for (int i = 0; i < scan.groups.size(); i++) {
            if (fixedGroups.get(i)) {
                continue;
            }
            final int[] contacts = scan.groups.get(i).contacts;
            for (int j = 0; j < contacts.length; j += 2) {
                if (isForLater(contacts[j], contacts[j + 1])) {
                    frozen.set(i);
                    if (whole.otherChunks.contains(new Point(contacts[j] >> 4, contacts[j + 1] >> 4))) {
                        // That will not happen in this merge
                        postponedGroups.set(i);
                        break;
                    }
                    waitingGroups.set(i);
                }
            }
        }
        if (! frozen.isEmpty()) {
            for (ChunkObjects chunk: scan.chunks.values()) {
                if (editedChunks.containsKey(new Point(chunk.x, chunk.z))) {
                    for (int i = 0; i < chunk.size(); i++) {
                        final int group = chunk.groups[i], column = chunk.positions[i] & 0xff;
                        if ((group >= 0) && frozen.get(group)) {
                            clearEdits((chunk.x << 4) | (column & 0xf), (chunk.z << 4) | (column >> 4), postponedGroups.get(group) ? skippedColumns : waitingColumns);
                        }
                    }
                }
            }
        }
        for (int i = fixedGroups.nextSetBit(0); i >= 0; i = fixedGroups.nextSetBit(i + 1)) {
            frozen.set(i);
            final Group group = scan.groups.get(i);
            if (! group.building) {
                for (int j = 0; j < group.contacts.length; j += 2) {
                    clearEdits(group.contacts[j], group.contacts[j + 1], skippedColumns);
                }
            }
        }
        for (ChunkObjects chunk: scan.chunks.values()) {
            if (! editedChunks.containsKey(new Point(chunk.x, chunk.z))) {
                continue;
            }
            for (int i = 0; i < chunk.size(); i++) {
                final int group = chunk.groups[i];
                if ((group >= 0) && fixedGroups.get(group) && scan.groups.get(group).building && ((chunk.getKind(i) == BUILDING) || (chunk.getKind(i) == LOG))) {
                    final int column = chunk.positions[i] & 0xff;
                    clearEdits((chunk.x << 4) | (column & 0xf), (chunk.z << 4) | (column >> 4), skippedColumns);
                }
            }
        }
    }

    private void clearEdits(int x, int z, Map<Point, BitSet> clearedColumns) {
        final byte[] edits = editedChunks.get(new Point(x >> 4, z >> 4));
        if (edits != null) {
            final int column = (x & 0xf) | ((z & 0xf) << 4);
            if (edits[column] != 0) {
                edits[column] = 0;
                clearedColumns.computeIfAbsent(new Point(x >> 4, z >> 4), key -> new BitSet()).set(column);
            }
        }
    }

    /** Whether a chunk must not be changed. */
    private boolean isFixed(Point coords) {
        final Tile tile = dimension.getTile(coords.x >> 3, coords.y >> 3);
        if ((tile == null) || (! isNextToEdits(coords)) || builtChunks.contains(coords)) {
            return true;
        }
        final int x = (coords.x & 7) << 4, y = (coords.y & 7) << 4;
        return tile.getBitLayerValue(ReadOnly.INSTANCE, x, y) || tile.getBitLayerValue(NotPresent.INSTANCE, x, y);
    }

    private boolean isNextToEdits(Point coords) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                if (editedChunks.containsKey(new Point(coords.x + dx, coords.y + dy))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Get how far the ground goes up in a column.
     */
    private int getGroundShift(int x, int z) {
        final Point coords = new Point(x >> 4, z >> 4);
        final byte[] edits = editedChunks.get(coords);
        final ChunkObjects chunk = scan.chunks.get(ObjectGroups.getKey(x >> 4, z >> 4));
        if ((edits == null) || (chunk == null) || builtChunks.contains(coords)) {
            return 0;
        }
        final int column = (x & 0xf) | ((z & 0xf) << 4);
        return (edits[column] == 0) ? 0 : (getTargetHeight(chunk, column, edits[column]) - chunk.ground[column]);
    }

    /**
     * Get the height which the ground should get. If the user did not change it that is the current height, which might
     * have been changed on the server.
     */
    private int getTargetHeight(ChunkObjects chunk, int column, int edits) {
        return ((edits & (Edits.HEIGHT | Edits.ALL)) != 0)
                ? dimension.getIntHeightAt((chunk.x << 4) | (column & 0xf), (chunk.z << 4) | (column >> 4))
                : chunk.ground[column];
    }

    private Landscape getLandscape(int tileX, int tileY) {
        return landscapes.computeIfAbsent(new Point(tileX, tileY), key -> Optional.ofNullable(existingMap.getLandscape(tileX, tileY))).orElse(null);
    }

    private static int getNumber(String name, Map<String, Integer> numbers, List<String> names) {
        return numbers.computeIfAbsent(name, key -> {
            names.add(key);
            return names.size() - 1;
        });
    }

    private int getNumber(Material material) {
        return materialNumbers.computeIfAbsent(material, key -> getNumber(ExistingMap.toString(key), blockNumbers, blockNames));
    }

    /** The chunks which could not be changed because something was built there. */
    final Set<Point> builtChunks = new HashSet<>();
    /** Edited chunks which could not be merged, because the server has not completely generated them. */
    final Set<Point> missingChunks = new HashSet<>();
    /** The columns, per chunk, which were left as they are because something stands there that extends into a chunk that can't be changed. */
    final Map<Point, BitSet> skippedColumns = new HashMap<>();
    /** The columns, per chunk, which were left as they are because something stands there that extends into a chunk that will be changed later. */
    final Map<Point, BitSet> waitingColumns = new HashMap<>();
    long changeCount;
    int chunkCount;
    /** What was moved, copied or deleted. */
    private final List<Build> builds = new ArrayList<>(), otherBuilds = new ArrayList<>();
    /** The columns that were edited in locked chunks in which something is moved. */
    private final Map<Point, BitSet> lockedColumns = new HashMap<>();
    /** The chunks from which something is moved or copied. */
    private final Set<Point> sourceChunks = new HashSet<>();
    /** What to do with the {@link #builds}, or {@code null} if there aren't any. */
    private BuildPlan buildPlan;
    private final Dimension dimension;
    private final ExistingMap existingMap;
    /** All of the edits, or {@code null} if that is this one. */
    private final MergePlanner whole;
    private final Merger merger;
    private final Set<Point> remaining;
    private final Map<Point, byte[]> laterEdits = new HashMap<>();
    private final int minHeight, maxHeight;
    /** Per chunk that has been edited and is not locked, what has been edited per column. */
    private final Map<Point, byte[]> editedChunks = new HashMap<>();
    private final Set<Point> lockedChunks = new HashSet<>();
    /** Chunks that have been edited too, but that will not be merged. */
    final Set<Point> otherChunks = new HashSet<>();
    /** The chunks that have to be considered. */
    private final Set<Point> area = new HashSet<>();
    private final Map<Point, Optional<Landscape>> landscapes = new HashMap<>();
    private boolean voidSkipped;
    private Dimension current;
    private Scan scan;
    /** The groups that may not be moved. */
    private final BitSet frozen = new BitSet();
    /** Per group how far it goes up. */
    private int[] shifts;
    private final List<String> blockNames = new ArrayList<>(), biomeNames = new ArrayList<>();
    private final Map<String, Integer> blockNumbers = new HashMap<>(), biomeNumbers = new HashMap<>();
    private final Map<Material, Integer> materialNumbers = new HashMap<>();

    private static final int MAGIC = 0x57504d31, MAGIC_BUILDS = 0x57504d32, MAGIC_TURNED = 0x57504d33;
    static final int MAX_ROUNDS = 3;
    /** The size of the parts in which a large merge is divided, in chunks. Only modified by tests. */
    static int partSize = 64;
    /** How many chunks to download at most for one part, unless it can't be divided any further. */
    private static final int MAX_DOWNLOAD_SIZE = 8192;
    /** The number of blocks from the surface down that are replaced. */
    private static final int SURFACE_DEPTH = 4;
    private static final Set<String> SOIL = new HashSet<>(Arrays.asList("grass_block", "dirt", "coarse_dirt", "podzol", "mycelium", "rooted_dirt", "moss_block", "pale_moss_block", "mud", "muddy_mangrove_roots", "farmland", "crimson_nylium", "warped_nylium"));

    private static final class TileEdits {
        final Map<Point, byte[]> editedChunks = new HashMap<>();
        final Map<Point, byte[]> lockedChunks = new HashMap<>();
        boolean voidSkipped;
    }

    /**
     * Determines the changes to one chunk.
     */
    private final class ChunkPlan {
        /**
         * @param fixed Whether nothing may be changed except what was moved, copied or deleted by the user.
         */
        ChunkPlan(Point coords, Chunk existing, Chunk exported, boolean fixed) {
            this.coords = coords;
            this.fixed = fixed;
            this.exported = exported;
            objects = scan.chunks.get(ObjectGroups.getKey(coords.x, coords.y));
            // Chunks that have not been completely generated will be when the server loads them
            this.existing = ((existing instanceof MC118AnvilChunk) && ((MC118AnvilChunk) existing).getStatus().endsWith("full") && (objects != null)) ? existing : null;
            edits = editedChunks.get(coords);
            tile = dimension.getTile(coords.x >> 3, coords.y >> 3);
            forLater = isForLater(coords);
            buildChanges = (buildPlan != null) ? buildPlan.getChanges(coords) : null;
        }

        void create() {
            if (fixed) {
                // It has been checked that it exists
                for (int column = 0; (buildChanges != null) && (existing != null) && (column < 256); column++) {
                    if (buildChanges.hasColumn(column)) {
                        createBuildColumn(column);
                    }
                }
                return;
            }
            if ((edits != null) && ((exported == null) || ((existing == null) && (! isEntirelyNew(edits))))) {
                // The server has only partially generated it, or it no longer exists. The trees, etc. will still be added
                missingChunks.add(coords);
                return;
            }
            if (existing == null) {
                createNew();
                return;
            }
            sortObjects();
            for (int column = 0; column < 256; column++) {
                final int columnEdits = (edits != null) ? edits[column] : 0;
                final boolean blocksEdited = (columnEdits & ~Edits.BIOME) != 0;
                boolean moved = false;
                for (int i = firstObjects[column]; i < firstObjects[column + 1]; i++) {
                    if (getShift(sortedObjects[i], column, columnEdits) != 0) {
                        moved = true;
                        break;
                    }
                }
                if (blocksEdited || moved || hasSpill(column) || ((buildChanges != null) && buildChanges.hasColumn(column))) {
                    createColumn(column, columnEdits, moved);
                }
            }
            findBlockEntities();
            findBiomes();
        }

        /**
         * Create a chunk that does not exist on the server.
         */
        private void createNew() {
            if ((edits == null) || (exported == null)) {
                return;
            }
            isNew = true;
            for (int column = 0; column < 256; column++) {
                if ((edits[column] & Edits.ALL) == 0) {
                    continue;
                }
                final int highest = Math.min(exported.getHighestNonAirBlock(column & 0xf, column >> 4), maxHeight - 1);
                for (int y = minHeight; y <= highest; y++) {
                    final Material material = exported.getMaterial(column & 0xf, y, column >> 4);
                    if (BlockKind.of(material) != BlockKind.AIR) {
                        add(column, y, null, material);
                    }
                }
            }
            if (buildChanges != null) {
                // These come last, so they replace what is there
                for (int column = 0; column < 256; column++) {
                    final int currentColumn = column;
                    buildChanges.visitPlaced(column, (level, material, kind, tree, foot, inGround) -> add(currentColumn, level + minHeight, null, material));
                }
            }
            findBiomes();
        }

        /**
         * Arrange the objects by column.
         */
        private void sortObjects() {
            for (int position: objects.positions) {
                firstObjects[(position & 0xff) + 1]++;
            }
            for (int column = 0; column < 256; column++) {
                firstObjects[column + 1] += firstObjects[column];
            }
            final int[] next = firstObjects.clone();
            sortedObjects = new int[objects.size()];
            for (int i = 0; i < sortedObjects.length; i++) {
                sortedObjects[next[objects.positions[i] & 0xff]++] = i;
            }
        }

        private int getShift(int object, int column, int columnEdits) {
            final int group = objects.groups[object];
            if (group == BuildPlan.TAKEN_AWAY) {
                return 0;
            }
            return (group >= 0) ? shifts[group] : ((columnEdits == 0) ? 0 : (getTargetHeight(objects, column, columnEdits) - objects.ground[column]));
        }

        /**
         * Whether something from a neighbouring column hangs over a column.
         */
        private boolean hasSpill(int column) {
            // If the chunk is changed later, that will be added then
            return (exported != null) && (! forLater) && (exported.getHighestNonAirBlock(column & 0xf, column >> 4) > Math.max(getWorldHeight(column), getWaterLevel(column)));
        }

        /**
         * Whether the ground is finished with a slab or layers of snow, where it goes up by less than a block.
         */
        private boolean isHalfStep(int column, int height) {
            return (height >= minHeight) && (height + 1 < maxHeight)
                    && (objects.halfSteps.get(column) || (get(height).isNamed("minecraft:snow_block") && (BlockKind.of(get(height + 1)) == SNOW)));
        }

        private int getWorldHeight(int column) {
            return tile.getIntHeight(((coords.x & 7) << 4) | (column & 0xf), ((coords.y & 7) << 4) | (column >> 4));
        }

        private int getWaterLevel(int column) {
            return tile.getWaterLevel(((coords.x & 7) << 4) | (column & 0xf), ((coords.y & 7) << 4) | (column >> 4));
        }

        private boolean getBit(Layer layer, int column) {
            return tile.getBitLayerValue(layer, ((coords.x & 7) << 4) | (column & 0xf), ((coords.y & 7) << 4) | (column >> 4));
        }

        private void createColumn(int column, int columnEdits, boolean moved) {
            final int x = column & 0xf, z = column >> 4;
            final int oldHeight = objects.ground[column], height = (columnEdits == 0) ? oldHeight : getTargetHeight(objects, column, columnEdits);
            final int exportedHeight = getWorldHeight(column);
            // How far the exported column has to be moved up to match
            exportShift = (columnEdits == 0) ? 0 : (height - exportedHeight);
            this.x = x;
            this.z = z;
            for (int y = minHeight; y < maxHeight; y++) {
                oldBlocks[y - minHeight] = newBlocks[y - minHeight] = existing.getMaterial(x, y, z);
            }
            exportedTop = (exported != null) ? (exported.getHighestNonAirBlock(x, z) + exportShift) : Integer.MIN_VALUE;
            if ((exported == null) && (columnEdits != 0)) {
                return;
            }

            if ((columnEdits & Edits.ALL) != 0) {
                for (int y = minHeight; y < maxHeight; y++) {
                    set(y, getExported(y));
                }
                placeBuilds(column, height);
                store(column);
                return;
            }

            halfStepRemoved = ((columnEdits & (Edits.HEIGHT | Edits.TERRAIN)) != 0) && isHalfStep(column, oldHeight);
            if (halfStepRemoved) {
                // It belonged to the old shape of the ground
                set(oldHeight + 1, "true".equals(get(oldHeight + 1).getProperty("waterlogged")) ? WATER : AIR);
            }

            // The surface of the water, which is anything fluid that touches the ground
            int oldWaterLevel = oldHeight;
            while ((oldWaterLevel + 1 < maxHeight) && (isWater(get(oldWaterLevel + 1)) || BlockKind.isAquatic(get(oldWaterLevel + 1)))) {
                oldWaterLevel++;
            }

            final int waterLevel = ((columnEdits & (Edits.HEIGHT | Edits.WATER)) != 0) ? (getBit(FloodWithLava.INSTANCE, column) ? height : getWaterLevel(column)) : oldWaterLevel;

            // Take away everything that will be put back somewhere else
            final boolean heightEdited = height != oldHeight;
            for (int i = firstObjects[column]; i < firstObjects[column + 1]; i++) {
                if (heightEdited || (getShift(sortedObjects[i], column, columnEdits) != 0)) {
                    final int y = objects.getHeight(sortedObjects[i]);
                    set(y, (y <= oldWaterLevel) ? WATER : AIR);
                }
            }
            takeBuildsAway(column, oldWaterLevel);

            if (columnEdits != 0) {
                createGround(column, columnEdits, oldHeight, height);
                createSurface(column, columnEdits, oldHeight, height, oldWaterLevel);
            }

            // Put everything that moves back
            final boolean plantsSurvive = ((columnEdits & Edits.TERRAIN) == 0) || SOIL.contains(get(height).simpleName) || (! SOIL.contains(oldBlocks[oldHeight - minHeight].simpleName));
            for (int i = firstObjects[column]; i < firstObjects[column + 1]; i++) {
                final int object = sortedObjects[i], shift = getShift(object, column, columnEdits), y = objects.getHeight(object) + shift;
                if (objects.groups[object] == BuildPlan.TAKEN_AWAY) {
                    continue;
                }
                final Material material = scan.materials.get(objects.materials[object]);
                final BlockKind kind = objects.getKind(object);
                final boolean standsAlone = objects.groups[object] < 0;
                if ((kind == PLANT) && standsAlone && ((! plantsSurvive) || ((columnEdits & Edits.WATER) != 0) || heightEdited)) {
                    if ((! plantsSurvive) || ((BlockKind.isAquatic(material) != (y <= waterLevel)) && (! material.simpleName.equals("lily_pad")))) {
                        // It can't live there any more
                        if (! heightEdited) {
                            set(y, (y <= waterLevel) ? WATER : AIR);
                        }
                        continue;
                    }
                }
                if ((! heightEdited) && (shift == 0)) {
                    // Still there
                    continue;
                }
                if ((y >= maxHeight) || ((y <= height) && (kind != BUILDING))) {
                    continue;
                }
                if (canReplace(BlockKind.of(get(y)), kind)) {
                    set(y, material);
                    if ((kind == LOG) && (y > height + 1) && (objects.getHeight(object) == oldHeight + 1)) {
                        // Don't let trunks float above ground that has become uneven
                        for (int below = y - 1; (below > height) && (BlockKind.of(get(below)) != LOG) && (BlockKind.of(get(below)) != BUILDING); below--) {
                            set(below, material);
                        }
                    }
                }
            }

            addFeatures(column, columnEdits, height);
            placeBuilds(column, height);
            store(column);
            if (heightEdited || moved) {
                entityShifts[column] = (short) (height - oldHeight);
                for (int i = firstObjects[column]; i < firstObjects[column + 1]; i++) {
                    final int group = objects.groups[sortedObjects[i]];
                    if ((group >= 0) && scan.groups.get(group).building) {
                        entityShifts[column] = (short) shifts[group];
                        break;
                    }
                }
                entitiesMoved |= entityShifts[column] != 0;
            }
        }

        /**
         * Create a column in which nothing else may be changed.
         */
        private void createBuildColumn(int column) {
            x = column & 0xf;
            z = column >> 4;
            for (int y = minHeight; y < maxHeight; y++) {
                oldBlocks[y - minHeight] = newBlocks[y - minHeight] = existing.getMaterial(x, y, z);
            }
            final int height = objects.ground[column];
            int waterLevel = height;
            while ((waterLevel + 1 < maxHeight) && (isWater(get(waterLevel + 1)) || BlockKind.isAquatic(get(waterLevel + 1)))) {
                waterLevel++;
            }
            takeBuildsAway(column, waterLevel);
            placeBuilds(column, height);
            store(column);
        }

        /**
         * Take away everything that was moved or deleted by the user.
         */
        private void takeBuildsAway(int column, int waterLevel) {
            if (buildChanges != null) {
                Arrays.fill(takenBy, -1);
                buildChanges.visitTaken(column, (level, build, fill) -> {
                    newBlocks[level] = (fill != null) ? fill : ((level + minHeight <= waterLevel) ? WATER : AIR);
                    takenBy[level] = build;
                });
            }
        }

        /**
         * Put down everything that was moved or copied by the user.
         */
        private void placeBuilds(int column, int height) {
            if (buildChanges == null) {
                return;
            }
            buildChanges.visitPlaced(column, (level, material, kind, tree, foot, inGround) -> {
                final int y = level + minHeight;
                if (inGround && ((y <= height) || (BlockKind.of(get(y)) == GROUND))) {
                    set(y, material);
                    if ((kind == BlockKind.AIR) && (y >= height) && (y + 1 < maxHeight) && ((BlockKind.of(get(y + 1)) == PLANT) || (BlockKind.of(get(y + 1)) == SNOW))) {
                        // There is no longer anything below it
                        set(y + 1, AIR);
                    }
                    return;
                } else if (kind == BlockKind.AIR) {
                    // The ground is lower here
                    return;
                }
                final boolean solid = (kind == BUILDING) || (kind == LOG);
                if (((y <= height) && (! solid)) || (tree && (y <= height)) || ((! solid) && (kind != FLUID) && (! canReplace(BlockKind.of(get(y)), kind)))) {
                    return;
                }
                set(y, material);
                if (foot) {
                    // Don't let trunks float above ground that is uneven
                    for (int below = y - 1; (below > height) && (BlockKind.of(get(below)) != LOG) && (BlockKind.of(get(below)) != BUILDING); below--) {
                        set(below, material);
                    }
                }
            });
        }

        private void createGround(int column, int columnEdits, int oldHeight, int height) {
            if ((columnEdits & (Edits.HEIGHT | Edits.TERRAIN)) != 0) {
                for (int y = oldHeight + 1; y <= height; y++) {
                    set(y, getExported(y));
                }
                for (int y = height + 1; y <= oldHeight; y++) {
                    set(y, AIR);
                }
                // What was the surface might now be deeper
                for (int y = Math.max(Math.min(oldHeight, height) - SURFACE_DEPTH + 1, minHeight); y <= Math.min(oldHeight, height); y++) {
                    // Keep caves, but close holes in the surface
                    if ((y == height) || isNaturalGround(get(y))) {
                        set(y, getExported(y));
                    }
                }
            }
            if ((columnEdits & Edits.LAYERS) != 0) {
                final Set<Layer> layers = getLayers(column);
                final boolean customUnderground = layers.stream().anyMatch(layer -> (layer instanceof UndergroundPocketsLayer) || (layer instanceof TunnelLayer));
                final boolean customSurface = layers.stream().anyMatch(layer -> layer instanceof GroundCoverLayer);
                for (int y = minHeight + 1; y <= height; y++) {
                    final Material material = getExported(y), present = get(y);
                    if ((material == present) || (! isNaturalGround(present)) || (present.simpleName.equals("bedrock"))) {
                        continue;
                    }
                    final BlockKind kind = BlockKind.of(material);
                    if ((kind == BlockKind.AIR) || (kind == FLUID) || (kind == BUILDING) || (kind == LOG) || (kind == LEAVES) || (kind == PLANT)) {
                        // A cave, or part of an object that extends into the ground
                        set(y, material);
                    } else if ((y > height - SURFACE_DEPTH) ? customSurface : (customUnderground && (! material.isNamedOneOf("minecraft:stone", "minecraft:deepslate")))) {
                        set(y, material);
                    }
                }
            }
        }

        /**
         * Get the layers in a column, including the ones of which combined layers consist.
         */
        private Set<Layer> getLayers(int column) {
            final Map<Layer, Integer> layers = tile.getLayersAt(((coords.x & 7) << 4) | (column & 0xf), ((coords.y & 7) << 4) | (column >> 4));
            final Set<Layer> result = new HashSet<>();
            final Deque<Layer> queue = new ArrayDeque<>((layers != null) ? layers.keySet() : Collections.emptySet());
            while (! queue.isEmpty()) {
                final Layer layer = queue.remove();
                if (result.add(layer) && (layer instanceof CombinedLayer)) {
                    queue.addAll(((CombinedLayer) layer).getLayers());
                }
            }
            return result;
        }

        /**
         * Create the water, ice and snow on the ground.
         */
        private void createSurface(int column, int columnEdits, int oldHeight, int height, int oldWaterLevel) {
            final Material oldSnow = ((oldHeight + 1 < maxHeight) && (! halfStepRemoved)) ? oldBlocks[oldHeight + 1 - minHeight] : AIR;
            if ((columnEdits & (Edits.HEIGHT | Edits.WATER | Edits.FROST)) != 0) {
                // If only the frost was edited, keep the level that is on the server
                final int waterLevel = Math.min(((columnEdits & (Edits.HEIGHT | Edits.WATER)) != 0) ? getWaterLevel(column) : oldWaterLevel, maxHeight - 1);
                final Material fluid = getBit(FloodWithLava.INSTANCE, column) ? LAVA : WATER;
                final boolean frost = getBit(Frost.INSTANCE, column) && (fluid == WATER);
                for (int y = height + 1; y <= Math.max(waterLevel, Math.max(oldWaterLevel, oldHeight)); y++) {
                    final BlockKind kind = BlockKind.of(get(y));
                    if ((kind != BlockKind.AIR) && (kind != FLUID) && (kind != ICE) && (kind != SNOW)) {
                        continue;
                    }
                    if (y > waterLevel) {
                        set(y, AIR);
                    } else if ((y == waterLevel) && ((columnEdits & Edits.FROST) != 0)) {
                        set(y, frost ? ICE_BLOCK : fluid);
                    } else if ((y == waterLevel) && (y == oldWaterLevel) && (BlockKind.of(oldBlocks[y - minHeight]) == ICE)) {
                        set(y, oldBlocks[y - minHeight]);
                    } else {
                        set(y, fluid);
                    }
                }
                if (height + 1 < maxHeight) {
                    final int y = height + 1;
                    if ((columnEdits & Edits.FROST) != 0) {
                        if ((BlockKind.of(get(y)) == SNOW) || (BlockKind.of(get(y)) == BlockKind.AIR)) {
                            final Material exportedSnow = getExported(y);
                            set(y, (frost && (BlockKind.of(exportedSnow) == SNOW)) ? exportedSnow : AIR);
                        }
                    } else if ((height != oldHeight) && (BlockKind.of(oldSnow) == SNOW) && (BlockKind.of(get(y)) == BlockKind.AIR)) {
                        // The snow stays on the ground
                        set(y, oldSnow);
                    }
                }
            }
        }

        /**
         * Add the trees and other things that were added in WorldPainter.
         */
        private void addFeatures(int column, int columnEdits, int height) {
            if (forLater || (exported == null)) {
                return;
            }
            final boolean edited = (columnEdits & (Edits.LAYERS | Edits.TERRAIN)) != 0;
            // The ground can be higher in WorldPainter if this column is not merged
            for (int y = Math.max(height, getWorldHeight(column) + exportShift) + 1; y <= Math.min(exportedTop, maxHeight - 1); y++) {
                final Material material = getExported(y);
                final BlockKind kind = BlockKind.of(material);
                if ((kind == BlockKind.AIR) || (kind == FLUID) || (kind == ICE) || ((kind == SNOW) && (y == height + 1) && ((columnEdits & Edits.LAYERS) == 0))) {
                    continue;
                } else if ((! edited) && ((kind == PLANT) || (kind == SNOW)) && (y <= height + 3)) {
                    // Belongs to this column, which has not been edited, instead of a neighbouring one
                    continue;
                }
                if (canReplace(BlockKind.of(get(y)), kind)) {
                    set(y, material);
                }
            }
        }

        private boolean canReplace(BlockKind present, BlockKind replacement) {
            switch (present) {
                case AIR:
                case FLUID:
                case ICE:
                    return true;
                case SNOW:
                    return replacement != SNOW;
                case PLANT:
                    return (replacement != PLANT) && (replacement != SNOW);
                case LEAVES:
                    return (replacement == LOG) || (replacement == BUILDING);
                case LOG:
                    return replacement == BUILDING;
                default:
                    return false;
            }
        }

        private Material get(int y) {
            return newBlocks[y - minHeight];
        }

        private void set(int y, Material material) {
            newBlocks[y - minHeight] = material;
            takenBy[y - minHeight] = -1;
        }

        private Material getExported(int y) {
            final int exportedY = Math.max(y - exportShift, minHeight);
            return (exportedY < maxHeight) ? exported.getMaterial(x, exportedY, z) : AIR;
        }

        private void store(int column) {
            for (int y = minHeight; y < maxHeight; y++) {
                final Material oldBlock = oldBlocks[y - minHeight], newBlock = newBlocks[y - minHeight];
                if ((oldBlock != newBlock) && (getNumber(oldBlock) != getNumber(newBlock)) && (! (oldBlock.air && newBlock.air))) {
                    if ((buildChanges != null) && (takenBy[y - minHeight] >= 0) && buildPlan.isMoved(takenBy[y - minHeight])) {
                        // Only once it is in its new location, so that it can't get lost
                        buildPlan.addLater(takenBy[y - minHeight], coords, ((y - minHeight) << 8) | column, getNumber(oldBlock) + 1, getNumber(newBlock));
                        changeCount++;
                    } else {
                        add(column, y, oldBlock, newBlock);
                    }
                }
            }
        }

        private void add(int column, int y, Material oldBlock, Material newBlock) {
            if (changes == positions.length) {
                positions = Arrays.copyOf(positions, changes * 2);
                oldNumbers = Arrays.copyOf(oldNumbers, changes * 2);
                newNumbers = Arrays.copyOf(newNumbers, changes * 2);
            }
            positions[changes] = ((y - minHeight) << 8) | column;
            oldNumbers[changes] = (oldBlock != null) ? (getNumber(oldBlock) + 1) : 0;
            newNumbers[changes++] = getNumber(newBlock);
        }

        /**
         * Find the chests, signs, etc. of which the contents have to be moved.
         */
        private void findBlockEntities() {
            for (TileEntity entity: existing.getTileEntities()) {
                final int column = (entity.getX() & 0xf) | ((entity.getZ() & 0xf) << 4), level = entity.getY() - minHeight;
                final int object = (level >= 0) ? objects.find(column, level) : -1;
                if ((object >= 0) && (objects.groups[object] != BuildPlan.TAKEN_AWAY)) {
                    final int shift = getShift(object, column, (edits != null) ? edits[column] : 0);
                    if ((shift != 0) && (level + shift >= 0) && (level + shift < maxHeight - minHeight)) {
                        blockEntities.add(new int[] {(level << 8) | column, ((level + shift) << 8) | column});
                    }
                }
            }
        }

        private void findBiomes() {
            if ((edits == null) || (exported == null)) {
                return;
            }
            for (int cell = 0; cell < 16; cell++) {
                biomes[cell] = -1;
                for (int i = 0; i < 16; i++) {
                    final int column = ((cell & 3) << 2) | (i & 3) | ((((cell >> 2) << 2) | (i >> 2)) << 4);
                    if ((edits[column] & (Edits.BIOME | Edits.ALL)) != 0) {
                        final String name = exported.getNamedBiome(cell & 3, Math.max(getWorldHeight(column), minHeight) >> 2, cell >> 2);
                        if (name != null) {
                            biomes[cell] = (short) getNumber(name, biomeNumbers, biomeNames);
                            biomesChanged = true;
                        }
                        break;
                    }
                }
            }
        }

        void write(DataOutputStream out) throws IOException {
            final List<int[]> copies = (buildChanges != null) ? buildChanges.copies : Collections.emptyList();
            if ((changes == 0) && (! biomesChanged) && (! entitiesMoved) && copies.isEmpty()) {
                return;
            }
            chunkCount++;
            changeCount += changes;
            out.writeInt(coords.x);
            out.writeInt(coords.y);
            out.writeBoolean(isNew);
            out.writeInt(changes);
            // Not sorted, so the differences can be negative
            int previous = 0;
            for (int i = 0; i < changes; i++) {
                final int difference = positions[i] - previous;
                writeNumber(out, (difference << 1) ^ (difference >> 31));
                previous = positions[i];
                writeNumber(out, oldNumbers[i]);
                writeNumber(out, newNumbers[i]);
            }
            out.writeInt(blockEntities.size());
            for (int[] move: blockEntities) {
                out.writeInt(move[0]);
                out.writeInt(move[1]);
            }
            out.writeBoolean(biomesChanged);
            if (biomesChanged) {
                for (short biome: biomes) {
                    out.writeShort(biome);
                }
            }
            out.writeBoolean(entitiesMoved);
            if (entitiesMoved) {
                for (int column = 0; column < 256; column++) {
                    out.writeShort(entityShifts[column]);
                    out.writeShort(objects.ground[column]);
                }
            }
            if (buildPlan != null) {
                out.writeInt(copies.size());
                for (int[] copy: copies) {
                    out.writeInt(copy[0]);
                    out.writeInt(copy[1]);
                }
                final List<Integer> placedBuilds = (buildChanges != null) ? buildChanges.getPlacedBuilds() : Collections.emptyList();
                out.writeInt(placedBuilds.size());
                for (int build: placedBuilds) {
                    out.writeInt(build);
                }
            }
        }

        private final Point coords;
        private final Chunk existing, exported;
        private final ChunkObjects objects;
        private final byte[] edits;
        private final Tile tile;
        private final int[] firstObjects = new int[257];
        private int[] sortedObjects;
        /** Whether this chunk will be changed later, so that for now only what stands in others should be moved. */
        private final boolean forLater;
        /** Whether nothing may be changed, except for the {@link #buildChanges}. */
        private final boolean fixed;
        private final BuildPlan.ChunkChanges buildChanges;
        private boolean isNew;

        // The current column
        private boolean halfStepRemoved;
        private final Material[] oldBlocks = new Material[maxHeight - minHeight], newBlocks = new Material[maxHeight - minHeight];
        /** The number of the build that was in a location and has been taken away, or -1. */
        private final int[] takenBy = new int[maxHeight - minHeight];
        private int x, z, exportShift, exportedTop;

        // The results
        private int[] positions = new int[1024], oldNumbers = new int[1024], newNumbers = new int[1024];
        private int changes;
        private final List<int[]> blockEntities = new ArrayList<>();
        private final short[] biomes = new short[16];
        private boolean biomesChanged, entitiesMoved;
        private final short[] entityShifts = new short[256];
    }

    private static boolean isWater(Material material) {
        final BlockKind kind = BlockKind.of(material);
        return (kind == FLUID) || (kind == ICE);
    }

    private static boolean isNaturalGround(Material material) {
        final BlockKind kind = BlockKind.of(material);
        return kind == GROUND;
    }

    private static final Material ICE_BLOCK = Material.ICE;
}
