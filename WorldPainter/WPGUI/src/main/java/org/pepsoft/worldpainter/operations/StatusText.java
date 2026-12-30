package org.pepsoft.worldpainter.operations;

import javax.swing.*;
import java.awt.*;

/**
 * A text of more than one line for the settings of a tool, which changes while the tool is being used. It never makes the
 * panel larger, because then the map would move while the user is pointing at something.
 */
final class StatusText extends JTextArea {
    /**
     * @param rows The number of lines for which there should be room.
     */
    StatusText(int rows) {
        super(rows, 1);
        setEditable(false);
        setFocusable(false);
        setOpaque(false);
        setBorder(null);
        setLineWrap(true);
        setWrapStyleWord(true);
        setFont(new JCheckBox().getFont());
    }

    @Override
    public Dimension getPreferredSize() {
        // By default it wants to stay as wide as it has ever been
        return new Dimension(1, getRows() * getRowHeight());
    }

    @Override
    public Dimension getMinimumSize() {
        return getPreferredSize();
    }

    private static final long serialVersionUID = 1L;
}
