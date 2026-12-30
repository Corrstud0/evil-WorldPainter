package org.pepsoft.worldpainter.sync;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.operations.Highlight;
import org.pepsoft.worldpainter.sync.Builds.*;
import org.pepsoft.worldpainter.sync.ExistingMap.StandingObjects;

import java.awt.*;
import java.util.List;
import java.util.*;
import java.util.function.BooleanSupplier;

import static org.pepsoft.worldpainter.Constants.*;
import static org.pepsoft.worldpainter.sync.Builds.MAX_BLOCKS;
import static org.pepsoft.worldpainter.sync.Builds.isSolid;

/**
 * Finds out what belongs to the building or tree in some location, including what has been moved or copied there.
 */
public final class BuildFinder {
    /**
     * @param dimension The surface of a world that was pulled from a server.
     */
    public BuildFinder(Dimension dimension) {
        this.dimension = dimension;
        existingMap = ExistingMap.get(dimension.getWorld());
        builds = Builds.get(dimension);
    }

    /**
     * Whether nothing has changed since this was created.
     */
    public boolean isCurrent() {
        return (existingMap != null) && existingMap.isCurrent(dimension.getWorld()) && (Builds.get(dimension) == builds);
    }

    /**
     * Find everything that is connected to a block.
     *
     * @param height About how high it is, or {@code null} to use the highest one.
     * @return What it belongs to, or {@code null} if there is nothing there or if it was cancelled.
     */
    public synchronized BuildSelection find(int x, int z, Integer height, BooleanSupplier cancelled) {
        if (existingMap == null) {
            return null;
        }
        long best = Long.MAX_VALUE;
        ChunkView bestChunk = null;
        int bestIndex = -1;
        Build bestBuild = null;
        Placement bestPlacement = null;
        final ChunkView chunk = getChunk(x >> 4, z >> 4);
        final int column = (x & 0xf) | ((z & 0xf) << 4);
        if (chunk != null) {
            final int[] shifts = chunk.tile.getShifts(dimension);
            for (int i = 0; i < chunk.positions.length; i++) {
                if (((chunk.positions[i] & 0xff) == column) && (chunk.groups[i] > 0) && (! chunk.removed.get(i))) {
                    final long distance = getDistance((chunk.positions[i] >> 8) + dimension.getMinHeight() + shifts[chunk.groups[i] - 1], height);
                    if (distance < best) {
                        best = distance;
                        bestChunk = chunk;
                        bestIndex = i;
                    }
                }
            }
        }
        for (Build build: builds.list) {
            for (Placement placement: build.placements) {
                final int sourceX = x - placement.dx, sourceZ = z - placement.dz, sourceColumn = (sourceX & 0xf) | ((sourceZ & 0xf) << 4);
                final ChunkBlocks blocks = build.blocks.getChunk(ObjectGroups.getKey(sourceX >> 4, sourceZ >> 4));
                if (blocks == null) {
                    continue;
                }
                final int offset = dimension.getMinHeight() + build.blocks.getShift(dimension, placement);
                for (int position: blocks.positions) {
                    if (((position & 0xff) == sourceColumn) && (getDistance((position >> 8) + offset, height) <= best)) {
                        // What was put there last is what you see
                        best = getDistance((position >> 8) + offset, height);
                        bestBuild = build;
                        bestPlacement = placement;
                    }
                }
            }
        }
        try {
            if ((height != null) && (best > 1)) {
                return null;
            } else if (bestBuild != null) {
                return createSelection(Collections.singletonList(new BuildSelection.Part(bestBuild.blocks, bestPlacement, bestBuild.blocks, null)), true);
            } else if (bestChunk == null) {
                return null;
            }
            final boolean complete = selectConnected(bestChunk, bestIndex, cancelled);
            final Blocks blocks = cancelled.getAsBoolean() ? null : createBlocks();
            return (blocks != null) ? createSelection(Collections.singletonList(new BuildSelection.Part(null, null, blocks, null)), complete) : null;
        } finally {
            reset();
        }
    }

    private static long getDistance(int height, Integer wantedHeight) {
        return (wantedHeight != null) ? Math.abs(height - wantedHeight) : (Integer.MAX_VALUE - (long) height);
    }

    /**
     * Find everything that was built in an area, and the trees that stand in it.
     *
     * @return What was found, or {@code null} if there is nothing there or if it was cancelled.
     */
    public synchronized BuildSelection find(Rectangle area, BooleanSupplier cancelled) {
        if (existingMap == null) {
            return null;
        }
        final List<BuildSelection.Part> parts = new ArrayList<>();
        boolean complete = true;
        try {
            // Trees can stick out of it
            for (int tileX = (area.x - MARGIN) >> TILE_SIZE_BITS; tileX <= (area.x + area.width - 1 + MARGIN) >> TILE_SIZE_BITS; tileX++) {
                for (int tileZ = (area.y - MARGIN) >> TILE_SIZE_BITS; tileZ <= (area.y + area.height - 1 + MARGIN) >> TILE_SIZE_BITS; tileZ++) {
                    if (cancelled.getAsBoolean()) {
                        return null;
                    }
                    selectArea(tileX, tileZ, area);
                    if (selectedCount > MAX_BLOCKS) {
                        complete = false;
                        break;
                    }
                    trimTiles();
                }
            }
            final Blocks blocks = createBlocks();
            if (blocks != null) {
                parts.add(new BuildSelection.Part(null, null, blocks, null));
            }
        } finally {
            reset();
        }
        for (Build build: builds.list) {
            for (Placement placement: build.placements) {
                final BuildSelection.Part part = selectPart(build, placement, area);
                if (part != null) {
                    parts.add(part);
                }
            }
        }
        return parts.isEmpty() ? null : createSelection(parts, complete);
    }

    private void selectArea(int tileX, int tileZ, Rectangle area) {
        for (int i = 0; i < 64; i++) {
            final int chunkX = (tileX << 3) | (i & 7), chunkZ = (tileZ << 3) | (i >> 3);
            final ChunkView chunk = getChunk(chunkX, chunkZ);
            if (chunk == null) {
                return;
            }
            for (int j = 0; j < chunk.positions.length; j++) {
                final int group = chunk.groups[j] - 1;
                if ((group < 0) || chunk.removed.get(j)) {
                    continue;
                }
                final int[] contacts = chunk.tile.contacts[group];
                // Buildings can be cut in pieces, but trees can't
                final boolean inside = chunk.tile.buildings[group]
                        ? area.contains((chunkX << 4) | (chunk.positions[j] & 0xf), (chunkZ << 4) | ((chunk.positions[j] >> 4) & 0xf))
                        : area.contains(contacts[0], contacts[1]);
                if (inside) {
                    select(chunk, j);
                }
            }
        }
    }

    private BuildSelection.Part selectPart(Build build, Placement placement, Rectangle area) {
        final Rectangle sourceArea = new Rectangle(area.x - placement.dx, area.y - placement.dz, area.width, area.height);
        final Blocks blocks = build.blocks;
        if (! blocks.building) {
            return sourceArea.contains(blocks.contacts[0], blocks.contacts[1]) ? new BuildSelection.Part(blocks, placement, blocks, null) : null;
        }
        final List<ChunkBlocks> inside = new ArrayList<>(), outside = new ArrayList<>();
        for (Point coords: blocks.chunkCoords) {
            final ChunkBlocks chunk = blocks.getChunk(ObjectGroups.getKey(coords.x, coords.y));
            final BitSet selected = new BitSet();
            for (int i = 0; i < chunk.positions.length; i++) {
                if (sourceArea.contains((coords.x << 4) | (chunk.positions[i] & 0xf), (coords.y << 4) | ((chunk.positions[i] >> 4) & 0xf))) {
                    selected.set(i);
                }
            }
            final int count = selected.cardinality();
            if (count > 0) {
                inside.add((count == chunk.positions.length) ? chunk : getPart(chunk, selected));
            }
            if (count < chunk.positions.length) {
                selected.flip(0, chunk.positions.length);
                outside.add((count == 0) ? chunk : getPart(chunk, selected));
            }
        }
        if (inside.isEmpty()) {
            return null;
        } else if (outside.isEmpty()) {
            return new BuildSelection.Part(blocks, placement, blocks, null);
        }
        // Keep the same contacts for both parts, or they might end up at a different height
        return new BuildSelection.Part(blocks, placement, new Blocks(inside, blocks.palette, blocks.contacts, blocks.heights, blocks.floating),
                new Blocks(outside, blocks.palette, blocks.contacts, blocks.heights, blocks.floating));
    }

    private static ChunkBlocks getPart(ChunkBlocks chunk, BitSet selected) {
        final int[] indices = selected.stream().toArray();
        final byte[] kinds = new byte[indices.length];
        for (int i = 0; i < kinds.length; i++) {
            kinds[i] = chunk.kinds[indices[i]];
        }
        return new ChunkBlocks(chunk.x, chunk.z, Arrays.stream(indices).map(i -> chunk.positions[i]).toArray(), Arrays.stream(indices).map(i -> chunk.materials[i]).toArray(), kinds);
    }

    /**
     * Whether something that was selected before is still there, even if other things have changed since.
     */
    public synchronized boolean contains(BuildSelection selection) {
        if (existingMap == null) {
            return false;
        }
        for (BuildSelection.Part part: selection.parts) {
            if (part.placement != null) {
                if (builds.list.stream().noneMatch(build -> (build.blocks == part.source) && build.placements.contains(part.placement))) {
                    return false;
                }
                continue;
            }
            for (Point coords: part.blocks.chunkCoords) {
                final ChunkView chunk = getChunk(coords.x, coords.y);
                final ChunkBlocks blocks = part.blocks.getChunk(ObjectGroups.getKey(coords.x, coords.y));
                for (int i = 0; i < blocks.positions.length; i++) {
                    final int index = (chunk != null) ? Arrays.binarySearch(chunk.positions, blocks.positions[i]) : -1;
                    if ((index < 0) || chunk.removed.get(index) || (! Builds.isSameBlock(existingMap.getName(chunk.materials[index]), part.blocks.palette.get(blocks.materials[i])))) {
                        return false;
                    }
                }
            }
            trimTiles();
        }
        return true;
    }

    /**
     * Select everything that touches a block.
     *
     * @return Whether that is everything. If it is too large this stops halfway.
     */
    private boolean selectConnected(ChunkView startChunk, int start, BooleanSupplier cancelled) {
        if (! isSolid(startChunk.kinds[start])) {
            // For instance the leaves of a tree. Start with what they hang on
            final int group = startChunk.groups[start];
            final long solid = startChunk.findSolid(group);
            if (solid == -1) {
                return true;
            }
            startChunk = chunkList.get((int) (solid >> 32));
            start = (int) solid;
        }
        select(startChunk, start);
        // First what touches, like when it was pulled
        for (int next = 0; next < queueLength; next++) {
            if (selectedCount > MAX_BLOCKS) {
                return false;
            } else if (((next & 0xfff) == 0) && cancelled.getAsBoolean()) {
                return true;
            }
            final ChunkView chunk = chunkList.get((int) (queue[next] >> 32));
            final int position = chunk.positions[(int) queue[next]], x = (chunk.x << 4) | (position & 0xf), z = (chunk.z << 4) | ((position >> 4) & 0xf), level = position >> 8;
            for (int n = 0; n < 27; n++) {
                final int neighbourX = x + n % 3 - 1, neighbourZ = z + n / 3 % 3 - 1;
                final ChunkView neighbour = ((neighbourX >> 4 == chunk.x) && (neighbourZ >> 4 == chunk.z)) ? chunk : getChunk(neighbourX >> 4, neighbourZ >> 4);
                final int index = (neighbour != null) ? neighbour.find(neighbourX, neighbourZ, level + n / 9 - 1) : -1;
                if ((index >= 0) && isSolid(neighbour.kinds[index])) {
                    select(neighbour, index);
                }
            }
        }
        // And then everything that hangs on it
        for (int next = 0; next < queueLength; next++) {
            if (selectedCount > MAX_BLOCKS) {
                return false;
            } else if (((next & 0xfff) == 0) && cancelled.getAsBoolean()) {
                return true;
            }
            final ChunkView chunk = chunkList.get((int) (queue[next] >> 32));
            final int block = (int) queue[next], position = chunk.positions[block], x = (chunk.x << 4) | (position & 0xf), z = (chunk.z << 4) | ((position >> 4) & 0xf), level = position >> 8;
            for (int direction = 0; direction < 6; direction++) {
                final int neighbourX = x + DX[direction], neighbourZ = z + DZ[direction];
                final ChunkView neighbour = ((neighbourX >> 4 == chunk.x) && (neighbourZ >> 4 == chunk.z)) ? chunk : getChunk(neighbourX >> 4, neighbourZ >> 4);
                final int index = (neighbour != null) ? neighbour.find(neighbourX, neighbourZ, level + DY[direction]) : -1;
                if ((index >= 0) && (! isSolid(neighbour.kinds[index])) && (neighbour.groups[index] > 0)
                        && ((neighbour.tile == chunk.tile) ? (neighbour.groups[index] == chunk.groups[block])
                            // The numbers are different on every tile
                            : Arrays.equals(neighbour.tile.contacts[neighbour.groups[index] - 1], chunk.tile.contacts[chunk.groups[block] - 1]))) {
                    select(neighbour, index);
                }
            }
        }
        return true;
    }

    private void select(ChunkView chunk, int index) {
        if (chunk.removed.get(index) || chunk.selected.get(index)) {
            return;
        }
        chunk.selected.set(index);
        selectedCount++;
        if (queueLength == queue.length) {
            queue = Arrays.copyOf(queue, queueLength * 2);
        }
        queue[queueLength++] = ((long) chunk.number << 32) | index;
    }

    /**
     * Get everything that has been selected on the server.
     */
    private Blocks createBlocks() {
        if (selectedCount == 0) {
            return null;
        }
        final List<ChunkBlocks> chunks = new ArrayList<>();
        final List<String> palette = new ArrayList<>();
        final Map<Integer, Integer> numbers = new HashMap<>();
        // Where it stands on the ground
        final List<int[]> contacts = new ArrayList<>();
        int lowest = Integer.MAX_VALUE;
        final List<ChunkView> views = new ArrayList<>();
        for (ChunkView view: chunkList) {
            if (! view.selected.isEmpty()) {
                views.add(view);
            }
        }
        // Always the same order, so that the same selection can be recognised
        views.sort(Comparator.<ChunkView>comparingInt(view -> view.z).thenComparingInt(view -> view.x));
        for (ChunkView view: views) {
            final int size = view.selected.cardinality();
            final ChunkBlocks chunk = new ChunkBlocks(view.x, view.z, new int[size], new int[size], new byte[size]);
            int count = 0;
            for (int i = view.selected.nextSetBit(0); i >= 0; i = view.selected.nextSetBit(i + 1)) {
                chunk.positions[count] = view.positions[i];
                chunk.kinds[count] = view.kinds[i];
                chunk.materials[count++] = numbers.computeIfAbsent(view.materials[i], key -> {
                    palette.add(existingMap.getName(key));
                    return palette.size() - 1;
                });
                if (isSolid(view.kinds[i])) {
                    lowest = Math.min(lowest, view.positions[i] >> 8);
                }
            }
            chunks.add(chunk);
        }
        for (int floating = 0; (floating < 2) && contacts.isEmpty(); floating++) {
            for (ChunkBlocks chunk: chunks) {
                final ExistingMap.Landscape landscape = existingMap.getLandscape(chunk.x >> 3, chunk.z >> 3);
                if (landscape == null) {
                    continue;
                }
                for (int i = 0; i < chunk.positions.length; i++) {
                    final int position = chunk.positions[i], index = ExistingMap.getIndex((chunk.x & 7) | ((chunk.z & 7) << 3), position & 0xff);
                    final int ground = landscape.heights[index];
                    if (isSolid(chunk.kinds[i]) && ((floating == 0) ? ((position >> 8) + dimension.getMinHeight() == ground + 1) : (position >> 8 == lowest))) {
                        contacts.add(new int[] {(chunk.x << 4) | (position & 0xf), (chunk.z << 4) | ((position >> 4) & 0xf), (floating == 0) ? ground : Math.max(ground, landscape.getWaterLevel(index)), floating});
                    }
                }
            }
        }
        if (contacts.isEmpty()) {
            // Should not be possible, unless the world is damaged
            return null;
        }
        // A sample is enough for large buildings
        final int count = Math.min(contacts.size(), MAX_CONTACTS);
        final int[] coords = new int[count * 2], heights = new int[count];
        for (int i = 0; i < count; i++) {
            final int[] contact = contacts.get((int) ((long) i * contacts.size() / count));
            coords[i * 2] = contact[0];
            coords[i * 2 + 1] = contact[1];
            heights[i] = contact[2];
        }
        return new Blocks(chunks, palette, coords, heights, contacts.get(0)[3] == 1);
    }

    private BuildSelection createSelection(List<BuildSelection.Part> parts, boolean complete) {
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE, count = 0, lowest = Integer.MAX_VALUE, highest = Integer.MIN_VALUE;
        for (int pass = 0; ; pass++) {
            final int width = maxX - minX + 1, stride = (pass > 0) ? Highlight.getStride(width) : 0;
            final int[] bits = (pass > 0) ? new int[stride * (maxZ - minZ + 1)] : null;
            for (BuildSelection.Part part: parts) {
                final int dx = (part.placement != null) ? part.placement.dx : 0, dz = (part.placement != null) ? part.placement.dz : 0;
                if (pass == 0) {
                    final int shift = (part.placement != null) ? part.blocks.getShift(dimension, part.placement) : 0;
                    count += part.blocks.count;
                    lowest = Math.min(lowest, part.blocks.lowest + shift);
                    highest = Math.max(highest, part.blocks.highest + shift);
                }
                for (Point coords: part.blocks.chunkCoords) {
                    for (int position: part.blocks.getChunk(ObjectGroups.getKey(coords.x, coords.y)).positions) {
                        final int x = ((coords.x << 4) | (position & 0xf)) + dx, z = ((coords.y << 4) | ((position >> 4) & 0xf)) + dz;
                        if (pass == 0) {
                            minX = Math.min(minX, x);
                            minZ = Math.min(minZ, z);
                            maxX = Math.max(maxX, x);
                            maxZ = Math.max(maxZ, z);
                        } else {
                            bits[(z - minZ) * stride + ((x - minX) >> 5)] |= 1 << ((x - minX) & 31);
                        }
                    }
                }
            }
            if (pass > 0) {
                return new BuildSelection(parts, new Highlight(minX, minZ, width, maxZ - minZ + 1, bits, complete ? Highlight.Style.AREA : Highlight.Style.PROBLEM), count, highest - lowest + 1, complete);
            }
        }
    }

    private ChunkView getChunk(int x, int z) {
        final long tileKey = ObjectGroups.getKey(x >> 3, z >> 3);
        ChunkView[] tile = tiles.get(tileKey);
        if (tile == null) {
            tile = NO_CHUNKS;
            final StandingObjects objects = existingMap.getObjects(x >> 3, z >> 3);
            if (objects != null) {
                tile = new ChunkView[64];
                for (int i = 0; i < 64; i++) {
                    tile[i] = new ChunkView(objects, i, chunkList.size());
                    chunkList.add(tile[i]);
                }
            }
            tiles.put(tileKey, tile);
        }
        return (tile != NO_CHUNKS) ? tile[(x & 7) | ((z & 7) << 3)] : null;
    }

    /**
     * Forget the tiles on which nothing is selected, if there are a lot of them.
     */
    private void trimTiles() {
        if (tiles.size() > MAX_TILES) {
            tiles.values().removeIf(tile -> {
                for (ChunkView chunk: tile) {
                    if (! chunk.selected.isEmpty()) {
                        return false;
                    }
                }
                for (ChunkView chunk: tile) {
                    chunk.forget();
                }
                return true;
            });
        }
    }

    private void reset() {
        queue = new long[1024];
        queueLength = 0;
        selectedCount = 0;
        if (tiles.size() > MAX_TILES) {
            tiles.clear();
            chunkList.clear();
        } else {
            // They will probably be needed again when the mouse moves
            chunkList.forEach(chunk -> chunk.selected.clear());
        }
    }

    private final Dimension dimension;
    private final ExistingMap existingMap;
    private final Builds builds;
    private final Map<Long, ChunkView[]> tiles = new HashMap<>();
    private final List<ChunkView> chunkList = new ArrayList<>();
    /** The selected blocks in the order in which they were found: the number of the chunk and of the block. */
    private long[] queue = new long[1024];
    private int queueLength, selectedCount;

    private static final int MARGIN = 32, MAX_TILES = 4, MAX_CONTACTS = 32;
    private static final int[] DX = {1, -1, 0, 0, 0, 0}, DZ = {0, 0, 1, -1, 0, 0}, DY = {0, 0, 0, 0, 1, -1};
    private static final ChunkView[] NO_CHUNKS = {};

    /**
     * What stands in one chunk on the server.
     */
    private final class ChunkView {
        ChunkView(StandingObjects tile, int chunk, int number) {
            this.tile = tile;
            this.number = number;
            x = (tile.x << 3) | (chunk & 7);
            z = (tile.y << 3) | (chunk >> 3);
            positions = tile.positions[chunk];
            materials = tile.materials[chunk];
            kinds = tile.kinds[chunk];
            groups = tile.groups[chunk];
            final Removed removedBlocks = builds.getRemoved(x, z);
            if (removedBlocks != null) {
                for (int i = 0; i < positions.length; i++) {
                    if (removedBlocks.contains(positions[i], existingMap.getName(materials[i]))) {
                        removed.set(i);
                    }
                }
            }
        }

        int find(int x, int z, int level) {
            return (level >= 0) ? Arrays.binarySearch(positions, (level << 8) | ((z & 0xf) << 4) | (x & 0xf)) : -1;
        }

        /**
         * Find a trunk or construction that belongs to a group on this tile.
         *
         * @return The number of the chunk and of the block, or -1 if there is none.
         */
        long findSolid(int group) {
            for (int i = 0; i < 64; i++) {
                final ChunkView chunk = getChunk((tile.x << 3) | (i & 7), (tile.y << 3) | (i >> 3));
                for (int j = 0; j < chunk.positions.length; j++) {
                    if ((chunk.groups[j] == group) && isSolid(chunk.kinds[j]) && (! chunk.removed.get(j))) {
                        return ((long) chunk.number << 32) | j;
                    }
                }
            }
            // It stands on another tile
            final int[] contacts = tile.contacts[group - 1];
            for (int i = 0; i < contacts.length; i += 2) {
                final ChunkView chunk = getChunk(contacts[i] >> 4, contacts[i + 1] >> 4);
                for (int j = 0; (chunk != null) && (j < chunk.positions.length); j++) {
                    if (((chunk.positions[j] & 0xff) == ((contacts[i] & 0xf) | ((contacts[i + 1] & 0xf) << 4))) && isSolid(chunk.kinds[j]) && (! chunk.removed.get(j))
                            && Arrays.equals(chunk.tile.contacts[chunk.groups[j] - 1], contacts)) {
                        return ((long) chunk.number << 32) | j;
                    }
                }
            }
            return -1;
        }

        void forget() {
            positions = materials = groups = new int[0];
            kinds = new byte[0];
            tile = null;
        }

        final int x, z, number;
        StandingObjects tile;
        int[] positions, materials, groups;
        byte[] kinds;
        final BitSet removed = new BitSet(), selected = new BitSet();
    }
}
