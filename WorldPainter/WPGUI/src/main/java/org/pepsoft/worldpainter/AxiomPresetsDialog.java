package org.pepsoft.worldpainter;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.List;

import static org.pepsoft.util.swing.MessageUtils.beepAndShowError;
import static org.pepsoft.worldpainter.SettingsForm.scale;

/**
 * Lets the user choose which presets of the Noise Painter of the Axiom mod to import.
 */
public final class AxiomPresetsDialog extends WorldPainterDialog {
    public AxiomPresetsDialog(Window parent) {
        super(parent);
        setTitle("Import from Axiom");
        existingPresets = NoisePresets.getAll();

        listPanel.setLayout(new BoxLayout(listPanel, BoxLayout.PAGE_AXIS));
        final JPanel top = new JPanel(new BorderLayout());
        top.add(listPanel, BorderLayout.NORTH);
        final JScrollPane scrollPane = new JScrollPane(top, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPane.setBorder(null);
        scrollPane.getVerticalScrollBar().setUnitIncrement(scale(16));
        scrollPane.setPreferredSize(new java.awt.Dimension(scale(520), scale(380)));

        final JButton filesButton = new JButton("Other files..."), cancelButton = new JButton("Cancel");
        filesButton.setToolTipText("Import presets that are somewhere else. Axiom saves them in config/axiom/tool_presets/noise_painter");
        filesButton.addActionListener(event -> selectFiles());
        importButton.addActionListener(event -> importPresets());
        cancelButton.addActionListener(event -> cancel());
        final JPanel content = new JPanel(new BorderLayout(0, scale(10)));
        content.setBorder(BorderFactory.createEmptyBorder(scale(10), scale(10), 0, scale(10)));
        content.add(explanation, BorderLayout.NORTH);
        content.add(scrollPane, BorderLayout.CENTER);
        content.add(SettingsForm.buttons(filesButton, importButton, cancelButton), BorderLayout.SOUTH);
        setContentPane(content);
        getRootPane().setDefaultButton(importButton);

        NoisePresets.findAxiomPresets().forEach(this::add);
        update();
        pack();
        setLocationRelativeTo(parent);
    }

    /**
     * Get the presets that were imported, under the names they have now.
     */
    public List<NoisePreset> getImportedPresets() {
        return importedPresets;
    }

    private void add(File file, String source) {
        final NoisePreset preset;
        try {
            preset = NoisePreset.loadAxiom(file);
        } catch (IOException e) {
            logger.warn("Could not import {}", file, e);
            final JLabel label = new JLabel("<html>" + escape(file.getName()) + "<br>" + "Can't be imported: " + escape(String.valueOf(e.getMessage())) + ".</html>");
            label.setEnabled(false);
            label.setBorder(BorderFactory.createEmptyBorder(scale(4), scale(4), scale(4), scale(4)));
            listPanel.add(align(label));
            return;
        }
        final boolean present = existingPresets.stream().anyMatch(existing -> existing.name.toLowerCase().startsWith(preset.name.toLowerCase()) && existing.hasSameSettings(preset));
        final float total = (float) preset.blocks.stream().mapToDouble(block -> block.percentage).sum();
        final StringBuilder description = new StringBuilder();
        for (NoisePreset.Block block: preset.blocks) {
            if (block.percentage > 0.0f) {
                description.append((description.length() > 0) ? ", " : "").append(block.material.simpleName.replace('_', ' ')).append(' ').append(Math.max(1, Math.round(block.percentage * 100 / total))).append("%");
            }
        }
        final JCheckBox checkBox = new JCheckBox("<html><table width=" + scale(380) + " cellpadding=0 cellspacing=0><tr><td><b>" + escape(preset.name) + "</b>" + (present ? " (already imported)" : "") + "<br>" + escape(description.toString()) + "</td></tr></table></html>", ! present);
        checkBox.setToolTipText("From " + source);
        checkBox.addActionListener(event -> update());
        final NoisePreview preview = new NoisePreview(32, 16);
        preview.setPreset(preset);
        final JPanel previewPanel = new JPanel(new BorderLayout());
        previewPanel.add(preview, BorderLayout.NORTH);
        final JPanel row = new JPanel(new BorderLayout(scale(8), 0));
        row.setBorder(BorderFactory.createEmptyBorder(scale(4), 0, scale(4), scale(8)));
        row.add(checkBox, BorderLayout.CENTER);
        row.add(previewPanel, BorderLayout.EAST);
        listPanel.add(align(row));
        presets.put(checkBox, preset);
    }

    private static JComponent align(JComponent component) {
        component.setAlignmentX(LEFT_ALIGNMENT);
        return component;
    }

    private void selectFiles() {
        final JFileChooser fileChooser = new JFileChooser();
        fileChooser.setDialogTitle("Import Presets of Axiom");
        fileChooser.setMultiSelectionEnabled(true);
        fileChooser.setFileFilter(new FileNameExtensionFilter("Presets of Axiom (*.nbt)", "nbt"));
        if (fileChooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            for (File file: fileChooser.getSelectedFiles()) {
                add(file, String.valueOf(file.getParent()));
            }
            update();
        }
    }

    private void update() {
        explanation.setText((listPanel.getComponentCount() > 0)
                ? "Choose the presets of Axiom's Noise Painter to import:"
                : "<html>No presets of Axiom's Noise Painter were found on this computer.<br>If you have them somewhere else, use \"Other files...\".</html>");
        importButton.setEnabled(presets.keySet().stream().anyMatch(AbstractButton::isSelected));
        listPanel.revalidate();
        listPanel.repaint();
    }

    private void importPresets() {
        final Set<String> names = new HashSet<>();
        existingPresets.forEach(preset -> names.add(preset.name.toLowerCase()));
        for (Map.Entry<JCheckBox, NoisePreset> entry: presets.entrySet()) {
            if (! entry.getKey().isSelected()) {
                continue;
            }
            NoisePreset preset = entry.getValue();
            // Never replace a preset, because the user could have changed it
            for (int i = 2; names.contains(preset.name.toLowerCase()); i++) {
                preset = preset.withName(entry.getValue().name + " (" + i + ")");
            }
            try {
                NoisePresets.save(preset, null);
            } catch (IOException e) {
                logger.error("Could not save noise preset {}", preset, e);
                beepAndShowError(this, "The preset \"" + preset + "\" could not be saved.\n" + e.getMessage(), "Not Saved");
                break;
            }
            names.add(preset.name.toLowerCase());
            importedPresets.add(preset);
        }
        ok();
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;");
    }

    private final List<NoisePreset> existingPresets, importedPresets = new ArrayList<>();
    private final Map<JCheckBox, NoisePreset> presets = new LinkedHashMap<>();
    private final JPanel listPanel = new JPanel();
    private final JLabel explanation = new JLabel();
    private final JButton importButton = new JButton("Import");

    private static final Logger logger = LoggerFactory.getLogger(AxiomPresetsDialog.class);
    private static final long serialVersionUID = 1L;
}
