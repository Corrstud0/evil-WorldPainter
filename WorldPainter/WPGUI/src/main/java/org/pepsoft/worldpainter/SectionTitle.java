package org.pepsoft.worldpainter;

import javax.swing.*;
import java.awt.*;

import static org.pepsoft.util.GUIUtils.getUIScale;

/**
 * A title above a group of things, with a line on either side of it.
 */
final class SectionTitle extends JLabel {
    SectionTitle(String title) {
        super(title);
        setForeground(UIManager.getColor("TitledBorder.titleColor"));
        setBorder(BorderFactory.createEmptyBorder(0, Math.round((LINE + GAP) * getUIScale()), 0, 0));
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        final int thickness = Math.max(Math.round(getUIScale()), 1), y = (getHeight() - thickness) / 2, gap = Math.round(GAP * getUIScale());
        final int start = getInsets().left + getFontMetrics(getFont()).stringWidth(getText()) + gap;
        g.setColor(LINE_COLOUR);
        g.fillRect(0, y, getInsets().left - gap, thickness);
        if (start < getWidth()) {
            g.fillRect(start, y, getWidth() - start, thickness);
        }
    }

    private static final int LINE = 10, GAP = 5;
    private static final Color LINE_COLOUR = new Color(0x3a3a42);
    private static final long serialVersionUID = 1L;
}
