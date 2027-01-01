package org.pepsoft.worldpainter.syncplugin;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Remembers which parts of the worlds that are used in WorldPainter have changed, and when, and describes that to
 * WorldPainter.
 *
 * <p>This does not depend on the kind of server.
 */
class ChangeLog {
    ChangeLog(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
        load();
    }

    /**
     * Start keeping track of a world, if that isn't already happening.
     */
    TrackedWorld getTracked(String world) {
        return worlds.computeIfAbsent(world, key -> {
            changed = true;
            return new TrackedWorld();
        });
    }

    /**
     * Record that WorldPainter has changed a chunk. That does not count as a change for the copy of the world from which
     * the changes came, but it does for others.
     *
     * @param count  In how many columns the surface has changed.
     * @param client Identifies the copy of the world.
     */
    void merged(TrackedWorld tracked, int x, int z, int count, String client) {
        tracked.merges.merge(new MergeKey(getKey(x >> 5, z >> 5), client), new Change(System.currentTimeMillis(), count, 1 << (((x & 31) >> 3) | (((z & 31) >> 3) << 2))),
                (change, next) -> new Change(next.time, change.count + next.count, change.tiles | next.tiles));
        changed = true;
    }

    /**
     * Record that WorldPainter has replaced a world.
     */
    void replaced(String world, String client, Area area) {
        final TrackedWorld tracked = worlds.computeIfAbsent(world, key -> new TrackedWorld());
        if (area == null) {
            tracked.changes.clear();
            tracked.touched.clear();
            tracked.merges.clear();
        } else {
            tracked.changes.keySet().removeIf(key -> area.contains(getX(key), getZ(key)));
            tracked.touched.keySet().removeIf(key -> area.contains(getX(key), getZ(key)));
            tracked.merges.keySet().removeIf(key -> area.containsRegion(getX(key.region), getZ(key.region)));
        }
        tracked.replaced = System.currentTimeMillis();
        tracked.replacedBy = client;
        changed = true;
    }

    /**
     * Describe how much has changed. May be invoked on any thread.
     *
     * @param since  The time at which WorldPainter got its copy.
     * @param client Identifies the copy.
     * @param area   The part of the world of which it is a copy, or {@code null} if it is all of it.
     * @param list   Whether to list what has changed, too.
     */
    void describe(String world, long since, String client, Area area, boolean list, Properties response) {
        final TrackedWorld tracked = worlds.get(world);
        int chunks = 0, columns = 0;
        if (tracked != null) {
            for (Map.Entry<Long, Change> entry: tracked.changes.entrySet()) {
                if ((entry.getValue().time > since) && ((area == null) || area.contains(getX(entry.getKey()), getZ(entry.getKey())))) {
                    chunks++;
                    columns += entry.getValue().count;
                }
            }
            for (Map.Entry<MergeKey, Change> entry: tracked.merges.entrySet()) {
                final Change merge = entry.getValue();
                final long region = entry.getKey().region;
                if ((merge.time > since) && (! entry.getKey().client.equals(client)) && ((area == null) || area.intersectsRegion(getX(region), getZ(region)))) {
                    chunks += (merge.count + 255) / 256;
                    columns += merge.count;
                }
            }
            if ((tracked.replaced > since) && (! tracked.replacedBy.equals(client))) {
                response.setProperty("replaced", "true");
            }
        }
        if (list) {
            list(tracked, since, client, area, response);
        }
        response.setProperty("tracked", Boolean.toString(tracked != null));
        response.setProperty("changedChunks", Integer.toString(chunks));
        response.setProperty("changedColumns", Integer.toString(columns));
    }

    /**
     * List the chunks, and the tiles of 8x8 chunks in which WorldPainter has made changes, that have changed. If there are many, only
     * those that have not changed for the longest time are listed, and the response contains the time from which to ask for
     * the rest.
     */
    private static void list(TrackedWorld tracked, long since, String client, Area area, Properties response) {
        // Something may still be recorded with the current time
        long time = System.currentTimeMillis() - 1;
        final Map<Long, Long> chunks = new HashMap<>(), tiles = new HashMap<>();
        if (tracked != null) {
            for (Map<Long, Change> changes: List.of(tracked.changes, tracked.touched)) {
                changes.forEach((key, change) -> {
                    if ((change.time > since) && ((area == null) || area.contains(getX(key), getZ(key)))) {
                        chunks.merge(key, change.time, Math::max);
                    }
                });
            }
            tracked.merges.forEach((key, merge) -> {
                if ((merge.time > since) && (! key.client.equals(client))) {
                    for (int i = 0; i < 16; i++) {
                        final int x = (getX(key.region) << 2) | (i & 3), z = (getZ(key.region) << 2) | (i >> 2);
                        if (((merge.tiles & (1 << i)) != 0) && ((area == null) || area.intersects(x << 3, z << 3, (x << 3) | 7, (z << 3) | 7))) {
                            tiles.merge(getKey(x, z), merge.time, Math::max);
                        }
                    }
                }
            });
        }
        final long[] times = Stream.concat(chunks.values().stream(), tiles.values().stream()).mapToLong(Long::longValue).sorted().toArray();
        if (times.length > MAX_LISTED) {
            time = Math.min(time, times[MAX_LISTED - 1]);
            response.setProperty("more", "true");
        }
        final long last = time;
        response.setProperty("time", Long.toString(time));
        response.setProperty("chunks", toString(chunks, last));
        response.setProperty("tiles", toString(tiles, last));
    }

    private static String toString(Map<Long, Long> times, long last) {
        return times.entrySet().stream().filter(entry -> entry.getValue() <= last).sorted(Map.Entry.comparingByValue()).map(entry -> getX(entry.getKey()) + "." + getZ(entry.getKey())).collect(Collectors.joining("_"));
    }

    static long getKey(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    static int getX(long key) {
        return (int) (key >> 32);
    }

    static int getZ(long key) {
        return (int) key;
    }

    /**
     * Store what has been noticed, if anything has changed. May be invoked on any thread.
     */
    synchronized void save() {
        if (! changed) {
            return;
        }
        changed = false;
        final Path temporaryFile = file.resolveSibling("changes.tmp");
        try {
            try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(temporaryFile))))) {
                out.writeInt(VERSION);
                final Map<String, TrackedWorld> copy = new HashMap<>(worlds);
                out.writeInt(copy.size());
                for (Map.Entry<String, TrackedWorld> entry: copy.entrySet()) {
                    out.writeUTF(entry.getKey());
                    final TrackedWorld tracked = entry.getValue();
                    out.writeLong(tracked.replaced);
                    out.writeUTF(tracked.replacedBy);
                    write(out, new HashMap<>(tracked.changes));
                    write(out, new HashMap<>(tracked.touched));
                    final Map<MergeKey, Change> merges = new HashMap<>(tracked.merges);
                    out.writeInt(merges.size());
                    for (Map.Entry<MergeKey, Change> merge: merges.entrySet()) {
                        out.writeUTF(merge.getKey().client);
                        write(out, merge.getKey().region, merge.getValue());
                    }
                }
            }
            Files.move(temporaryFile, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            logger.log(Level.WARNING, "Could not save which parts of the worlds have changed", e);
        }
    }

    private void load() {
        if (! Files.exists(file)) {
            return;
        }
        try (DataInputStream in = new DataInputStream(new GZIPInputStream(new BufferedInputStream(Files.newInputStream(file))))) {
            final int version = in.readInt();
            if ((version < 1) || (version > VERSION)) {
                return;
            }
            final int count = in.readInt();
            for (int i = 0; i < count; i++) {
                final TrackedWorld tracked = new TrackedWorld();
                final String name = in.readUTF();
                if (version == 1) {
                    readVersion1(in, tracked);
                    worlds.put(name, tracked);
                    continue;
                }
                tracked.replaced = in.readLong();
                tracked.replacedBy = in.readUTF();
                read(in, tracked.changes);
                read(in, tracked.touched);
                final int mergeCount = in.readInt();
                for (int j = 0; j < mergeCount; j++) {
                    final String client = in.readUTF();
                    tracked.merges.put(new MergeKey(in.readLong(), client), new Change(in.readLong(), in.readInt(), in.readInt()));
                }
                worlds.put(name, tracked);
            }
        } catch (IOException e) {
            logger.log(Level.WARNING, "Could not read which parts of the worlds have changed", e);
        }
    }

    /**
     * Read what was stored by versions 1.3 of the plugin, in which there was one client per region.
     */
    private static void readVersion1(DataInputStream in, TrackedWorld tracked) throws IOException {
        for (int i = 0; i < 3; i++) {
            final int count = in.readInt();
            for (int j = 0; j < count; j++) {
                final long key = in.readLong(), time = in.readLong();
                final int columns = in.readInt();
                final String client = in.readUTF();
                if (i == 0) {
                    tracked.replaced = time;
                    tracked.replacedBy = client;
                } else if (i == 1) {
                    tracked.changes.put(key, new Change(time, columns, 0));
                } else {
                    tracked.merges.put(new MergeKey(key, client), new Change(time, columns, 0xffff));
                }
            }
        }
    }

    private static void write(DataOutputStream out, Map<Long, Change> changes) throws IOException {
        out.writeInt(changes.size());
        for (Map.Entry<Long, Change> entry: changes.entrySet()) {
            write(out, entry.getKey(), entry.getValue());
        }
    }

    private static void write(DataOutputStream out, long key, Change change) throws IOException {
        out.writeLong(key);
        out.writeLong(change.time);
        out.writeInt(change.count);
        out.writeInt(change.tiles);
    }

    private static void read(DataInputStream in, Map<Long, Change> changes) throws IOException {
        final int count = in.readInt();
        for (int i = 0; i < count; i++) {
            changes.put(in.readLong(), new Change(in.readLong(), in.readInt(), in.readInt()));
        }
    }

    private final Path file;
    private final Logger logger;
    final Map<String, TrackedWorld> worlds = new ConcurrentHashMap<>();
    volatile boolean changed;

    private static final int VERSION = 2, MAX_LISTED = 512;

    static final class TrackedWorld {
        /** By chunk, what has been changed on the server. */
        final Map<Long, Change> changes = new ConcurrentHashMap<>();
        /** By chunk, when a player changed something, also if that was under the ground. */
        final Map<Long, Change> touched = new ConcurrentHashMap<>();
        /** By region, because there may be very many, what has been changed by WorldPainter. */
        final Map<MergeKey, Change> merges = new ConcurrentHashMap<>();
        /** When it was replaced the last time, or zero, and by which copy. */
        volatile long replaced;
        volatile String replacedBy = "";
    }

    /**
     * @param client The copy of the world from which the changes came.
     */
    record MergeKey(long region, String client) {
    }

    /**
     * @param time  When something was changed the last time.
     * @param count The number of columns of which the surface was changed.
     * @param tiles For a region, the tiles of 8x8 chunks in which something was changed, as bits.
     */
    record Change(long time, int count, int tiles) {
        Change add(Change next) {
            return new Change(next.time, Math.min(count + next.count, 256), 0);
        }
    }
}
