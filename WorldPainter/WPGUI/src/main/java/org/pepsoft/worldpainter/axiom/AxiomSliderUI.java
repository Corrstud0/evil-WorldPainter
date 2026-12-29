package org.pepsoft.worldpainter.axiom;

import com.formdev.flatlaf.ui.FlatSliderUI;

import javax.swing.*;
import javax.swing.plaf.ComponentUI;
import java.awt.*;

/**
 * A slider which is a filled box with a rectangular grab handle inside it.
 */
public class AxiomSliderUI extends FlatSliderUI {
    @SuppressWarnings("unused") // Invoked by Swing
    public static ComponentUI createUI(JComponent c) {
        return new AxiomSliderUI();
    }

    @Override
    public void paintTrack(Graphics g) {
        g.setColor(slider.isEnabled() ? getTrackColor() : disabledTrackColor);
        if (slider.getOrientation() == JSlider.HORIZONTAL) {
            // The thumb is centred on the ends of the track, so make the box half a thumb larger on either side
            g.fillRect(trackRect.x - thumbRect.width / 2, thumbRect.y, trackRect.width + thumbRect.width, thumbRect.height);
        } else {
            g.fillRect(thumbRect.x, trackRect.y - thumbRect.height / 2, thumbRect.width, trackRect.height + thumbRect.height);
        }
    }

    @Override
    public void paintThumb(Graphics g) {
        final Color colour = getThumbColor();
        g.setColor(stateColor(slider, thumbHover, thumbPressed, colour, disabledThumbColor, null, hoverThumbColor, pressedThumbColor));
        g.fillRect(thumbRect.x + 2, thumbRect.y + 2, thumbRect.width - 4, thumbRect.height - 4);
    }

    @Override
    public void paintFocus(Graphics g) {
        // Do nothing
    }
}
