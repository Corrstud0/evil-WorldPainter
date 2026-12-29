package org.pepsoft.worldpainter.docking;

import org.pepsoft.worldpainter.axiom.AxiomLaf;

import javax.swing.*;
import java.awt.*;

/**
 * A titled panel which is shown as a tab at a fixed place in the main window.
 */
public class DockableFrame extends JPanel {
    public DockableFrame(String key, String title, int side, int index) {
        super(new BorderLayout());
        this.key = key;
        this.title = title;
        this.side = side;
        this.index = index;
    }

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        this.key = key;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
        final JTabbedPane tabs = tabbedPane();
        if (tabs != null) {
            tabs.setTitleAt(tabs.indexOfComponent(this), title);
        }
    }

    public Icon getFrameIcon() {
        return frameIcon;
    }

    public void setFrameIcon(Icon frameIcon) {
        this.frameIcon = frameIcon;
        final JTabbedPane tabs = tabbedPane();
        if ((tabs != null) && (! AxiomLaf.isActive())) {
            tabs.setIconAt(tabs.indexOfComponent(this), frameIcon);
        }
    }

    int getSide() {
        return side;
    }

    int getIndex() {
        return index;
    }

    void setPosition(int side, int index) {
        this.side = side;
        this.index = index;
    }

    private JTabbedPane tabbedPane() {
        return (getParent() instanceof JTabbedPane) ? (JTabbedPane) getParent() : null;
    }

    private String key, title;
    private int side, index;
    private Icon frameIcon;
}
