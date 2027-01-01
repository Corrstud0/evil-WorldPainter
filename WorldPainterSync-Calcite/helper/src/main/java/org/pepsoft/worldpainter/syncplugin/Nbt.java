package org.pepsoft.worldpainter.syncplugin;

import java.io.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Reads and writes the format in which Minecraft stores things. A compound is a map, a list is a {@link TagList}, and
 * everything else is what it is in Java.
 */
final class Nbt {
    private Nbt() {
        // Prevent instantiation
    }

    /**
     * Read a compound as it is in a file, with an empty name.
     */
    static Map<String, Object> read(InputStream stream) throws IOException {
        final DataInputStream in = (stream instanceof DataInputStream data) ? data : new DataInputStream(stream);
        if (in.readByte() != COMPOUND) {
            throw new IOException("Not a compound");
        }
        in.readUTF();
        return getCompound(readPayload(in, COMPOUND, 0));
    }

    /**
     * Read a compound without a name, which is how it is sent.
     */
    static Map<String, Object> readNameless(byte[] bytes) throws IOException {
        final DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        if (in.readByte() != COMPOUND) {
            throw new IOException("Not a compound");
        }
        return getCompound(readPayload(in, COMPOUND, 0));
    }

    /**
     * Write a compound without a name.
     */
    static byte[] writeNameless(Map<String, Object> compound) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(COMPOUND);
            writePayload(out, compound);
        }
        return bytes.toByteArray();
    }

    @SuppressWarnings("unchecked") // Everything that is read has text as its keys
    static Map<String, Object> getCompound(Object value) {
        return (value instanceof Map<?, ?>) ? (Map<String, Object>) value : Map.of();
    }

    static List<?> getList(Object value) {
        return (value instanceof List<?> list) ? list : List.of();
    }

    static int getInt(Object value, int defaultValue) {
        return (value instanceof Number number) ? number.intValue() : defaultValue;
    }

    /**
     * Whether two values are the same, also inside arrays.
     */
    static boolean equal(Object value1, Object value2) {
        if ((value1 instanceof Map<?, ?> map1) && (value2 instanceof Map<?, ?> map2)) {
            return map1.keySet().equals(map2.keySet()) && map1.keySet().stream().allMatch(key -> equal(map1.get(key), map2.get(key)));
        } else if ((value1 instanceof List<?> list1) && (value2 instanceof List<?> list2)) {
            if (list1.size() != list2.size()) {
                return false;
            }
            for (int i = 0; i < list1.size(); i++) {
                if (! equal(list1.get(i), list2.get(i))) {
                    return false;
                }
            }
            return true;
        }
        return Objects.deepEquals(value1, value2);
    }

    private static Object readPayload(DataInputStream in, int type, int depth) throws IOException {
        if (depth > 512) {
            throw new IOException("Too deep");
        }
        switch (type) {
            case 1:
                return in.readByte();
            case 2:
                return in.readShort();
            case 3:
                return in.readInt();
            case 4:
                return in.readLong();
            case 5:
                return in.readFloat();
            case 6:
                return in.readDouble();
            case 7:
                final byte[] bytes = new byte[in.readInt()];
                in.readFully(bytes);
                return bytes;
            case 8:
                return in.readUTF();
            case 9:
                final TagList list = new TagList(in.readByte());
                final int size = in.readInt();
                for (int i = 0; i < size; i++) {
                    list.add(readPayload(in, list.type, depth + 1));
                }
                return list;
            case COMPOUND:
                final Map<String, Object> map = new LinkedHashMap<>();
                for (int childType = in.readByte(); childType != 0; childType = in.readByte()) {
                    final String name = in.readUTF();
                    map.put(name, readPayload(in, childType, depth + 1));
                }
                return map;
            case 11:
                final int[] ints = new int[in.readInt()];
                for (int i = 0; i < ints.length; i++) {
                    ints[i] = in.readInt();
                }
                return ints;
            case 12:
                final long[] longs = new long[in.readInt()];
                for (int i = 0; i < longs.length; i++) {
                    longs[i] = in.readLong();
                }
                return longs;
            default:
                throw new IOException("Unknown type " + type);
        }
    }

    private static int getType(Object value) {
        return switch (value) {
            case Byte b -> 1;
            case Short s -> 2;
            case Integer i -> 3;
            case Long l -> 4;
            case Float f -> 5;
            case Double d -> 6;
            case byte[] b -> 7;
            case String s -> 8;
            case TagList l -> 9;
            case Map<?, ?> m -> COMPOUND;
            case int[] i -> 11;
            case long[] l -> 12;
            default -> throw new IllegalArgumentException("Unknown type " + value.getClass());
        };
    }

    private static void writePayload(DataOutputStream out, Object value) throws IOException {
        switch (value) {
            case Byte b -> out.writeByte(b);
            case Short s -> out.writeShort(s);
            case Integer i -> out.writeInt(i);
            case Long l -> out.writeLong(l);
            case Float f -> out.writeFloat(f);
            case Double d -> out.writeDouble(d);
            case byte[] bytes -> {
                out.writeInt(bytes.length);
                out.write(bytes);
            }
            case String s -> out.writeUTF(s);
            case TagList list -> {
                out.writeByte(list.isEmpty() ? list.type : getType(list.get(0)));
                out.writeInt(list.size());
                for (Object element: list) {
                    writePayload(out, element);
                }
            }
            case Map<?, ?> map -> {
                for (Map.Entry<?, ?> entry: map.entrySet()) {
                    out.writeByte(getType(entry.getValue()));
                    out.writeUTF((String) entry.getKey());
                    writePayload(out, entry.getValue());
                }
                out.writeByte(0);
            }
            case int[] ints -> {
                out.writeInt(ints.length);
                for (int i: ints) {
                    out.writeInt(i);
                }
            }
            case long[] longs -> {
                out.writeInt(longs.length);
                for (long l: longs) {
                    out.writeLong(l);
                }
            }
            default -> throw new IllegalArgumentException("Unknown type " + value.getClass());
        }
    }

    private static final int COMPOUND = 10;

    /**
     * A list that remembers what kind of things are in it, which has to be stored even if it is empty.
     */
    static final class TagList extends ArrayList<Object> {
        TagList(int type) {
            this.type = type;
        }

        TagList(int type, List<?> contents) {
            super(contents);
            this.type = type;
        }

        private final int type;
    }
}
