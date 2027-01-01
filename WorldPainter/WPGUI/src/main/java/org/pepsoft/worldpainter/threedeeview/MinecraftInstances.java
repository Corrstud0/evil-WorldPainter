package org.pepsoft.worldpainter.threedeeview;

import org.pepsoft.util.SystemUtils;
import org.pepsoft.worldpainter.util.MinecraftUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.stream.Stream;

/**
 * Finds the copies of Minecraft with mods or resource packs that have been installed with the most common launchers.
 */
public final class MinecraftInstances {
    private MinecraftInstances() {
        // Prevent instantiation
    }

    /**
     * Find the copies of Minecraft that have mods or active resource packs, in alphabetical order.
     */
    public static List<Instance> find() {
        final List<Instance> instances = new ArrayList<>();
        final File minecraftDir = MinecraftUtil.findMinecraftDir();
        if (minecraftDir != null) {
            add(instances, minecraftDir, "Minecraft", "Minecraft Launcher");
        }
        for (File libraries: MinecraftUtil.findPrismLauncherLibraries()) {
            for (File directory: list(new File(libraries.getParentFile(), "instances"))) {
                final File gameDirectory = new File(directory, "minecraft");
                add(instances, gameDirectory.isDirectory() ? gameDirectory : new File(directory, ".minecraft"), getPrismName(directory), "Prism Launcher");
            }
        }
        final File home = new File(System.getProperty("user.home"));
        for (File directory: list(new File(home, "curseforge/minecraft/Instances"))) {
            add(instances, directory, directory.getName(), "CurseForge");
        }
        final String appData = SystemUtils.isWindows() ? System.getenv("APPDATA") : null;
        final File data = (appData != null) ? new File(appData) : new File(home, SystemUtils.isMac() ? "Library/Application Support" : ".local/share");
        for (String name: new String[] {"ModrinthApp", "com.modrinth.theseus"}) {
            for (File directory: list(new File(data, name + "/profiles"))) {
                add(instances, directory, directory.getName(), "Modrinth");
            }
        }
        instances.sort(Comparator.comparing(instance -> instance.name, String.CASE_INSENSITIVE_ORDER));
        return instances;
    }

    /**
     * Get the name of a file, or of the copy of Minecraft to which a directory belongs.
     */
    static String getName(File file) {
        if (file.getName().equals("minecraft") || file.getName().equals(".minecraft")) {
            final File parent = file.getParentFile();
            return ((parent != null) && new File(parent, "instance.cfg").isFile()) ? getPrismName(parent) : "Minecraft";
        }
        return file.getName();
    }

    /**
     * Describe what a directory of a copy of Minecraft contributes.
     */
    static String getDescription(File gameDirectory) {
        return getDescription(ResourceFiles.getMods(gameDirectory).size(), ResourceFiles.getActivePacks(gameDirectory).size());
    }

    private static String getDescription(int modCount, int packCount) {
        return modCount + ((modCount == 1) ? " mod, " : " mods, ") + packCount + ((packCount == 1) ? " active resource pack" : " active resource packs");
    }

    private static void add(List<Instance> instances, File directory, String name, String launcher) {
        if (directory.isDirectory()) {
            final int modCount = ResourceFiles.getMods(directory).size(), packCount = ResourceFiles.getActivePacks(directory).size();
            if ((modCount > 0) || (packCount > 0)) {
                instances.add(new Instance(directory, name, launcher + ", " + getDescription(modCount, packCount)));
            }
        }
    }

    /** Get the name that the user has given to an instance. */
    private static String getPrismName(File directory) {
        final File settings = new File(directory, "instance.cfg");
        if (settings.isFile()) {
            try (Stream<String> lines = Files.lines(settings.toPath(), StandardCharsets.UTF_8)) {
                final String line = lines.filter(s -> s.startsWith("name=")).findFirst().orElse(null);
                if ((line != null) && (line.length() > 5)) {
                    return line.substring(5);
                }
            } catch (IOException | UncheckedIOException e) {
                logger.debug("Could not read {}", settings, e);
            }
        }
        return directory.getName();
    }

    private static List<File> list(File directory) {
        final File[] directories = directory.listFiles(file -> file.isDirectory() && (! file.getName().startsWith(".")));
        return (directories != null) ? Arrays.asList(directories) : Collections.emptyList();
    }

    private static final Logger logger = LoggerFactory.getLogger(MinecraftInstances.class);

    public static final class Instance {
        Instance(File directory, String name, String description) {
            this.directory = directory;
            this.name = name;
            this.description = description;
        }

        public final File directory;
        public final String name, description;
    }
}
