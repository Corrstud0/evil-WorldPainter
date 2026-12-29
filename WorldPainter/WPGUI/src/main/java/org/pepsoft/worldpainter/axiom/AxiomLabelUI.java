package org.pepsoft.worldpainter.axiom;

import com.formdev.flatlaf.ui.FlatLabelUI;
import com.formdev.flatlaf.ui.FlatUIUtils;

import javax.swing.*;
import javax.swing.plaf.ComponentUI;
import java.awt.*;

/**
 * Paints the dark blue which WorldPainter uses for links in a colour that is legible on a dark background.
 */
public class AxiomLabelUI extends FlatLabelUI {
    public AxiomLabelUI() {
        super(false);
    }

    @SuppressWarnings("unused") // Invoked by Swing
    public static ComponentUI createUI(JComponent c) {
        return new AxiomLabelUI();
    }

    @Override
    protected void paintEnabledText(JLabel label, Graphics g, String text, int textX, int textY) {
        final Color foreground = label.getForeground();
        if ((foreground != null) && (foreground.getBlue() == 255) && (foreground.getRed() == 0) && (foreground.getGreen() < 64)) {
            g.setColor(UIManager.getColor("Component.linkColor"));
            FlatUIUtils.drawStringUnderlineCharAt(label, g, text, -1, textX, textY);
        } else {
            super.paintEnabledText(label, g, text, textX, textY);
        }
    }
}
