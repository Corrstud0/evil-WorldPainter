package org.pepsoft.worldpainter;

import javax.swing.*;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;

import static java.awt.RenderingHints.*;
import static org.pepsoft.util.GUIUtils.getUIScale;

/**
 * A button for a toolbar that opens a menu below it.
 */
final class DropDownButton extends JButton {
    DropDownButton(Icon icon, String toolTipText, JPopupMenu menu) {
        super(new IconWithArrow(icon));
        setToolTipText(toolTipText);
        menu.addPopupMenuListener(new PopupMenuListener() {
            @Override
            public void popupMenuWillBecomeInvisible(PopupMenuEvent event) {
                closed = EventQueue.getMostRecentEventTime();
            }

            @Override public void popupMenuWillBecomeVisible(PopupMenuEvent event) {}
            @Override public void popupMenuCanceled(PopupMenuEvent event) {}
        });
        // Pressing the button while the menu is open already closes the menu, so don't open it again when it is released
        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                justClosed = (event.getWhen() == closed);
            }
        });
        addActionListener(event -> {
            if (! justClosed) {
                menu.show(this, 0, getHeight());
            }
            justClosed = false;
        });
    }

    private long closed = -1;
    private boolean justClosed;

    private static final long serialVersionUID = 1L;

    private static final class IconWithArrow implements Icon {
        IconWithArrow(Icon icon) {
            this.icon = icon;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            icon.paintIcon(c, g, x, y);
            final float scale = getUIScale(), left = x + icon.getIconWidth() + 3 * scale, middle = y + getIconHeight() / 2f;
            final Path2D arrow = new Path2D.Float();
            arrow.moveTo(left, middle - 1.25f * scale);
            arrow.lineTo(left + 2.5f * scale, middle + 1.25f * scale);
            arrow.lineTo(left + 5 * scale, middle - 1.25f * scale);
            final Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(KEY_ANTIALIASING, VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(KEY_STROKE_CONTROL, VALUE_STROKE_PURE);
                g2.setStroke(new BasicStroke(1.25f * scale, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.setColor(c.getForeground());
                g2.draw(arrow);
            } finally {
                g2.dispose();
            }
        }

        @Override
        public int getIconWidth() {
            return icon.getIconWidth() + Math.round(8 * getUIScale());
        }

        @Override
        public int getIconHeight() {
            return icon.getIconHeight();
        }

        private final Icon icon;
    }
}
