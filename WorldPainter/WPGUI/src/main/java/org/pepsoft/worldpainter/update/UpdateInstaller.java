package org.pepsoft.worldpainter.update;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Replaces the files of WorldPainter with those of a newer version, and then starts it again. This is a separate program,
 * which runs from the newly downloaded files, because Windows does not allow the files of a running program to be replaced.
 *
 * <p>It must not use anything outside this class except Java itself, and must be able to update every earlier version.
 */
public final class UpdateInstaller {
    private UpdateInstaller() {
        // Prevent instantiation
    }

    /**
     * @param args The directory in which WorldPainter is installed, the directory with the new files, a directory for
     *             temporary files on the same disk, and the process ID of the WorldPainter that is exiting.
     */
    public static void main(String[] args) throws Exception {
        final Path installDir = Paths.get(args[0]), newDir = Paths.get(args[1]), workDir = Paths.get(args[2]);
        final long pid = Long.parseLong(args[3]);
        try (PrintStream log = new PrintStream(Files.newOutputStream(installDir.resolve(LOG_NAME)), true, "UTF-8")) {
            log.println(LocalDateTime.now() + " Updating " + installDir);
            final JFrame window = showWindow();
            final ProcessHandle worldPainter = ProcessHandle.of(pid).orElse(null);
            String problem = null;
            try {
                if (worldPainter != null) {
                    worldPainter.onExit().get(EXIT_TIMEOUT, TimeUnit.SECONDS);
                }
                install(installDir, newDir, workDir, RETRY_TIME, log);
                log.println(LocalDateTime.now() + " Done");
            } catch (Exception e) {
                e.printStackTrace(log);
                problem = e.toString();
            }
            if (window != null) {
                window.dispose();
            }
            if (problem != null) {
                show("The update could not be installed, so you still have the previous version.\n"
                        + "Close all WorldPainter windows and try again, or download the new version yourself:\n"
                        + RELEASES_PAGE + "\n\n" + problem);
            }
            if ((worldPainter != null) && worldPainter.isAlive()) {
                // It didn't exit, so there is no need to start it again
                System.exit(1);
            }
            try {
                new ProcessBuilder(installDir.resolve(PROGRAM_NAME).toString())
                        .directory(installDir.toFile())
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD)
                        .start();
            } catch (IOException e) {
                e.printStackTrace(log);
                show("WorldPainter could not be started again. Please start it yourself.\n\n" + e);
            }
        }
        System.exit(0);
    }

    /**
     * Replace all files and directories in {@code installDir} which also exist in {@code newDir}. Anything else in it is
     * left alone. If that fails everything is put back.
     */
    static void install(Path installDir, Path newDir, Path workDir, long retryTime, PrintStream log) throws IOException, InterruptedException {
        final Path readyDir = workDir.resolve("ready"), oldDir = workDir.resolve("old");
        delete(readyDir);
        if (Files.exists(oldDir)) {
            // Left behind by an earlier update, so there is a complete version in place
            delete(oldDir);
        }
        // First make copies next to the current files, so that only renaming is left, which either happens or doesn't.
        // The new files themselves can't be moved, because this program is running from them
        copy(newDir, readyDir);
        Files.createDirectories(oldDir);
        final List<Path> names = new ArrayList<>();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(readyDir)) {
            files.forEach(file -> names.add(file.getFileName()));
        }
        final List<Path> removed = new ArrayList<>(), placed = new ArrayList<>();
        try {
            for (Path name: names) {
                if (Files.exists(installDir.resolve(name), LinkOption.NOFOLLOW_LINKS)) {
                    move(installDir.resolve(name), oldDir.resolve(name), retryTime);
                    removed.add(name);
                }
                move(readyDir.resolve(name), installDir.resolve(name), retryTime);
                placed.add(name);
                log.println("Replaced " + name);
            }
        } catch (IOException | InterruptedException | RuntimeException e) {
            log.println("Failed; putting everything back");
            for (Path name: placed) {
                move(installDir.resolve(name), readyDir.resolve(name), retryTime);
            }
            for (Path name: removed) {
                move(oldDir.resolve(name), installDir.resolve(name), retryTime);
            }
            throw e;
        }
    }

    /**
     * Rename a file or directory, trying again for a while, because files may still be in use by a virus scanner or by
     * WorldPainter itself.
     */
    private static void move(Path from, Path to, long retryTime) throws IOException, InterruptedException {
        final long start = System.currentTimeMillis();
        while (true) {
            try {
                Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
                return;
            } catch (IOException e) {
                if (System.currentTimeMillis() - start > retryTime) {
                    throw e;
                }
                Thread.sleep(250);
            }
        }
    }

    private static void copy(Path from, Path to) throws IOException {
        Files.walkFileTree(from, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(to.resolve(from.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, to.resolve(from.relativize(file)), StandardCopyOption.COPY_ATTRIBUTES);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /** Delete a file or directory, if it exists. Does not follow links. */
    static void delete(Path path) throws IOException {
        if (! Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.walkFileTree(path, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException e) throws IOException {
                if (e != null) {
                    throw e;
                }
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static JFrame showWindow() throws Exception {
        if (GraphicsEnvironment.isHeadless()) {
            return null;
        }
        final JFrame[] window = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (ReflectiveOperationException | UnsupportedLookAndFeelException e) {
                // Not important
            }
            window[0] = new JFrame("WorldPainter");
            window[0].setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
            final JLabel label = new JLabel("Installing the update. WorldPainter will open again when it is done.");
            label.setBorder(BorderFactory.createEmptyBorder(24, 32, 24, 32));
            window[0].add(label);
            window[0].pack();
            window[0].setLocationRelativeTo(null);
            window[0].setVisible(true);
        });
        return window[0];
    }

    private static void show(String message) {
        if (! GraphicsEnvironment.isHeadless()) {
            JOptionPane.showMessageDialog(null, message, "WorldPainter", JOptionPane.ERROR_MESSAGE);
        }
    }

    static final String PROGRAM_NAME = "WorldPainter.exe", LOG_NAME = "update-log.txt";

    private static final String RELEASES_PAGE = "https://github.com/Corrstud0/evil-WorldPainter/releases";
    /** In seconds. */
    private static final int EXIT_TIMEOUT = 120;
    /** In milliseconds. */
    private static final long RETRY_TIME = 20000;
}
