package org.pepsoft.worldpainter.sync;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.*;
import java.util.function.IntPredicate;

import static org.pepsoft.worldpainter.sync.ExistingMap.*;

/**
 * The hole in the ground in which part of a build stands, where it is on the server. Not only that of a cellar, but also
 * that of a floor or a foundation. The blocks themselves are part of the {@link Builds.Blocks}. Immutable.
 */
final class Cellar {
    /**
     * @param chunks   May not be empty.
     * @param complete Whether everything in the hole belongs to the build. If not, only what is at the surface does.
     */
    Cellar(Collection<ChunkCellar> chunks, boolean complete) {
        this.complete = complete;
        final List<ChunkCellar> list = new ArrayList<>(chunks);
        list.sort(Comparator.<ChunkCellar>comparingInt(chunk -> chunk.z).thenComparingInt(chunk -> chunk.x));
        list.forEach(chunk -> this.chunks.put(ObjectGroups.getKey(chunk.x, chunk.z), chunk));
        bytes = compress(out -> {
            out.writeBoolean(complete);
            writeNumber(out, list.size());
            for (ChunkCellar chunk: list) {
                out.writeInt(chunk.x);
                out.writeInt(chunk.z);
                writeNumber(out, chunk.columns.length);
                for (int i = 0; i < chunk.columns.length; i++) {
                    out.writeByte(chunk.columns[i]);
                    out.writeShort(chunk.grounds[i]);
                    out.writeShort(chunk.surfaces[i]);
                    out.writeInt(chunk.rimX[i]);
                    out.writeInt(chunk.rimZ[i]);
                }
                writeNumber(out, chunk.open.length);
                int previous = 0;
                for (int position: chunk.open) {
                    writeNumber(out, position - previous);
                    previous = position;
                }
            }
        });
    }

    Cellar(byte[] bytes) {
        this.bytes = bytes;
        try (DataInputStream in = decompress(bytes)) {
            complete = in.readBoolean();
            for (int i = readNumber(in); i > 0; i--) {
                final int x = in.readInt(), z = in.readInt(), count = readNumber(in);
                final int[] columns = new int[count], grounds = new int[count], surfaces = new int[count], rimX = new int[count], rimZ = new int[count];
                for (int j = 0; j < count; j++) {
                    columns[j] = in.readUnsignedByte();
                    grounds[j] = in.readShort();
                    surfaces[j] = in.readShort();
                    rimX[j] = in.readInt();
                    rimZ[j] = in.readInt();
                }
                final int[] open = new int[readNumber(in)];
                int previous = 0;
                for (int j = 0; j < open.length; j++) {
                    open[j] = previous += readNumber(in);
                }
                chunks.put(ObjectGroups.getKey(x, z), new ChunkCellar(x, z, columns, grounds, surfaces, rimX, rimZ, open));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    Collection<ChunkCellar> getChunks() {
        return chunks.values();
    }

    /** @return {@code null} if there is no hole in that chunk. */
    ChunkCellar getChunk(long key) {
        return chunks.get(key);
    }

    /**
     * Get how much higher the ground in a column becomes when the hole is filled.
     */
    int getRise(int x, int z) {
        final ChunkCellar chunk = chunks.get(ObjectGroups.getKey(x >> 4, z >> 4));
        final int index = (chunk != null) ? chunk.find((x & 0xf) | ((z & 0xf) << 4)) : -1;
        return (index >= 0) ? (chunk.surfaces[index] - chunk.grounds[index]) : 0;
    }

    /**
     * Get the depth of the part that belongs to the build.
     */
    int getDepth() {
        int result = 0;
        for (ChunkCellar chunk: chunks.values()) {
            for (int i = 0; i < chunk.columns.length; i++) {
                result = Math.max(result, chunk.surfaces[i] - getFloor(chunk, i));
            }
            for (int position: chunk.open) {
                result = Math.max(result, chunk.surfaces[chunk.find(position & 0xff)] - (position >> 8) + 1);
            }
        }
        return result;
    }

    /**
     * Get the level of the ground below the part of a column that belongs to the build.
     */
    int getFloor(ChunkCellar chunk, int index) {
        return complete ? chunk.grounds[index] : (chunk.surfaces[index] - 1);
    }

    /**
     * Get the part of this in some of the columns.
     *
     * @return {@code null} if there is nothing left.
     */
    Cellar getPart(ColumnFilter filter) {
        final List<ChunkCellar> result = new ArrayList<>();
        for (ChunkCellar chunk: chunks.values()) {
            final IntPredicate isInside = column -> filter.test((chunk.x << 4) | (column & 0xf), (chunk.z << 4) | (column >> 4));
            final int[] indices = java.util.stream.IntStream.range(0, chunk.columns.length).filter(i -> isInside.test(chunk.columns[i])).toArray();
            if (indices.length > 0) {
                result.add(new ChunkCellar(chunk.x, chunk.z, pick(chunk.columns, indices), pick(chunk.grounds, indices), pick(chunk.surfaces, indices), pick(chunk.rimX, indices), pick(chunk.rimZ, indices),
                        Arrays.stream(chunk.open).filter(position -> isInside.test(position & 0xff)).toArray()));
            }
        }
        return result.isEmpty() ? null : new Cellar(result, complete);
    }

    private static int[] pick(int[] values, int[] indices) {
        return Arrays.stream(indices).map(i -> values[i]).toArray();
    }

    @Override
    public boolean equals(Object o) {
        return (o == this) || ((o instanceof Cellar) && Arrays.equals(((Cellar) o).bytes, bytes));
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(bytes);
    }

    final boolean complete;
    /** For storing it. */
    final byte[] bytes;
    private final Map<Long, ChunkCellar> chunks = new LinkedHashMap<>();

    /**
     * The part of the hole that is in one chunk. All levels are above the bottom of the world.
     */
    static final class ChunkCellar {
        ChunkCellar(int x, int z, int[] columns, int[] grounds, int[] surfaces, int[] rimX, int[] rimZ, int[] open) {
            this.x = x;
            this.z = z;
            this.columns = columns;
            this.grounds = grounds;
            this.surfaces = surfaces;
            this.rimX = rimX;
            this.rimZ = rimZ;
            this.open = open;
        }

        /** Get the index of a column, or a negative number if it is not part of the hole. */
        int find(int column) {
            return Arrays.binarySearch(columns, column);
        }

        /** Whether a block is in the hole, rather than above the ground. */
        boolean contains(int position) {
            final int index = find(position & 0xff);
            return (index >= 0) && (position >> 8 <= surfaces[index]);
        }

        final int x, z;
        /** The numbers of the columns, ascending. */
        final int[] columns;
        /**
         * Per column the level of the ground at the bottom of the hole, and of what the surface would be without it. The same
         * if there is only a room deeper in the ground.
         */
        final int[] grounds, surfaces;
        /** Per column the coordinates of the nearest one that is next to the hole. */
        final int[] rimX, rimZ;
        /** The positions in which there is no block, although they belong to the build. Ascending. */
        final int[] open;
    }

    @FunctionalInterface
    interface ColumnFilter {
        boolean test(int x, int z);
    }
}
