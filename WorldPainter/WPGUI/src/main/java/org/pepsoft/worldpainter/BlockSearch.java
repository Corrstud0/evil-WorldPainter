package org.pepsoft.worldpainter;

import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.threedeeview.BlockPictures;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import static org.pepsoft.worldpainter.SettingsForm.scale;

/**
 * A field in which part of the name of a block can be typed, with below it the blocks that match, from which one can be
 * chosen with the mouse or the keyboard.
 */
final class BlockSearch extends JTextField {
    /**
     * @param listener Invoked with the full name of the block when the user chooses one.
     */
    BlockSearch(Consumer<String> listener) {
        super(18);
        this.listener = listener;
        putClientProperty("JTextField.placeholderText", "Search blocks");
        putClientProperty("JTextField.showClearButton", true);
        setToolTipText("Type part of the name of a block, for example \"moss brick\". Choose with the mouse, or with the arrow keys and Enter");
        getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                update();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                update();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                // Do nothing
            }
        });
        addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                hideResults();
            }
        });
        // The popup would stay behind if the window were moved
        addHierarchyBoundsListener(new HierarchyBoundsAdapter() {
            @Override
            public void ancestorMoved(HierarchyEvent e) {
                hideResults();
            }
        });

        list.setFocusable(false);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setVisibleRowCount(VISIBLE_ROWS);
        list.setFixedCellHeight(scale(ICON_SIZE + 6));
        list.setCellRenderer(new Renderer());
        list.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseReleased(MouseEvent e) {
                final int index = list.locationToIndex(e.getPoint());
                if ((index >= 0) && list.getCellBounds(index, index).contains(e.getPoint())) {
                    list.setSelectedIndex(index);
                    choose();
                }
            }
        });
        scrollPane = new JScrollPane(list, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPane.setFocusable(false);
        scrollPane.getVerticalScrollBar().setFocusable(false);
    }

    @Override
    public void removeNotify() {
        hideResults();
        super.removeNotify();
    }

    @Override
    protected void processKeyEvent(KeyEvent e) {
        // While there are results these keys are for the list, not for the field or the buttons of the window
        if (popup != null) {
            switch (e.getKeyCode()) {
                case KeyEvent.VK_DOWN:
                case KeyEvent.VK_UP:
                case KeyEvent.VK_PAGE_DOWN:
                case KeyEvent.VK_PAGE_UP:
                case KeyEvent.VK_ENTER:
                case KeyEvent.VK_ESCAPE:
                    if (e.getID() == KeyEvent.KEY_PRESSED) {
                        keyPressed(e.getKeyCode());
                    }
                    e.consume();
                    return;
            }
        }
        super.processKeyEvent(e);
    }

    private void keyPressed(int keyCode) {
        final int last = model.getSize() - 1, selected = list.getSelectedIndex();
        switch (keyCode) {
            case KeyEvent.VK_ENTER:
                choose();
                return;
            case KeyEvent.VK_ESCAPE:
                hideResults();
                return;
            case KeyEvent.VK_DOWN:
                select(Math.min(selected + 1, last));
                break;
            case KeyEvent.VK_UP:
                select(Math.max(selected - 1, 0));
                break;
            case KeyEvent.VK_PAGE_DOWN:
                select(Math.min(selected + VISIBLE_ROWS, last));
                break;
            case KeyEvent.VK_PAGE_UP:
                select(Math.max(selected - VISIBLE_ROWS, 0));
                break;
        }
    }

    private void select(int index) {
        if (index >= 0) {
            list.setSelectedIndex(index);
            list.ensureIndexIsVisible(index);
        }
    }

    private void choose() {
        final String name = list.getSelectedValue();
        if (name != null) {
            // Closes the list too
            setText("");
            listener.accept(name);
        }
    }

    private void update() {
        final List<String> results = find(getText());
        model.clear();
        model.addAll(results);
        if (results.isEmpty()) {
            hideResults();
            return;
        }
        select(0);
        if ((popup == null) && isShowing()) {
            // The width of the field, but wide enough for long names
            scrollPane.setPreferredSize(null);
            final java.awt.Dimension size = scrollPane.getPreferredSize();
            scrollPane.setPreferredSize(new java.awt.Dimension(Math.max(getWidth(), scale(320)), size.height));
            final Point location = getLocationOnScreen();
            popup = PopupFactory.getSharedInstance().getPopup(this, scrollPane, location.x, location.y + getHeight());
            popup.show();
        }
    }

    private void hideResults() {
        if (popup != null) {
            popup.hide();
            popup = null;
        }
    }

    /**
     * Find the blocks of which the name contains all words, the best matches first.
     */
    static List<String> find(String text) {
        final String wanted = text.trim().toLowerCase(Locale.ROOT).replaceAll("[\\s_]+", "_");
        if (wanted.isEmpty()) {
            return new ArrayList<>();
        }
        final String[] words = wanted.split("_");
        final List<String> results = new ArrayList<>();
        for (String namespace: Material.getAllNamespaces()) {
            for (String simpleName: Material.getAllSimpleNamesForNamespace(namespace)) {
                final String name = namespace + ':' + simpleName;
                boolean matches = true;
                for (String word: words) {
                    // The namespace only if it was typed, or everything would match "craft"
                    if (! (word.contains(":") ? name : simpleName).contains(word)) {
                        matches = false;
                        break;
                    }
                }
                if (matches || ((! namespace.equals(Material.MINECRAFT)) && namespace.contains(wanted))) {
                    results.add(name);
                }
            }
        }
        final String wantedName = wanted.substring(wanted.indexOf(':') + 1);
        results.sort(Comparator.comparingInt((String name) -> getRank(name.substring(name.indexOf(':') + 1), wantedName))
                .thenComparingInt(name -> name.startsWith(Material.MINECRAFT + ':') ? 0 : 1)
                .thenComparingInt(String::length)
                .thenComparing(Comparator.naturalOrder()));
        return results;
    }

    private static int getRank(String name, String wanted) {
        if (name.equals(wanted)) {
            return 0;
        } else if (name.startsWith(wanted + '_')) {
            return 1;
        } else if (name.endsWith('_' + wanted) || name.contains('_' + wanted + '_')) {
            return 2;
        } else if (name.startsWith(wanted)) {
            return 3;
        } else {
            return name.contains('_' + wanted) ? 4 : 5;
        }
    }

    /**
     * Get the name and the picture of a block, or what is known until they have been loaded.
     */
    private static Entry getEntry(String name, int size, JComponent requester) {
        final Entry entry = ENTRIES.computeIfAbsent(name + ' ' + size, key -> new Entry(name));
        if (! entry.requested) {
            entry.requested = true;
            LOADER.execute(() -> {
                final Material material = Material.getPrototype(name);
                final String title = BlockPictures.getName(material);
                final BufferedImage picture = BlockPictures.getPicture(material, size);
                SwingUtilities.invokeLater(() -> {
                    entry.title = title;
                    entry.picture = picture;
                    requester.repaint();
                });
            });
        }
        return entry;
    }

    private final Consumer<String> listener;
    private final DefaultListModel<String> model = new DefaultListModel<>();
    private final JList<String> list = new JList<>(model);
    private final JScrollPane scrollPane;
    private Popup popup;

    private static final int VISIBLE_ROWS = 8, ICON_SIZE = 20;
    /** Only used on the event dispatch thread. */
    private static final Map<String, Entry> ENTRIES = new HashMap<>();
    private static final ExecutorService LOADER = Executors.newSingleThreadExecutor(task -> {
        final Thread thread = new Thread(task, "Block Pictures");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    private static final long serialVersionUID = 1L;

    private static final class Entry {
        Entry(String name) {
            title = name.substring(name.indexOf(':') + 1).replace('_', ' ');
        }

        String title;
        BufferedImage picture;
        boolean requested;
    }

    private static final class Renderer extends DefaultListCellRenderer {
        @Override
        public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focused) {
            super.getListCellRendererComponent(list, value, index, selected, false);
            final String name = (String) value;
            final int size = scale(ICON_SIZE);
            final Entry entry = getEntry(name, size, list);
            final Color dimmed = UIManager.getColor("Label.disabledForeground");
            final String id = name.startsWith(Material.MINECRAFT + ':') ? name.substring(name.indexOf(':') + 1) : name;
            setText("<html>" + entry.title + " &nbsp;<font color='#" + ((dimmed != null) ? String.format("%06x", dimmed.getRGB() & 0xffffff) : "808080") + "'>" + id + "</font></html>");
            setIcon(new PictureIcon(entry.picture, size));
            setIconTextGap(scale(8));
            setBorder(BorderFactory.createEmptyBorder(0, scale(6), 0, scale(6)));
            return this;
        }

        private static final long serialVersionUID = 1L;
    }

    /** Keeps the names below each other if there is no picture. */
    private static final class PictureIcon implements Icon {
        PictureIcon(BufferedImage picture, int size) {
            this.picture = picture;
            this.size = size;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            if (picture != null) {
                g.drawImage(picture, x, y, size, size, null);
            }
        }

        @Override
        public int getIconWidth() {
            return size;
        }

        @Override
        public int getIconHeight() {
            return size;
        }

        private final BufferedImage picture;
        private final int size;
    }
}
