/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */

/*
 * PreferencesDialog.java
 *
 * Created on Apr 26, 2012, 3:18:17 PM
 */
package org.pepsoft.worldpainter;

import org.pepsoft.minecraft.*;
import org.pepsoft.util.GUIUtils;
import org.pepsoft.util.ProgressReceiver;
import org.pepsoft.worldpainter.update.Updater;
import org.pepsoft.worldpainter.TileRenderer.LightOrigin;
import org.pepsoft.worldpainter.exporting.ExportSettings;
import org.pepsoft.worldpainter.exporting.ExportSettingsEditor;
import org.pepsoft.worldpainter.plugins.PlatformManager;
import org.pepsoft.worldpainter.plugins.PlatformProvider;
import org.pepsoft.worldpainter.themes.SimpleTheme;
import org.pepsoft.worldpainter.themes.TerrainListCellRenderer;
import org.pepsoft.worldpainter.util.BackupUtils;
import org.pepsoft.worldpainter.util.EnumListCellRenderer;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.SortedMap;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

import static java.awt.BorderLayout.CENTER;
import static java.awt.BorderLayout.SOUTH;
import static java.awt.FlowLayout.RIGHT;
import static java.util.Arrays.asList;
import static java.util.Arrays.stream;
import static java.util.stream.Collectors.toList;
import static org.pepsoft.minecraft.Constants.DEFAULT_WATER_LEVEL;
import static org.pepsoft.util.swing.MessageUtils.showInfo;
import static org.pepsoft.util.swing.SpinnerUtils.setMaximum;
import static org.pepsoft.util.swing.SpinnerUtils.setMinimum;
import static org.pepsoft.worldpainter.DefaultPlugin.*;
import static org.pepsoft.worldpainter.Dimension.Anchor.NORMAL_DETAIL;
import static org.pepsoft.worldpainter.ExceptionHandler.handleException;
import static org.pepsoft.worldpainter.Generator.*;
import static org.pepsoft.worldpainter.HeightTransform.IDENTITY;
import static org.pepsoft.worldpainter.Platform.Capability.BLOCK_BASED;
import static org.pepsoft.worldpainter.Platform.Capability.NAME_BASED;
import static org.pepsoft.worldpainter.Terrain.GRASS;
import static org.pepsoft.worldpainter.Version.isSnapshot;
import static org.pepsoft.worldpainter.World2.DEFAULT_OCEAN_SEED;
import static org.pepsoft.worldpainter.util.WorldUtils.resizeDimension;

/**
 *
 * @author pepijn
 */
@SuppressWarnings({"unchecked", "rawtypes", "Convert2Lambda", "Anonymous2MethodRef", "unused", "FieldCanBeLocal"})
public class PreferencesDialog extends WorldPainterDialog {
    /** Creates new form PreferencesDialog */
    public PreferencesDialog(java.awt.Frame parent, ColourScheme colourScheme) {
        super(parent);
        this.colourScheme = colourScheme;
        
        initComponents();
        
        comboBoxSurfaceMaterial.setModel(new DefaultComboBoxModel(Terrain.PICK_LIST));
        comboBoxSurfaceMaterial.setRenderer(new TerrainListCellRenderer(colourScheme));
        comboBoxMode.setRenderer(new EnumListCellRenderer());
        comboBoxWorldType.setRenderer(new EnumListCellRenderer());

        List<AccelerationType> accelTypes = AccelerationType.getForThisOS();
        radioButtonAccelDefault.setEnabled(accelTypes.contains(AccelerationType.DEFAULT));
        radioButtonAccelDirect3D.setEnabled(accelTypes.contains(AccelerationType.DIRECT3D));
        radioButtonAccelOpenGL.setEnabled(accelTypes.contains(AccelerationType.OPENGL));
        radioButtonAccelQuartz.setEnabled(accelTypes.contains(AccelerationType.QUARTZ));
        radioButtonAccelUnaccelerated.setEnabled(accelTypes.contains(AccelerationType.UNACCELERATED));
        radioButtonAccelXRender.setEnabled(accelTypes.contains(AccelerationType.XRENDER));

        comboBoxPlatform.setModel(new DefaultComboBoxModel<>(PlatformManager.getInstance().getAllPlatforms().toArray(new Platform[0])));
        comboBoxPlatform.setRenderer(new PlatformListCellRenderer());

        final int logicalProcessorCount = Runtime.getRuntime().availableProcessors();
        ((SpinnerNumberModel) spinnerManualThreadCount.getModel()).setMaximum(logicalProcessorCount);
        spinnerManualThreadCount.setValue(logicalProcessorCount);

        loadSettings();
        createLayout();

        rootPane.setDefaultButton(buttonOK);
        scaleToUI();
        pack();
        setLocationRelativeTo(parent);
    }
    
    public void ok() {
        saveSettings();
        super.ok();
    }
    
    private void loadSettings() {
        programmaticChange = true;
        try {
            Configuration config = Configuration.getInstance();
            if (Main.privateContext == null) {
                checkBoxPing.setSelected(false);
                checkBoxPing.setEnabled(false);
                pingNotSet = true;
            } else if (config.getPingAllowed() != null) {
                checkBoxPing.setSelected(config.getPingAllowed());
            } else {
                checkBoxPing.setSelected(false);
                pingNotSet = true;
            }
            if (! Updater.isEnabled()) {
                checkBoxCheckForUpdates.setSelected(false);
                checkBoxCheckForUpdates.setEnabled(false);
            } else {
                checkBoxCheckForUpdates.setSelected(config.isCheckForUpdates());
            }
            if ("true".equals(System.getProperty("org.pepsoft.worldpainter.disableUndo"))) {
                checkBoxUndo.setSelected(false);
                checkBoxUndo.setEnabled(false);
                spinnerUndoLevels.setEnabled(false);
            } else {
                checkBoxUndo.setSelected(config.isUndoEnabled());
                spinnerUndoLevels.setValue(config.getUndoLevels());
            }

            checkBoxGrid.setSelected(config.isDefaultGridEnabled());
            spinnerGrid.setValue(config.getDefaultGridSize());
            checkBoxContours.setSelected(config.isDefaultContoursEnabled());
            spinnerContours.setValue(config.getDefaultContourSeparation());
            checkBoxViewDistance.setSelected(config.isDefaultViewDistanceEnabled());
            checkBoxWalkingDistance.setSelected(config.isDefaultWalkingDistanceEnabled());
            comboBoxLightDirection.setSelectedItem(config.getDefaultLightOrigin());
            checkBoxCircular.setSelected(config.isDefaultCircularWorld());
            spinnerBrushSize.setValue(config.getMaximumBrushSize());

            defaultTerrainAndLayerSettings = config.getDefaultTerrainAndLayerSettings(); // TODO this should be cloned too
            defaultExportSettings = (config.getDefaultExportSettings() != null) ? config.getDefaultExportSettings().clone() : null;
            checkBoxResourcesEverywhere.setSelected(config.getDefaultResourcesMinimumLevel() > 0);

            spinnerWidth.setValue(config.getDefaultWidth() * 128);
            spinnerHeight.setValue(config.getDefaultHeight() * 128);
            previousPlatform = config.getDefaultPlatform();
            comboBoxPlatform.setSelectedItem(previousPlatform);
            setControlStatesForPlatform();
            comboBoxHeight.setSelectedItem(config.getDefaultMaxHeight());
            if (config.isHilly()) {
                radioButtonHilly.setSelected(true);
            } else {
                radioButtonFlat.setSelected(true);
                spinnerRange.setEnabled(false);
                spinnerScale.setEnabled(false);
            }
            spinnerRange.setValue(Math.round(config.getDefaultRange()));
            spinnerScale.setValue((int) Math.round(config.getDefaultScale() * 100));
            spinnerGroundLevel.setValue(config.getLevel());
            spinnerWaterLevel.setValue(config.getWaterLevel());
            checkBoxLava.setSelected(config.isLava());
            checkBoxBeaches.setSelected(config.isBeaches());
            comboBoxSurfaceMaterial.setSelectedItem(config.getSurface());
            spinnerWorldBackups.setValue(config.getWorldFileBackups());
            checkBoxExtendedBlockIds.setSelected(config.isDefaultExtendedBlockIds());

            // Export settings
            checkBoxChestOfGoodies.setSelected(config.isDefaultCreateGoodiesChest());
            comboBoxWorldType.setSelectedItem(config.getDefaultGenerator().getType());
            generatorOptions = (config.getDefaultGenerator() instanceof CustomGenerator) ? ((CustomGenerator) config.getDefaultGenerator()).getName() : null;
            checkBoxStructures.setSelected(config.isDefaultMapFeatures());
            comboBoxMode.setSelectedItem(config.getDefaultGameType());
            checkBoxCheats.setSelected(config.isDefaultAllowCheats());

            previousMaxHeight = config.getDefaultMaxHeight();

            comboBoxLookAndFeel.setSelectedIndex(config.getLookAndFeel().ordinal());
            if (config.getUiScale() == 0.0f) {
                radioButtonUIScaleAuto.setSelected(true);
                sliderUIScale.setValue((int) (Main.AUTO_UI_SCALE * 100));
            } else {
                radioButtonUIScaleManual.setSelected(true);
                sliderUIScale.setValue((int) (config.getUiScale() * 100));
            }
            updateLabelUIScale();

            switch (config.getAccelerationType()) {
                case DEFAULT:
                    radioButtonAccelDefault.setSelected(true);
                    break;
                case DIRECT3D:
                    radioButtonAccelDirect3D.setSelected(true);
                    break;
                case OPENGL:
                    radioButtonAccelOpenGL.setSelected(true);
                    break;
                case QUARTZ:
                    radioButtonAccelQuartz.setSelected(true);
                    break;
                case UNACCELERATED:
                    radioButtonAccelUnaccelerated.setSelected(true);
                    break;
                case XRENDER:
                    radioButtonAccelXRender.setSelected(true);
                    break;
            }

            switch (config.getOverlayType()) {
                case OPTIMISE_ON_LOAD:
                    radioButtonOverlayOptimiseOnLoad.setSelected(true);
                    break;
                case SCALE_ON_LOAD:
                    radioButtonOverlayScaleOnLoad.setSelected(true);
                    break;
                case SCALE_ON_PAINT:
                    radioButtonOverlayScaleOnPaint.setSelected(true);
                    break;
            }

            checkBoxAutoSave.setSelected(config.isAutosaveEnabled());
            spinnerAutoSaveGuardTime.setValue(config.getAutosaveDelay() / 1000);
            spinnerAutoSaveInterval.setValue(config.getAutosaveInterval() / 1000);
            spinnerFreeSpaceForMaps.setValue(config.getMinimumFreeSpaceForMaps());
            checkBoxAutoDeleteBackups.setSelected(config.isAutoDeleteBackups());

            final String sysProp = System.getProperty("org.pepsoft.worldpainter.threads");
            final boolean maxThreadCountFixed = sysProp != null;
            if (maxThreadCountFixed) {
                radioButtonThreadCountManual.setSelected(true);
                spinnerManualThreadCount.setValue(Integer.parseInt(sysProp));
                radioButtonThreadCountAuto.setToolTipText("Overridden by org.pepsoft.worldpainter.threads advanced setting");
                radioButtonThreadCountManual.setToolTipText("Overridden by org.pepsoft.worldpainter.threads advanced setting");
                spinnerManualThreadCount.setToolTipText("Overridden by org.pepsoft.worldpainter.threads advanced setting");
            } else if (config.getMaxThreadCount() != null) {
                radioButtonThreadCountManual.setSelected(true);
                spinnerManualThreadCount.setValue(config.getMaxThreadCount());
            } else {
                radioButtonThreadCountAuto.setSelected(true);
            }
            radioButtonThreadCountAuto.setEnabled(! maxThreadCountFixed);
            radioButtonThreadCountManual.setEnabled(! maxThreadCountFixed);

            setControlStates();
        } finally {
            programmaticChange = false;
        }
    }
    
    private void saveSettings() {
        Configuration config = Configuration.getInstance();
        if (! pingNotSet) {
            config.setPingAllowed(checkBoxPing.isSelected());
        }
        if ((! "true".equals(System.getProperty("org.pepsoft.worldpainter.devMode")))
                && (! "true".equals(System.getProperty("org.pepsoft.worldpainter.disableUpdateCheck")))) {
            config.setCheckForUpdates(checkBoxCheckForUpdates.isSelected());
        }
        if (! "true".equals(System.getProperty("org.pepsoft.worldpainter.disableUndo"))) {
            config.setUndoEnabled(checkBoxUndo.isSelected());
            config.setUndoLevels(((Number) spinnerUndoLevels.getValue()).intValue());
        }
        config.setDefaultGridEnabled(checkBoxGrid.isSelected());
        config.setDefaultGridSize((Integer) spinnerGrid.getValue());
        config.setDefaultContoursEnabled(checkBoxContours.isSelected());
        config.setDefaultContourSeparation((Integer) spinnerContours.getValue());
        config.setDefaultViewDistanceEnabled(checkBoxViewDistance.isSelected());
        config.setDefaultWalkingDistanceEnabled(checkBoxWalkingDistance.isSelected());
        config.setDefaultLightOrigin((LightOrigin) comboBoxLightDirection.getSelectedItem());
        config.setDefaultWidth(((Integer) spinnerWidth.getValue()) / 128);
        // Set defaultCircularWorld *before* defaultHeight, otherwise defaultHeight might not take
        config.setDefaultCircularWorld(checkBoxCircular.isSelected());
        config.setDefaultHeight(((Integer) spinnerHeight.getValue()) / 128);
        final Platform platform = (Platform) comboBoxPlatform.getSelectedItem();
        config.setDefaultPlatform(platform);
        config.setDefaultMaxHeight((Integer) comboBoxHeight.getSelectedItem());
        config.setHilly(radioButtonHilly.isSelected());
        config.setDefaultRange(((Number) spinnerRange.getValue()).floatValue());
        config.setDefaultScale((Integer) spinnerScale.getValue() / 100.0);
        config.setLevel((Integer) spinnerGroundLevel.getValue());
        config.setWaterLevel((Integer) spinnerWaterLevel.getValue());
        config.setLava(checkBoxLava.isSelected());
        config.setBeaches(checkBoxBeaches.isSelected());
        config.setSurface((Terrain) comboBoxSurfaceMaterial.getSelectedItem());
        config.setWorldFileBackups((Integer) spinnerWorldBackups.getValue());
        config.setMaximumBrushSize((Integer) spinnerBrushSize.getValue());
        config.setDefaultExtendedBlockIds(checkBoxExtendedBlockIds.isSelected());
        
        // Export settings
        config.setDefaultCreateGoodiesChest(checkBoxChestOfGoodies.isSelected());
        final MapGenerator defaultGenerator;
        final Generator generatorType = (Generator) comboBoxWorldType.getSelectedItem();
        switch (generatorType) {
            case DEFAULT:
            case LARGE_BIOMES:
            case AMPLIFIED:
            case NETHER:
            case END:
                defaultGenerator = new SeededGenerator(generatorType, DEFAULT_OCEAN_SEED);
                break;
            case FLAT:
                defaultGenerator = new SuperflatGenerator(SuperflatPreset.defaultPreset(platform));
                break;
            default:
                throw new InternalError("Generator type " + generatorType + " not supported");
        }
        config.setDefaultGenerator(defaultGenerator);
        config.setDefaultMapFeatures(checkBoxStructures.isSelected());
        config.setDefaultGameType((GameType) comboBoxMode.getSelectedItem());
        config.setDefaultAllowCheats(checkBoxCheats.isSelected());

        config.setLookAndFeel(Configuration.LookAndFeel.values()[comboBoxLookAndFeel.getSelectedIndex()]);
        if (radioButtonUIScaleAuto.isSelected()) {
            config.setUiScale(0.0f);
        } else {
            config.setUiScale(sliderUIScale.getValue() / 100.0f);
        }
        
        if (radioButtonAccelDefault.isSelected()) {
            config.setAccelerationType(AccelerationType.DEFAULT);
        } else if (radioButtonAccelDirect3D.isSelected()) {
            config.setAccelerationType(AccelerationType.DIRECT3D);
        } else if (radioButtonAccelOpenGL.isSelected()) {
            config.setAccelerationType(AccelerationType.OPENGL);
        } else if (radioButtonAccelQuartz.isSelected()) {
            config.setAccelerationType(AccelerationType.QUARTZ);
        } else if (radioButtonAccelUnaccelerated.isSelected()) {
            config.setAccelerationType(AccelerationType.UNACCELERATED);
        } else if (radioButtonAccelXRender.isSelected()) {
            config.setAccelerationType(AccelerationType.XRENDER);
        }
        
        if (radioButtonOverlayOptimiseOnLoad.isSelected()) {
            config.setOverlayType(Configuration.OverlayType.OPTIMISE_ON_LOAD);
        } else if (radioButtonOverlayScaleOnLoad.isSelected()) {
            config.setOverlayType(Configuration.OverlayType.SCALE_ON_LOAD);
        } else if (radioButtonOverlayScaleOnPaint.isSelected()) {
            config.setOverlayType(Configuration.OverlayType.SCALE_ON_PAINT);
        }
        
        config.setAutosaveEnabled(checkBoxAutoSave.isSelected());
        config.setAutosaveDelay(((Integer) spinnerAutoSaveGuardTime.getValue()) * 1000);
        config.setAutosaveInterval(((Integer) spinnerAutoSaveInterval.getValue()) * 1000);
        config.setMinimumFreeSpaceForMaps((Integer) spinnerFreeSpaceForMaps.getValue());
        config.setAutoDeleteBackups(checkBoxAutoDeleteBackups.isSelected());

        config.setDefaultExportSettings(defaultExportSettings);
        config.setDefaultResourcesMinimumLevel(checkBoxResourcesEverywhere.isSelected() ? 8 : 0);

        if (radioButtonThreadCountManual.isEnabled()) {
            if (radioButtonThreadCountAuto.isSelected()) {
                config.setMaxThreadCount(null);
            } else {
                config.setMaxThreadCount((int) spinnerManualThreadCount.getValue());
            }
        }

        try {
            config.save();

            // Store the acceleration type and manual GUI scale separately, because we need them before we can
            // load the config:
            Preferences prefs = Preferences.userNodeForPackage(Main.class);
            prefs.put((isSnapshot() ? "snapshot." : "") + "accelerationType", config.getAccelerationType().name());
            prefs.flush();
            prefs = Preferences.userNodeForPackage(GUIUtils.class);
            prefs.putFloat((isSnapshot() ? "snapshot." : "") + "manualUIScale", config.getUiScale());
            prefs.flush();
        } catch (IOException | BackingStoreException e) {
            handleException(e, this);
        }
    }
    
    private void setControlStates() {
        spinnerUndoLevels.setEnabled(checkBoxUndo.isSelected());
        final boolean hilly = radioButtonHilly.isSelected();
        spinnerRange.setEnabled(hilly);
        spinnerScale.setEnabled(hilly);
        spinnerHeight.setEnabled(! checkBoxCircular.isSelected());
        buttonModePreset.setEnabled(comboBoxWorldType.getSelectedItem() == FLAT);
        final boolean autosaveEnabled = checkBoxAutoSave.isSelected();
        final boolean autosaveInhibited = Configuration.getInstance().isAutosaveInhibited();
        checkBoxAutoSave.setEnabled(! autosaveInhibited);
        spinnerAutoSaveGuardTime.setEnabled(autosaveEnabled && (! autosaveInhibited));
        spinnerAutoSaveInterval.setEnabled(autosaveEnabled && (! autosaveInhibited));
        sliderUIScale.setEnabled(radioButtonUIScaleManual.isSelected());
        spinnerManualThreadCount.setEnabled(radioButtonThreadCountManual.isSelected() && radioButtonThreadCountManual.isEnabled());
    }

    private void updateLabelUIScale() {
        if (radioButtonUIScaleAuto.isSelected()) {
            labelUIScale.setText((int) (Main.AUTO_UI_SCALE * 100) + "%");
        } else {
            labelUIScale.setText(sliderUIScale.getValue() + "%");
        }
    }
    
    private void editTerrainAndLayerSettings() {
        Configuration config = Configuration.getInstance();
        defaultTerrainAndLayerSettings.getWorld().setPlatform((Platform) comboBoxPlatform.getSelectedItem());
        DimensionPropertiesDialog dialog = new DimensionPropertiesDialog(this, defaultTerrainAndLayerSettings, colourScheme, null, true);
        dialog.setVisible(true);
        TileFactory tileFactory = defaultTerrainAndLayerSettings.getTileFactory();
        if ((tileFactory instanceof HeightMapTileFactory)
                && (((HeightMapTileFactory) tileFactory).getTheme() instanceof SimpleTheme)) {
            HeightMapTileFactory heightMapTileFactory = (HeightMapTileFactory) tileFactory;
            SimpleTheme theme = (SimpleTheme) ((HeightMapTileFactory) tileFactory).getTheme();
            checkBoxBeaches.setSelected(theme.isBeaches());
            int waterLevel = heightMapTileFactory.getWaterHeight();
            spinnerWaterLevel.setValue(waterLevel);
            defaultTerrainAndLayerSettings.setBorderLevel(heightMapTileFactory.getWaterHeight());
            SortedMap<Integer, Terrain> terrainRanges = theme.getTerrainRanges();
            comboBoxSurfaceMaterial.setSelectedItem(terrainRanges.get(terrainRanges.headMap(waterLevel + 3).lastKey()));
        }
    }
    
    private void cleanUpBackupsNow() {
        Configuration config = Configuration.getInstance();
        int oldMinimumFreeSpaceForMaps = config.getMinimumFreeSpaceForMaps();
        config.setMinimumFreeSpaceForMaps((Integer) spinnerFreeSpaceForMaps.getValue());
        try {
            BackupUtils.cleanUpBackups(null, this);
        } catch (IOException e) {
            throw new RuntimeException("I/O error while cleaning backups", e);
        } finally {
            config.setMinimumFreeSpaceForMaps(oldMinimumFreeSpaceForMaps);
        }
    }

    private void platformSelected() {
        if (programmaticChange) {
            return;
        }
        programmaticChange = true;
        try {
            final Platform platform = (Platform) comboBoxPlatform.getSelectedItem();
            final Generator currentGenerator = (Generator) comboBoxWorldType.getSelectedItem();
            final List<Generator> supportedGenerators = new ArrayList<>(platform.supportedGenerators);
            supportedGenerators.retainAll(asList(DEFAULT, LARGE_BIOMES, AMPLIFIED, NETHER, END, FLAT));
            comboBoxWorldType.setModel(new DefaultComboBoxModel<>(supportedGenerators.toArray(new Generator[0])));
            if ((currentGenerator != null) && supportedGenerators.contains(currentGenerator)) {
                comboBoxWorldType.setSelectedItem(currentGenerator);
            }
            final Integer currentMaxHeight = (Integer) comboBoxHeight.getSelectedItem();
            final boolean useStandardMaxHeight = (currentMaxHeight == null) || (currentMaxHeight == previousPlatform.standardMaxHeight);
            final List<Integer> supportedMaxHeights = stream(platform.maxHeights).boxed().collect(toList());
            comboBoxHeight.setModel(new DefaultComboBoxModel<>(supportedMaxHeights.toArray(new Integer[0])));
            final int newMinHeight = platform.minZ /* TODO: make configurable */, newMaxHeight;
            if ((! useStandardMaxHeight) && supportedMaxHeights.contains(currentMaxHeight)) {
                newMaxHeight = currentMaxHeight;
            } else {
                newMaxHeight = platform.standardMaxHeight;
            }
            comboBoxHeight.setSelectedItem(newMaxHeight);
            setMinimum(spinnerGroundLevel, newMinHeight);
            setMaximum(spinnerGroundLevel, newMaxHeight - 1);
            setMinimum(spinnerWaterLevel, newMinHeight);
            setMaximum(spinnerWaterLevel, newMaxHeight - 1);
            setMinimum(spinnerRange, newMinHeight);
            setMaximum(spinnerRange, newMaxHeight - 1);
            final GameType currentGameType = (GameType) comboBoxMode.getSelectedItem();
            final List<GameType> supportedGameTypes = platform.supportedGameTypes;
            comboBoxMode.setModel(new DefaultComboBoxModel<>(supportedGameTypes.toArray(new GameType[0])));
            if ((currentGameType != null) && supportedGameTypes.contains(currentGameType)) {
                comboBoxMode.setSelectedItem(currentGameType);
            }
            checkBoxChestOfGoodies.setEnabled((platform != JAVA_ANVIL_1_15) && (platform != JAVA_ANVIL_1_17)); // TODO why?!?!
            checkBoxExtendedBlockIds.setEnabled(platform.capabilities.contains(BLOCK_BASED) && (!platform.capabilities.contains(NAME_BASED)) && (platform != JAVA_MCREGION));
            try {
                resizeDimension(defaultTerrainAndLayerSettings, newMinHeight, newMaxHeight, IDENTITY, true, null);
            } catch (ProgressReceiver.OperationCancelled e) {
                throw new InternalError(); // Can't happen since we don't pass in a ProgressReceiver
            }

            // Check whether this platform supports the current default export settings (or any export settings)
            final PlatformProvider platformProvider = PlatformManager.getInstance().getPlatformProvider(platform);
            final ExportSettings platformDefaultExportSettings = platformProvider.getDefaultExportSettings(platform);
            if (platformDefaultExportSettings != null) {
                buttonExportSettings.setEnabled(true);
                if ((defaultExportSettings != null) && (platformDefaultExportSettings.getClass() != defaultExportSettings.getClass())) {
                    defaultExportSettings = null;
                }
            } else {
                defaultExportSettings = null;
                buttonExportSettings.setEnabled(false);
            }

            previousPlatform = platform;
        } finally {
            programmaticChange = false;
        }
    }

    private void setControlStatesForPlatform() {
        final Configuration config = Configuration.getInstance();
        final Platform platform = config.getDefaultPlatform();
        final List<Generator> supportedGenerators = new ArrayList<>(platform.supportedGenerators);
        supportedGenerators.retainAll(asList(DEFAULT, LARGE_BIOMES, AMPLIFIED, NETHER, END, FLAT));
        comboBoxWorldType.setModel(new DefaultComboBoxModel<>(supportedGenerators.toArray(new Generator[0])));
        final List<Integer> supportedMaxHeights = stream(platform.maxHeights).boxed().collect(toList());
        comboBoxHeight.setModel(new DefaultComboBoxModel<>(supportedMaxHeights.toArray(new Integer[0])));
        final List<GameType> supportedGameTypes = platform.supportedGameTypes;
        comboBoxMode.setModel(new DefaultComboBoxModel<>(supportedGameTypes.toArray(new GameType[0])));
        checkBoxChestOfGoodies.setEnabled((platform != JAVA_ANVIL_1_15) && (platform != JAVA_ANVIL_1_17)); // TODO why?!?!
        checkBoxExtendedBlockIds.setEnabled(platform.capabilities.contains(BLOCK_BASED) && (!platform.capabilities.contains(NAME_BASED)) && (platform != JAVA_MCREGION));

        // Check whether this platform supports the current default export settings (or any export settings)
        final PlatformProvider platformProvider = PlatformManager.getInstance().getPlatformProvider(platform);
        final ExportSettings platformDefaultExportSettings = platformProvider.getDefaultExportSettings(platform);
        if (platformDefaultExportSettings != null) {
            buttonExportSettings.setEnabled(true);
        } else {
            buttonExportSettings.setEnabled(false);
        }

        final int maxHeight = config.getDefaultMaxHeight();
        ((SpinnerNumberModel) spinnerGroundLevel.getModel()).setMaximum(maxHeight - 1);
        ((SpinnerNumberModel) spinnerWaterLevel.getModel()).setMaximum(maxHeight - 1);
        ((SpinnerNumberModel) spinnerRange.getModel()).setMaximum(maxHeight - 1);
    }

    private void editDefaultExportSettings() {
        final Platform platform = (Platform) comboBoxPlatform.getSelectedItem();
        final PlatformProvider platformProvider = PlatformManager.getInstance().getPlatformProvider(platform);
        final ExportSettings platformDefaultExportSettings = platformProvider.getDefaultExportSettings(platform);
        if (platformDefaultExportSettings != null) {
            final ExportSettingsEditor editor = platformProvider.getExportSettingsEditor(platform);
            if ((defaultExportSettings != null) && (defaultExportSettings.getClass() == platformDefaultExportSettings.getClass())) {
                editor.setExportSettings(defaultExportSettings);
            } else {
                editor.setExportSettings(platformDefaultExportSettings);
            }
            final WorldPainterDialog dialog = new WorldPainterDialog(this);
            dialog.setTitle("Configure Default Post Processing Settings");
            dialog.getContentPane().add(editor, CENTER);
            final JPanel panel = new JPanel(new FlowLayout(RIGHT));
            final boolean[] reset = { false };
            panel.add(new JButton(new AbstractAction("Reset") {
                @Override
                public void actionPerformed(ActionEvent e) {
                    reset[0] = true;
                    dialog.ok();
                }
            }));
            final JButton okButton = new JButton(new AbstractAction("OK") {
                @Override
                public void actionPerformed(ActionEvent e) {
                    dialog.ok();
                }
            });
            panel.add(okButton);
            panel.add(new JButton(new AbstractAction("Cancel") {
                @Override
                public void actionPerformed(ActionEvent e) {
                    dialog.cancel();
                }
            }));
            dialog.getContentPane().add(panel, SOUTH);
            dialog.getRootPane().setDefaultButton(okButton);
            dialog.pack();
            dialog.setLocationRelativeTo(this);
            dialog.setVisible(true);
            if (! dialog.isCancelled()) {
                if (reset[0]) {
                    defaultExportSettings = null;
                    showInfo(this, "Default post processing settings reset to default values.", "Default Post Processing Settings Reset");
                } else {
                    defaultExportSettings = editor.getExportSettings();
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void initComponents() {

        buttonGroup1 = new javax.swing.ButtonGroup();
        buttonGroup2 = new javax.swing.ButtonGroup();
        buttonGroup3 = new javax.swing.ButtonGroup();
        buttonGroup4 = new javax.swing.ButtonGroup();
        buttonGroup5 = new javax.swing.ButtonGroup();
        checkBoxPing = new javax.swing.JCheckBox();
        checkBoxCheckForUpdates = new javax.swing.JCheckBox();
        spinnerWorldBackups = new javax.swing.JSpinner();
        comboBoxLookAndFeel = new javax.swing.JComboBox();
        checkBoxAutoSave = new javax.swing.JCheckBox();
        spinnerAutoSaveGuardTime = new javax.swing.JSpinner();
        spinnerAutoSaveInterval = new javax.swing.JSpinner();
        checkBoxUndo = new javax.swing.JCheckBox();
        spinnerUndoLevels = new javax.swing.JSpinner();
        sliderUIScale = new javax.swing.JSlider();
        labelUIScale = new javax.swing.JLabel();
        radioButtonUIScaleAuto = new javax.swing.JRadioButton();
        radioButtonUIScaleManual = new javax.swing.JRadioButton();
        spinnerFreeSpaceForMaps = new javax.swing.JSpinner();
        checkBoxAutoDeleteBackups = new javax.swing.JCheckBox();
        buttonCleanUpBackupsNow = new javax.swing.JButton();
        checkBoxGrid = new javax.swing.JCheckBox();
        checkBoxContours = new javax.swing.JCheckBox();
        checkBoxViewDistance = new javax.swing.JCheckBox();
        comboBoxLightDirection = new javax.swing.JComboBox();
        spinnerGrid = new javax.swing.JSpinner();
        spinnerContours = new javax.swing.JSpinner();
        checkBoxWalkingDistance = new javax.swing.JCheckBox();
        spinnerBrushSize = new javax.swing.JSpinner();
        spinnerWidth = new javax.swing.JSpinner();
        spinnerHeight = new javax.swing.JSpinner();
        comboBoxHeight = new javax.swing.JComboBox<>();
        radioButtonHilly = new javax.swing.JRadioButton();
        spinnerRange = new javax.swing.JSpinner();
        spinnerScale = new javax.swing.JSpinner();
        radioButtonFlat = new javax.swing.JRadioButton();
        checkBoxCircular = new javax.swing.JCheckBox();
        spinnerGroundLevel = new javax.swing.JSpinner();
        spinnerWaterLevel = new javax.swing.JSpinner();
        checkBoxLava = new javax.swing.JCheckBox();
        checkBoxBeaches = new javax.swing.JCheckBox();
        comboBoxSurfaceMaterial = new javax.swing.JComboBox();
        checkBoxExtendedBlockIds = new javax.swing.JCheckBox();
        buttonReset = new javax.swing.JButton();
        buttonTerrainAndLayerSettings = new javax.swing.JButton();
        checkBoxChestOfGoodies = new javax.swing.JCheckBox();
        comboBoxWorldType = new javax.swing.JComboBox<>();
        buttonModePreset = new javax.swing.JButton();
        checkBoxStructures = new javax.swing.JCheckBox();
        comboBoxMode = new javax.swing.JComboBox<>();
        checkBoxCheats = new javax.swing.JCheckBox();
        comboBoxPlatform = new javax.swing.JComboBox<>();
        buttonExportSettings = new javax.swing.JButton();
        checkBoxResourcesEverywhere = new javax.swing.JCheckBox();
        radioButtonAccelDefault = new javax.swing.JRadioButton();
        radioButtonAccelDirect3D = new javax.swing.JRadioButton();
        radioButtonAccelOpenGL = new javax.swing.JRadioButton();
        radioButtonAccelQuartz = new javax.swing.JRadioButton();
        radioButtonAccelXRender = new javax.swing.JRadioButton();
        radioButtonAccelUnaccelerated = new javax.swing.JRadioButton();
        radioButtonOverlayScaleOnLoad = new javax.swing.JRadioButton();
        radioButtonOverlayOptimiseOnLoad = new javax.swing.JRadioButton();
        radioButtonOverlayScaleOnPaint = new javax.swing.JRadioButton();
        radioButtonThreadCountAuto = new javax.swing.JRadioButton();
        radioButtonThreadCountManual = new javax.swing.JRadioButton();
        spinnerManualThreadCount = new javax.swing.JSpinner();
        buttonCancel = new javax.swing.JButton();
        buttonOK = new javax.swing.JButton();

        setDefaultCloseOperation(javax.swing.WindowConstants.DISPOSE_ON_CLOSE);
        setTitle("Preferences");

        checkBoxPing.setSelected(true);
        checkBoxPing.setText("Send usage information to the developer of WorldPainter");
        checkBoxPing.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxPingActionPerformed(evt);
            }
        });

        checkBoxCheckForUpdates.setSelected(true);
        checkBoxCheckForUpdates.setText("Check for updates at the start");

        spinnerWorldBackups.setModel(new javax.swing.SpinnerNumberModel(3, 0, null, 1));

        comboBoxLookAndFeel.setModel(new javax.swing.DefaultComboBoxModel(new String[] { "System", "Metal", "Nimbus", "Dark Metal", "Dark Nimbus", "Axiom" }));
        comboBoxLookAndFeel.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                comboBoxLookAndFeelActionPerformed(evt);
            }
        });

        checkBoxAutoSave.setSelected(true);
        checkBoxAutoSave.setText("Save automatically");
        checkBoxAutoSave.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxAutoSaveActionPerformed(evt);
            }
        });

        spinnerAutoSaveGuardTime.setModel(new javax.swing.SpinnerNumberModel(10, 1, 999, 1));

        spinnerAutoSaveInterval.setModel(new javax.swing.SpinnerNumberModel(300, 1, 9999, 1));

        checkBoxUndo.setSelected(true);
        checkBoxUndo.setText("Undo");
        checkBoxUndo.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxUndoActionPerformed(evt);
            }
        });

        spinnerUndoLevels.setModel(new javax.swing.SpinnerNumberModel(25, 1, 999, 1));

        sliderUIScale.setMajorTickSpacing(25);
        sliderUIScale.setMaximum(400);
        sliderUIScale.setMinimum(25);
        sliderUIScale.setSnapToTicks(true);
        sliderUIScale.setValue(100);
        sliderUIScale.setEnabled(false);
        sliderUIScale.addChangeListener(new javax.swing.event.ChangeListener() {
            public void stateChanged(javax.swing.event.ChangeEvent evt) {
                sliderUIScaleStateChanged(evt);
            }
        });

        labelUIScale.setText("100 %");

        buttonGroup4.add(radioButtonUIScaleAuto);
        radioButtonUIScaleAuto.setText("Automatic");
        radioButtonUIScaleAuto.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                radioButtonUIScaleAutoActionPerformed(evt);
            }
        });

        buttonGroup4.add(radioButtonUIScaleManual);
        radioButtonUIScaleManual.setText("Manual");
        radioButtonUIScaleManual.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                radioButtonUIScaleManualActionPerformed(evt);
            }
        });

        spinnerFreeSpaceForMaps.setModel(new javax.swing.SpinnerNumberModel(2, 1, 999, 1));

        checkBoxAutoDeleteBackups.setSelected(true);
        checkBoxAutoDeleteBackups.setText("Offer to delete old map backups when there is less");
        checkBoxAutoDeleteBackups.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxAutoDeleteBackupsActionPerformed(evt);
            }
        });

        buttonCleanUpBackupsNow.setText("Clean up now");
        buttonCleanUpBackupsNow.setToolTipText("Delete backups, oldest first, until there is at least the indicated amount of space free");
        buttonCleanUpBackupsNow.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                buttonCleanUpBackupsNowActionPerformed(evt);
            }
        });

        checkBoxGrid.setText("Grid");

        checkBoxContours.setSelected(true);
        checkBoxContours.setText("Contour lines");

        checkBoxViewDistance.setText("View distance");

        comboBoxLightDirection.setModel(new DefaultComboBoxModel(LightOrigin.values()));
        comboBoxLightDirection.setRenderer(new EnumListCellRenderer());

        spinnerGrid.setModel(new javax.swing.SpinnerNumberModel(128, 2, 999, 1));

        spinnerContours.setModel(new javax.swing.SpinnerNumberModel(10, 2, 999, 1));

        checkBoxWalkingDistance.setText("Walking distance");

        spinnerBrushSize.setModel(new javax.swing.SpinnerNumberModel(300, 100, null, 10));

        spinnerWidth.setModel(new javax.swing.SpinnerNumberModel(640, 128, null, 128));
        spinnerWidth.addChangeListener(new javax.swing.event.ChangeListener() {
            public void stateChanged(javax.swing.event.ChangeEvent evt) {
                spinnerWidthStateChanged(evt);
            }
        });

        spinnerHeight.setModel(new javax.swing.SpinnerNumberModel(640, 128, null, 128));
        spinnerHeight.addChangeListener(new javax.swing.event.ChangeListener() {
            public void stateChanged(javax.swing.event.ChangeEvent evt) {
                spinnerHeightStateChanged(evt);
            }
        });

        comboBoxHeight.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                comboBoxHeightActionPerformed(evt);
            }
        });

        buttonGroup1.add(radioButtonHilly);
        radioButtonHilly.setSelected(true);
        radioButtonHilly.setText("Hilly");
        radioButtonHilly.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                radioButtonHillyActionPerformed(evt);
            }
        });

        spinnerRange.setModel(new javax.swing.SpinnerNumberModel(20, 1, 255, 1));

        spinnerScale.setModel(new javax.swing.SpinnerNumberModel(100, 1, 999, 1));

        buttonGroup1.add(radioButtonFlat);
        radioButtonFlat.setText("Flat");
        radioButtonFlat.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                radioButtonFlatActionPerformed(evt);
            }
        });

        checkBoxCircular.setText("Circular world");
        checkBoxCircular.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxCircularActionPerformed(evt);
            }
        });

        spinnerGroundLevel.setModel(new javax.swing.SpinnerNumberModel(58, 1, 255, 1));

        spinnerWaterLevel.setModel(new javax.swing.SpinnerNumberModel(62, 0, 255, 1));
        spinnerWaterLevel.addChangeListener(new javax.swing.event.ChangeListener() {
            public void stateChanged(javax.swing.event.ChangeEvent evt) {
                spinnerWaterLevelStateChanged(evt);
            }
        });

        checkBoxLava.setText("Lava instead of water");

        checkBoxBeaches.setSelected(true);
        checkBoxBeaches.setText("Beaches");
        checkBoxBeaches.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxBeachesActionPerformed(evt);
            }
        });

        comboBoxSurfaceMaterial.setModel(new javax.swing.DefaultComboBoxModel(new String[] { "Item 1", "Item 2", "Item 3", "Item 4" }));
        comboBoxSurfaceMaterial.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                comboBoxSurfaceMaterialActionPerformed(evt);
            }
        });

        checkBoxExtendedBlockIds.setText("Extended block IDs");

        buttonReset.setText("Reset new worlds...");
        buttonReset.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                buttonResetActionPerformed(evt);
            }
        });

        buttonTerrainAndLayerSettings.setText("Border, terrain and layers...");
        buttonTerrainAndLayerSettings.addActionListener(e -> editTerrainAndLayerSettings());

        checkBoxChestOfGoodies.setText("Chest of goodies");

        comboBoxWorldType.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                comboBoxWorldTypeActionPerformed(evt);
            }
        });

        buttonModePreset.setText("...");
        buttonModePreset.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                buttonModePresetActionPerformed(evt);
            }
        });

        checkBoxStructures.setText("Structures");

        comboBoxMode.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                comboBoxModeActionPerformed(evt);
            }
        });

        checkBoxCheats.setText("Allow cheats");

        comboBoxPlatform.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                comboBoxPlatformActionPerformed(evt);
            }
        });

        buttonExportSettings.setText("Post processing...");
        buttonExportSettings.addActionListener(e -> editDefaultExportSettings());

        checkBoxResourcesEverywhere.setSelected(true);
        checkBoxResourcesEverywhere.setText("Resources everywhere");

        buttonGroup2.add(radioButtonAccelDefault);
        radioButtonAccelDefault.setText("Default");

        buttonGroup2.add(radioButtonAccelDirect3D);
        radioButtonAccelDirect3D.setText("Direct3D");

        buttonGroup2.add(radioButtonAccelOpenGL);
        radioButtonAccelOpenGL.setText("OpenGL");

        buttonGroup2.add(radioButtonAccelQuartz);
        radioButtonAccelQuartz.setText("Quartz");

        buttonGroup2.add(radioButtonAccelXRender);
        radioButtonAccelXRender.setText("XRender");

        buttonGroup2.add(radioButtonAccelUnaccelerated);
        radioButtonAccelUnaccelerated.setText("Unaccelerated");

        buttonGroup3.add(radioButtonOverlayScaleOnLoad);
        radioButtonOverlayScaleOnLoad.setText("Scale on load");

        buttonGroup3.add(radioButtonOverlayOptimiseOnLoad);
        radioButtonOverlayOptimiseOnLoad.setText("Optimise on load, scale on paint");
        radioButtonOverlayOptimiseOnLoad.setVerticalTextPosition(javax.swing.SwingConstants.TOP);

        buttonGroup3.add(radioButtonOverlayScaleOnPaint);
        radioButtonOverlayScaleOnPaint.setText("Scale on paint");

        buttonGroup5.add(radioButtonThreadCountAuto);
        radioButtonThreadCountAuto.setText("Automatic");
        radioButtonThreadCountAuto.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                radioButtonThreadCountAutoActionPerformed(evt);
            }
        });

        buttonGroup5.add(radioButtonThreadCountManual);
        radioButtonThreadCountManual.setText("Manual");
        radioButtonThreadCountManual.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                radioButtonThreadCountManualActionPerformed(evt);
            }
        });

        spinnerManualThreadCount.setModel(new javax.swing.SpinnerNumberModel(1, 1, 99, 1));

        buttonCancel.setText("Cancel");
        buttonCancel.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                buttonCancelActionPerformed(evt);
            }
        });

        buttonOK.setText("OK");
        buttonOK.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                buttonOKActionPerformed(evt);
            }
        });
    }

    private void createLayout() {
        spinnerAutoSaveGuardTime.setToolTipText("WorldPainter does not save while you are working. It waits until you have changed nothing for this long.");
        spinnerWorldBackups.setToolTipText("The number of previous versions of each .world file to keep");
        checkBoxExtendedBlockIds.setVisible(checkBoxExtendedBlockIds.isEnabled());
        checkBoxExtendedBlockIds.addPropertyChangeListener("enabled", e -> checkBoxExtendedBlockIds.setVisible(checkBoxExtendedBlockIds.isEnabled()));
        final SettingsForm look = new SettingsForm()
            .section("Look")
                .row("Theme:", comboBoxLookAndFeel)
                .row("Size:", radioButtonUIScaleAuto, radioButtonUIScaleManual)
                .option(sliderUIScale, labelUIScale)
                .note("Used after a restart")
            .section("Editing")
                .row(checkBoxUndo, spinnerUndoLevels, "steps")
                .row("Largest brush:", spinnerBrushSize, "blocks")
                .note("Large brushes can make your computer very slow");
        look.section("Updates")
            .wide(checkBoxCheckForUpdates);
        if (checkBoxPing.isEnabled() && (Main.privateContext != null)) {
            look.wide(checkBoxPing)
                .wide(SettingsForm.createNote("Contains nothing that identifies you, and is never sold or given to others"));
        }
        final SettingsForm saving = new SettingsForm()
            .section("Saving")
                .wide(checkBoxAutoSave)
                .row("Save every:", spinnerAutoSaveInterval, "seconds")
                .row("Not until idle for:", spinnerAutoSaveGuardTime, "seconds")
            .section("Backups")
                .row("Backups per world:", spinnerWorldBackups)
                .row("Keep free on drive:", spinnerFreeSpaceForMaps, "GB", buttonCleanUpBackupsNow)
                .wide(checkBoxAutoDeleteBackups);

        final SettingsForm world = new SettingsForm()
            .section("New worlds")
                .row("Map format:", comboBoxPlatform)
                .row("Size:", spinnerWidth, "×", spinnerHeight, "blocks")
                .option(checkBoxCircular)
                .row("Build height:", comboBoxHeight)
            .section("Terrain")
                .row("Shape:", radioButtonHilly, radioButtonFlat)
                .row("Hills:", spinnerRange, "blocks high, size", spinnerScale, "%")
                .row("Ground level:", spinnerGroundLevel)
                .row("Water level:", spinnerWaterLevel)
                .option(checkBoxBeaches, checkBoxLava)
                .row("Surface:", comboBoxSurfaceMaterial)
                .option(checkBoxResourcesEverywhere, checkBoxExtendedBlockIds)
                .option(buttonTerrainAndLayerSettings, buttonReset);
        final SettingsForm view = new SettingsForm()
            .section("Map")
                .row(checkBoxGrid, spinnerGrid, "blocks")
                .row(checkBoxContours, "every", spinnerContours, "blocks")
                .row("Light from:", comboBoxLightDirection)
                .row("Show:", checkBoxViewDistance, checkBoxWalkingDistance)
            .section("Export")
                .row("Mode:", comboBoxMode, checkBoxCheats)
                .row("World type:", comboBoxWorldType, buttonModePreset)
                .option(checkBoxStructures, checkBoxChestOfGoodies)
                .option(buttonExportSettings);

        final SettingsForm graphics = new SettingsForm().section("Drawing");
        addChoice(graphics, radioButtonAccelDefault, "Java's normal settings");
        addChoice(graphics, radioButtonAccelDirect3D, "Direct3D, for Windows");
        addChoice(graphics, radioButtonAccelOpenGL, "The OpenGL graphics system");
        addChoice(graphics, radioButtonAccelQuartz, "Quartz, for Mac OS X");
        addChoice(graphics, radioButtonAccelXRender, "The XRender extension of X11, for Linux");
        addChoice(graphics, radioButtonAccelUnaccelerated, "No help from the graphics card");
        graphics.wide(SettingsForm.createNote("Try another one if the map is slow or looks wrong. Used after a restart."))
            .section("Exporting")
                .row("Threads:", radioButtonThreadCountAuto, radioButtonThreadCountManual, spinnerManualThreadCount);
        final SettingsForm overlays = new SettingsForm()
            .section("Image overlays")
                .wide(radioButtonOverlayScaleOnLoad)
                .wide(createIndentedNote("Fastest, but uses a lot of memory"))
                .wide(radioButtonOverlayOptimiseOnLoad)
                .wide(createIndentedNote("Uses less memory"))
                .wide(radioButtonOverlayScaleOnPaint)
                .wide(createIndentedNote("Slowest, but uses the least memory"))
                .wide(SettingsForm.createNote("Used the next time an image is loaded"));

        final JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("General", SettingsForm.page(SettingsForm.columns(look, saving)));
        tabs.addTab("Defaults", SettingsForm.page(SettingsForm.createNote("Used for the next world you load or create, not for the one that is open now."), SettingsForm.columns(world, view)));
        tabs.addTab("Performance", SettingsForm.page(SettingsForm.columns(graphics, overlays)));
        getContentPane().add(tabs, BorderLayout.CENTER);
        getContentPane().add(SettingsForm.buttons(buttonOK, buttonCancel), BorderLayout.SOUTH);
    }

    /**
     * Add a way of drawing, if it exists on this kind of computer.
     */
    private static void addChoice(SettingsForm form, JRadioButton button, String explanation) {
        if (button.isEnabled() || button.isSelected()) {
            form.row(button, explanation);
        }
    }

    private static JComponent createIndentedNote(String text) {
        final JLabel note = SettingsForm.createNote(text);
        note.setBorder(BorderFactory.createEmptyBorder(0, SettingsForm.scale(22), SettingsForm.scale(3), 0));
        return note;
    }

    private void buttonCancelActionPerformed(java.awt.event.ActionEvent evt) {
        cancel();
    }

    private void buttonOKActionPerformed(java.awt.event.ActionEvent evt) {
        ok();
    }

    private void checkBoxUndoActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void comboBoxHeightActionPerformed(java.awt.event.ActionEvent evt) {
        if (programmaticChange) {
            return;
        }
        programmaticChange = true;
        try {
            int maxHeight = (Integer) comboBoxHeight.getSelectedItem();
            if (maxHeight != previousMaxHeight) {
                previousMaxHeight = maxHeight;

                int terrainLevel = (Integer) spinnerGroundLevel.getValue();
                int waterLevel = (Integer) spinnerWaterLevel.getValue();
                if (terrainLevel >= maxHeight) {
                    spinnerGroundLevel.setValue(maxHeight - 1);
                }
                if (waterLevel >= maxHeight) {
                    spinnerWaterLevel.setValue(maxHeight - 1);
                }
                ((SpinnerNumberModel) spinnerGroundLevel.getModel()).setMaximum(maxHeight - 1);
                ((SpinnerNumberModel) spinnerWaterLevel.getModel()).setMaximum(maxHeight - 1);

                int range = (Integer) spinnerRange.getValue();
                if (range >= maxHeight) {
                    spinnerRange.setValue(maxHeight - 1);
                }
                ((SpinnerNumberModel) spinnerRange.getModel()).setMaximum(maxHeight - 1);

                try {
                    resizeDimension(defaultTerrainAndLayerSettings, defaultTerrainAndLayerSettings.getMinHeight(), maxHeight, IDENTITY, true, null);
                } catch (ProgressReceiver.OperationCancelled e) {
                    // Can never happen since we don't pass in a ProgressReceiver
                    throw new InternalError(e);
                }

                setControlStates();
            }
        } finally {
            programmaticChange = false;
        }
    }

    private void spinnerWaterLevelStateChanged(javax.swing.event.ChangeEvent evt) {
        int waterLevel = ((Number) spinnerWaterLevel.getValue()).intValue();
        defaultTerrainAndLayerSettings.setBorderLevel(waterLevel);
        TileFactory tileFactory = defaultTerrainAndLayerSettings.getTileFactory();
        if (tileFactory instanceof HeightMapTileFactory) {
            ((HeightMapTileFactory) tileFactory).setWaterHeight(waterLevel);
        }
    }

    private void checkBoxBeachesActionPerformed(java.awt.event.ActionEvent evt) {
        TileFactory tileFactory = defaultTerrainAndLayerSettings.getTileFactory();
        if (tileFactory instanceof HeightMapTileFactory) {
            ((HeightMapTileFactory) tileFactory).setBeaches(checkBoxBeaches.isSelected());
        }
    }

    private void comboBoxSurfaceMaterialActionPerformed(java.awt.event.ActionEvent evt) {
        // Update the terrain ranges map to conform to the surface material
        // setting
        Configuration config = Configuration.getInstance();
        TileFactory tileFactory = defaultTerrainAndLayerSettings.getTileFactory();
        if ((tileFactory instanceof HeightMapTileFactory)
                && (((HeightMapTileFactory) tileFactory).getTheme() instanceof SimpleTheme)) {
            SortedMap<Integer, Terrain> defaultTerrainRanges = ((SimpleTheme) ((HeightMapTileFactory) tileFactory).getTheme()).getTerrainRanges();
            // Find what is probably meant to be the surface material. With the
            // default settings this should be -1, but if someone configured a
            // default underwater material, try not to change that
            int waterLevel = (Integer) spinnerWaterLevel.getValue();
            int surfaceLevel = defaultTerrainRanges.headMap(waterLevel + 3).lastKey();
            defaultTerrainRanges.put(surfaceLevel, (Terrain) comboBoxSurfaceMaterial.getSelectedItem());
        }
    }

    private void buttonResetActionPerformed(java.awt.event.ActionEvent evt) {
        if (JOptionPane.showConfirmDialog(this, "Are you sure you want to reset all default world settings,\nincluding the border, terrain and layer settings, to the defaults?", "Confirm Reset", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) {
            final Configuration config = Configuration.getInstance();
            spinnerWidth.setValue(640);
            spinnerHeight.setValue(640);
            final Platform defaultPlatform = config.getDefaultPlatform();
            comboBoxPlatform.setSelectedItem(defaultPlatform);
            radioButtonHilly.setSelected(true);
            spinnerGroundLevel.setValue(58);
            spinnerWaterLevel.setValue(DEFAULT_WATER_LEVEL);
            checkBoxLava.setSelected(false);
            checkBoxBeaches.setSelected(true);
            comboBoxSurfaceMaterial.setSelectedItem(GRASS);
            checkBoxResourcesEverywhere.setSelected(true);
            defaultTerrainAndLayerSettings = new World2(defaultPlatform, World2.DEFAULT_OCEAN_SEED, TileFactoryFactory.createNoiseTileFactory(new Random().nextLong(), GRASS, defaultPlatform.minZ, defaultPlatform.standardMaxHeight, 58, DEFAULT_WATER_LEVEL, false, true, 20, 1.0)).getDimension(NORMAL_DETAIL);
            config.setDefaultTerrainAndLayerSettings(defaultTerrainAndLayerSettings);
            defaultExportSettings = null;
        }
    }

    private void spinnerWidthStateChanged(javax.swing.event.ChangeEvent evt) {
        int value = (Integer) spinnerWidth.getValue();
        value = Math.round(value / 128f) * 128;
        if (value < 128) {
            value = 128;
        }
        spinnerWidth.setValue(value);
    }

    private void spinnerHeightStateChanged(javax.swing.event.ChangeEvent evt) {
        int value = (Integer) spinnerHeight.getValue();
        value = Math.round(value / 128f) * 128;
        if (value < 128) {
            value = 128;
        }
        spinnerHeight.setValue(value);
    }

    private void radioButtonHillyActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void radioButtonFlatActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void checkBoxCircularActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void buttonModePresetActionPerformed(java.awt.event.ActionEvent evt) {
        String editedGeneratorOptions = JOptionPane.showInputDialog(this, "Edit the Superflat mode preset:", generatorOptions);
        if (editedGeneratorOptions != null) {
            generatorOptions = editedGeneratorOptions;
        }
    }

    private void comboBoxWorldTypeActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void comboBoxModeActionPerformed(java.awt.event.ActionEvent evt) {
        if (comboBoxMode.getSelectedItem() == GameType.CREATIVE) {
            checkBoxCheats.setSelected(true);
        }
    }

    private void checkBoxPingActionPerformed(java.awt.event.ActionEvent evt) {
        pingNotSet = false;
    }

    private void checkBoxAutoSaveActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void radioButtonUIScaleAutoActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
        sliderUIScale.setValue((int) (Main.AUTO_UI_SCALE * 100));
        updateLabelUIScale();
    }

    private void radioButtonUIScaleManualActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
        updateLabelUIScale();
    }

    private void sliderUIScaleStateChanged(javax.swing.event.ChangeEvent evt) {
        updateLabelUIScale();
    }

    private void comboBoxLookAndFeelActionPerformed(java.awt.event.ActionEvent evt) {
        // Do nothing
    }

    private void checkBoxAutoDeleteBackupsActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void buttonCleanUpBackupsNowActionPerformed(java.awt.event.ActionEvent evt) {
        cleanUpBackupsNow();
    }

    private void comboBoxPlatformActionPerformed(java.awt.event.ActionEvent evt) {
        platformSelected();
    }

    private void radioButtonThreadCountAutoActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void radioButtonThreadCountManualActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private javax.swing.JButton buttonCancel;
    private javax.swing.JButton buttonCleanUpBackupsNow;
    private javax.swing.ButtonGroup buttonGroup1;
    private javax.swing.ButtonGroup buttonGroup2;
    private javax.swing.ButtonGroup buttonGroup3;
    private javax.swing.ButtonGroup buttonGroup4;
    private javax.swing.ButtonGroup buttonGroup5;
    private javax.swing.JButton buttonModePreset;
    private javax.swing.JButton buttonOK;
    private javax.swing.JButton buttonReset;
    private javax.swing.JCheckBox checkBoxAutoDeleteBackups;
    private javax.swing.JCheckBox checkBoxAutoSave;
    private javax.swing.JCheckBox checkBoxBeaches;
    private javax.swing.JCheckBox checkBoxCheats;
    private javax.swing.JCheckBox checkBoxCheckForUpdates;
    private javax.swing.JCheckBox checkBoxChestOfGoodies;
    private javax.swing.JCheckBox checkBoxCircular;
    private javax.swing.JCheckBox checkBoxContours;
    private javax.swing.JCheckBox checkBoxExtendedBlockIds;
    private javax.swing.JCheckBox checkBoxGrid;
    private javax.swing.JCheckBox checkBoxLava;
    private javax.swing.JCheckBox checkBoxPing;
    private javax.swing.JCheckBox checkBoxResourcesEverywhere;
    private javax.swing.JCheckBox checkBoxStructures;
    private javax.swing.JCheckBox checkBoxUndo;
    private javax.swing.JCheckBox checkBoxViewDistance;
    private javax.swing.JCheckBox checkBoxWalkingDistance;
    private javax.swing.JComboBox<Integer> comboBoxHeight;
    private javax.swing.JComboBox comboBoxLightDirection;
    private javax.swing.JComboBox comboBoxLookAndFeel;
    private javax.swing.JComboBox<GameType> comboBoxMode;
    private javax.swing.JComboBox<Platform> comboBoxPlatform;
    private javax.swing.JComboBox comboBoxSurfaceMaterial;
    private javax.swing.JComboBox<Generator> comboBoxWorldType;
    private javax.swing.JButton buttonExportSettings;
    private javax.swing.JButton buttonTerrainAndLayerSettings;
    private javax.swing.JLabel labelUIScale;
    private javax.swing.JRadioButton radioButtonAccelDefault;
    private javax.swing.JRadioButton radioButtonAccelDirect3D;
    private javax.swing.JRadioButton radioButtonAccelOpenGL;
    private javax.swing.JRadioButton radioButtonAccelQuartz;
    private javax.swing.JRadioButton radioButtonAccelUnaccelerated;
    private javax.swing.JRadioButton radioButtonAccelXRender;
    private javax.swing.JRadioButton radioButtonFlat;
    private javax.swing.JRadioButton radioButtonHilly;
    private javax.swing.JRadioButton radioButtonOverlayOptimiseOnLoad;
    private javax.swing.JRadioButton radioButtonOverlayScaleOnLoad;
    private javax.swing.JRadioButton radioButtonOverlayScaleOnPaint;
    private javax.swing.JRadioButton radioButtonThreadCountAuto;
    private javax.swing.JRadioButton radioButtonThreadCountManual;
    private javax.swing.JRadioButton radioButtonUIScaleAuto;
    private javax.swing.JRadioButton radioButtonUIScaleManual;
    private javax.swing.JSlider sliderUIScale;
    private javax.swing.JSpinner spinnerAutoSaveGuardTime;
    private javax.swing.JSpinner spinnerAutoSaveInterval;
    private javax.swing.JSpinner spinnerBrushSize;
    private javax.swing.JSpinner spinnerContours;
    private javax.swing.JSpinner spinnerFreeSpaceForMaps;
    private javax.swing.JSpinner spinnerGrid;
    private javax.swing.JSpinner spinnerGroundLevel;
    private javax.swing.JSpinner spinnerHeight;
    private javax.swing.JSpinner spinnerManualThreadCount;
    private javax.swing.JSpinner spinnerRange;
    private javax.swing.JSpinner spinnerScale;
    private javax.swing.JSpinner spinnerUndoLevels;
    private javax.swing.JSpinner spinnerWaterLevel;
    private javax.swing.JSpinner spinnerWidth;
    private javax.swing.JSpinner spinnerWorldBackups;

    private final ColourScheme colourScheme;
    private boolean pingNotSet, programmaticChange;
    private int previousMaxHeight;
    private String generatorOptions; // TODOMC118 this needs to become a SuperflatPreset
    private Dimension defaultTerrainAndLayerSettings;
    private ExportSettings defaultExportSettings;
    private Platform previousPlatform;
    
    private static final long serialVersionUID = 1L;
}