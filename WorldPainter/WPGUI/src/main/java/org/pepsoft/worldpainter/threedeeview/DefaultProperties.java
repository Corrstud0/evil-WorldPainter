package org.pepsoft.worldpainter.threedeeview;

import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * The default properties of all blocks, which come from the reports of Minecraft's data generator. Minecraft versions after
 * 26.1 leave out the properties of blocks of which they all have their default value.
 */
public final class DefaultProperties {
    private DefaultProperties() {
        // Prevent instantiation
    }

    /**
     * Get the default properties of a block. Empty if it has none, or if they are not known.
     *
     * @param name The name including the namespace.
     */
    public static Map<String, String> get(String name) {
        return PROPERTIES.getOrDefault(name, Collections.emptyMap());
    }

    private static Map<String, Map<String, String>> load() {
        final Map<String, Map<String, String>> result = new HashMap<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(Objects.requireNonNull(DefaultProperties.class.getResourceAsStream("default-properties.txt")), StandardCharsets.UTF_8))) {
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                final int space = line.indexOf(' ');
                final Map<String, String> properties = new HashMap<>();
                for (String property: line.substring(space + 1).split(",")) {
                    final int equals = property.indexOf('=');
                    properties.put(property.substring(0, equals), property.substring(equals + 1));
                }
                result.put("minecraft:" + line.substring(0, space), Collections.unmodifiableMap(properties));
            }
        } catch (IOException | RuntimeException e) {
            LoggerFactory.getLogger(DefaultProperties.class).error("Could not read the default properties of blocks", e);
        }
        return result;
    }

    private static final Map<String, Map<String, String>> PROPERTIES = load();
}
