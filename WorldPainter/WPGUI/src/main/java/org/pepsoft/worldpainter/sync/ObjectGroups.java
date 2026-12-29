package org.pepsoft.worldpainter.sync;

import java.util.*;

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
        this.chunks = chunks;
        list = new ArrayList<>(chunks.values());
        int total = 0;
        for (ChunkObjects chunk: list) {
            chunk.offset = total;
            total = Math.addExact(total, chunk.size());
        }
        parents = new int[total];
        for (int i = 0; i < total; i++) {
            parents[i] = i;
        }
        connect();
        spread(total);
        number();
        parents = null;
    }

    static long getKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xffffffffL);
    }

    /**
     * Connect trunks and constructions that touch.
     */
    private void connect() {
        for (ChunkObjects chunk: list) {
            for (int i = 0; i < chunk.size(); i++) {
                final BlockKind kind = chunk.getKind(i);
                if ((kind != LOG) && (kind != BUILDING)) {
                    continue;
                }
                final int column = chunk.positions[i] & 0xff, level = chunk.positions[i] >> 8;
                final int x = column & 0xf, z = column >> 4;
                // Every pair has to be checked only once
                for (int n = 14; n < 27; n++) {
                    final ChunkObjects neighbour = find(chunk, x + n % 3 - 1, z + n / 3 % 3 - 1, level + n / 9 - 1);
                    if (neighbour != null) {
                        final BlockKind neighbourKind = neighbour.getKind(foundIndex);
                        if ((neighbourKind == LOG) || (neighbourKind == BUILDING)) {
                            final int a = getRoot(chunk.offset + i), b = getRoot(neighbour.offset + foundIndex);
                            if (a != b) {
                                parents[Math.max(a, b)] = Math.min(a, b);
                            }
                        }
                    }
                }
            }
        }
    }

    private int getRoot(int node) {
        while (parents[node] != node) {
            parents[node] = parents[parents[node]];
            node = parents[node];
        }
        return node;
    }

    /**
     * Assign everything which hangs on them to the nearest trunk or construction. Rock and ice next to a tree don't belong
     * to it, though.
     */
    private void spread(int total) {
        final int[] queue = new int[total];
        final BitSet buildings = new BitSet();
        int head = 0, tail = 0;
        for (ChunkObjects chunk: list) {
            for (int i = 0; i < chunk.size(); i++) {
                final BlockKind kind = chunk.getKind(i);
                if ((kind == LOG) || (kind == BUILDING)) {
                    parents[chunk.offset + i] = getRoot(chunk.offset + i);
                    queue[tail++] = chunk.offset + i;
                    if (kind == BUILDING) {
                        buildings.set(parents[chunk.offset + i]);
                    }
                } else {
                    parents[chunk.offset + i] = isRooted(chunk, i) ? ROOTED : UNASSIGNED;
                }
            }
        }
        while (head < tail) {
            final int node = queue[head++];
            final ChunkObjects chunk = getChunk(node);
            final int position = chunk.positions[node - chunk.offset], x = position & 0xf, z = (position >> 4) & 0xf, level = position >> 8;
            for (int direction = 0; direction < 6; direction++) {
                final ChunkObjects neighbour = find(chunk, x + DX[direction], z + DZ[direction], level + DY[direction]);
                if ((neighbour != null) && (parents[neighbour.offset + foundIndex] == UNASSIGNED)
                        && ((neighbour.getKind(foundIndex) != GROUND) || buildings.get(parents[node]))) {
                    parents[neighbour.offset + foundIndex] = parents[node];
                    queue[tail++] = neighbour.offset + foundIndex;
                }
            }
        }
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
        final Map<Integer, Integer> numbers = new HashMap<>();
        final List<int[]> contacts = new ArrayList<>();
        final List<Integer> counts = new ArrayList<>(), lowestHeights = new ArrayList<>();
        final BitSet standing = new BitSet(), buildings = new BitSet();
        for (ChunkObjects chunk: list) {
            chunk.groups = new int[chunk.size()];
            for (int i = 0; i < chunk.size(); i++) {
                final int root = parents[chunk.offset + i];
                if (root < 0) {
                    chunk.groups[i] = -1;
                    continue;
                }
                Integer number = numbers.get(root);
                if (number == null) {
                    number = contacts.size();
                    numbers.put(root, number);
                    contacts.add(new int[8]);
                    counts.add(0);
                    lowestHeights.add(Integer.MAX_VALUE);
                }
                chunk.groups[i] = number;
                final BlockKind kind = chunk.getKind(i);
                if ((kind != LOG) && (kind != BUILDING)) {
                    continue;
                } else if (kind == BUILDING) {
                    buildings.set(number);
                }
                final int column = chunk.positions[i] & 0xff, height = chunk.getHeight(i);
                final boolean onGround = height == chunk.ground[column] + 1;
                if ((onGround && (! standing.get(number))) || ((! standing.get(number)) && (height < lowestHeights.get(number)))) {
                    // The first one on the ground, or if there aren't any, the lowest one
                    counts.set(number, 0);
                    lowestHeights.set(number, height);
                    standing.set(number, onGround);
                } else if (! onGround) {
                    continue;
                }
                final int count = counts.get(number);
                if (count * 2 == contacts.get(number).length) {
                    contacts.set(number, Arrays.copyOf(contacts.get(number), count * 4));
                }
                contacts.get(number)[count * 2] = (chunk.x << 4) | (column & 0xf);
                contacts.get(number)[count * 2 + 1] = (chunk.z << 4) | (column >> 4);
                counts.set(number, count + 1);
            }
        }
        for (int i = 0; i < contacts.size(); i++) {
            // A sample is enough for large buildings
            final int count = counts.get(i), sampleCount = Math.min(count, MAX_CONTACTS);
            final int[] sample = new int[sampleCount * 2];
            for (int j = 0; j < sampleCount; j++) {
                final int source = (int) ((long) j * count / sampleCount);
                sample[j * 2] = contacts.get(i)[source * 2];
                sample[j * 2 + 1] = contacts.get(i)[source * 2 + 1];
            }
            groups.add(new Group(buildings.get(i), sample));
        }
    }

    private ChunkObjects getChunk(int node) {
        int low = 0, high = list.size() - 1;
        while (low < high) {
            final int middle = (low + high + 1) >>> 1;
            if (list.get(middle).offset <= node) {
                low = middle;
            } else {
                high = middle - 1;
            }
        }
        return list.get(low);
    }

    /**
     * Find a block, possibly in the next chunk. Its index is stored in {@link #foundIndex}.
     */
    private ChunkObjects find(ChunkObjects chunk, int x, int z, int level) {
        if (level < 0) {
            return null;
        }
        if (((x | z) & ~0xf) != 0) {
            chunk = chunks.get(getKey(chunk.x + (x >> 4), chunk.z + (z >> 4)));
            if (chunk == null) {
                return null;
            }
        }
        foundIndex = chunk.find((x & 0xf) | ((z & 0xf) << 4), level);
        return (foundIndex >= 0) ? chunk : null;
    }

    final List<Group> groups = new ArrayList<>();
    private final Map<Long, ChunkObjects> chunks;
    private final List<ChunkObjects> list;
    private int[] parents;
    private int foundIndex;

    private static final int UNASSIGNED = -1, ROOTED = -2, MAX_CONTACTS = 32;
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
