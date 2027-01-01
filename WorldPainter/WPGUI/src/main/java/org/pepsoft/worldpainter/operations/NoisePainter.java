package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.*;
import org.pepsoft.worldpainter.Dimension;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.awt.*;
import java.beans.PropertyVetoException;
import java.io.IOException;
import java.util.List;
import java.util.Random;
import java.util.prefs.Preferences;

import static org.pepsoft.util.swing.MessageUtils.beepAndShowError;

/**
 * Paints the ground with a noise pattern of several blocks. The pattern is a custom terrain of the world, so that it is
 * exported and can be painted with the other tools too.
 */
public class NoisePainter extends AbstractBrushOperation {
    public NoisePainter(WorldPainter view) {
        super("Noise Painter", "Paint the ground with a natural looking mix of blocks", view, 100, "operation.noisePainter");
        presetComboBox.addActionListener(event -> presetChanged());
    }

    @Override
    public JPanel getOptionsPanel() {
        return optionsPanel;
    }

    @Override
    protected void activate() throws PropertyVetoException {
        super.activate();
        showPresets(preferences.get(PREFERENCE_PRESET, null));
    }

    @Override
    public boolean isSymmetrySupported() {
        return true;
    }

    @Override
    protected void tick(int centreX, int centreY, boolean inverse, boolean first, float dynamicLevel) {
        final Dimension dimension = getDimension();
        if (dimension == null) {
            // Probably some kind of race condition
            return;
        }
        if (first) {
            terrain = inverse ? null : findTerrain();
        }
        if ((! inverse) && (terrain == null)) {
            return;
        }
        final int radius = getEffectiveRadius();
        dimension.setEventsInhibited(true);
        try {
            for (int x = centreX - radius; x <= centreX + radius; x++) {
                for (int y = centreY - radius; y <= centreY + radius; y++) {
                    // Paint the whole brush, except for a narrow soft edge
                    final float strength = dynamicLevel * getFullStrength(centreX, centreY, x, y) * 6;
                    if ((strength <= 0.0f) || ((strength < 1.0f) && (random.nextFloat() >= strength))) {
                        continue;
                    }
                    if (inverse) {
                        dimension.applyTheme(x, y);
                    } else if (dimension.getTerrainAt(x, y) != terrain) {
                        dimension.setTerrainAt(x, y, terrain);
                    }
                }
            }
        } finally {
            dimension.setEventsInhibited(false);
        }
    }

    /** Get the custom terrain that looks like the current preset, and add it to the world if there isn't one yet. */
    private Terrain findTerrain() {
        final NoisePreset preset = (NoisePreset) presetComboBox.getSelectedItem();
        if (preset == null) {
            Toolkit.getDefaultToolkit().beep();
            statusText.setText("Make or import a preset first.");
            return null;
        }
        final Terrain terrain = findTerrain(preset);
        if (terrain == null) {
            Toolkit.getDefaultToolkit().beep();
            statusText.setText(NO_ROOM);
        }
        return terrain;
    }

    /**
     * Get the custom terrain that looks like a preset, and add it to the world if there isn't one yet.
     *
     * @return The terrain, or {@code null} if there is no room for it.
     */
    static Terrain findTerrain(NoisePreset preset) {
        for (int i = 0; i < Terrain.CUSTOM_TERRAIN_COUNT; i++) {
            if (Terrain.isCustomMaterialConfigured(i) && preset.isSameAs(Terrain.getCustomMaterial(i))) {
                return Terrain.getCustomTerrain(i);
            }
        }
        return App.getInstance().addCustomTerrain(preset.toMaterial());
    }

    private void showPresets(String selectedName) {
        final List<NoisePreset> presets = NoisePresets.getAll();
        final DefaultComboBoxModel<NoisePreset> model = new DefaultComboBoxModel<>(presets.toArray(new NoisePreset[0]));
        presets.stream().filter(preset -> preset.name.equalsIgnoreCase(selectedName)).findFirst().ifPresent(model::setSelectedItem);
        presetComboBox.setModel(model);
        presetChanged();
    }

    private void presetChanged() {
        final NoisePreset preset = (NoisePreset) presetComboBox.getSelectedItem();
        preview.setPreset(preset);
        presetComboBox.setEnabled(preset != null);
        editButton.setEnabled(preset != null);
        deleteButton.setEnabled(preset != null);
        statusText.setText((preset != null) ? "" : "You have no presets yet.");
        if (preset != null) {
            preferences.put(PREFERENCE_PRESET, preset.name.substring(0, Math.min(preset.name.length(), Preferences.MAX_VALUE_LENGTH)));
        }
    }

    private void editPreset(NoisePreset preset) {
        final App app = App.getInstance();
        final World2 world = app.getWorld();
        if (world == null) {
            Toolkit.getDefaultToolkit().beep();
            return;
        }
        final NoisePresetDialog dialog = new NoisePresetDialog(app, world.getPlatform(), world.isExtendedBlockIds(), preset);
        dialog.setVisible(true);
        if (dialog.isCancelled()) {
            return;
        }
        final NoisePreset newPreset = dialog.getPreset();
        if (((preset == null) || (! newPreset.name.equalsIgnoreCase(preset.name)))
                && NoisePresets.getAll().stream().anyMatch(existing -> existing.name.equalsIgnoreCase(newPreset.name))
                && (JOptionPane.showConfirmDialog(app, "There already is a preset with the name \"" + newPreset + "\".\nDo you want to replace it?", "Replace Preset", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION)) {
            return;
        }
        try {
            NoisePresets.save(newPreset, (preset != null) ? preset.name : null);
        } catch (IOException e) {
            logger.error("Could not save noise preset {}", newPreset, e);
            beepAndShowError(app, "The preset could not be saved.\n" + e.getMessage(), "Not Saved");
        }
        showPresets(newPreset.name);
    }

    private void importPresets() {
        final AxiomPresetsDialog dialog = new AxiomPresetsDialog(App.getInstance());
        dialog.setVisible(true);
        if ((! dialog.isCancelled()) && (! dialog.getImportedPresets().isEmpty())) {
            final int count = dialog.getImportedPresets().size();
            showPresets(dialog.getImportedPresets().get(0).name);
            statusText.setText((count == 1) ? "1 preset imported." : (count + " presets imported."));
        }
    }

    private void deletePreset() {
        final NoisePreset preset = (NoisePreset) presetComboBox.getSelectedItem();
        final App app = App.getInstance();
        if (JOptionPane.showConfirmDialog(app, "Do you want to delete the preset \"" + preset + "\"?\nWhat you have painted with it stays as it is.", "Delete Preset", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) {
            try {
                NoisePresets.delete(preset);
            } catch (IOException e) {
                logger.error("Could not delete noise preset {}", preset, e);
                beepAndShowError(app, "The preset could not be deleted.\n" + e.getMessage(), "Not Deleted");
            }
            showPresets(null);
        }
    }

    private static JButton createButton(String text, String toolTip, Runnable action) {
        final JButton button = new JButton(text);
        button.setToolTipText(toolTip);
        button.addActionListener(event -> action.run());
        return button;
    }

    private final JComboBox<NoisePreset> presetComboBox = new JComboBox<>();
    private final NoisePreview preview = new NoisePreview(1, 30);
    private final JButton editButton = createButton("Edit...", "Change the pattern and blocks of this preset. What you have already painted stays as it is", () -> editPreset((NoisePreset) presetComboBox.getSelectedItem()));
    private final JButton newButton = createButton("New...", "Make a new preset", () -> editPreset(null));
    private final JButton importButton = createButton("Import...", "Import presets of the Noise Painter of the Axiom mod", this::importPresets);
    private final JButton deleteButton = createButton("Delete", "Delete this preset", this::deletePreset);
    private final StatusText statusText = new StatusText(2);
    private final JPanel optionsPanel = new StandardOptionsPanel("Noise Painter", "<ul><li>Left-click to paint the pattern<li>Right-click to go back to the theme</ul>") {
        @Override
        protected void addAdditionalComponents(GridBagConstraints constraints) {
            // Long names should not make the panel wider
            presetComboBox.setPreferredSize(new java.awt.Dimension(1, presetComboBox.getPreferredSize().height));
            add(presetComboBox, constraints);
            add(preview, constraints);
            final JPanel buttons = new JPanel(new GridLayout(0, 2, 4, 4));
            buttons.setOpaque(false);
            buttons.add(editButton);
            buttons.add(newButton);
            buttons.add(importButton);
            buttons.add(deleteButton);
            add(buttons, constraints);
            add(statusText, constraints);
        }
    };
    private final Random random = new Random();
    private Terrain terrain;

    static final String NO_ROOM = "All " + Terrain.CUSTOM_TERRAIN_COUNT + " custom terrains of this world are in use. Delete one first.";
    private static final Preferences preferences = Preferences.userNodeForPackage(App.class);
    private static final String PREFERENCE_PRESET = "noisePainterPreset";
    private static final Logger logger = LoggerFactory.getLogger(NoisePainter.class);
}
