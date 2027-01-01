package org.pepsoft.worldpainter;

import org.pepsoft.util.FileUtils;
import org.pepsoft.worldpainter.threedeeview.MinecraftInstances;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.*;

/**
 * The noise presets that the user has saved on this computer.
 */
public final class NoisePresets {
    private NoisePresets() {
        // Prevent instantiation
    }

    /**
     * Get all presets, in alphabetical order.
     */
    public static List<NoisePreset> getAll() {
        return new ArrayList<>(getFiles().keySet());
    }

    /**
     * Save a preset, instead of the existing one with the same name if there is one.
     *
     * @param previousName The name that the preset had before, or {@code null} if it is new.
     */
    public static void save(NoisePreset preset, String previousName) throws IOException {
        final Map<NoisePreset, File> files = getFiles();
        final Set<File> oldFiles = new HashSet<>();
        files.forEach((existing, file) -> {
            if (existing.name.equalsIgnoreCase(preset.name) || existing.name.equalsIgnoreCase(previousName)) {
                oldFiles.add(file);
            }
        });
        final File directory = getDirectory();
        Files.createDirectories(directory.toPath());
        final String fileName = FileUtils.sanitiseName(preset.name);
        File file = new File(directory, fileName + SUFFIX);
        // Different names can result in the same file name
        for (int i = 2; file.exists() && (! oldFiles.contains(file)); i++) {
            file = new File(directory, fileName + " (" + i + ")" + SUFFIX);
        }
        preset.save(file);
        oldFiles.remove(file);
        for (File oldFile: oldFiles) {
            Files.deleteIfExists(oldFile.toPath());
        }
    }

    public static void delete(NoisePreset preset) throws IOException {
        for (Map.Entry<NoisePreset, File> entry: getFiles().entrySet()) {
            if (entry.getKey().name.equalsIgnoreCase(preset.name)) {
                Files.deleteIfExists(entry.getValue().toPath());
            }
        }
    }

    /**
     * Find the presets of the Noise Painter of the Axiom mod in all copies of Minecraft on this computer.
     *
     * @return The files, with the name of the copy of Minecraft they belong to. Files with the same contents as an earlier
     * one are left out.
     */
    static Map<File, String> findAxiomPresets() {
        final Map<File, String> found = new LinkedHashMap<>();
        final Set<String> contents = new HashSet<>();
        for (MinecraftInstances.Instance instance: MinecraftInstances.find()) {
            final File[] files = new File(instance.directory, "config/axiom/tool_presets/noise_painter").listFiles((dir, name) -> name.endsWith(".nbt") && (! name.startsWith(".")));
            if (files != null) {
                Arrays.sort(files);
                for (File file: files) {
                    try {
                        if ((file.length() <= MAX_FILE_SIZE) && contents.add(Base64.getEncoder().encodeToString(Files.readAllBytes(file.toPath())))) {
                            found.put(file, instance.name);
                        }
                    } catch (IOException e) {
                        logger.warn("Could not read {}", file, e);
                    }
                }
            }
        }
        return found;
    }

    private static Map<NoisePreset, File> getFiles() {
        final Map<NoisePreset, File> presets = new TreeMap<>(Comparator.comparing((NoisePreset preset) -> preset.name, String.CASE_INSENSITIVE_ORDER).thenComparing(System::identityHashCode));
        final File[] files = getDirectory().listFiles((dir, name) -> name.endsWith(SUFFIX));
        if (files != null) {
            for (File file: files) {
                try {
                    presets.put(NoisePreset.load(file), file);
                } catch (IOException e) {
                    logger.warn("Could not read noise preset {}", file, e);
                }
            }
        }
        return presets;
    }

    private static File getDirectory() {
        return new File(Configuration.getConfigDir(), "noise_presets");
    }

    private static final String SUFFIX = ".properties";
    private static final long MAX_FILE_SIZE = 1024 * 1024;
    private static final Logger logger = LoggerFactory.getLogger(NoisePresets.class);
}
