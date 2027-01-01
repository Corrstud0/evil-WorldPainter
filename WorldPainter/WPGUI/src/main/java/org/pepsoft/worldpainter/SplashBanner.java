package org.pepsoft.worldpainter;

import org.pepsoft.util.DesktopUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.swing.*;
import javax.swing.Timer;
import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.*;
import java.util.List;
import java.util.prefs.Preferences;

import static org.pepsoft.util.GUIUtils.getUIScale;

/**
 * The picture at the top of the main menu, of which the bottom fades into the background. It is another one every time the
 * menu is opened, and changes to the next one while it is open. Users can add their own by putting them in a folder.
 */
final class SplashBanner extends JComponent {
    SplashBanner(Color background, int margin) {
        this.background = background;
        this.margin = margin;
        setPreferredSize(new java.awt.Dimension(0, scale(230)));
        setFont(UIManager.getFont("Label.font"));
        final JPopupMenu menu = new JPopupMenu();
        final JMenuItem nextItem = new JMenuItem("Next picture"), folderItem = new JMenuItem("Add your own pictures...");
        nextItem.addActionListener(e -> showNext());
        folderItem.setToolTipText("Opens a folder. Pictures (jpg, png, gif or bmp) that you put in it are shown here too");
        folderItem.addActionListener(e -> openFolder());
        menu.add(nextItem);
        menu.add(folderItem);
        setComponentPopupMenu(menu);
        changeTimer.setRepeats(false);
        forgetTimer.setRepeats(false);
    }

    @Override
    public void addNotify() {
        super.addNotify();
        forgetTimer.stop();
        if (current != null) {
            // The window only went to or from full screen
            changeTimer.start();
        } else {
            showNext();
        }
    }

    @Override
    public void removeNotify() {
        // Forget what is still being loaded, and don't keep the pictures in memory for long
        loading++;
        changeTimer.stop();
        fadeTimer.stop();
        previous = null;
        forgetTimer.start();
        super.removeNotify();
    }

    private void showNext() {
        changeTimer.stop();
        final int id = ++loading;
        final Thread thread = new Thread(() -> {
            final Picture picture = loadNext();
            SwingUtilities.invokeLater(() -> {
                if (id != loading) {
                    return;
                }
                if (picture != null) {
                    previous = current;
                    current = picture;
                    PREFERENCES.put(PREF_LAST_PICTURE, picture.name);
                    if (previous != null) {
                        fadeStart = System.nanoTime();
                        fadeTimer.start();
                    }
                    repaint();
                }
                changeTimer.start();
            });
        }, "Splash Picture Loader");
        thread.setDaemon(true);
        thread.start();
    }

    private void change() {
        final Window window = SwingUtilities.getWindowAncestor(this);
        if (isShowing() && ((! (window instanceof Frame)) || ((((Frame) window).getExtendedState() & Frame.ICONIFIED) == 0))) {
            showNext();
        } else {
            changeTimer.start();
        }
    }

    private void fade() {
        if (System.nanoTime() - fadeStart >= FADE_TIME) {
            fadeTimer.stop();
            previous = null;
        }
        repaint();
    }

    /**
     * Load the picture after the one that was shown last.
     *
     * @return {@code null} if there is no other one.
     */
    private Picture loadNext() {
        final List<String> names = new ArrayList<>(INCLUDED.keySet());
        final File[] files = getFolder().listFiles(file -> file.isFile() && file.getName().toLowerCase(Locale.ROOT).matches(".*\\.(jpe?g|png|gif|bmp)"));
        if (files != null) {
            Arrays.sort(files);
            for (File file: files) {
                names.add(file.getPath());
            }
        }
        final int last = names.indexOf(PREFERENCES.get(PREF_LAST_PICTURE, ""));
        for (int i = 1; i <= names.size(); i++) {
            final String name = names.get((last + i) % names.size());
            final Picture shown = current;
            if (((shown != null) && name.equals(shown.name)) || broken.contains(name)) {
                continue;
            }
            try {
                final BufferedImage image = load(name);
                if (image != null) {
                    return new Picture(name, image, INCLUDED.getOrDefault(name, 0.5));
                }
                broken.add(name);
                logger.warn("Splash picture {} is not in a supported format", name);
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                broken.add(name);
                logger.warn("Could not load splash picture {}", name, e);
            }
        }
        return null;
    }

    private static BufferedImage load(String name) throws IOException {
        final byte[] data;
        if (INCLUDED.containsKey(name)) {
            try (InputStream in = SplashBanner.class.getResourceAsStream(name)) {
                data = in.readAllBytes();
            }
        } else {
            data = Files.readAllBytes(new File(name).toPath());
        }
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            final Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (! readers.hasNext()) {
                return null;
            }
            final ImageReader reader = readers.next();
            try {
                reader.setInput(in);
                final ImageReadParam param = reader.getDefaultReadParam();
                // Very large pictures would need a lot of memory
                final int step = Math.max(reader.getWidth(0) / MAX_WIDTH, 1);
                param.setSourceSubsampling(step, step, 0, 0);
                return reader.read(0, param);
            } finally {
                reader.dispose();
            }
        }
    }

    private void openFolder() {
        final File folder = getFolder();
        if ((! folder.isDirectory()) && (! folder.mkdirs())) {
            logger.warn("Could not create folder {}", folder);
        }
        DesktopUtils.open(folder);
    }

    private static File getFolder() {
        return new File(Configuration.getConfigDir(), "splash");
    }

    @Override
    protected void paintComponent(Graphics g) {
        final Graphics2D g2 = (Graphics2D) g.create();
        try {
            final int width = getWidth(), height = getHeight();
            g2.setColor(background);
            g2.fillRect(0, 0, width, height);
            if (previous != null) {
                previous.paint(g2, width, height);
                g2.setComposite(AlphaComposite.SrcOver.derive(Math.max(Math.min((float) (System.nanoTime() - fadeStart) / FADE_TIME, 1.0f), 0.0f)));
            }
            if (current != null) {
                current.paint(g2, width, height);
            }
            g2.setComposite(AlphaComposite.SrcOver);
            final int fade = scale(30);
            g2.setPaint(new GradientPaint(0, height - fade, new Color(background.getRGB() & 0xffffff, true), 0, height, background));
            g2.fillRect(0, height - fade, width, fade);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setFont(getFont().deriveFont(Font.BOLD));
            final FontMetrics metrics = g2.getFontMetrics();
            final int x = width - metrics.stringWidth(VERSION) - scale(margin), y = height - scale(12);
            g2.setColor(new Color(0xa0000000, true));
            g2.drawString(VERSION, x + 1, y + 1);
            g2.setColor(Color.WHITE);
            g2.drawString(VERSION, x, y);
        } finally {
            g2.dispose();
        }
    }

    private static int scale(int size) {
        return Math.round(size * getUIScale());
    }

    private final Color background;
    private final int margin;
    private final Timer changeTimer = new Timer(INTERVAL, e -> change()), fadeTimer = new Timer(33, e -> fade()), forgetTimer = new Timer(1000, e -> current = null);
    private volatile Picture current;
    private Picture previous;
    /** So that they are not tried, and reported, over and over again. */
    private final Set<String> broken = Collections.synchronizedSet(new HashSet<>());
    private int loading;
    private long fadeStart;

    /** In milliseconds. */
    private static final int INTERVAL = 20000;
    /** In nanoseconds. */
    private static final long FADE_TIME = 1_500_000_000L;
    private static final int MAX_WIDTH = 2560;
    /** The pictures that come with the program, and which part of each to show, from 0.0 for the top to 1.0 for the bottom. */
    private static final Map<String, Double> INCLUDED = new LinkedHashMap<>();
    static {
        INCLUDED.put("main_menu.jpg", 0.5);
        INCLUDED.put("main_menu_2.jpg", 0.47);
    }
    private static final String VERSION = "evil WorldPainter " + Version.RELEASE, PREF_LAST_PICTURE = "startScreenLastPicture";
    private static final Preferences PREFERENCES = Preferences.userNodeForPackage(App.class);
    private static final Logger logger = LoggerFactory.getLogger(SplashBanner.class);

    private static final class Picture {
        Picture(String name, BufferedImage image, double position) {
            this.name = name;
            this.image = image;
            this.position = position;
        }

        /** Fill the whole area, and leave out what doesn't fit at the top and bottom, or at the sides. */
        void paint(Graphics2D g2, int width, int height) {
            final AffineTransform transform = g2.getTransform();
            final int pixelWidth = (int) Math.ceil(width * transform.getScaleX()), pixelHeight = (int) Math.ceil(height * transform.getScaleY());
            if ((pixelWidth < 1) || (pixelHeight < 1)) {
                return;
            }
            if ((scaled == null) || (scaled.getWidth() != pixelWidth) || (scaled.getHeight() != pixelHeight)) {
                final double scale = Math.max((double) pixelWidth / image.getWidth(), (double) pixelHeight / image.getHeight());
                final int imageWidth = (int) Math.ceil(image.getWidth() * scale), imageHeight = (int) Math.ceil(image.getHeight() * scale);
                scaled = new BufferedImage(pixelWidth, pixelHeight, BufferedImage.TYPE_INT_ARGB_PRE);
                final Graphics2D imageG2 = scaled.createGraphics();
                try {
                    imageG2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    imageG2.drawImage(image, (pixelWidth - imageWidth) / 2, (int) Math.round((pixelHeight - imageHeight) * position), imageWidth, imageHeight, null);
                } finally {
                    imageG2.dispose();
                }
            }
            g2.drawImage(scaled, 0, 0, width, height, null);
        }

        final String name;
        private final BufferedImage image;
        private final double position;
        private BufferedImage scaled;
    }
}
