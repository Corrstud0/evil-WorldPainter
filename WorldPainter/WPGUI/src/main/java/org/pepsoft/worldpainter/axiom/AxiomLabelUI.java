package org.pepsoft.worldpainter.axiom;

import com.formdev.flatlaf.ui.FlatLabelUI;

import javax.swing.*;
import javax.swing.plaf.ComponentUI;
import java.awt.*;
import java.beans.PropertyChangeEvent;

/**
 * Replaces the dark blue which WorldPainter uses for links by a colour that is legible on a dark background.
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
    protected void installDefaults(JLabel label) {
        super.installDefaults(label);
        if (isLinkColour(label.getForeground())) {
            label.setForeground(UIManager.getColor("Component.linkColor"));
        }
    }

    @Override
    public void propertyChange(PropertyChangeEvent event) {
        if ("foreground".equals(event.getPropertyName()) && isLinkColour((Color) event.getNewValue())) {
            // This has to be changed on the label itself, because most links are HTML, which gets its colour from there
            ((JLabel) event.getSource()).setForeground(UIManager.getColor("Component.linkColor"));
        } else {
            super.propertyChange(event);
        }
    }

    private static boolean isLinkColour(Color colour) {
        return (colour != null) && (colour.getBlue() == 255) && (colour.getRed() == 0) && (colour.getGreen() < 64);
    }
}
