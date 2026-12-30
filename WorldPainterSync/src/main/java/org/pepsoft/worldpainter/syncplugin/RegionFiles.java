package org.pepsoft.worldpainter.syncplugin;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.nio.file.StandardOpenOption.*;

/**
 * Takes the files in which Minecraft stores maps apart, without looking at the contents of the chunks.
 */
final class RegionFiles {
    private RegionFiles() {
        // Prevent instantiation
    }

    /**
     * Create a region file from the chunks of others.
     *
     * @param sources The files from which to take the chunks. Those which don't exist are treated as if they are empty.
     * @param chooser Determines for each chunk from which file it should come.
     * @param target  The file to create. It will not be created if there are no chunks.
     * @return Whether there were any chunks.
     */
    static boolean combine(List<Path> sources, SourceChooser chooser, Path target) throws IOException {
        final List<FileChannel> channels = new ArrayList<>();
        final List<ByteBuffer> headers = new ArrayList<>();
        boolean empty = true;
        try {
            for (Path source: sources) {
                final FileChannel channel = Files.exists(source) ? FileChannel.open(source, READ) : null;
                channels.add(channel);
                final ByteBuffer header = ByteBuffer.allocate(HEADER_SECTORS * SECTOR);
                if (channel != null) {
                    readFully(channel, header, 0);
                }
                headers.add(header);
            }
            final ByteBuffer newHeader = ByteBuffer.allocate(HEADER_SECTORS * SECTOR);
            try (FileChannel out = FileChannel.open(target, CREATE, WRITE, TRUNCATE_EXISTING)) {
                long position = HEADER_SECTORS;
                for (int index = 0; index < 1024; index++) {
                    final int source = chooser.choose(index & 31, index >> 5);
                    if (source < 0) {
                        continue;
                    }
                    final int location = headers.get(source).getInt(index * 4), sectorCount = location & 0xff;
                    final long offset = location >>> 8;
                    if ((offset < HEADER_SECTORS) || (sectorCount == 0)) {
                        continue;
                    }
                    // The last chunk may not have been padded to a whole number of sectors
                    final long available = Math.min(channels.get(source).size() - offset * SECTOR, (long) sectorCount * SECTOR);
                    if (available <= 0) {
                        continue;
                    }
                    copy(channels.get(source), offset * SECTOR, available, out, position * SECTOR);
                    newHeader.putInt(index * 4, (int) (position << 8) | sectorCount);
                    newHeader.putInt(SECTOR + index * 4, headers.get(source).getInt(SECTOR + index * 4));
                    position += sectorCount;
                    empty = false;
                }
                // Make sure that the last chunk is complete
                if (out.size() < position * SECTOR) {
                    out.write(ByteBuffer.allocate(1), position * SECTOR - 1);
                }
                out.write(newHeader, 0);
            }
        } finally {
            for (FileChannel channel: channels) {
                if (channel != null) {
                    channel.close();
                }
            }
        }
        if (empty) {
            Files.delete(target);
        }
        return ! empty;
    }

    /**
     * Get which chunks are present in a region file.
     *
     * @return For each chunk, in the order {@code x + z * 32}, whether it is present.
     */
    static boolean[] getChunks(Path file) throws IOException {
        final boolean[] present = new boolean[1024];
        if (Files.exists(file)) {
            final ByteBuffer header = ByteBuffer.allocate(SECTOR);
            try (FileChannel channel = FileChannel.open(file, READ)) {
                readFully(channel, header, 0);
            }
            for (int i = 0; i < 1024; i++) {
                present[i] = header.getInt(i * 4) != 0;
            }
        }
        return present;
    }

    /**
     * Get the first part of a region file, which contains where each chunk is, followed by when it was saved.
     *
     * @return The header, or {@code null} if the file does not exist or is empty.
     */
    static byte[] getHeader(Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(file, READ)) {
            if (channel.size() < HEADER_SIZE) {
                return null;
            }
            final ByteBuffer header = ByteBuffer.allocate(HEADER_SIZE);
            readFully(channel, header, 0);
            return header.array();
        } catch (NoSuchFileException e) {
            return null;
        }
    }

    /**
     * Get the coordinates in the name of a file: those of a region for {@code r.x.z.mca}, or those of a chunk, which is too
     * large for the region file, for {@code c.x.z.mcc}.
     */
    static int[] getCoordinates(String name) {
        final Matcher matcher = NAME.matcher(name);
        if (! matcher.matches()) {
            throw new IllegalArgumentException(name);
        }
        return new int[] {Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2))};
    }

    private static void copy(FileChannel in, long offset, long length, FileChannel out, long position) throws IOException {
        out.position(position);
        long done = 0;
        while (done < length) {
            final long count = in.transferTo(offset + done, length - done, out);
            if (count <= 0) {
                throw new IOException("Unexpected end of region file");
            }
            done += count;
        }
    }

    private static void readFully(FileChannel channel, ByteBuffer buffer, long position) throws IOException {
        while (buffer.hasRemaining()) {
            // An empty region file has no header at all
            final int count = channel.read(buffer, position + buffer.position());
            if (count == -1) {
                break;
            }
        }
        buffer.clear();
    }

    private static final int SECTOR = 4096, HEADER_SECTORS = 2;
    static final int HEADER_SIZE = HEADER_SECTORS * SECTOR;
    private static final Pattern NAME = Pattern.compile("[rc]\\.(-?\\d+)\\.(-?\\d+)\\.mc[ac]");

    @FunctionalInterface
    interface SourceChooser {
        /**
         * @return The index of the file from which to take a chunk, or -1 to leave it out.
         */
        int choose(int x, int z);
    }
}
