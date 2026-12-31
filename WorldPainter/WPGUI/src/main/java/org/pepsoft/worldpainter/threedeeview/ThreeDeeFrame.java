package org.pepsoft.worldpainter.threedeeview;

import org.pepsoft.util.SystemUtils;
import org.pepsoft.worldpainter.App;

import javax.swing.*;
import java.awt.*;

import static org.pepsoft.util.GUIUtils.scaleToUI;
import static org.pepsoft.worldpainter.util.LayoutUtils.setDefaultSizeAndLocation;

/**
 * The window of the 3D view, if that is not shown inside the main window.
 *
 * @author pepijn
 */
public class ThreeDeeFrame extends JFrame {
    /**
     * @param toolPanel The tools to show next to the view if necessary.
     * @param viewTabs  The tabs to show above it.
     * @param screen    The screen to fill completely, or {@code null} for a normal window.
     */
    public ThreeDeeFrame(ThreeDeePanel panel, Component toolPanel, Component viewTabs, GraphicsConfiguration screen) throws HeadlessException {
        super("WorldPainter - 3D View", screen);
        this.screen = screen;
        setIconImage(App.ICON);
        this.toolPanel = new JScrollPane(toolPanel, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        this.toolPanel.setBorder(null);
        this.toolPanel.setVisible(false);
        getContentPane().add(this.toolPanel, BorderLayout.WEST);
        getContentPane().add(panel, BorderLayout.CENTER);
        getContentPane().add(viewTabs, BorderLayout.NORTH);

        if (screen != null) {
            setUndecorated(true);
            setBounds(screen.getBounds());
            return;
        }
        setSize(800, 600);
        scaleToUI(this);
        setDefaultSizeAndLocation(this, 60);
    }

    public boolean isFullScreen() {
        return screen != null;
    }

    @Override
    public void setVisible(boolean visible) {
        // On Windows a window without borders of this size already hides the task bar. The full screen mode of Java would be
        // exclusive there, which causes problems with menus and other windows
        if ((screen != null) && (! SystemUtils.isWindows())) {
            final GraphicsDevice device = screen.getDevice();
            if (visible && (! isVisible())) {
                device.setFullScreenWindow(this);
            } else if ((! visible) && (device.getFullScreenWindow() == this)) {
                device.setFullScreenWindow(null);
            }
        }
        super.setVisible(visible);
    }

    public boolean isToolPanelVisible() {
        return toolPanel.isVisible();
    }

    public void setToolPanelVisible(boolean visible) {
        if (visible != toolPanel.isVisible()) {
            toolPanel.setVisible(visible);
            getContentPane().validate();
        }
    }

    private final JScrollPane toolPanel;
    private final GraphicsConfiguration screen;

    private static final long serialVersionUID = 1L;
}
