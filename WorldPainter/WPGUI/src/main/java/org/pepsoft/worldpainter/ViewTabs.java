package org.pepsoft.worldpainter;

import org.pepsoft.worldpainter.axiom.AxiomLaf;
import org.pepsoft.worldpainter.axiom.LineIcon;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;

import static com.formdev.flatlaf.FlatClientProperties.BUTTON_TYPE;
import static com.formdev.flatlaf.FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON;
import static java.awt.RenderingHints.*;
import static org.pepsoft.util.GUIUtils.getUIScale;

/**
 * The tabs with which the user switches between {@link EditorViews views}.
 */
final class ViewTabs extends JPanel {
    ViewTabs(EditorViews views, Controller controller) {
        super(new TabLayout());
        this.views = views;
        this.controller = controller;
        final Color lineColour = AxiomLaf.isActive() ? UIManager.getColor("DockingManager.lineColor") : null;
        if (lineColour != null) {
            setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, lineColour));
            setBackground(UIManager.getColor("TabbedPane.background"));
        }
        addButton = new JButton(LineIcon.load("plus"));
        addButton.setToolTipText("Add a view, which starts with what you are looking at now");
        addButton.setFocusable(false);
        addButton.putClientProperty(BUTTON_TYPE, BUTTON_TYPE_TOOLBAR_BUTTON);
        addButton.setMargin(new Insets(0, 2, 0, 2));
        addButton.addActionListener(event -> controller.addView());
        update();
    }

    @Override
    public void addNotify() {
        super.addNotify();
        views.addListener(updater);
        update();
    }

    @Override
    public void removeNotify() {
        views.removeListener(updater);
        super.removeNotify();
    }

    private void update() {
        removeAll();
        for (EditorView view: views.getViews()) {
            add(new Tab(view));
        }
        add(addButton);
        revalidate();
        repaint();
    }

    private JPopupMenu createMenu(EditorView view) {
        final int index = views.getViews().indexOf(view), count = views.getViews().size();
        final JPopupMenu menu = new JPopupMenu();
        menu.add("Rename...").addActionListener(event -> controller.renameView(view));
        addItem(menu, "Move left", index > 0, () -> controller.moveView(view, -1));
        addItem(menu, "Move right", index < (count - 1), () -> controller.moveView(view, 1));
        menu.addSeparator();
        addItem(menu, "Close", count > 1, () -> controller.closeView(view));
        return menu;
    }

    private static void addItem(JPopupMenu menu, String name, boolean enabled, Runnable action) {
        final JMenuItem item = menu.add(name);
        item.setEnabled(enabled);
        item.addActionListener(event -> action.run());
    }

    private static int scale(float size) {
        return Math.round(size * getUIScale());
    }

    private final EditorViews views;
    private final Controller controller;
    private final JButton addButton;
    private final Runnable updater = this::update;

    private static final long serialVersionUID = 1L;

    interface Controller {
        void selectView(EditorView view);
        void addView();
        void renameView(EditorView view);
        void moveView(EditorView view, int distance);
        void closeView(EditorView view);
    }

    private final class Tab extends JComponent {
        Tab(EditorView view) {
            this.view = view;
            active = view == views.getActive();
            closable = views.getViews().size() > 1;
            setFont(UIManager.getFont("TabbedPane.font"));
            setToolTipText(view.name);
            addMouseListener(mouseHandler);
            addMouseMotionListener(mouseHandler);
        }

        @Override
        public java.awt.Dimension getPreferredSize() {
            final FontMetrics metrics = getFontMetrics(getFont());
            return new java.awt.Dimension(metrics.stringWidth(view.name) + scale(2 * GAP) + (closable ? scale(CROSS_SIZE + GAP) : 0), metrics.getHeight() + scale(4));
        }

        @Override
        public String getToolTipText(MouseEvent event) {
            return isOnCross(event) ? "Close this view" : (active ? "Double-click to rename, right-click for more" : view.name);
        }

        @Override
        protected void paintComponent(Graphics g) {
            final Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(KEY_ANTIALIASING, VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(KEY_STROKE_CONTROL, VALUE_STROKE_PURE);
                final Object textHints = Toolkit.getDefaultToolkit().getDesktopProperty("awt.font.desktophints");
                if (textHints != null) {
                    g2.addRenderingHints((java.util.Map<?, ?>) textHints);
                } else {
                    g2.setRenderingHint(KEY_TEXT_ANTIALIASING, VALUE_TEXT_ANTIALIAS_ON);
                }
                final Color background = getTabBackground();
                if (background != null) {
                    final float w = getWidth(), h = getHeight(), radius = 4 * getUIScale();
                    final Path2D shape = new Path2D.Float();
                    shape.moveTo(0, h);
                    shape.lineTo(0, radius);
                    shape.quadTo(0, 0, radius, 0);
                    shape.lineTo(w - radius, 0);
                    shape.quadTo(w, 0, w, radius);
                    shape.lineTo(w, h);
                    shape.closePath();
                    g2.setColor(background);
                    g2.fill(shape);
                }
                g2.setColor(UIManager.getColor("Label.foreground"));
                final FontMetrics metrics = g2.getFontMetrics(getFont());
                final boolean crossVisible = isCrossAvailable() && (active || hover);
                final int gap = Math.min(scale(GAP), getWidth() / 8), available = getWidth() - 2 * gap - (crossVisible ? scale(CROSS_SIZE + GAP) : 0);
                g2.setFont(getFont());
                g2.drawString(shorten(view.name, metrics, available), gap, (getHeight() - metrics.getHeight()) / 2 + metrics.getAscent());
                if (crossVisible) {
                    final float size = CROSS_SIZE * getUIScale(), x = getWidth() - gap - size, y = (getHeight() - size) / 2, inset = 1.5f * getUIScale();
                    if (! hoverCross) {
                        g2.setComposite(AlphaComposite.SrcOver.derive(0.6f));
                    }
                    g2.setStroke(new BasicStroke((hoverCross ? 1.75f : 1.25f) * getUIScale(), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    g2.draw(new Line2D.Float(x + inset, y + inset, x + size - inset, y + size - inset));
                    g2.draw(new Line2D.Float(x + size - inset, y + inset, x + inset, y + size - inset));
                }
            } finally {
                g2.dispose();
            }
        }

        private Color getTabBackground() {
            if (active) {
                final Color colour = UIManager.getColor("TabbedPane.selectedBackground");
                return (colour != null) ? colour : UIManager.getColor("TabbedPane.selected");
            } else if (hover) {
                final Color colour = UIManager.getColor("TabbedPane.hoverColor");
                return (colour != null) ? colour : UIManager.getColor("Button.select");
            } else {
                return null;
            }
        }

        /**
         * Indicates whether there is room for the cross as well as the name.
         */
        private boolean isCrossAvailable() {
            return closable && (getWidth() >= Math.min(scale(MIN_WIDTH_WITH_CROSS), getPreferredSize().width));
        }

        private boolean isOnCross(MouseEvent event) {
            return isCrossAvailable() && (event.getX() >= (getWidth() - scale(CROSS_SIZE + 1.5f * GAP)));
        }

        private final EditorView view;
        private final boolean active, closable;
        private boolean hover, hoverCross;

        private final MouseAdapter mouseHandler = new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent event) {
                mouseMoved(event);
            }

            @Override
            public void mouseMoved(MouseEvent event) {
                hover = true;
                hoverCross = isOnCross(event);
                repaint();
            }

            @Override
            public void mouseExited(MouseEvent event) {
                hover = hoverCross = false;
                repaint();
            }

            @Override
            public void mousePressed(MouseEvent event) {
                if (event.isPopupTrigger()) {
                    createMenu(view).show(Tab.this, event.getX(), event.getY());
                } else if (SwingUtilities.isLeftMouseButton(event) && (! isOnCross(event))) {
                    if (! active) {
                        controller.selectView(view);
                    } else if (event.getClickCount() == 2) {
                        controller.renameView(view);
                    }
                }
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                if (event.isPopupTrigger()) {
                    createMenu(view).show(Tab.this, event.getX(), event.getY());
                } else if (closable && contains(event.getPoint())
                        && (SwingUtilities.isMiddleMouseButton(event) || (SwingUtilities.isLeftMouseButton(event) && isOnCross(event)))) {
                    controller.closeView(view);
                }
            }
        };

        private static final int GAP = 7, CROSS_SIZE = 9, MIN_WIDTH_WITH_CROSS = 60;
        private static final long serialVersionUID = 1L;
    }

    private static String shorten(String text, FontMetrics metrics, int width) {
        if (metrics.stringWidth(text) <= width) {
            return text;
        }
        for (int length = text.length() - 1; length > 0; length--) {
            // On very narrow tabs the letters are more useful than the dots
            final String shortened = text.substring(0, length).trim() + ((length > 4) ? "…" : "");
            if (metrics.stringWidth(shortened) <= width) {
                return shortened;
            }
        }
        return "";
    }

    /**
     * Puts the tabs next to each other, and makes the widest ones narrower if they don't all fit.
     */
    private static final class TabLayout implements LayoutManager {
        @Override
        public java.awt.Dimension preferredLayoutSize(Container parent) {
            int width = 0, height = 0;
            for (Component component: parent.getComponents()) {
                final java.awt.Dimension size = component.getPreferredSize();
                width += size.width;
                if (! (component instanceof JButton)) {
                    height = Math.max(height, size.height);
                }
            }
            final Insets insets = parent.getInsets();
            return new java.awt.Dimension(width + insets.left + insets.right, height + insets.top + insets.bottom);
        }

        @Override
        public java.awt.Dimension minimumLayoutSize(Container parent) {
            return new java.awt.Dimension(0, preferredLayoutSize(parent).height);
        }

        @Override
        public void layoutContainer(Container parent) {
            final Insets insets = parent.getInsets();
            final int height = parent.getHeight() - insets.top - insets.bottom, count = parent.getComponentCount();
            int available = parent.getWidth() - insets.left - insets.right;
            final int[] widths = new int[count];
            int widest = 0;
            for (int i = 0; i < count; i++) {
                widths[i] = parent.getComponent(i).getPreferredSize().width;
                if (i < (count - 1)) {
                    widest = Math.max(widest, widths[i]);
                } else {
                    available -= widths[i];
                }
            }
            // The largest width with which they fit
            int low = 1, high = Math.max(widest, 1);
            while (low < high) {
                final int middle = (low + high + 1) / 2;
                int total = 0;
                for (int i = 0; i < (count - 1); i++) {
                    total += Math.min(widths[i], middle);
                }
                if (total <= available) {
                    low = middle;
                } else {
                    high = middle - 1;
                }
            }
            int x = insets.left;
            for (int i = 0; i < count; i++) {
                final int width = (i < (count - 1)) ? Math.min(widths[i], low) : widths[i];
                parent.getComponent(i).setBounds(x, insets.top, width, height);
                x += width;
            }
        }

        @Override public void addLayoutComponent(String name, Component component) {}
        @Override public void removeLayoutComponent(Component component) {}
    }
}
