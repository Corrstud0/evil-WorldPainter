package org.pepsoft.worldpainter.threedeeview;

import org.pepsoft.worldpainter.Configuration;
import org.pepsoft.worldpainter.sync.BlockDetails;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The skins of players and of heads. They are downloaded from the server on which Minecraft keeps them, once, and then remembered on
 * disk.
 */
final class Skins {
    private Skins() {
        // Prevent instantiation
    }

    /**
     * Get a skin. If it is not available yet it will be loaded in the background, after which the listeners are invoked.
     *
     * @param name See {@link BlockDetails#isSkin(String)}.
     * @return The skin, which is always 64 by 64 pixels, or {@code null} if it is not available (yet).
     */
    static BufferedImage get(String name) {
        if (! BlockDetails.isSkin(name)) {
            return null;
        }
        synchronized (skins) {
            final Skin skin = skins.get(name);
            if ((skin != null) && ((skin.image != null) || (System.nanoTime() - skin.requested < RETRY_INTERVAL))) {
                return skin.image;
            }
            skins.put(name, new Skin(null));
        }
        loader.execute(() -> {
            final BufferedImage image = load(name);
            if (image != null) {
                synchronized (skins) {
                    skins.put(name, new Skin(image));
                }
                final List<Runnable> currentListeners;
                synchronized (listeners) {
                    currentListeners = new ArrayList<>(listeners);
                }
                currentListeners.forEach(EventQueue::invokeLater);
            }
        });
        return null;
    }

    /**
     * @param listener Will be invoked on the event dispatch thread when a skin has been loaded. This does not keep it in memory, so
     *                 something else has to.
     */
    static void addListener(Runnable listener) {
        synchronized (listeners) {
            listeners.add(listener);
        }
    }

    private static BufferedImage load(String name) {
        final Path folder = Configuration.getConfigDir().toPath().resolve("skins"), file = folder.resolve(name + ".png");
        try {
            if (Files.isRegularFile(file)) {
                final BufferedImage image = read(Files.readAllBytes(file));
                if (image != null) {
                    // To know which ones are still used
                    Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis()));
                    return image;
                }
            }
        } catch (IOException e) {
            logger.warn("Could not read skin {}", file, e);
        }
        final byte[] data;
        final BufferedImage image;
        try {
            data = download(name);
            image = read(data);
        } catch (IOException e) {
            logger.warn("Could not download skin {} ({}: {})", name, e.getClass().getSimpleName(), e.getMessage());
            return null;
        }
        if (image == null) {
            logger.warn("Skin {} does not have the right size", name);
            return null;
        }
        try {
            Files.createDirectories(folder);
            final Path newFile = Files.createTempFile(folder, "new", ".tmp");
            Files.write(newFile, data);
            Files.move(newFile, file, StandardCopyOption.REPLACE_EXISTING);
            cleanUp(folder);
        } catch (IOException e) {
            logger.warn("Could not store skin {}", file, e);
        }
        return image;
    }

    private static byte[] download(String name) throws IOException {
        final HttpURLConnection connection = (HttpURLConnection) new URL(ADDRESS + name).openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(10000);
            connection.setRequestProperty("User-Agent", "evil-WorldPainter");
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("error " + connection.getResponseCode());
            }
            try (InputStream in = connection.getInputStream()) {
                final byte[] data = in.readNBytes(MAX_SIZE + 1);
                if (data.length > MAX_SIZE) {
                    throw new IOException("too large");
                }
                return data;
            }
        } finally {
            connection.disconnect();
        }
    }

    /** Don't keep the ones that have not been used for the longest time. */
    private static void cleanUp(Path folder) throws IOException {
        final List<Path> files;
        try (Stream<Path> stream = Files.list(folder)) {
            files = stream.filter(file -> file.toString().endsWith(".png")).collect(Collectors.toList());
        }
        if (files.size() > MAX_FILES) {
            files.sort(Comparator.comparingLong(file -> file.toFile().lastModified()));
            for (Path file: files.subList(0, files.size() - MAX_FILES * 3 / 4)) {
                Files.deleteIfExists(file);
            }
        }
    }

    /**
     * @return The skin in the current layout, or {@code null} if it is not a skin.
     */
    static BufferedImage read(byte[] data) throws IOException {
        final BufferedImage image = ImageIO.read(new ByteArrayInputStream(data));
        if ((image == null) || (image.getWidth() != 64) || ((image.getHeight() != 64) && (image.getHeight() != 32))) {
            return null;
        }
        final BufferedImage result = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < 64; x++) {
                result.setRGB(x, y, image.getRGB(x, y));
            }
        }
        if (image.getHeight() == 32) {
            // From before 2014, with the same arm and leg on both sides
            for (int[] part: OLD_PARTS) {
                for (int y = 0; y < part[5]; y++) {
                    for (int x = 0; x < part[4]; x++) {
                        result.setRGB(part[0] + part[2] + part[4] - 1 - x, part[1] + part[3] + y, result.getRGB(part[0] + x, part[1] + y));
                    }
                }
            }
            // The game ignores the hat if you can't see through any of it
            boolean transparent = false;
            for (int y = 0; y < 32; y++) {
                for (int x = 32; x < 64; x++) {
                    transparent |= (y < 16) && ((result.getRGB(x, y) >>> 24) < 128);
                }
            }
            for (int y = 0; (y < 16) && (! transparent); y++) {
                for (int x = 32; x < 64; x++) {
                    result.setRGB(x, y, 0);
                }
            }
        }
        // You can't see through the player
        for (int[] area: new int[][] {{0, 0, 32, 16}, {0, 16, 64, 32}, {16, 48, 48, 64}}) {
            for (int y = area[1]; y < area[3]; y++) {
                for (int x = area[0]; x < area[2]; x++) {
                    result.setRGB(x, y, result.getRGB(x, y) | 0xff000000);
                }
            }
        }
        return result;
    }

    private static final String ADDRESS = "https://textures.minecraft.net/texture/";
    private static final int MAX_SIZE = 256 << 10, MAX_FILES = 1000;
    /** In nanoseconds. */
    private static final long RETRY_INTERVAL = 300_000_000_000L;
    /** The location on an old skin of each side of the right leg and arm, how far to move it, and its size. */
    private static final int[][] OLD_PARTS = {
            {4, 16, 16, 32, 4, 4}, {8, 16, 16, 32, 4, 4}, {0, 20, 24, 32, 4, 12}, {4, 20, 16, 32, 4, 12}, {8, 20, 8, 32, 4, 12}, {12, 20, 16, 32, 4, 12},
            {44, 16, -8, 32, 4, 4}, {48, 16, -8, 32, 4, 4}, {40, 20, 0, 32, 4, 12}, {44, 20, -8, 32, 4, 12}, {48, 20, -16, 32, 4, 12}, {52, 20, -8, 32, 4, 12}};
    private static final Map<String, Skin> skins = new HashMap<>();
    private static final Set<Runnable> listeners = Collections.newSetFromMap(new WeakHashMap<>());
    private static final ExecutorService loader = Executors.newFixedThreadPool(2, task -> {
        final Thread thread = new Thread(task, "Skin Loader");
        thread.setDaemon(true);
        return thread;
    });
    private static final Logger logger = LoggerFactory.getLogger(Skins.class);

    private static final class Skin {
        Skin(BufferedImage image) {
            this.image = image;
        }

        /** {@code null} if it has not been loaded. */
        final BufferedImage image;
        final long requested = System.nanoTime();
    }
}
