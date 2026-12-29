package org.pepsoft.worldpainter.syncplugin;

import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.scheduler.BukkitTask;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Reads chunks as they are at this moment, including what has not been saved yet. Only a few are read per tick, so that
 * players don't notice it, and nothing has to be saved.
 */
final class ChunkReader {
    ChunkReader(SyncPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Read some chunks. Those that do not exist are left out.
     *
     * @param chunks   The coordinates.
     * @param consumer Will be invoked on the current thread, which may not be the main thread.
     */
    void read(World world, List<int[]> chunks, Consumer consumer) throws IOException, InterruptedException, TimeoutException {
        final Queue<int[]> remaining = new ArrayDeque<>(chunks);
        final BlockingQueue<Result> results = new LinkedBlockingQueue<>();
        final int[] waiting = {0};
        // Everything in here happens on the main thread
        final BukkitTask task = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            final long end = System.nanoTime() + TIME_PER_TICK;
            // Don't collect more in memory than can be sent
            while ((! remaining.isEmpty()) && (waiting[0] < MAX_WAITING) && (results.size() < MAX_WAITING) && (System.nanoTime() < end)) {
                final int[] coords = remaining.remove();
                waiting[0]++;
                world.getChunkAtAsync(coords[0], coords[1], false).whenComplete((chunk, exception) -> {
                    waiting[0]--;
                    results.add(new Result(coords, getSnapshot(chunk), exception));
                });
            }
        }, 1, 1);
        try {
            for (int i = 0; i < chunks.size(); i++) {
                final Result result = results.poll(1, TimeUnit.MINUTES);
                if (result == null) {
                    throw new TimeoutException("The server takes too long to load chunks");
                } else if (result.exception != null) {
                    throw new IOException("Could not load chunk " + result.coords[0] + "," + result.coords[1], result.exception);
                } else if (result.snapshot != null) {
                    consumer.accept(result.coords[0], result.coords[1], encode(result.snapshot, world.getMinHeight(), world.getMaxHeight()));
                }
            }
        } finally {
            task.cancel();
        }
    }

    private static ChunkSnapshot getSnapshot(Chunk chunk) {
        return (chunk != null) ? chunk.getChunkSnapshot(false, true, false) : null;
    }

    /**
     * Describe the sections of a chunk that aren't empty: a list of the kinds of blocks and biomes, and for each section its
     * lowest level, and the numbers in that list of the 4096 blocks and of the 64 parts of 4x4x4 blocks with a biome, in
     * the order x, z, y.
     */
    private static byte[] encode(ChunkSnapshot chunk, int minHeight, int maxHeight) throws IOException {
        final Map<BlockData, Integer> blockNumbers = new HashMap<>();
        final Map<String, Integer> numbers = new LinkedHashMap<>();
        final ByteArrayOutputStream sections = new ByteArrayOutputStream();
        int count = 0;
        try (DataOutputStream out = new DataOutputStream(sections)) {
            for (int level = minHeight; level < maxHeight; level += 16) {
                if (chunk.isSectionEmpty((level - minHeight) >> 4)) {
                    continue;
                }
                count++;
                out.writeInt(level);
                BlockData previous = null;
                int number = -1;
                for (int i = 0; i < 4096; i++) {
                    final BlockData data = chunk.getBlockData(i & 0xf, level + (i >> 8), (i >> 4) & 0xf);
                    if (! data.equals(previous)) {
                        previous = data;
                        number = blockNumbers.computeIfAbsent(data, key -> getNumber(numbers, key.getAsString()));
                    }
                    out.writeShort(number);
                }
                for (int i = 0; i < 64; i++) {
                    out.writeShort(getNumber(numbers, chunk.getBiome((i & 3) << 2, level + ((i >> 4) << 2), ((i >> 2) & 3) << 2).getKey().toString()));
                }
            }
        }
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(numbers.size());
            for (String name: numbers.keySet()) {
                out.writeUTF(name);
            }
            out.writeInt(count);
            sections.writeTo(out);
        }
        return bytes.toByteArray();
    }

    private static int getNumber(Map<String, Integer> numbers, String name) {
        return numbers.computeIfAbsent(name, key -> numbers.size());
    }

    private final SyncPlugin plugin;

    /** In nanoseconds. A tick lasts 50 milliseconds. */
    private static final long TIME_PER_TICK = 2_000_000;
    private static final int MAX_WAITING = 32;

    @FunctionalInterface
    interface Consumer {
        void accept(int x, int z, byte[] contents) throws IOException;
    }

    /**
     * @param snapshot The contents, or {@code null} if the chunk does not exist.
     */
    private record Result(int[] coords, ChunkSnapshot snapshot, Throwable exception) {
    }
}
