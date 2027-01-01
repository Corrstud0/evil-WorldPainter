package org.pepsoft.worldpainter.syncplugin;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;

/**
 * Reads a file with changes to a world from WorldPainter. After what is in {@link #open()} it contains {@link #chunkCount}
 * times a chunk that changes, and if there is something in {@link #builds}, a number and that many times what comes from a
 * chunk.
 *
 * <p>This does not depend on the kind of server.
 */
class ChangesFile {
    ChangesFile(Path file) {
        this.file = file;
    }

    /**
     * Open the file and read everything before the first chunk.
     */
    DataInputStream open() throws IOException {
        final DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(file), 65536), 65536));
        try {
            final int magic = in.readInt();
            if ((magic != MAGIC) && (magic != MAGIC_BUILDS) && (magic != MAGIC_TURNED)) {
                throw new IOException("Not a file with changes");
            }
            minHeight = in.readInt();
            maxHeight = in.readInt();
            blockNames = readNames(in);
            biomeNames = readNames(in);
            if (magic != MAGIC) {
                readBuilds(in, magic == MAGIC_TURNED);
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
    private void readBuilds(DataInputStream in, boolean turned) throws IOException {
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
                offsets[j] = new int[] {in.readInt(), in.readInt(), in.readInt(), turned ? (in.readInt() & 3) : 0};
                if ((Math.abs((long) offsets[j][0]) > 60_000_000) || (Math.abs((long) offsets[j][1]) > 8192) || (Math.abs((long) offsets[j][2]) > 60_000_000)) {
                    throw new IOException("Invalid distance");
                }
            }
            builds[i] = new Build(removed, offsets);
        }
    }

    static int readCount(DataInputStream in, int max) throws IOException {
        final int count = in.readInt();
        if ((count < 0) || (count > max)) {
            throw new IOException("Invalid count");
        }
        return count;
    }

    private static boolean isValid(int chunkX, int chunkZ) {
        return (Math.abs((long) chunkX) <= 1875000) && (Math.abs((long) chunkZ) <= 1875000);
    }

    private static String[] readNames(DataInputStream in) throws IOException {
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

    /**
     * Read the next chunk.
     *
     * @param changes Where to put it.
     */
    <T extends ChunkChanges> T read(DataInputStream in, T changes) throws IOException {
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
     *
     * @param changes Where to put it.
     */
    <T extends ChunkChanges> T readSource(DataInputStream in, T changes) throws IOException {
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

    private void readBlocks(DataInputStream in, ChunkChanges changes) throws IOException {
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

    private static int readNumber(DataInputStream in) throws IOException {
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

    private final Path file;
    int minHeight, maxHeight, chunkCount;
    String[] blockNames, biomeNames;
    /** The coordinates of the blocks of which the contents have to be copied. */
    int[][] captures;
    /** What has to be moved, copied or deleted, or {@code null} if there is nothing. */
    Build[] builds;

    static final int MAX_SOURCES = 1_000_000;
    private static final int MAGIC = 0x57504d31, MAGIC_BUILDS = 0x57504d32, MAGIC_TURNED = 0x57504d33;
    private static final int MAX_BUILDS = 100_000, MAX_CAPTURES = 1_000_000;

    /**
     * The changes to one chunk. A position is the level above the bottom times 256, plus z times 16, plus x.
     */
    static class ChunkChanges {
        int x, z;
        /** Whether the chunk did not exist. */
        boolean isNew;
        int[] positions, oldBlocks, newBlocks;
        /** The old and new positions of blocks with contents. */
        int[][] moves;
        /** Per four by four columns, or {@code null} if they don't change. */
        short[] biomes;
        /** Per column how far entities have to be moved up, and the original height of the ground. {@code null} if there is nothing to move. */
        short[] shifts, ground;
        /** The numbers of blocks of which the contents have to be copied, and the positions where they go. */
        int[][] copies;
        /** The numbers of what has been moved or copied to here. */
        int[] placedBuilds;
        /** The number of what is moved, copied or deleted from here. */
        int build;
        /** Per column the lowest and highest level that belong to {@link #build}, or -1. */
        short[] bottom, top;
    }

    /**
     * Something that is moved, copied or deleted.
     *
     * @param removed Whether it does not stay in its original location.
     * @param offsets How far away its new locations are, and how many quarter turns it has been turned around the column at
     *                0,0 before that.
     */
    record Build(boolean removed, int[][] offsets) {}
}
