/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */

/*
 * ExportWorldDialog.java
 *
 * Created on Mar 29, 2011, 5:09:50 PM
 */

package org.pepsoft.worldpainter;

import org.pepsoft.util.DesktopUtils;
import org.pepsoft.worldpainter.Dimension.Anchor;
import org.pepsoft.worldpainter.World2.BorderSettings;
import org.pepsoft.worldpainter.biomeschemes.CustomBiomeManager;
import org.pepsoft.worldpainter.exporting.WorldExportSettings;
import org.pepsoft.worldpainter.layers.CustomLayer;
import org.pepsoft.worldpainter.layers.Layer;
import org.pepsoft.worldpainter.layers.Populate;
import org.pepsoft.worldpainter.plugins.PlatformManager;
import org.pepsoft.worldpainter.util.EnumListCellRenderer;
import org.pepsoft.worldpainter.util.FileFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.*;
import java.util.stream.Collectors;

import static java.util.function.Function.identity;
import static javax.swing.JOptionPane.YES_NO_OPTION;
import static javax.swing.JOptionPane.YES_OPTION;
import static org.pepsoft.minecraft.Constants.DIFFICULTY_HARD;
import static org.pepsoft.minecraft.Constants.DIFFICULTY_PEACEFUL;
import static org.pepsoft.minecraft.datapack.DataPack.isDataPackFile;
import static org.pepsoft.util.swing.MessageUtils.beepAndShowError;
import static org.pepsoft.worldpainter.Constants.DIM_NORMAL;
import static org.pepsoft.worldpainter.DefaultPlugin.JAVA_MCREGION;
import static org.pepsoft.worldpainter.Dimension.Anchor.NORMAL_DETAIL;
import static org.pepsoft.worldpainter.ExceptionHandler.doWithoutExceptionReporting;
import static org.pepsoft.worldpainter.GameType.*;
import static org.pepsoft.worldpainter.Platform.Capability.*;
import static org.pepsoft.worldpainter.exporting.WorldExportSettings.EXPORT_EVERYTHING;
import static org.pepsoft.worldpainter.util.BackupUtils.cleanUpBackups;
import static org.pepsoft.worldpainter.util.FileUtils.selectFileForOpen;
import static org.pepsoft.worldpainter.util.MaterialUtils.gatherBlocksWithoutIds;

/**
 *
 * @author pepijn
 */
@SuppressWarnings({"unused", "FieldCanBeLocal"})
public class ExportWorldDialog extends WPDialogWithPaintSelection {
    /** Creates new form ExportWorldDialog */
    public ExportWorldDialog(Window parent, World2 world, ColourScheme colourScheme, CustomBiomeManager customBiomeManager, Set<Layer> hiddenLayers, boolean contourLines, int contourSeparation, TileRenderer.LightOrigin lightOrigin, WorldPainter view) {
        super(parent);
        this.world = world;
        final Dimension dim0 = world.getDimension(NORMAL_DETAIL);
        this.colourScheme = colourScheme;
        this.hiddenLayers = hiddenLayers;
        this.contourLines = contourLines;
        this.contourSeparation = contourSeparation;
        this.lightOrigin = lightOrigin;
        this.customBiomeManager = customBiomeManager;
        this.view = view;
        initComponents();

        final Configuration config = Configuration.getInstance();
        if (config.isEasyMode()) {
            gameForm.setRowVisible(checkBoxMapFeatures, false);
            // Do show it if there is something wrong with it
            worldForm.setRowVisible(labelPlatform, ! PlatformManager.getInstance().getAllPlatforms().contains(world.getPlatform()));
        }

        supportedPlatforms.addAll(PlatformManager.getInstance().getAllPlatforms());
        final Platform platform = world.getPlatform();
        if (supportedPlatforms.contains(platform)) {
            labelPlatformWarning.setVisible(false);
            if (config.getExportDirectory(platform) != null) {
                fieldDirectory.setText(config.getExportDirectory(platform).getAbsolutePath());
            } else {
                File exportDir = PlatformManager.getInstance().getDefaultExportDir(platform);
                if (exportDir != null) {
                    fieldDirectory.setText(exportDir.getAbsolutePath());
                } else {
                    fieldDirectory.setText(DesktopUtils.getDocumentsFolder().getAbsolutePath());
                }
            }
        } else {
            fieldDirectory.setText(null);
        }
        fieldName.setText(world.getName());

        createDimensionPropertiesEditors();
        checkBoxGoodies.setSelected(world.isCreateGoodiesChest());
        labelPlatform.setText(platform.displayName);
        comboBoxGameType.setModel(new DefaultComboBoxModel<>(platform.supportedGameTypes.toArray(new GameType[platform.supportedGameTypes.size()])));
        comboBoxGameType.setSelectedItem(world.getGameType());
        comboBoxGameType.setEnabled(comboBoxGameType.getItemCount() > 1);
        comboBoxGameType.setRenderer(new EnumListCellRenderer());
        checkBoxAllowCheats.setSelected(world.isAllowCheats());
        if (world.getDataPacks() != null) {
            for (File dataPackFile: world.getDataPacks()) {
                dataPacksListModel.addElement(dataPackFile);
            }
        }
        listDataPacks.setModel(dataPacksListModel);
        listDataPacks.setEnabled(platform.capabilities.contains(DATA_PACKS));
        checkBoxMapFeatures.setSelected(world.isMapFeatures());
        comboBoxDifficulty.setSelectedIndex(world.getDifficulty());

        DocumentListener documentListener = new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                setControlStates();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                setControlStates();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                setControlStates();
            }
        };
        fieldDirectory.getDocument().addDocumentListener(documentListener);
        fieldName.getDocument().addDocumentListener(documentListener);

        // Minecraft world border
        World2.BorderSettings borderSettings = world.getBorderSettings();
        spinnerMcBorderCentreX.setValue(borderSettings.getCentreX());
        spinnerMcBorderCentreY.setValue(borderSettings.getCentreY());
        spinnerMcBorderSize.setValue(borderSettings.getSize());
//        spinnerMcBorderBuffer.setValue(borderSettings.getSafeZone());
//        spinnerMcBorderDamage.setValue(borderSettings.getDamagePerBlock());
//        spinnerMcBorderWarningTime.setValue(borderSettings.getWarningTime());
//        spinnerMcBorderWarningDistance.setValue(borderSettings.getWarningBlocks());

        disableDisabledLayersWarning = true;
        dims:
        for (Dimension dim: world.getDimensions()) {
            for (CustomLayer customLayer: dim.getCustomLayers()) {
                if (! customLayer.isExport()) {
                    disableDisabledLayersWarning = false;
                    break dims;
                }
            }
        }

        rootPane.setDefaultButton(buttonExport);

        setControlStates();

        scaleToUI();
        pack();
        setLocationRelativeTo(parent);
    }

    private void createDimensionPropertiesEditors() {
        final SortedMap<Anchor, Dimension> dimensions = world.getDimensions().stream().collect(Collectors.toMap(
                Dimension::getAnchor,
                identity(),
                (u,v) -> { throw new IllegalStateException(String.format("Duplicate key %s", u)); },
                TreeMap::new));
        for (Dimension dimension: dimensions.values()) {
            final DimensionPropertiesEditor editor = new DimensionPropertiesEditor();
            editor.init(colourScheme, customBiomeManager, dimension, DimensionPropertiesEditor.Mode.EXPORT);
            jTabbedPane1.addTab(dimension.getName(), editor);
            dimensionPropertiesEditors.put(dimension.getAnchor(), editor);
        }
    }

    /**
     * Check whether a platform is compatible with the loaded world. If not,
     * reports the reason to the user with a popup and returns {@code false},
     * otherwise returns {@code true}.
     *
     * @param platform The platform to check for compatibility.
     * @return {@code true} is the platform is compatible with the loaded world.
     */
    @SuppressWarnings("HtmlRequiredLangAttribute") // Not real HTML
    private boolean checkCompatibility(Platform platform) {
        if (! platform.capabilities.contains(NAME_BASED)) {
            final Map<String, Set<String>> nameOnlyMaterials = gatherBlocksWithoutIds(world, platform);
            if (! nameOnlyMaterials.isEmpty()) {
                final StringBuilder sb = new StringBuilder();
                sb.append("<html>");
                sb.append("<p>The world cannot be exported in format ").append(platform.displayName).append(" because it contains the following incompatible block types:");
                sb.append("<table><tr><th align='left'>Block Type</th><th align='left'>Source</th></tr>");
                nameOnlyMaterials.forEach((name, sources) ->
                        sb.append("<tr><td>").append(name).append("</td><td>").append(String.join(", ", sources)).append("</td></tr>"));
                sb.append("</table>");
                beepAndShowError(this, sb.toString(), "Map Format Not Compatible");
                return false;
            }
        }
        final String incompatibilityReason = PlatformManager.getInstance().getPlatformProvider(platform).isCompatible(platform, world);
        if (incompatibilityReason != null) {
            beepAndShowError(this, String.format(/* language=HTML */ "<html>" +
                    "<p>The world cannot be exported in format %s because it is not compatible:</p>" +
                    "<p>%s</p>" +
                    "</html>", platform.displayName, incompatibilityReason), "Map Format Not Compatible");
            return false;
        }
        return true;
    }

    protected final void export(WorldExportSettings exportSettings) {
        exportSettings = (exportSettings != null)
                ? exportSettings
                : ((world.getExportSettings() != null) ? world.getExportSettings() : EXPORT_EVERYTHING);
        final boolean exportAllDimensions = exportSettings.getDimensionsToExport() == null, inhibitWarnings = (exportSettings != EXPORT_EVERYTHING);
        final Set<Point> selectedTiles = exportAllDimensions ? null : exportSettings.getTilesToExport();
        final int selectedDimension = exportAllDimensions ? DIM_NORMAL : exportSettings.getDimensionsToExport().iterator().next();

        // Check for errors
        if (! new File(fieldDirectory.getText().trim()).isDirectory()) {
            fieldDirectory.requestFocusInWindow();
            beepAndShowError(this, "The selected output directory does not exist or is not a directory.", "Error");
            return;
        }
        if (fieldName.getText().trim().isEmpty()) {
            fieldName.requestFocusInWindow();
            beepAndShowError(this, "You have not specified a name for the map.", "Error");
            return;
        }

        // Check for warnings
        final Platform platform = world.getPlatform();
        final StringBuilder sb = new StringBuilder("<ul>");
        boolean showWarning = false;
        for (DimensionPropertiesEditor editor: dimensionPropertiesEditors.values()) {
            final Generator generatorType = editor.getSelectedGeneratorType();
            final Dimension dimension = editor.getDimension();
            if ((editor.isPopulateSelected() || dimension.getAllLayers(true).contains(Populate.INSTANCE)) && (! platform.capabilities.contains(POPULATE))) {
                sb.append("<li>Population not supported for<br>map format " + platform.displayName + "; it will not have an effect");
                showWarning = true;
            } else if (exportAllDimensions || (selectedDimension == dimension.getAnchor().dim)) {
                // The dimension is going to be exported
                if ((generatorType == Generator.FLAT) && (editor.isPopulateSelected() || dimension.getAllLayers(true).contains(Populate.INSTANCE))) {
                    sb.append("<li>The Superflat world type is selected and Populate is in use.<br>Minecraft will <em>not</em> populate generated chunks for Superflat maps.");
                    showWarning = true;
                }
            }
            if ((generatorType != null) && (! platform.supportedGenerators.contains(generatorType))) {
                sb.append("<li>Map format " + platform.displayName + " does not support world type " + generatorType.getDisplayName() + ".<br>The world type will be reset to " + platform.supportedGenerators.get(0).getDisplayName() + ".");
                editor.setSelectedGeneratorType(platform.supportedGenerators.get(0));
                showWarning = true;
            }
        }
        if ((selectedTiles != null) && (selectedDimension == DIM_NORMAL)) {
            boolean spawnInSelection = false;
            Point spawnPoint = world.getSpawnPoint();
            for (Point tile: selectedTiles) {
                if ((spawnPoint.x >= (tile.x << 7)) && (spawnPoint.x < ((tile.x + 1) << 7)) && (spawnPoint.y >= (tile.y << 7)) && (spawnPoint.y < ((tile.y + 1) << 7))) {
                    spawnInSelection = true;
                    break;
                }
            }
            if (! spawnInSelection) {
                sb.append("<li>The spawn point is not inside the selected area.<br>It will temporarily be moved to the middle of the selected area.");
                showWarning = true;
            }
        }
        int disabledLayerCount = 0;
        for (Dimension dimension: world.getDimensions()) {
            for (CustomLayer customLayer: dimension.getCustomLayers()) {
                if ((customLayer.getExporterType() != null) && (! customLayer.isExport())) {
                    disabledLayerCount++;
                }
            }
        }
        if (disabledLayerCount > 0) {
            if (disabledLayerCount == 1) {
                sb.append("<li>There are disabled custom layers!<br>One layer is not going to be exported.");
            } else {
                sb.append("<li>There are disabled custom layers!<br>" + disabledLayerCount + " layers are not going to be exported.");
            }
            showWarning = showWarning || (! disableDisabledLayersWarning);
        }
        for (int i = 0; i < dataPacksListModel.size(); i++) {
            final File dataPackFile = dataPacksListModel.getElementAt(i);
            if (! dataPackFile.exists()) {
                sb.append("<li>Data pack file " + dataPackFile.getName() + " cannot be found.<br>It will not be installed.");
                showWarning = true;
            } else if (! dataPackFile.isFile()) {
                sb.append("<li>Data pack file " + dataPackFile.getName() + " is not a regular file.<br>It will not be installed.");
                showWarning = true;
            } else if (! dataPackFile.canRead()) {
                sb.append("<li>Data pack file " + dataPackFile.getName() + " is not accessible.<br>It will not be installed.");
                showWarning = true;
            }
        }
        sb.append("</ul>");
        if (showWarning) {
            final String warnings = sb.toString();
            if (inhibitWarnings && (warningsForWorld != null) && (warningsForWorld.get() == world) && warnings.equals(previouslyAcknowledgedWarnings)) {
                logger.warn("Skipping previously acknowledged warnings for this world: {}", previouslyAcknowledgedWarnings);
            } else {
                DesktopUtils.beep();
                String text = "<html>Please confirm that you want to export the world<br>" +
                        "notwithstanding the following warnings:<br>"
                        + warnings
                        + "Do you want to continue with the export?";
                if (inhibitWarnings) {
                    text += "<br>" +
                            "<br>" +
                            "<strong>Note:</strong> on the next Test Export this screen will be skipped<br>" +
                            "if the warnings are identical.</html>";
                }
                if (JOptionPane.showConfirmDialog(this, text, "Review Warnings", YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) != JOptionPane.YES_OPTION) {
                    previouslyAcknowledgedWarnings = null;
                    warningsForWorld = null;
                    return;
                }
                previouslyAcknowledgedWarnings = warnings;
                warningsForWorld = new WeakReference<>(world);
            }
        } else {
            previouslyAcknowledgedWarnings = null;
            warningsForWorld = null;
        }

        final File baseDir = new File(fieldDirectory.getText().trim());
        final String name = fieldName.getText().trim();

        // Make sure the minimum free disk space is met
        try {
            if (! cleanUpBackups(baseDir, null)) {
                return;
            }
        } catch (IOException e) {
            throw new RuntimeException("I/O error while cleaning backups", e);
        }

        if (! saveDimensionSettings()) {
            return;
        }
        if (! checkCompatibility(world.getPlatform())) {
            return;
        }

        world.setCreateGoodiesChest(checkBoxGoodies.isSelected());
        world.setGameType((GameType) comboBoxGameType.getSelectedItem());
        world.setAllowCheats(checkBoxAllowCheats.isSelected());
        world.setMapFeatures(checkBoxMapFeatures.isSelected());
        world.setDifficulty(comboBoxDifficulty.getSelectedIndex());
        world.setDataPacks(dataPacksListModel.isEmpty() ? null : Collections.list(dataPacksListModel.elements()));

        // Minecraft world border
        BorderSettings borderSettings = world.getBorderSettings();
        borderSettings.setCentreX((Integer) spinnerMcBorderCentreX.getValue());
        borderSettings.setCentreY((Integer) spinnerMcBorderCentreY.getValue());
        borderSettings.setSize((Integer) spinnerMcBorderSize.getValue());
//        borderSettings.setSafeZone((Integer) spinnerMcBorderBuffer.getValue());
//        borderSettings.setDamagePerBlock((Float) spinnerMcBorderDamage.getValue());
//        borderSettings.setWarningTime((Integer) spinnerMcBorderWarningTime.getValue());
//        borderSettings.setWarningBlocks((Integer) spinnerMcBorderWarningDistance.getValue());

        fieldDirectory.setEnabled(false);
        fieldName.setEnabled(false);
        buttonSelectDirectory.setEnabled(false);
        buttonExport.setEnabled(false);
        buttonTestExport.setEnabled(false);
        buttonCancel.setEnabled(false);
        for (DimensionPropertiesEditor editor: dimensionPropertiesEditors.values()) {
            editor.setEnabled(false);
        }
        checkBoxGoodies.setEnabled(false);
        comboBoxGameType.setEnabled(false);
        checkBoxAllowCheats.setEnabled(false);
        checkBoxMapFeatures.setEnabled(false);
        comboBoxDifficulty.setEnabled(false);
        listDataPacks.setEnabled(false);
        buttonAddDataPack.setEnabled(false);
        buttonRemoveDataPack.setEnabled(false);

        final Configuration config = Configuration.getInstance();
        config.setExportDirectory(world.getPlatform(), baseDir);

        final ExportProgressDialog dialog = new ExportProgressDialog(this, world, exportSettings, baseDir, name, previouslyAcknowledgedWarnings);
        view.setInhibitUpdates(true);
        try {
            dialog.setVisible(true);
        } finally {
            view.setInhibitUpdates(false);
        }
        if (! dialog.isAllowRetry()) {
            ok();
        } else {
            fieldName.setEnabled(true);
            buttonCancel.setEnabled(true);
            for (DimensionPropertiesEditor editor: dimensionPropertiesEditors.values()) {
                editor.setEnabled(true);
            }
            checkBoxGoodies.setEnabled(true);
            comboBoxGameType.setEnabled(true);
            checkBoxMapFeatures.setEnabled(true);
            listDataPacks.setEnabled(platform.capabilities.contains(DATA_PACKS));
            setControlStates();
        }
    }

    private boolean saveDimensionSettings() {
        for (DimensionPropertiesEditor editor: dimensionPropertiesEditors.values()) {
            if (! editor.saveSettings()) {
                jTabbedPane1.setSelectedComponent(editor);
                return false;
            }
        }
        return true;
    }
    
    private void testExport() {
        final TestExportDialog dialog = new TestExportDialog(this, world, colourScheme, customBiomeManager, hiddenLayers, contourLines, contourSeparation, lightOrigin);
        dialog.setVisible(true);
        if (! dialog.isCancelled()) {
            export(world.getExportSettings());
        }
    }

    private void setControlStates() {
        boolean notHardcore = comboBoxGameType.getSelectedItem() != HARDCORE;
        final boolean platformSupported = supportedPlatforms.contains(world.getPlatform());
        checkBoxAllowCheats.setEnabled((world.getPlatform() != JAVA_MCREGION) && notHardcore);
        comboBoxDifficulty.setEnabled(notHardcore);
        fieldDirectory.setEnabled(platformSupported);
        buttonSelectDirectory.setEnabled(platformSupported);
        buttonExport.setEnabled(platformSupported);
        buttonTestExport.setEnabled(platformSupported);
        final boolean dataPacksEnabled = listDataPacks.isEnabled();
        buttonAddDataPack.setEnabled(dataPacksEnabled);
        buttonRemoveDataPack.setEnabled(dataPacksEnabled && (listDataPacks.getSelectedIndex() != -1));
        if (! platformSupported) {
            buttonExport.setToolTipText(labelPlatformWarning.getToolTipText());
            buttonTestExport.setToolTipText(labelPlatformWarning.getToolTipText());
        } else {
            buttonExport.setToolTipText(null);
            buttonTestExport.setToolTipText(null);
        }
    }

    private void selectDir() {
        // Can't use FileUtils.selectFileForOpen() since it doesn't support
        // selecting a directory
        JFileChooser fileChooser = new JFileChooser();
        fileChooser.setSelectedFile(new File(fieldDirectory.getText().trim()));
        fileChooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (doWithoutExceptionReporting(() -> fileChooser.showOpenDialog(this)) == JFileChooser.APPROVE_OPTION) {
            fieldDirectory.setText(fileChooser.getSelectedFile().getAbsolutePath());
        }
    }
    
    private void changePlatform() {
        if (! saveDimensionSettings()) {
            return;
        }
        if (App.getInstance().changeWorldHeight(this)) {
            while (jTabbedPane1.getTabCount() > 1) {
                jTabbedPane1.removeTabAt(jTabbedPane1.getTabCount() - 1);
            }
            createDimensionPropertiesEditors();
            platformChanged();
        }
    }

    private void addDataPack() {
        final File dataPackFile = selectFileForOpen(this, "Select a data pack", null, new FileFilter() {
            @Override
            public String getExtensions() {
                return "*.zip";
            }

            @Override
            public boolean accept(File f) {
                return f.isDirectory() || f.getName().toLowerCase().endsWith(".zip");
            }

            @Override
            public String getDescription() {
                return "Data packs (*.zip)";
            }
        });
        if (dataPackFile != null) {
            if (! isDataPackFile(dataPackFile)) {
                beepAndShowError(this, "The selected file \"" + dataPackFile.getName() + "\" is not a Minecraft data pack.", "Not A Data Pack");
                return;
            } else if (dataPackFile.getName().equalsIgnoreCase("worldpainter.zip")) {
                beepAndShowError(this, "The WorldPainter data pack is managed by WorldPainter.", "Cannot Add WorldPainter Data Pack");
                return;
            } else {
                for (Enumeration<File> e = dataPacksListModel.elements(); e.hasMoreElements(); ) {
                    final File existingDataPack = e.nextElement();
                    if (existingDataPack.getName().equalsIgnoreCase(dataPackFile.getName())) {
                        if (JOptionPane.showConfirmDialog(this, "There is already a data pack selected with the mame \"" + dataPackFile.getName() + "\"\nDo you want to replaced it?", "Data Pack Name Already Present", YES_NO_OPTION) == YES_OPTION) {
                            dataPacksListModel.removeElement(existingDataPack);
                            break;
                        } else {
                            return;
                        }
                    }
                }
            }
            dataPacksListModel.addElement(dataPackFile);
        }
    }

    private void removeSelectedDataPacks() {
        final int[] selectedIndices = listDataPacks.getSelectedIndices();
        for (int i = selectedIndices.length - 1; i >= 0; i--) {
            dataPacksListModel.remove(selectedIndices[i]);
        }
    }

    /**
     * Set up the components and put them in the window.
     */
    private void initComponents() {
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setTitle("Exporting");

        buttonSelectDirectory.setToolTipText("Choose another folder");
        buttonSelectDirectory.addActionListener(event -> selectDir());
        buttonPlatform.setToolTipText("Change the map format");
        buttonPlatform.addActionListener(event -> changePlatform());
        labelPlatformWarning.setIcon(new ImageIcon(getClass().getResource("/org/pepsoft/worldpainter/icons/error.png")));
        labelPlatformWarning.setToolTipText("<html>This map format is unknown and cannot be Exported. Most likely it<br>\nis supported by a plugin that is not installed or cannot be loaded.</html>");
        comboBoxGameType.addActionListener(event -> gameTypeChanged());
        checkBoxAllowCheats.setToolTipText("Whether to allow cheats (single player commands)");
        checkBoxGoodies.setToolTipText("Include a chest with tools and resources near spawn for you as the level designer");
        listDataPacks.setVisibleRowCount(4);
        listDataPacks.setFixedCellHeight(listDataPacks.getFontMetrics(listDataPacks.getFont()).getHeight() + SettingsForm.scale(3));
        // So that you can see where it is when it is empty
        listDataPacks.setBackground(UIManager.getColor("TextField.background"));
        listDataPacks.addListSelectionListener(event -> setControlStates());
        buttonAddDataPack.setToolTipText("Add a data pack");
        buttonAddDataPack.addActionListener(event -> addDataPack());
        buttonRemoveDataPack.setToolTipText("Remove the selected data pack(s)");
        buttonRemoveDataPack.addActionListener(event -> removeSelectedDataPacks());
        buttonTestExport.addActionListener(event -> testExport());
        buttonExport.addActionListener(event -> export(EXPORT_EVERYTHING));
        buttonCancel.addActionListener(event -> cancel());

        worldForm.section("World")
                .row("Folder:", fieldDirectory, buttonSelectDirectory)
                .row("Name:", fieldName)
                .row("Map format:", labelPlatform, labelPlatformWarning, buttonPlatform);
        gameForm.section("Game")
                .row("Mode:", comboBoxGameType)
                .row("Difficulty:", comboBoxDifficulty)
                .option(checkBoxAllowCheats)
                .option(checkBoxMapFeatures)
                .option(checkBoxGoodies);
        final SettingsForm border = new SettingsForm()
                .section("World border")
                .row("Centre:", "x", spinnerMcBorderCentreX, "z", spinnerMcBorderCentreY)
                .row("Size:", spinnerMcBorderSize, "blocks");
        final SettingsForm dataPacks = new SettingsForm()
                .section("Data packs")
                .wide(new JScrollPane(listDataPacks))
                .wide(buttonAddDataPack, buttonRemoveDataPack, SettingsForm.createNote("Use at your own risk: WorldPainter does not check whether they are valid or meant for this version."));

        jTabbedPane1.addTab("General", SettingsForm.page(worldForm, SettingsForm.columns(gameForm, border), dataPacks));
        getContentPane().add(jTabbedPane1, BorderLayout.CENTER);
        getContentPane().add(SettingsForm.buttons(buttonTestExport, buttonExport, buttonCancel), BorderLayout.SOUTH);
    }

    private void platformChanged() {
        Platform newPlatform = world.getPlatform();
        labelPlatform.setText(newPlatform.displayName);
        GameType gameType = (GameType) comboBoxGameType.getSelectedItem();
        comboBoxGameType.setModel(new DefaultComboBoxModel<>(newPlatform.supportedGameTypes.toArray(new GameType[newPlatform.supportedGameTypes.size()])));
        if (newPlatform.supportedGameTypes.contains(gameType)) {
            comboBoxGameType.setSelectedItem(gameType);
        } else {
            comboBoxGameType.setSelectedItem(SURVIVAL);
        }
        comboBoxGameType.setEnabled(newPlatform.supportedGameTypes.size() > 1);
        if (newPlatform != JAVA_MCREGION) {
            checkBoxAllowCheats.setSelected(gameType == CREATIVE);
        } else {
            checkBoxAllowCheats.setSelected(false);
        }
        listDataPacks.setEnabled(newPlatform.capabilities.contains(DATA_PACKS));

        if (supportedPlatforms.contains(newPlatform)) {
            labelPlatformWarning.setVisible(false);
            File exportDir = Configuration.getInstance().getExportDirectory(newPlatform);
            if ((exportDir == null) || (!exportDir.isDirectory())) {
                exportDir = PlatformManager.getInstance().getDefaultExportDir(newPlatform);
            }
            if ((exportDir != null) && exportDir.isDirectory()) {
                fieldDirectory.setText(exportDir.getAbsolutePath());
            }
        } else {
            labelPlatformWarning.setVisible(true);
        }

        checkBoxGoodies.setSelected(world.isCreateGoodiesChest());

        pack();
        setControlStates();
    }

    private void gameTypeChanged() {
        if ((world.getPlatform() != JAVA_MCREGION) && (comboBoxGameType.getSelectedItem() == CREATIVE)) {
            checkBoxAllowCheats.setSelected(true);
            comboBoxDifficulty.setSelectedIndex(DIFFICULTY_PEACEFUL);
        } else if (comboBoxGameType.getSelectedItem() == HARDCORE) {
            checkBoxAllowCheats.setSelected(false);
            comboBoxDifficulty.setSelectedIndex(DIFFICULTY_HARD);
        }
        setControlStates();
    }

    private final JTabbedPane jTabbedPane1 = new JTabbedPane(JTabbedPane.RIGHT);
    private final SettingsForm worldForm = new SettingsForm(), gameForm = new SettingsForm();
    private final JTextField fieldDirectory = new JTextField(), fieldName = new JTextField();
    private final JButton buttonSelectDirectory = new JButton("...");
    private final JLabel labelPlatform = new JLabel();
    private final JLabel labelPlatformWarning = new JLabel("<html><b>unknown format</b></html>");
    private final JButton buttonPlatform = new JButton("Change...");
    private final JComboBox<GameType> comboBoxGameType = new JComboBox<>();
    private final JComboBox<String> comboBoxDifficulty = new JComboBox<>(new String[] {"Peaceful", "Easy", "Normal", "Hard"});
    private final JCheckBox checkBoxAllowCheats = new JCheckBox("Allow cheats", true);
    private final JCheckBox checkBoxMapFeatures = new JCheckBox("Structures", true);
    private final JCheckBox checkBoxGoodies = new JCheckBox("Chest of goodies", true);
    private final JSpinner spinnerMcBorderCentreX = new JSpinner(new SpinnerNumberModel(0, -99999, 99999, 1));
    private final JSpinner spinnerMcBorderCentreY = new JSpinner(new SpinnerNumberModel(0, -99999, 99999, 1));
    private final JSpinner spinnerMcBorderSize = new JSpinner(new SpinnerNumberModel(0, 0, 60000000, 1));
    private final JList<File> listDataPacks = new JList<>();
    private final JButton buttonAddDataPack = new JButton("Add..."), buttonRemoveDataPack = new JButton("Remove");
    private final JButton buttonTestExport = new JButton("Test Export..."), buttonExport = new JButton("Export"), buttonCancel = new JButton("Cancel");

    private final World2 world;
    private final ColourScheme colourScheme;
    private final Set<Layer> hiddenLayers;
    private final boolean contourLines;
    private final int contourSeparation;
    private final TileRenderer.LightOrigin lightOrigin;
    private final CustomBiomeManager customBiomeManager;
    private final WorldPainter view;
    private final Map<Anchor, DimensionPropertiesEditor> dimensionPropertiesEditors = new HashMap<>();
    private final List<Platform> supportedPlatforms = new ArrayList<>();
    private final DefaultListModel<File> dataPacksListModel = new DefaultListModel<>();
    private boolean disableDisabledLayersWarning;

    private static String previouslyAcknowledgedWarnings;
    private static Reference<World2> warningsForWorld;

    private static final Logger logger = LoggerFactory.getLogger(ExportWorldDialog.class);
    private static final long serialVersionUID = 1L;
}