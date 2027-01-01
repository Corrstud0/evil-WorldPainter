package org.pepsoft.worldpainter;

import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.NoisePreset.Block;
import org.pepsoft.worldpainter.axiom.LineIcon;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.pepsoft.util.swing.MessageUtils.beepAndShowError;
import static org.pepsoft.worldpainter.NoisePattern.*;
import static org.pepsoft.worldpainter.SettingsForm.scale;

/**
 * Lets the user change the pattern and the blocks of a noise preset.
 */
public final class NoisePresetDialog extends WorldPainterDialog {
    /**
     * @param preset The preset to start with, or {@code null} for a new one.
     */
    public NoisePresetDialog(Window parent, Platform platform, boolean extendedBlockIds, NoisePreset preset) {
        super(parent);
        this.platform = platform;
        this.extendedBlockIds = extendedBlockIds;
        setTitle((preset != null) ? "Edit Noise Preset" : "New Noise Preset");

        final JButton randomButton = new JButton("Random"), addButton = new JButton("Add block..."), okButton = new JButton("OK"), cancelButton = new JButton("Cancel");
        randomButton.addActionListener(event -> seedField.setText(Integer.toString(new Random().nextInt())));
        threeDimensionalCheckBox.setToolTipText("Also change the pattern with the height, so that it is visible on the sides of cliffs");
        anisotropicCheckBox.setToolTipText("Stretch the pattern by using a different scale in every direction");
        octavesSpinner.setToolTipText("How many layers of ever finer detail there are");
        lacunaritySpinner.setToolTipText("How much finer every next layer is");
        gainSpinner.setToolTipText("How strong every next layer is");
        final SettingsForm pattern = new SettingsForm();
        pattern.section("Pattern")
                .row("Name:", nameField)
                .row("Noise:", typeComboBox)
                .option(threeDimensionalCheckBox)
                .row("Scale:", scaleXSpinner, "blocks")
                .option(anisotropicCheckBox)
                .row("Height scale:", scaleYSpinner, "blocks")
                .row("North-south scale:", scaleZSpinner, "blocks")
                .row("Octaves:", octavesSpinner)
                .row("Lacunarity:", lacunaritySpinner)
                .row("Gain:", gainSpinner)
                .row("Jitter:", jitterSpinner)
                .row("Weights:", w1Spinner, w2Spinner, w3Spinner)
                .row("Range:", rangeSpinner)
                .row("Seed:", seedField, randomButton);
        form = pattern;

        addButton.addActionListener(event -> {
            final Material material = selectMaterial(Material.STONE);
            if (material != null) {
                blocks.add(new BlockRow(material, 20.0f));
                showBlocks();
            }
        });
        final JPanel blocksTop = new JPanel(new BorderLayout());
        blocksTop.add(blocksPanel, BorderLayout.NORTH);
        final JScrollPane scrollPane = new JScrollPane(blocksTop, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPane.setBorder(null);
        scrollPane.getVerticalScrollBar().setUnitIncrement(scale(12));
        scrollPane.setPreferredSize(new java.awt.Dimension(scale(380), scale(200)));
        final JPanel addPanel = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        addPanel.add(addButton);
        final JPanel right = new JPanel(new BorderLayout(0, scale(6)));
        final JPanel previewPanel = new JPanel(new BorderLayout(0, scale(6)));
        previewPanel.add(new SectionTitle("Preview"), BorderLayout.NORTH);
        previewPanel.add(preview, BorderLayout.CENTER);
        previewPanel.add(new SectionTitle("Blocks"), BorderLayout.SOUTH);
        right.add(previewPanel, BorderLayout.NORTH);
        right.add(scrollPane, BorderLayout.CENTER);
        right.add(addPanel, BorderLayout.SOUTH);

        okButton.addActionListener(event -> accept());
        cancelButton.addActionListener(event -> cancel());
        final JPanel content = new JPanel(new BorderLayout(scale(20), scale(10)));
        content.setBorder(BorderFactory.createEmptyBorder(scale(10), scale(10), 0, scale(10)));
        final JPanel left = new JPanel(new BorderLayout());
        left.add(pattern, BorderLayout.NORTH);
        content.add(left, BorderLayout.WEST);
        content.add(right, BorderLayout.CENTER);
        content.add(SettingsForm.buttons(okButton, cancelButton), BorderLayout.SOUTH);
        setContentPane(content);
        getRootPane().setDefaultButton(okButton);

        // Not all settings are always visible, but the window should not change because of that
        left.setPreferredSize(new java.awt.Dimension(pattern.getPreferredSize().width, pattern.getPreferredSize().height));

        load((preset != null) ? preset : createDefault());
        for (JSpinner spinner: new JSpinner[] {scaleXSpinner, scaleYSpinner, scaleZSpinner, octavesSpinner, lacunaritySpinner, gainSpinner, jitterSpinner, w1Spinner, w2Spinner, w3Spinner, rangeSpinner}) {
            spinner.addChangeListener(event -> settingsChanged());
        }
        typeComboBox.addActionListener(event -> settingsChanged());
        threeDimensionalCheckBox.addActionListener(event -> settingsChanged());
        anisotropicCheckBox.addActionListener(event -> settingsChanged());
        seedField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                updatePreview();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                updatePreview();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                updatePreview();
            }
        });
        showBlocks();
        settingsChanged();
        pack();
        setMinimumSize(getSize());
        setLocationRelativeTo(parent);
    }

    /**
     * Let the user change a material with a noise pattern.
     *
     * @return {@code true} if it was changed.
     */
    static boolean edit(Window parent, Platform platform, boolean extendedBlockIds, MixedMaterial material) {
        final NoisePresetDialog dialog = new NoisePresetDialog(parent, platform, extendedBlockIds, NoisePreset.of(material));
        dialog.setTitle("Edit Custom Terrain");
        dialog.setVisible(true);
        if (dialog.isCancelled()) {
            return false;
        }
        final NoisePreset preset = dialog.getPreset();
        material.edit(preset.name, preset.getRows(), material.getBiome(), material.getColour(), preset.pattern);
        return true;
    }

    /**
     * Get the new preset. Only valid if the dialog was not cancelled.
     */
    public NoisePreset getPreset() {
        return result;
    }

    private void accept() {
        if (nameField.getText().trim().isEmpty()) {
            beepAndShowError(this, "Enter a name for the preset.", "No Name");
            nameField.requestFocusInWindow();
        } else if (blocks.stream().noneMatch(block -> block.getPercentage() > 0.0f)) {
            beepAndShowError(this, "Add at least one block, with a percentage above 0.", "No Blocks");
        } else {
            result = createPreset(nameField.getText());
            ok();
        }
    }

    private static NoisePreset createDefault() {
        final List<Block> blocks = new ArrayList<>();
        blocks.add(new Block(Material.STONE, 40.0f));
        blocks.add(new Block(Material.get("minecraft:andesite", (Map<String, String>) null), 30.0f));
        blocks.add(new Block(Material.GRAVEL, 30.0f));
        final Map<String, String> settings = new HashMap<>();
        settings.put(KEY_OCTAVES, "3");
        settings.put(KEY_SEED, Integer.toString(new Random().nextInt()));
        return new NoisePreset("New preset", new NoisePattern(settings), blocks);
    }

    private void load(NoisePreset preset) {
        final NoisePattern pattern = preset.pattern;
        nameField.setText(preset.name);
        typeComboBox.setSelectedItem(pattern.type);
        threeDimensionalCheckBox.setSelected(pattern.threeDimensional);
        anisotropicCheckBox.setSelected((pattern.scaleX != pattern.scaleY) || (pattern.scaleX != pattern.scaleZ));
        set(scaleXSpinner, pattern.scaleX);
        set(scaleYSpinner, pattern.scaleY);
        set(scaleZSpinner, pattern.scaleZ);
        octavesSpinner.setValue(pattern.octaves);
        set(lacunaritySpinner, pattern.lacunarity);
        set(gainSpinner, pattern.gain);
        set(jitterSpinner, pattern.jitter);
        set(w1Spinner, pattern.w1);
        set(w2Spinner, pattern.w2);
        set(w3Spinner, pattern.w3);
        set(rangeSpinner, pattern.range);
        seedField.setText(Long.toString(pattern.seed));
        for (Block block: preset.blocks) {
            blocks.add(new BlockRow(block.material, block.percentage));
        }
    }

    private NoisePreset createPreset(String name) {
        final Map<String, String> settings = new HashMap<>();
        final boolean anisotropic = anisotropicCheckBox.isSelected();
        settings.put(KEY_TYPE, ((NoisePattern.Type) typeComboBox.getSelectedItem()).name());
        settings.put(KEY_THREE_DIMENSIONAL, Boolean.toString(threeDimensionalCheckBox.isSelected()));
        settings.put(KEY_SCALE_X, scaleXSpinner.getValue().toString());
        settings.put(KEY_SCALE_Y, (anisotropic ? scaleYSpinner : scaleXSpinner).getValue().toString());
        settings.put(KEY_SCALE_Z, (anisotropic ? scaleZSpinner : scaleXSpinner).getValue().toString());
        settings.put(KEY_OCTAVES, octavesSpinner.getValue().toString());
        settings.put(KEY_LACUNARITY, lacunaritySpinner.getValue().toString());
        settings.put(KEY_GAIN, gainSpinner.getValue().toString());
        settings.put(KEY_JITTER, jitterSpinner.getValue().toString());
        settings.put(KEY_W1, w1Spinner.getValue().toString());
        settings.put(KEY_W2, w2Spinner.getValue().toString());
        settings.put(KEY_W3, w3Spinner.getValue().toString());
        settings.put(KEY_RANGE, rangeSpinner.getValue().toString());
        final String seed = seedField.getText().trim();
        settings.put(KEY_SEED, seed.matches("-?\\d{1,18}") ? seed : Integer.toString(seed.hashCode()));
        final List<Block> presetBlocks = new ArrayList<>();
        blocks.forEach(block -> presetBlocks.add(new Block(block.material, block.getPercentage())));
        return new NoisePreset(name, new NoisePattern(settings), presetBlocks);
    }

    private void settingsChanged() {
        final NoisePattern.Type type = (NoisePattern.Type) typeComboBox.getSelectedItem();
        final boolean whiteNoise = type == NoisePattern.Type.WHITE_NOISE, layers = (! whiteNoise) && ((Integer) octavesSpinner.getValue() > 1);
        final boolean anisotropic = (! whiteNoise) && anisotropicCheckBox.isSelected();
        scaleXSpinner.setEnabled(! whiteNoise);
        anisotropicCheckBox.setEnabled(! whiteNoise);
        scaleYSpinner.setEnabled(anisotropic && threeDimensionalCheckBox.isSelected());
        scaleZSpinner.setEnabled(anisotropic);
        octavesSpinner.setEnabled(! whiteNoise);
        lacunaritySpinner.setEnabled(layers);
        gainSpinner.setEnabled(layers);
        form.setRowVisible(jitterSpinner, (type == NoisePattern.Type.WORLEY) || (type == NoisePattern.Type.VORONOI_EDGES) || (type == NoisePattern.Type.METABALLS));
        form.setRowVisible(w1Spinner, type == NoisePattern.Type.WORLEY);
        form.setRowVisible(rangeSpinner, type == NoisePattern.Type.METABALLS);
        updatePreview();
    }

    private void updatePreview() {
        preview.setPreset(blocks.stream().anyMatch(block -> block.getPercentage() > 0.0f) ? createPreset("Preview") : null);
    }

    private void showBlocks() {
        blocksPanel.removeAll();
        blocks.forEach(blocksPanel::add);
        blocksPanel.revalidate();
        blocksPanel.repaint();
        updatePreview();
    }

    private Material selectMaterial(Material material) {
        final MaterialSelector selector = new MaterialSelector();
        selector.setExtendedBlockIds(extendedBlockIds);
        selector.setPlatform(platform);
        selector.setMaterial(material);
        return (JOptionPane.showConfirmDialog(this, selector, "Select Block", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) ? selector.getMaterial() : null;
    }

    private static JSpinner createSpinner(double minimum, double maximum, double step) {
        final JSpinner spinner = new JSpinner(new SpinnerNumberModel(Math.max(minimum, 0.0), minimum, maximum, step));
        final JSpinner.NumberEditor editor = new JSpinner.NumberEditor(spinner, "0.###");
        editor.getTextField().setColumns(5);
        spinner.setEditor(editor);
        return spinner;
    }

    private static void set(JSpinner spinner, float value) {
        // Without the extra digits that come from converting it
        spinner.setValue(Double.parseDouble(Float.toString(value)));
    }

    private final Platform platform;
    private final boolean extendedBlockIds;
    private final SettingsForm form;
    private final JTextField nameField = new JTextField(16), seedField = new JTextField(10);
    private final JComboBox<NoisePattern.Type> typeComboBox = new JComboBox<>(NoisePattern.Type.values());
    private final JCheckBox threeDimensionalCheckBox = new JCheckBox("3D"), anisotropicCheckBox = new JCheckBox("Anisotropic");
    private final JSpinner scaleXSpinner = createSpinner(1.0, MAX_SCALE, 1.0), scaleYSpinner = createSpinner(1.0, MAX_SCALE, 1.0), scaleZSpinner = createSpinner(1.0, MAX_SCALE, 1.0);
    private final JSpinner octavesSpinner = new JSpinner(new SpinnerNumberModel(1, 1, MAX_OCTAVES, 1));
    private final JSpinner lacunaritySpinner = createSpinner(0.0, 10.0, 0.1), gainSpinner = createSpinner(0.0, 10.0, 0.05), jitterSpinner = createSpinner(0.0, 1.0, 0.05);
    private final JSpinner w1Spinner = createSpinner(-10.0, 10.0, 0.1), w2Spinner = createSpinner(-10.0, 10.0, 0.1), w3Spinner = createSpinner(-10.0, 10.0, 0.1), rangeSpinner = createSpinner(0.1, 2.0, 0.1);
    private final NoisePreview preview = new NoisePreview(125, 60);
    private final JPanel blocksPanel = new JPanel(new GridLayout(0, 1, 0, scale(3)));
    private final List<BlockRow> blocks = new ArrayList<>();
    private NoisePreset result;

    private static final long serialVersionUID = 1L;

    /** One of the blocks, with its settings. */
    private final class BlockRow extends JPanel {
        BlockRow(Material material, float percentage) {
            super(new BorderLayout(scale(4), 0));
            this.material = material;
            set(percentageSpinner, percentage);
            percentageSpinner.addChangeListener(event -> updatePreview());
            nameButton.setHorizontalAlignment(SwingConstants.LEADING);
            // Long names should not make everything else wider
            nameButton.setPreferredSize(new java.awt.Dimension(1, nameButton.getPreferredSize().height));
            nameButton.addActionListener(event -> {
                final Material newMaterial = selectMaterial(this.material);
                if (newMaterial != null) {
                    this.material = newMaterial;
                    showMaterial();
                    updatePreview();
                }
            });
            showMaterial();
            final JButton upButton = new JButton(LineIcon.load("chevron_up")), removeButton = new JButton(LineIcon.load("close"));
            upButton.setToolTipText("Move this block up. Blocks that are next to each other in the list are also next to each other in the pattern");
            upButton.addActionListener(event -> {
                final int index = blocks.indexOf(this);
                if (index > 0) {
                    blocks.remove(index);
                    blocks.add(index - 1, this);
                    showBlocks();
                }
            });
            removeButton.setToolTipText("Remove this block");
            removeButton.addActionListener(event -> {
                blocks.remove(this);
                showBlocks();
            });
            final JPanel controls = new JPanel(new FlowLayout(FlowLayout.TRAILING, scale(4), 0));
            controls.add(percentageSpinner);
            controls.add(new JLabel("%"));
            controls.add(upButton);
            controls.add(removeButton);
            add(nameButton, BorderLayout.CENTER);
            add(controls, BorderLayout.EAST);
        }

        float getPercentage() {
            return ((Number) percentageSpinner.getValue()).floatValue();
        }

        private void showMaterial() {
            nameButton.setText(material.namespace.equals(Material.MINECRAFT) ? material.simpleName : material.name);
            nameButton.setToolTipText(NoisePreset.describeMaterial(material));
            final int size = scale(12), colour = App.getInstance().getColourScheme().getColour(material);
            nameButton.setIcon(new Icon() {
                @Override
                public void paintIcon(Component c, Graphics g, int x, int y) {
                    g.setColor(new Color(colour));
                    g.fillRect(x, y, size, size);
                }

                @Override
                public int getIconWidth() {
                    return size;
                }

                @Override
                public int getIconHeight() {
                    return size;
                }
            });
        }

        private final JButton nameButton = new JButton(" ");
        private final JSpinner percentageSpinner = createSpinner(0.0, 100.0, 1.0);
        private Material material;

        private static final long serialVersionUID = 1L;
    }
}
