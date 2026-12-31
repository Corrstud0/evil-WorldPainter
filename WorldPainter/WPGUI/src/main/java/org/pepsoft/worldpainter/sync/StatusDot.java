package org.pepsoft.worldpainter.sync;

import javax.swing.*;
import java.awt.*;

import static org.pepsoft.util.GUIUtils.getUIScale;

/**
 * A dot of which the colour shows whether a server can be used.
 */
public final class StatusDot implements Icon {
    /**
     * @param status The status of the server, or {@code null} if it is not known yet.
     */
    public StatusDot(ServerStatus status) {
        colour = (status == null) ? UNKNOWN : (status.isOnline() ? ONLINE : PROBLEM);
    }

    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
        final Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(colour);
            g2.fillOval(x, y, getIconWidth(), getIconHeight());
        } finally {
            g2.dispose();
        }
    }

    @Override
    public int getIconWidth() {
        return Math.round(8 * getUIScale());
    }

    @Override
    public int getIconHeight() {
        return getIconWidth();
    }

    private final Color colour;

    public static final Color PROBLEM = new Color(0xe0705a);
    private static final Color ONLINE = new Color(0x5fd068), UNKNOWN = new Color(0x808890);
}
