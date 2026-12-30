package org.pepsoft.worldpainter.threedeeview;

import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.json.simple.parser.ParseException;
import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.biomeschemes.BiomeSchemeManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.awt.image.Raster;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * The textures on the sides of one kind of block, from the Minecraft installation of the user. Immutable.
 */
final class BlockTextures {
    private BlockTextures(Texture eastWest, Texture northSouth, Texture top, Texture bottom, Texture plant, String axis) {
        faces = new Texture[] {eastWest, northSouth, top, bottom, plant};
        // The texture of a pillar on its side has to be turned
        turned = new boolean[] {"z".equals(axis), "x".equals(axis), "x".equals(axis), "x".equals(axis), false};
    }

    /**
     * Whether textures can be shown. Until they have been loaded this is assumed to be the case.
     */
    static boolean isAvailable() {
        return (! loaded) || (! files.isEmpty());
    }

    /**
     * Get the textures of a material, or {@code null} if there are none.
     */
    static BlockTextures get(Material material) {
        synchronized (BlockTextures.class) {
            if (! loaded) {
                try {
                    load();
                } catch (IOException | RuntimeException e) {
                    logger.error("Could not load the textures for the 3D view", e);
                    files.clear();
                }
                loaded = true;
            }
            if (files.isEmpty() || (! material.name.startsWith(PREFIX))) {
                return null;
            }
            try {
                return create(material);
            } catch (RuntimeException e) {
                logger.warn("Could not determine the textures of {} for the 3D view", material, e);
                return null;
            }
        }
    }

    /**
     * Apply the texture to a colour.
     *
     * @param face   The side of the block; one of the {@code FACE_} constants.
     * @param colour The average colour of the block.
     * @param u      The horizontal location, from zero to one. For the top this is towards the east.
     * @param v      The vertical location, from zero to one, from top to bottom. For the top this is towards the south.
     * @param size   The size of a pixel on the screen, in blocks.
     * @return The colour, or {@code -1} if the block is transparent here.
     */
    int apply(int face, int colour, double u, double v, double size) {
        final Texture texture = faces[face];
        if (texture == null) {
            return colour;
        }
        int level = 0;
        for (double texelSize = 1.0 / 16; (texelSize < size) && (level < LEVELS); texelSize *= 2) {
            level++;
        }
        if (level == LEVELS) {
            // Too small to see any details
            if (face != FACE_PLANT) {
                return colour;
            }
            level--;
        }
        final int bits = 4 - level, max = (1 << bits) - 1;
        final int column = Math.max(0, Math.min((int) (u * (max + 1)), max)), row = Math.max(0, Math.min((int) (v * (max + 1)), max));
        final int texel = texture.levels[level][turned[face] ? (row | (column << bits)) : (column | (row << bits))];
        switch (texel >>> 24) {
            case TRANSPARENT:
                return -1;
            case ABSOLUTE:
                return texel & 0xffffff;
            default:
                return (Math.min((((colour >> 16) & 0xff) * ((texel >> 16) & 0xff)) >> 7, 255) << 16)
                        | (Math.min((((colour >> 8) & 0xff) * ((texel >> 8) & 0xff)) >> 7, 255) << 8)
                        | Math.min(((colour & 0xff) * (texel & 0xff)) >> 7, 255);
        }
    }

    /**
     * Get something that identifies the texture of a side of the block, or {@code null} if it has none.
     */
    Object getTexture(int face) {
        return faces[face];
    }

    /** Whether the texture of a side of the block has to be turned a quarter turn. */
    boolean isTurned(int face) {
        return turned[face];
    }

    /**
     * Get the pixels of a texture, from the highest to the lowest resolution. The highest eight bits contain the kind: zero
     * for transparent, one for a colour relative to the one of the block, where 128 is equal, and two for a colour.
     *
     * @param texture What {@link #getTexture(int)} returned.
     * @param target  Where to put the {@link #TEXTURE_LENGTH} pixels.
     */
    static void getPixels(Object texture, int[] target, int offset) {
        for (int[] level: ((Texture) texture).levels) {
            System.arraycopy(level, 0, target, offset, level.length);
            offset += level.length;
        }
    }

    private static void load() throws IOException {
        final File jar = BiomeSchemeManager.getLatestMinecraftJar();
        if (jar == null) {
            logger.info("No Minecraft installation found; not showing textures in the 3D view");
            return;
        }
        logger.info("Loading textures for the 3D view from {}", jar);
        // Don't keep the file open, since that might get in the way of Minecraft or its launcher
        try (JarFile jarFile = new JarFile(jar)) {
            for (Enumeration<JarEntry> e = jarFile.entries(); e.hasMoreElements(); ) {
                final JarEntry entry = e.nextElement();
                final String name = entry.getName();
                if (name.startsWith(ASSETS) && (name.startsWith("blockstates/", ASSETS.length()) || name.startsWith("models/block/", ASSETS.length())
                        || (name.startsWith("textures/block/", ASSETS.length()) && name.endsWith(".png")))) {
                    try (InputStream in = jarFile.getInputStream(entry)) {
                        files.put(name.substring(ASSETS.length()), in.readAllBytes());
                    }
                }
            }
        }
    }

    private static BlockTextures create(Material material) {
        final JSONObject blockState = getJson("blockstates/" + material.name.substring(PREFIX.length()) + ".json");
        if (blockState == null) {
            return null;
        }
        final JSONObject variant = getVariant(blockState, material);
        if ((variant == null) || (! (variant.get("model") instanceof String))) {
            return null;
        }

        // Combine the model with the ones it is based on
        final Map<String, String> variables = new HashMap<>();
        JSONArray elements = null;
        String modelName = (String) variant.get("model");
        for (int i = 0; (i < 20) && (modelName != null); i++) {
            final JSONObject model = getJson("models/" + stripNamespace(modelName) + ".json");
            if (model == null) {
                break;
            }
            if (model.get("textures") instanceof JSONObject) {
                for (Object entry: ((JSONObject) model.get("textures")).entrySet()) {
                    Object value = ((Map.Entry<?, ?>) entry).getValue();
                    if (value instanceof JSONObject) {
                        // Newer versions of Minecraft can specify additional properties
                        value = ((JSONObject) value).get("sprite");
                    }
                    if (value instanceof String) {
                        variables.putIfAbsent((String) ((Map.Entry<?, ?>) entry).getKey(), (String) value);
                    }
                }
            }
            if ((elements == null) && (model.get("elements") instanceof JSONArray)) {
                elements = (JSONArray) model.get("elements");
            }
            modelName = (String) model.get("parent");
        }

        if (material.name.endsWith("_shelf")) {
            // Its texture contains all sides next to each other. Use the one of the wood it is made of instead
            elements = null;
        }

        String northSouth = getTexture(elements, variables, "north", "south"), eastWest = getTexture(elements, variables, "west", "east");
        String top = getTexture(elements, variables, "up"), bottom = getTexture(elements, variables, "down");
        String any = null;
        for (String name: new String[] {northSouth, eastWest, top, bottom, resolve("#particle", variables)}) {
            if (any == null) {
                any = name;
            }
        }
        if (any == null) {
            return null;
        }
        northSouth = (northSouth != null) ? northSouth : ((eastWest != null) ? eastWest : any);
        eastWest = (eastWest != null) ? eastWest : northSouth;
        top = (top != null) ? top : any;
        bottom = (bottom != null) ? bottom : top;
        if (getInt(variant, "x") % 180 != 0) {
            final String previousTop = top;
            top = northSouth;
            bottom = northSouth;
            northSouth = previousTop;
        }
        if (getInt(variant, "y") % 180 != 0) {
            final String previousNorthSouth = northSouth;
            northSouth = eastWest;
            eastWest = previousNorthSouth;
        }

        final String overlay = material.name.equals("minecraft:grass_block") ? resolve("#overlay", variables) : null;
        final String plant = resolve("#cross", variables);
        return new BlockTextures(getTexture(eastWest, overlay, false), getTexture(northSouth, overlay, false), getTexture(top, null, false),
                getTexture(bottom, null, false), getTexture((plant != null) ? plant : any, null, true), getProperty(material, "axis"));
    }

    /** Find the description of a block that matches the properties of a material best. */
    private static JSONObject getVariant(JSONObject blockState, Material material) {
        Object result = null;
        if (blockState.get("variants") instanceof JSONObject) {
            int lowestMismatches = Integer.MAX_VALUE;
            for (Object entry: ((JSONObject) blockState.get("variants")).entrySet()) {
                int mismatches = 0;
                for (String condition: ((String) ((Map.Entry<?, ?>) entry).getKey()).split(",")) {
                    final int p = condition.indexOf('=');
                    if ((p > 0) && (! condition.substring(p + 1).equals(getProperty(material, condition.substring(0, p))))) {
                        mismatches++;
                    }
                }
                if (mismatches < lowestMismatches) {
                    lowestMismatches = mismatches;
                    result = ((Map.Entry<?, ?>) entry).getValue();
                }
            }
        } else if ((blockState.get("multipart") instanceof JSONArray) && (! ((JSONArray) blockState.get("multipart")).isEmpty())) {
            result = ((JSONObject) ((JSONArray) blockState.get("multipart")).get(0)).get("apply");
        }
        if ((result instanceof JSONArray) && (! ((JSONArray) result).isEmpty())) {
            result = ((JSONArray) result).get(0);
        }
        return (result instanceof JSONObject) ? (JSONObject) result : null;
    }

    /**
     * Get a property of a material. Minecraft versions after 26.1 leave out the properties of blocks of which they all
     * have their default value, such as logs that stand upright.
     */
    private static String getProperty(Material material, String property) {
        final String value = material.getProperty(property);
        if (value != null) {
            return value;
        }
        final String defaultValue = DEFAULT_PROPERTIES.getOrDefault(material.name, Collections.emptyMap()).get(property);
        // For blocks from later versions
        return ((defaultValue == null) && property.equals("axis")) ? "y" : defaultValue;
    }

    /** Read the default properties of all blocks, which come from the reports of Minecraft's data generator. */
    private static Map<String, Map<String, String>> loadDefaultProperties() {
        final Map<String, Map<String, String>> result = new HashMap<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(Objects.requireNonNull(BlockTextures.class.getResourceAsStream("default-properties.txt")), StandardCharsets.UTF_8))) {
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                final int space = line.indexOf(' ');
                final Map<String, String> properties = new HashMap<>();
                for (String property: line.substring(space + 1).split(",")) {
                    final int equals = property.indexOf('=');
                    properties.put(property.substring(0, equals), property.substring(equals + 1));
                }
                result.put(PREFIX + line.substring(0, space), properties);
            }
        } catch (IOException | RuntimeException e) {
            logger.error("Could not read the default properties of blocks", e);
        }
        return result;
    }

    private static int getInt(JSONObject object, String key) {
        return (object.get(key) instanceof Number) ? ((Number) object.get(key)).intValue() : 0;
    }

    private static String getTexture(JSONArray elements, Map<String, String> variables, String... directions) {
        if (elements != null) {
            for (Object element: elements) {
                final Object faces = ((JSONObject) element).get("faces");
                for (String direction: directions) {
                    final Object face = (faces instanceof JSONObject) ? ((JSONObject) faces).get(direction) : null;
                    if ((face instanceof JSONObject) && (((JSONObject) face).get("texture") instanceof String)) {
                        final String name = resolve((String) ((JSONObject) face).get("texture"), variables);
                        if (name != null) {
                            return name;
                        }
                    }
                }
            }
        }
        return null;
    }

    private static String resolve(String name, Map<String, String> variables) {
        for (int i = 0; (i < 20) && (name != null) && name.startsWith("#"); i++) {
            name = variables.get(name.substring(1));
        }
        return ((name != null) && (! name.startsWith("#"))) ? stripNamespace(name) : null;
    }

    private static String stripNamespace(String name) {
        return name.startsWith(PREFIX) ? name.substring(PREFIX.length()) : name;
    }

    private static JSONObject getJson(String name) {
        final byte[] data = files.get(name);
        if (data == null) {
            return null;
        }
        try {
            final Object json = new JSONParser().parse(new String(data, StandardCharsets.UTF_8));
            return (json instanceof JSONObject) ? (JSONObject) json : null;
        } catch (ParseException e) {
            throw new RuntimeException("Could not parse " + name, e);
        }
    }

    private static Texture getTexture(String name, String overlay, boolean plant) {
        final String key = name + '|' + overlay + '|' + plant;
        if (! textures.containsKey(key)) {
            final int[] pixels = getPixels(name), overlayPixels = (overlay != null) ? getPixels(overlay) : null;
            textures.put(key, (pixels != null) ? new Texture(pixels, overlayPixels, plant) : null);
        }
        return textures.get(key);
    }

    /** Get the pixels of (the first frame of) a texture, or {@code null} if it does not exist. */
    private static int[] getPixels(String name) {
        final byte[] data = files.get("textures/" + name + ".png");
        if (data == null) {
            return null;
        }
        final BufferedImage image;
        try {
            image = ImageIO.read(new ByteArrayInputStream(data));
        } catch (IOException e) {
            throw new RuntimeException("Could not read texture " + name, e);
        }
        if (image == null) {
            return null;
        }
        final Raster raster = image.getRaster();
        final boolean grey = (raster.getNumBands() <= 2) && (! (image.getColorModel() instanceof IndexColorModel));
        final int size = Math.min(image.getWidth(), image.getHeight());
        final int[] result = new int[256];
        for (int i = 0; i < 256; i++) {
            final int x = (i & 0xf) * size / 16, y = (i >> 4) * size / 16;
            if (grey) {
                // Java would convert the brightness from a different colour space
                final int value = raster.getSample(x, y, 0) * 255 / ((1 << raster.getSampleModel().getSampleSize(0)) - 1);
                result[i] = (image.getRGB(x, y) & 0xff000000) | (value * 0x10101);
            } else {
                result[i] = image.getRGB(x, y);
            }
        }
        return result;
    }

    private final Texture[] faces;
    private final boolean[] turned;

    static final int FACE_EAST_WEST = 0, FACE_NORTH_SOUTH = 1, FACE_TOP = 2, FACE_BOTTOM = 3, FACE_PLANT = 4;

    // The kinds of pixels: see through, a colour by which to multiply the colour of the block, or the actual colour
    private static final int TRANSPARENT = 0, RELATIVE = 1, ABSOLUTE = 2;
    /** The number of resolutions: 16, 8, 4 and 2 pixels per block. */
    private static final int LEVELS = 4;
    static final int TEXTURE_LENGTH = 16 * 16 + 8 * 8 + 4 * 4 + 2 * 2;
    private static final String PREFIX = "minecraft:", ASSETS = "assets/minecraft/";
    private static final Logger logger = LoggerFactory.getLogger(BlockTextures.class);

    private static final Map<String, Map<String, String>> DEFAULT_PROPERTIES = loadDefaultProperties();
    /** The contents of the relevant files. Empty if there are no textures. */
    private static final Map<String, byte[]> files = new HashMap<>();
    private static final Map<String, Texture> textures = new HashMap<>();
    private static volatile boolean loaded;

    /**
     * A texture at different resolutions.
     */
    private static final class Texture {
        /**
         * @param overlay If specified, only the pixels which are covered by this take on the colour of the block.
         * @param plant   Whether to use the actual colours, except if the texture is grey, which means that Minecraft
         *                gives it a colour that depends on the biome.
         */
        Texture(int[] pixels, int[] overlay, boolean plant) {
            final int[] coloured = pixels.clone();
            if (overlay != null) {
                for (int i = 0; i < 256; i++) {
                    if (isOpaque(overlay[i])) {
                        coloured[i] = overlay[i];
                    }
                }
            }
            long red = 0, green = 0, blue = 0, difference = 0;
            int count = 0;
            for (int i = 0; i < 256; i++) {
                final int pixel = coloured[i];
                if (isOpaque(pixel) && ((overlay == null) || isOpaque(overlay[i]))) {
                    final int r = (pixel >> 16) & 0xff, g = (pixel >> 8) & 0xff, b = pixel & 0xff;
                    red += r;
                    green += g;
                    blue += b;
                    difference += Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b));
                    count++;
                }
            }
            final boolean absolute = plant && (count > 0) && (difference / count > 8);
            for (int level = 0; level < LEVELS; level++) {
                final int size = 16 >> level, step = 1 << level;
                levels[level] = new int[size * size];
                for (int i = 0; i < size * size; i++) {
                    // Average the pixels of the most common kind
                    final int[][] totals = new int[3][4];
                    for (int j = 0; j < step * step; j++) {
                        final int index = ((i % size) * step + j % step) + ((i / size) * step + j / step) * 16, pixel = coloured[index];
                        final int kind = (! isOpaque(pixel)) ? TRANSPARENT : ((absolute || ((overlay != null) && (! isOpaque(overlay[index])))) ? ABSOLUTE : RELATIVE);
                        totals[kind][0]++;
                        totals[kind][1] += (pixel >> 16) & 0xff;
                        totals[kind][2] += (pixel >> 8) & 0xff;
                        totals[kind][3] += pixel & 0xff;
                    }
                    final int opaqueCount = totals[RELATIVE][0] + totals[ABSOLUTE][0];
                    // Plants would disappear in the distance if they had to cover most of the area
                    if (opaqueCount * (plant ? 4 : 2) < step * step || (opaqueCount == 0)) {
                        continue;
                    }
                    final int kind = (totals[RELATIVE][0] >= totals[ABSOLUTE][0]) ? RELATIVE : ABSOLUTE;
                    final int[] total = totals[kind];
                    levels[level][i] = (kind == ABSOLUTE)
                            ? ((ABSOLUTE << 24) | ((total[1] / total[0]) << 16) | ((total[2] / total[0]) << 8) | (total[3] / total[0]))
                            : ((RELATIVE << 24) | (getRatio(total[1], total[0], red, count) << 16) | (getRatio(total[2], total[0], green, count) << 8) | getRatio(total[3], total[0], blue, count));
                }
            }
        }

        /** Get the brightness relative to the average, where 128 is equal. */
        private static int getRatio(int total, int count, long averageTotal, int averageCount) {
            final double average = Math.max((double) averageTotal / averageCount, 8.0);
            return (int) Math.min(Math.round(128.0 * total / count / average), 255);
        }

        private static boolean isOpaque(int pixel) {
            return (pixel >>> 24) >= 26;
        }

        final int[][] levels = new int[LEVELS][];
    }
}
