package org.pepsoft.worldpainter;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A noise pattern that divides the world in areas, for instance to use a different block in every one of them. The same
 * settings always result in the same pattern. Instances are immutable and can be used by several threads.
 */
public final class NoisePattern {
    /**
     * @param settings The settings by name; see the {@code KEY_*} constants. Settings that are missing have their default
     *                 value, and values outside the allowed range are limited to it.
     * @throws IllegalArgumentException If a value is not valid.
     */
    public NoisePattern(Map<String, String> settings) {
        type = settings.containsKey(KEY_TYPE) ? Type.valueOf(settings.get(KEY_TYPE)) : Type.SIMPLEX;
        threeDimensional = Boolean.parseBoolean(settings.getOrDefault(KEY_THREE_DIMENSIONAL, "true"));
        scaleX = get(settings, KEY_SCALE_X, 8.0f, 1.0f, MAX_SCALE);
        scaleY = get(settings, KEY_SCALE_Y, 8.0f, 1.0f, MAX_SCALE);
        scaleZ = get(settings, KEY_SCALE_Z, 8.0f, 1.0f, MAX_SCALE);
        octaves = Math.round(get(settings, KEY_OCTAVES, 1.0f, 1.0f, MAX_OCTAVES));
        lacunarity = get(settings, KEY_LACUNARITY, 2.0f, 0.0f, 10.0f);
        gain = get(settings, KEY_GAIN, 0.5f, 0.0f, 10.0f);
        jitter = get(settings, KEY_JITTER, 1.0f, 0.0f, 1.0f);
        w1 = get(settings, KEY_W1, -1.0f, -10.0f, 10.0f);
        w2 = get(settings, KEY_W2, 0.7f, -10.0f, 10.0f);
        w3 = get(settings, KEY_W3, 0.3f, -10.0f, 10.0f);
        range = get(settings, KEY_RANGE, 1.0f, 0.1f, 2.0f);
        seed = Long.parseLong(settings.getOrDefault(KEY_SEED, "0").trim());
    }

    /**
     * Get the pattern for the result of {@link #toString()}.
     *
     * @throws IllegalArgumentException If the text is not valid.
     */
    public static NoisePattern parse(String text) {
        final Map<String, String> settings = new LinkedHashMap<>();
        for (String setting: text.split(";")) {
            final int p = setting.indexOf('=');
            if (p > 0) {
                settings.put(setting.substring(0, p), setting.substring(p + 1));
            }
        }
        return new NoisePattern(settings);
    }

    /**
     * Get all settings, by name.
     */
    public Map<String, String> getSettings() {
        final Map<String, String> settings = new LinkedHashMap<>();
        settings.put(KEY_TYPE, type.name());
        settings.put(KEY_THREE_DIMENSIONAL, Boolean.toString(threeDimensional));
        settings.put(KEY_SCALE_X, Float.toString(scaleX));
        settings.put(KEY_SCALE_Y, Float.toString(scaleY));
        settings.put(KEY_SCALE_Z, Float.toString(scaleZ));
        settings.put(KEY_OCTAVES, Integer.toString(octaves));
        settings.put(KEY_LACUNARITY, Float.toString(lacunarity));
        settings.put(KEY_GAIN, Float.toString(gain));
        settings.put(KEY_JITTER, Float.toString(jitter));
        settings.put(KEY_W1, Float.toString(w1));
        settings.put(KEY_W2, Float.toString(w2));
        settings.put(KEY_W3, Float.toString(w3));
        settings.put(KEY_RANGE, Float.toString(range));
        settings.put(KEY_SEED, Long.toString(seed));
        return settings;
    }

    /**
     * Get the value of the noise for a block. Which values are possible depends on the settings; see
     * {@link #getLevels(float[])}.
     *
     * @param x The X coordinate (west to east).
     * @param y The Y coordinate (north to south).
     * @param z The height.
     */
    public float getValue(int x, int y, int z) {
        if (! threeDimensional) {
            z = 0;
        }
        if (type == Type.WHITE_NOISE) {
            return getRandom(hash(seed, x, y, z));
        }
        double nx = x / (double) scaleX, ny = y / (double) scaleZ, nz = z / (double) scaleY;
        float value = 0.0f, amplitude = 1.0f;
        for (int octave = 0; octave < octaves; octave++) {
            value += amplitude * getNoise(seed + octave * 0x632BE59BD9B4E019L, nx, ny, nz);
            amplitude *= gain;
            nx *= lacunarity;
            ny *= lacunarity;
            nz *= lacunarity;
        }
        if (type == Type.SPLATTER) {
            value += (getRandom(hash(seed ^ 0x5851F42D4C957F2DL, x, y, z)) - 0.5f) * SPLATTER_AMOUNT;
        }
        return value;
    }

    /**
     * Find the values of the noise below which certain parts of the world are.
     *
     * @param parts The parts of the world, from 0 (nothing) to 1 (everything).
     * @return The corresponding values.
     */
    public float[] getLevels(float[] parts) {
        final float[] samples = new float[SAMPLE_COUNT];
        final int size = Math.round(Math.max(Math.max(scaleX, scaleY), scaleZ) * 200);
        for (int i = 0; i < SAMPLE_COUNT; i++) {
            samples[i] = getValue(getCoordinate(i, 0, size), getCoordinate(i, 1, size), getCoordinate(i, 2, size));
        }
        Arrays.sort(samples);
        final float[] levels = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            final int index = Math.round(parts[i] * SAMPLE_COUNT);
            levels[i] = (index <= 0) ? Float.NEGATIVE_INFINITY : ((index >= SAMPLE_COUNT) ? Float.POSITIVE_INFINITY : samples[index]);
        }
        return levels;
    }

    private static int getCoordinate(int index, int axis, int size) {
        return Math.round((getRandom(hash(index, axis, 0, 0)) - 0.5f) * 2 * size);
    }

    private float getNoise(long seed, double x, double y, double z) {
        switch (type) {
            case SIMPLEX:
            case SPLATTER:
                return getSimplexNoise(seed, x, y, z);
            case METABALLS:
                return getMetaballs(seed, x, y, z);
            default:
                return getCellularNoise(seed, x, y, z);
        }
    }

    /** Get simplex noise, which is about from -1 to 1. */
    private static float getSimplexNoise(long seed, double x, double y, double z) {
        // Find the tetrahedron that the point is in
        final double skew = (x + y + z) / 3.0;
        final int i = (int) Math.floor(x + skew), j = (int) Math.floor(y + skew), k = (int) Math.floor(z + skew);
        final double unskew = ((double) i + j + k) / 6.0;
        final double x0 = x - i + unskew, y0 = y - j + unskew, z0 = z - k + unskew;
        final int i1, j1, k1, i2, j2, k2;
        if (x0 >= y0) {
            if (y0 >= z0) {
                i1 = 1; j1 = 0; k1 = 0; i2 = 1; j2 = 1; k2 = 0;
            } else if (x0 >= z0) {
                i1 = 1; j1 = 0; k1 = 0; i2 = 1; j2 = 0; k2 = 1;
            } else {
                i1 = 0; j1 = 0; k1 = 1; i2 = 1; j2 = 0; k2 = 1;
            }
        } else if (y0 < z0) {
            i1 = 0; j1 = 0; k1 = 1; i2 = 0; j2 = 1; k2 = 1;
        } else if (x0 < z0) {
            i1 = 0; j1 = 1; k1 = 0; i2 = 0; j2 = 1; k2 = 1;
        } else {
            i1 = 0; j1 = 1; k1 = 0; i2 = 1; j2 = 1; k2 = 0;
        }
        return (float) (32.0 * (getCorner(seed, i, j, k, x0, y0, z0)
                + getCorner(seed, i + i1, j + j1, k + k1, x0 - i1 + 1 / 6.0, y0 - j1 + 1 / 6.0, z0 - k1 + 1 / 6.0)
                + getCorner(seed, i + i2, j + j2, k + k2, x0 - i2 + 1 / 3.0, y0 - j2 + 1 / 3.0, z0 - k2 + 1 / 3.0)
                + getCorner(seed, i + 1, j + 1, k + 1, x0 - 0.5, y0 - 0.5, z0 - 0.5)));
    }

    private static double getCorner(long seed, int i, int j, int k, double x, double y, double z) {
        final double t = 0.6 - x * x - y * y - z * z;
        if (t <= 0.0) {
            return 0.0;
        }
        // One of the twelve directions to the edges of a cube
        final int gradient = (int) ((hash(seed, i, j, k) >>> 33) % 12);
        final double a = (gradient < 8) ? x : y, b = (gradient < 4) ? y : z;
        final double dot = (((gradient & 1) == 0) ? a : -a) + (((gradient & 2) == 0) ? b : -b);
        return t * t * t * t * dot;
    }

    /** Get noise that depends on the distances to the nearest of a number of randomly placed points. */
    private float getCellularNoise(long seed, double x, double y, double z) {
        final int cellX = (int) Math.floor(x), cellY = (int) Math.floor(y), cellZ = (int) Math.floor(z);
        double first = Double.MAX_VALUE, second = Double.MAX_VALUE, third = Double.MAX_VALUE;
        for (int k = threeDimensional ? -1 : 0; k <= (threeDimensional ? 1 : 0); k++) {
            for (int j = -1; j <= 1; j++) {
                for (int i = -1; i <= 1; i++) {
                    final double distance = getSquareDistance(seed, cellX + i, cellY + j, cellZ + k, x, y, z);
                    if (distance < first) {
                        third = second;
                        second = first;
                        first = distance;
                    } else if (distance < second) {
                        third = second;
                        second = distance;
                    } else if (distance < third) {
                        third = distance;
                    }
                }
            }
        }
        first = Math.sqrt(first);
        second = Math.sqrt(second);
        return (float) ((type == Type.VORONOI_EDGES) ? (second - first) : (w1 * first + w2 * second + w3 * Math.sqrt(third)));
    }

    private float getMetaballs(long seed, double x, double y, double z) {
        final int cellX = (int) Math.floor(x), cellY = (int) Math.floor(y), cellZ = (int) Math.floor(z);
        final int reach = (range > 1.0f) ? 2 : 1;
        double value = 0.0;
        for (int k = threeDimensional ? -reach : 0; k <= (threeDimensional ? reach : 0); k++) {
            for (int j = -reach; j <= reach; j++) {
                for (int i = -reach; i <= reach; i++) {
                    final double t = 1.0 - getSquareDistance(seed, cellX + i, cellY + j, cellZ + k, x, y, z) / (range * range);
                    if (t > 0.0) {
                        value += t * t * t;
                    }
                }
            }
        }
        return (float) value;
    }

    private double getSquareDistance(long seed, int cellX, int cellY, int cellZ, double x, double y, double z) {
        final long hash = hash(seed, cellX, cellY, cellZ);
        final double dx = cellX + getOffset(hash) - x, dy = cellY + getOffset(hash >>> 21) - y;
        final double dz = threeDimensional ? (cellZ + getOffset(hash >>> 42) - z) : 0.0;
        return dx * dx + dy * dy + dz * dz;
    }

    /** Get the position of a point inside its cell, from 21 random bits. */
    private double getOffset(long bits) {
        return 0.5 + ((bits & 0x1fffff) / (double) 0x200000 - 0.5) * jitter;
    }

    private static float getRandom(long hash) {
        return (hash >>> 40) / (float) (1 << 24);
    }

    private static long hash(long seed, int x, int y, int z) {
        long hash = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (y * 0xC2B2AE3D27D4EB4FL) ^ (z * 0x165667B19E3779F9L);
        hash = (hash ^ (hash >>> 30)) * 0xBF58476D1CE4E5B9L;
        hash = (hash ^ (hash >>> 27)) * 0x94D049BB133111EBL;
        return hash ^ (hash >>> 31);
    }

    private static float get(Map<String, String> settings, String key, float defaultValue, float minimum, float maximum) {
        final String text = settings.get(key);
        final float value = (text != null) ? Float.parseFloat(text) : defaultValue;
        return Float.isNaN(value) ? defaultValue : Math.max(minimum, Math.min(maximum, value));
    }

    // java.lang.Object

    /**
     * Get all settings as text. Two patterns with the same text are the same.
     */
    @Override
    public String toString() {
        final StringBuilder sb = new StringBuilder();
        getSettings().forEach((key, value) -> sb.append((sb.length() > 0) ? ";" : "").append(key).append('=').append(value));
        return sb.toString();
    }

    @Override
    public boolean equals(Object obj) {
        return (obj instanceof NoisePattern) && obj.toString().equals(toString());
    }

    @Override
    public int hashCode() {
        return toString().hashCode();
    }

    public final Type type;
    /** Whether the pattern is different at every height, so that it is also visible on the sides of the ground. */
    public final boolean threeDimensional;
    /** The size in blocks from west to east, in height and from north to south. */
    public final float scaleX, scaleY, scaleZ;
    public final int octaves;
    public final float lacunarity, gain, jitter, w1, w2, w3, range;
    public final long seed;

    public static final String KEY_TYPE = "type", KEY_THREE_DIMENSIONAL = "3d", KEY_SCALE_X = "scaleX", KEY_SCALE_Y = "scaleY", KEY_SCALE_Z = "scaleZ",
            KEY_OCTAVES = "octaves", KEY_LACUNARITY = "lacunarity", KEY_GAIN = "gain", KEY_JITTER = "jitter", KEY_W1 = "w1", KEY_W2 = "w2", KEY_W3 = "w3",
            KEY_RANGE = "range", KEY_SEED = "seed";
    public static final int MAX_OCTAVES = 10, MAX_SCALE = 1000;

    private static final int SAMPLE_COUNT = 16384;
    private static final float SPLATTER_AMOUNT = 0.8f;

    public enum Type {
        SIMPLEX("Simplex"), WORLEY("Worley"), VORONOI_EDGES("Voronoi edges"), METABALLS("Metaballs"), WHITE_NOISE("White noise"), SPLATTER("Splatter");

        Type(String displayName) {
            this.displayName = displayName;
        }

        @Override
        public String toString() {
            return displayName;
        }

        private final String displayName;
    }
}
