package org.pepsoft.worldpainter;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.awt.GridBagConstraints.*;
import static org.pepsoft.util.GUIUtils.getUIScale;

/**
 * A panel with settings in titled groups, with the names of the settings below each other on the left, and what the user can
 * change below each other on the right.
 */
final class SettingsForm extends JPanel {
    SettingsForm() {
        super(new GridBagLayout());
    }

    /**
     * Start a new group.
     */
    SettingsForm section(String title) {
        final GridBagConstraints constraints = createConstraints(0, (row == 0) ? 0 : 4 * GAP);
        constraints.gridwidth = 2;
        constraints.fill = HORIZONTAL;
        constraints.insets.bottom = scale(GAP);
        add(new SectionTitle(title), constraints);
        row++;
        return this;
    }

    /**
     * Add a setting.
     *
     * @param name  The name of the setting, or the button with which it is chosen, or {@code null} for no name.
     * @param parts The components with which it can be changed, and pieces of text to display before, between or after them.
     *              Text fields and lists use all remaining space.
     */
    SettingsForm row(Object name, Object... parts) {
        final List<Component> components = new ArrayList<>();
        if (name != null) {
            final Component label = toComponent(name, getFirstComponent(parts));
            final GridBagConstraints constraints = createConstraints(0, GAP);
            constraints.insets.right = scale(3 * GAP);
            add(label, constraints);
            components.add(label);
        }
        final JPanel panel = createRow(parts);
        final GridBagConstraints constraints = createConstraints(1, GAP);
        constraints.fill = HORIZONTAL;
        constraints.weightx = 1.0;
        add(panel, constraints);
        components.add(panel);
        for (Object part: parts) {
            if (part instanceof Component) {
                rows.put((Component) part, components);
            }
        }
        row++;
        return this;
    }

    /**
     * Add something that needs no name, such as a check box.
     */
    SettingsForm option(Object... parts) {
        return row(null, parts);
    }

    /**
     * Add something that uses the whole width.
     */
    SettingsForm wide(Object... parts) {
        final GridBagConstraints constraints = createConstraints(0, GAP);
        constraints.gridwidth = 2;
        constraints.fill = HORIZONTAL;
        constraints.weightx = 1.0;
        add(createRow(parts), constraints);
        row++;
        return this;
    }

    /**
     * Add an explanation below a setting.
     */
    SettingsForm note(String text) {
        return row(null, createNote(text));
    }

    /**
     * Show or hide the whole row on which a component is.
     */
    void setRowVisible(Component part, boolean visible) {
        rows.get(part).forEach(component -> component.setVisible(visible));
    }

    static JLabel createNote(String text) {
        final JLabel note = new JLabel("<html>" + text + "</html>");
        note.setForeground(UIManager.getColor("TitledBorder.titleColor"));
        return note;
    }

    /**
     * Put things next to each other in columns of the same width, against the top.
     */
    static JPanel columns(Component... columns) {
        final JPanel panel = new JPanel(new GridLayout(1, 0, scale(8 * GAP), 0));
        for (Component column: columns) {
            final JPanel top = new JPanel(new BorderLayout());
            top.add(column, BorderLayout.NORTH);
            panel.add(top);
        }
        return panel;
    }

    /**
     * Put things below each other, against the top, with some space around them.
     */
    static JPanel page(Component... parts) {
        final JPanel panel = new JPanel(new GridBagLayout());
        panel.setBorder(BorderFactory.createEmptyBorder(scale(3 * GAP), scale(3 * GAP), scale(3 * GAP), scale(3 * GAP)));
        final GridBagConstraints constraints = new GridBagConstraints();
        constraints.gridx = 0;
        constraints.fill = HORIZONTAL;
        constraints.anchor = PAGE_START;
        constraints.weightx = 1.0;
        for (int i = 0; i < parts.length; i++) {
            constraints.insets = new Insets((i == 0) ? 0 : scale(4 * GAP), 0, 0, 0);
            constraints.weighty = (i == (parts.length - 1)) ? 1.0 : 0.0;
            panel.add(parts[i], constraints);
        }
        return panel;
    }

    /**
     * The buttons at the bottom of a dialog.
     */
    static JPanel buttons(Component... buttons) {
        final JPanel panel = new JPanel(new FlowLayout(FlowLayout.TRAILING, scale(2 * GAP), 0));
        panel.setBorder(BorderFactory.createEmptyBorder(0, 0, scale(3 * GAP), scale(GAP)));
        for (Component button: buttons) {
            panel.add(button);
        }
        return panel;
    }

    static int scale(int size) {
        return Math.round(size * getUIScale());
    }

    private GridBagConstraints createConstraints(int column, int top) {
        final GridBagConstraints constraints = new GridBagConstraints();
        constraints.gridx = column;
        constraints.gridy = row;
        constraints.anchor = LINE_START;
        constraints.insets = new Insets(scale(top), 0, 0, 0);
        return constraints;
    }

    private static JPanel createRow(Object... parts) {
        final JPanel panel = new JPanel(new GridBagLayout());
        final GridBagConstraints constraints = new GridBagConstraints();
        constraints.gridy = 0;
        constraints.anchor = LINE_START;
        Component previous = getFirstComponent(parts);
        boolean filled = false;
        for (int i = 0; i < parts.length; i++) {
            final Component component = toComponent(parts[i], previous);
            final boolean fill = (component instanceof JTextField) || (component instanceof JScrollPane);
            if (parts[i] instanceof Component) {
                previous = component;
            }
            constraints.insets = new Insets(0, (i == 0) ? 0 : scale(2 * GAP), 0, 0);
            constraints.fill = fill ? HORIZONTAL : NONE;
            constraints.weightx = fill ? 1.0 : 0.0;
            panel.add(component, constraints);
            filled |= fill;
        }
        if (! filled) {
            constraints.insets = new Insets(0, 0, 0, 0);
            constraints.weightx = 1.0;
            panel.add(Box.createHorizontalGlue(), constraints);
        }
        return panel;
    }

    private static Component getFirstComponent(Object... parts) {
        for (Object part: parts) {
            if (part instanceof Component) {
                return (Component) part;
            }
        }
        return null;
    }

    /**
     * @param component The component to which the part belongs if it is text. The text is greyed out together with it.
     */
    private static Component toComponent(Object part, Component component) {
        if (part instanceof Component) {
            return (Component) part;
        }
        final JLabel label = new JLabel((String) part);
        if (component != null) {
            label.setEnabled(component.isEnabled());
            component.addPropertyChangeListener("enabled", event -> label.setEnabled(component.isEnabled()));
        }
        return label;
    }

    private final Map<Component, List<Component>> rows = new HashMap<>();
    private int row;

    private static final int GAP = 3;
    private static final long serialVersionUID = 1L;
}
