package org.pepsoft.worldpainter.syncplugin;

import org.pepsoft.worldpainter.syncplugin.Link.Edit;
import org.pepsoft.worldpainter.syncplugin.Link.Keep;
import org.pepsoft.worldpainter.syncplugin.Link.Outcome;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Applies changes from WorldPainter to a world on a Calcite server while it is in use.
 *
 * <p>This reads what is there from the files of the world, right after the server has saved them, and has the server
 * replace blocks only if they are still what they were in those files. If something else is there by then, everything that
 * was changed in that chunk is undone, and it is tried again. A chunk is skipped if someone has built something in it since
 * WorldPainter has seen it.
 */
final class CalciteMerger {
    /**
     * @param folder The folder of the plugin.
     */
    CalciteMerger(Link link, SyncStatus status, ChangeLog changeLog, Path folder, Logger logger) {
        this.link = link;
        this.status = status;
        this.changeLog = changeLog;
        this.folder = folder;
        this.logger = logger;
    }

    /**
     * Get the chunks that were skipped during the most recent merge.
     */
    String getSkippedChunks() {
        return skippedChunks;
    }

    /**
     * Check a file with changes, and start to apply them.
     *
     * @param id          Identifies this in the status.
     * @param name        The name that WorldPainter uses for the world.
     * @param worldFolder The folder with the files of the world.
     * @param file        The changes. This will be deleted afterwards.
     * @param queue       Identifies the merge of which this is a part, all of which share one backup.
     * @param client      Identifies the copy of the world from which the changes come.
     */
    void start(String id, String name, Link.World world, Path worldFolder, Path file, String queue, String client) throws IOException, SyncException {
        skippedChunks = "";
        final Merge merge = new Merge(id, name, world, worldFolder, file, queue, client);
        merge.check();
        status.setBusy(id, "Making a backup");
        final Thread thread = new Thread(() -> run(merge, file), "Merger");
        thread.start();
    }

    private void run(Merge merge, Path file) {
        try {
            merge.run();
            status.succeed(merge.id, "changes were merged into " + merge.name + " at " + DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(LocalDateTime.now()));
        } catch (SyncException e) {
            status.fail(merge.id, e.getMessage());
        } catch (IOException | InterruptedException | RuntimeException | Error e) {
            logger.log(Level.SEVERE, "Error while merging changes into " + merge.name, e);
            status.fail(merge.id, merge.isStarted ? "The merge stopped halfway; see plugins/worldpaintersync/helper.log on the server. Merge again to finish it."
                    : "The merge could not be started; see plugins/worldpaintersync/helper.log on the server. Nothing was changed.");
        } finally {
            // Something may hang on the edge between this part of a merge and the next one
            synchronized (this) {
                unguarding = timer.schedule(() -> {
                    try {
                        link.unguard();
                    } catch (IOException e) {
                        // The server has stopped, so nothing is protected any more
                    }
                }, GUARD_TIME, TimeUnit.SECONDS);
            }
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                logger.log(Level.WARNING, "Could not delete " + file, e);
            }
        }
    }

    /**
     * Copy the files that will change.
     *
     * @param regions The names of the files with the blocks. The entities are in files with the same names.
     */
    private void backUp(String worldName, Path worldFolder, Set<String> regions, String queue) throws IOException, InterruptedException {
        if (queue.isEmpty() || (! queue.equals(lastQueue)) || (! Files.isDirectory(lastBackup))) {
            lastBackup = folder.resolve("backups").resolve(worldName + "_merge_" + DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss").format(LocalDateTime.now()));
            lastQueue = queue;
        }
        for (String type: List.of("region", "entities")) {
            final Path target = lastBackup.resolve(type);
            Files.createDirectories(target);
            for (String name: regions) {
                // If it is there already, that is what it was before the first part
                if (! Files.exists(target.resolve(name))) {
                    final Path copy = target.resolve(name + ".partial");
                    if (WebServer.copyUnchanged(worldFolder.resolve(type).resolve(name), copy)) {
                        Files.move(copy, target.resolve(name));
                    }
                }
            }
        }
        if (! Files.exists(lastBackup.resolve("complete"))) {
            Files.createFile(lastBackup.resolve("complete"));
        }
        final Pattern pattern = Pattern.compile(Pattern.quote(worldName) + "_merge_\\d{4}-\\d\\d-\\d\\d_\\d\\d-\\d\\d-\\d\\d");
        final List<Path> backups;
        try (Stream<Path> stream = Files.list(folder.resolve("backups"))) {
            backups = stream.filter(path -> pattern.matcher(path.getFileName().toString()).matches()).sorted(Comparator.reverseOrder()).toList();
        }
        for (Path backup: backups.subList(Math.min(link.getBackupCount(), backups.size()), backups.size())) {
            if (backup.equals(lastBackup)) {
                // Never the one that belongs to a merge that is still busy
                continue;
            }
            final List<Path> files;
            try (Stream<Path> stream = Files.walk(backup)) {
                files = stream.sorted(Comparator.reverseOrder()).toList();
            }
            for (Path file: files) {
                Files.delete(file);
            }
        }
    }

    private static long getKey(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    private static String getRegionName(int x, int z) {
        return "r." + (x >> 5) + "." + (z >> 5) + ".mca";
    }

    private final Link link;
    private final SyncStatus status;
    private final ChangeLog changeLog;
    private final Path folder;
    private final Logger logger;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(task -> {
        final Thread thread = new Thread(task, "Merger Timer");
        thread.setDaemon(true);
        return thread;
    });
    private ScheduledFuture<?> unguarding;
    private volatile String skippedChunks = "";
    private String lastQueue = "";
    private Path lastBackup;

    /** How many seconds nothing falls off a wall after a part of a merge. */
    private static final int GUARD_TIME = 60;
    private static final int MAX_JOBS = 64, MAX_POSITIONS = 1_000_000, MAX_ATTEMPTS = 4;
    /** In bytes. */
    private static final int MAX_EDIT_SIZE = 4 << 20;
    /** How many edits to send in advance, so that the server doesn't have to wait for the next one. */
    private static final int MAX_EDITS = 32;
    /** Blocks that come and go by themselves. */
    private static final Set<String> CHANGEABLE = Stream.of("air", "cave_air", "void_air", "water", "lava", "bubble_column", "snow", "ice", "grass_block", "dirt", "mycelium", "podzol", "short_grass", "tall_grass", "fire", "vine",
            "kelp", "kelp_plant", "seagrass", "tall_seagrass", "sugar_cane", "cactus", "bamboo").map(name -> "minecraft:" + name).collect(Collectors.toSet());
    /** Blocks in which one can stand. There are more, but it does no harm to put someone above those. */
    private static final Set<String> PASSABLE = Stream.of("air", "cave_air", "void_air", "water", "bubble_column", "snow", "short_grass", "tall_grass", "fern", "large_fern", "vine", "kelp", "kelp_plant", "seagrass", "tall_seagrass",
            "sugar_cane", "dead_bush", "leaf_litter", "torch", "wall_torch", "ladder", "dandelion", "poppy", "cornflower", "rail").map(name -> "minecraft:" + name).collect(Collectors.toSet());

    private final class Merge extends ChangesFile {
        Merge(String id, String name, Link.World world, Path worldFolder, Path file, String queue, String client) {
            super(file);
            this.id = id;
            this.name = name;
            this.world = world;
            this.worldFolder = worldFolder;
            this.queue = queue;
            this.client = client;
            blockFiles = new ChunkFiles(worldFolder.resolve("region"));
            entityFiles = new ChunkFiles(worldFolder.resolve("entities"));
        }

        /**
         * Read everything once, so that it can't go wrong halfway through.
         */
        void check() throws IOException, SyncException {
            try (DataInputStream in = open()) {
                if ((world.minHeight() != minHeight) || (world.maxHeight() != maxHeight)) {
                    throw new SyncException("The world " + name + " does not have the same height on the server.");
                }
                for (int i = 0; i < chunkCount; i++) {
                    final ChunkChanges changes = read(in, new ChunkChanges());
                    addRegions(changes);
                    findCopies(changes);
                    if (changes.shifts != null) {
                        heights.put(getKey(changes.x, changes.z), new Heights(changes.shifts, changes.ground));
                    }
                    if ((guardedChunk == null) && (! changes.isNew)) {
                        guardedChunk = new int[] {changes.x, changes.z};
                    }
                }
                if (builds != null) {
                    sourceCount = readCount(in, MAX_SOURCES);
                    for (int i = 0; i < sourceCount; i++) {
                        final ChunkChanges changes = readSource(in, new ChunkChanges());
                        addRegions(changes);
                        sources.computeIfAbsent(getKey(changes.x, changes.z), key -> new ArrayList<>()).add(new Source(changes.build, changes.bottom, changes.top));
                    }
                }
                if (in.read() != -1) {
                    throw new IOException("Unexpected data after the changes");
                }
            }
        }

        private void addRegions(ChunkChanges changes) {
            // What hangs on something in this chunk may be in the next one
            for (int i = -1; i <= 1; i++) {
                regions.add(getRegionName(changes.x + i, changes.z));
                regions.add(getRegionName(changes.x, changes.z + i));
            }
        }

        /**
         * Remember where the contents of blocks have to be copied to, in case they are changed while this is busy.
         */
        private void findCopies(ChunkChanges changes) {
            allChunks.add(changes.x + "," + changes.z);
            for (int i = 0; (changes.copies != null) && (i < changes.copies.length); i++) {
                final Place place = getPlace(changes, changes.copies[i][1]);
                copyTargets.computeIfAbsent(changes.copies[i][0], key -> new ArrayList<>()).add(place);
                copyTargetPlaces.add(place);
            }
        }

        private Place getPlace(ChunkChanges changes, int position) {
            return new Place((changes.x << 4) | (position & 0xf), (position >> 8) + minHeight, (changes.z << 4) | ((position >> 4) & 0xf));
        }

        void run() throws IOException, SyncException, InterruptedException {
            total = (builds == null) ? chunkCount : (2 * (chunkCount + sourceCount) + 1);
            learnNew();
            link.save();
            isSaved = true;
            backUp(name, worldFolder, regions, queue);
            synchronized (CalciteMerger.this) {
                if (unguarding != null) {
                    unguarding.cancel(false);
                }
                if (guardedChunk != null) {
                    link.guard(world.id(), guardedChunk[0], guardedChunk[1]);
                }
            }
            status.setBusy(id, "Merging: 0%");
            if ((builds != null) && (! isUnchanged())) {
                // Something that is moved could end up being incomplete, so don't do anything at all
                skipped.addAll(allChunks);
            } else {
                if (builds != null) {
                    capture();
                }
                isStarted = true;
                try (DataInputStream in = open()) {
                    apply(in);
                    if (builds != null) {
                        placeEntities();
                        in.readInt();
                        remove(in);
                    }
                }
                link.save();
            }
            skippedChunks = String.join(";", skipped);
            logger.info("Merged changes from WorldPainter into " + (isStarted ? chunkCount : 0) + " chunks of " + name + "; skipped " + skipped.size());
        }

        /**
         * Look up all blocks and biomes that will be placed.
         */
        private void learnNew() throws IOException, SyncException, InterruptedException {
            learn(Arrays.asList(blockNames));
            final List<String> unknown = Arrays.stream(blockNames).filter(block -> states.get(block) == -1).toList();
            // Perhaps a block has different properties in this version of Minecraft
            learn(unknown.stream().map(ChunkData::getMaterial).toList());
            for (String block: unknown) {
                final int state = states.get(ChunkData.getMaterial(block));
                if (state == -1) {
                    throw new SyncException("The server does not know the block " + block + ".\nNothing was changed.");
                }
                logger.warning("Unknown properties of block " + block + "; using the default ones");
                states.put(block, state);
            }
            newMaterials = Arrays.stream(blockNames).map(ChunkData::getMaterial).toArray(String[]::new);
            biomes = link.resolve(Arrays.stream(biomeNames).map(biome -> "m " + biome).toList());
            for (int i = 0; i < biomes.length; i++) {
                if (biomes[i] == -1) {
                    throw new SyncException("The server does not know the biome " + biomeNames[i] + ".");
                }
            }
        }

        /**
         * Look up which numbers the server uses for some blocks, if that hasn't been done yet.
         */
        private void learn(Collection<String> blocks) throws IOException, InterruptedException {
            final List<String> unknown = blocks.stream().filter(block -> ! states.containsKey(block)).distinct().toList();
            if (! unknown.isEmpty()) {
                final int[] numbers = link.resolve(unknown.stream().map(block -> "b " + block).toList());
                for (int i = 0; i < numbers.length; i++) {
                    states.put(unknown.get(i), numbers[i]);
                }
            }
        }

        private void save() throws IOException, SyncException, InterruptedException {
            if (! isSaved) {
                link.save();
                isSaved = true;
            }
        }

        /**
         * Read some chunks as they were when they were last saved.
         *
         * @return The chunks that exist.
         */
        private Map<Long, ChunkData> load(Collection<Long> keys) throws IOException {
            final Map<Long, ChunkData> result = new ConcurrentHashMap<>();
            final Queue<IOException> problems = new ConcurrentLinkedQueue<>();
            keys.parallelStream().distinct().forEach(key -> {
                try {
                    final Map<String, Object> contents = blockFiles.read((int) (key >> 32), (int) (long) key);
                    if (contents != null) {
                        final ChunkData chunk = new ChunkData(contents, minHeight, maxHeight);
                        if (chunk.isComplete) {
                            result.put(key, chunk);
                        }
                    }
                } catch (IOException e) {
                    problems.add(e);
                }
            });
            if (! problems.isEmpty()) {
                throw problems.remove();
            }
            return result;
        }

        /**
         * Read everything in a chunk that isn't a block, except what rides something else, which is part of that.
         */
        private List<Map<String, Object>> loadEntities(int x, int z) throws IOException {
            final Map<String, Object> contents = entityFiles.read(x, z);
            return (contents != null) ? Nbt.getList(contents.get("Entities")).stream().map(Nbt::getCompound).filter(entity -> Entities.getId(entity) != null).toList() : List.of();
        }

        /**
         * Check that nobody has changed anything since WorldPainter has seen it.
         */
        private boolean isUnchanged() throws IOException, SyncException, InterruptedException {
            try (DataInputStream in = open()) {
                final List<Job> jobs = new ArrayList<>();
                for (int i = 0; i < chunkCount + sourceCount; i++) {
                    if (i == chunkCount) {
                        // The number of sources
                        in.readInt();
                    }
                    jobs.add(new Job((i < chunkCount) ? read(in, new ChunkChanges()) : readSource(in, new ChunkChanges()), i >= chunkCount));
                    if ((jobs.size() == MAX_JOBS) || (i == chunkCount + sourceCount - 1)) {
                        final Map<Long, ChunkData> chunks = load(jobs.stream().map(job -> job.key).toList());
                        for (Job job: jobs) {
                            job.chunk = chunks.get(job.key);
                            if (job.changes.isNew ? (job.chunk != null) : ((job.changes.positions.length > 0) && ((job.chunk == null) || (! isUnchanged(job))))) {
                                return false;
                            }
                        }
                        report(jobs.size());
                        jobs.clear();
                    }
                }
            }
            return true;
        }

        private boolean isUnchanged(Job job) {
            final ChunkChanges changes = job.changes;
            for (int i = 0; i < changes.positions.length; i++) {
                if (changes.oldBlocks[i] == -1) {
                    continue;
                }
                final String present = ChunkData.getMaterial(job.chunk.getBlock(changes.positions[i]));
                if ((! present.equals(newMaterials[changes.oldBlocks[i]])) && (! present.equals(newMaterials[changes.newBlocks[i]])) && (! CHANGEABLE.contains(present)) && (! present.endsWith("_leaves"))) {
                    logger.info("Skipping chunk " + changes.x + "," + changes.z + " because " + present + " was placed there in the meantime");
                    return false;
                }
            }
            return true;
        }

        private void report(int count) throws SyncException {
            doneCount += count;
            status.setBusy(id, "Merging: " + Math.min((int) (100L * doneCount / Math.max(total, 1)), 100) + "%");
        }

        /**
         * Remember the contents of the blocks that are moved or copied, and everything that hangs on or stands in what is
         * moved, copied or deleted.
         */
        private void capture() throws IOException {
            capturedBlocks = new String[captures.length];
            capturedContents = new ArrayList<>(Collections.nCopies(captures.length, null));
            for (int i = 0; i < captures.length; i++) {
                capturesByChunk.computeIfAbsent(getKey(captures[i][0] >> 4, captures[i][2] >> 4), key -> new ArrayList<>()).add(i);
            }
            load(capturesByChunk.keySet()).forEach((key, chunk) -> {
                for (int i: capturesByChunk.get(key)) {
                    final int position = getPosition(captures[i][0], captures[i][1], captures[i][2]);
                    capturedBlocks[i] = ChunkData.getMaterial(chunk.getBlock(position));
                    capturedContents.set(i, chunk.contents.get(position));
                }
            });
            // Something can hang on a block in the next chunk
            final Set<Long> chunks = new LinkedHashSet<>();
            for (long key: sources.keySet()) {
                final int x = (int) (key >> 32), z = (int) key;
                chunks.addAll(List.of(key, getKey(x - 1, z), getKey(x + 1, z), getKey(x, z - 1), getKey(x, z + 1)));
            }
            for (long key: chunks) {
                for (Map<String, Object> entity: loadEntities((int) (key >> 32), (int) key)) {
                    if (! Entities.isLeash(entity)) {
                        capture(entity, (int) (key >> 32), (int) key);
                    }
                }
            }
        }

        private void capture(Map<String, Object> entity, int chunkX, int chunkZ) {
            final double[] location = Entities.getLocation(entity);
            final int[] block = Entities.getBlock(entity);
            final boolean attached = Entities.isAttached(entity);
            Source source;
            if (attached) {
                // It belongs to the block behind it
                final int[] support = Entities.getSupport(entity);
                source = findSource(entity, support[0], support[1], support[2]);
                if (source == null) {
                    // In a cellar it can hang on the ground itself
                    source = findSource(entity, block[0], block[1], block[2]);
                }
            } else {
                source = findSource(entity, block[0], location[1], block[2]);
            }
            if (source == null) {
                return;
            }
            final Build build = builds[source.build];
            final boolean decoration = Entities.isDecoration(entity);
            for (int i = 0; i < build.offsets().length; i++) {
                final boolean move = build.removed() && (i == build.offsets().length - 1);
                if (move) {
                    movedEntities.add(Entities.getId(entity));
                }
                if (move || decoration) {
                    capturedEntities.add(new CapturedEntity(entity, chunkX, chunkZ, source.build, build.offsets()[i], move));
                }
            }
            if (build.removed() && (build.offsets().length == 0) && decoration) {
                capturedEntities.add(new CapturedEntity(entity, chunkX, chunkZ, source.build, null, true));
            }
        }

        /**
         * Find what is moved, copied or deleted in, on or attached to which something is.
         *
         * @return {@code null} if there is nothing.
         */
        private Source findSource(Map<String, Object> entity, int x, double y, int z) {
            final int column = (x & 0xf) | ((z & 0xf) << 4);
            // Something can stand on top of it
            final double margin = Entities.isAttached(entity) ? 0 : (Entities.isDisplay(entity) ? 4 : 1.6);
            for (Source source: sources.getOrDefault(getKey(x >> 4, z >> 4), List.of())) {
                if ((source.top[column] >= 0) && (y >= source.bottom[column] + minHeight - 0.01) && (y <= source.top[column] + minHeight + margin)) {
                    return source;
                }
            }
            return null;
        }

        private int getPosition(int x, int y, int z) {
            return ((y - minHeight) << 8) | ((z & 0xf) << 4) | (x & 0xf);
        }

        /**
         * Change the chunks, including putting everything that is moved or copied in its new location.
         */
        private void apply(DataInputStream in) throws IOException, SyncException, InterruptedException {
            final List<Job> jobs = new ArrayList<>();
            int positionCount = 0;
            for (int i = 0; i < chunkCount; i++) {
                final Job job = new Job(read(in, new ChunkChanges()), false);
                jobs.add(job);
                positionCount += job.changes.positions.length;
                if ((jobs.size() == MAX_JOBS) || (positionCount > MAX_POSITIONS) || (i == chunkCount - 1)) {
                    perform(jobs);
                    report(jobs.size());
                    jobs.clear();
                    positionCount = 0;
                }
            }
        }

        /**
         * Take away what was moved from its original location.
         */
        private void remove(DataInputStream in) throws IOException, SyncException, InterruptedException {
            final List<Job> jobs = new ArrayList<>();
            for (int i = 0; i < sourceCount; i++) {
                final ChunkChanges changes = readSource(in, new ChunkChanges());
                if ((changes.positions.length > 0) && builds[changes.build].removed()) {
                    if (failedBuilds.contains(changes.build)) {
                        skip(changes);
                    } else {
                        jobs.add(new Job(changes, true));
                    }
                }
                if ((jobs.size() == MAX_JOBS) || (i == sourceCount - 1)) {
                    // After this, everything exists at least once in the files
                    save();
                    perform(jobs);
                    jobs.clear();
                }
                report(1);
            }
        }

        /**
         * If someone has put something in a chest, etc. or taken something out since the world was saved, change that in its new
         * location, too.
         *
         * @param outcome What the server has done, which says what was in everything at the moment that it was moved or removed.
         */
        private void update(Job job, Outcome outcome) throws IOException, InterruptedException {
            final Map<Place, Map<String, Object>> removed = new HashMap<>();
            final List<Map<String, Object>> removedEntities = new ArrayList<>();
            for (byte[] undo: outcome.undo()) {
                for (Rows.Row row: Rows.read(undo)) {
                    if (row.entity()) {
                        removedEntities.add(row.data());
                    } else {
                        removed.put(new Place(row.x(), row.y(), row.z()), ChunkData.clean(row.data()));
                    }
                }
            }
            final Rows rows = new Rows();
            job.moved.forEach((position, newPosition) -> {
                final Map<String, Object> contents = removed.get(getPlace(job.changes, position));
                if ((contents != null) && (! Nbt.equal(contents, job.chunk.contents.get(position)))) {
                    replaceContents(rows, getPlace(job.changes, newPosition), contents);
                }
            });
            for (int i: job.isSource ? capturesByChunk.getOrDefault(job.key, List.of()) : List.<Integer>of()) {
                final Place original = new Place(captures[i][0], captures[i][1], captures[i][2]);
                final Map<String, Object> contents = removed.get(original);
                // There may also be another chest that belongs to the same build and was put there by this
                if ((contents != null) && (capturedContents.get(i) != null) && (! copyTargetPlaces.contains(original)) && (! Nbt.equal(contents, capturedContents.get(i)))) {
                    capturedContents.set(i, contents);
                    copyTargets.getOrDefault(i, List.of()).forEach(place -> replaceContents(rows, place, contents));
                }
            }
            if (rows.size() > 0) {
                logger.info("Something was changed in a chest, sign, etc. while it was moved; updating it");
                edit(rows, Keep.NOTHING);
            }
            updateEntities(job.entitiesIncluded ? job.entities : Map.of(), removedEntities);
        }

        /**
         * If something that isn't a block was changed since the world was saved, change that in its new location, too.
         *
         * @param removed What they were at the moment that they were moved.
         */
        private void updateEntities(Map<UUID, Move> moves, List<Map<String, Object>> removed) throws IOException, InterruptedException {
            final List<Map<String, Object>> changed = removed.stream().filter(entity -> {
                final Move move = moves.get(Entities.getId(entity));
                return (move != null) && (move.newEntity != null) && (! Nbt.equal(Entities.getEssence(entity), Entities.getEssence(move.entity)));
            }).toList();
            if (! changed.isEmpty()) {
                logger.info(changed.size() + " entities were changed while they were moved; updating them");
                take(changed.stream().map(entity -> moves.get(Entities.getId(entity)).taken).toList());
                put(changed.stream().map(entity -> moves.get(Entities.getId(entity)).apply(entity)).toList());
            }
        }

        private void replaceContents(Rows rows, Place place, Map<String, Object> contents) {
            final Integer state = placedStates.get(place);
            if (state != null) {
                try {
                    rows.setBlock(place.x, place.y, place.z, state, state, contents);
                } catch (IOException e) {
                    // This is in memory
                    throw new IllegalStateException(e);
                }
            }
        }

        private Outcome edit(Rows rows, Keep keep) throws IOException, InterruptedException {
            isSaved = false;
            return link.await(link.edit(world.id(), rows, keep));
        }

        /**
         * Change some chunks.
         */
        private void perform(List<Job> allJobs) throws IOException, SyncException, InterruptedException {
            List<Job> jobs = allJobs;
            for (int attempt = 0; ! jobs.isEmpty(); attempt++) {
                save();
                final Map<Long, ChunkData> chunks = load(jobs.stream().map(job -> job.key).toList());
                create(jobs, chunks);
                final Set<String> kinds = new HashSet<>();
                chunks.values().forEach(chunk -> kinds.addAll(chunk.getKinds()));
                kinds.add(ChunkData.AIR);
                learn(kinds);
                final List<Job> planned = new ArrayList<>();
                for (Job job: jobs) {
                    job.chunk = chunks.get(job.key);
                    if ((job.chunk == null) || (attempt == MAX_ATTEMPTS) || (job.changes.isNew && (! job.isCreated)) || (! isUnchanged(job))) {
                        skip(job.changes);
                        if (job.changes.placedBuilds != null) {
                            // Leave the original where it is
                            Arrays.stream(job.changes.placedBuilds).forEach(failedBuilds::add);
                        }
                    } else {
                        plan(job, attempt >= 2);
                        planned.add(job);
                    }
                }
                final List<Link.Player> players = (link.getPlayers() > 0) ? link.getPlayers(world.id()) : List.of();
                movePlayersUp(planned, players);
                final List<Job> remaining = new ArrayList<>();
                execute(planned, players, remaining);
                jobs = remaining;
            }
        }

        /**
         * Do what has to be done after the blocks of a chunk have been changed.
         */
        private void finish(Job job, List<Link.Player> players) throws IOException, InterruptedException {
            if (changeLog.worlds.containsKey(name)) {
                changeLog.merged(changeLog.getTracked(name), job.changes.x, job.changes.z, job.columns.cardinality(), client);
            }
            movedEntities.addAll(job.entities.keySet());
            if (! job.entitiesIncluded) {
                moveSeparately(job.entities);
            }
            movePlayers(List.of(job), players);
        }

        private void skip(ChunkChanges changes) {
            skipped.add(changes.x + "," + changes.z);
        }

        /**
         * Have the server create the chunks that don't exist yet.
         *
         * @param chunks The chunks that exist, to which the new ones will be added.
         */
        private void create(List<Job> jobs, Map<Long, ChunkData> chunks) throws IOException, SyncException, InterruptedException {
            // If it exists by now, someone has been there in the meantime
            final List<Job> missing = jobs.stream().filter(job -> job.changes.isNew && (! chunks.containsKey(job.key))).toList();
            if (missing.isEmpty()) {
                return;
            }
            final Rows rows = new Rows();
            for (Job job: missing) {
                // It has to change something for that
                rows.setBlock(job.changes.x << 4, minHeight, job.changes.z << 4, Rows.ANY, states.computeIfAbsent(ChunkData.AIR, key -> 0), null);
                job.isCreated = true;
            }
            edit(rows, Keep.NOTHING);
            save();
            chunks.putAll(load(missing.stream().map(job -> job.key).toList()));
        }

        /**
         * Work out what has to be changed in a chunk to get what it should be from what it is now.
         *
         * @param separateEntities Whether to move what isn't a block later, because doing that together did not work.
         */
        private void plan(Job job, boolean separateEntities) throws IOException {
            final ChunkChanges changes = job.changes;
            final ChunkData chunk = job.chunk;
            final int positionCount = (maxHeight - minHeight) << 8;
            job.rows = new Rows();
            job.columns.clear();
            job.moved.clear();
            if (targets == null) {
                targets = new int[positionCount];
                Arrays.fill(targets, -1);
            }
            final BitSet sections = new BitSet();
            for (int i = 0; i < changes.positions.length; i++) {
                targets[changes.positions[i]] = changes.newBlocks[i];
                sections.set(changes.positions[i] >> 12);
            }
            final Map<Integer, Map<String, Object>> newContents = new HashMap<>();
            final Set<Integer> movedAway = new HashSet<>();
            for (int i = 0; (changes.moves != null) && (i < changes.moves.length); i++) {
                final int from = changes.moves[i][0], to = changes.moves[i][1];
                if (chunk.contents.containsKey(from)) {
                    movedAway.add(from);
                    if (isSame(chunk.getBlock(from), to)) {
                        newContents.put(to, chunk.contents.get(from));
                        job.moved.put(from, to);
                    }
                }
            }
            for (int i = 0; (changes.copies != null) && (i < changes.copies.length); i++) {
                final int from = changes.copies[i][0], to = changes.copies[i][1];
                if ((capturedContents.get(from) != null) && isSame(capturedBlocks[from], to)) {
                    newContents.put(to, capturedContents.get(from));
                }
            }
            newContents.keySet().forEach(position -> sections.set(position >> 12));
            for (int position = 0; position < positionCount; position++) {
                if ((position & 0xfff) == 0) {
                    if ((! sections.get(position >> 12)) && ((! changes.isNew) || chunk.isEmpty(position >> 12))) {
                        position += 0xfff;
                        continue;
                    }
                }
                Map<String, Object> contents = newContents.get(position);
                final int target = targets[position];
                if ((target == -1) && (contents == null) && (! changes.isNew)) {
                    continue;
                }
                targets[position] = -1;
                final String present = chunk.getBlock(position), block = (target != -1) ? blockNames[target] : (changes.isNew ? ChunkData.AIR : present);
                final int presentState = states.get(present), state = states.get(block);
                final Map<String, Object> presentContents = chunk.contents.get(position);
                if ((contents == null) && (presentContents != null) && (! changes.isNew) && ChunkData.getMaterial(block).equals(ChunkData.getMaterial(present))) {
                    if (movedAway.contains(position)) {
                        contents = new LinkedHashMap<>();
                        contents.put("id", presentContents.get("id"));
                    } else if (presentState != state) {
                        // It is only turned, for instance
                        contents = presentContents;
                        job.moved.put(position, position);
                    }
                }
                final Place place = getPlace(changes, position);
                if (copyTargetPlaces.contains(place) || job.moved.containsValue(position)) {
                    placedStates.put(place, state);
                }
                if ((presentState == state) && ((contents == null) || Nbt.equal(contents, presentContents))) {
                    continue;
                }
                job.rows.setBlock(place.x, place.y, place.z, presentState, state, contents);
                job.columns.set(position & 0xff);
            }
            for (int cell = 0; (changes.biomes != null) && (cell < 16); cell++) {
                if (changes.biomes[cell] >= 0) {
                    job.rows.setBiome((changes.x << 4) | ((cell & 3) << 2), minHeight, (changes.z << 4) | ((cell >> 2) << 2), biomes[changes.biomes[cell]], (maxHeight - minHeight) >> 2);
                }
            }
            job.entities = findMoves(job);
            job.entitiesIncluded = ! separateEntities;
            if (job.entitiesIncluded) {
                // In the same edit, so that they can't end up in different places if this is interrupted
                addMoves(job.rows, job.entities);
            }
        }

        private boolean isSame(String block, int position) {
            return (targets[position] == -1) || ChunkData.getMaterial(block).equals(newMaterials[targets[position]]);
        }

        /**
         * Have the server do what was worked out. Every chunk is changed separately, and in one tick unless there is an
         * enormous amount to change in it.
         *
         * @param players    Where the players were before this.
         * @param remaining  The chunks in which something else was changed at the same time, so that nothing was changed
         *                   by this, will be added to this.
         */
        private void execute(List<Job> jobs, List<Link.Player> players, List<Job> remaining) throws IOException, InterruptedException {
            final Queue<Job> waiting = new ArrayDeque<>();
            for (Job job: jobs) {
                if (job.rows.size() > 0) {
                    waiting.add(job);
                } else {
                    finish(job, players);
                }
            }
            isSaved = waiting.isEmpty() && isSaved;
            // Let the server go on with the next ones while this is waiting for the outcome
            final Queue<Edit> edits = new ArrayDeque<>();
            final Queue<Job> busy = new ArrayDeque<>();
            long size = 0;
            while (! (waiting.isEmpty() && busy.isEmpty())) {
                while ((! waiting.isEmpty()) && (busy.isEmpty() || ((busy.size() < MAX_EDITS) && (size + waiting.element().rows.size() <= MAX_EDIT_SIZE)))) {
                    final Job job = waiting.remove();
                    size += job.rows.size();
                    edits.add(link.edit(world.id(), job.rows, hasMovedContents(job) ? Keep.ALWAYS : Keep.IF_FAILED));
                    busy.add(job);
                }
                final Job job = busy.remove();
                final Outcome outcome = link.await(edits.remove());
                size -= job.rows.size();
                if (outcome.succeeded()) {
                    if (hasMovedContents(job)) {
                        update(job, outcome);
                    }
                    finish(job, players);
                } else {
                    logger.info("Something was changed in chunk " + job.changes.x + "," + job.changes.z + " at the same time; trying again");
                    undo(outcome);
                    remaining.add(job);
                }
            }
        }

        /**
         * Whether there is something in the blocks of a chunk that goes somewhere else, so that it matters what exactly is
         * in them at the moment that it does.
         */
        private boolean hasMovedContents(Job job) {
            return (job.isSource && capturesByChunk.containsKey(job.key)) || (! job.moved.isEmpty()) || (job.entitiesIncluded && (! job.entities.isEmpty()));
        }

        private void undo(Outcome outcome) throws IOException, InterruptedException {
            for (byte[] undo: outcome.undo()) {
                final Rows rows = new Rows();
                rows.addAll(undo);
                edit(rows, Keep.NOTHING);
            }
        }

        private void addMoves(Rows rows, Map<UUID, Move> moves) throws IOException {
            for (Move move: moves.values()) {
                rows.removeEntity(move.taken.chunkX << 4, minHeight, move.taken.chunkZ << 4, move.taken.id);
                if (move.newEntity != null) {
                    addEntity(rows, move.newEntity);
                }
            }
        }

        private void addEntity(Rows rows, Map<String, Object> entity) throws IOException {
            // The server wants to know where it is itself, which is not always the same block as that on which it hangs
            final double[] location = Entities.getLocation(entity);
            rows.addEntity((int) Math.floor(location[0]), (int) Math.floor(location[1]), (int) Math.floor(location[2]), entity);
        }

        /**
         * Move things that aren't blocks one after the other, so that it doesn't matter if some aren't there any more.
         */
        private void moveSeparately(Map<UUID, Move> moves) throws IOException, InterruptedException {
            put(take(moves.values().stream().map(Move::taken).toList()).stream().map(entity -> moves.get(Entities.getId(entity)).apply(entity)).filter(Objects::nonNull).toList());
        }

        /**
         * Take things that aren't blocks out of the world.
         *
         * @return What they were at that moment. Those that aren't there any more are left out.
         */
        private List<Map<String, Object>> take(Collection<Taken> entities) throws IOException, InterruptedException {
            final List<Map<String, Object>> result = new ArrayList<>();
            if (! entities.isEmpty()) {
                final Rows rows = new Rows();
                for (Taken entity: entities) {
                    rows.removeEntity(entity.chunkX << 4, minHeight, entity.chunkZ << 4, entity.id);
                }
                for (byte[] undo: edit(rows, Keep.ALWAYS).undo()) {
                    Rows.read(undo).stream().filter(Rows.Row::entity).map(Rows.Row::data).forEach(result::add);
                }
            }
            return result;
        }

        /**
         * Put things that aren't blocks in the world.
         */
        private void put(Collection<Map<String, Object>> entities) throws IOException, InterruptedException {
            if (entities.isEmpty()) {
                return;
            }
            final Rows rows = new Rows();
            for (Map<String, Object> entity: entities) {
                addEntity(rows, entity);
            }
            final Outcome outcome = edit(rows, Keep.IF_FAILED);
            if (outcome.problems() > 0) {
                logger.warning("The server refused to place " + outcome.problems() + " of " + entities.size() + " entities. They are still in the backup in " + lastBackup);
            }
        }

        /**
         * Find everything that has to go up or down along with the ground of a chunk, or out of what is put there, except for
         * players.
         */
        private Map<UUID, Move> findMoves(Job job) throws IOException {
            final Map<UUID, Move> result = new LinkedHashMap<>();
            for (int[] offset: new int[][] {{0, 0}, {-1, 0}, {1, 0}, {0, -1}, {0, 1}}) {
                final boolean inside = (offset[0] | offset[1]) == 0;
                if (inside ? ((job.changes.shifts == null) && ((builds == null) || job.columns.isEmpty())) : ((job.changes.shifts == null) || (! job.hasShiftOnSide(offset)))) {
                    continue;
                }
                final int x = job.changes.x + offset[0], z = job.changes.z + offset[1];
                for (Map<String, Object> entity: loadEntities(x, z)) {
                    if (movedEntities.contains(Entities.getId(entity))) {
                        continue;
                    }
                    final int[] block = Entities.getBlock(entity);
                    int shift = 0;
                    if (job.changes.shifts != null) {
                        shift = Entities.isAttached(entity) ? getHangingShift(job.changes, entity) : (inside ? getShift(block[0], Entities.getLocation(entity)[1], block[2]) : 0);
                    }
                    if (inside && (builds != null) && Entities.isLiving(entity)) {
                        // Out of a hole that is filled, for instance
                        shift = findRoom(job, block[0], block[1] + shift, block[2]) - block[1];
                    }
                    if (shift != 0) {
                        result.put(Entities.getId(entity), new Move(new Taken(Entities.getId(entity), x, z), entity, new int[] {0, shift, 0, 0}));
                    }
                }
            }
            return result;
        }

        private int getShift(int x, double y, int z) {
            final Heights heights = this.heights.get(getKey(x >> 4, z >> 4));
            final int column = (x & 0xf) | ((z & 0xf) << 4);
            return ((heights != null) && (y >= heights.ground[column] + 0.5)) ? heights.shifts[column] : 0;
        }

        /**
         * Get how far something that hangs on a block goes up, if that block is in a certain chunk.
         */
        private int getHangingShift(ChunkChanges changes, Map<String, Object> entity) {
            final int[] support = Entities.getSupport(entity), block = Entities.getBlock(entity);
            if (((support[0] >> 4) != changes.x) || ((support[2] >> 4) != changes.z)) {
                // That happens together with the other chunk, if at all
                return 0;
            }
            final int column = (support[0] & 0xf) | ((support[2] & 0xf) << 4);
            if ((changes.shifts[column] != 0) && (support[1] <= changes.ground[column])) {
                // It is attached to the ground itself, for instance to a cliff
                final Heights own = heights.get(getKey(block[0] >> 4, block[2] >> 4));
                return (own != null) ? own.shifts[(block[0] & 0xf) | ((block[2] & 0xf) << 4)] : 0;
            }
            return changes.shifts[column];
        }

        /**
         * Find the first level from a certain one at which this has not put anything in which one can't stand.
         */
        private int findRoom(Job job, int x, int y, int z) {
            while ((y >= minHeight) && (y < maxHeight - 1) && (job.isFilled(getPosition(x, y, z), newMaterials) || job.isFilled(getPosition(x, y + 1, z), newMaterials))) {
                y++;
            }
            return y;
        }

        /**
         * Before the ground goes up, bring the players on it to where it will be.
         */
        private void movePlayersUp(List<Job> jobs, List<Link.Player> players) throws IOException {
            for (Link.Player player: players) {
                final Job job = getJob(jobs, player);
                if (job == null) {
                    continue;
                }
                final int x = (int) Math.floor(player.x()), z = (int) Math.floor(player.z()), column = (x & 0xf) | ((z & 0xf) << 4);
                final int shift = getShift(x, player.y(), z);
                if (job.isSource ? (player.y() >= job.changes.bottom[column] + minHeight) : (shift != 0)) {
                    // The floor might disappear
                    link.run("effect give " + player.id() + " minecraft:slow_falling 20 0 true");
                }
                if ((! job.isSource) && (shift > 0)) {
                    teleport(player, job, player.y() + shift);
                }
            }
        }

        /**
         * Bring the players along with the ground if it goes down, and out of what was put where they are.
         */
        private void movePlayers(List<Job> jobs, List<Link.Player> players) throws IOException {
            for (Link.Player player: players) {
                final Job job = getJob(jobs, player);
                if (job == null) {
                    continue;
                }
                final int shift = job.isSource ? 0 : getShift((int) Math.floor(player.x()), player.y(), (int) Math.floor(player.z()));
                if (shift < 0) {
                    teleport(player, job, player.y() + shift);
                } else if ((shift == 0) && (builds != null) && (findRoom(job, (int) Math.floor(player.x()), (int) Math.floor(player.y()), (int) Math.floor(player.z())) != (int) Math.floor(player.y()))) {
                    teleport(player, job, player.y());
                }
            }
        }

        private static Job getJob(List<Job> jobs, Link.Player player) {
            final long key = getKey((int) Math.floor(player.x()) >> 4, (int) Math.floor(player.z()) >> 4);
            return jobs.stream().filter(job -> job.key == key).findFirst().orElse(null);
        }

        private void teleport(Link.Player player, Job job, double y) throws IOException {
            final int level = (int) Math.floor(y), room = findRoom(job, (int) Math.floor(player.x()), level, (int) Math.floor(player.z()));
            link.run(String.format(Locale.ROOT, "execute in %s run tp %s %.3f %.3f %.3f", world.id(), player.id(), player.x(), (room != level) ? room : y, player.z()));
        }

        /**
         * Put everything that was in, on or attached to what was moved or copied in its new location.
         */
        private void placeEntities() throws IOException, SyncException, InterruptedException {
            capturedEntities.removeIf(captured -> failedBuilds.contains(captured.build));
            if (! capturedEntities.isEmpty()) {
                save();
                final Map<Long, List<Map<String, Object>>> present = new HashMap<>();
                final Map<UUID, Move> moves = new LinkedHashMap<>();
                final List<Map<String, Object>> placed = new ArrayList<>();
                for (CapturedEntity captured: capturedEntities) {
                    final UUID id = Entities.getId(captured.entity);
                    final Move move = new Move(new Taken(id, captured.chunkX, captured.chunkZ), captured.entity, captured.offset);
                    if (captured.offset == null) {
                        moves.put(id, move);
                        continue;
                    }
                    final Map<String, Object> copy = move.newEntity;
                    final int[] block = Entities.getBlock(copy);
                    final long key = getKey(block[0] >> 4, block[2] >> 4);
                    if (! present.containsKey(key)) {
                        present.put(key, loadEntities(block[0] >> 4, block[2] >> 4));
                    }
                    // It was already copied by a merge that was interrupted
                    if (((! captured.move) || Entities.isAttached(captured.entity)) && present.get(key).stream().anyMatch(entity -> (! id.equals(Entities.getId(entity))) && isSameAs(entity, copy))) {
                        if (captured.move) {
                            moves.put(id, new Move(move.taken, captured.entity, null));
                        }
                        continue;
                    }
                    if (captured.move) {
                        moves.put(id, move);
                    } else {
                        placed.add(Entities.withoutId(copy));
                    }
                }
                final Rows rows = new Rows();
                addMoves(rows, moves);
                if (rows.size() > 0) {
                    final Outcome outcome = edit(rows, Keep.ALWAYS);
                    if (outcome.succeeded()) {
                        final List<Map<String, Object>> removed = new ArrayList<>();
                        for (byte[] undo: outcome.undo()) {
                            Rows.read(undo).stream().filter(Rows.Row::entity).map(Rows.Row::data).forEach(removed::add);
                        }
                        updateEntities(moves, removed);
                    } else {
                        // Some may have gone away or died
                        undo(outcome);
                        moveSeparately(moves);
                    }
                }
                put(placed);
            }
            report(1);
        }

        private static boolean isSameAs(Map<String, Object> entity1, Map<String, Object> entity2) {
            if (! Entities.getType(entity1).equals(Entities.getType(entity2))) {
                return false;
            } else if (Entities.isAttached(entity1)) {
                return Arrays.equals(Entities.getBlock(entity1), Entities.getBlock(entity2)) && Arrays.equals(Entities.getSupport(entity1), Entities.getSupport(entity2));
            }
            final double[] location1 = Entities.getLocation(entity1), location2 = Entities.getLocation(entity2);
            return (Math.abs(location1[0] - location2[0]) < 0.01) && (Math.abs(location1[1] - location2[1]) < 0.01) && (Math.abs(location1[2] - location2[2]) < 0.01);
        }

        private final String id, name, queue, client;
        private final Link.World world;
        private final Path worldFolder;
        private final ChunkFiles blockFiles, entityFiles;
        private int sourceCount, doneCount, total;
        private boolean isStarted;
        /** Whether nothing has been changed by this since the world was saved. */
        private boolean isSaved;
        /** The names of the files that may change. */
        private final Set<String> regions = new TreeSet<>();
        private int[] guardedChunk;
        /** The numbers that the server uses for blocks. */
        private final Map<String, Integer> states = new HashMap<>();
        /** The names of the blocks without their properties, and the numbers that the server uses for the biomes. */
        private String[] newMaterials;
        private int[] biomes;
        /** Only used by {@link #plan}: per position the new block, or -1. */
        private int[] targets;
        /** Per chunk what comes from there. */
        private final Map<Long, List<Source>> sources = new LinkedHashMap<>();
        private final Map<Long, List<Integer>> capturesByChunk = new HashMap<>();
        /** What was in the blocks of which the contents have to be copied. */
        private String[] capturedBlocks;
        private List<Map<String, Object>> capturedContents;
        private final Map<Integer, List<Place>> copyTargets = new HashMap<>();
        /** Where all contents are copied to. */
        private final Set<Place> copyTargetPlaces = new HashSet<>();
        /** The numbers of the blocks to which contents were moved or copied. */
        private final Map<Place, Integer> placedStates = new HashMap<>();
        private final List<CapturedEntity> capturedEntities = new ArrayList<>();
        /** What has been moved up or down along with the ground, or should not be because it belongs to something that is moved. */
        private final Set<UUID> movedEntities = new HashSet<>();
        /** How far everything goes up, for all chunks in which something does. */
        private final Map<Long, Heights> heights = new HashMap<>();
        private final Set<Integer> failedBuilds = new HashSet<>();
        private final Set<String> allChunks = new LinkedHashSet<>(), skipped = new LinkedHashSet<>();
    }

    /** Per column of a chunk how far things have to be moved up, and the original height of the ground. */
    private record Heights(short[] shifts, short[] ground) {}

    /** The part of a build that is in one chunk. */
    private record Source(int build, short[] bottom, short[] top) {}

    private record Place(int x, int y, int z) {}

    /** Something that isn't a block, and the chunk in which it was saved. */
    private record Taken(UUID id, int chunkX, int chunkZ) {}

    /**
     * What has to be done with something that isn't a block.
     *
     * @param entity    What it was when the world was saved.
     * @param offset    How far it goes and how many quarter turns, or {@code null} if it should be removed.
     * @param newEntity What it will be, or {@code null} if it should be removed.
     */
    private record Move(Taken taken, Map<String, Object> entity, int[] offset, Map<String, Object> newEntity) {
        Move(Taken taken, Map<String, Object> entity, int[] offset) {
            this(taken, entity, offset, (offset != null) ? Entities.stop(Entities.move(entity, offset[0], offset[1], offset[2], offset[3])) : null);
        }

        /**
         * Do the same with what it is now, which goes to the same place even if it has walked or fallen in the meantime.
         */
        Map<String, Object> apply(Map<String, Object> entity) {
            if (newEntity == null) {
                return null;
            }
            final double[] from = Entities.getLocation(entity), to = Entities.getLocation(this.entity);
            if (! Entities.isAttached(entity)) {
                entity = Entities.move(entity, to[0] - from[0], to[1] - from[1], to[2] - from[2]);
            }
            return Entities.stop(Entities.move(entity, offset[0], offset[1], offset[2], offset[3]));
        }
    }

    /**
     * Something that is in, on or attached to a build.
     *
     * @param offset How far it goes and how many quarter turns, or {@code null} if it should be removed.
     * @param move   Whether it does not stay in its original location.
     */
    private record CapturedEntity(Map<String, Object> entity, int chunkX, int chunkZ, int build, int[] offset, boolean move) {}

    /**
     * A chunk that has to be changed.
     */
    private static final class Job {
        /**
         * @param isSource Whether this is where something comes from that is moved or deleted.
         */
        Job(ChangesFile.ChunkChanges changes, boolean isSource) {
            this.changes = changes;
            this.isSource = isSource;
            key = getKey(changes.x, changes.z);
        }

        /**
         * Whether a block will be put somewhere in which one can't stand.
         */
        boolean isFilled(int position, String[] newMaterials) {
            if (newBlocks == null) {
                newBlocks = new HashMap<>();
                for (int i = 0; i < changes.positions.length; i++) {
                    newBlocks.put(changes.positions[i], changes.newBlocks[i]);
                }
            }
            final Integer block = newBlocks.get(position);
            return (block != null) && (! PASSABLE.contains(newMaterials[block]));
        }

        /**
         * Whether something on the edge of this chunk goes up or down.
         */
        boolean hasShiftOnSide(int[] side) {
            for (int i = 0; i < 16; i++) {
                final int x = (side[0] == 0) ? i : ((side[0] < 0) ? 0 : 15), z = (side[1] == 0) ? i : ((side[1] < 0) ? 0 : 15);
                if (changes.shifts[(z << 4) | x] != 0) {
                    return true;
                }
            }
            return false;
        }

        final ChangesFile.ChunkChanges changes;
        final boolean isSource;
        final long key;
        /** The old and new positions of blocks with contents. */
        final Map<Integer, Integer> moved = new HashMap<>();
        /** The columns in which something changes. */
        final BitSet columns = new BitSet();
        /** What is there now. */
        ChunkData chunk;
        Rows rows;
        /** What isn't a block and has to be moved, and whether that is done by the rows. */
        Map<UUID, Move> entities = Map.of();
        boolean entitiesIncluded;
        boolean isCreated;
        private Map<Integer, Integer> newBlocks;
    }
}
