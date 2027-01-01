package org.pepsoft.worldpainter.sync;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.operations.Highlight;
import org.pepsoft.worldpainter.sync.Builds.*;
import org.pepsoft.worldpainter.sync.Cellar.ChunkCellar;
import org.pepsoft.worldpainter.sync.ExistingMap.StandingObjects;

import java.awt.*;
import java.util.List;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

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
                final int sourceX = placement.getSourceX(x, z), sourceZ = placement.getSourceZ(x, z), sourceColumn = (sourceX & 0xf) | ((sourceZ & 0xf) << 4);
                final ChunkBlocks blocks = build.blocks.getChunk(ObjectGroups.getKey(sourceX >> 4, sourceZ >> 4));
                if (blocks == null) {
                    continue;
                }
                final int offset = dimension.getMinHeight() + build.blocks.getShift(dimension, builds, placement);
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
            final Blocks blocks = cancelled.getAsBoolean() ? null : createBlocks(null);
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
            final Blocks blocks = createBlocks(area);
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
        final Rectangle sourceArea = placement.getSourceArea(area);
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
                inside.add((count == chunk.positions.length) ? chunk : chunk.getPart(selected));
            }
            if (count < chunk.positions.length) {
                selected.flip(0, chunk.positions.length);
                outside.add((count == 0) ? chunk : chunk.getPart(selected));
            }
        }
        if (inside.isEmpty()) {
            return null;
        } else if (outside.isEmpty()) {
            return new BuildSelection.Part(blocks, placement, blocks, null);
        }
        // Keep the same contacts for both parts, or they might end up at a different height
        return new BuildSelection.Part(blocks, placement, new Blocks(inside, blocks.palette, blocks.contacts, blocks.heights, blocks.floating, getPart(blocks.cellar, inside, (x, z) -> sourceArea.contains(x, z))),
                new Blocks(outside, blocks.palette, blocks.contacts, blocks.heights, blocks.floating, getPart(blocks.cellar, outside, (x, z) -> ! sourceArea.contains(x, z))));
    }

    private static Cellar getPart(Cellar cellar, List<ChunkBlocks> chunks, Cellar.ColumnFilter filter) {
        if (cellar == null) {
            return null;
        }
        final Set<Long> keys = new HashSet<>();
        chunks.forEach(chunk -> keys.add(ObjectGroups.getKey(chunk.x, chunk.z)));
        return cellar.getPart((x, z) -> filter.test(x, z) && keys.contains(ObjectGroups.getKey(x >> 4, z >> 4)));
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
                final Map<Integer, Integer> rooms = (part.blocks.cellar != null) ? getRooms(coords.x, coords.y) : Collections.emptyMap();
                for (int i = 0; i < blocks.positions.length; i++) {
                    final int index = (chunk != null) ? Arrays.binarySearch(chunk.positions, blocks.positions[i]) : -1;
                    if ((index < 0) && (part.blocks.cellar != null)) {
                        final Integer material = rooms.get(blocks.positions[i]);
                        if ((material != null) && (material >= 0) && Builds.isSameBlock(existingMap.getName(material), part.blocks.palette.get(blocks.materials[i]))) {
                            continue;
                        }
                    }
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
     *
     * @param area Where to look, or {@code null} for everywhere.
     */
    private Blocks createBlocks(Rectangle area) {
        if (selectedCount == 0) {
            return null;
        }
        final Map<Long, TreeMap<Integer, Integer>> rooms = new HashMap<>();
        final Cellar cellar = findCellar(area, rooms);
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
            final TreeMap<Integer, Integer> room = rooms.remove(ObjectGroups.getKey(view.x, view.z));
            chunks.add((room != null) ? addRoom(chunk, room, numbers, palette) : chunk);
        }
        // Rooms can extend to where nothing stands on the ground
        rooms.forEach((key, room) -> chunks.add(addRoom(new ChunkBlocks((int) (key >> 32), (int) (long) key, new int[0], new int[0], new byte[0]), room, numbers, palette)));
        for (int floating = 0; (floating < 2) && contacts.isEmpty(); floating++) {
            for (ChunkBlocks chunk: chunks) {
                final ExistingMap.Landscape landscape = existingMap.getLandscape(chunk.x >> 3, chunk.z >> 3);
                if (landscape == null) {
                    continue;
                }
                for (int i = 0; i < chunk.positions.length; i++) {
                    final int position = chunk.positions[i], index = ExistingMap.getIndex((chunk.x & 7) | ((chunk.z & 7) << 3), position & 0xff);
                    final int ground = landscape.heights[index];
                    final int rise = (cellar != null) ? cellar.getRise((chunk.x << 4) | (position & 0xf), (chunk.z << 4) | ((position >> 4) & 0xf)) : 0;
                    if (isSolid(chunk.kinds[i]) && ((floating == 0) ? ((position >> 8) + dimension.getMinHeight() == ground + 1) : (position >> 8 == lowest))) {
                        contacts.add(new int[] {(chunk.x << 4) | (position & 0xf), (chunk.z << 4) | ((position >> 4) & 0xf), (floating == 0) ? (ground + rise) : Math.max(ground, landscape.getWaterLevel(index)), floating});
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
        return new Blocks(chunks, palette, coords, heights, contacts.get(0)[3] == 1, cellar);
    }

    /**
     * @param room Per position the number of the material, or -1 if there is nothing there.
     */
    private ChunkBlocks addRoom(ChunkBlocks chunk, TreeMap<Integer, Integer> room, Map<Integer, Integer> numbers, List<String> palette) {
        final TreeMap<Integer, int[]> blocks = new TreeMap<>();
        for (int i = 0; i < chunk.positions.length; i++) {
            blocks.put(chunk.positions[i], new int[] {chunk.materials[i], chunk.kinds[i]});
        }
        room.forEach((position, material) -> {
            if (material >= 0) {
                blocks.put(position, new int[] {numbers.computeIfAbsent(material, key -> {
                    palette.add(existingMap.getName(key));
                    return palette.size() - 1;
                }), BlockKind.BUILDING.ordinal()});
            }
        });
        final ChunkBlocks result = new ChunkBlocks(chunk.x, chunk.z, new int[blocks.size()], new int[blocks.size()], new byte[blocks.size()]);
        int count = 0;
        for (Map.Entry<Integer, int[]> entry: blocks.entrySet()) {
            result.positions[count] = entry.getKey();
            result.materials[count] = entry.getValue()[0];
            result.kinds[count++] = (byte) entry.getValue()[1];
        }
        return result;
    }

    /**
     * Find out whether the selected blocks stand in a hole in the ground, and also select everything else that is in it.
     * That is the case if the ground below them is lower than all around it, and they are at about the same height as
     * the ground around it.
     *
     * @param area  Where to look, or {@code null} for everywhere.
     * @param rooms What is in the rooms in the ground that are connected to it will be added to this, per chunk and position.
     *              It is -1 for what is open.
     * @return {@code null} if there is no hole.
     */
    private Cellar findCellar(Rectangle area, Map<Long, TreeMap<Integer, Integer>> rooms) {
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        final List<ChunkView> views = new ArrayList<>();
        for (ChunkView view: chunkList) {
            boolean found = false;
            for (int i = view.selected.nextSetBit(0); i >= 0; i = view.selected.nextSetBit(i + 1)) {
                if (view.kinds[i] == BlockKind.BUILDING.ordinal()) {
                    final int x = (view.x << 4) | (view.positions[i] & 0xf), z = (view.z << 4) | ((view.positions[i] >> 4) & 0xf);
                    minX = Math.min(minX, x);
                    minZ = Math.min(minZ, z);
                    maxX = Math.max(maxX, x);
                    maxZ = Math.max(maxZ, z);
                    found = true;
                }
            }
            if (found) {
                views.add(view);
            }
        }
        if (views.isEmpty()) {
            return null;
        }
        minX -= RIM;
        minZ -= RIM;
        final int width = maxX + RIM - minX + 1, depth = maxZ + RIM - minZ + 1;
        if ((long) width * depth > MAX_CELLAR_AREA) {
            return null;
        }
        final Ground ground = new Ground(minX, minZ, width, depth);
        // The levels at which there is something close to the surface
        final BitSet covered = new BitSet(), flush = new BitSet();
        for (ChunkView view: views) {
            for (int i = view.selected.nextSetBit(0); i >= 0; i = view.selected.nextSetBit(i + 1)) {
                if (isSolid(view.kinds[i])) {
                    final int index = ((view.x << 4) | (view.positions[i] & 0xf)) - minX + (((view.z << 4) | ((view.positions[i] >> 4) & 0xf)) - minZ) * width;
                    final int height = (view.positions[i] >> 8) - ground.surfaces[index];
                    if (Math.abs(height) <= 1) {
                        covered.set(index);
                        if (height == 0) {
                            flush.set(index);
                        }
                    }
                }
            }
        }
        final BitSet hole = ground.findHoles(covered, flush);
        final List<ChunkCellar> chunks = new ArrayList<>();
        for (ChunkView view: views) {
            final int[] indices = IntStream.range(0, 256).filter(column -> {
                final int x = (view.x << 4) | (column & 0xf), z = (view.z << 4) | (column >> 4);
                return (x >= ground.x) && (x < ground.x + width) && (z >= ground.z) && (z < ground.z + depth) && hole.get(x - ground.x + (z - ground.z) * width) && ((area == null) || area.contains(x, z));
            }).toArray();
            if (indices.length == 0) {
                continue;
            }
            final int[] grounds = new int[indices.length], surfaces = new int[indices.length], rimX = new int[indices.length], rimZ = new int[indices.length];
            for (int i = 0; i < indices.length; i++) {
                final int index = ((view.x << 4) | (indices[i] & 0xf)) - ground.x + (((view.z << 4) | (indices[i] >> 4)) - ground.z) * width;
                grounds[i] = ground.grounds[index];
                surfaces[i] = ground.surfaces[index];
                rimX[i] = ground.x + ground.origins[index] % width;
                rimZ[i] = ground.z + ground.origins[index] / width;
            }
            final ChunkCellar chunk = new ChunkCellar(view.x, view.z, indices, grounds, surfaces, rimX, rimZ, new int[0]);
            // Also what is not attached to the rest, like a chest on the floor
            final BitSet present = new BitSet();
            for (int i = 0; i < view.positions.length; i++) {
                if ((! view.removed.get(i)) && chunk.contains(view.positions[i])) {
                    select(view, i);
                    present.set(view.positions[i]);
                }
            }
            final IntStream.Builder open = IntStream.builder();
            for (int i = 0; i < indices.length; i++) {
                for (int level = grounds[i] + 1; level <= surfaces[i]; level++) {
                    if (! present.get((level << 8) | indices[i])) {
                        open.add((level << 8) | indices[i]);
                    }
                }
            }
            chunks.add(new ChunkCellar(view.x, view.z, indices, grounds, surfaces, rimX, rimZ, open.build().sorted().toArray()));
        }
        if (chunks.isEmpty()) {
            return null;
        }
        findRooms(chunks, area, rooms);
        rooms.forEach((key, room) -> addRoom(chunks, (int) (key >> 32), (int) (long) key, room));
        return new Cellar(chunks, true);
    }

    /**
     * Find the rooms that are connected to a hole.
     */
    private void findRooms(List<ChunkCellar> chunks, Rectangle area, Map<Long, TreeMap<Integer, Integer>> rooms) {
        final Map<Long, Map<Integer, Integer>> available = new HashMap<>();
        final Deque<int[]> queue = new ArrayDeque<>();
        for (ChunkCellar chunk: chunks) {
            for (int i = 0; i < chunk.columns.length; i++) {
                for (int level = chunk.grounds[i] + 1; level <= chunk.surfaces[i]; level++) {
                    queue.add(new int[] {(chunk.x << 4) | (chunk.columns[i] & 0xf), (chunk.z << 4) | (chunk.columns[i] >> 4), level});
                }
            }
        }
        while (! queue.isEmpty()) {
            final int[] block = queue.remove();
            for (int n = 0; n < 27; n++) {
                final int dx = n % 3 - 1, dz = n / 3 % 3 - 1, x = block[0] + dx, z = block[1] + dz, level = block[2] + n / 9 - 1;
                final long key = ObjectGroups.getKey(x >> 4, z >> 4);
                final Map<Integer, Integer> chunk = available.computeIfAbsent(key, k -> getRooms(x >> 4, z >> 4));
                final int position = (level << 8) | ((z & 0xf) << 4) | (x & 0xf);
                final Integer material = chunk.get(position);
                // What is open has to be connected by its sides
                if ((material == null) || ((material < 0) && (Math.abs(dx) + Math.abs(dz) + Math.abs(level - block[2]) != 1)) || ((area != null) && (! area.contains(x, z)))) {
                    continue;
                }
                chunk.remove(position);
                rooms.computeIfAbsent(key, k -> new TreeMap<>()).put(position, material);
                queue.add(new int[] {x, z, level});
            }
        }
    }

    private Map<Integer, Integer> getRooms(int chunkX, int chunkZ) {
        final int[][][] tile = roomTiles.computeIfAbsent(ObjectGroups.getKey(chunkX >> 3, chunkZ >> 3), key -> Optional.ofNullable(existingMap.getRooms(chunkX >> 3, chunkZ >> 3))).orElse(null);
        final Map<Integer, Integer> result = new HashMap<>();
        if (tile != null) {
            final int[][] chunk = tile[(chunkX & 7) | ((chunkZ & 7) << 3)];
            for (int i = 0; i < chunk[0].length; i++) {
                result.put(chunk[0][i], chunk[1][i]);
            }
        }
        return result;
    }

    /**
     * Add the columns of a room to the ones of the holes.
     */
    private void addRoom(List<ChunkCellar> chunks, int chunkX, int chunkZ, TreeMap<Integer, Integer> room) {
        final ChunkCellar present = chunks.stream().filter(chunk -> (chunk.x == chunkX) && (chunk.z == chunkZ)).findFirst().orElse(null);
        chunks.remove(present);
        final TreeMap<Integer, int[]> columns = new TreeMap<>();
        for (int i = 0; (present != null) && (i < present.columns.length); i++) {
            columns.put(present.columns[i], new int[] {present.grounds[i], present.surfaces[i], present.rimX[i], present.rimZ[i]});
        }
        final ExistingMap.Landscape landscape = existingMap.getLandscape(chunkX >> 3, chunkZ >> 3);
        for (int position: room.keySet()) {
            columns.computeIfAbsent(position & 0xff, column -> {
                final int ground = landscape.heights[ExistingMap.getIndex((chunkX & 7) | ((chunkZ & 7) << 3), column)] - dimension.getMinHeight();
                return new int[] {ground, ground, (chunkX << 4) | (column & 0xf), (chunkZ << 4) | (column >> 4)};
            });
        }
        final int[][] values = columns.values().toArray(new int[0][]);
        chunks.add(new ChunkCellar(chunkX, chunkZ, columns.keySet().stream().mapToInt(column -> column).toArray(),
                Arrays.stream(values).mapToInt(value -> value[0]).toArray(), Arrays.stream(values).mapToInt(value -> value[1]).toArray(),
                Arrays.stream(values).mapToInt(value -> value[2]).toArray(), Arrays.stream(values).mapToInt(value -> value[3]).toArray(),
                IntStream.concat((present != null) ? Arrays.stream(present.open) : IntStream.empty(), room.entrySet().stream().filter(entry -> entry.getValue() < 0).mapToInt(Map.Entry::getKey)).sorted().distinct().toArray()));
    }

    private BuildSelection createSelection(List<BuildSelection.Part> parts, boolean complete) {
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE, count = 0, lowest = Integer.MAX_VALUE, highest = Integer.MIN_VALUE;
        for (int pass = 0; ; pass++) {
            final int width = maxX - minX + 1, stride = (pass > 0) ? Highlight.getStride(width) : 0;
            final int[] bits = (pass > 0) ? new int[stride * (maxZ - minZ + 1)] : null;
            for (BuildSelection.Part part: parts) {
                final Placement placement = (part.placement != null) ? part.placement : Placement.ORIGINAL;
                if (pass == 0) {
                    final int shift = (part.placement != null) ? part.blocks.getShift(dimension, builds, part.placement) : 0;
                    count += part.blocks.count;
                    lowest = Math.min(lowest, part.blocks.lowest + shift);
                    highest = Math.max(highest, part.blocks.highest + shift);
                }
                for (Point coords: part.blocks.chunkCoords) {
                    for (int position: part.blocks.getChunk(ObjectGroups.getKey(coords.x, coords.y)).positions) {
                        final int sourceX = (coords.x << 4) | (position & 0xf), sourceZ = (coords.y << 4) | ((position >> 4) & 0xf);
                        final int x = placement.getX(sourceX, sourceZ), z = placement.getZ(sourceX, sourceZ);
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
    private final Map<Long, Optional<int[][][]>> roomTiles = new HashMap<>();
    private final List<ChunkView> chunkList = new ArrayList<>();
    /** The selected blocks in the order in which they were found: the number of the chunk and of the block. */
    private long[] queue = new long[1024];
    private int queueLength, selectedCount;

    /** How far around a build to look at the ground, and how large it may be to look for a cellar. */
    private static final int RIM = 2, MAX_CELLAR_AREA = 4_000_000, MAX_CELLAR_DEPTH = 64;
    private static final int MARGIN = 32, MAX_TILES = 4, MAX_CONTACTS = 32;
    private static final int[] DX = {1, -1, 0, 0, 0, 0}, DZ = {0, 0, 1, -1, 0, 0}, DY = {0, 0, 0, 0, 1, -1};
    private static final ChunkView[] NO_CHUNKS = {};

    /**
     * The ground around and below something on the server, and how high it would be if all of the holes in it were filled.
     */
    private final class Ground {
        Ground(int x, int z, int width, int depth) {
            this.x = x;
            this.z = z;
            this.width = width;
            this.depth = depth;
            final int size = width * depth, minHeight = dimension.getMinHeight(), levels = dimension.getMaxHeight() - minHeight + 1;
            grounds = new int[size];
            Arrays.fill(grounds, -1);
            for (int tileX = x >> TILE_SIZE_BITS; tileX <= (x + width - 1) >> TILE_SIZE_BITS; tileX++) {
                for (int tileZ = z >> TILE_SIZE_BITS; tileZ <= (z + depth - 1) >> TILE_SIZE_BITS; tileZ++) {
                    final ExistingMap.Landscape landscape = existingMap.getLandscape(tileX, tileZ);
                    if (landscape == null) {
                        continue;
                    }
                    for (int worldZ = Math.max(z, tileZ << TILE_SIZE_BITS); worldZ < Math.min(z + depth, (tileZ + 1) << TILE_SIZE_BITS); worldZ++) {
                        for (int worldX = Math.max(x, tileX << TILE_SIZE_BITS); worldX < Math.min(x + width, (tileX + 1) << TILE_SIZE_BITS); worldX++) {
                            final int tileIndex = (worldX & TILE_SIZE_MASK) | ((worldZ & TILE_SIZE_MASK) << TILE_SIZE_BITS), index = worldX - x + (worldZ - z) * width;
                            if (landscape.isPresent(tileIndex)) {
                                grounds[index] = Math.max(-1, Math.min(landscape.heights[tileIndex] - minHeight, levels - 2));
                                if (landscape.getWaterLevel(tileIndex) > landscape.heights[tileIndex]) {
                                    wet.set(index);
                                }
                            }
                        }
                    }
                }
            }
            // Like water that rises from the edges: the lowest place first. The levels are one higher, because of the -1
            surfaces = new int[size];
            origins = new int[size];
            Arrays.fill(surfaces, Integer.MIN_VALUE);
            final int[] first = new int[levels], next = new int[size];
            Arrays.fill(first, -1);
            for (int i = 0; i < size; i++) {
                if ((i % width == 0) || (i % width == width - 1) || (i < width) || (i >= size - width)) {
                    surfaces[i] = grounds[i];
                    origins[i] = i;
                    next[i] = first[grounds[i] + 1];
                    first[grounds[i] + 1] = i;
                }
            }
            for (int level = 0; level < levels; level++) {
                while (first[level] >= 0) {
                    final int index = first[level];
                    first[level] = next[index];
                    for (int direction = 0; direction < 4; direction++) {
                        final int neighbour = getNeighbour(index, direction);
                        if ((neighbour >= 0) && (surfaces[neighbour] == Integer.MIN_VALUE)) {
                            surfaces[neighbour] = Math.max(grounds[neighbour], surfaces[index]);
                            origins[neighbour] = (surfaces[neighbour] > grounds[neighbour]) ? origins[index] : neighbour;
                            next[neighbour] = first[surfaces[neighbour] + 1];
                            first[surfaces[neighbour] + 1] = neighbour;
                        }
                    }
                }
            }
        }

        private int getNeighbour(int index, int direction) {
            final int column = index % width + DX[direction], row = index / width + DZ[direction];
            return ((column >= 0) && (column < width) && (row >= 0) && (row < depth)) ? (column + row * width) : -1;
        }

        /**
         * Find the holes that belong to what stands there, rather than to the landscape.
         *
         * @param covered The columns in which there is something at most one block above or below the surface.
         * @param flush   The columns in which there is something at the surface itself.
         */
        BitSet findHoles(BitSet covered, BitSet flush) {
            final BitSet result = new BitSet(), visited = new BitSet();
            final int[] queue = new int[surfaces.length];
            for (int start = 0; start < surfaces.length; start++) {
                final int height = surfaces[start] - grounds[start];
                if (height < 2) {
                    // Perhaps a floor or a wall that starts in the ground
                    result.set(start, (height == 1) && flush.get(start) && (! wet.get(start)));
                    continue;
                } else if (visited.get(start)) {
                    continue;
                }
                int length = 0, coveredCount = 0, wetCount = 0, deepest = 0;
                queue[length++] = start;
                visited.set(start);
                for (int i = 0; i < length; i++) {
                    final int index = queue[i];
                    coveredCount += covered.get(index) ? 1 : 0;
                    wetCount += wet.get(index) ? 1 : 0;
                    deepest = Math.max(deepest, surfaces[index] - grounds[index]);
                    for (int direction = 0; direction < 4; direction++) {
                        final int neighbour = getNeighbour(index, direction);
                        if ((neighbour >= 0) && (! visited.get(neighbour)) && (surfaces[neighbour] - grounds[neighbour] >= 2)) {
                            visited.set(neighbour);
                            queue[length++] = neighbour;
                        }
                    }
                }
                if ((coveredCount * 2 >= length) && (wetCount * 2 < length) && (deepest <= MAX_CELLAR_DEPTH)) {
                    for (int i = 0; i < length; i++) {
                        result.set(queue[i]);
                    }
                }
            }
            return result;
        }

        final int x, z, width, depth;
        /** Per column (x changing fastest) the level of the ground, and of the surface without the holes. */
        final int[] grounds, surfaces;
        /** Per column the number of the one next to the hole from which the surface was determined, or its own number. */
        final int[] origins;
        private final BitSet wet = new BitSet();
    }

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
