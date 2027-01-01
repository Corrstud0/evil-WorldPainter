package org.pepsoft.worldpainter;

import org.pepsoft.worldpainter.axiom.AxiomLaf;
import org.pepsoft.worldpainter.painting.PaintFactory;
import org.pepsoft.worldpainter.layers.Annotations;
import org.pepsoft.worldpainter.layers.Biome;
import org.pepsoft.worldpainter.util.LazyLoadingIconToggleButton;

import javax.swing.*;
import java.awt.*;
import java.awt.Dimension;
import java.awt.event.HierarchyEvent;
import java.awt.event.ItemEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static java.awt.GridBagConstraints.*;
import static javax.swing.JTabbedPane.SCROLL_TAB_LAYOUT;
import static javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER;
import static javax.swing.ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED;
import static org.pepsoft.util.GUIUtils.getUIScale;

/**
 * The tools, paints, brushes and settings of the main window, for use in the window of the 3D view. The buttons share their
 * state with the ones in the main window, so it doesn't matter which ones are used.
 */
class ThreeDeeToolPanel extends JPanel implements Scrollable {
    /**
     * @param tools A panel with {@link #link(AbstractButton) linked} buttons for the tools.
     */
    ThreeDeeToolPanel(App app, JPanel tools, List<? extends AbstractButton> brushes, ButtonGroup paints, JSlider intensitySlider, JSlider rotationSlider) {
        super(new GridBagLayout());
        this.paints = paints;

        final int gap = Math.round(3 * getUIScale());
        final GridBagConstraints constraints = new GridBagConstraints();
        constraints.gridwidth = REMAINDER;
        constraints.weightx = 1.0;
        constraints.fill = HORIZONTAL;
        final JPanel toolContainer = new JPanel(new BorderLayout());
        toolContainer.add(tools, BorderLayout.WEST);
        add(toolContainer, constraints);

        constraints.insets = new Insets(gap * 2, 0, 0, 0);
        paintTabs.setPreferredSize(new Dimension(0, Math.round(PAINTS_HEIGHT * getUIScale())));
        // Otherwise the layout makes it as small as it can be if not everything fits
        paintTabs.setMinimumSize(paintTabs.getPreferredSize());
        add(paintTabs, constraints);

        final JPanel brushPanel = new JPanel(App.createButtonGridLayout(BRUSH_COLUMNS));
        brushes.forEach(button -> brushPanel.add(link(button)));
        final JPanel brushContainer = new ScrollablePanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        brushContainer.add(brushPanel);
        final JScrollPane brushScrollPane = createScrollPane(brushContainer);
        brushScrollPane.setPreferredSize(new Dimension(0, Math.min(brushPanel.getPreferredSize().height, Math.round(MAX_BRUSHES_HEIGHT * getUIScale()))));
        brushScrollPane.setMinimumSize(brushScrollPane.getPreferredSize());
        add(App.createGroup("Brushes", brushScrollPane), constraints);

        constraints.insets = new Insets(gap, 0, 0, 0);
        final JPanel settings = new JPanel(new GridBagLayout());
        final JButton smallerButton = new JButton("−"), largerButton = new JButton("+");
        for (JButton button: new JButton[] {smallerButton, largerButton}) {
            button.setFocusable(false);
            button.setMargin(App.BUTTON_INSETS);
        }
        smallerButton.setToolTipText("Make the brush smaller. You can also hold Ctrl and turn the mouse wheel");
        smallerButton.addActionListener(e -> app.decreaseRadius(1));
        largerButton.setToolTipText("Make the brush larger. You can also hold Ctrl and turn the mouse wheel");
        largerButton.addActionListener(e -> app.increaseRadius(1));
        final JPanel sizePanel = new JPanel(new GridLayout(1, 2, gap, 0));
        sizePanel.add(smallerButton);
        sizePanel.add(largerButton);
        addSetting(settings, sizeLabel, sizePanel);
        addSetting(settings, new JLabel("Intensity"), link(intensitySlider));
        addSetting(settings, new JLabel("Rotation"), link(rotationSlider));
        add(settings, constraints);

        constraints.weighty = 1.0;
        constraints.fill = BOTH;
        final JPanel toolSettingsContainer = new ScrollablePanel(new BorderLayout());
        toolSettingsContainer.add(toolSettingsPanel, BorderLayout.CENTER);
        final JScrollPane toolSettingsScrollPane = createScrollPane(toolSettingsContainer);
        toolSettingsScrollPane.setPreferredSize(new Dimension(0, Math.round(TOOL_SETTINGS_HEIGHT * getUIScale())));
        toolSettingsScrollPane.setMinimumSize(new Dimension(0, Math.round(MIN_TOOL_SETTINGS_HEIGHT * getUIScale())));
        add(toolSettingsScrollPane, constraints);

        addHierarchyListener(e -> {
            if (((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) && isShowing()) {
                updatePaints();
            }
        });
    }

    /**
     * Always equally wide, so that the view keeps its size when another tool is selected.
     */
    @Override
    public Dimension getPreferredSize() {
        return new Dimension(Math.round(WIDTH * getUIScale()), super.getPreferredSize().height);
    }

    // Scrollable

    @Override
    public Dimension getPreferredScrollableViewportSize() {
        return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
        return Math.round(16 * getUIScale());
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
        return visibleRect.height;
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
        return true;
    }

    /**
     * Only scroll if it really doesn't fit.
     */
    @Override
    public boolean getScrollableTracksViewportHeight() {
        return getParent().getHeight() >= getMinimumSize().height;
    }

    /**
     * Get the panel on which to show the settings of the tool.
     */
    JPanel getToolSettingsPanel() {
        return toolSettingsPanel;
    }

    void setRadius(int radius) {
        sizeLabel.setText("Size: " + radius);
    }

    /**
     * Show the paints that there are now, if that has changed.
     */
    void updatePaints() {
        final List<AbstractButton> buttons = Collections.list(paints.getElements());
        if (buttons.equals(shownPaints)) {
            return;
        }
        shownPaints = buttons;
        final Map<String, JPanel> panels = new LinkedHashMap<>();
        for (String title: new String[] {"Terrain", "Layers", "Biomes", "Annotations"}) {
            panels.put(title, new JPanel(App.createButtonGridLayout(PAINT_COLUMNS)));
        }
        final int selectedTab = paintTabs.getSelectedIndex();
        paintTabs.removeAll();
        panels.forEach((title, panel) -> {
            final JPanel container = new ScrollablePanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
            container.add(panel);
            paintTabs.addTab(title, createScrollPane(container));
        });
        final int iconSize = Math.round(18 * getUIScale());
        for (AbstractButton button: buttons) {
            final int tab = getTab(button);
            final AbstractButton link = link(button);
            link.setText(null);
            link.setPreferredSize(new Dimension(iconSize + Math.round(8 * getUIScale()), iconSize + Math.round(4 * getUIScale())));
            link.addItemListener(e -> {
                // For example because it was picked from the map
                if (e.getStateChange() == ItemEvent.SELECTED) {
                    paintTabs.setSelectedIndex(tab);
                    link.scrollRectToVisible(new Rectangle(link.getSize()));
                }
            });
            panels.get(paintTabs.getTitleAt(tab)).add(link);
        }
        paintTabs.setSelectedIndex(Math.max(selectedTab, 0));
        paintTabs.revalidate();
    }

    private static int getTab(AbstractButton button) {
        final String paintId = (String) button.getClientProperty(App.KEY_PAINT_ID);
        if ((paintId == null) || paintId.startsWith(PaintFactory.createLayerPaintId(Biome.INSTANCE) + '/')) {
            // Only the normal biomes have none
            return 2;
        } else if (paintId.startsWith("Terrain/")) {
            return 0;
        } else {
            return paintId.startsWith(PaintFactory.createLayerPaintId(Annotations.INSTANCE) + '/') ? 3 : 1;
        }
    }

    /**
     * Create a button that looks and works the same as another one, including whether it is selected and enabled.
     */
    static AbstractButton link(AbstractButton button) {
        final AbstractButton link = (button instanceof JToggleButton) ? new JToggleButton() {
            @Override
            public Icon getIcon() {
                return button.getIcon();
            }

            @Override
            public String getToolTipText() {
                // It must not seem to have one before it has been set, because then it will never be shown
                return (super.getToolTipText() != null) ? button.getToolTipText() : null;
            }

            @Override
            protected void paintComponent(Graphics g) {
                if (button instanceof LazyLoadingIconToggleButton) {
                    ((LazyLoadingIconToggleButton) button).loadIcon();
                }
                super.paintComponent(g);
            }
        } : new JButton(button.getIcon());
        link.setModel(button.getModel());
        link.setText(button.getText());
        link.setMargin(button.getMargin());
        // This also makes sure that it gets one
        link.setToolTipText(button.getToolTipText());
        link.setFocusable(false);
        button.addPropertyChangeListener(AbstractButton.ICON_CHANGED_PROPERTY, e -> link.repaint());
        return link;
    }

    private static JSlider link(JSlider slider) {
        final JSlider link = new JSlider(slider.getModel());
        link.setMajorTickSpacing(slider.getMajorTickSpacing());
        link.setMinorTickSpacing(slider.getMinorTickSpacing());
        link.setSnapToTicks(slider.getSnapToTicks());
        link.setFocusable(false);
        final Dimension size = link.getPreferredSize();
        size.width = 1;
        link.setPreferredSize(size);
        return link;
    }

    private static void addSetting(JPanel settings, JLabel label, JComponent component) {
        final int gap = Math.round(3 * getUIScale());
        final GridBagConstraints constraints = new GridBagConstraints();
        constraints.insets = new Insets(1, gap, 1, gap);
        constraints.fill = HORIZONTAL;
        // Equally wide, whatever the size of the brush is
        label.setPreferredSize(new Dimension(Math.round(80 * getUIScale()), label.getPreferredSize().height));
        settings.add(label, constraints);
        constraints.gridwidth = REMAINDER;
        constraints.weightx = 1.0;
        settings.add(component, constraints);
    }

    private static JScrollPane createScrollPane(JComponent component) {
        final JScrollPane scrollPane = new JScrollPane(component, VERTICAL_SCROLLBAR_AS_NEEDED, HORIZONTAL_SCROLLBAR_NEVER);
        scrollPane.setBorder(null);
        scrollPane.getVerticalScrollBar().setUnitIncrement(Math.round(16 * getUIScale()));
        return scrollPane;
    }

    private final ButtonGroup paints;
    private final JTabbedPane paintTabs = new JTabbedPane(JTabbedPane.TOP, SCROLL_TAB_LAYOUT);
    private final JPanel toolSettingsPanel = new JPanel(new BorderLayout());
    private final JLabel sizeLabel = new JLabel("Size: 0000");
    private List<AbstractButton> shownPaints = new ArrayList<>();

    private static final int WIDTH = 270, PAINT_COLUMNS = 8, BRUSH_COLUMNS = 5, PAINTS_HEIGHT = 130, MAX_BRUSHES_HEIGHT = 130, TOOL_SETTINGS_HEIGHT = 150, MIN_TOOL_SETTINGS_HEIGHT = 80;
    private static final long serialVersionUID = 1L;

    /** Always as wide as the scroll pane that it is in. */
    private static final class ScrollablePanel extends JPanel implements Scrollable {
        ScrollablePanel(LayoutManager layout) {
            super(layout);
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
            return Math.round(16 * getUIScale());
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
            return visibleRect.height;
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return false;
        }

        private static final long serialVersionUID = 1L;
    }
}
