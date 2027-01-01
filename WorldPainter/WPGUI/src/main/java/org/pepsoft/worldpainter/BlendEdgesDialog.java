package org.pepsoft.worldpainter;

import org.pepsoft.minecraft.MapGenerator;
import org.pepsoft.util.ProgressReceiver;
import org.pepsoft.util.ProgressReceiver.OperationCancelled;
import org.pepsoft.util.Version;
import org.pepsoft.util.swing.ProgressDialog;
import org.pepsoft.util.swing.ProgressTask;
import org.pepsoft.worldpainter.blending.EdgeBlender;
import org.pepsoft.worldpainter.blending.EdgeBlender.Placement;
import org.pepsoft.worldpainter.vanilla.VanillaBiomeSource;

import javax.swing.*;
import java.awt.*;
import java.util.HashSet;
import java.util.Set;

import static org.pepsoft.worldpainter.Constants.DIM_NORMAL;
import static org.pepsoft.worldpainter.DefaultPlugin.ATTRIBUTE_MC_VERSION;
import static org.pepsoft.worldpainter.Generator.LARGE_BIOMES;
import static org.pepsoft.worldpainter.SettingsForm.scale;
import static org.pepsoft.worldpainter.blending.EdgeBlender.VANILLA_SEA_LEVEL;

/**
 * Lets the user blend the edges of the map into the land around it.
 *
 * @see EdgeBlender
 */
final class BlendEdgesDialog extends WorldPainterDialog {
    BlendEdgesDialog(Window parent, Dimension dimension, WorldPainterView view) {
        super(parent);
        this.dimension = dimension;
        this.view = view;
        setTitle("Blend Map Edges");

        final Version version = dimension.getWorld().getPlatform().getAttribute(ATTRIBUTE_MC_VERSION);
        final boolean surface = dimension.getAnchor().dim == DIM_NORMAL;
        final boolean generatedPossible = surface && version.isAtLeast(V_1_18);
        generatedButton = new JRadioButton("The land Minecraft generates");
        flatButton = new JRadioButton("Flat land");
        final ButtonGroup group = new ButtonGroup();
        group.add(generatedButton);
        group.add(flatButton);
        if (generatedPossible) {
            generatedButton.setToolTipText("<html>Works out what Minecraft generates around the map for the seed " + dimension.getMinecraftSeed() + ",<br>which can be changed in the dimension properties. Is not exact for worlds with a custom generator.</html>");
        } else {
            generatedButton.setEnabled(false);
            generatedButton.setToolTipText(surface ? "Only for Minecraft 1.18 and later" : "Only for the surface");
        }
        (((! lastFlat) && generatedPossible && isDefaultGenerator(dimension.getGenerator())) ? generatedButton : flatButton).setSelected(true);
        final int minHeight = dimension.getMinHeight(), maxHeight = dimension.getMaxHeight() - 1;
        heightSpinner = new JSpinner(new SpinnerNumberModel(clamp(minHeight, lastHeight, maxHeight), minHeight, maxHeight, 1));
        waterCheckBox = new JCheckBox("Water up to height:", lastWater);
        waterSpinner = new JSpinner(new SpinnerNumberModel(clamp(minHeight, lastWaterLevel, maxHeight), minHeight, maxHeight, 1));
        widthSpinner = new JSpinner(new SpinnerNumberModel(lastWidth, 16, MAX_WIDTH, 16));
        widthSpinner.setToolTipText("How far the map runs into the land around it. High edges need more");
        placementComboBox = new JComboBox<>(Placement.values());
        placementComboBox.setSelectedItem(lastPlacement);
        irregularitySpinner = new JSpinner(new SpinnerNumberModel(lastIrregularity, 0, 100, 10));
        irregularitySpinner.setToolTipText("How much the width varies, so that the transition does not follow the edge exactly");
        terrainCheckBox = new JCheckBox("Change terrain, biomes and trees too", lastTerrain);

        final SettingsForm form = new SettingsForm();
        form.section("Blend Into")
                .option(generatedButton)
                .option(flatButton)
                .row("Height:", heightSpinner)
                .row(waterCheckBox, waterSpinner);
        form.section("Transition")
                .row("Width:", widthSpinner, "blocks")
                .row("Where:", placementComboBox)
                .row("Irregularity:", irregularitySpinner, "%")
                .option(terrainCheckBox);

        final JButton okButton = new JButton("Blend"), cancelButton = new JButton("Cancel");
        okButton.addActionListener(event -> apply());
        cancelButton.addActionListener(event -> cancel());
        for (AbstractButton button: new AbstractButton[] {generatedButton, flatButton, waterCheckBox}) {
            button.addActionListener(event -> settingsChanged());
        }
        widthSpinner.addChangeListener(event -> settingsChanged());
        placementComboBox.addActionListener(event -> settingsChanged());
        final JPanel content = new JPanel(new BorderLayout(0, scale(10)));
        content.setBorder(BorderFactory.createEmptyBorder(scale(10), scale(10), 0, scale(10)));
        content.add(form, BorderLayout.NORTH);
        content.add(infoLabel, BorderLayout.CENTER);
        content.add(SettingsForm.buttons(okButton, cancelButton), BorderLayout.SOUTH);
        setContentPane(content);
        getRootPane().setDefaultButton(okButton);
        settingsChanged();
        pack();
        setMinimumSize(getSize());
        setLocationRelativeTo(parent);
    }

    private static boolean isDefaultGenerator(MapGenerator generator) {
        return (generator == null) || (generator.getType() == Generator.DEFAULT) || (generator.getType() == LARGE_BIOMES);
    }

    private void settingsChanged() {
        final boolean flat = flatButton.isSelected();
        heightSpinner.setEnabled(flat);
        waterCheckBox.setEnabled(flat);
        waterSpinner.setEnabled(flat && waterCheckBox.isSelected());
        final int tileCount = createBlender(false).getTilesToAdd(dimension).size();
        // Two lines, so that the size of the window does not have to change
        infoLabel.setText("<html>" + ((tileCount > 0)
                ? "The map will become " + tileCount + ((tileCount == 1) ? " tile" : " tiles") + " larger.<br>Undo removes them again."
                : "The map will not become larger.<br>Undo restores the edge.") + "</html>");
    }

    private EdgeBlender createBlender(boolean withTarget) {
        final EdgeBlender blender = new EdgeBlender();
        blender.setWidth((Integer) widthSpinner.getValue());
        blender.setPlacement((Placement) placementComboBox.getSelectedItem());
        blender.setIrregularity((Integer) irregularitySpinner.getValue() / 100.0f);
        blender.setSeed(dimension.getMinecraftSeed());
        blender.setApplyTerrain(terrainCheckBox.isSelected());
        if (flatButton.isSelected()) {
            blender.setTargetHeight((Integer) heightSpinner.getValue());
            blender.setApplyWater(waterCheckBox.isSelected());
            blender.setWaterLevel((Integer) waterSpinner.getValue());
        } else {
            blender.setWaterLevel(VANILLA_SEA_LEVEL - 1);
            if (withTarget) {
                final MapGenerator generator = dimension.getGenerator();
                blender.setVanillaTarget(new VanillaBiomeSource(dimension.getMinecraftSeed(), (generator != null) && (generator.getType() == LARGE_BIOMES)));
            }
        }
        return blender;
    }

    private void apply() {
        final EdgeBlender blender = createBlender(true);
        lastFlat = flatButton.isSelected();
        lastHeight = (Integer) heightSpinner.getValue();
        lastWater = waterCheckBox.isSelected();
        lastWaterLevel = (Integer) waterSpinner.getValue();
        lastWidth = blender.getWidth();
        lastPlacement = blender.getPlacement();
        lastIrregularity = (Integer) irregularitySpinner.getValue();
        lastTerrain = blender.isApplyTerrain();
        final Set<Point> tilesBefore = new HashSet<>(dimension.getTileCoords());
        view.setInhibitUpdates(true);
        dimension.setEventsInhibited(true);
        dimension.rememberChanges();
        try {
            final Dimension result = ProgressDialog.executeTask(this, new ProgressTask<Dimension>() {
                @Override
                public String getName() {
                    return "Blending the edges of the map";
                }

                @Override
                public Dimension execute(ProgressReceiver progressReceiver) throws OperationCancelled {
                    blender.apply(dimension, progressReceiver);
                    return dimension;
                }
            });
            if (result == null) {
                // Cancelled by the user
                if (dimension.undoChanges()) {
                    dimension.clearRedo();
                }
                AddedTiles.remove(dimension, tilesBefore);
            } else {
                AddedTiles.record(dimension, tilesBefore);
                dimension.armSavePoint();
                ok();
            }
        } finally {
            view.setInhibitUpdates(false);
            dimension.setEventsInhibited(false);
        }
    }

    private static int clamp(int min, int value, int max) {
        return Math.max(min, Math.min(value, max));
    }

    private final Dimension dimension;
    private final WorldPainterView view;
    private final JRadioButton generatedButton, flatButton;
    private final JSpinner heightSpinner, waterSpinner, widthSpinner, irregularitySpinner;
    private final JCheckBox waterCheckBox, terrainCheckBox;
    private final JComboBox<Placement> placementComboBox;
    private final JLabel infoLabel = new JLabel();

    /** The memory it takes grows with the square of the width. */
    private static final int MAX_WIDTH = 512;
    private static final Version V_1_18 = new Version(1, 18);
    private static final long serialVersionUID = 1L;

    private static boolean lastFlat, lastWater = true, lastTerrain = true;
    private static int lastHeight = 66, lastWaterLevel = 62, lastWidth = 128, lastIrregularity = 50;
    private static Placement lastPlacement = Placement.OUTSIDE;
}
