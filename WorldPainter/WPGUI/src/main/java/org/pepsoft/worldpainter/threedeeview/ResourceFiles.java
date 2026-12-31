package org.pepsoft.worldpainter.threedeeview;

import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.json.simple.parser.ParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The files which describe what blocks look like, from the Minecraft installation of the user, and from the mods and resource
 * packs that the user has chosen. What belongs to a mod is read when the first block of that mod is needed. Not thread safe.
 *
 * <p>The files are identified by their namespace and their path inside that, for instance
 * {@code minecraft:blockstates/stone.json}.
 */
final class ResourceFiles {
    /**
     * @param minecraftJar The Minecraft jar.
     * @param resources    The mods and resource packs, with the ones that take precedence first. See
     *                     {@link #expand(List)}.
     */
    ResourceFiles(File minecraftJar, List<File> resources) throws IOException {
        sources.add(new Source(minecraftJar));
        format = sources.get(0).getFormat();
        for (File file: expand(resources)) {
            try {
                final Source source = new Source(file);
                sources.add(source);
                source.modNames.forEach(modNames::putIfAbsent);
            } catch (IOException | RuntimeException e) {
                logger.warn("Could not read {} for the 3D view", file, e);
            }
        }
        sources.forEach(source -> source.index(format));
    }

    /**
     * Determine which files to use, in the order in which they have to be read, so that the ones that take precedence are last.
     *
     * @param resources Mods, resource packs, directories with those, and directories in which a copy of Minecraft keeps its
     *                  mods and resource packs, with the ones that take precedence first. Resource packs always take
     *                  precedence over mods, as in Minecraft.
     */
    static List<File> expand(List<File> resources) {
        final Set<File> mods = new LinkedHashSet<>(), packs = new LinkedHashSet<>();
        final List<File> reversed = new ArrayList<>(resources);
        Collections.reverse(reversed);
        for (File file: reversed) {
            if (isMod(file)) {
                mods.add(file);
            } else if (file.isFile() || isPack(file)) {
                packs.add(file);
            } else if (isGameDirectory(file)) {
                mods.addAll(getMods(file));
                packs.addAll(getActivePacks(file));
            } else {
                for (File child: list(file)) {
                    (isMod(child) ? mods : packs).add(child);
                }
            }
        }
        final List<File> result = new ArrayList<>(mods);
        result.addAll(packs);
        return result;
    }

    /** Whether something is a directory in which a copy of Minecraft keeps its settings, mods and resource packs. */
    static boolean isGameDirectory(File directory) {
        return directory.isDirectory() && (! isPack(directory))
                && (new File(directory, "options.txt").isFile() || new File(directory, "mods").isDirectory() || new File(directory, "resourcepacks").isDirectory());
    }

    static List<File> getMods(File gameDirectory) {
        final List<File> mods = list(new File(gameDirectory, "mods")).stream().filter(ResourceFiles::isMod).collect(Collectors.toList());
        final File scripts = new File(gameDirectory, "kubejs");
        if (new File(scripts, "assets").isDirectory()) {
            // Blocks that have been added by a modpack
            mods.add(scripts);
        }
        return mods;
    }

    /** Get the resource packs that are turned on in a copy of Minecraft, with the ones that take precedence last. */
    static List<File> getActivePacks(File gameDirectory) {
        final List<File> packs = new ArrayList<>();
        final File options = new File(gameDirectory, "options.txt");
        if (options.isFile()) {
            try (Stream<String> lines = Files.lines(options.toPath(), StandardCharsets.UTF_8)) {
                final String line = lines.filter(s -> s.startsWith("resourcePacks:")).findFirst().orElse(null);
                if (line != null) {
                    for (Object name: (JSONArray) new JSONParser().parse(line.substring(line.indexOf(':') + 1))) {
                        final String fileName = name.toString().startsWith("file/") ? name.toString().substring(5) : name.toString();
                        final File file = new File(new File(gameDirectory, "resourcepacks"), fileName);
                        if (file.exists() && (! fileName.isEmpty())) {
                            packs.add(file);
                        }
                    }
                }
            } catch (IOException | UncheckedIOException | ParseException | ClassCastException e) {
                logger.warn("Could not determine the resource packs in {}", options, e);
            }
        }
        return packs;
    }

    /** Whether something is an unpacked resource pack, or mod. */
    static boolean isPack(File directory) {
        return directory.isDirectory() && (new File(directory, "pack.mcmeta").isFile() || new File(directory, "assets").isDirectory());
    }

    private static boolean isMod(File file) {
        return file.isFile() && file.getName().toLowerCase(Locale.ROOT).endsWith(".jar");
    }

    /** Get the mods and resource packs that are directly inside a directory. */
    private static List<File> list(File directory) {
        final File[] files = directory.listFiles(file -> isPack(file) || (file.isFile() && file.getName().toLowerCase(Locale.ROOT).matches(".*\\.(jar|zip)")));
        if (files == null) {
            return Collections.emptyList();
        }
        Arrays.sort(files);
        return Arrays.asList(files);
    }

    /**
     * Get the contents of a file, or {@code null} if it does not exist.
     */
    byte[] get(String name) {
        load(name.substring(0, name.indexOf(':')));
        final Object file = files.get(name);
        if (file instanceof LargeFile) {
            final LargeFile largeFile = (LargeFile) file;
            try {
                return largeFile.source.read(largeFile.location);
            } catch (IOException | RuntimeException e) {
                logger.warn("Could not read {} from {}", largeFile.location, largeFile.source.file, e);
                files.remove(name);
                return null;
            }
        }
        return (byte[]) file;
    }

    /** Forget a file, because it can't be read. */
    void remove(String name) {
        files.remove(name);
    }

    /**
     * Get the contents of all files with the same name, with the ones that take precedence last. Only for languages.
     */
    List<byte[]> getAll(String name) {
        load(name.substring(0, name.indexOf(':')));
        return languages.getOrDefault(name, Collections.emptyList());
    }

    /**
     * Whether a file comes from a mod or a resource pack.
     */
    boolean isCustom(String name) {
        load(name.substring(0, name.indexOf(':')));
        return customFiles.contains(name);
    }

    /**
     * Get the width of an image before it was replaced by a resource pack, or zero if it was not replaced.
     */
    int getOriginalWidth(String name) {
        return originalWidths.getOrDefault(name, 0);
    }

    /**
     * Get the name of the mod with a particular namespace, or {@code null} if it is not known.
     */
    String getModName(String namespace) {
        return modNames.get(namespace);
    }

    private void load(String namespace) {
        if (! loadedNamespaces.add(namespace)) {
            return;
        }
        for (Source source: sources) {
            if (! source.namespaces.contains(namespace)) {
                continue;
            }
            final boolean custom = source != sources.get(0);
            try {
                source.read(namespace, (path, size, location, in) -> {
                    final String name = namespace + ':' + path;
                    if (size > MAX_FILE_SIZE) {
                        logger.warn("Skipping {} in {} because it is too large", location, source.file);
                        return;
                    } else if (path.startsWith("lang/")) {
                        languages.computeIfAbsent(name, key -> new ArrayList<>()).add(in.readNBytes(MAX_FILE_SIZE));
                        return;
                    }
                    if (custom && path.endsWith(".png") && files.containsKey(name)) {
                        originalWidths.putIfAbsent(name, getWidth(get(name)));
                    }
                    // Most large files have nothing to do with blocks, so only read those when they are needed
                    files.put(name, (size > LARGE_FILE_SIZE) ? new LargeFile(source, location) : in.readNBytes(MAX_FILE_SIZE));
                    if (custom) {
                        customFiles.add(name);
                    }
                });
            } catch (IOException | RuntimeException e) {
                logger.warn("Could not read what blocks look like from {}", source.file, e);
            }
        }
    }

    /** Get the width of an image without decoding it, or zero if it is not known. */
    private static int getWidth(byte[] png) {
        return ((png == null) || (png.length < 24)) ? 0 : (((png[16] & 0xff) << 24) | ((png[17] & 0xff) << 16) | ((png[18] & 0xff) << 8) | (png[19] & 0xff));
    }

    /** Whether a file is needed to show blocks, or their names. */
    private static boolean isRelevant(String namespace, String path) {
        if (path.endsWith(".json")) {
            return path.startsWith("blockstates/") || path.startsWith("models/") || path.startsWith("items/") || path.equals("lang/en_us.json");
        } else if (path.startsWith("textures/") && path.endsWith(".png")) {
            final int slash = path.indexOf('/', 9);
            final String directory = (slash != -1) ? path.substring(9, slash) : "";
            if (directory.equals("font")) {
                return path.equals("textures/font/ascii.png");
            } else if (namespace.equals("minecraft")) {
                return directory.equals("block") || directory.equals("item") || ENTITY_TEXTURES.matcher(path).matches();
            } else {
                return ! OTHER_TEXTURES.contains(directory);
            }
        } else {
            return false;
        }
    }

    private final List<Source> sources = new ArrayList<>();
    /** The version of the format of resource packs that Minecraft uses. */
    private final int format;
    private final Map<String, String> modNames = new HashMap<>();
    private final Set<String> loadedNamespaces = new HashSet<>(), customFiles = new HashSet<>();
    /** The contents, or a {@link LargeFile}. */
    private final Map<String, Object> files = new HashMap<>();
    private final Map<String, List<byte[]>> languages = new HashMap<>();
    private final Map<String, Integer> originalWidths = new HashMap<>();

    private static final int MAX_FILE_SIZE = 16 << 20, LARGE_FILE_SIZE = 32 << 10;
    private static final Pattern ENTITY_TEXTURES = Pattern.compile("textures/entity/(chest/.*|shulker/shulker.*|banner/(banner_)?base|conduit/base|decorated_pot/decorated.*"
            + "|skeleton/(wither_)?skeleton|creeper/creeper|zombie/zombie|piglin/piglin|player/wide/steve)\\.png");
    /** What mods keep in the directories which have nothing to do with blocks. */
    private static final Set<String> OTHER_TEXTURES = new HashSet<>(Arrays.asList("gui", "mob_effect", "particle", "environment", "painting", "models", "misc", "map", "colormap", "effect", "trims", "entity", "armor"));
    private static final Logger logger = LoggerFactory.getLogger(ResourceFiles.class);

    private interface Reader {
        /**
         * @param size     The size, or {@code -1} if it is not known.
         * @param location Where it is in the source.
         */
        void read(String path, long size, String location, InputStream in) throws IOException;
    }

    private static final class LargeFile {
        LargeFile(Source source, String location) {
            this.source = source;
            this.location = location;
        }

        final Source source;
        final String location;
    }

    /**
     * A jar, zip or directory with files. It is not kept open, since that might get in the way of Minecraft or its launcher.
     */
    private static final class Source {
        Source(File file) throws IOException {
            this.file = file;
            directory = file.isDirectory();
            if (directory) {
                readDetails(name -> {
                    final File detail = new File(file, name);
                    return detail.isFile() ? Files.readAllBytes(detail.toPath()) : null;
                });
            } else {
                try (ZipFile zipFile = new ZipFile(file)) {
                    readDetails(name -> {
                        final ZipEntry entry = zipFile.getEntry(name);
                        if (entry == null) {
                            return null;
                        }
                        try (InputStream in = zipFile.getInputStream(entry)) {
                            return in.readNBytes(MAX_FILE_SIZE);
                        }
                    });
                    zipFile.stream().map(ZipEntry::getName).filter(name -> name.contains("assets/")).forEach(names::add);
                }
            }
        }

        private void readDetails(DetailReader reader) throws IOException {
            version = parse(reader.read("version.json"));
            description = parse(reader.read("pack.mcmeta"));
            for (String name: new String[] {"META-INF/neoforge.mods.toml", "META-INF/mods.toml"}) {
                final byte[] data = reader.read(name);
                if (data != null) {
                    readModNames(new String(data, StandardCharsets.UTF_8));
                }
            }
            final JSONObject fabricMod = parse(reader.read("fabric.mod.json"));
            if (fabricMod != null) {
                addModName(fabricMod.get("id"), fabricMod.get("name"));
            }
            final JSONObject quiltMod = parse(reader.read("quilt.mod.json"));
            if ((quiltMod != null) && (quiltMod.get("quilt_loader") instanceof JSONObject)) {
                final JSONObject loader = (JSONObject) quiltMod.get("quilt_loader");
                addModName(loader.get("id"), (loader.get("metadata") instanceof JSONObject) ? ((JSONObject) loader.get("metadata")).get("name") : null);
            }
        }

        /** Get the names from a description in the TOML format. */
        private void readModNames(String text) {
            String section = "", id = null;
            for (String line: text.split("\\R")) {
                line = line.trim();
                if (line.startsWith("[")) {
                    section = line.replaceAll("\\s|#.*", "");
                    id = null;
                } else if (section.equals("[[mods]]")) {
                    final Matcher matcher = PROPERTY.matcher(line);
                    if (matcher.find()) {
                        if (matcher.group(1).equals("modId")) {
                            id = matcher.group(3);
                        } else {
                            addModName(id, matcher.group(3));
                        }
                    }
                }
            }
        }

        private void addModName(Object id, Object name) {
            if ((id instanceof String) && (name instanceof String) && (! ((String) name).trim().isEmpty()) && (! ((String) name).contains("${"))) {
                modNames.putIfAbsent((String) id, ((String) name).trim());
            }
        }

        private JSONObject parse(byte[] data) {
            if (data != null) {
                try {
                    return parseJson(data);
                } catch (ParseException e) {
                    logger.debug("Could not parse a description in {}", file, e);
                }
            }
            return null;
        }

        /** Get the version of the format of the resources in a Minecraft jar. */
        int getFormat() {
            final Object pack = (version != null) ? version.get("pack_version") : null;
            if (pack instanceof JSONObject) {
                final Object major = ((JSONObject) pack).getOrDefault("resource_major", ((JSONObject) pack).get("resource"));
                return (major instanceof Number) ? ((Number) major).intValue() : Integer.MAX_VALUE;
            }
            return Integer.MAX_VALUE;
        }

        /**
         * Determine what there is.
         *
         * @param format The version of the format for which to look. Resource packs can contain different files for different
         *               versions of Minecraft.
         */
        void index(int format) {
            roots.add("");
            final Object overlays = (description != null) ? description.get("overlays") : null;
            if ((overlays instanceof JSONObject) && (((JSONObject) overlays).get("entries") instanceof JSONArray)) {
                for (Object entry: (JSONArray) ((JSONObject) overlays).get("entries")) {
                    if ((entry instanceof JSONObject) && (((JSONObject) entry).get("directory") instanceof String) && isForFormat((JSONObject) entry, format)) {
                        roots.add(((JSONObject) entry).get("directory") + "/");
                    }
                }
            }
            for (String root: roots) {
                final String assets = root + "assets/";
                if (directory) {
                    final File[] children = new File(file, assets).listFiles(File::isDirectory);
                    if (children != null) {
                        Arrays.stream(children).map(File::getName).forEach(namespaces::add);
                    }
                } else {
                    for (String name: names) {
                        final int slash = name.startsWith(assets) ? name.indexOf('/', assets.length()) : -1;
                        if (slash != -1) {
                            namespaces.add(name.substring(assets.length(), slash));
                        }
                    }
                }
            }
            names.clear();
        }

        private static boolean isForFormat(JSONObject entry, int format) {
            int lowest = 0, highest = Integer.MAX_VALUE;
            final Object formats = entry.get("formats");
            if (entry.containsKey("min_format")) {
                lowest = getMajor(entry.get("min_format"), 0);
                highest = getMajor(entry.get("max_format"), Integer.MAX_VALUE);
            } else if (formats instanceof Number) {
                lowest = highest = ((Number) formats).intValue();
            } else if ((formats instanceof JSONArray) && (((JSONArray) formats).size() == 2)) {
                lowest = getMajor(((JSONArray) formats).get(0), 0);
                highest = getMajor(((JSONArray) formats).get(1), Integer.MAX_VALUE);
            } else if (formats instanceof JSONObject) {
                lowest = getMajor(((JSONObject) formats).get("min_inclusive"), 0);
                highest = getMajor(((JSONObject) formats).get("max_inclusive"), Integer.MAX_VALUE);
            }
            return (format >= lowest) && (format <= highest);
        }

        /** Get the first part of a version, which is a number, or a list of which the first element is that. */
        private static int getMajor(Object version, int defaultValue) {
            if ((version instanceof JSONArray) && (! ((JSONArray) version).isEmpty())) {
                version = ((JSONArray) version).get(0);
            }
            return (version instanceof Number) ? ((Number) version).intValue() : defaultValue;
        }

        /**
         * Read all relevant files in a namespace, with the ones that take precedence last.
         */
        void read(String namespace, Reader reader) throws IOException {
            if (directory) {
                for (String root: roots) {
                    final Path base = new File(file, root + "assets/" + namespace).toPath();
                    if (! Files.isDirectory(base)) {
                        continue;
                    }
                    final List<Path> paths;
                    try (Stream<Path> stream = Files.walk(base)) {
                        paths = stream.filter(Files::isRegularFile).collect(Collectors.toList());
                    } catch (UncheckedIOException e) {
                        throw e.getCause();
                    }
                    for (Path path: paths) {
                        final String name = base.relativize(path).toString().replace(File.separatorChar, '/');
                        if (isRelevant(namespace, name)) {
                            try (InputStream in = Files.newInputStream(path)) {
                                reader.read(name, Files.size(path), root + "assets/" + namespace + '/' + name, in);
                            }
                        }
                    }
                }
            } else {
                try (ZipFile zipFile = new ZipFile(file)) {
                    for (String root: roots) {
                        final String base = root + "assets/" + namespace + "/";
                        for (Enumeration<? extends ZipEntry> e = zipFile.entries(); e.hasMoreElements(); ) {
                            final ZipEntry entry = e.nextElement();
                            if (entry.getName().startsWith(base) && isRelevant(namespace, entry.getName().substring(base.length()))) {
                                try (InputStream in = zipFile.getInputStream(entry)) {
                                    reader.read(entry.getName().substring(base.length()), entry.getSize(), entry.getName(), in);
                                }
                            }
                        }
                    }
                }
            }
        }

        /**
         * Read one file.
         */
        byte[] read(String location) throws IOException {
            if (directory) {
                return Files.readAllBytes(new File(file, location).toPath());
            }
            try (ZipFile zipFile = new ZipFile(file)) {
                final ZipEntry entry = zipFile.getEntry(location);
                if (entry == null) {
                    throw new FileNotFoundException(location);
                }
                try (InputStream in = zipFile.getInputStream(entry)) {
                    return in.readNBytes(MAX_FILE_SIZE);
                }
            }
        }

        final File file;
        final Set<String> namespaces = new HashSet<>();
        final Map<String, String> modNames = new HashMap<>();
        private final boolean directory;
        private final List<String> names = new ArrayList<>();
        /** Where to look for assets, with the ones that take precedence last. */
        private final List<String> roots = new ArrayList<>();
        private JSONObject version, description;

        private static final Pattern PROPERTY = Pattern.compile("^(modId|displayName)\\s*=\\s*([\"'])(.*?)\\2");

        private interface DetailReader {
            byte[] read(String name) throws IOException;
        }
    }

    /**
     * Parse a file, which may contain comments, since Minecraft allows that.
     *
     * @return The contents, or {@code null} if it is not an object.
     */
    static JSONObject parseJson(byte[] data) throws ParseException {
        String text = new String(data, StandardCharsets.UTF_8);
        if (text.startsWith("\ufeff")) {
            text = text.substring(1);
        }
        Object result;
        try {
            result = new JSONParser().parse(text);
        } catch (ParseException e) {
            final String withoutComments = COMMENTS.matcher(text).replaceAll(match -> (match.group(1) != null) ? Matcher.quoteReplacement(match.group(1)) : "");
            if (withoutComments.equals(text)) {
                throw e;
            }
            result = new JSONParser().parse(withoutComments);
        }
        return (result instanceof JSONObject) ? (JSONObject) result : null;
    }

    /** Strings, which should stay the way they are, and comments. */
    private static final Pattern COMMENTS = Pattern.compile("(\"(?:[^\"\\\\]|\\\\.)*+\")|//[^\\n]*|/\\*(?s:.*?)\\*/");
}
