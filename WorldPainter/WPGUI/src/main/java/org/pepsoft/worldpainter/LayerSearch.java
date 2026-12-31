package org.pepsoft.worldpainter;

import org.pepsoft.worldpainter.layers.CustomLayer;
import org.pepsoft.worldpainter.palettes.Palette;
import org.pepsoft.worldpainter.util.LayoutUtils;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.pepsoft.util.GUIUtils.getUIScale;

/**
 * A field above the list of layers in which part of the name of a layer can be typed to show only the layers which match.
 * Custom layers, which are on other tabs, are listed below the others.
 */
final class LayerSearch extends JPanel {
    /**
     * @param palettes The palettes with custom layers.
     * @param opener   Invoked when the user chooses a custom layer.
     */
    LayerSearch(Supplier<List<Palette>> palettes, Consumer<CustomLayer> opener) {
        super(new GridBagLayout());
        this.palettes = palettes;
        this.opener = opener;
        final int gap = Math.round(3 * getUIScale());
        setBorder(BorderFactory.createEmptyBorder(gap, 2, gap, gap));
        final GridBagConstraints constraints = new GridBagConstraints();
        constraints.insets = new Insets(1, 1, 1, 1);
        add(LayoutUtils.createColumnTitle("show_layer", "Show or hide a layer"), constraints);
        add(LayoutUtils.createColumnTitle("solo_layer", "Show only this layer"), constraints);
        constraints.weightx = 1.0;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        add(field, constraints);

        field.putClientProperty("JTextField.placeholderText", "Search layers");
        field.putClientProperty("JTextField.showClearButton", true);
        field.setToolTipText("Type part of the name of a layer. Enter selects the first one, Esc shows all layers again");
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                update();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                update();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                // Do nothing
            }
        });
        field.addActionListener(e -> selectFirst());
        field.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "clear");
        field.getActionMap().put("clear", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                clear();
                KeyboardFocusManager.getCurrentKeyboardFocusManager().clearFocusOwner();
            }

            private static final long serialVersionUID = 1L;
        });
        otherLayers.setVisible(false);
    }

    /**
     * Add a row of the list of layers.
     */
    void addRow(String name, List<Component> components) {
        rows.add(new Row(name, components));
    }

    /**
     * Show all layers again.
     */
    void clear() {
        field.setText("");
    }

    /**
     * Get the part that has to be placed below the list of layers.
     */
    JComponent getOtherLayers() {
        return otherLayers;
    }

    /**
     * Update the list for what has been typed.
     */
    private void update() {
        final String text = field.getText().trim().toLowerCase(Locale.ROOT);
        boolean found = false;
        for (Row row: rows) {
            final boolean matches = matches(row.name, text);
            row.components.forEach(component -> component.setVisible(matches));
            found |= matches;
        }
        otherLayers.removeAll();
        final GridBagConstraints constraints = new GridBagConstraints();
        constraints.insets = new Insets(1, 1, 1, 1);
        constraints.fill = GridBagConstraints.HORIZONTAL;
        if (! text.isEmpty()) {
            for (Palette palette: palettes.get()) {
                for (CustomLayer layer: palette.getLayers()) {
                    if (matches(layer.getName(), text)) {
                        final JButton button = new JButton(layer.getName() + "  (" + palette.getName() + ")");
                        button.setHorizontalAlignment(SwingConstants.LEADING);
                        button.setMargin(App.LAYER_BUTTON_INSETS);
                        if (layer.getIcon() != null) {
                            button.setIcon(App.createLayerIcon(layer));
                        }
                        button.setToolTipText("Select this layer on the tab " + palette.getName());
                        button.addActionListener(e -> {
                            clear();
                            opener.accept(layer);
                        });
                        LayoutUtils.addRowOfComponents(otherLayers, constraints, List.of(button));
                        found = true;
                    }
                }
            }
            if (! found) {
                final JLabel label = new JLabel("No layer with this name");
                label.setEnabled(false);
                LayoutUtils.addRowOfComponents(otherLayers, constraints, List.of(label));
            }
        }
        otherLayers.setVisible(otherLayers.getComponentCount() > 0);
        otherLayers.revalidate();
        otherLayers.repaint();
    }

    private void selectFirst() {
        if (field.getText().trim().isEmpty()) {
            return;
        }
        for (Row row: rows) {
            final Component control = row.components.get(row.components.size() - 1);
            if (control.isVisible() && control.isEnabled() && (control instanceof JToggleButton)) {
                ((JToggleButton) control).setSelected(true);
                return;
            }
        }
        if ((otherLayers.getComponentCount() > 0) && (otherLayers.getComponent(0) instanceof JButton)) {
            ((JButton) otherLayers.getComponent(0)).doClick();
        }
    }

    private static boolean matches(String name, String text) {
        return name.toLowerCase(Locale.ROOT).contains(text);
    }

    private final JTextField field = new JTextField() {
        @Override
        protected boolean processKeyBinding(KeyStroke keyStroke, KeyEvent event, int condition, boolean pressed) {
            // Keep everything that is typed from the shortcuts of the window, which would for example select a tool
            return super.processKeyBinding(keyStroke, event, condition, pressed) || (condition == WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
        }
    };
    private final JPanel otherLayers = new JPanel(new GridBagLayout());
    private final List<Row> rows = new ArrayList<>();
    private final Supplier<List<Palette>> palettes;
    private final Consumer<CustomLayer> opener;

    private static final long serialVersionUID = 1L;

    private static final class Row {
        Row(String name, List<Component> components) {
            this.name = name;
            this.components = components;
        }

        final String name;
        final List<Component> components;
    }
}
