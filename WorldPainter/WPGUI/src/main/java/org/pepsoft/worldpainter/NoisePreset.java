package org.pepsoft.worldpainter;

import org.jnbt.CompoundTag;
import org.jnbt.ListTag;
import org.jnbt.NBTInputStream;
import org.jnbt.Tag;
import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.MixedMaterial.Row;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipException;

import static org.pepsoft.worldpainter.NoisePattern.*;

/**
 * A noise pattern with the blocks to use in it, by name.
 */
public final class NoisePreset {
    /**
     * @param blocks The blocks, in the order in which they should appear in the pattern.
     */
    public NoisePreset(String name, NoisePattern pattern, List<Block> blocks) {
        if (name.trim().isEmpty()) {
            throw new IllegalArgumentException("No name");
        } else if (blocks.stream().noneMatch(block -> block.percentage > 0.0f)) {
            throw new IllegalArgumentException("No blocks");
        }
        this.name = name.trim();
        this.pattern = pattern;
        this.blocks = Collections.unmodifiableList(new ArrayList<>(blocks));
    }

    /**
     * Get the settings of a material with a noise pattern.
     */
    static NoisePreset of(MixedMaterial material) {
        final Row[] rows = material.getRows();
        final float total = Arrays.stream(rows).mapToInt(row -> row.occurrence).sum();
        final List<Block> blocks = new ArrayList<>();
        for (Row row: rows) {
            blocks.add(new Block(row.material, Math.round(row.occurrence * 10000 / total) / 100.0f));
        }
        return new NoisePreset(material.getName(), material.getNoisePattern(), blocks);
    }

    /**
     * Create a material that looks like this preset. It has to be registered before it can be used in a world.
     */
    public MixedMaterial toMaterial() {
        return new MixedMaterial(name, getRows(), -1, null, pattern);
    }

    /**
     * Find out whether a material would look the same as this preset, whatever its name is.
     */
    public boolean isSameAs(MixedMaterial material) {
        final Row[] rows = getRows(), otherRows = material.getRows();
        if ((rows.length != otherRows.length) || (! ((rows.length == 1) ? (material.getSingleMaterial() != null) : pattern.equals(material.getNoisePattern())))) {
            return false;
        }
        for (int i = 0; i < rows.length; i++) {
            if ((rows[i].material != otherRows[i].material) || ((rows.length > 1) && (rows[i].occurrence != otherRows[i].occurrence))) {
                return false;
            }
        }
        return true;
    }

    Row[] getRows() {
        return blocks.stream()
                .filter(block -> block.percentage > 0.0f)
                .map(block -> new Row(block.material, Math.max(1, Math.round(block.percentage * 100)), 1.0f))
                .toArray(Row[]::new);
    }

    NoisePreset withName(String name) {
        return new NoisePreset(name, pattern, blocks);
    }

    boolean hasSameSettings(NoisePreset other) {
        return pattern.equals(other.pattern) && blocks.equals(other.blocks);
    }

    // Files

    static NoisePreset load(File file) throws IOException {
        final Properties properties = new Properties();
        try (Reader in = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            properties.load(in);
        }
        try {
            final List<Block> blocks = new ArrayList<>();
            for (int i = 1; properties.containsKey("block." + i); i++) {
                blocks.add(new Block(parseMaterial(properties.getProperty("block." + i)), Float.parseFloat(properties.getProperty("percentage." + i))));
            }
            return new NoisePreset(properties.getProperty("name", ""), NoisePattern.parse(properties.getProperty("pattern", "")), blocks);
        } catch (RuntimeException e) {
            throw new IOException("Not a valid noise preset: " + file.getName(), e);
        }
    }

    void save(File file) throws IOException {
        final Properties properties = new Properties();
        properties.setProperty("name", name);
        properties.setProperty("pattern", pattern.toString());
        for (int i = 0; i < blocks.size(); i++) {
            properties.setProperty("block." + (i + 1), describeMaterial(blocks.get(i).material));
            properties.setProperty("percentage." + (i + 1), Float.toString(blocks.get(i).percentage));
        }
        // Don't leave half a file behind if it goes wrong
        final File newFile = new File(file.getPath() + ".new");
        try (Writer out = new OutputStreamWriter(new FileOutputStream(newFile), StandardCharsets.UTF_8)) {
            properties.store(out, "WorldPainter noise preset");
        }
        Files.move(newFile.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Read a preset of the Noise Painter of the Axiom mod.
     *
     * @throws IOException If it could not be read, or contains something that is not known. The message is suitable for
     * showing to the user.
     */
    static NoisePreset loadAxiom(File file) throws IOException {
        if (file.length() > MAX_AXIOM_FILE_SIZE) {
            throw new IOException("the file is too large for a preset");
        }
        try (NBTInputStream in = new NBTInputStream(new GZIPInputStream(new BufferedInputStream(new FileInputStream(file))))) {
            final CompoundTag root = (CompoundTag) in.readTag(), settings = (CompoundTag) root.getTag("Settings");
            if ((settings == null) || (! (settings.getTag("BlockThresholds") instanceof ListTag)) || (! settings.containsTag("NoiseType"))) {
                throw new IOException("it is not a preset of the Noise Painter");
            }
            final int type = (int) getNumber(settings, "NoiseType", 0);
            if ((type < 0) || (type >= AXIOM_TYPES.length)) {
                throw new IOException("it uses an unknown kind of noise (" + type + ")");
            } else if (getNumber(settings, "BlockMode", 0) != 0) {
                throw new IOException("it uses thresholds instead of percentages, which can't be imported yet");
            }
            final Map<String, String> values = new HashMap<>();
            values.put(KEY_TYPE, AXIOM_TYPES[type].name());
            values.put(KEY_THREE_DIMENSIONAL, Boolean.toString(getNumber(settings, "ThreeDimensional", 1) != 0));
            // Without this only the first one counts
            final boolean anisotropic = getNumber(settings, "Anisotropic", 0) != 0;
            final double scale = getNumber(settings, "NoiseScaleX", 8);
            values.put(KEY_SCALE_X, Double.toString(scale));
            values.put(KEY_SCALE_Y, Double.toString(anisotropic ? getNumber(settings, "NoiseScaleY", scale) : scale));
            values.put(KEY_SCALE_Z, Double.toString(anisotropic ? getNumber(settings, "NoiseScaleZ", scale) : scale));
            values.put(KEY_OCTAVES, Double.toString(getNumber(settings, "Octaves", 1)));
            values.put(KEY_LACUNARITY, Double.toString(getNumber(settings, "Lacunarity", 2)));
            values.put(KEY_GAIN, Double.toString(getNumber(settings, "Gain", 0.5)));
            values.put(KEY_JITTER, Double.toString(getNumber(settings, "Jitter", 1)));
            values.put(KEY_W1, Double.toString(getNumber(settings, "W1", -1)));
            values.put(KEY_W2, Double.toString(getNumber(settings, "W2", 0.7)));
            values.put(KEY_W3, Double.toString(getNumber(settings, "W3", 0.3)));
            values.put(KEY_RANGE, Double.toString(getNumber(settings, "MetaballRange", 1)));
            values.put(KEY_SEED, getSeed(settings));
            final List<Block> blocks = new ArrayList<>();
            for (Object entry: ((ListTag<?>) settings.getTag("BlockThresholds")).getValue()) {
                final CompoundTag block = (CompoundTag) entry;
                blocks.add(new Block(parseMaterial(String.valueOf(getValue(block, "Block"))), (float) getNumber(block, "Percentage", 0)));
            }
            final Object name = getValue(root, "Name");
            return new NoisePreset((name instanceof String) && (! ((String) name).trim().isEmpty()) ? (String) name : file.getName().replaceFirst("\\.nbt$", ""), new NoisePattern(values), blocks);
        } catch (RuntimeException | EOFException | ZipException e) {
            throw new IOException("it is damaged or not a preset", e);
        }
    }

    private static String getSeed(CompoundTag settings) {
        final Object seed = getValue(settings, "NoiseSeed");
        final String text = String.valueOf(seed).trim();
        // The game also accepts words
        return text.matches("-?\\d{1,18}") ? text : Integer.toString(text.hashCode());
    }

    private static double getNumber(CompoundTag tag, String name, double defaultValue) {
        final Object value = getValue(tag, name);
        return (value instanceof Number) ? ((Number) value).doubleValue() : defaultValue;
    }

    private static Object getValue(CompoundTag tag, String name) {
        final Tag child = tag.getTag(name);
        if (child == null) {
            return null;
        } else if (child instanceof org.jnbt.StringTag) {
            return ((org.jnbt.StringTag) child).getValue();
        } else if (child instanceof org.jnbt.ByteTag) {
            return ((org.jnbt.ByteTag) child).getValue();
        } else if (child instanceof org.jnbt.ShortTag) {
            return ((org.jnbt.ShortTag) child).getValue();
        } else if (child instanceof org.jnbt.IntTag) {
            return ((org.jnbt.IntTag) child).getValue();
        } else if (child instanceof org.jnbt.LongTag) {
            return ((org.jnbt.LongTag) child).getValue();
        } else if (child instanceof org.jnbt.FloatTag) {
            return ((org.jnbt.FloatTag) child).getValue();
        } else if (child instanceof org.jnbt.DoubleTag) {
            return ((org.jnbt.DoubleTag) child).getValue();
        } else {
            return null;
        }
    }

    /**
     * Get a block for a description such as "minecraft:oak_log[axis=y]".
     */
    static Material parseMaterial(String text) {
        final Matcher matcher = MATERIAL.matcher(text.trim());
        if (! matcher.matches()) {
            throw new IllegalArgumentException("Not a block: " + text);
        }
        final String name = (matcher.group(1) != null) ? matcher.group(1) : "minecraft:", properties = matcher.group(3);
        final Map<String, String> map = new HashMap<>();
        if ((properties != null) && (! properties.trim().isEmpty())) {
            for (String property: properties.split(",")) {
                final int p = property.indexOf('=');
                if (p <= 0) {
                    throw new IllegalArgumentException("Not a block: " + text);
                }
                map.put(property.substring(0, p).trim(), property.substring(p + 1).trim());
            }
        }
        return Material.get(name + matcher.group(2), map.isEmpty() ? null : map);
    }

    /**
     * Get a description of a block which {@link #parseMaterial(String)} understands.
     */
    static String describeMaterial(Material material) {
        final Map<String, String> properties = material.getProperties();
        return ((properties != null) && (! properties.isEmpty())) ? (material.name + new TreeMap<>(properties).toString().replace(", ", ",").replace('{', '[').replace('}', ']')) : material.name;
    }

    // java.lang.Object

    @Override
    public String toString() {
        return name;
    }

    public final String name;
    public final NoisePattern pattern;
    public final List<Block> blocks;

    /**
     * The kinds of noise by the number that Axiom saves. Only the first one is certain; the others are in the order in
     * which Axiom's documentation lists them.
     */
    private static final Type[] AXIOM_TYPES = {Type.SIMPLEX, Type.WORLEY, Type.VORONOI_EDGES, Type.METABALLS, Type.WHITE_NOISE, Type.SPLATTER};
    private static final Pattern MATERIAL = Pattern.compile("([a-z0-9_.-]+:)?([a-z0-9_./-]+)(?:\\[([^\\[\\]]*)])?");
    private static final long MAX_AXIOM_FILE_SIZE = 1024 * 1024;

    public static final class Block {
        public Block(Material material, float percentage) {
            this.material = material;
            this.percentage = ((percentage > 0.0f) && (percentage <= 100.0f)) ? percentage : ((percentage > 100.0f) ? 100.0f : 0.0f);
        }

        @Override
        public boolean equals(Object obj) {
            return (obj instanceof Block) && (((Block) obj).material == material) && (((Block) obj).percentage == percentage);
        }

        @Override
        public int hashCode() {
            return Objects.hash(material, percentage);
        }

        public final Material material;
        /** How much of the pattern consists of this block. If the total is not 100 they are in proportion to each other. */
        public final float percentage;
    }
}
