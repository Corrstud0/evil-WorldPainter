package org.pepsoft.worldpainter.syncplugin;

import io.papermc.paper.entity.TeleportFlag;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.*;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.block.data.BlockData;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.entity.*;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Level;
import java.util.zip.GZIPInputStream;

/**
 * Applies changes from WorldPainter to a world while it is in use, block by block. A chunk is skipped if someone has
 * changed something in it at the same time.
 */
final class WorldMerger implements Listener {
    WorldMerger(SyncPlugin plugin, WorldSwapper swapper) {
        this.plugin = plugin;
        this.swapper = swapper;
    }

    /**
     * Get the chunks that were skipped during the most recent merge.
     */
    String getSkippedChunks() {
        return skippedChunks;
    }

    /**
     * Check a file with changes, make a backup of the parts of the world that will change, and start to apply them.
     *
     * @param queue  Identifies the merge of which this is a part, all of which share one backup.
     * @param client Identifies the copy of the world from which the changes come.
     */
    void start(String id, String worldName, Path file, String queue, String client) throws IOException, SyncException {
        skippedChunks = "";
        final Set<String> regions = new TreeSet<>();
        final Merge merge = new Merge(id, worldName, file, client);
        // Read everything once, so that it can't go wrong halfway through
        try (DataInputStream in = merge.open()) {
            for (int i = 0; i < merge.chunkCount; i++) {
                final Changes changes = merge.read(in);
                regions.add("r." + (changes.x >> 5) + "." + (changes.z >> 5) + ".mca");
                merge.findCopies(changes);
                if (changes.shifts != null) {
                    merge.heights.put(getKey(changes.x, changes.z), new Heights(changes.shifts, changes.ground));
                    // What hangs on something in this chunk may be in the next one
                    changes.getNeighbours().forEach(face -> regions.add("r." + ((changes.x + face.getModX()) >> 5) + "." + ((changes.z + face.getModZ()) >> 5) + ".mca"));
                }
            }
            if (merge.builds != null) {
                merge.sourceCount = merge.readCount(in, MAX_SOURCES);
                for (int i = 0; i < merge.sourceCount; i++) {
                    final Changes changes = merge.readSource(in);
                    regions.add("r." + (changes.x >> 5) + "." + (changes.z >> 5) + ".mca");
                    merge.sources.computeIfAbsent(getKey(changes.x, changes.z), key -> new ArrayList<>()).add(new Source(changes.build, changes.bottom, changes.top));
                }
            }
            if (in.read() != -1) {
                throw new IOException("Unexpected data after the changes");
            }
        }
        swapper.setBusy(id, "Making a backup");
        try {
            final Path worldFolder = Bukkit.getScheduler().callSyncMethod(plugin, () -> {
                merge.prepare();
                merge.world.save(true);
                return merge.world.getWorldPath();
            }).get(5, TimeUnit.MINUTES);
            backUp(worldName, worldFolder, regions, queue);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof SyncException) {
                throw (SyncException) e.getCause();
            }
            throw new IOException(e);
        } catch (TimeoutException e) {
            throw new IOException(e);
        } catch (InterruptedException e) {
            throw new InterruptedIOException("The plugin is being disabled");
        }
        merge.in = merge.open();
        if (merge.builds != null) {
            merge.checkIn = merge.open();
        }
        protectHangings(merge, queue);
        merge.startPhase((merge.builds != null) ? Phase.CHECK : Phase.APPLY);
        swapper.setBusy(id, "Merging: 0%");
        merge.task = Bukkit.getScheduler().runTaskTimer(plugin, merge::run, 1, 1);
    }

    /**
     * Make sure that nothing falls off a wall during a merge. The ground and what stands on it do not always move at the
     * same time: if something stands on the edge between two parts of a merge it has to wait until the end.
     */
    private synchronized void protectHangings(Merge merge, String queue) {
        if (queue.isEmpty() || (! queue.equals(protectedQueue))) {
            protectedChunks.clear();
            protectedQueue = queue;
        }
        protectedWorld = merge.world.getUID();
        final Set<Long> chunks = new HashSet<>(merge.heights.keySet());
        chunks.addAll(merge.sources.keySet());
        for (long key: chunks) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    protectedChunks.add(getKey((int) (key >> 32) + dx, (int) key + dz));
                }
            }
        }
        protectedUntil = System.nanoTime() + PROTECTION_TIME;
    }

    @EventHandler(ignoreCancelled = true)
    public synchronized void onHangingBreak(HangingBreakEvent event) {
        if ((event.getCause() != HangingBreakEvent.RemoveCause.PHYSICS) && (event.getCause() != HangingBreakEvent.RemoveCause.OBSTRUCTION)) {
            return;
        } else if (protectedChunks.isEmpty() || (! event.getEntity().getWorld().getUID().equals(protectedWorld))) {
            return;
        } else if (System.nanoTime() - protectedUntil > 0) {
            protectedChunks.clear();
            return;
        }
        final Location location = event.getEntity().getLocation();
        if (protectedChunks.contains(getKey(location.getBlockX() >> 4, location.getBlockZ() >> 4))) {
            event.setCancelled(true);
        }
    }

    private void backUp(String worldName, Path worldFolder, Set<String> regions, String queue) throws IOException, InterruptedException {
        if (queue.isEmpty() || (! queue.equals(lastQueue)) || (! Files.isDirectory(lastBackup))) {
            lastBackup = plugin.getDataFolder().toPath().resolve("backups").resolve(worldName + "_merge_" + DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss").format(LocalDateTime.now()));
            lastQueue = queue;
        }
        for (String folder: List.of("region", "entities")) {
            final Path target = lastBackup.resolve(folder);
            Files.createDirectories(target);
            for (String name: regions) {
                // If it is there already, that is what it was before the first part
                if (! Files.exists(target.resolve(name))) {
                    final Path copy = target.resolve(name + ".partial");
                    if (SyncServer.copyUnchanged(worldFolder.resolve(folder).resolve(name), copy)) {
                        Files.move(copy, target.resolve(name));
                    }
                }
            }
        }
        if (! Files.exists(lastBackup.resolve("complete"))) {
            Files.createFile(lastBackup.resolve("complete"));
        }
        swapper.deleteOldBackups(worldName + "_merge");
    }

    private final SyncPlugin plugin;
    private final WorldSwapper swapper;
    private volatile String skippedChunks = "";
    private volatile String lastQueue = "";
    private volatile Path lastBackup;
    /** The chunks in which nothing may fall off a wall for now. */
    private final Set<Long> protectedChunks = new HashSet<>();
    private String protectedQueue = "";
    private UUID protectedWorld;
    private long protectedUntil;

    private static long getKey(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    private static final int MAGIC = 0x57504d31, MAGIC_BUILDS = 0x57504d32;
    private static final int MAX_BUILDS = 100_000, MAX_SOURCES = 1_000_000, MAX_CAPTURES = 1_000_000;
    /** In milliseconds. A tick should not take more than 50, or the server becomes slow. */
    private static final int TARGET_TICK_TIME = 45, MIN_TIME_PER_TICK = 5;
    /** In nanoseconds. This starts again with every part of a merge. */
    private static final long PROTECTION_TIME = 10 * 60 * 1_000_000_000L;
    private static final int MAX_LOADING_CHUNKS = 16, MAX_WAIT_TICKS = 200;
    /** Blocks that come and go by themselves. */
    private static final Set<Material> CHANGEABLE = EnumSet.of(Material.AIR, Material.CAVE_AIR, Material.VOID_AIR, Material.WATER, Material.LAVA, Material.BUBBLE_COLUMN, Material.SNOW, Material.ICE,
            Material.GRASS_BLOCK, Material.DIRT, Material.MYCELIUM, Material.PODZOL, Material.SHORT_GRASS, Material.TALL_GRASS, Material.FIRE, Material.VINE, Material.KELP, Material.KELP_PLANT, Material.SEAGRASS,
            Material.TALL_SEAGRASS, Material.SUGAR_CANE, Material.CACTUS, Material.BAMBOO);

    private final class Merge {
        Merge(String id, String worldName, Path file, String client) {
            this.client = client;
            maxTimePerTick = Math.clamp(plugin.getConfig().getInt("max-ms-per-tick", 30), MIN_TIME_PER_TICK, 45);
            this.id = id;
            this.worldName = worldName;
            this.file = file;
        }

        /**
         * Open the file and read everything before the first chunk.
         */
        DataInputStream open() throws IOException {
            final DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(file), 65536), 65536));
            try {
                final int magic = in.readInt();
                if ((magic != MAGIC) && (magic != MAGIC_BUILDS)) {
                    throw new IOException("Not a file with changes");
                }
                minHeight = in.readInt();
                maxHeight = in.readInt();
                blockNames = readNames(in);
                biomeNames = readNames(in);
                if (magic == MAGIC_BUILDS) {
                    readBuilds(in);
                }
                chunkCount = in.readInt();
                if ((chunkCount < 0) || (maxHeight <= minHeight) || (maxHeight - minHeight > 4096)) {
                    throw new IOException("Invalid header");
                }
                return in;
            } catch (IOException | RuntimeException e) {
                in.close();
                throw e;
            }
        }

        /**
         * Read what has to be moved, copied and deleted.
         */
        private void readBuilds(DataInputStream in) throws IOException {
            captures = new int[readCount(in, MAX_CAPTURES)][];
            for (int i = 0; i < captures.length; i++) {
                captures[i] = new int[] {in.readInt(), in.readInt(), in.readInt()};
                if ((captures[i][1] < minHeight) || (captures[i][1] >= maxHeight) || (! isValid(captures[i][0] >> 4, captures[i][2] >> 4))) {
                    throw new IOException("Invalid block");
                }
            }
            builds = new Build[readCount(in, MAX_BUILDS)];
            for (int i = 0; i < builds.length; i++) {
                final boolean removed = in.readBoolean();
                final int[][] offsets = new int[readCount(in, 10000)][];
                for (int j = 0; j < offsets.length; j++) {
                    offsets[j] = new int[] {in.readInt(), in.readInt(), in.readInt()};
                    if ((Math.abs((long) offsets[j][0]) > 60_000_000) || (Math.abs((long) offsets[j][1]) > 8192) || (Math.abs((long) offsets[j][2]) > 60_000_000)) {
                        throw new IOException("Invalid distance");
                    }
                }
                builds[i] = new Build(removed, offsets);
            }
        }

        private int readCount(DataInputStream in, int max) throws IOException {
            final int count = in.readInt();
            if ((count < 0) || (count > max)) {
                throw new IOException("Invalid count");
            }
            return count;
        }

        private static boolean isValid(int chunkX, int chunkZ) {
            return (Math.abs((long) chunkX) <= 1875000) && (Math.abs((long) chunkZ) <= 1875000);
        }

        private String[] readNames(DataInputStream in) throws IOException {
            final int count = in.readInt();
            if ((count < 0) || (count > 100000)) {
                throw new IOException("Invalid number of names");
            }
            final String[] names = new String[count];
            for (int i = 0; i < count; i++) {
                names[i] = in.readUTF();
            }
            return names;
        }

        Changes read(DataInputStream in) throws IOException {
            final Changes changes = new Changes();
            changes.x = in.readInt();
            changes.z = in.readInt();
            changes.isNew = in.readBoolean();
            readBlocks(in, changes);
            final int positionCount = (maxHeight - minHeight) << 8;
            final int moveCount = in.readInt();
            if ((moveCount < 0) || (moveCount > positionCount)) {
                throw new IOException("Invalid number of block entities");
            }
            changes.moves = new int[moveCount][];
            for (int i = 0; i < moveCount; i++) {
                changes.moves[i] = new int[] {in.readInt(), in.readInt()};
                for (int movePosition: changes.moves[i]) {
                    if ((movePosition < 0) || (movePosition >= positionCount)) {
                        throw new IOException("Invalid block entity");
                    }
                }
            }
            if (in.readBoolean()) {
                changes.biomes = new short[16];
                for (int i = 0; i < 16; i++) {
                    changes.biomes[i] = in.readShort();
                    if ((changes.biomes[i] < -1) || (changes.biomes[i] >= biomeNames.length)) {
                        throw new IOException("Invalid biome");
                    }
                }
            }
            if (in.readBoolean()) {
                changes.shifts = new short[256];
                changes.ground = new short[256];
                for (int i = 0; i < 256; i++) {
                    changes.shifts[i] = in.readShort();
                    changes.ground[i] = in.readShort();
                }
            }
            if (builds != null) {
                changes.copies = new int[readCount(in, positionCount * 2)][];
                for (int i = 0; i < changes.copies.length; i++) {
                    changes.copies[i] = new int[] {in.readInt(), in.readInt()};
                    if ((changes.copies[i][0] < 0) || (changes.copies[i][0] >= captures.length) || (changes.copies[i][1] < 0) || (changes.copies[i][1] >= positionCount)) {
                        throw new IOException("Invalid copy");
                    }
                }
                changes.placedBuilds = new int[readCount(in, builds.length)];
                for (int i = 0; i < changes.placedBuilds.length; i++) {
                    changes.placedBuilds[i] = in.readInt();
                    if ((changes.placedBuilds[i] < 0) || (changes.placedBuilds[i] >= builds.length)) {
                        throw new IOException("Invalid build");
                    }
                }
            }
            return changes;
        }

        /**
         * Read where something that is moved, copied or deleted comes from, and what has to be done there once it is in its
         * new location.
         */
        Changes readSource(DataInputStream in) throws IOException {
            final Changes changes = new Changes();
            changes.build = in.readInt();
            if ((changes.build < 0) || (changes.build >= builds.length)) {
                throw new IOException("Invalid build");
            }
            changes.x = in.readInt();
            changes.z = in.readInt();
            changes.bottom = new short[256];
            changes.top = new short[256];
            for (int i = 0; i < 256; i++) {
                changes.bottom[i] = in.readShort();
                changes.top[i] = in.readShort();
            }
            readBlocks(in, changes);
            return changes;
        }

        private void readBlocks(DataInputStream in, Changes changes) throws IOException {
            final int count = in.readInt(), positionCount = (maxHeight - minHeight) << 8;
            // If something is put in a new chunk, some blocks occur more than once
            if ((count < 0) || (count > positionCount * 2) || (! isValid(changes.x, changes.z))) {
                throw new IOException("Invalid chunk");
            }
            changes.positions = new int[count];
            changes.oldBlocks = new int[count];
            changes.newBlocks = new int[count];
            int position = 0;
            for (int i = 0; i < count; i++) {
                final int difference = readNumber(in);
                position += (difference >>> 1) ^ -(difference & 1);
                changes.positions[i] = position;
                changes.oldBlocks[i] = readNumber(in) - 1;
                changes.newBlocks[i] = readNumber(in);
                if ((position < 0) || (position >= positionCount) || (changes.oldBlocks[i] < -1) || (changes.oldBlocks[i] >= blockNames.length) || (changes.newBlocks[i] < 0) || (changes.newBlocks[i] >= blockNames.length)) {
                    throw new IOException("Invalid change");
                }
            }
        }

        private int readNumber(DataInputStream in) throws IOException {
            int result = 0;
            for (int shift = 0; shift < 35; shift += 7) {
                final int b = in.readUnsignedByte();
                result |= (b & 0x7f) << shift;
                if ((b & 0x80) == 0) {
                    return result;
                }
            }
            throw new IOException("Invalid number");
        }

        /**
         * Look up the world, blocks and biomes. Has to be done on the main thread.
         */
        void prepare() throws SyncException {
            world = Bukkit.getWorld(worldName);
            if (world == null) {
                throw new SyncException("The world " + worldName + " is not loaded on the server.");
            } else if ((world.getMinHeight() != minHeight) || (world.getMaxHeight() != maxHeight)) {
                throw new SyncException("The world " + worldName + " does not have the same height on the server.");
            }
            capturedStates = new BlockState[(captures != null) ? captures.length : 0];
            blocks = new BlockData[blockNames.length];
            for (int i = 0; i < blocks.length; i++) {
                blocks[i] = createBlock(blockNames[i]);
            }
            biomes = new Biome[biomeNames.length];
            for (int i = 0; i < biomes.length; i++) {
                final NamespacedKey key = NamespacedKey.fromString(biomeNames[i]);
                biomes[i] = (key != null) ? RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME).get(key) : null;
                if (biomes[i] == null) {
                    throw new SyncException("The server does not know the biome " + biomeNames[i] + ".");
                }
            }
        }

        private BlockData createBlock(String name) throws SyncException {
            try {
                return Bukkit.createBlockData(name);
            } catch (IllegalArgumentException e) {
                // Perhaps the block has different properties in this version of Minecraft
                final int p = name.indexOf('[');
                if (p != -1) {
                    try {
                        plugin.getLogger().warning("Unknown properties of block " + name + "; using the default ones");
                        return Bukkit.createBlockData(name.substring(0, p));
                    } catch (IllegalArgumentException e2) {
                        // Report it below
                    }
                }
                throw new SyncException("The server does not know the block " + name + ".\nNothing was changed.");
            }
        }

        /**
         * Do as much as fits in one tick.
         */
        void run() {
            try {
                if (Bukkit.getWorld(world.getUID()) != world) {
                    throw new SyncException("The world " + worldName + " was closed during the merge. Load it and merge again to finish it.");
                }
                final long start = System.nanoTime(), end = start + (long) (getTimePerTick() * 1_000_000);
                while (System.nanoTime() < end) {
                    while ((loading.size() < MAX_LOADING_CHUNKS) && (startedCount < getPhaseCount())) {
                        loading.add(startNext());
                        startedCount++;
                    }
                    if (loading.isEmpty()) {
                        if (! nextPhase()) {
                            finish();
                            return;
                        }
                        continue;
                    }
                    final Changes changes = loading.peek();
                    if (! (changes.chunk.isDone() && ((changes.targetChunk == null) || changes.targetChunk.isDone()) && changes.neighbours.values().stream().allMatch(CompletableFuture::isDone))) {
                        if (++waitTicks > MAX_WAIT_TICKS * 5) {
                            throw new SyncException("The server could not load part of the world. See the server log.");
                        }
                        break;
                    }
                    final Chunk chunk = changes.chunk.get();
                    if ((chunk != null) && changes.needsEntities && (! chunk.isEntitiesLoaded()) && (++waitTicks < MAX_WAIT_TICKS)) {
                        break;
                    }
                    if (changes.neighbours.values().stream().map(CompletableFuture::join).anyMatch(neighbour -> (neighbour != null) && (! neighbour.isEntitiesLoaded())) && (++waitTicks < MAX_WAIT_TICKS)) {
                        break;
                    }
                    waitTicks = 0;
                    loading.remove();
                    process(chunk, changes);
                    removeTicket(changes.x, changes.z);
                    if (changes.targetChunk != null) {
                        removeTicket(changes.targetX, changes.targetZ);
                    }
                    changes.neighbours.keySet().forEach(face -> removeTicket(changes.x + face.getModX(), changes.z + face.getModZ()));
                    doneCount++;
                }
                // The average over about as many ticks as the server does for its own duration
                timeUsed += ((System.nanoTime() - start) / 1_000_000.0 - timeUsed) / 100;
                swapper.setBusy(id, "Merging: " + (int) (100L * doneCount / Math.max(getTotalCount(), 1)) + "%");
            } catch (SyncException e) {
                stop();
                swapper.fail(id, e.getMessage());
            } catch (IOException | ExecutionException | InterruptedException | RuntimeException e) {
                stop();
                plugin.getLogger().log(Level.SEVERE, "Error while merging changes into " + worldName, e);
                swapper.fail(id, "The merge stopped halfway; see the server log. Merge again to finish it.");
            }
        }

        /**
         * Determine how many milliseconds may be used in this tick, such that the server does not fall behind. The more
         * the server has to do, the slower this goes.
         */
        private double getTimePerTick() {
            final double serverTime = Math.max(Bukkit.getAverageTickTime() - timeUsed, 0);
            return Math.clamp(TARGET_TICK_TIME - serverTime, MIN_TIME_PER_TICK, maxTimePerTick);
        }

        void startPhase(Phase phase) {
            this.phase = phase;
            startedCount = 0;
            jobs.clear();
            if (phase == Phase.CAPTURE) {
                // Something can hang on a block in the next chunk
                final Set<Long> chunks = new LinkedHashSet<>();
                for (long key: sources.keySet()) {
                    final int x = (int) (key >> 32), z = (int) key;
                    chunks.addAll(List.of(key, getKey(x - 1, z), getKey(x + 1, z), getKey(x, z - 1), getKey(x, z + 1)));
                }
                for (int i = 0; i < captures.length; i++) {
                    final long key = getKey(captures[i][0] >> 4, captures[i][2] >> 4);
                    capturesByChunk.computeIfAbsent(key, k -> new ArrayList<>()).add(i);
                    chunks.add(key);
                }
                jobs.addAll(chunks);
            } else if (phase == Phase.ENTITIES) {
                capturedEntities.removeIf(entity -> failedBuilds.contains(entity.build));
            } else if ((phase == Phase.REMOVE) && (sourceCount > 0)) {
                // If the server crashes now, everything must exist at least once
                world.save(true);
            }
        }

        private int getPhaseCount() {
            return switch (phase) {
                case CHECK -> chunkCount + sourceCount;
                case CAPTURE -> jobs.size();
                case APPLY -> chunkCount;
                case ENTITIES -> capturedEntities.size();
                case REMOVE -> sourceCount;
            };
        }

        private int getTotalCount() {
            return (builds == null) ? chunkCount : (2 * (chunkCount + sourceCount) + sources.size() * 3 + capturedEntities.size());
        }

        /**
         * @return Whether there is another phase.
         */
        private boolean nextPhase() {
            if ((builds == null) || (phase == Phase.REMOVE)) {
                return false;
            } else if ((phase == Phase.CHECK) && isRefused) {
                // Something that is moved could end up being incomplete, so don't do anything at all
                skipped.addAll(allChunks);
                return false;
            }
            startPhase(Phase.values()[phase.ordinal() + 1]);
            return true;
        }

        /**
         * Start loading the next chunk for the current phase.
         */
        private Changes startNext() throws IOException {
            Changes changes = null;
            switch (phase) {
                case CHECK -> {
                    if (startedCount == chunkCount) {
                        // The number of sources
                        checkIn.readInt();
                    }
                    changes = (startedCount < chunkCount) ? read(checkIn) : readSource(checkIn);
                    if (changes.isNew) {
                        // Don't generate it yet
                        changes.chunk = CompletableFuture.completedFuture(null);
                        return changes;
                    }
                }
                case CAPTURE -> {
                    final long key = jobs.get(startedCount);
                    changes = new Changes();
                    changes.x = (int) (key >> 32);
                    changes.z = (int) key;
                    changes.needsEntities = true;
                }
                case APPLY -> {
                    changes = read(in);
                    // If it exists by now, someone has been there in the meantime
                    changes.isSkipped = changes.isNew && world.isChunkGenerated(changes.x, changes.z);
                    changes.needsEntities = changes.shifts != null;
                    for (BlockFace face: changes.getNeighbours()) {
                        changes.neighbours.put(face, load(changes.x + face.getModX(), changes.z + face.getModZ(), false));
                    }
                }
                case ENTITIES -> {
                    changes = new Changes();
                    changes.entity = capturedEntities.get(startedCount);
                    changes.x = changes.entity.chunkX;
                    changes.z = changes.entity.chunkZ;
                    changes.needsEntities = true;
                    if (changes.entity.target != null) {
                        changes.targetX = changes.entity.target.getBlockX() >> 4;
                        changes.targetZ = changes.entity.target.getBlockZ() >> 4;
                        changes.targetChunk = load(changes.targetX, changes.targetZ, true);
                    }
                }
                case REMOVE -> {
                    if (startedCount == 0) {
                        // The number of sources
                        in.readInt();
                    }
                    changes = readSource(in);
                }
            }
            changes.chunk = load(changes.x, changes.z, phase == Phase.APPLY);
            return changes;
        }

        private CompletableFuture<Chunk> load(int x, int z, boolean generate) {
            tickets.merge(getKey(x, z), 1, Integer::sum);
            return world.getChunkAtAsync(x, z, generate).thenApply(chunk -> {
                if ((chunk != null) && (! task.isCancelled())) {
                    // Keep it loaded until it has been changed
                    world.addPluginChunkTicket(x, z, plugin);
                }
                return chunk;
            });
        }

        private void removeTicket(int x, int z) {
            // It may be needed for something else that is already waiting
            if (tickets.merge(getKey(x, z), -1, (a, b) -> (a + b > 0) ? (a + b) : null) == null) {
                world.removePluginChunkTicket(x, z, plugin);
            }
        }

        private void process(Chunk chunk, Changes changes) {
            switch (phase) {
                case CHECK -> {
                    if (changes.isNew ? world.isChunkGenerated(changes.x, changes.z) : ((changes.positions.length > 0) && ((chunk == null) || (! isUnchanged(chunk, changes))))) {
                        isRefused = true;
                    }
                }
                case CAPTURE -> {
                    if (chunk != null) {
                        capture(chunk);
                    }
                }
                case APPLY -> {
                    if (changes.isSkipped || (! isUnchanged(chunk, changes))) {
                        skipped.add(changes.x + "," + changes.z);
                        if (changes.placedBuilds != null) {
                            // Leave the original where it is
                            Arrays.stream(changes.placedBuilds).forEach(failedBuilds::add);
                        }
                    } else {
                        plugin.getTracker().beforeMerge(world, changes.x, changes.z);
                        apply(chunk, changes);
                        plugin.getTracker().afterMerge(world, changes.x, changes.z, client);
                    }
                }
                case ENTITIES -> placeEntity(changes.entity);
                case REMOVE -> {
                    if ((changes.positions.length == 0) || (! builds[changes.build].removed)) {
                        return;
                    } else if (failedBuilds.contains(changes.build) || (chunk == null) || (! isUnchanged(chunk, changes))) {
                        skipped.add(changes.x + "," + changes.z);
                    } else {
                        plugin.getTracker().beforeMerge(world, changes.x, changes.z);
                        takeAway(chunk, changes);
                        plugin.getTracker().afterMerge(world, changes.x, changes.z, client);
                    }
                }
            }
        }

        /**
         * Remember where the contents of blocks have to be copied to, in case they are changed while this is busy.
         */
        void findCopies(Changes changes) {
            allChunks.add(changes.x + "," + changes.z);
            for (int i = 0; (changes.copies != null) && (i < changes.copies.length); i++) {
                final int position = changes.copies[i][1];
                copyTargets.computeIfAbsent(changes.copies[i][0], key -> new ArrayList<>()).add(new int[] {(changes.x << 4) | (position & 0xf), (position >> 8) + minHeight, (changes.z << 4) | ((position >> 4) & 0xf)});
            }
        }

        /**
         * Remember the contents of the blocks that are moved or copied from a chunk, and everything that hangs on or stands
         * in what is moved, copied or deleted.
         */
        private void capture(Chunk chunk) {
            for (int i: capturesByChunk.getOrDefault(getKey(chunk.getX(), chunk.getZ()), List.of())) {
                capturedStates[i] = world.getBlockAt(captures[i][0], captures[i][1], captures[i][2]).getState();
            }
            for (Entity entity: chunk.getEntities()) {
                if ((entity instanceof Player) || (entity instanceof LeashHitch) || entity.isInsideVehicle() || entity.getPassengers().stream().anyMatch(passenger -> passenger instanceof Player)) {
                    continue;
                }
                final Location location = entity.getLocation();
                int x = location.getBlockX(), z = location.getBlockZ();
                double y = location.getY();
                final boolean hanging = entity instanceof Hanging;
                if (hanging) {
                    // It belongs to the block behind it
                    final BlockFace face = ((Hanging) entity).getAttachedFace();
                    x += face.getModX();
                    z += face.getModZ();
                    y = location.getBlockY() + face.getModY();
                }
                final boolean decoration = hanging || (entity instanceof ArmorStand) || (entity instanceof Display) || (entity instanceof Interaction);
                final int column = (x & 0xf) | ((z & 0xf) << 4);
                for (Source source: sources.getOrDefault(getKey(x >> 4, z >> 4), List.of())) {
                    // Something can stand on top of it
                    if ((source.top[column] < 0) || (y < source.bottom[column] + minHeight - 0.01) || (y > source.top[column] + minHeight + (hanging ? 0 : (((entity instanceof Display) || (entity instanceof Interaction)) ? 4 : 1.6)))) {
                        continue;
                    }
                    final Build build = builds[source.build];
                    for (int i = 0; i < build.offsets.length; i++) {
                        final boolean move = build.removed && (i == build.offsets.length - 1);
                        if (move) {
                            movedEntities.add(entity.getUniqueId());
                        }
                        if (move || decoration) {
                            capturedEntities.add(new CapturedEntity(entity, source.build, location.clone().add(build.offsets[i][0], build.offsets[i][1], build.offsets[i][2]), move));
                        }
                    }
                    if (build.removed && (build.offsets.length == 0) && decoration) {
                        capturedEntities.add(new CapturedEntity(entity, source.build, null, true));
                        deletedEntities.computeIfAbsent(getKey(x >> 4, z >> 4), key -> new ArrayList<>()).add(entity.getUniqueId());
                    }
                    break;
                }
            }
        }

        /**
         * Put something that was in, on or attached to a build in its new location.
         */
        private void placeEntity(CapturedEntity captured) {
            final Entity entity = world.getEntity(captured.id);
            if ((entity == null) || (! entity.isValid())) {
                return;
            } else if (captured.target == null) {
                entity.remove();
                return;
            }
            for (Entity present: world.getNearbyEntities(captured.target, 0.05, 0.05, 0.05)) {
                if ((present != entity) && ((! captured.move) || (entity instanceof Hanging)) && (present.getType() == entity.getType()) && (present.getLocation().distanceSquared(captured.target) < 0.0001)) {
                    // It was already copied by a merge that was interrupted
                    if (captured.move) {
                        entity.remove();
                    }
                    return;
                }
            }
            if (! captured.move) {
                copy(entity, captured.target);
            } else if (entity instanceof Hanging) {
                // Teleporting these does not always work
                if (copy(entity, captured.target) != null) {
                    entity.remove();
                }
            } else {
                entity.teleport(captured.target, TeleportFlag.EntityState.RETAIN_PASSENGERS);
            }
        }

        /**
         * Copy something that does not live. {@link Entity#copy(Location)} loses what is in an item frame and on a
         * painting, and to which side of a block they are attached.
         */
        private Entity copy(Entity entity, Location target) {
            if (! isAttached(entity)) {
                return entity.copy(target);
            }
            final Hanging original = (Hanging) entity;
            final Location block = target.clone();
            if (original instanceof Painting painting) {
                // The location is its centre, which is on the edge of a block if the size is even
                final BlockFace right = switch (painting.getFacing()) {
                    case NORTH -> BlockFace.WEST;
                    case WEST -> BlockFace.SOUTH;
                    case SOUTH -> BlockFace.EAST;
                    default -> BlockFace.NORTH;
                };
                final double offset = (painting.getArt().getBlockWidth() % 2 == 0) ? 0.5 : 0.0;
                block.subtract(right.getModX() * offset, (painting.getArt().getBlockHeight() % 2 == 0) ? 0.5 : 0.0, right.getModZ() * offset);
            }
            try {
                return world.spawn(block, original.getType().getEntityClass().asSubclass(Hanging.class), copy -> {
                    copy.setFacingDirection(original.getFacing(), true);
                    if ((copy instanceof ItemFrame frame) && (original instanceof ItemFrame originalFrame)) {
                        frame.setItem(originalFrame.getItem(), false);
                        frame.setItemDropChance(originalFrame.getItemDropChance());
                        frame.setRotation(originalFrame.getRotation());
                        frame.setVisible(originalFrame.isVisible());
                        frame.setFixed(originalFrame.isFixed());
                    } else if ((copy instanceof Painting painting) && (original instanceof Painting originalPainting)) {
                        painting.setArt(originalPainting.getArt(), true);
                    }
                    copy.customName(original.customName());
                    copy.setCustomNameVisible(original.isCustomNameVisible());
                    copy.setInvulnerable(original.isInvulnerable());
                    copy.setGlowing(original.isGlowing());
                    copy.setSilent(original.isSilent());
                    original.getScoreboardTags().forEach(copy::addScoreboardTag);
                    original.getPersistentDataContainer().copyTo(copy.getPersistentDataContainer(), true);
                });
            } catch (IllegalArgumentException e) {
                plugin.getLogger().warning("Could not put " + original.getType().getKey() + " at " + target.getBlockX() + "," + target.getBlockY() + "," + target.getBlockZ() + ": " + e.getMessage());
                return null;
            }
        }

        /**
         * Take something away that has been put in its new location.
         */
        private void takeAway(Chunk chunk, Changes changes) {
            for (int i: capturesByChunk.getOrDefault(getKey(chunk.getX(), chunk.getZ()), List.of())) {
                // Someone may have put something in a chest or taken it out in the meantime
                if ((capturedStates[i] instanceof Container before) && (world.getBlockAt(captures[i][0], captures[i][1], captures[i][2]).getState() instanceof Container now)
                        && (! Arrays.equals(before.getSnapshotInventory().getContents(), now.getSnapshotInventory().getContents()))) {
                    for (int[] target: copyTargets.getOrDefault(i, List.of())) {
                        copyState(now, world.getBlockAt(target[0], target[1], target[2]));
                    }
                    capturedStates[i] = now;
                }
            }
            for (Entity entity: chunk.getEntities()) {
                if ((entity instanceof Player player) && (player.getLocation().getY() >= changes.bottom[(player.getLocation().getBlockX() & 0xf) | ((player.getLocation().getBlockZ() & 0xf) << 4)] + minHeight)) {
                    // The floor might disappear
                    player.addPotionEffect(new PotionEffect(PotionEffectType.SLOW_FALLING, 400, 0));
                }
            }
            empty(chunk, changes);
            for (int i = 0; i < changes.positions.length; i++) {
                getBlock(chunk, changes.positions[i]).setBlockData(blocks[changes.newBlocks[i]], false);
            }
        }

        /**
         * Empty the chests, etc. that will be replaced by something else. Otherwise the server drops what is in them, so
         * that everything would exist twice if they are moved.
         *
         * @param changes The changes that will be made, or {@code null} if everything will be replaced.
         */
        private void empty(Chunk chunk, Changes changes) {
            final BlockState[] states = chunk.getTileEntities(false);
            if (states.length == 0) {
                return;
            }
            final Map<Integer, Material> newMaterials = new HashMap<>();
            for (int i = 0; (changes != null) && (i < changes.positions.length); i++) {
                newMaterials.put(changes.positions[i], blocks[changes.newBlocks[i]].getMaterial());
            }
            for (BlockState state: states) {
                final int position = ((state.getY() - minHeight) << 8) | ((state.getZ() & 0xf) << 4) | (state.getX() & 0xf);
                final Material newMaterial = (changes != null) ? newMaterials.get(position) : Material.AIR;
                if ((newMaterial != null) && (newMaterial != state.getType())) {
                    state.getBlockData().createBlockState().copy(state.getLocation()).update(true, false);
                }
            }
        }

        private static void copyState(BlockState state, Block block) {
            if (block.getType() == state.getType()) {
                state.copy(block.getLocation()).update(true, false);
            }
        }

        private void stop() {
            task.cancel();
            for (DataInputStream stream: new DataInputStream[] {in, checkIn}) {
                try {
                    if (stream != null) {
                        stream.close();
                    }
                } catch (IOException e) {
                    plugin.getLogger().log(Level.WARNING, "Could not close the changes", e);
                }
            }
            world.removePluginChunkTickets(plugin);
        }

        private void finish() {
            stop();
            world.save();
            skippedChunks = String.join(";", skipped);
            plugin.getLogger().info("Merged changes from WorldPainter into " + (isRefused ? 0 : chunkCount) + " chunks of " + worldName + "; skipped " + skipped.size());
            swapper.succeed(id, "changes were merged into " + worldName + " at " + DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(LocalDateTime.now()));
        }

        private Block getBlock(Chunk chunk, int position) {
            return chunk.getBlock(position & 0xf, (position >> 8) + minHeight, (position >> 4) & 0xf);
        }

        /**
         * Check that nobody has changed the blocks since WorldPainter has seen them.
         */
        private boolean isUnchanged(Chunk chunk, Changes changes) {
            for (int i = 0; i < changes.positions.length; i++) {
                if (changes.oldBlocks[i] == -1) {
                    continue;
                }
                final Material present = getBlock(chunk, changes.positions[i]).getType();
                if ((present != blocks[changes.oldBlocks[i]].getMaterial()) && (present != blocks[changes.newBlocks[i]].getMaterial()) && (! CHANGEABLE.contains(present)) && (! Tag.LEAVES.isTagged(present))) {
                    plugin.getLogger().info("Skipping chunk " + changes.x + "," + changes.z + " because " + present.getKey() + " was placed there in the meantime");
                    return false;
                }
            }
            return true;
        }

        private void apply(Chunk chunk, Changes changes) {
            if (changes.isNew) {
                clear(chunk);
            }
            // First take everything with contents, because it might be moved to the location of something else
            final BlockState[] states = new BlockState[changes.moves.length];
            for (int i = 0; i < states.length; i++) {
                states[i] = getBlock(chunk, changes.moves[i][0]).getState();
            }
            for (UUID id: deletedEntities.getOrDefault(getKey(changes.x, changes.z), List.of())) {
                // Before it notices that there is nothing behind it anymore, and drops
                final Entity entity = world.getEntity(id);
                if (entity != null) {
                    entity.remove();
                }
            }
            empty(chunk, changes);
            for (int i = 0; i < changes.positions.length; i++) {
                // Without physics, so that nothing falls down, pops off or flows away halfway through
                getBlock(chunk, changes.positions[i]).setBlockData(blocks[changes.newBlocks[i]], false);
            }
            for (int i = 0; i < states.length; i++) {
                copyState(states[i], getBlock(chunk, changes.moves[i][1]));
            }
            for (int i = 0; (changes.copies != null) && (i < changes.copies.length); i++) {
                if (capturedStates[changes.copies[i][0]] != null) {
                    copyState(capturedStates[changes.copies[i][0]], getBlock(chunk, changes.copies[i][1]));
                }
            }
            if (changes.biomes != null) {
                for (int cell = 0; cell < 16; cell++) {
                    if (changes.biomes[cell] >= 0) {
                        for (int y = minHeight; y < maxHeight; y += 4) {
                            setBiome((changes.x << 4) | ((cell & 3) << 2), y, (changes.z << 4) | ((cell >> 2) << 2), biomes[changes.biomes[cell]]);
                        }
                    }
                }
                world.refreshChunk(changes.x, changes.z);
            }
            if (changes.shifts != null) {
                moveEntities(chunk, changes);
            }
            if ((changes.placedBuilds != null) && (changes.placedBuilds.length > 0)) {
                for (Entity entity: chunk.getEntities()) {
                    if ((entity instanceof Player player) && (! isFree(player.getLocation()))) {
                        // Something was put there
                        player.teleport(findRoom(player.getLocation()));
                        player.setFallDistance(0);
                    }
                }
            }
        }

        private boolean isFree(Location location) {
            return location.getBlock().isPassable() && location.clone().add(0, 1, 0).getBlock().isPassable();
        }

        private Location findRoom(Location location) {
            while ((location.getY() < maxHeight) && (! isFree(location))) {
                location.add(0, 1, 0);
            }
            return location;
        }

        /**
         * Set the biome of 4x4x4 blocks. In Minecraft 26.1 that is the smallest unit, but later versions have a biome for every
         * block.
         */
        private void setBiome(int x, int y, int z, Biome biome) {
            if (biomePerBlock == null) {
                final Biome previous = world.getBiome(x + 1, y, z);
                if ((! previous.equals(biome)) && (! world.getBiome(x, y, z).equals(biome))) {
                    world.setBiome(x, y, z, biome);
                    biomePerBlock = world.getBiome(x + 1, y, z).equals(previous);
                }
            }
            if ((biomePerBlock != null) && (! biomePerBlock)) {
                world.setBiome(x, y, z, biome);
                return;
            }
            for (int i = 0; i < 64; i++) {
                world.setBiome(x + (i & 3), y + (i >> 4), z + ((i >> 2) & 3), biome);
            }
        }

        private void clear(Chunk chunk) {
            empty(chunk, null);
            final BlockData air = Material.AIR.createBlockData();
            for (int position = 0; position < (maxHeight - minHeight) << 8; position++) {
                final Block block = getBlock(chunk, position);
                if (! block.getType().isAir()) {
                    block.setBlockData(air, false);
                }
            }
        }

        /**
         * Move what hangs on something in a chunk along with that. It may be in the next chunk itself.
         */
        private void moveHangings(Chunk chunk, Changes changes) {
            if (chunk == null) {
                return;
            }
            for (Entity entity: chunk.getEntities()) {
                if ((! isAttached(entity)) || movedEntities.contains(entity.getUniqueId())) {
                    continue;
                }
                final Location location = entity.getLocation();
                final Block support = location.getBlock().getRelative(((Hanging) entity).getAttachedFace());
                if (((support.getX() >> 4) != changes.x) || ((support.getZ() >> 4) != changes.z)) {
                    // That happens together with the other chunk, if at all
                    continue;
                }
                final int column = (support.getX() & 0xf) | ((support.getZ() & 0xf) << 4);
                int shift = changes.shifts[column];
                if ((shift != 0) && (support.getY() <= changes.ground[column])) {
                    // It is attached to the ground itself, for instance to a cliff
                    final Heights own = heights.get(getKey(chunk.getX(), chunk.getZ()));
                    shift = (own != null) ? own.shifts[(location.getBlockX() & 0xf) | ((location.getBlockZ() & 0xf) << 4)] : 0;
                }
                if (shift != 0) {
                    final Entity copy = copy(entity, location.add(0, shift, 0));
                    if (copy != null) {
                        movedEntities.add(copy.getUniqueId());
                        entity.remove();
                    }
                }
            }
        }

        private static boolean isAttached(Entity entity) {
            return (entity instanceof ItemFrame) || (entity instanceof Painting);
        }

        /**
         * Move everything that is on the ground along with it.
         */
        private void moveEntities(Chunk chunk, Changes changes) {
            moveHangings(chunk, changes);
            changes.neighbours.values().forEach(neighbour -> moveHangings(neighbour.join(), changes));
            for (Entity entity: chunk.getEntities()) {
                if (entity.isInsideVehicle() || isAttached(entity) || movedEntities.contains(entity.getUniqueId())) {
                    // Moves along with the vehicle, was in the next chunk before, or belongs to something that will be moved
                    continue;
                }
                final Location location = entity.getLocation();
                final int column = (location.getBlockX() & 0xf) | ((location.getBlockZ() & 0xf) << 4);
                if ((changes.shifts[column] == 0) || (location.getY() < changes.ground[column] + 0.5)) {
                    continue;
                }
                location.add(0, changes.shifts[column], 0);
                if (entity instanceof Player player) {
                    findRoom(location);
                    player.setFallDistance(0);
                }
                entity.teleport(location);
                movedEntities.add(entity.getUniqueId());
            }
        }

        private final String id, worldName, client;
        private final int maxTimePerTick;
        /** The average number of milliseconds per tick that this has used. */
        private double timeUsed;
        private final Path file;
        private int minHeight, maxHeight, chunkCount, sourceCount, startedCount, doneCount, waitTicks;
        private Phase phase;
        /** The coordinates of the blocks of which the contents have to be copied. */
        private int[][] captures;
        /** What has to be moved, copied or deleted, or {@code null} if there is nothing. */
        private Build[] builds;
        private BlockState[] capturedStates;
        /** Per chunk what comes from there. */
        private final Map<Long, List<Source>> sources = new LinkedHashMap<>();
        private final Map<Long, List<Integer>> capturesByChunk = new HashMap<>();
        private final Map<Integer, List<int[]>> copyTargets = new HashMap<>();
        private final List<CapturedEntity> capturedEntities = new ArrayList<>();
        private final Map<Long, List<UUID>> deletedEntities = new HashMap<>();
        /** What has been moved up or down along with the ground, or should not be because it belongs to something that is moved. */
        private final Set<UUID> movedEntities = new HashSet<>();
        /** How far everything goes up, for all chunks in which something does. */
        private final Map<Long, Heights> heights = new HashMap<>();
        private final Set<Integer> failedBuilds = new HashSet<>();
        /** The chunks that have to be loaded for the current phase. */
        private final List<Long> jobs = new ArrayList<>();
        private final Map<Long, Integer> tickets = new HashMap<>();
        private final Set<String> allChunks = new LinkedHashSet<>();
        /** Whether nothing should be changed because someone else is changing something. */
        private boolean isRefused;
        private String[] blockNames, biomeNames;
        private BlockData[] blocks;
        private Biome[] biomes;
        /** Whether every block has its own biome on this server, or {@code null} if that is not known yet. */
        private Boolean biomePerBlock;
        private World world;
        private DataInputStream in, checkIn;
        private BukkitTask task;
        private final Queue<Changes> loading = new ArrayDeque<>();
        private final Set<String> skipped = new LinkedHashSet<>();
    }

    /** Per column of a chunk how far things have to be moved up, and the original height of the ground. */
    private record Heights(short[] shifts, short[] ground) {}

    /**
     * The changes to one chunk. A position is the level above the bottom times 256, plus z times 16, plus x.
     */
    private static final class Changes {
        private int x, z;
        /** Whether the chunk did not exist. */
        private boolean isNew, isSkipped;
        private int[] positions, oldBlocks, newBlocks;
        /** The old and new positions of blocks with contents. */
        private int[][] moves;
        /** Per four by four columns, or {@code null} if they don't change. */
        private short[] biomes;
        /** Per column how far entities have to be moved up, and the original height of the ground. {@code null} if there is nothing to move. */
        private short[] shifts, ground;
        private CompletableFuture<Chunk> chunk;
        /** The chunks next to it that may contain something that hangs on something in this one. */
        private final Map<BlockFace, CompletableFuture<Chunk>> neighbours = new EnumMap<>(BlockFace.class);

        /**
         * Get on which sides something on the edge of this chunk goes up or down.
         */
        private Set<BlockFace> getNeighbours() {
            final Set<BlockFace> faces = EnumSet.noneOf(BlockFace.class);
            for (int i = 0; (shifts != null) && (i < 16); i++) {
                if (shifts[i] != 0) {
                    faces.add(BlockFace.NORTH);
                }
                if (shifts[(15 << 4) | i] != 0) {
                    faces.add(BlockFace.SOUTH);
                }
                if (shifts[i << 4] != 0) {
                    faces.add(BlockFace.WEST);
                }
                if (shifts[(i << 4) | 15] != 0) {
                    faces.add(BlockFace.EAST);
                }
            }
            return faces;
        }

        /** Whether the entities in the chunk have to be loaded too. */
        private boolean needsEntities;
        /** The numbers of blocks of which the contents have to be copied, and the positions where they go. */
        private int[][] copies;
        /** The numbers of what has been moved or copied to here. */
        private int[] placedBuilds;
        /** The number of what is moved, copied or deleted from here. */
        private int build;
        /** Per column the lowest and highest level that belong to {@link #build}, or -1. */
        private short[] bottom, top;
        private CapturedEntity entity;
        private int targetX, targetZ;
        private CompletableFuture<Chunk> targetChunk;
    }

    private enum Phase {
        /** Check whether nobody has changed anything. */
        CHECK,
        /** Remember the contents of everything that is moved or copied. */
        CAPTURE,
        /** Change the chunks, including putting everything in its new location. */
        APPLY,
        /** Move everything that is in what was moved. */
        ENTITIES,
        /** Take away what was moved from its original location. */
        REMOVE
    }

    /**
     * Something that is moved, copied or deleted.
     *
     * @param removed Whether it does not stay in its original location.
     * @param offsets How far away its new locations are.
     */
    private record Build(boolean removed, int[][] offsets) {}

    /**
     * The part of a build that is in one chunk.
     */
    private record Source(int build, short[] bottom, short[] top) {}

    /**
     * Something that is in, on or attached to a build.
     */
    private static final class CapturedEntity {
        private CapturedEntity(Entity entity, int build, Location target, boolean move) {
            id = entity.getUniqueId();
            chunkX = entity.getLocation().getBlockX() >> 4;
            chunkZ = entity.getLocation().getBlockZ() >> 4;
            this.build = build;
            this.target = target;
            this.move = move;
        }

        private final UUID id;
        private final int chunkX, chunkZ, build;
        /** Where it should go, or {@code null} if it should be removed. */
        private final Location target;
        private final boolean move;
    }
}
