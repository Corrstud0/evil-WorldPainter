package org.pepsoft.worldpainter.docking;

import org.pepsoft.worldpainter.axiom.AxiomLaf;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

import static com.formdev.flatlaf.FlatClientProperties.*;
import static javax.swing.JSplitPane.VERTICAL_SPLIT;
import static org.pepsoft.util.GUIUtils.getUIScale;
import static org.pepsoft.worldpainter.docking.DockContext.DOCK_SIDE_EAST;
import static org.pepsoft.worldpainter.docking.DockContext.DOCK_SIDE_WEST;

/**
 * Lays panels out in a fixed arrangement: a column on either side of the workspace, each divided into sections with
 * tabs. The user can resize the sections, but not move or close panels.
 */
public class DockingManager {
    public DockingManager(Container container) {
        // What to do and with what is on the left hand side, and how to do it on the right hand side
        final JTabbedPane tools = createSection(true, 0, Integer.MAX_VALUE), paints = createSection(false, 0, Integer.MAX_VALUE);
        final JTabbedPane brushes = createSection(true, 0, MAX_BRUSHES_HEIGHT), toolSettings = createSection(false, TOOL_SETTINGS_HEIGHT, TOOL_SETTINGS_HEIGHT);
        // Its contents depend on the selected tool, and that should not change the width of the map
        toolSettings.putClientProperty(KEY_IGNORE_WIDTH, true);
        final JTabbedPane details = createSection(false, 0, MAX_DETAILS_HEIGHT);
        sections = new JTabbedPane[][] {{tools, paints}, {brushes, toolSettings, details}};
        final JSplitPane westColumn = split(tools, paints, 0.0);
        if (AxiomLaf.isActive()) {
            // A hairline between the panels and the workspace, like the ones below the tabs
            westColumn.setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, UIManager.getColor("DockingManager.lineColor")));
        }
        container.add(westColumn, BorderLayout.WEST);
        container.add(split(brushes, split(toolSettings, details, 0.4), 0.0), BorderLayout.EAST);
    }

    public void addFrame(DockableFrame frame) {
        removeFrame(frame.getKey());
        frames.add(frame);
        // Axiom has no icons on its tabs
        section(frame).addTab(frame.getTitle(), AxiomLaf.isActive() ? null : frame.getFrameIcon(), frame, frame.getTitle());
        refresh(frame);
    }

    public void removeFrame(String key) {
        final DockableFrame frame = getFrame(key);
        if (frame != null) {
            frames.remove(frame);
            final Container parent = frame.getParent();
            if (parent != null) {
                parent.remove(frame);
                parent.revalidate();
                parent.repaint();
            }
        }
    }

    public DockableFrame getFrame(String key) {
        return frames.stream().filter(frame -> frame.getKey().equals(key)).findFirst().orElse(null);
    }

    public void dockFrame(String key, int side, int index) {
        final DockableFrame frame = getFrame(key);
        if (frame != null) {
            final JTabbedPane oldSection = section(frame);
            frame.setPosition(side, index);
            if (section(frame) != oldSection) {
                addFrame(frame);
            }
        }
    }

    public void showFrame(String key) {
        final DockableFrame frame = getFrame(key);
        if (frame != null) {
            section(frame).setSelectedComponent(frame);
        }
    }

    public void activateFrame(String key) {
        showFrame(key);
    }

    private JTabbedPane section(DockableFrame frame) {
        final JTabbedPane[] column = sections[(frame.getSide() == DOCK_SIDE_EAST) ? 1 : DOCK_SIDE_WEST];
        return column[Math.max(Math.min(frame.getIndex(), column.length), 1) - 1];
    }

    private void refresh(Component component) {
        final Container parent = component.getParent();
        if (parent != null) {
            parent.revalidate();
            parent.repaint();
        }
    }

    /**
     * @param keepHeight Whether to prevent the section from becoming too small to show its contents, for instance on
     *                   small screens.
     * @param minHeight The height that the section should initially have at least.
     * @param maxHeight The height that the section should initially have at most.
     */
    private static JTabbedPane createSection(boolean keepHeight, int minHeight, int maxHeight) {
        final JTabbedPane section = new JTabbedPane(JTabbedPane.TOP, JTabbedPane.SCROLL_TAB_LAYOUT) {
            @Override
            public Dimension getMinimumSize() {
                final Dimension minimumSize = super.getMinimumSize();
                if (keepHeight) {
                    minimumSize.height = getPreferredSize().height;
                }
                return minimumSize;
            }

            @Override
            public Dimension getPreferredSize() {
                final Dimension preferredSize = super.getPreferredSize();
                preferredSize.height = (int) Math.max(Math.min(preferredSize.height, maxHeight * getUIScale()), minHeight * getUIScale());
                if (getClientProperty(KEY_IGNORE_WIDTH) != null) {
                    preferredSize.width = 0;
                }
                return preferredSize;
            }
        };
        if (AxiomLaf.isActive()) {
            section.setOpaque(true);
            section.putClientProperty(TABBED_PANE_LEADING_COMPONENT, createTabMenuButton(section));
        }
        return section;
    }

    /**
     * Create the arrow in front of the tabs, which shows a list of all the tabs in the section.
     */
    private static JButton createTabMenuButton(JTabbedPane section) {
        final JButton button = new JButton(UIManager.getIcon("Tree.expandedIcon"));
        button.putClientProperty(BUTTON_TYPE, BUTTON_TYPE_TOOLBAR_BUTTON);
        button.setFocusable(false);
        button.setToolTipText("Show list of tabs");
        button.addActionListener(e -> {
            final JPopupMenu menu = new JPopupMenu();
            for (int i = 0; i < section.getTabCount(); i++) {
                final int index = i;
                final JMenuItem item = new JCheckBoxMenuItem(section.getTitleAt(i), i == section.getSelectedIndex());
                item.addActionListener(e2 -> section.setSelectedIndex(index));
                menu.add(item);
            }
            menu.show(button, 0, button.getHeight());
        });
        return button;
    }

    private static JSplitPane split(Component top, Component bottom, double resizeWeight) {
        final JSplitPane splitPane = new JSplitPane(VERTICAL_SPLIT, top, bottom) {
            @Override
            public Dimension getPreferredSize() {
                final Dimension preferredSize = super.getPreferredSize();
                if (AxiomLaf.isActive()) {
                    // Without icons the tabs need more room
                    preferredSize.width = Math.max(preferredSize.width, Math.round(MIN_COLUMN_WIDTH * getUIScale()) + getInsets().left + getInsets().right);
                }
                return preferredSize;
            }
        };
        splitPane.setResizeWeight(resizeWeight);
        splitPane.setBorder(null);
        return splitPane;
    }

    private static final String KEY_IGNORE_WIDTH = "org.pepsoft.worldpainter.docking.ignoreWidth";
    private static final int MIN_COLUMN_WIDTH = 288, TOOL_SETTINGS_HEIGHT = 235, MAX_BRUSHES_HEIGHT = 200, MAX_DETAILS_HEIGHT = 220;

    private final JTabbedPane[][] sections;
    private final List<DockableFrame> frames = new ArrayList<>();
}
