package org.pepsoft.worldpainter.sync;

import org.jnbt.*;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.json.simple.parser.ParseException;
import org.pepsoft.minecraft.Chunk;
import org.pepsoft.minecraft.Material;
import org.pepsoft.minecraft.TileEntity;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What makes some blocks look different from others of the same kind, which Minecraft doesn't keep with the block itself: the text on
 * signs, the patterns on banners and the skins of heads. It is remembered as an additional property of the block, and only used for
 * showing it. The server keeps the original.
 */
@SuppressWarnings("unchecked") // JSON
public final class BlockDetails {
    private BlockDetails() {
        // Prevent instantiation
    }

    /**
     * Find the details of all blocks in a chunk.
     *
     * @return Per position (the level above the lowest height, times 256, plus the column) the value of the property.
     */
    static Map<Integer, String> find(Chunk chunk, int minHeight) {
        final List<TileEntity> blockEntities = chunk.getTileEntities();
        if ((blockEntities == null) || blockEntities.isEmpty()) {
            return Collections.emptyMap();
        }
        final Map<Integer, String> result = new HashMap<>();
        for (TileEntity blockEntity: blockEntities) {
            final String id = blockEntity.getId();
            if (id == null) {
                continue;
            }
            final JSONObject details;
            try {
                switch (id.substring(id.indexOf(':') + 1)) {
                    case "sign":
                    case "hanging_sign":
                        details = readSign(blockEntity.toNBT());
                        break;
                    case "banner":
                        details = readBanner(blockEntity.toNBT());
                        break;
                    case "skull":
                        details = readHead(blockEntity.toNBT());
                        break;
                    default:
                        continue;
                }
            } catch (RuntimeException e) {
                // It was made by a player or a plugin, so it could contain anything. Then it is just shown without it
                continue;
            }
            if (details != null) {
                result.put(((blockEntity.getY() - minHeight) << 8) | ((blockEntity.getZ() & 0xf) << 4) | (blockEntity.getX() & 0xf),
                        Base64.getUrlEncoder().withoutPadding().encodeToString(details.toJSONString().getBytes(StandardCharsets.UTF_8)));
            }
        }
        return result;
    }

    static Material add(Material material, String details) {
        final Map<String, String> properties = (material.getProperties() != null) ? new HashMap<>(material.getProperties()) : new HashMap<>();
        properties.put(PROPERTY, details);
        return Material.get(material.name, properties);
    }

    /** Get the actual block. */
    public static Material remove(Material material) {
        if (! isPresent(material)) {
            return material;
        }
        final Map<String, String> properties = new HashMap<>(material.getProperties());
        properties.remove(PROPERTY);
        return Material.get(material.name, properties.isEmpty() ? null : properties);
    }

    public static boolean isPresent(Material material) {
        return material.getProperty(PROPERTY) != null;
    }

    /** Whether the name of a block, which includes its properties, contains details. */
    static boolean isPresent(String name) {
        return name.contains(PROPERTY + '=');
    }

    /**
     * Get the details of a block, or {@code null} if it doesn't have any.
     *
     * <p>For a sign "front" and "back", each of which has "lines" (lists of pieces of text, each followed by its colour or an empty
     * text), "colour" and "glowing". For a banner "patterns", a list of names, each followed by its colour. For a head "skin"; see
     * {@link #isSkin(String)}.
     */
    public static JSONObject get(Material material) {
        final String value = material.getProperty(PROPERTY);
        if (value != null) {
            try {
                final Object details = new JSONParser().parse(new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8));
                return (details instanceof JSONObject) ? (JSONObject) details : null;
            } catch (ParseException | IllegalArgumentException e) {
                return null;
            }
        }
        return null;
    }

    /** Whether something can be the name of a skin on the server of Minecraft. */
    public static boolean isSkin(String name) {
        return (name != null) && SKIN.matcher(name).matches();
    }

    // Signs

    private static JSONObject readSign(CompoundTag tag) {
        final JSONObject result = new JSONObject();
        for (String side: new String[] {"front", "back"}) {
            final Tag text = tag.getTag(side + "_text");
            if (text instanceof CompoundTag) {
                final Tag messages = ((CompoundTag) text).getTag("messages");
                if (messages instanceof ListTag) {
                    addSide(result, side, ((ListTag<Tag>) messages).getValue(), getString((CompoundTag) text, "color"), ((CompoundTag) text).getTag("has_glowing_text"));
                }
            }
        }
        if (tag.containsTag("Text1")) {
            // Before Minecraft 1.20
            final List<Tag> lines = new ArrayList<>();
            for (int i = 1; i <= 4; i++) {
                lines.add(tag.getTag("Text" + i));
            }
            addSide(result, "front", lines, getString(tag, "Color"), tag.getTag("GlowingText"));
        }
        return result.isEmpty() ? null : result;
    }

    private static void addSide(JSONObject result, String side, List<Tag> messages, String colour, Tag glowing) {
        final JSONArray lines = new JSONArray();
        boolean empty = true;
        for (int i = 0; i < Math.min(messages.size(), 4); i++) {
            final JSONArray line = new JSONArray();
            addText(line, toJson(messages.get(i), 0), "", 0);
            lines.add(line);
            empty &= line.isEmpty();
        }
        if (! empty) {
            final JSONObject text = new JSONObject();
            text.put("lines", lines);
            text.put("colour", (colour != null) ? colour : "black");
            if ((glowing instanceof ByteTag) && (((ByteTag) glowing).getValue() != 0)) {
                text.put("glowing", true);
            }
            result.put(side, text);
        }
    }

    /** Convert a text to what it would be in a file of a resource pack. */
    private static Object toJson(Tag tag, int depth) {
        if ((tag == null) || (depth > MAX_DEPTH)) {
            return "";
        } else if (tag instanceof StringTag) {
            final String text = ((StringTag) tag).getValue();
            if ((depth == 0) && JSON.matcher(text).matches()) {
                // Before Minecraft 1.21.5
                try {
                    return new JSONParser().parse(text);
                } catch (ParseException e) {
                    // Then it is just text
                }
            }
            return text;
        } else if (tag instanceof CompoundTag) {
            final JSONObject result = new JSONObject();
            ((CompoundTag) tag).getValue().forEach((key, value) -> result.put(key, toJson(value, depth + 1)));
            // In a list with different kinds of things they are wrapped
            return ((result.size() == 1) && result.containsKey("")) ? result.get("") : result;
        } else if (tag instanceof ListTag) {
            final JSONArray result = new JSONArray();
            ((ListTag<Tag>) tag).getValue().forEach(value -> result.add(toJson(value, depth + 1)));
            return result;
        } else {
            return (tag instanceof NumberTag) ? ((NumberTag) tag).longValue() : null;
        }
    }

    /**
     * Add the visible parts of a text to a line.
     *
     * @param colour The colour if it doesn't have its own, or an empty text for the one of the sign.
     */
    private static void addText(JSONArray line, Object text, String colour, int depth) {
        if (depth > MAX_DEPTH) {
            return;
        } else if (text instanceof String) {
            int length = 0;
            for (int i = 0; i < line.size(); i += 2) {
                length += ((String) line.get(i)).length();
            }
            final String visible = ((String) text).replaceAll("\u00a7.|\\p{Cc}", "");
            if ((! visible.isEmpty()) && (length < MAX_LINE_LENGTH)) {
                line.add(visible.substring(0, Math.min(visible.length(), MAX_LINE_LENGTH - length)));
                line.add(colour);
            }
        } else if (text instanceof JSONArray) {
            // The first one determines how the others look
            final JSONArray parts = (JSONArray) text;
            for (int i = 0; i < parts.size(); i++) {
                addText(line, parts.get(i), ((i > 0) && (parts.get(0) instanceof JSONObject)) ? getColour((JSONObject) parts.get(0), colour) : colour, depth + 1);
            }
        } else if (text instanceof JSONObject) {
            final JSONObject object = (JSONObject) text;
            final String ownColour = getColour(object, colour);
            for (String key: new String[] {"text", "fallback", "translate", "keybind"}) {
                if (object.get(key) instanceof String) {
                    addText(line, object.get(key), ownColour, depth + 1);
                    break;
                }
            }
            if (object.get("extra") instanceof JSONArray) {
                for (Object part: (JSONArray) object.get("extra")) {
                    addText(line, part, ownColour, depth + 1);
                }
            }
        } else if (text != null) {
            // Numbers are allowed too
            addText(line, text.toString(), colour, depth + 1);
        }
    }

    private static String getColour(JSONObject text, String defaultColour) {
        return ((text.get("color") instanceof String) && COLOUR.matcher((String) text.get("color")).matches()) ? (String) text.get("color") : defaultColour;
    }

    // Banners

    private static JSONObject readBanner(CompoundTag tag) {
        final Tag patterns = tag.getTag("patterns");
        if (! (patterns instanceof ListTag)) {
            return null;
        }
        final JSONArray list = new JSONArray();
        for (Tag pattern: ((ListTag<Tag>) patterns).getValue()) {
            if ((list.size() < MAX_PATTERNS * 2) && (pattern instanceof CompoundTag)) {
                final Tag kind = ((CompoundTag) pattern).getTag("pattern");
                // It can also be described on the spot, instead of in a data pack
                final String name = (kind instanceof CompoundTag) ? getString((CompoundTag) kind, "asset_id") : getString((CompoundTag) pattern, "pattern");
                final String colour = getString((CompoundTag) pattern, "color");
                if ((name != null) && ID.matcher(name).matches() && (colour != null)) {
                    list.add(name);
                    list.add(colour);
                }
            }
        }
        if (list.isEmpty()) {
            return null;
        }
        final JSONObject result = new JSONObject();
        result.put("patterns", list);
        return result;
    }

    // Heads

    private static JSONObject readHead(CompoundTag tag) {
        final String skin = findSkin(tag, 0);
        if (skin == null) {
            return null;
        }
        final JSONObject result = new JSONObject();
        result.put("skin", skin);
        return result;
    }

    /** Different versions of Minecraft keep it in different places, but it always looks the same. */
    private static String findSkin(Tag tag, int depth) {
        if (depth > MAX_DEPTH) {
            return null;
        } else if (tag instanceof StringTag) {
            final String value = ((StringTag) tag).getValue();
            if (value.length() >= 80) {
                try {
                    final Matcher matcher = SKIN_ADDRESS.matcher(new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8));
                    if (matcher.find() && isSkin(matcher.group(1))) {
                        return matcher.group(1);
                    }
                } catch (IllegalArgumentException e) {
                    // It is something else, such as the signature
                }
            }
        } else if (tag instanceof CompoundTag) {
            for (Tag value: ((CompoundTag) tag).getValue().values()) {
                final String skin = findSkin(value, depth + 1);
                if (skin != null) {
                    return skin;
                }
            }
        } else if (tag instanceof ListTag) {
            for (Tag value: ((ListTag<Tag>) tag).getValue()) {
                final String skin = findSkin(value, depth + 1);
                if (skin != null) {
                    return skin;
                }
            }
        }
        return null;
    }

    private static String getString(CompoundTag tag, String name) {
        final Tag value = tag.getTag(name);
        return (value instanceof StringTag) ? ((StringTag) value).getValue() : null;
    }

    /** The value is encoded, so that it doesn't contain any characters that have a meaning in the name of a block. */
    private static final String PROPERTY = "wp_details";
    private static final int MAX_DEPTH = 12, MAX_LINE_LENGTH = 80, MAX_PATTERNS = 16;
    private static final Pattern SKIN = Pattern.compile("[0-9a-f]{32,64}"), SKIN_ADDRESS = Pattern.compile("\"SKIN\"\\s*:\\s*\\{[^{}]*?textures\\.minecraft\\.net/texture/([0-9a-f]+)\"");
    private static final Pattern COLOUR = Pattern.compile("[a-z_]+|#[0-9a-fA-F]{6}"), ID = Pattern.compile("[a-z0-9_.:/-]+");
    private static final Pattern JSON = Pattern.compile("\\{\\s*\".*}|\\[\\s*[\"{].*]|\"(\\\\.|[^\"\\\\])*\"|\\{}", Pattern.DOTALL);
}
