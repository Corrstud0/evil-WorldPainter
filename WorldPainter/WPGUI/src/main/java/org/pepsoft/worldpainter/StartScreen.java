package org.pepsoft.worldpainter;

import org.pepsoft.util.IconUtils;
import org.pepsoft.worldpainter.sync.ServerStatus;
import org.pepsoft.worldpainter.sync.StatusDot;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.List;
import javax.swing.Timer;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.pepsoft.util.GUIUtils.getUIScale;

/**
 * The main menu: shows the worlds that were used recently, on this computer and on servers, and ways to get another one.
 * Takes the place of the editor in the main window.
 */
final class StartScreen extends JPanel {
    StartScreen(Listener listener) {
        super(new BorderLayout());
        this.listener = listener;
        setBackground(BACKGROUND);

        final JPanel menu = new JPanel();
        menu.setLayout(new BoxLayout(menu, BoxLayout.PAGE_AXIS));
        menu.setBackground(MENU_BACKGROUND);
        menu.setBorder(new EmptyBorder(scale(24), scale(20), scale(16), scale(20)));
        final JLabel title = new JLabel("WorldPainter", IconUtils.loadScaledIcon("org/pepsoft/worldpainter/icons/shovel-icon_32.png"), SwingConstants.LEADING);
        title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() * 1.6f));
        title.setIconTextGap(scale(10));
        addTo(menu, title, 24);
        addTo(menu, createMenuButton("New world...", "Create a new world, and choose its size and height", listener::newWorld), 6);
        addTo(menu, createMenuButton("Open world...", "Open a WorldPainter file from this computer", listener::openWorld), 6);
        addTo(menu, createMenuButton("Import Minecraft map...", "Load a Minecraft map from this computer", listener::importMap), 6);
        addTo(menu, createMenuButton("Pull from server...", "Get a world from a server with the WorldPainterSync plugin", listener::connect), 6);
        addTo(menu, buttonBack, 6);
        buttonBack.addActionListener(e -> listener.close());
        menu.add(Box.createVerticalGlue());
        checkBoxShow.setOpaque(false);
        checkBoxShow.addActionListener(e -> listener.setShowAtStart(checkBoxShow.isSelected()));
        addTo(menu, checkBoxShow, 0);
        menu.setPreferredSize(new java.awt.Dimension(scale(270), 0));
        add(menu, BorderLayout.LINE_START);

        content.setLayout(new BoxLayout(content, BoxLayout.PAGE_AXIS));
        content.setBackground(BACKGROUND);
        content.setBorder(new EmptyBorder(scale(12), scale(24), scale(24), scale(24)));
        final JPanel page = new ContentPanel();
        page.setLayout(new BorderLayout());
        page.setBackground(BACKGROUND);
        page.add(new Banner(), BorderLayout.NORTH);
        page.add(content, BorderLayout.CENTER);
        final JScrollPane scrollPane = new JScrollPane(page, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPane.setBorder(null);
        scrollPane.getViewport().setBackground(BACKGROUND);
        scrollPane.getVerticalScrollBar().setUnitIncrement(scale(24));
        add(scrollPane, BorderLayout.CENTER);

        getInputMap(WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "close");
        getActionMap().put("close", new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                if (buttonBack.isEnabled()) {
                    listener.close();
                }
            }
        });
    }

    /**
     * Show the current lists.
     *
     * @param canClose    Whether there is a world to go back to.
     * @param showAtStart Whether this is shown when the program starts.
     */
    void refresh(List<File> files, List<Map<String, String>> serverWorlds, boolean canClose, boolean showAtStart) {
        buttonBack.setEnabled(canClose);
        checkBoxShow.setSelected(showAtStart);
        content.removeAll();
        addTitle("Server worlds");
        final Map<List<String>, ServerPanel> previousServers = new HashMap<>(servers);
        servers.values().forEach(ServerPanel::stop);
        servers.clear();
        for (Map<String, String> serverWorld: serverWorlds) {
            final String area = serverWorld.get("area");
            final Card card = new Card(serverWorld.get("world"), null, ((area != null) ? "Part of the map, pulled " : "Pulled ") + getTime(Long.parseLong(serverWorld.get("time"))), WorldPreview.load(getKey(serverWorld)));
            card.world = serverWorld.get("world");
            card.addActionListener(e -> listener.pull(serverWorld));
            card.setComponentPopupMenu(createMenu(() -> listener.remove(serverWorld)));
            servers.computeIfAbsent(Arrays.asList(serverWorld.get("address"), serverWorld.get("key")), ServerPanel::new).cards.add(card);
        }
        if (servers.isEmpty()) {
            addEmptyText("Worlds that you pull from a server appear here. Use \"Pull from server\" to get one.");
        }
        servers.forEach((server, panel) -> {
            addTo(content, panel, 24);
            panel.start(previousServers.get(server));
        });
        addTitle("Recent worlds");
        final JPanel fileCards = new CardPanel();
        for (File file: files) {
            if (! file.isFile()) {
                continue;
            }
            final String name = file.getName();
            final Card card = new Card(name.toLowerCase().endsWith(".world") ? name.substring(0, name.length() - 6) : name, file.getParent(), "Saved " + getTime(file.lastModified()), WorldPreview.load(getKey(file)));
            card.setToolTipText(file.getPath());
            card.addActionListener(e -> listener.open(file));
            card.setComponentPopupMenu(createMenu(() -> listener.remove(file)));
            fileCards.add(card);
        }
        if (fileCards.getComponentCount() > 0) {
            addTo(content, fileCards, 24);
        } else {
            addEmptyText("Worlds that you save or open on this computer appear here.");
        }
        revalidate();
        repaint();
    }

    static String getKey(File file) {
        return "file|" + file.getAbsolutePath();
    }

    static String getKey(Map<String, String> serverWorld) {
        return "server|" + serverWorld.get("address") + "|" + serverWorld.get("world") + "|" + serverWorld.get("area");
    }

    private void addTitle(String title) {
        final JLabel label = new JLabel(title);
        label.setFont(label.getFont().deriveFont(Font.BOLD, label.getFont().getSize2D() * 1.25f));
        addTo(content, label, 10);
    }

    private void addEmptyText(String text) {
        final JLabel label = new JLabel(text);
        label.setForeground(SECONDARY_TEXT);
        addTo(content, label, 28);
    }

    private static void addTo(JPanel panel, JComponent component, int gap) {
        component.setAlignmentX(LEFT_ALIGNMENT);
        panel.add(component);
        panel.add(Box.createVerticalStrut(scale(gap)));
    }

    private static JPopupMenu createMenu(Runnable remove) {
        final JPopupMenu menu = new JPopupMenu();
        final JMenuItem item = new JMenuItem("Remove from this list");
        item.setToolTipText("The world itself is not deleted");
        item.addActionListener(e -> remove.run());
        menu.add(item);
        return menu;
    }

    private static JButton createMenuButton(String text, String toolTipText, Runnable action) {
        final JButton button = new JButton(text);
        button.setToolTipText(toolTipText);
        button.setHorizontalAlignment(SwingConstants.LEADING);
        button.setMaximumSize(new java.awt.Dimension(Integer.MAX_VALUE, scale(34)));
        button.setPreferredSize(new java.awt.Dimension(scale(230), scale(34)));
        if (action != null) {
            button.addActionListener(e -> action.run());
        }
        return button;
    }

    private static String getTime(long time) {
        final LocalDateTime dateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(time), ZoneId.systemDefault());
        final long days = LocalDate.now().toEpochDay() - dateTime.toLocalDate().toEpochDay();
        final String timeOfDay = dateTime.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT));
        return (days == 0) ? ("today " + timeOfDay) : (days == 1) ? ("yesterday " + timeOfDay) : dateTime.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM));
    }

    private static int scale(int size) {
        return Math.round(size * getUIScale());
    }

    private final Listener listener;
    private final JPanel content = new JPanel();
    /** The servers that are shown, by address and key. */
    private final Map<List<String>, ServerPanel> servers = new LinkedHashMap<>();
    private final JButton buttonBack = createMenuButton("Back to the map", "Continue with the world that is open", null);
    private final JCheckBox checkBoxShow = new JCheckBox("Show this at startup");

    private static final Color BACKGROUND = new Color(0x141414), MENU_BACKGROUND = new Color(0x1c1c1c), CARD = new Color(0x222a35), CARD_ACTIVE = new Color(0x24466f), ACCENT = new Color(0x4296fa),
            SECONDARY_TEXT = new Color(0xa0a6ae);

    interface Listener {
        void newWorld();
        void openWorld();
        void importMap();
        void connect();
        void open(File file);
        void pull(Map<String, String> serverWorld);
        void remove(File file);
        void remove(Map<String, String> serverWorld);
        void setShowAtStart(boolean show);
        void close();
    }

    /** As wide as the window, so that the cards continue on the next row. */
    private static final class ContentPanel extends JPanel implements Scrollable {
        @Override public java.awt.Dimension getPreferredScrollableViewportSize() {return getPreferredSize();}
        @Override public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {return scale(24);}
        @Override public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {return visibleRect.height;}
        @Override public boolean getScrollableTracksViewportWidth() {return true;}
        @Override public boolean getScrollableTracksViewportHeight() {return false;}
    }

    /** The picture at the top, which fades into the background. */
    private static final class Banner extends JComponent {
        Banner() {
            setPreferredSize(new java.awt.Dimension(0, scale(230)));
            setFont(UIManager.getFont("Label.font"));
        }

        @Override
        protected void paintComponent(Graphics g) {
            final Graphics2D g2 = (Graphics2D) g.create();
            try {
                final int width = getWidth(), height = getHeight();
                // Fill the whole width, and leave out what doesn't fit at the top and bottom, or at the sides
                final double scale = Math.max((double) width / IMAGE.getWidth(), (double) height / IMAGE.getHeight());
                final int imageWidth = (int) Math.ceil(IMAGE.getWidth() * scale), imageHeight = (int) Math.ceil(IMAGE.getHeight() * scale);
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g2.drawImage(IMAGE, (width - imageWidth) / 2, (height - imageHeight) / 2, imageWidth, imageHeight, null);
                final int fade = height / 2;
                g2.setPaint(new GradientPaint(0, height - fade, new Color(BACKGROUND.getRGB() & 0xffffff, true), 0, height, BACKGROUND));
                g2.fillRect(0, height - fade, width, fade);
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g2.setFont(getFont().deriveFont(Font.BOLD));
                final FontMetrics metrics = g2.getFontMetrics();
                final int x = width - metrics.stringWidth(VERSION) - scale(24), y = height - scale(16);
                g2.setColor(new Color(0xa0000000, true));
                g2.drawString(VERSION, x + 1, y + 1);
                g2.setColor(Color.WHITE);
                g2.drawString(VERSION, x, y);
            } finally {
                g2.dispose();
            }
        }

        private static final BufferedImage IMAGE = IconUtils.loadUnscaledImage("org/pepsoft/worldpainter/main_menu.jpg");
        private static final String VERSION = "evil WorldPainter " + Version.RELEASE;
    }

    /** A server and the worlds that were pulled from it. Keeps checking whether the server can be reached while it is visible. */
    private static final class ServerPanel extends JPanel {
        ServerPanel(List<String> server) {
            super(new BorderLayout(0, scale(8)));
            this.server = server;
            setOpaque(false);
            final JPanel header = new JPanel();
            header.setLayout(new BoxLayout(header, BoxLayout.LINE_AXIS));
            header.setOpaque(false);
            header.add(new JLabel(server.get(0)));
            header.add(Box.createHorizontalStrut(scale(12)));
            statusLabel.setIconTextGap(scale(6));
            header.add(statusLabel);
            add(header, BorderLayout.NORTH);
            add(cards, BorderLayout.CENTER);
            timer.setRepeats(false);
        }

        /**
         * @param previous The panel that this one replaces, if any.
         */
        void start(ServerPanel previous) {
            if ((previous != null) && (previous.status != null) && (System.nanoTime() - previous.checked < MAX_AGE)) {
                setStatus(previous.status);
                checked = previous.checked;
            } else {
                statusLabel.setText("Checking...");
                statusLabel.setIcon(new StatusDot(null));
            }
            check();
        }

        void stop() {
            stopped = true;
            timer.stop();
        }

        private void check() {
            if (stopped) {
                return;
            }
            if (! isWorthChecking()) {
                // Look again soon, so that it is up to date quickly when the user returns
                again(RETRY_INTERVAL);
                return;
            }
            executor.execute(() -> {
                final ServerStatus newStatus = ServerStatus.check(server.get(0), server.get(1));
                SwingUtilities.invokeLater(() -> {
                    if (stopped) {
                        return;
                    }
                    if ((status != null) && status.isOnline() && newStatus.isTemporaryProblem() && (! doubtful)) {
                        // It may just be busy, so make sure before saying that it is gone
                        doubtful = true;
                        again(RETRY_INTERVAL);
                        return;
                    }
                    doubtful = false;
                    checked = System.nanoTime();
                    setStatus(newStatus);
                    again(INTERVAL);
                });
            });
        }

        private void again(int delay) {
            timer.setInitialDelay(delay);
            timer.restart();
        }

        /** Not if nobody can see it. */
        private boolean isWorthChecking() {
            final Window window = SwingUtilities.getWindowAncestor(this);
            return (status == null) || (isShowing() && ((! (window instanceof Frame)) || ((((Frame) window).getExtendedState() & Frame.ICONIFIED) == 0)));
        }

        private void setStatus(ServerStatus status) {
            this.status = status;
            statusLabel.setText(status.getText());
            statusLabel.setIcon(new StatusDot(status));
            statusLabel.setToolTipText(toHtml(status.getDescription()));
            for (Component component: cards.getComponents()) {
                final Card card = (Card) component;
                card.setProblem((status.isOnline() && (! status.hasWorld(card.world))) ? "World not there" : null);
            }
        }

        private static String toHtml(String text) {
            return "<html>" + text.replace("&", "&amp;").replace("<", "&lt;").replace("\n", "<br>") + "</html>";
        }

        private final List<String> server;
        private final JLabel statusLabel = new JLabel();
        final CardPanel cards = new CardPanel();
        private final Timer timer = new Timer(0, e -> check());
        private ServerStatus status;
        private long checked;
        private boolean stopped, doubtful;

        /** In milliseconds. */
        private static final int INTERVAL = 15000, RETRY_INTERVAL = 2000;
        /** How long a result can still be shown when the menu is opened again, in nanoseconds. */
        private static final long MAX_AGE = 60_000_000_000L;
        private static final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
            final Thread thread = new Thread(runnable, "Server Status Checker");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Puts as many cards next to each other as there is room for. */
    private static final class CardPanel extends JPanel {
        CardPanel() {
            super(null);
            setOpaque(false);
        }

        @Override
        public void doLayout() {
            final int columns = getColumns(getWidth());
            for (int i = 0; i < getComponentCount(); i++) {
                getComponent(i).setBounds((i % columns) * (CARD_WIDTH + GAP), (i / columns) * (CARD_HEIGHT + GAP), CARD_WIDTH, CARD_HEIGHT);
            }
        }

        @Override
        public java.awt.Dimension getPreferredSize() {
            final Container viewport = SwingUtilities.getAncestorOfClass(JViewport.class, this);
            final int available = (viewport != null) ? (viewport.getWidth() - scale(48)) : 0, columns = getColumns(available), rows = (getComponentCount() + columns - 1) / columns;
            return new java.awt.Dimension(CARD_WIDTH, rows * (CARD_HEIGHT + GAP) - GAP);
        }

        @Override
        public java.awt.Dimension getMinimumSize() {
            return getPreferredSize();
        }

        @Override
        public java.awt.Dimension getMaximumSize() {
            return new java.awt.Dimension(Integer.MAX_VALUE, getPreferredSize().height);
        }

        private static int getColumns(int width) {
            return Math.max((width + GAP) / (CARD_WIDTH + GAP), 1);
        }

        private static final int CARD_WIDTH = scale(230), CARD_HEIGHT = scale(200), GAP = scale(14);
    }

    /** A button, so that it can also be used with the keyboard. */
    private static final class Card extends JButton {
        Card(String title, String place, String time, BufferedImage image) {
            this.place = place;
            this.time = time;
            this.image = image;
            setText(title);
            setBorder(null);
            setContentAreaFilled(false);
            setFocusPainted(false);
            setRolloverEnabled(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        /**
         * @param problem What is wrong with the world on the server, or {@code null} if nothing is.
         */
        void setProblem(String problem) {
            this.problem = problem;
            setToolTipText((problem != null) ? "The server has no world with this name any more, or it is not loaded" : "Pull this world and open it, as it is on the server now");
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            final Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                final boolean active = getModel().isRollover() || isFocusOwner();
                final int width = getWidth(), height = getHeight(), imageHeight = width * WorldPreview.HEIGHT / WorldPreview.WIDTH, margin = scale(10);
                final Shape outline = new RoundRectangle2D.Float(0.5f, 0.5f, width - 1, height - 1, scale(8), scale(8));
                g2.setColor(active ? CARD_ACTIVE : CARD);
                g2.fill(outline);
                final Shape previousClip = g2.getClip();
                g2.clip(outline);
                if (image != null) {
                    g2.drawImage(image, 0, 0, width, imageHeight, null);
                } else {
                    g2.setColor(BACKGROUND);
                    g2.fillRect(0, 0, width, imageHeight);
                    PLACEHOLDER.paintIcon(this, g2, (width - PLACEHOLDER.getIconWidth()) / 2, (imageHeight - PLACEHOLDER.getIconHeight()) / 2);
                }
                g2.setClip(previousClip);
                if (active) {
                    g2.setColor(ACCENT);
                    g2.draw(outline);
                }
                final Font small = getFont().deriveFont(getFont().getSize2D() * 0.88f);
                int y = imageHeight + scale(6);
                y = drawLine(g2, getText(), getFont().deriveFont(Font.BOLD), Color.WHITE, margin, y, width - margin * 2);
                if (place != null) {
                    y = drawLine(g2, place, small, SECONDARY_TEXT, margin, y, width - margin * 2);
                }
                y = drawLine(g2, time, small, SECONDARY_TEXT, margin, y, width - margin * 2);
                if (problem != null) {
                    drawLine(g2, problem, small, StatusDot.PROBLEM, margin, y, width - margin * 2);
                }
            } finally {
                g2.dispose();
            }
        }

        private static int drawLine(Graphics2D g2, String text, Font font, Color colour, int x, int y, int width) {
            g2.setFont(font);
            g2.setColor(colour);
            final FontMetrics metrics = g2.getFontMetrics();
            if (text != null) {
                g2.drawString(SwingUtilities.layoutCompoundLabel(metrics, text, null, 0, 0, 0, 0, new Rectangle(0, 0, width, metrics.getHeight()), new Rectangle(), new Rectangle(), 0), x, y + metrics.getAscent());
            }
            return y + metrics.getHeight();
        }

        private final String place, time;
        private final BufferedImage image;
        private String world, problem;

        private static final Icon PLACEHOLDER = IconUtils.loadScaledIcon("org/pepsoft/worldpainter/icons/shovel-icon_32.png");
    }
}
