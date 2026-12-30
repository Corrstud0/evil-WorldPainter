package org.pepsoft.worldpainter.sync;

import org.pepsoft.minecraft.Chunk;
import org.pepsoft.minecraft.MC118AnvilChunk;
import org.pepsoft.minecraft.Material;
import org.pepsoft.minecraft.TileEntity;
import org.pepsoft.worldpainter.exporting.JavaChunkStore;
import org.pepsoft.worldpainter.sync.Builds.*;
import org.pepsoft.worldpainter.sync.ExistingMap.Scan;
import org.pepsoft.worldpainter.sync.ExistingMap.StandingObjects;
import org.pepsoft.worldpainter.sync.ObjectGroups.ShiftProvider;

import java.awt.*;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.*;
import java.util.function.Predicate;

import static org.pepsoft.worldpainter.sync.BlockKind.*;
import static org.pepsoft.worldpainter.sync.ExistingMap.writeNumber;

/**
 * Works out which blocks on a server have to be changed to move, copy and delete what the user has moved, copied and
 * deleted. Nothing at all is done with something that has been changed on the server in the meantime, or for which there
 * is no longer room.
 */
final class BuildPlan {
    /**
     * @param scan What is on the server now, around everything that changes.
     */
    BuildPlan(List<Build> builds, Scan scan, ExistingMap existingMap, JavaChunkStore store, int minHeight, int maxHeight) {
        this.builds = builds;
        this.scan = scan;
        this.existingMap = existingMap;
        this.store = store;
        this.minHeight = minHeight;
        this.maxHeight = maxHeight;
    }

    /**
     * Read what has to be moved or copied from the server, and check that it is still the same.
     *
     * @param unavailableChunks The chunks in which something was built since the user has last seen them.
     */
    void checkSources(Set<Point> unavailableChunks) {
        this.unavailableChunks = unavailableChunks;
        for (Build build: builds) {
            final List<Source> buildSources = new ArrayList<>();
            sources.add(buildSources);
            if (build.removed && (! Collections.disjoint(build.blocks.chunkCoords, unavailableChunks))) {
                problems.put(build, PROBLEM_BUILT);
                continue;
            }
            for (Point coords: build.blocks.chunkCoords) {
                final Source source = readSource(build, coords);
                if (source == null) {
                    problems.put(build, PROBLEM_CHANGED);
                    break;
                }
                buildSources.add(source);
            }
            if (build.removed && (! problems.containsKey(build)) && isExtended(build)) {
                extendedBuilds.add(build);
            }
        }
    }

    /**
     * @return {@code null} if it has been changed.
     */
    private Source readSource(Build build, Point coords) {
        final long key = ObjectGroups.getKey(coords.x, coords.y);
        final ChunkBlocks blocks = build.blocks.getChunk(key);
        final ChunkObjects objects = scan.chunks.get(key);
        final Chunk chunk = (objects != null) ? store.getChunk(coords.x, coords.y, true) : null;
        final boolean present = (chunk instanceof MC118AnvilChunk) && ((MC118AnvilChunk) chunk).getStatus().endsWith("full");
        if (build.removed && (! present)) {
            return null;
        }
        final Source source = new Source(coords, blocks.positions.length);
        for (int i = 0; i < blocks.positions.length; i++) {
            final int position = blocks.positions[i], level = position >> 8;
            final Material current = present ? chunk.getMaterial(position & 0xf, level + minHeight, (position >> 4) & 0xf) : null;
            Material material = build.blocks.getMaterial(blocks.materials[i]);
            if ((current != null) && Builds.isSameBlock(ExistingMap.toString(current), build.blocks.palette.get(blocks.materials[i]))) {
                // It may have been opened or lit, for instance
                material = current;
            } else if (build.removed) {
                if (Builds.isSolid(blocks.kinds[i])) {
                    return null;
                }
                // Leaves and plants come and go
                continue;
            }
            source.add(position, material, KINDS[blocks.kinds[i]]);
        }
        if (present) {
            // Water and lava don't stand on their own, so they were not selected
            for (int column = 0; column < 256; column++) {
                int natural = objects.ground[column] + 1;
                while ((natural < maxHeight) && isFluid(chunk.getMaterial(column & 0xf, natural, column >> 4))) {
                    natural++;
                }
                for (int level = Math.max(source.lowest[column] + 1, natural - minHeight), highest = source.highest[column]; (source.lowest[column] >= 0) && (level < highest); level++) {
                    final Material material = chunk.getMaterial(column & 0xf, level + minHeight, column >> 4);
                    if (isFluid(material)) {
                        source.add((level << 8) | column, material, FLUID);
                    }
                }
            }
            for (int column = 0; column < 256; column++) {
                source.bottom[column] = source.lowest[column];
                final int floor = objects.ground[column] + 1 - minHeight;
                if (build.blocks.building && (! build.blocks.floating) && (source.lowest[column] > floor) && (source.lowest[column] - floor <= MAX_ROOM_HEIGHT) && (! isFluid(chunk.getMaterial(column & 0xf, floor + minHeight, column >> 4)))) {
                    source.bottom[column] = (short) floor;
                }
            }
            for (TileEntity entity: chunk.getTileEntities()) {
                final int position = ((entity.getY() - minHeight) << 8) | ((entity.getZ() & 0xf) << 4) | (entity.getX() & 0xf);
                if (Arrays.binarySearch(blocks.positions, position) >= 0) {
                    source.withContents.add(position);
                }
            }
        }
        return source;
    }

    private static boolean isFluid(Material material) {
        final BlockKind kind = BlockKind.of(material);
        return (kind == FLUID) || (kind == ICE);
    }

    /**
     * Whether someone has attached something to it on the server, that the user has not seen.
     */
    private boolean isExtended(Build build) {
        final Set<Point> surroundings = new HashSet<>();
        for (Point coords: build.blocks.chunkCoords) {
            for (int i = 0; i < 9; i++) {
                surroundings.add(new Point(coords.x + i % 3 - 1, coords.y + i / 3 - 1));
            }
        }
        for (Point coords: surroundings) {
            final ChunkObjects chunk = scan.chunks.get(ObjectGroups.getKey(coords.x, coords.y));
            for (int i = 0; (chunk != null) && (i < chunk.size()); i++) {
                if ((chunk.getKind(i) == BUILDING) && (! isKnown(chunk, i)) && touches(build, coords, chunk.positions[i])) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether the user knows about a block on the server.
     */
    private boolean isKnown(ChunkObjects chunk, int index) {
        final StandingObjects objects = knownObjects.computeIfAbsent(new Point(chunk.x >> 3, chunk.z >> 3), coords -> Optional.ofNullable(existingMap.getObjects(coords.x, coords.y))).orElse(null);
        if (objects == null) {
            return false;
        }
        final int number = (chunk.x & 7) | ((chunk.z & 7) << 3), knownIndex = Arrays.binarySearch(objects.positions[number], chunk.positions[index]);
        return (knownIndex >= 0) && Builds.isSameBlock(existingMap.getName(objects.materials[number][knownIndex]), ExistingMap.toString(scan.materials.get(chunk.materials[index])));
    }

    private static boolean touches(Build build, Point coords, int position) {
        for (int i = 0; i < 27; i++) {
            final int x = ((coords.x << 4) | (position & 0xf)) + i % 3 - 1, z = ((coords.y << 4) | ((position >> 4) & 0xf)) + i / 3 % 3 - 1, level = (position >> 8) + i / 9 - 1;
            if (contains(build, x, z, level)) {
                return true;
            }
        }
        return false;
    }

    private static boolean contains(Build build, int x, int z, int level) {
        final ChunkBlocks blocks = (level >= 0) ? build.blocks.getChunk(ObjectGroups.getKey(x >> 4, z >> 4)) : null;
        return (blocks != null) && (Arrays.binarySearch(blocks.positions, (level << 8) | ((z & 0xf) << 4) | (x & 0xf)) >= 0);
    }

    /**
     * Mark everything that will be taken away in the {@link #scan}, so that it no longer influences the rest.
     */
    void takeAway() {
        for (int i = takenObjects.size() - 1; i >= 0; i--) {
            final int[] taken = takenObjects.get(i);
            scan.chunks.get(ObjectGroups.getKey(taken[0], taken[1])).groups[taken[2]] = taken[3];
        }
        takenObjects.clear();
        for (Build build: builds) {
            if (build.removed && (! problems.containsKey(build))) {
                for (Point coords: build.blocks.chunkCoords) {
                    final long key = ObjectGroups.getKey(coords.x, coords.y);
                    final ChunkObjects chunk = scan.chunks.get(key);
                    for (int position: build.blocks.getChunk(key).positions) {
                        final int index = chunk.find(position & 0xff, position >> 8);
                        if ((index >= 0) && (chunk.groups[index] != TAKEN_AWAY)) {
                            takenObjects.add(new int[] {coords.x, coords.y, index, chunk.groups[index]});
                            chunk.groups[index] = TAKEN_AWAY;
                        }
                    }
                }
            }
        }
    }

    /**
     * Work out where everything goes.
     *
     * @param ground Provides how high the ground will be, or {@link Integer#MIN_VALUE} if that is not known.
     * @param water  Provides how high the water will be.
     * @param isNew  Whether a chunk will be created.
     * @return Whether that was possible. If not, try it again after {@link #takeAway()}.
     */
    boolean place(ShiftProvider ground, ShiftProvider water, Predicate<Point> isNew) {
        changes.clear();
        captures.clear();
        shifts.clear();
        final int previousProblemCount = problems.size();
        for (int i = 0; i < builds.size(); i++) {
            final Build build = builds.get(i);
            final List<Integer> buildShifts = new ArrayList<>();
            shifts.add(buildShifts);
            if (problems.containsKey(build)) {
                continue;
            }
            if (build.removed) {
                for (Source source: sources.get(i)) {
                    final ChunkChanges chunkChanges = changes.computeIfAbsent(source.coords, key -> new ChunkChanges());
                    for (int j = 0; j < source.count; j++) {
                        chunkChanges.taken.add(source.positions[j], i, null, null, 0);
                    }
                }
            }
            // If a merge was interrupted halfway, what touches it might be what was put there then
            boolean allPlaced = ! build.placements.isEmpty();
            for (Placement placement: build.placements) {
                final int shift = build.blocks.getShift(placement, (x, z) -> {
                    final int height = ground.getShift(x, z);
                    return ((height != Integer.MIN_VALUE) && build.blocks.floating) ? Math.max(height, water.getShift(x, z)) : height;
                });
                buildShifts.add(shift);
                final boolean placed = isPlaced(i, placement, shift);
                allPlaced &= placed;
                final String problem = place(i, build, placement, shift, placed, isNew);
                if (problem != null) {
                    problems.put(build, problem);
                    break;
                }
            }
            if ((! allPlaced) && extendedBuilds.contains(build)) {
                problems.putIfAbsent(build, PROBLEM_CHANGED);
            }
        }
        return problems.size() == previousProblemCount;
    }

    /**
     * Whether everything of which a build consists is already in its new location, because a merge was interrupted
     * after it was put there. In that case its contents should not be copied again, because they may have changed.
     */
    private boolean isPlaced(int number, Placement placement, int shift) {
        for (Source source: sources.get(number)) {
            for (int i = 0; i < source.count; i++) {
                if ((source.kinds[i] != BUILDING) && (source.kinds[i] != LOG)) {
                    continue;
                }
                final int position = source.positions[i], x = ((source.coords.x << 4) | (position & 0xf)) + placement.dx, z = ((source.coords.y << 4) | ((position >> 4) & 0xf)) + placement.dz;
                final ChunkObjects chunk = scan.chunks.get(ObjectGroups.getKey(x >> 4, z >> 4));
                final int index = (chunk != null) ? chunk.find((x & 0xf) | ((z & 0xf) << 4), (position >> 8) + shift) : -1;
                if ((index < 0) || (chunk.groups[index] == TAKEN_AWAY) || (! Builds.isSameBlock(ExistingMap.toString(scan.materials.get(chunk.materials[index])), ExistingMap.toString(source.materials[i])))) {
                    return false;
                }
            }
        }
        return true;
    }

    private String place(int number, Build build, Placement placement, int shift, boolean placed, Predicate<Point> isNew) {
        if ((build.blocks.lowest + shift < 0) || (build.blocks.highest + shift >= maxHeight - minHeight)) {
            return PROBLEM_HEIGHT;
        }
        int lowestLog = Integer.MAX_VALUE;
        for (Source source: sources.get(number)) {
            for (int i = 0; i < source.count; i++) {
                if (source.kinds[i] == LOG) {
                    lowestLog = Math.min(lowestLog, source.positions[i] >> 8);
                }
            }
        }
        for (Source source: sources.get(number)) {
            Point coords = null;
            ChunkObjects chunk = null;
            ChunkChanges chunkChanges = null;
            for (int i = 0; i < source.count; i++) {
                final int position = source.positions[i];
                final int x = ((source.coords.x << 4) | (position & 0xf)) + placement.dx, z = ((source.coords.y << 4) | ((position >> 4) & 0xf)) + placement.dz, level = (position >> 8) + shift;
                if ((coords == null) || (coords.x != x >> 4) || (coords.y != z >> 4)) {
                    coords = new Point(x >> 4, z >> 4);
                    chunk = scan.chunks.get(ObjectGroups.getKey(coords.x, coords.y));
                    if ((chunk == null) && (! isNew.test(coords))) {
                        return PROBLEM_MISSING;
                    } else if ((! placed) && unavailableChunks.contains(coords)) {
                        return PROBLEM_BUILT;
                    }
                    chunkChanges = changes.computeIfAbsent(coords, key -> new ChunkChanges());
                }
                final int targetPosition = (level << 8) | ((z & 0xf) << 4) | (x & 0xf);
                final int index = (chunk != null) ? chunk.find(targetPosition & 0xff, level) : -1;
                if ((index >= 0) && (chunk.groups[index] != TAKEN_AWAY)) {
                    if ((! placed) && (chunk.getKind(index) == BUILDING)) {
                        // Perhaps a merge was interrupted when part of it had been put there
                        if ((! isKnown(chunk, index)) && (! Builds.isSameBlock(ExistingMap.toString(scan.materials.get(chunk.materials[index])), ExistingMap.toString(source.materials[i])))) {
                            return PROBLEM_BUILT;
                        }
                        for (Build other: problems.keySet()) {
                            if (other.removed && contains(other, x, z, level)) {
                                // The user thought that there was room for it
                                return PROBLEM_OCCUPIED;
                            }
                        }
                    }
                }
                chunkChanges.placed.add(targetPosition, number, source.materials[i], source.kinds[i],
                        build.blocks.building ? 0 : (((source.kinds[i] == LOG) && (position >> 8 == lowestLog)) ? (TREE | FOOT) : TREE));
                if ((! placed) && source.withContents.contains(position)) {
                    final int capture = captures.computeIfAbsent(new CapturedBlock(source.coords, position), key -> captures.size());
                    chunkChanges.copies.add(new int[] {capture, targetPosition});
                }
            }
        }
        return null;
    }

    /** Whether something has to be changed in a chunk. */
    boolean contains(Point coords) {
        return changes.containsKey(coords);
    }

    /**
     * Get what has to be changed in a chunk.
     *
     * @return {@code null} if there is nothing to change.
     */
    ChunkChanges getChanges(Point coords) {
        return changes.get(coords);
    }

    /**
     * Whether something should also be put in another location, as opposed to only being taken away.
     */
    boolean isMoved(int build) {
        return ! builds.get(build).placements.isEmpty();
    }

    /**
     * Add a change which should only be made once a build has been put in its new location.
     */
    void addLater(int build, Point coords, int position, int oldNumber, int newNumber) {
        final Changes later = laterChanges.computeIfAbsent(build, key -> new HashMap<>()).computeIfAbsent(coords, key -> new Changes());
        later.add(position, oldNumber, null, null, newNumber);
    }

    /**
     * Whether something has to be taken away once it is in its new location.
     */
    boolean hasChanges() {
        return ! laterChanges.isEmpty();
    }

    void writeHeader(DataOutputStream out) throws IOException {
        out.writeInt(captures.size());
        for (CapturedBlock block: captures.keySet()) {
            out.writeInt((block.coords.x << 4) | (block.position & 0xf));
            out.writeInt((block.position >> 8) + minHeight);
            out.writeInt((block.coords.y << 4) | ((block.position >> 4) & 0xf));
        }
        out.writeInt(builds.size());
        for (int i = 0; i < builds.size(); i++) {
            final Build build = builds.get(i);
            final boolean possible = ! problems.containsKey(build);
            out.writeBoolean(possible && build.removed);
            out.writeInt(possible ? build.placements.size() : 0);
            for (int j = 0; possible && (j < build.placements.size()); j++) {
                out.writeInt(build.placements.get(j).dx);
                out.writeInt(shifts.get(i).get(j));
                out.writeInt(build.placements.get(j).dz);
            }
        }
    }

    /**
     * Write where everything comes from, for what else is there and to take it away afterwards.
     */
    void writeSources(DataOutputStream out) throws IOException {
        int count = 0;
        for (int i = 0; i < builds.size(); i++) {
            count += problems.containsKey(builds.get(i)) ? 0 : sources.get(i).size();
        }
        out.writeInt(count);
        for (int i = 0; i < builds.size(); i++) {
            if (problems.containsKey(builds.get(i))) {
                continue;
            }
            for (Source source: sources.get(i)) {
                out.writeInt(i);
                out.writeInt(source.coords.x);
                out.writeInt(source.coords.y);
                for (int column = 0; column < 256; column++) {
                    out.writeShort(source.bottom[column]);
                    out.writeShort(source.highest[column]);
                }
                final Changes later = laterChanges.getOrDefault(i, Collections.emptyMap()).get(source.coords);
                out.writeInt((later != null) ? later.count : 0);
                int previous = 0;
                for (int j = 0; (later != null) && (j < later.count); j++) {
                    final int difference = later.positions[j] - previous;
                    writeNumber(out, (difference << 1) ^ (difference >> 31));
                    previous = later.positions[j];
                    writeNumber(out, later.numbers[j]);
                    writeNumber(out, later.values[j]);
                }
            }
        }
    }

    /** Why some of the builds can't be merged. */
    final Map<Build, String> problems = new LinkedHashMap<>();
    private final List<Build> builds;
    private final Scan scan;
    private final ExistingMap existingMap;
    private final JavaChunkStore store;
    private final int minHeight, maxHeight;
    /** Per build. Incomplete if there is a problem with it. */
    private final List<List<Source>> sources = new ArrayList<>();
    /** What someone may have built on to. */
    private final Set<Build> extendedBuilds = new HashSet<>();
    private Set<Point> unavailableChunks;
    private final Map<Point, Optional<StandingObjects>> knownObjects = new HashMap<>();
    /** Of everything that is marked as {@link #TAKEN_AWAY} the coordinates of the chunk, the number and the original group. */
    private final List<int[]> takenObjects = new ArrayList<>();
    private final Map<Point, ChunkChanges> changes = new HashMap<>();
    /** The blocks of which the contents have to be copied, and their numbers. */
    private final Map<CapturedBlock, Integer> captures = new LinkedHashMap<>();
    /** Per build and placement how much higher it is on the server. */
    private final List<List<Integer>> shifts = new ArrayList<>();
    private final Map<Integer, Map<Point, Changes>> laterChanges = new HashMap<>();

    /** The number of the group of what is taken away. */
    static final int TAKEN_AWAY = -2;
    private static final int TREE = 1, FOOT = 2, MAX_ROOM_HEIGHT = 16;
    private static final BlockKind[] KINDS = BlockKind.values();
    private static final String PROBLEM_CHANGED = "someone has changed it on the server", PROBLEM_BUILT = "something else was built there on the server", PROBLEM_OCCUPIED = "what stands there could not be moved away",
            PROBLEM_MISSING = "the server has not finished generating that part of the map", PROBLEM_HEIGHT = "it would stick out of the top or bottom of the world";

    /**
     * The part of a build that is in one chunk, as it is on the server now.
     */
    private static final class Source {
        Source(Point coords, int size) {
            this.coords = coords;
            positions = new int[size];
            materials = new Material[size];
            kinds = new BlockKind[size];
            Arrays.fill(lowest, (short) -1);
            Arrays.fill(highest, (short) -1);
            Arrays.fill(bottom, (short) -1);
        }

        void add(int position, Material material, BlockKind kind) {
            if (count == positions.length) {
                final int newLength = Math.max(count * 2, 16);
                positions = Arrays.copyOf(positions, newLength);
                materials = Arrays.copyOf(materials, newLength);
                kinds = Arrays.copyOf(kinds, newLength);
            }
            positions[count] = position;
            materials[count] = material;
            kinds[count++] = kind;
            final int column = position & 0xff;
            final short level = (short) (position >> 8);
            if ((lowest[column] == -1) || (level < lowest[column])) {
                lowest[column] = level;
            }
            highest[column] = (short) Math.max(level, highest[column]);
        }

        final Point coords;
        int count;
        int[] positions;
        Material[] materials;
        BlockKind[] kinds;
        /** Per column the levels of the lowest and highest block, or -1. */
        final short[] lowest = new short[256], highest = new short[256];
        /** Per column the level from which everything that is not a block belongs to it too, for instance on the floor, or -1. */
        final short[] bottom = new short[256];
        /** The positions of the chests, signs, etc. */
        final Set<Integer> withContents = new HashSet<>();
    }

    private static final class CapturedBlock {
        CapturedBlock(Point coords, int position) {
            this.coords = coords;
            this.position = position;
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof CapturedBlock) && (((CapturedBlock) o).position == position) && ((CapturedBlock) o).coords.equals(coords);
        }

        @Override
        public int hashCode() {
            return coords.hashCode() * 31 + position;
        }

        final Point coords;
        final int position;
    }

    /**
     * What is taken from and put in one chunk.
     */
    static final class ChunkChanges {
        boolean hasColumn(int column) {
            return taken.hasColumn(column) || placed.hasColumn(column);
        }

        void visitTaken(int column, TakenVisitor visitor) {
            taken.visit(column, i -> visitor.visit(taken.positions[i] >> 8, taken.numbers[i]));
        }

        void visitPlaced(int column, PlacedVisitor visitor) {
            placed.visit(column, i -> visitor.visit(placed.positions[i] >> 8, placed.materials[i], placed.kinds[i], (placed.values[i] & TREE) != 0, (placed.values[i] & FOOT) != 0));
        }

        /**
         * Get the numbers of the builds of which something is put here.
         */
        List<Integer> getPlacedBuilds() {
            final Set<Integer> result = new TreeSet<>();
            for (int i = 0; i < placed.count; i++) {
                result.add(placed.numbers[i]);
            }
            return new ArrayList<>(result);
        }

        /** The number of a block of which the contents are needed, and the position where they should go. */
        final List<int[]> copies = new ArrayList<>();
        private final Changes taken = new Changes(), placed = new Changes();
    }

    @FunctionalInterface
    interface TakenVisitor {
        /**
         * @param level The level above the bottom of the world.
         * @param build The number of the build.
         */
        void visit(int level, int build);
    }

    @FunctionalInterface
    interface PlacedVisitor {
        /**
         * @param level The level above the bottom of the world.
         * @param tree  Whether it belongs to a tree, instead of something that was built.
         * @param foot  Whether it is the bottom of the trunk of a tree.
         */
        void visit(int level, Material material, BlockKind kind, boolean tree, boolean foot);
    }

    /**
     * A number of blocks, in the order in which they were added.
     */
    private static final class Changes {
        void add(int position, int number, Material material, BlockKind kind, int value) {
            if (count == positions.length) {
                positions = Arrays.copyOf(positions, count * 2);
                numbers = Arrays.copyOf(numbers, count * 2);
                values = Arrays.copyOf(values, count * 2);
                materials = Arrays.copyOf(materials, count * 2);
                kinds = Arrays.copyOf(kinds, count * 2);
            }
            positions[count] = position;
            numbers[count] = number;
            values[count] = value;
            materials[count] = material;
            kinds[count++] = kind;
            sorted = null;
        }

        boolean hasColumn(int column) {
            sort();
            return offsets[column + 1] > offsets[column];
        }

        void visit(int column, java.util.function.IntConsumer visitor) {
            sort();
            for (int i = offsets[column]; i < offsets[column + 1]; i++) {
                visitor.accept(sorted[i]);
            }
        }

        /**
         * Arrange them by column, and otherwise keep the order.
         */
        private void sort() {
            if (sorted != null) {
                return;
            }
            Arrays.fill(offsets, 0);
            for (int i = 0; i < count; i++) {
                offsets[(positions[i] & 0xff) + 1]++;
            }
            for (int column = 0; column < 256; column++) {
                offsets[column + 1] += offsets[column];
            }
            final int[] next = offsets.clone();
            sorted = new int[count];
            for (int i = 0; i < count; i++) {
                sorted[next[positions[i] & 0xff]++] = i;
            }
        }

        int count;
        int[] positions = new int[64], numbers = new int[64], values = new int[64];
        Material[] materials = new Material[64];
        BlockKind[] kinds = new BlockKind[64];
        private int[] sorted;
        private final int[] offsets = new int[257];
    }
}
