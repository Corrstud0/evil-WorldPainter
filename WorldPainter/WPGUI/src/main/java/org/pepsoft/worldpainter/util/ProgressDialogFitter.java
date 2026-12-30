package org.pepsoft.worldpainter.util;

import org.pepsoft.util.swing.ProgressDialog;

import javax.swing.*;
import java.awt.*;
import java.awt.event.WindowEvent;

/**
 * Makes progress dialogs wide enough for their messages. They are laid out before there is a message, and by themselves
 * don't grow. A long message would then push the end of the progress bar and the Cancel button out of the dialog.
 */
public final class ProgressDialogFitter {
    private ProgressDialogFitter() {
        // Prevent instantiation
    }

    /**
     * Start doing this for all progress dialogs that are opened from now on.
     */
    public static void install() {
        Toolkit.getDefaultToolkit().addAWTEventListener(event -> {
            if ((event.getID() == WindowEvent.WINDOW_OPENED) && (event.getSource() instanceof ProgressDialog)) {
                final ProgressDialog<?> dialog = (ProgressDialog<?>) event.getSource();
                prepareLabels(dialog, dialog.getContentPane());
                fit(dialog);
            }
        }, AWTEvent.WINDOW_EVENT_MASK);
    }

    private static void prepareLabels(ProgressDialog<?> dialog, Container container) {
        for (Component component: container.getComponents()) {
            if (component instanceof JLabel) {
                // If a message is too long even for the widest dialog, shorten it instead of moving everything else
                component.setMinimumSize(new Dimension(0, 0));
                // Do it later, because the label reports the change before it adjusts its size
                component.addPropertyChangeListener("text", event -> SwingUtilities.invokeLater(() -> fit(dialog)));
            } else if (component instanceof Container) {
                prepareLabels(dialog, (Container) component);
            }
        }
    }

    private static void fit(ProgressDialog<?> dialog) {
        final Rectangle screen = dialog.getGraphicsConfiguration().getBounds();
        final int width = Math.min(dialog.getPreferredSize().width, screen.width * 3 / 4);
        // Never make it narrower, so that it doesn't keep changing
        if (width > dialog.getWidth()) {
            final int x = dialog.getX() - (width - dialog.getWidth()) / 2;
            dialog.setBounds(Math.max(screen.x, Math.min(x, screen.x + screen.width - width)), dialog.getY(), width, dialog.getHeight());
        }
        dialog.validate();
    }
}
