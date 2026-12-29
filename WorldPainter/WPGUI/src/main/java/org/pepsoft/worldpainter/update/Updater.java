package org.pepsoft.worldpainter.update;

import org.pepsoft.util.DesktopUtils;
import org.pepsoft.util.ProgressReceiver;
import org.pepsoft.util.ProgressReceiver.OperationCancelled;
import org.pepsoft.util.swing.ProgressDialog;
import org.pepsoft.util.swing.ProgressTask;
import org.pepsoft.worldpainter.Configuration;
import org.pepsoft.worldpainter.Version;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import javax.swing.event.HyperlinkEvent;
import javax.swing.text.html.HTMLDocument;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.StyleSheet;
import java.awt.*;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.function.BooleanSupplier;
import java.util.prefs.Preferences;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.pepsoft.util.swing.MessageUtils.*;

/**
 * Checks on GitHub whether there is a newer release of this version of WorldPainter, and installs it if the user wants to.
 */
public final class Updater {
    private Updater() {
        // Prevent instantiation
    }

    /**
     * Remove what is left of an earlier update, and check whether there is a new one, without bothering the user unless
     * there is.
     *
     * @param prepareExit Gives the user the opportunity to save their work. Returns {@code false} if they changed their
     *                    mind.
     */
    public static void start(Window parent, BooleanSupplier prepareExit) {
        final Configuration config = Configuration.getInstance();
        final boolean check = config.isCheckForUpdates() && (! config.isSafeMode()) && isEnabled();
        final Path installDir = config.isAutosaveInhibited() ? null : getInstallDir();
        final Thread thread = new Thread(() -> {
            if (check) {
                check(parent, prepareExit, false);
            }
            if (installDir != null) {
                cleanUp(installDir);
            }
        }, "Update Checker");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Check whether there is an update because the user asked for it.
     */
    public static void checkNow(Window parent, BooleanSupplier prepareExit) {
        new Thread(() -> check(parent, prepareExit, true), "Update Checker").start();
    }

    /** Whether checking for updates when WorldPainter starts is possible. */
    public static boolean isEnabled() {
        return (! "true".equals(System.getProperty("org.pepsoft.worldpainter.devMode"))) && (! "true".equals(System.getProperty("org.pepsoft.worldpainter.disableUpdateCheck")));
    }

    private static void check(Window parent, BooleanSupplier prepareExit, boolean manual) {
        try {
            final Release release = Release.getLatest();
            final boolean newer = (release != null) && Release.isNewer(release.version, Version.RELEASE);
            logger.info("Installed release: {}; latest release: {}", Version.RELEASE, (release != null) ? release.version : "none");
            if (newer && (manual || (! release.version.equals(getPreferences().get(SKIPPED_KEY, null))))) {
                SwingUtilities.invokeLater(() -> offer(parent, prepareExit, release));
            } else if (manual) {
                SwingUtilities.invokeLater(() -> showInfo(parent, "You have the latest version (" + Version.RELEASE + ").", TITLE));
            }
        } catch (IOException | RuntimeException e) {
            logger.warn("Could not check for updates", e);
            if (manual) {
                SwingUtilities.invokeLater(() -> beepAndShowWarning(parent, "Could not check for updates. Are you connected to the internet?\n\n" + e, TITLE));
            }
        }
    }

    private static void offer(Window parent, BooleanSupplier prepareExit, Release release) {
        final Path installDir = getInstallDir();
        final boolean installable = (installDir != null) && release.isInstallable();
        final JPanel panel = new JPanel(new BorderLayout(0, 8));
        panel.add(new JLabel("<html>Version <b>" + release.version + "</b> of WorldPainter is available. You have version " + Version.RELEASE + ".<br>"
                + (installable
                        ? ("WorldPainter will close, install it and open again. You can save your world first.<br>The download is " + Math.max(release.size / 1000000, 1) + " MB.")
                        : "It can't be installed automatically here, but you can download it.") + "</html>"), BorderLayout.NORTH);
        if (! release.notes.isEmpty()) {
            final JScrollPane scrollPane = new JScrollPane(createNotesPane(release.notes));
            scrollPane.setPreferredSize(new JScrollPane(new JTextArea(12, 50)).getPreferredSize());
            panel.add(scrollPane, BorderLayout.CENTER);
        }
        final Object[] options = {installable ? "Update Now" : "Open Download Page", "Later", "Skip This Version"};
        switch (JOptionPane.showOptionDialog(parent, panel, TITLE, JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE, null, options, options[0])) {
            case 0:
                if (installable) {
                    update(parent, prepareExit, release, installDir);
                } else {
                    openPage(release);
                }
                break;
            case 2:
                getPreferences().put(SKIPPED_KEY, release.version);
                break;
            default:
                // Ask again next time
                break;
        }
    }

    private static JEditorPane createNotesPane(String notes) {
        final JTextArea example = new JTextArea(); // The colours and font of the theme
        example.setEditable(false);
        final JEditorPane notesPane = new JEditorPane();
        final HTMLEditorKit editorKit = new HTMLEditorKit();
        // By default the style sheet is shared by the whole program
        final StyleSheet styleSheet = new StyleSheet();
        styleSheet.addStyleSheet(editorKit.getStyleSheet());
        styleSheet.addRule("p { margin-top: 0; margin-bottom: 8 }");
        styleSheet.addRule("ul, ol { margin-top: 0; margin-bottom: 8; margin-left: 20 }");
        styleSheet.addRule("li { margin-bottom: 4 }");
        styleSheet.addRule("code { font-family: monospaced; font-size: 100% }");
        styleSheet.addRule("a { color: #6cb4ff }");
        final HTMLDocument document = new HTMLDocument(styleSheet);
        notesPane.setEditorKit(editorKit);
        notesPane.setDocument(document);
        notesPane.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true);
        notesPane.setFont(example.getFont());
        notesPane.setForeground(example.getForeground());
        notesPane.setBackground(example.getBackground());
        notesPane.setMargin(example.getMargin());
        notesPane.setEditable(false);
        notesPane.setText(ReleaseNotes.toHtml(notes));
        notesPane.setCaretPosition(0);
        notesPane.addHyperlinkListener(event -> {
            if ((event.getEventType() == HyperlinkEvent.EventType.ACTIVATED) && (event.getURL() != null)) {
                DesktopUtils.open(event.getURL());
            }
        });
        return notesPane;
    }

    private static void update(Window parent, BooleanSupplier prepareExit, Release release, Path installDir) {
        if (Configuration.getInstance().isAutosaveInhibited()) {
            beepAndShowWarning(parent, "WorldPainter is open more than once. Close the other windows first, and restart this one.", TITLE);
            return;
        }
        final Object result = ProgressDialog.executeTask(parent, new ProgressTask<Object>() {
            @Override
            public String getName() {
                return "Downloading version " + release.version;
            }

            @Override
            public Object execute(ProgressReceiver progressReceiver) throws OperationCancelled {
                try {
                    return prepare(release, installDir, progressReceiver);
                } catch (IOException | RuntimeException e) {
                    logger.error("Could not download update", e);
                    return e;
                }
            }
        });
        if (result instanceof Path) {
            if (! prepareExit.getAsBoolean()) {
                showInfo(parent, "The update has not been installed.", TITLE);
                return;
            }
            try {
                startInstaller(installDir, (Path) result);
            } catch (IOException e) {
                logger.error("Could not start installing update", e);
                failed(parent, release, e);
                return;
            }
            System.exit(0);
        } else if (result instanceof Exception) {
            failed(parent, release, (Exception) result);
        } // Otherwise the user has cancelled it
    }

    private static void failed(Window parent, Release release, Exception e) {
        final Object[] options = {"Open Download Page", "Close"};
        if (JOptionPane.showOptionDialog(parent, "The update could not be installed. Nothing has changed.\n\n" + e, TITLE, JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[0]) == 0) {
            openPage(release);
        }
    }

    /**
     * Download, check and extract a release.
     *
     * @return The directory with the new files.
     */
    static Path prepare(Release release, Path installDir, ProgressReceiver progressReceiver) throws IOException, OperationCancelled {
        final Path workDir = installDir.resolve(WORK_DIR_NAME);
        synchronized (Updater.class) {
            preparing = true; // Make sure cleanUp() doesn't delete the new files
            UpdateInstaller.delete(workDir);
        }
        boolean success = false;
        try {
            Files.createDirectory(workDir);
            // The zip file, the extracted files, and a copy of those
            if (Files.getFileStore(workDir).getUsableSpace() < release.size * 8) {
                throw new IOException("There is not enough free disk space; " + (release.size * 8 / 1000000) + " MB is needed");
            }
            final Path zipFile = workDir.resolve(Release.PACKAGE_NAME);
            download(release, zipFile, progressReceiver);
            progressReceiver.setMessage("Extracting");
            final Path newDir = extract(zipFile, workDir.resolve("new"), progressReceiver);
            Files.delete(zipFile);
            success = true;
            return newDir;
        } finally {
            if (! success) {
                try {
                    UpdateInstaller.delete(workDir);
                } catch (IOException e) {
                    logger.warn("Could not delete {}", workDir, e);
                }
            }
        }
    }

    private static void download(Release release, Path zipFile, ProgressReceiver progressReceiver) throws IOException, OperationCancelled {
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException(e);
        }
        final HttpURLConnection connection = Release.connect(release.downloadUrl);
        long total = 0;
        try (InputStream in = connection.getInputStream(); OutputStream out = Files.newOutputStream(zipFile)) {
            final byte[] buffer = new byte[65536];
            int count;
            while ((count = in.read(buffer)) != -1) {
                total += count;
                if (total > release.size) {
                    break;
                }
                out.write(buffer, 0, count);
                digest.update(buffer, 0, count);
                progressReceiver.setProgress(0.9f * total / release.size);
            }
        } finally {
            connection.disconnect();
        }
        final StringBuilder sha256 = new StringBuilder();
        for (byte b: digest.digest()) {
            sha256.append(String.format("%02x", b));
        }
        if ((total != release.size) || (! sha256.toString().equals(release.sha256))) {
            throw new IOException("The download is damaged or incomplete");
        }
    }

    private static Path extract(Path zipFile, Path dir, ProgressReceiver progressReceiver) throws IOException, OperationCancelled {
        try (ZipFile zip = new ZipFile(zipFile.toFile())) {
            int done = 0;
            for (ZipEntry entry: Collections.list(zip.entries())) {
                final Path file = dir.resolve(entry.getName()).normalize();
                if (! file.startsWith(dir)) {
                    throw new IOException("Invalid file name in download: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(file);
                } else {
                    Files.createDirectories(file.getParent());
                    try (InputStream in = zip.getInputStream(entry)) {
                        Files.copy(in, file);
                    }
                }
                progressReceiver.setProgress(0.9f + 0.1f * ++done / zip.size());
            }
        }
        final Path newDir = dir.resolve("WorldPainter");
        if (! isInstallation(newDir)) {
            throw new IOException("There are files missing from the download");
        }
        return newDir;
    }

    private static void startInstaller(Path installDir, Path newDir) throws IOException {
        final Path workDir = installDir.resolve(WORK_DIR_NAME);
        // Run the installer of the new version, with the Java runtime of the new version
        new ProcessBuilder(newDir.resolve(JAVA).toString(),
                "-cp", newDir.resolve("lib") + java.io.File.separator + "*",
                UpdateInstaller.class.getName(),
                installDir.toString(), newDir.toString(), workDir.toString(), Long.toString(ProcessHandle.current().pid()))
                .directory(installDir.toFile())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
    }

    /** Remove the temporary files of an earlier update. The installer may still be busy exiting. */
    private static void cleanUp(Path installDir) {
        final Path workDir = installDir.resolve(WORK_DIR_NAME);
        for (int attempt = 0; (attempt < 10) && Files.isDirectory(workDir); attempt++) {
            try {
                Thread.sleep(3000);
                synchronized (Updater.class) {
                    if (preparing) {
                        return;
                    }
                    UpdateInstaller.delete(workDir);
                }
                logger.info("Temporary files of update removed");
            } catch (IOException e) {
                logger.debug("Could not delete {} yet", workDir, e);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /**
     * Get the directory in which WorldPainter is installed, or {@code null} if it wasn't installed from the package for
     * Windows.
     */
    private static Path getInstallDir() {
        try {
            final Path libDir = Paths.get(Updater.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent();
            final Path dir = libDir.getParent();
            return ((dir != null) && libDir.endsWith("lib") && isInstallation(dir)) ? dir : null;
        } catch (URISyntaxException | RuntimeException e) {
            logger.warn("Could not determine where WorldPainter is installed", e);
            return null;
        }
    }

    private static boolean isInstallation(Path dir) {
        return Files.isRegularFile(dir.resolve(UpdateInstaller.PROGRAM_NAME)) && Files.isRegularFile(dir.resolve(JAVA)) && Files.isDirectory(dir.resolve("lib"));
    }

    private static void openPage(Release release) {
        try {
            DesktopUtils.open(new URL(release.page));
        } catch (MalformedURLException e) {
            throw new RuntimeException(e);
        }
    }

    private static Preferences getPreferences() {
        return Preferences.userNodeForPackage(Updater.class);
    }

    private static boolean preparing;

    private static final String TITLE = "Update WorldPainter", SKIPPED_KEY = "skippedRelease", WORK_DIR_NAME = "worldpainter-update", JAVA = "jre/bin/javaw.exe";
    private static final Logger logger = LoggerFactory.getLogger(Updater.class);
}
