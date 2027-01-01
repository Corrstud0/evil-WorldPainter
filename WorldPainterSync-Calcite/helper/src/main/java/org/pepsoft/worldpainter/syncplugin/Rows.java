package org.pepsoft.worldpainter.syncplugin;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Changes to a world in the format of Calcite; see {@code world_edit} in its documentation.
 */
final class Rows {
    /**
     * Set a block, if the expected one is there.
     *
     * @param data What is in it, or {@code null}.
     */
    void setBlock(int x, int y, int z, int expected, int state, Map<String, Object> data) throws IOException {
        if ((data == null) && (lineLength > 0) && (y == lineY) && (z == lineZ) && (x == lineX + lineLength) && (expected == lineExpected) && (state == lineState)) {
            lineLength++;
            return;
        }
        endLine();
        if (data == null) {
            lineX = x;
            lineY = y;
            lineZ = z;
            lineExpected = expected;
            lineState = state;
            lineLength = 1;
        } else {
            final byte[] bytes = Nbt.writeNameless(data);
            count++;
            write(x, y, z, expected, state, bytes.length);
            out.writeBytes(bytes);
        }
    }

    /**
     * Set the biome of a number of parts of 4x4x4 blocks above each other.
     */
    void setBiome(int x, int y, int z, int biome, int count) {
        endLine();
        write(x, y, z, ANY, biome, BIOME, count);
        this.count += count;
    }

    /**
     * Add something that isn't a block.
     */
    void addEntity(int x, int y, int z, Map<String, Object> entity) throws IOException {
        endLine();
        final byte[] bytes = Nbt.writeNameless(entity);
        count++;
        write(x, y, z, ANY, 0, ADD_ENTITY, bytes.length);
        out.writeBytes(bytes);
    }

    void removeEntity(int x, int y, int z, UUID id) {
        endLine();
        count++;
        write(x, y, z, ANY, 0, REMOVE_ENTITY);
        out.writeBytes(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array());
    }

    /**
     * Add rows that are in the format of the server already.
     */
    void addAll(byte[] rows) {
        endLine();
        out.writeBytes(rows);
        final ByteBuffer in = ByteBuffer.wrap(rows).order(ByteOrder.LITTLE_ENDIAN);
        while (in.hasRemaining()) {
            count += skip(in);
        }
    }

    /**
     * Get how many blocks, parts with a biome and entities are changed.
     */
    long getCount() {
        return count + lineLength;
    }

    int size() {
        return out.size() + ((lineLength > 0) ? 28 : 0);
    }

    byte[] toByteArray() {
        endLine();
        return out.toByteArray();
    }

    /**
     * Read the blocks and entities with something in them, which is all that is needed of what undoes an edit.
     */
    static List<Row> read(byte[] bytes) throws IOException {
        final List<Row> rows = new ArrayList<>();
        final ByteBuffer in = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        while (in.hasRemaining()) {
            final int x = in.getInt(), y = in.getInt(), z = in.getInt();
            in.getInt();
            in.getInt();
            final int kind = in.getInt(), size;
            switch (kind) {
                case LINE, BIOME -> {
                    in.getInt();
                    continue;
                }
                case REMOVE_ENTITY -> {
                    in.position(in.position() + 16);
                    continue;
                }
                case ADD_ENTITY -> size = in.getInt();
                default -> size = kind;
            }
            if (size > 0) {
                final byte[] data = new byte[size];
                in.get(data);
                rows.add(new Row(x, y, z, kind == ADD_ENTITY, Nbt.readNameless(data)));
            }
        }
        return rows;
    }

    private void endLine() {
        if (lineLength == 1) {
            write(lineX, lineY, lineZ, lineExpected, lineState, 0);
        } else if (lineLength > 1) {
            write(lineX, lineY, lineZ, lineExpected, lineState, LINE, lineLength);
        }
        count += lineLength;
        lineLength = 0;
    }

    /**
     * Skip a row.
     *
     * @return How many things it changes.
     */
    private static int skip(ByteBuffer in) {
        in.position(in.position() + 20);
        final int kind = in.getInt();
        switch (kind) {
            case LINE, BIOME:
                return in.getInt();
            case REMOVE_ENTITY:
                in.position(in.position() + 16);
                return 1;
            case ADD_ENTITY:
                in.position(in.position() + 4 + in.getInt(in.position()));
                return 1;
            default:
                in.position(in.position() + kind);
                return 1;
        }
    }

    private void write(int... values) {
        final ByteBuffer buffer = ByteBuffer.allocate(values.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int value: values) {
            buffer.putInt(value);
        }
        out.writeBytes(buffer.array());
    }

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private long count;
    private int lineX, lineY, lineZ, lineExpected, lineState, lineLength;

    /** Matches every block. */
    static final int ANY = -1;
    private static final int LINE = -1, BIOME = -2, ADD_ENTITY = -3, REMOVE_ENTITY = -4;

    /**
     * @param data What is in the block, or the entity.
     */
    record Row(int x, int y, int z, boolean entity, Map<String, Object> data) {}
}
