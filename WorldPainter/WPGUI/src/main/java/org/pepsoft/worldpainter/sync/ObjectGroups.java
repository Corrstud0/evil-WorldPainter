package org.pepsoft.worldpainter.sync;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.*;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.pepsoft.worldpainter.sync.BlockKind.*;

/**
 * Finds out which blocks belong together, as a tree or a building, so that they can be moved as a whole when the ground
 * underneath changes.
 *
 * <p>Trunks and constructions which touch are one group. Leaves, and other things that don't stand on the ground, belong
 * to the nearest trunk or construction to which they are connected. Everything else simply follows the ground below it.
 */
final class ObjectGroups {
    /**
     * Group the blocks of a number of chunks, by filling in {@link ChunkObjects#groups}.
     *
     * @param chunks The chunks by their coordinates, as encoded by {@link #getKey(int, int)}.
     */
    ObjectGroups(Map<Long, ChunkObjects> chunks) {
        list = chunks.values().toArray(new ChunkObjects[0]);
        // Always the same order, so that something that hangs exactly between two trees always belongs to the same one
        Arrays.sort(list, Comparator.<ChunkObjects>comparingInt(chunk -> chunk.z).thenComparingInt(chunk -> chunk.x));
        offsets = new int[list.length];
        int total = 0;
        for (int i = 0; i < list.length; i++) {
            offsets[i] = total;
            list[i].offset = total;
            total = Math.addExact(total, list[i].size());
        }
        parents = new int[total];
        try {
            forEachChunk(chunk -> {
                chunk.createIndex();
                chunk.neighbours = new ChunkObjects[9];
                for (int i = 0; i < 9; i++) {
                    chunk.neighbours[i] = (i == 4) ? chunk : chunks.get(getKey(chunk.x + i % 3 - 1, chunk.z + i / 3 - 1));
                }
                for (int i = chunk.offset; i < chunk.offset + chunk.size(); i++) {
                    parents[i] = i;
                }
            });
            forEachChunk(this::connect);
            spread();
            number();
        } finally {
            for (ChunkObjects chunk: list) {
                chunk.index = null;
                chunk.neighbours = null;
            }
            parents = null;
        }
    }

    private void forEachChunk(Consumer<ChunkObjects> task) {
        Arrays.stream(list).parallel().forEach(task);
    }

    static long getKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xffffffffL);
    }

    /**
     * Connect trunks and constructions that touch. This is done for all chunks at the same time. The root of a group is
     * always its lowest number, no matter in which order its parts are connected.
     */
    private void connect(ChunkObjects chunk) {
        for (int i = 0; i < chunk.size(); i++) {
            if (! isSolid(chunk, i)) {
                continue;
            }
            final int column = chunk.positions[i] & 0xff, level = chunk.positions[i] >> 8;
            final int x = column & 0xf, z = column >> 4;
            // Every pair has to be checked only once
            for (int n = 14; n < 27; n++) {
                final int neighbourX = x + n % 3 - 1, neighbourZ = z + n / 3 % 3 - 1;
                final ChunkObjects neighbour = getNeighbour(chunk, neighbourX, neighbourZ);
                final int index = find(neighbour, neighbourX, neighbourZ, level + n / 9 - 1);
                if ((index >= 0) && isSolid(neighbour, index)) {
                    union(chunk.offset + i, neighbour.offset + index);
                }
            }
        }
    }

    private void union(int a, int b) {
        if (getParent(a) == getParent(b)) {
            return;
        }
        while (true) {
            a = getRoot(a);
            b = getRoot(b);
            if (a == b) {
                return;
            }
            // This fails if another thread has just connected it to something else
            if (PARENTS.compareAndSet(parents, Math.max(a, b), Math.max(a, b), Math.min(a, b))) {
                return;
            }
        }
    }

    private int getParent(int node) {
        return (int) PARENTS.getOpaque(parents, node);
    }

    private int getRoot(int node) {
        while (true) {
            final int parent = getParent(node);
            if (parent == node) {
                return node;
            }
            final int grandparent = getParent(parent);
            if (grandparent != parent) {
                // Shorten the path. It doesn't matter if another thread does so too, since both lead to the same root
                PARENTS.setOpaque(parents, node, grandparent);
            }
            node = grandparent;
        }
    }

    /**
     * Assign everything which hangs on them to the nearest trunk or construction. Rock and ice next to a tree don't belong
     * to it, though.
     */
    private void spread() {
        final int total = parents.length;
        // First everything that is loose, because the roots are still needed for that
        final BitSet[] loose = new BitSet[list.length];
        final int[][] starts = new int[list.length][];
        IntStream.range(0, list.length).parallel().forEach(number -> {
            final ChunkObjects chunk = list[number];
            loose[number] = new BitSet(chunk.size());
            for (int i = 0; i < chunk.size(); i++) {
                if (isSolid(chunk, i)) {
                    PARENTS.setOpaque(parents, chunk.offset + i, getRoot(chunk.offset + i));
                } else if (! isRooted(chunk, i)) {
                    loose[number].set(i);
                }
            }
        });
        IntStream.range(0, list.length).parallel().forEach(number -> {
            final ChunkObjects chunk = list[number];
            for (int i = 0; i < chunk.size(); i++) {
                if (! isSolid(chunk, i)) {
                    parents[chunk.offset + i] = loose[number].get(i) ? UNASSIGNED : ROOTED;
                }
            }
            loose[number] = null;
        });
        final AtomicIntegerArray buildings = new AtomicIntegerArray((total >> 5) + 1);
        forEachChunk(chunk -> {
            for (int i = 0; i < chunk.size(); i++) {
                if (chunk.kinds[i] == BUILDING_ORDINAL) {
                    final int root = parents[chunk.offset + i], bit = 1 << (root & 0x1f);
                    if ((buildings.get(root >> 5) & bit) == 0) {
                        buildings.accumulateAndGet(root >> 5, bit, (a, b) -> a | b);
                    }
                }
            }
        });
        // Most blocks are inside or on a construction, with nothing next to them that is still loose
        IntStream.range(0, list.length).parallel().forEach(number -> {
            final ChunkObjects chunk = list[number];
            int[] found = new int[16];
            int count = 0;
            for (int i = 0; i < chunk.size(); i++) {
                if (isSolid(chunk, i) && touchesLoose(chunk, i)) {
                    if (count == found.length) {
                        found = Arrays.copyOf(found, count * 2);
                    }
                    found[count++] = chunk.offset + i;
                }
            }
            starts[number] = Arrays.copyOf(found, count);
        });

        int[] nodes = new int[Math.max(Arrays.stream(starts).mapToInt(array -> array.length).sum(), 16)];
        int count = 0;
        for (int[] array: starts) {
            System.arraycopy(array, 0, nodes, count, array.length);
            count += array.length;
        }
        // One step further each time, so that everything is reached from the nearest one
        while (count > 0) {
            int[] next = new int[Math.max(count, 16)];
            int nextCount = 0;
            for (int n = 0; n < count; n++) {
                final int node = nodes[n], root = parents[node];
                final ChunkObjects chunk = getChunk(node);
                final int position = chunk.positions[node - chunk.offset], x = position & 0xf, z = (position >> 4) & 0xf, level = position >> 8;
                final boolean building = (buildings.get(root >> 5) & (1 << (root & 0x1f))) != 0;
                for (int direction = 0; direction < 6; direction++) {
                    final ChunkObjects neighbour = getNeighbour(chunk, x + DX[direction], z + DZ[direction]);
                    final int index = find(neighbour, x + DX[direction], z + DZ[direction], level + DY[direction]);
                    if ((index >= 0) && (parents[neighbour.offset + index] == UNASSIGNED) && ((neighbour.kinds[index] != GROUND_ORDINAL) || building)) {
                        parents[neighbour.offset + index] = root;
                        if (nextCount == next.length) {
                            next = Arrays.copyOf(next, nextCount * 2);
                        }
                        next[nextCount++] = neighbour.offset + index;
                    }
                }
            }
            nodes = next;
            count = nextCount;
        }
    }

    private boolean touchesLoose(ChunkObjects chunk, int i) {
        final int position = chunk.positions[i], x = position & 0xf, z = (position >> 4) & 0xf, level = position >> 8;
        for (int direction = 0; direction < 6; direction++) {
            final ChunkObjects neighbour = getNeighbour(chunk, x + DX[direction], z + DZ[direction]);
            final int index = find(neighbour, x + DX[direction], z + DZ[direction], level + DY[direction]);
            if ((index >= 0) && (parents[neighbour.offset + index] == UNASSIGNED)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether something small stands on the ground, possibly on top of others.
     */
    private static boolean isRooted(ChunkObjects chunk, int index) {
        if (chunk.getKind(index) == LEAVES) {
            return false;
        }
        final int column = chunk.positions[index] & 0xff;
        for (int level = (chunk.positions[index] >> 8) - 1; ; level--) {
            final int below = chunk.find(column, level);
            if (below < 0) {
                return chunk.getHeight(index) - ((chunk.positions[index] >> 8) - level) <= chunk.ground[column];
            } else if ((chunk.getKind(below) != PLANT) && (chunk.getKind(below) != GROUND)) {
                return false;
            }
        }
    }

    /**
     * Give the groups consecutive numbers and find out where they stand.
     */
    private void number() {
        // The root of each group gets the number, which the others can then look up
        final int[] numbers = new int[parents.length];
        final BitSet buildings = new BitSet();
        int groupCount = 0;
        for (ChunkObjects chunk: list) {
            for (int i = 0; i < chunk.size(); i++) {
                if (parents[chunk.offset + i] == chunk.offset + i) {
                    numbers[chunk.offset + i] = groupCount++;
                }
            }
        }
        final int[][] standing = new int[list.length][];
        final BitSet[] builtGroups = new BitSet[list.length];
        IntStream.range(0, list.length).parallel().forEach(n -> {
            final ChunkObjects chunk = list[n];
            chunk.groups = new int[chunk.size()];
            // There can be only one per column
            final int[] found = new int[256];
            final BitSet built = new BitSet();
            int count = 0;
            for (int i = 0; i < chunk.size(); i++) {
                final int root = parents[chunk.offset + i];
                chunk.groups[i] = (root >= 0) ? numbers[root] : -1;
                if (isSolid(chunk, i)) {
                    if (chunk.kinds[i] == BUILDING_ORDINAL) {
                        built.set(chunk.groups[i]);
                    }
                    if (chunk.getHeight(i) == chunk.ground[chunk.positions[i] & 0xff] + 1) {
                        found[count++] = i;
                    }
                }
            }
            standing[n] = Arrays.copyOf(found, count);
            builtGroups[n] = built;
        });
        final int[][] contacts = new int[groupCount][];
        final int[] counts = new int[groupCount];
        for (int n = 0; n < list.length; n++) {
            buildings.or(builtGroups[n]);
            builtGroups[n] = null;
            for (int i: standing[n]) {
                final int group = list[n].groups[i], count = counts[group]++;
                if (contacts[group] == null) {
                    contacts[group] = new int[8];
                } else if (count * 2 == contacts[group].length) {
                    contacts[group] = Arrays.copyOf(contacts[group], count * 4);
                }
                setContact(contacts[group], count, list[n], i);
            }
        }
        // What does not stand on the ground anywhere is represented by its lowest block
        final AtomicLongArray lowest = new AtomicLongArray(groupCount);
        forEachChunk(chunk -> {
            for (int i = 0; i < chunk.size(); i++) {
                if (isSolid(chunk, i) && (counts[chunk.groups[i]] == 0)) {
                    // Zero means that there isn't one yet
                    final long value = (((long) (chunk.positions[i] >> 8) + 1) << 32) | (chunk.offset + i);
                    final long current = lowest.get(chunk.groups[i]);
                    if ((current == 0) || (value < current)) {
                        lowest.accumulateAndGet(chunk.groups[i], value, (a, b) -> (a == 0) ? b : Math.min(a, b));
                    }
                }
            }
        });
        for (int i = 0; i < groupCount; i++) {
            if (counts[i] == 0) {
                final int node = (int) lowest.get(i);
                final ChunkObjects chunk = getChunk(node);
                contacts[i] = new int[2];
                counts[i] = 1;
                setContact(contacts[i], 0, chunk, node - chunk.offset);
            }
            // A sample is enough for large buildings
            final int count = counts[i], sampleCount = Math.min(count, MAX_CONTACTS);
            final int[] sample = new int[sampleCount * 2];
            for (int j = 0; j < sampleCount; j++) {
                final int source = (int) ((long) j * count / sampleCount);
                sample[j * 2] = contacts[i][source * 2];
                sample[j * 2 + 1] = contacts[i][source * 2 + 1];
            }
            contacts[i] = null;
            groups.add(new Group(buildings.get(i), sample));
        }
    }

    private static void setContact(int[] contacts, int index, ChunkObjects chunk, int i) {
        final int column = chunk.positions[i] & 0xff;
        contacts[index * 2] = (chunk.x << 4) | (column & 0xf);
        contacts[index * 2 + 1] = (chunk.z << 4) | (column >> 4);
    }

    private ChunkObjects getChunk(int node) {
        // The last one that starts at or before it, since empty chunks start at the same number as the next one
        int low = 0, high = offsets.length - 1;
        while (low < high) {
            final int middle = (low + high + 1) >>> 1;
            if (offsets[middle] <= node) {
                low = middle;
            } else {
                high = middle - 1;
            }
        }
        return list[low];
    }

    private static boolean isSolid(ChunkObjects chunk, int index) {
        final byte kind = chunk.kinds[index];
        return (kind == LOG_ORDINAL) || (kind == BUILDING_ORDINAL);
    }

    /**
     * Get the chunk which contains a column that may be just outside another one, or {@code null} if it isn't known.
     */
    private static ChunkObjects getNeighbour(ChunkObjects chunk, int x, int z) {
        return (((x | z) & ~0xf) == 0) ? chunk : chunk.neighbours[(x >> 4) + 1 + ((z >> 4) + 1) * 3];
    }

    private static int find(ChunkObjects chunk, int x, int z, int level) {
        return ((chunk != null) && (level >= 0)) ? chunk.find((x & 0xf) | ((z & 0xf) << 4), level) : -1;
    }

    final List<Group> groups = new ArrayList<>();
    private final ChunkObjects[] list;
    /** The number of the first block of each chunk. */
    private final int[] offsets;
    private int[] parents;

    private static final VarHandle PARENTS = MethodHandles.arrayElementVarHandle(int[].class);
    private static final int UNASSIGNED = -1, ROOTED = -2, MAX_CONTACTS = 32;
    private static final byte LOG_ORDINAL = (byte) LOG.ordinal(), BUILDING_ORDINAL = (byte) BUILDING.ordinal(), GROUND_ORDINAL = (byte) GROUND.ordinal();
    private static final int[] DX = {1, -1, 0, 0, 0, 0}, DZ = {0, 0, 1, -1, 0, 0}, DY = {0, 0, 0, 0, 1, -1};

    static final class Group {
        Group(boolean building, int[] contacts) {
            this.building = building;
            this.contacts = contacts;
        }

        /**
         * Determine how far the group has to move from how far the ground moves underneath it.
         */
        int getShift(ShiftProvider ground) {
            final int[] shifts = new int[contacts.length / 2];
            for (int i = 0; i < shifts.length; i++) {
                shifts[i] = ground.getShift(contacts[i * 2], contacts[i * 2 + 1]);
            }
            Arrays.sort(shifts);
            return shifts[shifts.length / 2];
        }

        final boolean building;
        /** The alternating x and z coordinates of (a sample of) the columns in which the group touches the ground. */
        final int[] contacts;
    }

    @FunctionalInterface
    interface ShiftProvider {
        int getShift(int x, int z);
    }
}
