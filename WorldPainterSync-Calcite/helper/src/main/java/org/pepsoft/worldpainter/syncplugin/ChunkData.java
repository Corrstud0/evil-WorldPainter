package org.pepsoft.worldpainter.syncplugin;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.*;

/**
 * The blocks of a chunk, as they were when it was saved. A position is the level above the bottom of the world times 256,
 * plus z times 16, plus x.
 */
final class ChunkData {
    /**
     * @param chunk The contents of the file.
     */
    ChunkData(Map<String, Object> chunk, int minHeight, int maxHeight) throws IOException {
        this.minHeight = minHeight;
        final Object status = chunk.getOrDefault("status", chunk.get("Status"));
        isComplete = "minecraft:full".equals(status) || "full".equals(status);
        sections = new Section[(maxHeight - minHeight + 15) >> 4];
        for (Object element: Nbt.getList(chunk.get("sections"))) {
            final Map<String, Object> section = Nbt.getCompound(element);
            final int index = Nbt.getInt(section.get("Y"), Integer.MIN_VALUE >> 1) - (minHeight >> 4);
            if ((index >= 0) && (index < sections.length) && section.containsKey("block_states")) {
                sections[index] = new Section(Nbt.getCompound(section.get("block_states")), Nbt.getCompound(section.get("biomes")));
            }
        }
        for (Object element: Nbt.getList(chunk.get("block_entities"))) {
            final Map<String, Object> blockEntity = Nbt.getCompound(element);
            final int y = Nbt.getInt(blockEntity.get("y"), minHeight - 1);
            if ((y >= minHeight) && (y < maxHeight)) {
                contents.put(((y - minHeight) << 8) | ((Nbt.getInt(blockEntity.get("z"), 0) & 0xf) << 4) | (Nbt.getInt(blockEntity.get("x"), 0) & 0xf), clean(blockEntity));
            }
        }
        heightmap = (Nbt.getCompound(chunk.get("Heightmaps")).get("WORLD_SURFACE") instanceof long[] longs) ? longs : null;
        heightBits = 32 - Integer.numberOfLeadingZeros(maxHeight - minHeight);
    }

    /**
     * Get a block the way it is written in commands, except that properties may be left out if they have their default values.
     */
    String getBlock(int position) {
        final Section section = sections[position >> 12];
        return (section != null) ? section.blocks[section.getIndex(position & 0xfff)] : AIR;
    }

    /**
     * All kinds of blocks that occur in it.
     */
    Set<String> getKinds() {
        final Set<String> kinds = new HashSet<>();
        for (Section section: sections) {
            if (section != null) {
                kinds.addAll(Arrays.asList(section.blocks));
            }
        }
        return kinds;
    }

    boolean isEmpty(int section) {
        return (sections[section] == null) || Arrays.stream(sections[section].blocks).allMatch(AIR::equals);
    }

    int getSectionCount() {
        return sections.length;
    }

    /**
     * Get the level of the highest block of a column that isn't air, or {@link Integer#MIN_VALUE} if that isn't known.
     */
    int getSurface(int column) {
        if (heightmap == null) {
            return Integer.MIN_VALUE;
        }
        final int perLong = 64 / heightBits, index = column / perLong;
        return (index < heightmap.length) ? (int) ((heightmap[index] >>> (column % perLong * heightBits)) & ((1L << heightBits) - 1)) + minHeight - 1 : Integer.MIN_VALUE;
    }

    /**
     * Describe the sections that aren't empty, for WorldPainter: a list of the kinds of blocks and biomes, and for each
     * section its lowest level, and the numbers in that list of the 4096 blocks and of the 64 parts of 4x4x4 blocks with a
     * biome, in the order x, z, y.
     */
    byte[] encode() throws IOException {
        final Map<String, Integer> numbers = new LinkedHashMap<>();
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        int count = 0;
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            for (int i = 0; i < sections.length; i++) {
                if (isEmpty(i)) {
                    continue;
                }
                count++;
                final Section section = sections[i];
                out.writeInt(minHeight + (i << 4));
                final int[] blockNumbers = Arrays.stream(section.blocks).mapToInt(name -> numbers.computeIfAbsent(name, key -> numbers.size())).toArray();
                for (int j = 0; j < 4096; j++) {
                    out.writeShort(blockNumbers[section.getIndex(j)]);
                }
                final int[] biomeNumbers = Arrays.stream(section.biomes).mapToInt(name -> numbers.computeIfAbsent(name, key -> numbers.size())).toArray();
                for (int j = 0; j < 64; j++) {
                    out.writeShort(biomeNumbers[section.getBiomeIndex(j)]);
                }
            }
        }
        final ByteArrayOutputStream result = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(result)) {
            out.writeInt(numbers.size());
            for (String name: numbers.keySet()) {
                out.writeUTF(name);
            }
            out.writeInt(count);
            bytes.writeTo(out);
        }
        return result.toByteArray();
    }

    /**
     * Get what is in a block without where it is, and without what only occurs in a file.
     */
    static Map<String, Object> clean(Map<String, Object> blockEntity) {
        final Map<String, Object> result = new LinkedHashMap<>(blockEntity);
        result.keySet().removeAll(List.of("x", "y", "z", "keepPacked"));
        if (Nbt.getCompound(result.get("components")).isEmpty()) {
            result.remove("components");
        }
        return result;
    }

    /**
     * Get the kind of block without its properties.
     */
    static String getMaterial(String block) {
        final int p = block.indexOf('[');
        return (p != -1) ? block.substring(0, p) : block;
    }

    private static String getName(Object element) {
        if (element instanceof String name) {
            return name;
        }
        final Map<String, Object> block = Nbt.getCompound(element);
        for (String key: new String[] {"id", "Name", ""}) {
            if (block.get(key) instanceof String name) {
                final Map<String, Object> properties = Nbt.getCompound(block.getOrDefault("properties", block.get("Properties")));
                if (properties.isEmpty()) {
                    return name;
                }
                final StringJoiner result = new StringJoiner(",", name + "[", "]");
                new TreeMap<>(properties).forEach((property, value) -> result.add(property + "=" + value));
                return result.toString();
            }
        }
        throw new IllegalArgumentException("Unknown kind of block " + element);
    }

    private static String[] getNames(Map<String, Object> container, String defaultName) {
        final String[] names = Nbt.getList(container.get("palette")).stream().map(ChunkData::getName).toArray(String[]::new);
        return (names.length > 0) ? names : new String[] {defaultName};
    }

    final boolean isComplete;
    /** What is in blocks such as chests and signs. */
    final Map<Integer, Map<String, Object>> contents = new HashMap<>();
    private final Section[] sections;
    private final int minHeight, heightBits;
    private final long[] heightmap;

    static final String AIR = "minecraft:air";

    private static final class Section {
        Section(Map<String, Object> blockStates, Map<String, Object> biomeStates) {
            blocks = getNames(blockStates, AIR);
            blockData = ((blocks.length > 1) && (blockStates.get("data") instanceof long[] longs)) ? longs : null;
            blockBits = Math.max(32 - Integer.numberOfLeadingZeros(blocks.length - 1), 4);
            biomes = getNames(biomeStates, "minecraft:plains");
            biomeData = ((biomes.length > 1) && (biomeStates.get("data") instanceof long[] longs)) ? longs : null;
            biomeBits = Math.max(32 - Integer.numberOfLeadingZeros(biomes.length - 1), 1);
            // In later versions of Minecraft every block has its own biome
            biomePerBlock = (biomeData != null) && (biomeData.length > (63 / (64 / biomeBits)) + 1);
        }

        int getIndex(int position) {
            return get(blockData, blockBits, position);
        }

        int getBiomeIndex(int cell) {
            return get(biomeData, biomeBits, biomePerBlock ? (((cell >> 4) << 10) | (((cell >> 2) & 3) << 6) | ((cell & 3) << 2)) : cell);
        }

        private static int get(long[] data, int bits, int index) {
            if (data == null) {
                return 0;
            }
            final int perLong = 64 / bits;
            return (int) ((data[index / perLong] >>> (index % perLong * bits)) & ((1L << bits) - 1));
        }

        final String[] blocks, biomes;
        private final long[] blockData, biomeData;
        private final int blockBits, biomeBits;
        private final boolean biomePerBlock;
    }
}
