package org.pepsoft.worldpainter.syncplugin;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

import static java.nio.file.StandardOpenOption.READ;

/**
 * Reads chunks, or what is in them, from the files of a world while the server is using them.
 */
final class ChunkFiles {
    /**
     * @param folder The folder with the region files.
     */
    ChunkFiles(Path folder) {
        this.folder = folder;
    }

    /**
     * @return The contents, or {@code null} if there is no such chunk.
     */
    Map<String, Object> read(int x, int z) throws IOException {
        final Path file = folder.resolve("r." + (x >> 5) + "." + (z >> 5) + ".mca");
        if ((! Files.exists(file)) || (Files.size(file) == 0)) {
            // The server creates empty files, too
            return null;
        }
        IOException problem = null;
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            try (FileChannel channel = FileChannel.open(file, READ)) {
                final long offset = ((x & 31) | ((z & 31) << 5)) * 4L;
                final int location = readInt(channel, offset);
                if (location == 0) {
                    return null;
                }
                final byte[] contents = readFully(channel, (location >>> 8) * 4096L, 5);
                final int size = ByteBuffer.wrap(contents).getInt() - 1, type = contents[4];
                if ((size < 0) || (size > (location & 0xff) * 4096 - 5 + ((location & 0xff) == 255 ? MAX_SIZE : 0))) {
                    throw new IOException("Invalid size " + size);
                }
                final byte[] compressed = ((type & 0x80) != 0) ? Files.readAllBytes(folder.resolve("c." + x + "." + z + ".mcc")) : readFully(channel, (location >>> 8) * 4096L + 5, size);
                if (readInt(channel, offset) != location) {
                    throw new IOException("It has just been saved again");
                }
                return Nbt.read(new BufferedInputStream(decompress(compressed, type & 0x7f), 65536));
            } catch (IOException | RuntimeException e) {
                // The server may be writing it at this moment
                problem = (e instanceof IOException exception) ? exception : new IOException(e);
                try {
                    Thread.sleep(100L << attempt);
                } catch (InterruptedException e2) {
                    throw new InterruptedIOException();
                }
            }
        }
        throw new IOException("Could not read chunk " + x + "," + z + " from " + file, problem);
    }

    private static InputStream decompress(byte[] contents, int type) throws IOException {
        final InputStream in = new ByteArrayInputStream(contents);
        return switch (type) {
            case 1 -> new GZIPInputStream(in);
            case 2 -> new InflaterInputStream(in);
            case 3 -> in;
            default -> throw new IOException("Unsupported compression " + type + "; set region-file-compression to deflate in server.properties");
        };
    }

    private static int readInt(FileChannel channel, long position) throws IOException {
        return ByteBuffer.wrap(readFully(channel, position, 4)).getInt();
    }

    private static byte[] readFully(FileChannel channel, long position, int size) throws IOException {
        final ByteBuffer buffer = ByteBuffer.allocate(size);
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, position + buffer.position()) == -1) {
                throw new EOFException();
            }
        }
        return buffer.array();
    }

    private final Path folder;

    private static final int MAX_ATTEMPTS = 5, MAX_SIZE = 1 << 28;
}
