package org.pepsoft.worldpainter.threedeeview;

import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.ParseException;
import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.Configuration;
import org.pepsoft.worldpainter.biomeschemes.BiomeSchemeManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.awt.image.Raster;
import java.io.*;
import java.lang.ref.SoftReference;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * The textures on the sides of one kind of block, from the Minecraft installation of the user, or from a mod or resource pack.
 * Immutable.
 */
final class BlockTextures {
    private BlockTextures(Texture eastWest, Texture northSouth, Texture top, Texture bottom, Texture plant, String axis, int turns, int customColour) {
        this.customColour = customColour;
        faces = new Texture[] {eastWest, northSouth, top, bottom, plant};
        // The texture of a pillar on its side has to be turned, and that on top of a block which has been turned itself
        final int vertical = "x".equals(axis) ? SWAPPED : TURNS[turns & 3];
        orientations = new int[] {"z".equals(axis) ? SWAPPED : 0, "x".equals(axis) ? SWAPPED : 0, vertical, vertical, 0};
    }

    /**
     * Whether textures can be shown. Until they have been loaded this is assumed to be the case.
     */
    static boolean isAvailable() {
        return (! loaded) || (files != null);
    }

    /**
     * Get the textures of a material, or {@code null} if there are none.
     */
    static BlockTextures get(Material material) {
        synchronized (BlockTextures.class) {
            ensureLoaded();
            if ((files == null) || (material.namespace == null)) {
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
     * Get the exact shape of a material, or {@code null} if it is not available or not needed.
     *
     * @param part   See {@link EntityModel}.
     * @param shape  The shape of the material according to {@link BlockShapes}.
     * @param colour The colour of the material.
     */
    static BlockModel getModel(Material material, int part, int shape, int colour) {
        synchronized (BlockTextures.class) {
            ensureLoaded();
            if ((files == null) || (material.namespace == null) || (shape == 0) || (shape == BlockShapes.LEAVES)) {
                return null;
            }
            try {
                return BlockModel.get(material, part, shape, colour);
            } catch (RuntimeException e) {
                logger.warn("Could not determine the shape of {} for the 3D view", material, e);
                return null;
            }
        }
    }

    /** Get the name of a block the way Minecraft shows it. */
    static String getName(Material material) {
        synchronized (BlockTextures.class) {
            ensureLoaded();
            final String id = material.simpleName;
            if ((files != null) && (material.namespace != null)) {
                final Map<String, String> blockNames = names.computeIfAbsent(material.namespace, BlockTextures::loadNames);
                String name = blockNames.get(id.replace('/', '.'));
                if ((name == null) && id.contains("wall_")) {
                    // On a wall it has the same name
                    name = blockNames.get(id.replace("wall_", ""));
                }
                if (name != null) {
                    return name;
                }
            }
            return toName(id.substring(id.lastIndexOf('/') + 1));
        }
    }

    /** Get the name of the mod to which a block belongs, or "Minecraft". */
    static String getModName(Material material) {
        if (material.namespace == null) {
            return "Minecraft";
        }
        synchronized (BlockTextures.class) {
            final String name = (files != null) ? files.getModName(material.namespace) : null;
            return (name != null) ? name : toName(material.namespace);
        }
    }

    /** Load what Minecraft calls the blocks in a namespace. */
    private static Map<String, String> loadNames(String namespace) {
        final String prefix = "block." + namespace + '.';
        final Map<String, String> result = new HashMap<>();
        for (byte[] data: files.getAll(namespace + ":lang/en_us.json")) {
            try {
                final JSONObject language = ResourceFiles.parseJson(data);
                if (language != null) {
                    for (Object entry: language.entrySet()) {
                        final String key = (String) ((Map.Entry<?, ?>) entry).getKey();
                        final Object value = ((Map.Entry<?, ?>) entry).getValue();
                        if (key.startsWith(prefix) && (value instanceof String)) {
                            // Without codes for colours
                            result.put(key.substring(prefix.length()), ((String) value).replaceAll("\u00a7.", ""));
                        }
                    }
                }
            } catch (ParseException e) {
                logger.warn("Could not read the names of the blocks of {}", namespace, e);
            }
        }
        return result;
    }

    /** Make a readable name from an identifier. */
    static String toName(String id) {
        final StringBuilder result = new StringBuilder();
        for (String word: id.split("[_.\\-]")) {
            if (! word.isEmpty()) {
                result.append((result.length() > 0) ? " " : "").append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
            }
        }
        return result.toString();
    }

    /**
     * Forget everything, because the user has chosen other mods or resource packs. Existing views will not change.
     */
    static void reload() {
        synchronized (BlockTextures.class) {
            loaded = false;
            files = null;
            names.clear();
            parsed.clear();
            textures.clear();
        }
    }

    /** Whether the textures have been loaded, and are available. */
    static boolean isLoaded() {
        synchronized (BlockTextures.class) {
            return loaded && (files != null);
        }
    }

    /**
     * Get the colour of a block, if that is different from normal because its texture comes from a mod or a resource pack, or
     * {@code -1} otherwise.
     */
    static int getCustomColour(Material material) {
        final BlockTextures blockTextures = get(material);
        if (blockTextures != null) {
            return blockTextures.customColour;
        } else if (material.modded) {
            // Some mods describe blocks in their own way. In that case at least give it the colour of the item
            final BufferedImage icon = BlockIcon.create(material, 16);
            return (icon != null) ? Texture.getAverage(icon.getRGB(0, 0, 16, 16, null, 0, 16)) : -1;
        }
        return -1;
    }

    /** Whether a texture comes from a mod or a resource pack. */
    static boolean isCustomTexture(String name) {
        return files.isCustom(getFileName("textures", name, ".png"));
    }

    private static void ensureLoaded() {
        if (! loaded) {
            try {
                load();
            } catch (IOException | RuntimeException e) {
                logger.error("Could not load the textures for the 3D view", e);
                files = null;
            }
            loaded = true;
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
        final int orientation = orientations[face];
        int texelX = ((orientation & SWAPPED) != 0) ? row : column, texelY = ((orientation & SWAPPED) != 0) ? column : row;
        texelX = ((orientation & FLIPPED_X) != 0) ? (max - texelX) : texelX;
        texelY = ((orientation & FLIPPED_Y) != 0) ? (max - texelY) : texelY;
        return apply(texture.levels[level][texelX | (texelY << bits)], colour);
    }

    /** Apply a pixel of a texture to a colour. */
    private static int apply(int texel, int colour) {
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

    /**
     * Get how the texture of a side of the block has to be placed; a combination of {@link #SWAPPED}, {@link #FLIPPED_X} and
     * {@link #FLIPPED_Y}, in that order.
     */
    int getOrientation(int face) {
        return orientations[face];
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
        final Configuration config = Configuration.getInstance();
        files = new ResourceFiles(jar, (config != null) ? config.getThreeDeeResources() : Collections.emptyList());
    }

    /**
     * Get the name of the file with something.
     *
     * @param id What it is, with or without a namespace.
     */
    private static String getFileName(String directory, String id, String extension) {
        final int colon = id.indexOf(':');
        return ((colon != -1) ? id.substring(0, colon + 1) : PREFIX) + directory + '/' + id.substring(colon + 1) + extension;
    }

    private static BlockTextures create(Material material) {
        final JSONObject blockState = getJson(getFileName("blockstates", material.name, ".json"));
        if (blockState == null) {
            return null;
        }
        final JSONObject variant = getVariant(blockState, material);
        if ((variant == null) || (! (variant.get("model") instanceof String))) {
            return null;
        }

        final Map<String, String> variables = new HashMap<>();
        JSONArray elements = getElements((String) variant.get("model"), variables);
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
        final String axis = getProperty(material, "axis");
        final int turns = ((getInt(variant, "x") % 180 == 0) && (! Boolean.TRUE.equals(variant.get("uvlock")))) ? (getInt(variant, "y") / 90) : 0;
        int customColour = -1;
        final boolean modded = ! material.namespace.equals("minecraft");
        if (modded || ((overlay == null) && (isCustomTexture(northSouth) || isCustomTexture(top) || isCustomTexture(any)))) {
            // The tables don't contain the colour, so derive it from the texture. From far away the top is the most visible,
            // except for tree trunks
            final int[] pixels = getPixels((plant != null) ? plant : ((material.getProperty("axis") != null) ? northSouth : top));
            customColour = (pixels != null) ? Texture.getAverage(pixels) : -1;
            if ((customColour != -1) && isTinted(elements)) {
                // The texture is usually grey, and the game gives it a colour that depends on the biome
                customColour = modded ? tint(customColour, Texture.isGrey(customColour) ? BlockModel.GRASS_TINT : 0xffffff) : -1;
            } else if (customColour != -1) {
                // Give every side its actual colour
                return new BlockTextures(getTexture(eastWest, customColour), getTexture(northSouth, customColour), getTexture(top, customColour),
                        getTexture(bottom, customColour), getTexture((plant != null) ? plant : any, null, true), axis, turns, customColour);
            }
        }
        return new BlockTextures(getTexture(eastWest, overlay, false), getTexture(northSouth, overlay, false), getTexture(top, null, false),
                getTexture(bottom, null, false), getTexture((plant != null) ? plant : any, null, true), axis, turns, customColour);
    }

    /** Whether the game changes the colour of some of the sides. */
    private static boolean isTinted(JSONArray elements) {
        if (elements != null) {
            for (Object element: elements) {
                final Object faces = ((JSONObject) element).get("faces");
                if (faces instanceof JSONObject) {
                    for (Object face: ((JSONObject) faces).values()) {
                        if ((face instanceof JSONObject) && (getInt((JSONObject) face, "tintindex", -1) >= 0)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /** Multiply a colour by another one. */
    static int tint(int colour, int tint) {
        return (colour & 0xff000000) | ((((colour >> 16) & 0xff) * ((tint >> 16) & 0xff) / 255) << 16)
                | ((((colour >> 8) & 0xff) * ((tint >> 8) & 0xff) / 255) << 8) | ((colour & 0xff) * (tint & 0xff) / 255);
    }

    /**
     * Combine a model with the ones it is based on.
     *
     * @param variables The map to which to add the textures.
     * @return The elements of which the model consists, or {@code null} if there are none.
     */
    static JSONArray getElements(String modelName, Map<String, String> variables) {
        JSONArray elements = null;
        for (int i = 0; (i < 20) && (modelName != null); i++) {
            final JSONObject model = getJson(getFileName("models", modelName, ".json"));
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
        return elements;
    }

    /** Get all models of which a block with the properties of a material consists. */
    static List<JSONObject> getVariants(Material material) {
        final JSONObject blockState = getJson(getFileName("blockstates", material.name, ".json"));
        if (blockState == null) {
            return Collections.emptyList();
        } else if (! (blockState.get("multipart") instanceof JSONArray)) {
            final JSONObject variant = getVariant(blockState, material);
            return (variant != null) ? Collections.singletonList(variant) : Collections.emptyList();
        }
        final List<JSONObject> result = new ArrayList<>();
        for (Object part: (JSONArray) blockState.get("multipart")) {
            if (matches(((JSONObject) part).get("when"), material)) {
                Object variant = ((JSONObject) part).get("apply");
                if ((variant instanceof JSONArray) && (! ((JSONArray) variant).isEmpty())) {
                    variant = ((JSONArray) variant).get(0);
                }
                if (variant instanceof JSONObject) {
                    result.add((JSONObject) variant);
                }
            }
        }
        return result;
    }

    /** Whether a condition for part of a block applies to a material. */
    private static boolean matches(Object condition, Material material) {
        if (! (condition instanceof JSONObject)) {
            return true;
        }
        for (Object entry: ((JSONObject) condition).entrySet()) {
            final String key = (String) ((Map.Entry<?, ?>) entry).getKey();
            final Object value = ((Map.Entry<?, ?>) entry).getValue();
            final boolean matches;
            if (key.equals("OR") || key.equals("AND")) {
                boolean any = false, all = true;
                for (Object part: (JSONArray) value) {
                    final boolean partMatches = matches(part, material);
                    any |= partMatches;
                    all &= partMatches;
                }
                matches = key.equals("OR") ? any : all;
            } else {
                matches = Arrays.asList(value.toString().split("\\|")).contains(getProperty(material, key));
            }
            if (! matches) {
                return false;
            }
        }
        return true;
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
            final JSONArray parts = (JSONArray) blockState.get("multipart");
            JSONObject bestPart = (JSONObject) parts.get(0);
            for (Object part: parts) {
                // The one for the right direction, for the blocks that have one
                final Object condition = ((JSONObject) part).get("when");
                if ((condition instanceof JSONObject) && (((JSONObject) condition).get("facing") instanceof String) && ((JSONObject) condition).get("facing").equals(getProperty(material, "facing"))) {
                    bestPart = (JSONObject) part;
                    break;
                }
            }
            result = bestPart.get("apply");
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
        return getInt(object, key, 0);
    }

    private static int getInt(JSONObject object, String key, int defaultValue) {
        return (object.get(key) instanceof Number) ? ((Number) object.get(key)).intValue() : defaultValue;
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

    static String resolve(String name, Map<String, String> variables) {
        if ((name != null) && variables.containsKey(name)) {
            // Some models leave out the #
            name = variables.get(name);
        }
        for (int i = 0; (i < 20) && (name != null) && name.startsWith("#"); i++) {
            name = variables.get(name.substring(1));
        }
        return ((name != null) && (! name.startsWith("#"))) ? stripNamespace(name) : null;
    }

    private static String stripNamespace(String name) {
        return name.startsWith(PREFIX) ? name.substring(PREFIX.length()) : name;
    }

    /**
     * Get the contents of a file with a description of something, or {@code null} if it does not exist.
     */
    static JSONObject getJson(String directory, String id) {
        return getJson(getFileName(directory, id, ".json"));
    }

    private static JSONObject getJson(String name) {
        final Object known = getParsed(name);
        if (known != null) {
            return (JSONObject) known;
        }
        final byte[] data = files.get(name);
        if (data == null) {
            return null;
        }
        try {
            final JSONObject json = ResourceFiles.parseJson(data);
            parsed.put(name, new SoftReference<>(json));
            return json;
        } catch (ParseException e) {
            logger.warn("Could not parse {} for the 3D view: {}", name, e.toString().replace('\n', ' '));
            // Don't try again
            files.remove(name);
            return null;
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

    /**
     * Get a texture that gets its actual colours when it is applied to a particular colour.
     */
    private static Texture getTexture(String name, int colour) {
        final String key = name + "||" + colour;
        if (! textures.containsKey(key)) {
            final int[] pixels = getPixels(name);
            textures.put(key, (pixels != null) ? new Texture(pixels, colour) : null);
        }
        return textures.get(key);
    }

    /**
     * Get a texture for a model.
     *
     * @param region    The part that is needed, in sixteenths of the texture. If the texture is larger than normal, the result
     *                  contains only that part.
     * @param mapColour Whether it should have the colour of the block on the map, instead of the actual one.
     * @param tint      The colour by which to multiply it, if it should not have the colour of the block on the map.
     * @return The texture, or {@code null} if it does not exist.
     */
    static Texture getModelTexture(String name, double[] region, boolean mapColour, int tint) {
        final BufferedImage image = getImage(name);
        if (image == null) {
            return null;
        }
        final boolean part = image.getWidth() > 16;
        final String key = name + '|' + (part ? Arrays.toString(region) : "") + '|' + mapColour + '|' + tint;
        return textures.computeIfAbsent(key, ignored -> {
            final int[] pixels = getPixels(image, part ? region : FULL, isCustomTexture(name));
            for (int i = 0; i < 256; i++) {
                pixels[i] = tint(pixels[i], tint);
            }
            return new Texture(pixels, mapColour ? RELATIVE : ABSOLUTE, part);
        });
    }

    /** Get the average colour of a block according to its textures, or {@code -1} if it is not known. */
    static int getAverageColour(Material material) {
        final BlockTextures blockTextures = get(material);
        return ((blockTextures != null) && (blockTextures.faces[FACE_NORTH_SOUTH] != null)) ? blockTextures.faces[FACE_NORTH_SOUTH].average : -1;
    }

    /** Whether the average colour of a texture is more or less the specified one. */
    static boolean isSimilar(String name, int colour) {
        final BufferedImage image = getImage(name);
        if ((image == null) || (image.getWidth() > 16)) {
            return false;
        }
        final long[] totals = new long[4];
        for (int pixel: getPixels(image, FULL, false)) {
            if (Texture.isOpaque(pixel)) {
                totals[0]++;
                totals[1] += (pixel >> 16) & 0xff;
                totals[2] += (pixel >> 8) & 0xff;
                totals[3] += pixel & 0xff;
            }
        }
        final long count = Math.max(totals[0], 1);
        return Math.abs(totals[1] / count - ((colour >> 16) & 0xff)) + Math.abs(totals[2] / count - ((colour >> 8) & 0xff)) + Math.abs(totals[3] / count - (colour & 0xff)) < 60;
    }

    /** Get the pixels of (the first frame of) a texture, or {@code null} if it does not exist. */
    private static int[] getPixels(String name) {
        final BufferedImage image = getImage(name);
        return (image != null) ? getPixels(image, FULL, isCustomTexture(name)) : null;
    }

    /** Many blocks use the same files, so remember what was in them, as long as there is enough memory. */
    private static Object getParsed(String name) {
        final SoftReference<Object> reference = parsed.get(name);
        return (reference != null) ? reference.get() : null;
    }

    static BufferedImage getImage(String name) {
        final String fileName = getFileName("textures", name, ".png");
        final Object known = getParsed(fileName);
        if (known != null) {
            return (BufferedImage) known;
        }
        final byte[] data = files.get(fileName);
        if (data == null) {
            return null;
        }
        BufferedImage image;
        try {
            image = ImageIO.read(new ByteArrayInputStream(data));
        } catch (IOException e) {
            throw new RuntimeException("Could not read texture " + name, e);
        }
        final int originalWidth = files.getOriginalWidth(fileName);
        if ((image != null) && (originalWidth > 0) && (image.getWidth() > originalWidth)) {
            // Everything assumes that it has the normal size
            image = scale(image, originalWidth);
        }
        parsed.put(fileName, new SoftReference<>(image));
        return image;
    }

    private static BufferedImage scale(BufferedImage image, int width) {
        final int height = Math.max((int) ((long) image.getHeight() * width / image.getWidth()), 1);
        final BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                result.setRGB(x, y, getAverage(image, (double) x * image.getWidth() / width, (double) y * image.getHeight() / height,
                        (double) (x + 1) * image.getWidth() / width, (double) (y + 1) * image.getHeight() / height));
            }
        }
        return result;
    }

    /** Get the average colour of an area of an image, or zero if you can see through most of it. */
    private static int getAverage(BufferedImage image, double x1, double y1, double x2, double y2) {
        final int left = clamp(Math.min(x1, x2), image.getWidth()), right = Math.max(clamp(Math.ceil(Math.max(x1, x2)) - 1, image.getWidth()), left);
        final int top = clamp(Math.min(y1, y2), image.getHeight()), bottom = Math.max(clamp(Math.ceil(Math.max(y1, y2)) - 1, image.getHeight()), top);
        final boolean grey = isGrey(image);
        long red = 0, green = 0, blue = 0, alpha = 0;
        int count = 0;
        for (int y = top; y <= bottom; y++) {
            for (int x = left; x <= right; x++) {
                final int pixel = getPixel(image, x, y, grey);
                if (Texture.isOpaque(pixel)) {
                    alpha += pixel >>> 24;
                    red += (pixel >> 16) & 0xff;
                    green += (pixel >> 8) & 0xff;
                    blue += pixel & 0xff;
                    count++;
                }
            }
        }
        if (count * 2 < (right - left + 1) * (bottom - top + 1)) {
            return 0;
        }
        return ((int) (alpha / count) << 24) | ((int) (red / count) << 16) | ((int) (green / count) << 8) | (int) (blue / count);
    }

    /** Whether an image only contains a brightness. */
    private static boolean isGrey(BufferedImage image) {
        return (image.getRaster().getNumBands() <= 2) && (! (image.getColorModel() instanceof IndexColorModel));
    }

    static int getPixel(BufferedImage image, int x, int y) {
        return getPixel(image, x, y, isGrey(image));
    }

    private static int getPixel(BufferedImage image, int x, int y, boolean grey) {
        if (grey) {
            // Java would convert the brightness from a different colour space
            final Raster raster = image.getRaster();
            final int value = raster.getSample(x, y, 0) * 255 / ((1 << raster.getSampleModel().getSampleSize(0)) - 1);
            return (image.getRGB(x, y) & 0xff000000) | (value * 0x10101);
        }
        return image.getRGB(x, y);
    }

    /**
     * Get part of a texture as 16 by 16 pixels.
     *
     * @param region The left, top, right and bottom, in sixteenths of the texture.
     * @param smooth Whether to use the average colours if the texture is larger than that, instead of those of some pixels.
     */
    private static int[] getPixels(BufferedImage image, double[] region, boolean smooth) {
        final boolean grey = isGrey(image);
        final int size = image.getWidth();
        final int[] result = new int[256];
        for (int i = 0; i < 256; i++) {
            if (smooth && (size > 16)) {
                final double unit = size / 16.0, width = (region[2] - region[0]) / 16, height = (region[3] - region[1]) / 16;
                final double left = (region[0] + (i & 0xf) * width) * unit, top = (region[1] + (i >> 4) * height) * unit;
                result[i] = getAverage(image, left, top, left + width * unit, top + height * unit);
                continue;
            }
            final int x = clamp((region[0] + ((i & 0xf) + 0.5) / 16 * (region[2] - region[0])) * size / 16, size);
            final int y = clamp((region[1] + ((i >> 4) + 0.5) / 16 * (region[3] - region[1])) * size / 16, size);
            result[i] = getPixel(image, x, y, grey);
        }
        return result;
    }

    private static int clamp(double value, int size) {
        return Math.max(0, Math.min((int) Math.floor(value), size - 1));
    }

    /** See {@link #getCustomColour(Material)}. */
    private final int customColour;
    private final Texture[] faces;
    private final int[] orientations;

    static final int FACE_EAST_WEST = 0, FACE_NORTH_SOUTH = 1, FACE_TOP = 2, FACE_BOTTOM = 3, FACE_PLANT = 4;

    /** Whether the horizontal and vertical axes of a texture trade places, and whether they run in the other direction. */
    static final int SWAPPED = 1, FLIPPED_X = 2, FLIPPED_Y = 4;
    /** The orientations of the top of a block that has been turned clockwise zero to three quarter turns. */
    private static final int[] TURNS = {0, SWAPPED | FLIPPED_Y, FLIPPED_X | FLIPPED_Y, SWAPPED | FLIPPED_X};

    // The kinds of pixels: see through, a colour by which to multiply the colour of the block, or the actual colour
    private static final int TRANSPARENT = 0, RELATIVE = 1, ABSOLUTE = 2;
    /** The number of resolutions: 16, 8, 4 and 2 pixels per block. */
    private static final int LEVELS = 4;
    /** Per namespace what Minecraft calls the blocks. Loaded when it is needed. */
    private static final Map<String, Map<String, String>> names = new HashMap<>();
    private static final double[] FULL = {0, 0, 16, 16};
    static final int TEXTURE_LENGTH = 16 * 16 + 8 * 8 + 4 * 4 + 2 * 2;
    private static final String PREFIX = "minecraft:";
    private static final Logger logger = LoggerFactory.getLogger(BlockTextures.class);

    private static final Map<String, Map<String, String>> DEFAULT_PROPERTIES = loadDefaultProperties();
    /** The relevant files, or {@code null} if there are no textures. */
    private static ResourceFiles files;
    private static final Map<String, SoftReference<Object>> parsed = new HashMap<>();
    private static final Map<String, Texture> textures = new HashMap<>();
    private static volatile boolean loaded;

    /**
     * A texture at different resolutions.
     */
    static final class Texture {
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
            fill(coloured, overlay, plant && (count > 0) && (difference / count > 8), plant, false, red, green, blue, count);
            part = false;
            average = getAverage(red, green, blue, Math.max(count, 1));
        }

        /**
         * Create a texture that gets its actual colours when it is applied to a particular colour.
         */
        Texture(int[] pixels, int colour) {
            fill(pixels, null, false, false, true, (colour >> 16) & 0xff, (colour >> 8) & 0xff, colour & 0xff, 1);
            part = false;
            average = Math.max(getAverage(pixels), 0);
        }

        /**
         * @param kind {@link #RELATIVE} or {@link #ABSOLUTE}.
         * @param part Whether this is only part of an image.
         */
        Texture(int[] pixels, int kind, boolean part) {
            long red = 0, green = 0, blue = 0;
            int count = 0;
            for (int pixel: pixels) {
                if (isOpaque(pixel)) {
                    red += (pixel >> 16) & 0xff;
                    green += (pixel >> 8) & 0xff;
                    blue += pixel & 0xff;
                    count++;
                }
            }
            fill(pixels, null, kind == ABSOLUTE, true, false, red, green, blue, Math.max(count, 1));
            this.part = part;
            average = getAverage(red, green, blue, Math.max(count, 1));
        }

        /** Get the average colour of the pixels that can't be seen through, or {@code -1} if there are none. */
        static int getAverage(int[] pixels) {
            long red = 0, green = 0, blue = 0;
            int count = 0;
            for (int pixel: pixels) {
                if (isOpaque(pixel)) {
                    red += (pixel >> 16) & 0xff;
                    green += (pixel >> 8) & 0xff;
                    blue += pixel & 0xff;
                    count++;
                }
            }
            return (count > 0) ? getAverage(red, green, blue, count) : -1;
        }

        static boolean isGrey(int colour) {
            final int r = (colour >> 16) & 0xff, g = (colour >> 8) & 0xff, b = colour & 0xff;
            return Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) < 16;
        }

        private static int getAverage(long red, long green, long blue, int count) {
            return ((int) (red / count) << 16) | ((int) (green / count) << 8) | (int) (blue / count);
        }

        /**
         * @param exact Whether to use the actual colour of pixels that are too bright to express as a colour relative to that of
         *              the block.
         */
        private void fill(int[] coloured, int[] overlay, boolean absolute, boolean plant, boolean exact, long red, long green, long blue, int count) {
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
                    int kind = (totals[RELATIVE][0] >= totals[ABSOLUTE][0]) ? RELATIVE : ABSOLUTE;
                    final int[] total = totals[kind];
                    if (exact && ((getRatio(total[1], total[0], red, count) == 255) || (getRatio(total[2], total[0], green, count) == 255) || (getRatio(total[3], total[0], blue, count) == 255))) {
                        kind = ABSOLUTE;
                    }
                    levels[level][i] = (kind == ABSOLUTE)
                            ? ((ABSOLUTE << 24) | ((total[1] / total[0]) << 16) | ((total[2] / total[0]) << 8) | (total[3] / total[0]))
                            : ((RELATIVE << 24) | (getRatio(total[1], total[0], red, count) << 16) | (getRatio(total[2], total[0], green, count) << 8) | getRatio(total[3], total[0], blue, count));
                }
            }
        }

        /**
         * Whether this contains only part of an image, instead of all of it.
         */
        boolean isPart() {
            return part;
        }

        /**
         * Whether most of a part of the image can't be seen through.
         *
         * @param region The left, top, right and bottom, in sixteenths of the image.
         */
        boolean isMostlyOpaque(double[] region) {
            final int x1 = part ? 0 : clamp(region[0], 16), y1 = part ? 0 : clamp(region[1], 16);
            final int x2 = part ? 16 : Math.max(clamp(region[2] - 0.01, 16) + 1, x1 + 1), y2 = part ? 16 : Math.max(clamp(region[3] - 0.01, 16) + 1, y1 + 1);
            int count = 0;
            for (int y = y1; y < y2; y++) {
                for (int x = x1; x < x2; x++) {
                    count += ((levels[0][x | (y << 4)] >>> 24) != TRANSPARENT) ? 1 : 0;
                }
            }
            return count * 4 >= (x2 - x1) * (y2 - y1) * 3;
        }

        /**
         * Get the colour of a pixel, or {@code -1} if it is transparent. See {@link BlockTextures#apply}.
         *
         * @param u The horizontal location in the image, from zero to one.
         */
        int apply(int colour, double u, double v, double size) {
            int level = 0;
            for (double texelSize = 1.0 / 16; (texelSize < size) && (level < LEVELS - 1); texelSize *= 2) {
                level++;
            }
            final int bits = 4 - level, max = (1 << bits) - 1;
            return BlockTextures.apply(levels[level][Math.max(0, Math.min((int) (u * (max + 1)), max)) | (Math.max(0, Math.min((int) (v * (max + 1)), max)) << bits)], colour);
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
        private final boolean part;
        final int average;
    }
}
