package org.pepsoft.worldpainter;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;

import static org.pepsoft.util.GUIUtils.getUIScale;

/**
 * A round compass which shows where the north is.
 */
public final class Compass implements Icon {
    /**
     * @param angle Where the north is, in radians clockwise from the top of the screen.
     */
    public Compass(double angle) {
        this.angle = angle;
    }

    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
        final Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            final float size = 18 * getUIScale();
            g2.translate(x + size * RADIUS, y + size * RADIUS);
            g2.setColor(BACKGROUND);
            g2.fillOval(Math.round(-size * RADIUS), Math.round(-size * RADIUS), Math.round(size * RADIUS * 2), Math.round(size * RADIUS * 2));
            final AffineTransform transform = g2.getTransform();
            g2.rotate(angle);
            final Path2D needle = new Path2D.Float();
            needle.moveTo(0, -size * 0.7);
            needle.lineTo(size * 0.35, size * 0.7);
            needle.lineTo(0, size * 0.4);
            needle.lineTo(-size * 0.35, size * 0.7);
            needle.closePath();
            g2.setColor(Color.WHITE);
            g2.fill(needle);
            g2.setTransform(transform);
            g2.setFont(c.getFont().deriveFont(Font.BOLD, size * 0.55f));
            final FontMetrics metrics = g2.getFontMetrics();
            final double textX = Math.sin(angle) * size, textY = -Math.cos(angle) * size;
            g2.drawString("N", (float) textX - metrics.stringWidth("N") / 2f, (float) textY + metrics.getAscent() / 2f - 1);
        } finally {
            g2.dispose();
        }
    }

    @Override
    public int getIconWidth() {
        return Math.round(18 * getUIScale() * RADIUS * 2);
    }

    @Override
    public int getIconHeight() {
        return getIconWidth();
    }

    private final double angle;

    /** The background of things that are shown on top of a map. */
    static final Color BACKGROUND = new Color(0x90000000, true);

    private static final float RADIUS = 1.3f;
}
