package org.pepsoft.worldpainter.syncplugin;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.logging.Level;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Replaces the map of a world: moves the players away, unloads the world, exchanges the folders with the map data, loads
 * the world and moves the players back. Everything else in the folder of the world, such as the game rules, is kept.
 */
final class WorldSwapper {
    WorldSwapper(SyncPlugin plugin) {
        this.plugin = plugin;
        folder = plugin.getDataFolder().toPath();
        staging = folder.resolve("staging");
        journal = folder.resolve("swap.properties");
    }

    Status getStatus() {
        return status;
    }

    @SuppressWarnings("deprecation") // There is no alternative
    int getDataVersion() {
        return Bukkit.getUnsafe().getDataVersion();
    }

    /**
     * Start a new sync, if there isn't one in progress already.
     *
     * @param replace Whether the world will be replaced, or part of it.
     * @param client  Identifies the copy of the world that is being sent.
     */
    synchronized String begin(String worldName, boolean replace, String client) throws SyncException {
        // If the connection was lost silently the previous upload will never end
        final boolean abandoned = (status.state() == State.RECEIVING) && (System.nanoTime() - lastActivity > UPLOAD_TIMEOUT);
        if (status.isBusy() && (! abandoned)) {
            throw new SyncException("Another sync is still in progress.");
        }
        if (readers > 0) {
            throw new SyncException("A world is being pulled from the server; try again when that is done.");
        }
        final NamespacedKey key;
        final World world = Bukkit.getWorld(worldName);
        if (world != null) {
            key = world.getKey();
            if (replace && isDefaultWorld(key)) {
                throw new SyncException("The world " + worldName + " is one that the server starts with, which cannot be replaced while it is running.");
            } else if (replace) {
                Worlds.checkReplaceable(world);
            }
        }
        if (abandoned) {
            fail(status.id(), "The upload stopped halfway.");
        }
        syncCount++;
        this.worldName = worldName;
        this.client = client;
        lastActivity = System.nanoTime();
        status = new Status(UUID.randomUUID().toString(), State.RECEIVING, "Receiving the map");
        return status.id();
    }

    /**
     * Continue a sync of which the previous part has been received.
     */
    synchronized void resume(String id, String worldName, int part, int partCount) throws SyncException {
        if ((! status.id().equals(id)) || (status.state() != State.RECEIVING) || (! worldName.equals(this.worldName)) || (part != receivedParts + 1)) {
            throw new SyncException("The upload took too long, or was replaced by another one. Please try again.");
        }
        reportActivity(id);
        status = new Status(id, State.RECEIVING, "Receiving part " + part + " of " + partCount);
    }

    /**
     * Stop a sync that is waiting for the next part.
     */
    synchronized void cancel(String id) {
        if (status.id().equals(id) && (status.state() == State.RECEIVING)) {
            fail(id, "It was cancelled.");
        }
    }

    /**
     * Prevent worlds from being replaced while one is being read, until {@link #endReading()} is called.
     */
    synchronized void beginReading() throws SyncException {
        if (status.isBusy()) {
            throw new SyncException("A sync is still in progress; try again when that is done.");
        }
        readers++;
    }

    /**
     * Get something that is different each time that another sync has been started, or the server.
     */
    synchronized String getReadingState() {
        return session + "." + syncCount;
    }

    synchronized void endReading() {
        readers--;
    }

    Path getUploadFile(String id) {
        return folder.resolve("upload-" + id + ".zip");
    }

    /**
     * Report that an upload is still making progress.
     */
    synchronized void reportActivity(String id) throws SyncException {
        if (! status.id().equals(id)) {
            throw new SyncException("The upload took too long, and another one was started.");
        }
        lastActivity = System.nanoTime();
    }

    synchronized void fail(String id, String message) {
        if (! status.id().equals(id)) {
            // Superseded by another sync
            return;
        }
        plugin.getLogger().warning("Sync of " + worldName + " failed: " + message);
        status = new Status(status.id(), State.FAILED, message);
        cleanUp();
    }

    /**
     * Report what is happening with an upload that has been received.
     */
    synchronized void setBusy(String id, String message) throws SyncException {
        reportActivity(id);
        status = new Status(id, State.SWAPPING, message);
    }

    synchronized void succeed(String id, String message) {
        status = new Status(id, State.DONE, message);
        Bukkit.getScheduler().runTaskAsynchronously(plugin, this::cleanUp);
    }

    /**
     * Unpack and check an upload.
     *
     * @param first Whether this is the first part.
     * @param last  Whether this is the last part.
     * @param area  The part of the world that will be replaced, or {@code null} if it is all of it.
     */
    void extract(String id, Path file, boolean first, boolean last, Area area) throws IOException, SyncException {
        synchronized (this) {
            reportActivity(id);
            if (last) {
                // From here on it can't be abandoned any more
                status = new Status(id, State.SWAPPING, "Unpacking the map");
            }
        }
        if (first) {
            delete(staging);
            info = new Properties();
            regionCount = 0;
            receivedParts = 0;
            this.area = area;
        }
        long remaining = Files.getFileStore(folder).getUsableSpace() - (1L << 30);
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(file))) {
            final byte[] buffer = new byte[65536];
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                if (entry.getName().equals("sync.properties")) {
                    info.load(new java.io.ByteArrayInputStream(in.readNBytes(65536)));
                    continue;
                } else if (! ENTRY_NAME.matcher(entry.getName()).matches()) {
                    throw new SyncException("The upload contains an unexpected file.");
                }
                final Path target = staging.resolve(entry.getName());
                Files.createDirectories(target.getParent());
                try (OutputStream out = Files.newOutputStream(target)) {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        remaining -= read;
                        lastActivity = System.nanoTime();
                        if (remaining < 0) {
                            throw new SyncException("There is not enough free disk space on the server.");
                        }
                        out.write(buffer, 0, read);
                    }
                }
                if (entry.getName().startsWith("region/")) {
                    regionCount++;
                }
            }
        }
        Files.delete(file);
        receivedParts++;
        reportActivity(id);
        if (last && (regionCount == 0)) {
            throw new SyncException("The upload does not contain a map.");
        }
        if (getInt("dataVersion") > getDataVersion()) {
            throw new SyncException("The map is for a newer version of Minecraft than the server, which is " + Bukkit.getMinecraftVersion() + ".");
        }
    }

    /**
     * Replace the world with the extracted map. Returns immediately.
     */
    void swap() {
        status = new Status(status.id(), State.SWAPPING, "Replacing the world");
        onMainThread(() -> {
            World world = Bukkit.getWorld(worldName);
            if (world == null) {
                // Create or load it first, to find out where it is stored
                Worlds.load(plugin, worldName);
                world = Bukkit.getWorld(worldName);
            }
            if (isDefaultWorld(world.getKey())) {
                throw new SyncException("The world " + worldName + " is one that the server starts with, which cannot be replaced while it is running.");
            }
            Worlds.checkReplaceable(world);
            final Path worldFolder = world.getWorldPath().toAbsolutePath();
            final Map<UUID, Location> players = evacuate(world);
            try {
                Worlds.unload(world);
            } catch (SyncException | RuntimeException e) {
                returnPlayers(world, players);
                throw e;
            }
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                String error = null;
                try {
                    if (area != null) {
                        exchangeArea(worldFolder, area);
                    } else {
                        exchange(worldFolder);
                    }
                } catch (IOException | RuntimeException e) {
                    plugin.getLogger().log(Level.SEVERE, "Could not replace the files of " + worldName, e);
                    recover();
                    error = "The files on the server could not be replaced, so the previous map was put back. See the server log.";
                }
                finish(players, error);
            });
        });
    }

    private void finish(Map<UUID, Location> players, String error) {
        onMainThread(() -> {
            Worlds.load(plugin, worldName);
            final World world = Bukkit.getWorld(worldName);
            if ((error == null) && (area == null) && (info.getProperty("spawnX") != null)) {
                Worlds.setSpawn(world, getInt("spawnX"), getInt("spawnY"), getInt("spawnZ"));
            }
            returnPlayers(world, players);
            if (error != null) {
                throw new SyncException(error);
            }
            plugin.getTracker().replaced(worldName, client, area);
            final String what = (area != null) ? ("an area of " + worldName) : worldName;
            plugin.getLogger().info("Replaced " + what + " with a new map from WorldPainter");
            status = new Status(status.id(), State.DONE, what + " was replaced at " + DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(LocalDateTime.now()));
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                cleanUp();
                deleteOldBackups((area != null) ? (worldName + "_area") : worldName);
            });
        });
    }

    /**
     * Move the current map to the backups, and the new one into place.
     */
    private void exchange(Path worldFolder) throws IOException {
        final Path backup = startExchange(worldFolder, worldName, null);
        for (String name: MAP_FOLDERS) {
            if (Files.isDirectory(worldFolder.resolve(name))) {
                move(worldFolder.resolve(name), backup.resolve(name));
            }
        }
        // From here on whatever is in the world folder is new
        Files.createFile(backup.resolve(COMPLETE));
        for (String name: MAP_FOLDERS) {
            if (Files.isDirectory(staging.resolve(name))) {
                move(staging.resolve(name), worldFolder.resolve(name));
            }
        }
        Files.delete(journal);
    }

    /**
     * Replace the chunks in an area for which there are new ones, and move the original files to the backups.
     */
    private void exchangeArea(Path worldFolder, Area area) throws IOException {
        // Create the new files first, while everything is still in place
        final Path combined = staging.resolve("combined");
        final List<String> newFiles = new ArrayList<>(), oldFiles = new ArrayList<>();
        final Set<Long> replacedChunks = new HashSet<>();
        final List<Path> regionFiles;
        try (Stream<Path> stream = Files.list(staging.resolve("region"))) {
            regionFiles = stream.filter(file -> file.getFileName().toString().endsWith(".mca")).toList();
        }
        for (Path regionFile: regionFiles) {
            final String name = regionFile.getFileName().toString();
            final int[] region = RegionFiles.getCoordinates(name);
            final boolean[] present = RegionFiles.getChunks(regionFile);
            for (int i = 0; i < 1024; i++) {
                final int x = (region[0] << 5) | (i & 31), z = (region[1] << 5) | (i >> 5);
                present[i] &= area.contains(x, z);
                if (present[i]) {
                    replacedChunks.add(((long) x << 32) | (z & 0xffffffffL));
                }
            }
            for (String mapFolder: MAP_FOLDERS) {
                // For a chunk that is replaced nothing of the original is kept, such as its entities
                Files.createDirectories(combined.resolve(mapFolder));
                if (RegionFiles.combine(List.of(worldFolder.resolve(mapFolder).resolve(name), staging.resolve(mapFolder).resolve(name)), (x, z) -> present[x | (z << 5)] ? 1 : 0, combined.resolve(mapFolder).resolve(name))) {
                    newFiles.add(mapFolder + "/" + name);
                }
                if (Files.exists(worldFolder.resolve(mapFolder).resolve(name))) {
                    oldFiles.add(mapFolder + "/" + name);
                }
            }
        }
        // Chunks that are too large for the region file have one of their own
        for (String mapFolder: MAP_FOLDERS) {
            for (Path root: List.of(staging, worldFolder)) {
                if (! Files.isDirectory(root.resolve(mapFolder))) {
                    continue;
                }
                try (DirectoryStream<Path> files = Files.newDirectoryStream(root.resolve(mapFolder), "c.*.mcc")) {
                    for (Path file: files) {
                        final int[] coordinates = RegionFiles.getCoordinates(file.getFileName().toString());
                        if (! replacedChunks.contains(((long) coordinates[0] << 32) | (coordinates[1] & 0xffffffffL))) {
                            continue;
                        }
                        final String name = mapFolder + "/" + file.getFileName();
                        if (root == staging) {
                            Files.move(file, combined.resolve(name));
                            newFiles.add(name);
                        } else {
                            oldFiles.add(name);
                        }
                    }
                }
            }
        }

        if (newFiles.isEmpty()) {
            throw new IOException("The upload contains nothing in the area");
        }
        final Path backup = startExchange(worldFolder, worldName + "_area", newFiles);
        for (String name: oldFiles) {
            Files.createDirectories(backup.resolve(name).getParent());
            move(worldFolder.resolve(name), backup.resolve(name));
        }
        Files.createFile(backup.resolve(COMPLETE));
        for (String name: newFiles) {
            Files.createDirectories(worldFolder.resolve(name).getParent());
            move(combined.resolve(name), worldFolder.resolve(name));
        }
        Files.delete(journal);
    }

    /**
     * Create a folder for a backup, and record what is going to happen, so that the previous map can be put back if the
     * server crashes halfway through.
     *
     * @param newFiles The files that will be put in place, or {@code null} if all of the files are replaced.
     */
    private Path startExchange(Path worldFolder, String name, List<String> newFiles) throws IOException {
        final Path backup = folder.resolve("backups").resolve(name + "_" + DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss").format(LocalDateTime.now()));
        Files.createDirectories(backup);
        final Properties properties = new Properties();
        properties.setProperty("world", worldFolder.toString());
        properties.setProperty("backup", backup.toAbsolutePath().toString());
        if (newFiles != null) {
            properties.setProperty("newFiles", String.join(";", newFiles));
        }
        try (OutputStream out = Files.newOutputStream(journal)) {
            properties.store(out, "A world is being replaced");
        }
        return backup;
    }

    /**
     * Delete uploads that were being processed when the server crashed.
     */
    void deleteOldUploads() {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, "upload-*.zip")) {
            for (Path file: files) {
                Files.delete(file);
            }
        } catch (NoSuchFileException e) {
            // Nothing has been uploaded yet
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Could not delete an old upload", e);
        }
    }

    /**
     * If a swap was interrupted, put the previous map back.
     */
    void recover() {
        if (! Files.exists(journal)) {
            return;
        }
        try {
            final Properties properties = new Properties();
            try (InputStream in = Files.newInputStream(journal)) {
                properties.load(in);
            }
            if (properties.getProperty("world") != null) {
                final Path worldFolder = Path.of(properties.getProperty("world")), backup = Path.of(properties.getProperty("backup"));
                final String newFiles = properties.getProperty("newFiles");
                if (Files.exists(backup.resolve(COMPLETE))) {
                    // Whatever is in place now is new
                    for (String name: (newFiles != null) ? List.of(newFiles.split(";")) : MAP_FOLDERS) {
                        // An empty list results in an empty name, which would be the world itself
                        if (! name.isEmpty()) {
                            delete(worldFolder.resolve(name));
                        }
                    }
                    // If this is interrupted too, what has been put back by then should be kept
                    Files.delete(backup.resolve(COMPLETE));
                }
                for (String mapFolder: MAP_FOLDERS) {
                    if (! Files.isDirectory(backup.resolve(mapFolder))) {
                        continue;
                    }
                    if (newFiles == null) {
                        putBack(backup.resolve(mapFolder), worldFolder.resolve(mapFolder));
                    } else {
                        final List<Path> files;
                        try (Stream<Path> stream = Files.list(backup.resolve(mapFolder))) {
                            files = stream.filter(file -> ! file.getFileName().toString().endsWith(PARTIAL)).toList();
                        }
                        for (Path file: files) {
                            putBack(file, worldFolder.resolve(mapFolder).resolve(file.getFileName()));
                        }
                    }
                }
                delete(backup);
                plugin.getLogger().warning("Replacing the map in " + worldFolder + " was interrupted; the previous map was put back");
            }
            Files.delete(journal);
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not put back the previous map; it is in the backups folder of this plugin", e);
        }
    }

    private static void putBack(Path backup, Path original) throws IOException {
        // If the original is there, it was not removed, or it has been put back already
        if (! Files.exists(original)) {
            move(backup, original);
        }
    }

    private Map<UUID, Location> evacuate(World world) {
        // Otherwise they would come back in the air, at the camera
        plugin.getSpectators().clear();
        final Map<UUID, Location> players = new HashMap<>();
        final Location refuge = Bukkit.getWorlds().get(0).getSpawnLocation().add(0.5, 0, 0.5);
        for (Player player: new ArrayList<>(world.getPlayers())) {
            if (player.isDead()) {
                player.spigot().respawn();
                if (player.getWorld() != world) {
                    continue;
                }
            }
            players.put(player.getUniqueId(), player.getLocation());
            player.leaveVehicle();
            player.eject();
            player.sendMessage("This world is being updated. You will be back in a moment.");
            player.teleport(refuge);
        }
        return players;
    }

    private void returnPlayers(World world, Map<UUID, Location> players) {
        players.forEach((id, location) -> world.getChunkAtAsync(location.getBlockX() >> 4, location.getBlockZ() >> 4).thenAccept(chunk -> onMainThread(() -> {
            final Player player = Bukkit.getPlayer(id);
            if (player == null) {
                return;
            }
            // The ground may have moved
            final int highest = world.getHighestBlockYAt(location.getBlockX(), location.getBlockZ());
            final Location target;
            if (highest < world.getMinHeight()) {
                target = world.getSpawnLocation().add(0.5, 0, 0.5);
            } else {
                target = new Location(world, location.getX(), player.isFlying() ? Math.max(location.getY(), highest + 1) : (highest + 1), location.getZ(), location.getYaw(), location.getPitch());
            }
            player.teleportAsync(target);
        })));
    }

    private void onMainThread(Task task) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            try {
                task.run();
            } catch (SyncException e) {
                fail(status.id(), e.getMessage());
            } catch (RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "Error while replacing " + worldName, e);
                fail(status.id(), "Error on the server; see the server log for details.");
            }
        });
    }

    private static boolean isDefaultWorld(NamespacedKey key) {
        return DEFAULT_WORLDS.contains(key.toString());
    }

    private int getInt(String property) {
        return Integer.parseInt(info.getProperty(property, "0"));
    }

    private void cleanUp() {
        try {
            delete(staging);
            Files.deleteIfExists(getUploadFile(status.id()));
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Could not delete temporary files", e);
        }
    }

    /**
     * @param name What the names of the backups start with.
     */
    void deleteOldBackups(String name) {
        final int count = Math.max(plugin.getConfig().getInt("backups"), 0);
        try (Stream<Path> stream = Files.list(folder.resolve("backups"))) {
            final Pattern pattern = Pattern.compile(Pattern.quote(name) + "_\\d{4}-\\d\\d-\\d\\d_\\d\\d-\\d\\d-\\d\\d");
            final List<Path> backups = stream.filter(path -> pattern.matcher(path.getFileName().toString()).matches()).sorted(Comparator.reverseOrder()).toList();
            for (Path backup: backups.subList(Math.min(count, backups.size()), backups.size())) {
                delete(backup);
            }
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Could not delete old backups", e);
        }
    }

    /**
     * Move a file or a folder with files. The target only exists once it is complete.
     */
    private static void move(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            // On a different disk
            final Path partial = to.resolveSibling(to.getFileName() + PARTIAL);
            delete(partial);
            if (Files.isDirectory(from)) {
                Files.createDirectories(partial);
                try (Stream<Path> stream = Files.list(from)) {
                    for (Path file: stream.toList()) {
                        Files.copy(file, partial.resolve(file.getFileName()));
                    }
                }
            } else {
                Files.copy(from, partial);
            }
            Files.move(partial, to, StandardCopyOption.ATOMIC_MOVE);
            delete(from);
        }
    }

    private static void delete(Path path) throws IOException {
        if (! Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(path)) {
            for (Path file: stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }

    private final SyncPlugin plugin;
    private final Path folder, staging, journal;
    private volatile Status status = new Status("", State.IDLE, "none since the server was started");
    private volatile long lastActivity;
    private int readers, syncCount;
    private final String session = UUID.randomUUID().toString();
    private volatile String worldName;
    /** Identifies the copy of the world that is being sent. */
    private volatile String client = "";
    private volatile Properties info;
    /** The part of the world that is replaced, or {@code null} if it is all of it. */
    private volatile Area area;
    private volatile int receivedParts, regionCount;

    private static final List<String> MAP_FOLDERS = List.of("region", "entities", "poi");
    private static final Set<String> DEFAULT_WORLDS = Set.of("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end");
    /** In nanoseconds. */
    private static final long UPLOAD_TIMEOUT = 120_000_000_000L;
    private static final String COMPLETE = "complete", PARTIAL = ".partial";
    static final Pattern ENTRY_NAME = Pattern.compile("(region|entities|poi)/[rc]\\.-?\\d{1,7}\\.-?\\d{1,7}\\.mc[ac]");

    enum State {IDLE, RECEIVING, SWAPPING, DONE, FAILED}

    record Status(String id, State state, String message) {
        boolean isBusy() {
            return (state == State.RECEIVING) || (state == State.SWAPPING);
        }
    }

    @FunctionalInterface
    private interface Task {
        void run() throws SyncException;
    }
}
