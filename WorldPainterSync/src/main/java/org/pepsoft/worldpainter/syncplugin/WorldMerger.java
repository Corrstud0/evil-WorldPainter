package org.pepsoft.worldpainter.syncplugin;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.*;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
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
final class WorldMerger {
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
        swapper.setBusy(id, "Merging: 0%");
        merge.task = Bukkit.getScheduler().runTaskTimer(plugin, merge::run, 1, 1);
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

    private static final int MAGIC = 0x57504d31;
    /** In milliseconds. A tick should not take more than 50, or the server becomes slow. */
    private static final int TARGET_TICK_TIME = 45, MIN_TIME_PER_TICK = 5;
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
                if (in.readInt() != MAGIC) {
                    throw new IOException("Not a file with changes");
                }
                minHeight = in.readInt();
                maxHeight = in.readInt();
                blockNames = readNames(in);
                biomeNames = readNames(in);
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
            final int count = in.readInt(), positionCount = (maxHeight - minHeight) << 8;
            if ((count < 0) || (count > positionCount) || (Math.abs((long) changes.x) > 1875000) || (Math.abs((long) changes.z) > 1875000)) {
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
            return changes;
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
                while ((loading.size() < MAX_LOADING_CHUNKS) && (readCount < chunkCount)) {
                    load(read(in));
                }
                while ((! loading.isEmpty()) && (System.nanoTime() < end)) {
                    final Changes changes = loading.peek();
                    if (! changes.chunk.isDone()) {
                        if (++waitTicks > MAX_WAIT_TICKS * 5) {
                            throw new SyncException("The server could not load part of the world. See the server log.");
                        }
                        break;
                    }
                    final Chunk chunk = changes.chunk.get();
                    if ((changes.shifts != null) && (! chunk.isEntitiesLoaded()) && (++waitTicks < MAX_WAIT_TICKS)) {
                        break;
                    }
                    waitTicks = 0;
                    loading.remove();
                    if (changes.isSkipped || (! isUnchanged(chunk, changes))) {
                        skipped.add(changes.x + "," + changes.z);
                    } else {
                        plugin.getTracker().beforeMerge(world, changes.x, changes.z);
                        apply(chunk, changes);
                        plugin.getTracker().afterMerge(world, changes.x, changes.z, client);
                    }
                    world.removePluginChunkTicket(changes.x, changes.z, plugin);
                    doneCount++;
                }
                // The average over about as many ticks as the server does for its own duration
                timeUsed += ((System.nanoTime() - start) / 1_000_000.0 - timeUsed) / 100;
                if (doneCount == chunkCount) {
                    finish();
                } else {
                    swapper.setBusy(id, "Merging: " + (100 * doneCount / chunkCount) + "%");
                }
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

        private void load(Changes changes) {
            readCount++;
            // If it exists by now, someone has been there in the meantime
            changes.isSkipped = changes.isNew && world.isChunkGenerated(changes.x, changes.z);
            changes.chunk = world.getChunkAtAsync(changes.x, changes.z, true).thenApply(chunk -> {
                if (! task.isCancelled()) {
                    // Keep it loaded until it has been changed
                    world.addPluginChunkTicket(changes.x, changes.z, plugin);
                }
                return chunk;
            });
            loading.add(changes);
        }

        private void stop() {
            task.cancel();
            try {
                in.close();
            } catch (IOException e) {
                plugin.getLogger().log(Level.WARNING, "Could not close the changes", e);
            }
            world.removePluginChunkTickets(plugin);
        }

        private void finish() {
            stop();
            world.save();
            skippedChunks = String.join(";", skipped);
            plugin.getLogger().info("Merged changes from WorldPainter into " + (chunkCount - skipped.size()) + " chunks of " + worldName + "; skipped " + skipped.size());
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
            for (int i = 0; i < changes.positions.length; i++) {
                // Without physics, so that nothing falls down, pops off or flows away halfway through
                getBlock(chunk, changes.positions[i]).setBlockData(blocks[changes.newBlocks[i]], false);
            }
            for (int i = 0; i < states.length; i++) {
                final Block block = getBlock(chunk, changes.moves[i][1]);
                if (block.getType() == states[i].getType()) {
                    states[i].copy(block.getLocation()).update(true, false);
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
            final BlockData air = Material.AIR.createBlockData();
            for (int position = 0; position < (maxHeight - minHeight) << 8; position++) {
                final Block block = getBlock(chunk, position);
                if (! block.getType().isAir()) {
                    block.setBlockData(air, false);
                }
            }
        }

        /**
         * Move everything that is on the ground along with it.
         */
        private void moveEntities(Chunk chunk, Changes changes) {
            for (Entity entity: chunk.getEntities()) {
                if (entity.isInsideVehicle()) {
                    // Moves along with the vehicle
                    continue;
                }
                final Location location = entity.getLocation();
                final int column = (location.getBlockX() & 0xf) | ((location.getBlockZ() & 0xf) << 4);
                if ((changes.shifts[column] == 0) || (location.getY() < changes.ground[column] + 0.5)) {
                    continue;
                }
                location.add(0, changes.shifts[column], 0);
                if (entity instanceof Player player) {
                    while ((location.getY() < maxHeight) && (! (location.getBlock().isPassable() && location.clone().add(0, 1, 0).getBlock().isPassable()))) {
                        location.add(0, 1, 0);
                    }
                    player.setFallDistance(0);
                }
                entity.teleport(location);
            }
        }

        private final String id, worldName, client;
        private final int maxTimePerTick;
        /** The average number of milliseconds per tick that this has used. */
        private double timeUsed;
        private final Path file;
        private int minHeight, maxHeight, chunkCount, readCount, doneCount, waitTicks;
        private String[] blockNames, biomeNames;
        private BlockData[] blocks;
        private Biome[] biomes;
        /** Whether every block has its own biome on this server, or {@code null} if that is not known yet. */
        private Boolean biomePerBlock;
        private World world;
        private DataInputStream in;
        private BukkitTask task;
        private final Queue<Changes> loading = new ArrayDeque<>();
        private final List<String> skipped = new ArrayList<>();
    }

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
    }
}
