package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.WorldPainter;
import org.pepsoft.worldpainter.operations.Symmetry.Mode;

import javax.swing.*;
import java.awt.*;

import static org.pepsoft.worldpainter.Constants.TILE_SIZE;

/**
 * A tool for choosing where the mirror(s) should be for {@link Symmetry painting symmetrically}.
 */
public class SetSymmetry extends MouseOrTabletOperation {
    public SetSymmetry(WorldPainter view) {
        super("Symmetry", "Do the same on the other side with the painting and shaping tools", view, "operation.setSymmetry", "symmetry");
    }

    @Override
    public JPanel getOptionsPanel() {
        return optionsPanel;
    }

    @Override
    protected void tick(int centreX, int centreY, boolean inverse, boolean first, float dynamicLevel) {
        if (inverse) {
            symmetry.setEnabled(false);
        } else {
            symmetry.setCentre(centreX, centreY, symmetry.isBetweenBlocks());
            symmetry.setEnabled(true);
        }
    }

    /** Turn it on or off. The first time the centre will be the middle of the map. */
    public static void setEnabled(boolean enabled, Dimension dimension) {
        final Symmetry symmetry = Symmetry.getInstance();
        if (enabled && (! symmetry.isEnabled()) && (dimension != null) && (! dimension.isTilePresent(Math.floorDiv(symmetry.getCentre().x, TILE_SIZE), Math.floorDiv(symmetry.getCentre().y, TILE_SIZE)))) {
            moveToMiddle(dimension);
        }
        symmetry.setEnabled(enabled);
    }

    public static void moveToMiddle(Dimension dimension) {
        // This is the corner between four blocks, because the size of a map is always even
        Symmetry.getInstance().setCentre((dimension.getLowestX() + dimension.getHighestX() + 1) * TILE_SIZE / 2, (dimension.getLowestY() + dimension.getHighestY() + 1) * TILE_SIZE / 2, true);
    }

    private void showSettings() {
        updating = true;
        try {
            enabledCheckBox.setSelected(symmetry.isEnabled());
            modeComboBox.setSelectedItem(symmetry.getMode());
            final Point centre = symmetry.getCentre();
            xSpinner.setValue(centre.x);
            ySpinner.setValue(centre.y);
            betweenCheckBox.setSelected(symmetry.isBetweenBlocks());
        } finally {
            updating = false;
        }
    }

    private void settingsChanged() {
        if (! updating) {
            symmetry.setCentre((Integer) xSpinner.getValue(), (Integer) ySpinner.getValue(), betweenCheckBox.isSelected());
        }
    }

    private final Symmetry symmetry = Symmetry.getInstance();
    private boolean updating;
    private final JCheckBox enabledCheckBox = new JCheckBox("On"), betweenCheckBox = new JCheckBox("Between blocks");
    private final JComboBox<Mode> modeComboBox = new JComboBox<>(Mode.values());
    private final JSpinner xSpinner = createSpinner(), ySpinner = createSpinner();
    private final JButton middleButton = new JButton("Middle of the Map");
    private final JPanel optionsPanel = new StandardOptionsPanel("Symmetry", "<ul><li>Left-click where the centre should be\n" +
            "<li>Right-click to turn it off\n" +
            "<li>Then choose another tool. What you do is repeated on the other side\n" +
            "</ul>") {
        @Override
        protected void addAdditionalComponents(GridBagConstraints constraints) {
            modeComboBox.setToolTipText("Where everything should be repeated");
            betweenCheckBox.setToolTipText("Put the centre on the edge between blocks, so that the middle is two blocks wide. Otherwise it is one block wide");
            middleButton.setToolTipText("Put the centre in the middle of the map");
            enabledCheckBox.addActionListener(e -> SetSymmetry.setEnabled(enabledCheckBox.isSelected(), getDimension()));
            modeComboBox.addActionListener(e -> {
                if (! updating) {
                    symmetry.setMode((Mode) modeComboBox.getSelectedItem());
                    SetSymmetry.setEnabled(true, getDimension());
                }
            });
            xSpinner.addChangeListener(e -> settingsChanged());
            ySpinner.addChangeListener(e -> settingsChanged());
            betweenCheckBox.addActionListener(e -> settingsChanged());
            middleButton.addActionListener(e -> {
                if (getDimension() != null) {
                    moveToMiddle(getDimension());
                    symmetry.setEnabled(true);
                }
            });
            add(enabledCheckBox, constraints);
            add(modeComboBox, constraints);
            addSetting("Centre X:", xSpinner, constraints);
            addSetting("Centre Z:", ySpinner, constraints);
            add(betweenCheckBox, constraints);
            add(middleButton, constraints);
            symmetry.addListener(SetSymmetry.this::showSettings);
            showSettings();
        }

        private void addSetting(String name, JSpinner spinner, GridBagConstraints constraints) {
            final JPanel panel = new JPanel(new BorderLayout(4, 0));
            panel.setOpaque(false);
            final JLabel label = new JLabel(name);
            label.setLabelFor(spinner);
            panel.add(label, BorderLayout.CENTER);
            panel.add(spinner, BorderLayout.LINE_END);
            add(panel, constraints);
        }
    };

    private static JSpinner createSpinner() {
        final JSpinner spinner = new JSpinner(new SpinnerNumberModel(0, -30000000, 30000000, 1));
        final JSpinner.NumberEditor editor = new JSpinner.NumberEditor(spinner, "0");
        editor.getTextField().setColumns(6);
        spinner.setEditor(editor);
        return spinner;
    }
}
