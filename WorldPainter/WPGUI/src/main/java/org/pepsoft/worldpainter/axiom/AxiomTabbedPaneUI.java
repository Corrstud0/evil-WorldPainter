package org.pepsoft.worldpainter.axiom;

import com.formdev.flatlaf.ui.FlatTabbedPaneUI;
import com.formdev.flatlaf.util.UIScale;

import javax.swing.*;
import javax.swing.plaf.ComponentUI;
import java.awt.*;
import java.awt.geom.Path2D;

/**
 * Paints tabs of which the top corners are rounded.
 */
public class AxiomTabbedPaneUI extends FlatTabbedPaneUI {
    @SuppressWarnings("unused") // Invoked by Swing
    public static ComponentUI createUI(JComponent c) {
        return new AxiomTabbedPaneUI();
    }

    @Override
    protected void paintTabBackground(Graphics g, int tabPlacement, int tabIndex, int x, int y, int w, int h, boolean isSelected) {
        if (tabPlacement != TOP) {
            super.paintTabBackground(g, tabPlacement, tabIndex, x, y, w, h, isSelected);
            return;
        }
        final Color background = getTabBackground(tabPlacement, tabIndex, isSelected);
        if (background.equals(tabPane.getBackground())) {
            return;
        }
        final Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(background);
            final float radius = UIScale.scale(4f);
            final Path2D shape = new Path2D.Float();
            shape.moveTo(x, y + h);
            shape.lineTo(x, y + radius);
            shape.quadTo(x, y, x + radius, y);
            shape.lineTo(x + w - radius, y);
            shape.quadTo(x + w, y, x + w, y + radius);
            shape.lineTo(x + w, y + h);
            shape.closePath();
            g2.fill(shape);
        } finally {
            g2.dispose();
        }
    }
}
