/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */

/*
 * DimensionPropertiesEditor.java
 *
 * Created on 8-jun-2011, 20:56:18
 */
package org.pepsoft.worldpainter;

import org.jnbt.Tag;
import org.pepsoft.minecraft.*;
import org.pepsoft.util.DesktopUtils;
import org.pepsoft.worldpainter.Dimension.Anchor;
import org.pepsoft.worldpainter.Dimension.LayerAnchor;
import org.pepsoft.worldpainter.biomeschemes.CustomBiomeManager;
import org.pepsoft.worldpainter.exporting.ExportSettings;
import org.pepsoft.worldpainter.exporting.ExportSettingsEditor;
import org.pepsoft.worldpainter.layers.*;
import org.pepsoft.worldpainter.layers.exporters.AbstractCavesExporter.CaveDecorationSettings;
import org.pepsoft.worldpainter.layers.exporters.AnnotationsExporter.AnnotationsSettings;
import org.pepsoft.worldpainter.layers.exporters.CavernsExporter.CavernsSettings;
import org.pepsoft.worldpainter.layers.exporters.CavesExporter.CavesSettings;
import org.pepsoft.worldpainter.layers.exporters.ChasmsExporter.ChasmsSettings;
import org.pepsoft.worldpainter.layers.exporters.FrostExporter.FrostSettings;
import org.pepsoft.worldpainter.layers.exporters.ResourcesExporter.ResourcesExporterSettings;
import org.pepsoft.worldpainter.layers.exporters.TreesExporter.TreeLayerSettings;
import org.pepsoft.worldpainter.plugins.PlatformManager;
import org.pepsoft.worldpainter.plugins.PlatformProvider;
import org.pepsoft.worldpainter.superflat.EditSuperflatPresetDialog;
import org.pepsoft.worldpainter.themes.SimpleTheme;
import org.pepsoft.worldpainter.themes.TerrainListCellRenderer;
import org.pepsoft.worldpainter.tools.Eyedropper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import javax.swing.JSpinner.NumberEditor;
import javax.swing.event.ListSelectionEvent;
import java.awt.*;
import java.util.*;
import java.util.List;

import static java.util.Collections.singleton;
import static java.util.Collections.singletonList;
import static java.util.Objects.requireNonNull;
import static javax.swing.JOptionPane.YES_NO_OPTION;
import static javax.swing.JOptionPane.YES_OPTION;
import static org.pepsoft.minecraft.Material.*;
import static org.pepsoft.util.AwtUtils.doLaterOnEventThread;
import static org.pepsoft.util.CollectionUtils.listOf;
import static org.pepsoft.util.GUIUtils.scaleToUI;
import static org.pepsoft.util.MathUtils.clamp;
import static org.pepsoft.util.swing.MessageUtils.beepAndShowError;
import static org.pepsoft.util.swing.MessageUtils.showInfo;
import static org.pepsoft.worldpainter.Constants.V_1_17;
import static org.pepsoft.worldpainter.CustomLayersTableModel.COLUMN_EXPORT;
import static org.pepsoft.worldpainter.DefaultPlugin.ATTRIBUTE_MC_VERSION;
import static org.pepsoft.worldpainter.Dimension.Role.*;
import static org.pepsoft.worldpainter.DimensionPropertiesEditor.Mode.DEFAULT_SETTINGS;
import static org.pepsoft.worldpainter.Generator.CUSTOM;
import static org.pepsoft.worldpainter.Generator.FLAT;
import static org.pepsoft.worldpainter.Platform.Capability.*;
import static org.pepsoft.worldpainter.layers.exporters.AbstractCavesExporter.CaveDecorationSettings.Decoration.*;
import static org.pepsoft.worldpainter.layers.exporters.AbstractCavesExporter.CaveDecorationSettings.Decoration.BROWN_MUSHROOM;
import static org.pepsoft.worldpainter.tools.Eyedropper.PaintType.LAYER;
import static org.pepsoft.worldpainter.util.BiomeUtils.getAllBiomes;

/**
 * @author pepijn
 */
@SuppressWarnings({"unused", "Convert2Lambda", "Anonymous2MethodRef", "ConstantConditions", "FieldCanBeLocal"})
public class DimensionPropertiesEditor extends javax.swing.JPanel {
    /**
     * Creates new form DimensionPropertiesEditor
     */
    public DimensionPropertiesEditor() {
        initComponents();
        createLayout();

        configureSpinners(spinnerGoldChance, spinnerGoldMinLevel, spinnerGoldMaxLevel);
        configureSpinners(spinnerIronChance, spinnerIronMinLevel, spinnerIronMaxLevel);
        configureSpinners(spinnerCoalChance, spinnerCoalMinLevel, spinnerCoalMaxLevel);
        configureSpinners(spinnerLapisChance, spinnerLapisMinLevel, spinnerLapisMaxLevel);
        configureSpinners(spinnerDiamondChance, spinnerDiamondMinLevel, spinnerDiamondMaxLevel);
        configureSpinners(spinnerEmeraldChance, spinnerEmeraldMinLevel, spinnerEmeraldMaxLevel);
        configureSpinners(spinnerWaterChance, spinnerWaterMinLevel, spinnerWaterMaxLevel);
        configureSpinners(spinnerLavaChance, spinnerLavaMinLevel, spinnerLavaMaxLevel);
        configureSpinners(spinnerDirtChance, spinnerDirtMinLevel, spinnerDirtMaxLevel);
        configureSpinners(spinnerGravelChance, spinnerGravelMinLevel, spinnerGravelMaxLevel);
        configureSpinners(spinnerRedstoneChance, spinnerRedstoneMinLevel, spinnerRedstoneMaxLevel);
        configureSpinners(spinnerQuartzChance, spinnerQuartzMinLevel, spinnerQuartzMaxLevel);
        configureSpinners(spinnerCopperChance, spinnerCopperMinLevel, spinnerCopperMaxLevel);
        configureSpinners(spinnerAncientDebrisChance, spinnerAncientDebrisMinLevel, spinnerAncientDebrisMaxLevel);

        configureSpinners(null, spinnerCavesMinLevel, spinnerCavesMaxLevel);
        configureSpinners(null, spinnerCavernsMinLevel, spinnerCavernsMaxLevel);
        configureSpinners(null, spinnerChasmsMinLevel, spinnerChasmsMaxLevel);

        tableCustomLayers.setDefaultRenderer(CustomLayer.class, new CustomLayersTableCellRenderer());
        tableCustomLayers.getSelectionModel().addListSelectionListener((ListSelectionEvent e) -> {
            if (! programmaticChange) {
                setControlStates();
            }
        });
        comboBoxGenerator.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value != null) {
                    setText(((Generator) value).getDisplayName());
                }
                return this;
            }
        });

        scaleToUI(this);
    }

    public void init(ColourScheme colourScheme, CustomBiomeManager customBiomeManager, Dimension dimension, Mode mode) {
        this.customBiomeManager = customBiomeManager;
        comboBoxSubsurfaceMaterial.setRenderer(new TerrainListCellRenderer(colourScheme));
        themeEditor.setColourScheme(colourScheme);
        comboBoxSubsurfaceBiome.setRenderer(new BiomeListCellRenderer(colourScheme, customBiomeManager, "same as surface", dimension.getWorld().getPlatform()));
        setDimension(dimension);
        setMode(mode);
    }

    public ColourScheme getColourScheme() {
        return themeEditor.getColourScheme();
    }

    private void setMode(Mode mode) {
        requireNonNull(mode);
        if (this.mode != null) {
            throw new IllegalStateException("Mode already set");
        } else if (dimension == null) {
            throw new IllegalStateException("Mode must be set after dimension");
        }
        this.mode = mode;
        final Anchor anchor = dimension.getAnchor();
        switch (mode) {
            case EXPORT:
                // Make sure these are in descending order of tab index:
                if (anchor.role == MASTER) {
                    jTabbedPane1.remove(TAB_OTHER_LAYERS);
                }
                if ((anchor.role == CAVE_FLOOR) || (anchor.role == MASTER)) {
                    jTabbedPane1.remove(TAB_RESOURCES);
                }
                if ((anchor.role == CAVE_FLOOR) || (anchor.role == FLOATING_FLOOR) || (anchor.role == MASTER)) {
                    jTabbedPane1.remove(TAB_CAVES);
                }
                jTabbedPane1.remove(TAB_THEME);
                if ((anchor.role == DETAIL) && (! anchor.invert)) {
                    initialisePostProcessingTab();
                }
                break;
            case DEFAULT_SETTINGS:
                spinnerMinecraftSeed.setEnabled(false);
                jTabbedPane1.remove(TAB_CUSTOM_LAYERS);
                jTabbedPane1.remove(TAB_RESOURCES);
                themeEditor.setAllowCustomItems(false);
                break;
            case EDITOR:
                // Make sure these are in descending order of tab index:
                jTabbedPane1.remove(TAB_CUSTOM_LAYERS);
                if (anchor.role == MASTER) {
                    jTabbedPane1.remove(TAB_OTHER_LAYERS);
                }
                if ((anchor.role == CAVE_FLOOR) || (anchor.role == MASTER)) {
                    jTabbedPane1.remove(TAB_RESOURCES);
                }
                if ((anchor.role == CAVE_FLOOR) || (anchor.role == FLOATING_FLOOR) || (anchor.role == MASTER)) {
                    jTabbedPane1.remove(TAB_CAVES);
                }
                break;
            default:
                throw new IllegalArgumentException("mode " + mode);
        }
        loadSettings();
    }

    public Dimension getDimension() {
        return dimension;
    }

    private void setDimension(Dimension dimension) {
        requireNonNull(dimension);
        if (this.dimension != null) {
            throw new IllegalStateException("Dimension already set");
        }
        this.dimension = dimension;
        final Anchor anchor = dimension.getAnchor();
        if (! ((anchor.role == DETAIL) && (! anchor.invert))) {
            panelBorderWallRoof.setVisible(false);
        }
        formGeneral.setRowVisible(spinnerCeilingHeight, anchor.invert);
        setPlatform(dimension.getWorld().getPlatform());
    }

    public Platform getPlatform() {
        return platform;
    }

    private void setPlatform(Platform platform) {
        this.platform = platform;
        platformProvider = PlatformManager.getInstance().getPlatformProvider(platform);
        if (platform.capabilities.contains(POPULATE)) {
            checkBoxPopulate.setSelected(dimension.isPopulate());
        } else {
            checkBoxPopulate.setSelected(false);
            checkBoxPopulate.setToolTipText("Automatic population not support by format " + platform);
        }
        Generator generator = (Generator) comboBoxGenerator.getSelectedItem();
        comboBoxGenerator.setModel(new DefaultComboBoxModel<>(platform.supportedGenerators.toArray(new Generator[platform.supportedGenerators.size()])));
        if (platform.supportedGenerators.contains(generator)) {
            comboBoxGenerator.setSelectedItem(generator);
        } else {
            comboBoxGenerator.setSelectedItem(platform.supportedGenerators.get(0));
        }
        comboBoxGenerator.setEnabled(platform.supportedGenerators.size() > 1);
        if (platform.capabilities.contains(BIOMES_3D) || platform.capabilities.contains(NAMED_BIOMES)) {
            comboBoxSubsurfaceBiome.setEnabled(true);
        }
        setControlStates();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        comboBoxSubsurfaceMaterial.setEnabled(enabled);
        checkBoxCavernsEverywhere.setEnabled(enabled);
        checkBoxChasmsEverywhere.setEnabled(enabled);
        checkBoxDeciduousEverywhere.setEnabled(enabled);
        checkBoxFrostEverywhere.setEnabled(enabled);
        checkBoxFloodCaverns.setEnabled(enabled);
        checkBoxCavernsBreakSurface.setEnabled(enabled);
        checkBoxChasmsBreakSurface.setEnabled(enabled);
        checkBoxPineEverywhere.setEnabled(enabled);
        checkBoxJungleEverywhere.setEnabled(enabled);
        checkBoxSwamplandEverywhere.setEnabled(enabled);
        jCheckBox8.setEnabled(enabled);
        checkBoxSmoothSnow.setEnabled(enabled);
        jTabbedPane1.setEnabled(enabled);
        spinnerQuartzChance.setEnabled(enabled);
        spinnerGoldChance.setEnabled(enabled);
        spinnerGoldMaxLevel.setEnabled(enabled);
        spinnerIronChance.setEnabled(enabled);
        spinnerIronMaxLevel.setEnabled(enabled);
        spinnerCoalChance.setEnabled(enabled);
        spinnerCoalMaxLevel.setEnabled(enabled);
        spinnerLapisChance.setEnabled(enabled);
        spinnerLapisMaxLevel.setEnabled(enabled);
        spinnerDiamondChance.setEnabled(enabled);
        spinnerDiamondMaxLevel.setEnabled(enabled);
        spinnerRedstoneChance.setEnabled(enabled);
        spinnerRedstoneMaxLevel.setEnabled(enabled);
        spinnerWaterChance.setEnabled(enabled);
        spinnerWaterMaxLevel.setEnabled(enabled);
        spinnerLavaChance.setEnabled(enabled);
        spinnerDirtChance.setEnabled(enabled);
        spinnerLavaMaxLevel.setEnabled(enabled);
        spinnerDirtMaxLevel.setEnabled(enabled);
        spinnerGravelChance.setEnabled(enabled);
        spinnerGravelMaxLevel.setEnabled(enabled);
        spinnerEmeraldChance.setEnabled(enabled);
        spinnerEmeraldMaxLevel.setEnabled(enabled);
        spinnerGoldMinLevel.setEnabled(enabled);
        spinnerIronMinLevel.setEnabled(enabled);
        spinnerCoalMinLevel.setEnabled(enabled);
        spinnerLapisMinLevel.setEnabled(enabled);
        spinnerDiamondMinLevel.setEnabled(enabled);
        spinnerEmeraldMinLevel.setEnabled(enabled);
        spinnerWaterMinLevel.setEnabled(enabled);
        spinnerLavaMinLevel.setEnabled(enabled);
        spinnerDirtMinLevel.setEnabled(enabled);
        spinnerGravelMinLevel.setEnabled(enabled);
        spinnerRedstoneMinLevel.setEnabled(enabled);
        spinnerQuartzMinLevel.setEnabled(enabled);
        spinnerQuartzMaxLevel.setEnabled(enabled);
        themeEditor.setEnabled(enabled);
        spinnerMinSurfaceDepth.setEnabled(enabled);
        spinnerMaxSurfaceDepth.setEnabled(enabled);
        checkBoxBottomless.setEnabled(enabled);
        spinnerCavernsMinLevel.setEnabled(enabled);
        spinnerCavernsMaxLevel.setEnabled(enabled);
        spinnerChasmsMinLevel.setEnabled(enabled);
        spinnerChasmsMaxLevel.setEnabled(enabled);
        checkBoxCoverSteepTerrain.setEnabled(enabled);
        checkBoxExportAnnotations.setEnabled(enabled);
        checkBoxSnowUnderTrees.setEnabled(enabled);
        comboBoxSurfaceLayerAnchor.setEnabled(enabled);
        setControlStates();
    }
    
    public boolean saveSettings() {
        final int minHeight = dimension.getMinHeight(), maxHeight = dimension.getMaxHeight() - 1;

        // sanity checks
        if ((comboBoxGenerator.getSelectedItem() == CUSTOM) && ((generatorName == null) || generatorName.trim().isEmpty())) {
            buttonGeneratorOptions.requestFocusInWindow();
            beepAndShowError(this, "The custom world generator name has not been set.\nUse the [...] button to set it.", "Error");
            return false;
        }

        // terrain ranges
        if ((mode != Mode.EXPORT) && (! themeEditor.save())) {
            jTabbedPane1.setSelectedIndex(1);
            return false;
        }

        // general
        int topLayerMinDepth = (Integer) spinnerMinSurfaceDepth.getValue();
        dimension.setTopLayerMinDepth(topLayerMinDepth);
        dimension.setTopLayerVariation((Integer) spinnerMaxSurfaceDepth.getValue() - topLayerMinDepth);
        dimension.setTopLayerAnchor(Dimension.LayerAnchor.values()[comboBoxSurfaceLayerAnchor.getSelectedIndex()]);
        dimension.setSubsurfaceMaterial((Terrain) comboBoxSubsurfaceMaterial.getSelectedItem());
        dimension.setSubsurfaceLayerAnchor(subsurfaceLayerAnchor);
        dimension.setBorder(getSelectedBorder());
        dimension.setBorderLevel((Integer) spinnerBorderLevel.getValue());
        dimension.setBorderSize((Integer) spinnerBorderSize.getValue() / 128);
        dimension.setWallType((checkBoxWall.isSelected() && (! endlessBorder)) ? (radioButtonBedrockWall.isSelected() ? Dimension.WallType.BEDROCK : Dimension.WallType.BARIER) : null);
        dimension.setRoofType(checkBoxRoof.isSelected() ? (radioButtonBedrockRoof.isSelected() ? Dimension.WallType.BEDROCK : Dimension.WallType.BARIER) : null);
        long previousSeed = dimension.getMinecraftSeed();
        long newSeed = ((Number) spinnerMinecraftSeed.getValue()).longValue();
        if (newSeed != previousSeed) {
            dimension.setMinecraftSeed(newSeed);
            if (dimension.getGenerator() instanceof SeededGenerator) {
                ((SeededGenerator) dimension.getGenerator()).setSeed(newSeed);
            }
        }
        dimension.setBottomless(checkBoxBottomless.isSelected());
        dimension.setCoverSteepTerrain(checkBoxCoverSteepTerrain.isSelected());
        dimension.setCeilingHeight((Integer) spinnerCeilingHeight.getValue());
        if (comboBoxSubsurfaceBiome.isEnabled()) {
            dimension.setUndergroundBiome((Integer) comboBoxSubsurfaceBiome.getSelectedItem());
        }

        // caves
        CavesSettings cavesSettings = (CavesSettings) dimension.getLayerSettings(Caves.INSTANCE);
        if (cavesSettings == null) {
            cavesSettings = new CavesSettings();
        }
        if (checkBoxCavesEverywhere.isSelected()) {
            int cavesEverywhereLevel = sliderCavesEverywhereLevel.getValue();
            cavesSettings.setCavesEverywhereLevel(cavesEverywhereLevel);
        } else {
            cavesSettings.setCavesEverywhereLevel(0);
        }
        cavesSettings.setSurfaceBreaking(checkBoxCavesBreakSurface.isSelected());
        cavesSettings.setMinimumLevel((Integer) spinnerCavesMinLevel.getValue());
        cavesSettings.setMaximumLevel((Integer) spinnerCavesMaxLevel.getValue());
        // Other settings copied from Caverns layer
        if (checkBoxFloodCaverns.isSelected()) {
            cavesSettings.setWaterLevel((Integer) spinnerCavernsFloodLevel.getValue());
        } else {
            cavesSettings.setWaterLevel(Integer.MIN_VALUE);
        }
        cavesSettings.setFloodWithLava(checkBoxCavernsFloodWithLava.isSelected());
        cavesSettings.setLeaveWater(! checkBoxCavernsRemoveWater.isSelected());
        final boolean anyDecorationsSelected = checkBoxDecorationBrownMushrooms.isSelected()
                || checkBoxDecorationGlowLichen.isSelected()
                || checkBoxDecorationLushCaves.isSelected()
                || checkBoxDecorationDripstoneCaves.isSelected();
        final CaveDecorationSettings decorationSettings = anyDecorationsSelected
                ? new CaveDecorationSettings(checkBoxDecorationBrownMushrooms.isSelected(),
                    checkBoxDecorationGlowLichen.isSelected(),
                    checkBoxDecorationLushCaves.isSelected(),
                    checkBoxDecorationDripstoneCaves.isSelected())
                : null;
        cavesSettings.setCaveDecorationSettings(checkBoxDecorateCaves.isSelected() ? decorationSettings : null);
        dimension.setLayerSettings(Caves.INSTANCE, cavesSettings);

        // caverns
        CavernsSettings cavernsSettings = (CavernsSettings) dimension.getLayerSettings(Caverns.INSTANCE);
        if (cavernsSettings == null) {
            cavernsSettings = new CavernsSettings();
        }
        if (checkBoxCavernsEverywhere.isSelected()) {
            int cavernsEverywhereLevel = sliderCavernsEverywhereLevel.getValue();
            cavernsSettings.setCavernsEverywhereLevel(cavernsEverywhereLevel);
        } else {
            cavernsSettings.setCavernsEverywhereLevel(0);
        }
        if (checkBoxFloodCaverns.isSelected()) {
            cavernsSettings.setWaterLevel((Integer) spinnerCavernsFloodLevel.getValue());
        } else {
            cavernsSettings.setWaterLevel(Integer.MIN_VALUE);
        }
        cavernsSettings.setFloodWithLava(checkBoxCavernsFloodWithLava.isSelected());
        cavernsSettings.setSurfaceBreaking(checkBoxCavernsBreakSurface.isSelected());
        cavernsSettings.setLeaveWater(! checkBoxCavernsRemoveWater.isSelected());
        cavernsSettings.setMinimumLevel((Integer) spinnerCavernsMinLevel.getValue());
        int cavernsMaxLevel = (Integer) spinnerCavernsMaxLevel.getValue();
        cavernsSettings.setMaximumLevel((cavernsMaxLevel >= maxHeight) ? Integer.MAX_VALUE : cavernsMaxLevel);
        cavernsSettings.setCaveDecorationSettings(checkBoxDecorateCaverns.isSelected() ? decorationSettings : null);
        dimension.setLayerSettings(Caverns.INSTANCE, cavernsSettings);
        
        // chasms
        ChasmsSettings chasmsSettings = (ChasmsSettings) dimension.getLayerSettings(Chasms.INSTANCE);
        if (chasmsSettings == null) {
            chasmsSettings = new ChasmsSettings();
        }
        if (checkBoxChasmsEverywhere.isSelected()) {
            int chasmsEverywhereLevel = sliderChasmsEverywhereLevel.getValue();
            chasmsSettings.setChasmsEverywhereLevel(chasmsEverywhereLevel);
        } else {
            chasmsSettings.setChasmsEverywhereLevel(0);
        }
        chasmsSettings.setSurfaceBreaking(checkBoxChasmsBreakSurface.isSelected());
        chasmsSettings.setMinimumLevel((Integer) spinnerChasmsMinLevel.getValue());
        chasmsSettings.setMaximumLevel((Integer) spinnerChasmsMaxLevel.getValue());
        // Other settings copied from Caverns layer
        if (checkBoxFloodCaverns.isSelected()) {
            chasmsSettings.setWaterLevel((Integer) spinnerCavernsFloodLevel.getValue());
        } else {
            chasmsSettings.setWaterLevel(Integer.MIN_VALUE);
        }
        chasmsSettings.setFloodWithLava(checkBoxCavernsFloodWithLava.isSelected());
        chasmsSettings.setLeaveWater(! checkBoxCavernsRemoveWater.isSelected());
        chasmsSettings.setCaveDecorationSettings(checkBoxDecorateChasms.isSelected() ? decorationSettings : null);
        dimension.setLayerSettings(Chasms.INSTANCE, chasmsSettings);
        
        // populate
        dimension.setPopulate(checkBoxPopulate.isSelected());
        
        // deciduous
        TreeLayerSettings<DeciduousForest> deciduousSettings = (TreeLayerSettings<DeciduousForest>) dimension.getLayerSettings(DeciduousForest.INSTANCE);
        if (deciduousSettings == null) {
            deciduousSettings = new TreeLayerSettings<>(DeciduousForest.INSTANCE);
        }
        if (checkBoxDeciduousEverywhere.isSelected()) {
            int minimumLevel = sliderDeciduousLevel.getValue();
            deciduousSettings.setMinimumLevel(minimumLevel);
        } else {
            deciduousSettings.setMinimumLevel(0);
        }
        dimension.setLayerSettings(DeciduousForest.INSTANCE, deciduousSettings);
        
        // pine
        TreeLayerSettings<PineForest> pineSettings = (TreeLayerSettings<PineForest>) dimension.getLayerSettings(PineForest.INSTANCE);
        if (pineSettings == null) {
            pineSettings = new TreeLayerSettings<>(PineForest.INSTANCE);
        }
        if (checkBoxPineEverywhere.isSelected()) {
            int minimumLevel = sliderPineLevel.getValue();
            pineSettings.setMinimumLevel(minimumLevel);
        } else {
            pineSettings.setMinimumLevel(0);
        }
        dimension.setLayerSettings(PineForest.INSTANCE, pineSettings);
        
        // jungle
        TreeLayerSettings<Jungle> jungleSettings = (TreeLayerSettings<Jungle>) dimension.getLayerSettings(Jungle.INSTANCE);
        if (jungleSettings == null) {
            jungleSettings = new TreeLayerSettings<>(Jungle.INSTANCE);
        }
        if (checkBoxJungleEverywhere.isSelected()) {
            int minimumLevel = sliderJungleLevel.getValue();
            jungleSettings.setMinimumLevel(minimumLevel);
        } else {
            jungleSettings.setMinimumLevel(0);
        }
        dimension.setLayerSettings(Jungle.INSTANCE, jungleSettings);
        
        // swampland
        TreeLayerSettings<SwampLand> swampLandSettings = (TreeLayerSettings<SwampLand>) dimension.getLayerSettings(SwampLand.INSTANCE);
        if (swampLandSettings == null) {
            swampLandSettings = new TreeLayerSettings<>(SwampLand.INSTANCE);
        }
        if (checkBoxSwamplandEverywhere.isSelected()) {
            int minimumLevel = jSlider6.getValue();
            swampLandSettings.setMinimumLevel(minimumLevel);
        } else {
            swampLandSettings.setMinimumLevel(0);
        }
        dimension.setLayerSettings(SwampLand.INSTANCE, swampLandSettings);
        
        // frost
        FrostSettings frostSettings = (FrostSettings) dimension.getLayerSettings(Frost.INSTANCE);
        if (frostSettings == null) {
            frostSettings = new FrostSettings();
        }
        frostSettings.setFrostEverywhere(checkBoxFrostEverywhere.isSelected());
        if ((! checkBoxSmoothSnow.isSelected()) || (frostSettings.getMode() != 3)) {
            frostSettings.setMode(checkBoxSmoothSnow.isSelected() ? 2 : 0);
        }
        frostSettings.setSnowUnderTrees(checkBoxSnowUnderTrees.isSelected());
        dimension.setLayerSettings(Frost.INSTANCE, frostSettings);

        if (mode != DEFAULT_SETTINGS) {
            // resources
            ResourcesExporterSettings resourcesSettings = (ResourcesExporterSettings) dimension.getLayerSettings(Resources.INSTANCE);
            if (resourcesSettings == null) {
                resourcesSettings = ResourcesExporterSettings.defaultSettings(platform, dimension.getAnchor(), dimension.getMinHeight(), dimension.getMaxHeight());
            }
            if (jCheckBox8.isSelected()) {
                int minimumLevel = jSlider4.getValue();
                resourcesSettings.setMinimumLevel(minimumLevel);
            } else {
                resourcesSettings.setMinimumLevel(0);
            }
            resourcesSettings.setChance(GOLD_ORE, (Integer) spinnerGoldChance.getValue());
            resourcesSettings.setMinLevel(GOLD_ORE, (Integer) spinnerGoldMinLevel.getValue());
            resourcesSettings.setMaxLevel(GOLD_ORE, (Integer) spinnerGoldMaxLevel.getValue());
            resourcesSettings.setChance(IRON_ORE, (Integer) spinnerIronChance.getValue());
            resourcesSettings.setMinLevel(IRON_ORE, (Integer) spinnerIronMinLevel.getValue());
            resourcesSettings.setMaxLevel(IRON_ORE, (Integer) spinnerIronMaxLevel.getValue());
            resourcesSettings.setChance(COAL, (Integer) spinnerCoalChance.getValue());
            resourcesSettings.setMinLevel(COAL, (Integer) spinnerCoalMinLevel.getValue());
            resourcesSettings.setMaxLevel(COAL, (Integer) spinnerCoalMaxLevel.getValue());
            resourcesSettings.setChance(LAPIS_LAZULI_ORE, (Integer) spinnerLapisChance.getValue());
            resourcesSettings.setMinLevel(LAPIS_LAZULI_ORE, (Integer) spinnerLapisMinLevel.getValue());
            resourcesSettings.setMaxLevel(LAPIS_LAZULI_ORE, (Integer) spinnerLapisMaxLevel.getValue());
            resourcesSettings.setChance(DIAMOND_ORE, (Integer) spinnerDiamondChance.getValue());
            resourcesSettings.setMinLevel(DIAMOND_ORE, (Integer) spinnerDiamondMinLevel.getValue());
            resourcesSettings.setMaxLevel(DIAMOND_ORE, (Integer) spinnerDiamondMaxLevel.getValue());
            resourcesSettings.setChance(REDSTONE_ORE, (Integer) spinnerRedstoneChance.getValue());
            resourcesSettings.setMinLevel(REDSTONE_ORE, (Integer) spinnerRedstoneMinLevel.getValue());
            resourcesSettings.setMaxLevel(REDSTONE_ORE, (Integer) spinnerRedstoneMaxLevel.getValue());
            resourcesSettings.setChance(STATIONARY_WATER, (Integer) spinnerWaterChance.getValue());
            resourcesSettings.setMinLevel(STATIONARY_WATER, (Integer) spinnerWaterMinLevel.getValue());
            resourcesSettings.setMaxLevel(STATIONARY_WATER, (Integer) spinnerWaterMaxLevel.getValue());
            resourcesSettings.setChance(STATIONARY_LAVA, (Integer) spinnerLavaChance.getValue());
            resourcesSettings.setMinLevel(STATIONARY_LAVA, (Integer) spinnerLavaMinLevel.getValue());
            resourcesSettings.setMaxLevel(STATIONARY_LAVA, (Integer) spinnerLavaMaxLevel.getValue());
            resourcesSettings.setChance(DIRT, (Integer) spinnerDirtChance.getValue());
            resourcesSettings.setMinLevel(DIRT, (Integer) spinnerDirtMinLevel.getValue());
            resourcesSettings.setMaxLevel(DIRT, (Integer) spinnerDirtMaxLevel.getValue());
            resourcesSettings.setChance(GRAVEL, (Integer) spinnerGravelChance.getValue());
            resourcesSettings.setMinLevel(GRAVEL, (Integer) spinnerGravelMinLevel.getValue());
            resourcesSettings.setMaxLevel(GRAVEL, (Integer) spinnerGravelMaxLevel.getValue());
            resourcesSettings.setChance(EMERALD_ORE, (Integer) spinnerEmeraldChance.getValue());
            resourcesSettings.setMinLevel(EMERALD_ORE, (Integer) spinnerEmeraldMinLevel.getValue());
            resourcesSettings.setMaxLevel(EMERALD_ORE, (Integer) spinnerEmeraldMaxLevel.getValue());
            resourcesSettings.setChance(QUARTZ_ORE, (Integer) spinnerQuartzChance.getValue());
            resourcesSettings.setMinLevel(QUARTZ_ORE, (Integer) spinnerQuartzMinLevel.getValue());
            resourcesSettings.setMaxLevel(QUARTZ_ORE, (Integer) spinnerQuartzMaxLevel.getValue());
            resourcesSettings.setChance(COPPER_ORE, (Integer) spinnerCopperChance.getValue());
            resourcesSettings.setMinLevel(COPPER_ORE, (Integer) spinnerCopperMinLevel.getValue());
            resourcesSettings.setMaxLevel(COPPER_ORE, (Integer) spinnerCopperMaxLevel.getValue());
            resourcesSettings.setChance(ANCIENT_DEBRIS, (Integer) spinnerAncientDebrisChance.getValue());
            resourcesSettings.setMinLevel(ANCIENT_DEBRIS, (Integer) spinnerAncientDebrisMinLevel.getValue());
            resourcesSettings.setMaxLevel(ANCIENT_DEBRIS, (Integer) spinnerAncientDebrisMaxLevel.getValue());
            dimension.setLayerSettings(Resources.INSTANCE, resourcesSettings);
        }
        
        // annotations
        AnnotationsSettings annotationsSettings = (AnnotationsSettings) dimension.getLayerSettings(Annotations.INSTANCE);
        if (annotationsSettings == null) {
            annotationsSettings = new AnnotationsSettings();
        }
        annotationsSettings.setExport(checkBoxExportAnnotations.isSelected());
        dimension.setLayerSettings(Annotations.INSTANCE, annotationsSettings);
        
        // custom layers
        if ((mode == Mode.EXPORT) && (customLayersTableModel != null) && (! customLayersTableModel.isPristine())) {
            customLayersTableModel.save();
            dimension.changed();
        }

        // export settings
        for (Component component: jTabbedPane1.getComponents()) {
            if (component instanceof ExportSettingsEditor) {
                ExportSettingsEditor editor = (ExportSettingsEditor) component;
                dimension.setExportSettings(editor.getExportSettings());
            }
        }

        // world generation settings
        if (! endlessBorder) {
            final Generator generatorType = (Generator) comboBoxGenerator.getSelectedItem();
            if (generatorType != null) {
                switch (generatorType) {
                    case FLAT:
                        dimension.setGenerator(new SuperflatGenerator(superflatPreset));
                        break;
                    case DEFAULT:
                    case LARGE_BIOMES:
                    case BUFFET:
                    case CUSTOMIZED:
                    case NETHER:
                    case END:
                    case AMPLIFIED:
                        dimension.setGenerator(new SeededGenerator(generatorType, dimension.getMinecraftSeed()));
                        break;
                    case CUSTOM:
                        dimension.setGenerator(new CustomGenerator(generatorName.trim(), customGeneratorSettings));
                        break;
                    case UNKNOWN:
                        // Do nothing
                        break;
                }
            }
        }

        return true;
    }

    public boolean isPopulateSelected() {
        return checkBoxPopulate.isSelected();
    }

    Generator getSelectedGeneratorType() {
        return (Generator) comboBoxGenerator.getSelectedItem();
    }

    void setSelectedGeneratorType(Generator generatorType) {
        comboBoxGenerator.setSelectedItem(generatorType);
    }

    private void initialisePostProcessingTab() {
        if (mode == Mode.EXPORT) {
            ExportSettings exportSettings = dimension.getExportSettings();
            if ((exportSettings == null) && (platformProvider != null)) {
                exportSettings = platformProvider.getDefaultExportSettings(platform);
            }
            if (exportSettings != null) {
                try {
                    ExportSettingsEditor editor = platformProvider.getExportSettingsEditor(platform);
                    editor.setExportSettings(exportSettings);
                    jTabbedPane1.addTab("Post Processing", editor);
                } catch (RuntimeException e) {
                    logger.warn("Could not initialise post processing tab", e);
                }
            }
        }
    }

    private Dimension.Border getSelectedBorder() {
        if (radioButtonLavaBorder.isSelected()) {
            return radioButtonEndlessBorder.isSelected() ? Dimension.Border.ENDLESS_LAVA : Dimension.Border.LAVA;
        } else if (radioButtonNoBorder.isSelected()) {
            return null;
        } else if (radioButtonVoidBorder.isSelected()) {
            return radioButtonEndlessBorder.isSelected() ? Dimension.Border.ENDLESS_VOID : Dimension.Border.VOID;
        } else if (radioButtonWaterBorder.isSelected()){
            return radioButtonEndlessBorder.isSelected() ? Dimension.Border.ENDLESS_WATER : Dimension.Border.WATER;
        } else {
            return radioButtonEndlessBorder.isSelected() ? Dimension.Border.ENDLESS_BARRIER : Dimension.Border.BARRIER;
        }
    }

    private void loadSettings() {
        final int minHeight = dimension.getMinHeight(), maxHeight = dimension.getMaxHeight() - 1;
        
        // general
        ((SpinnerNumberModel) spinnerMinSurfaceDepth.getModel()).setMaximum(maxHeight);
        spinnerMinSurfaceDepth.setValue(dimension.getTopLayerMinDepth());
        ((SpinnerNumberModel) spinnerMaxSurfaceDepth.getModel()).setMaximum(maxHeight);
        spinnerMaxSurfaceDepth.setValue(dimension.getTopLayerMinDepth() + dimension.getTopLayerVariation());
        comboBoxSurfaceLayerAnchor.setSelectedIndex(dimension.getTopLayerAnchor().ordinal());
        Terrain subsurfaceTerrain = dimension.getSubsurfaceMaterial();
        subsurfaceLayerAnchor = dimension.getSubsurfaceLayerAnchor();
        if ((subsurfaceTerrain != null) && subsurfaceTerrain.isCustom()) {
            MixedMaterial material = Terrain.getCustomMaterial(subsurfaceTerrain.getCustomTerrainIndex());
            if (material.getMode() == MixedMaterial.Mode.LAYERED) {
                comboBoxUndergroundLayerAnchor.setSelectedIndex(subsurfaceLayerAnchor.ordinal());
            } else {
                comboBoxUndergroundLayerAnchor.setSelectedItem(null);
            }
        } else {
            comboBoxUndergroundLayerAnchor.setSelectedItem(null);
        }

        if (dimension.getBorder() != null) {
            switch (dimension.getBorder()) {
                case LAVA:
                    radioButtonLavaBorder.setSelected(true);
                    radioButtonFixedBorder.setSelected(true);
                    break;
                case WATER:
                    radioButtonWaterBorder.setSelected(true);
                    radioButtonFixedBorder.setSelected(true);
                    break;
                case VOID:
                    radioButtonVoidBorder.setSelected(true);
                    radioButtonFixedBorder.setSelected(true);
                    break;
                case BARRIER:
                    radioButtonBarrierBorder.setSelected(true);
                    radioButtonFixedBorder.setSelected(true);
                    break;
                case ENDLESS_LAVA:
                    radioButtonLavaBorder.setSelected(true);
                    radioButtonEndlessBorder.setSelected(true);
                    break;
                case ENDLESS_WATER:
                    radioButtonWaterBorder.setSelected(true);
                    radioButtonEndlessBorder.setSelected(true);
                    break;
                case ENDLESS_VOID:
                    radioButtonVoidBorder.setSelected(true);
                    radioButtonEndlessBorder.setSelected(true);
                    break;
                case ENDLESS_BARRIER:
                    radioButtonBarrierBorder.setSelected(true);
                    radioButtonEndlessBorder.setSelected(true);
                    break;
                default:
                    throw new InternalError();
            }
        } else {
            radioButtonNoBorder.setSelected(true);
        }
        ((SpinnerNumberModel) spinnerBorderLevel.getModel()).setMinimum(minHeight);
        ((SpinnerNumberModel) spinnerBorderLevel.getModel()).setMaximum(maxHeight);
        spinnerBorderLevel.setValue(dimension.getBorderLevel());
        spinnerBorderSize.setValue(dimension.getBorderSize() * 128);
        checkBoxWall.setSelected(dimension.getWallType() != null);
        radioButtonBedrockWall.setSelected(dimension.getWallType() == Dimension.WallType.BEDROCK);
        radioButtonBarrierWall.setSelected(dimension.getWallType() == Dimension.WallType.BARIER);
        checkBoxRoof.setSelected(dimension.getRoofType() != null);
        radioButtonBedrockRoof.setSelected(dimension.getRoofType() == Dimension.WallType.BEDROCK);
        radioButtonBarrierRoof.setSelected(dimension.getRoofType() == Dimension.WallType.BARIER);
        spinnerMinecraftSeed.setValue(dimension.getMinecraftSeed());
        checkBoxBottomless.setSelected(dimension.isBottomless());
        checkBoxCoverSteepTerrain.setSelected(dimension.isCoverSteepTerrain());
        ((SpinnerNumberModel) spinnerCeilingHeight.getModel()).setMinimum(minHeight + 1);
        ((SpinnerNumberModel) spinnerCeilingHeight.getModel()).setMaximum(maxHeight + 1);
        spinnerCeilingHeight.setValue(dimension.getCeilingHeight());

        List<Terrain> materialList = new ArrayList<>(Arrays.asList(Terrain.VALUES));
        for (Iterator<Terrain> i = materialList.iterator(); i.hasNext(); ) {
            Terrain terrain = i.next();
            if ((terrain.isCustom() && (! terrain.isConfigured())) || (terrain == Terrain.GRASS) || (terrain == Terrain.DESERT) || (terrain == Terrain.RED_DESERT)) {
                i.remove();
            }
        }
        comboBoxSubsurfaceMaterial.setModel(new DefaultComboBoxModel<>(materialList.toArray(new Terrain[materialList.size()])));
        comboBoxSubsurfaceMaterial.setSelectedItem(dimension.getSubsurfaceMaterial());

        if (comboBoxSubsurfaceBiome.isEnabled()) {
            final List<Integer> allBiomes = listOf(singletonList(null), getAllBiomes(platform, customBiomeManager));
            comboBoxSubsurfaceBiome.setModel(new DefaultComboBoxModel<>(allBiomes.toArray(new Integer[allBiomes.size()])));
            comboBoxSubsurfaceBiome.setSelectedItem(dimension.getUndergroundBiome());
        } else {
            comboBoxSubsurfaceBiome.setModel(new DefaultComboBoxModel<>(new Integer[] { null }));
        }

        // caves
        CavesSettings cavesSettings = (CavesSettings) dimension.getLayerSettings(Caves.INSTANCE);
        if (cavesSettings == null) {
            cavesSettings = new CavesSettings();
        }
        if (cavesSettings.getCavesEverywhereLevel() > 0) {
            checkBoxCavesEverywhere.setSelected(true);
            sliderCavesEverywhereLevel.setValue(cavesSettings.getCavesEverywhereLevel());
        } else {
            checkBoxCavesEverywhere.setSelected(false);
            sliderCavesEverywhereLevel.setValue(8);
        }
        checkBoxCavesBreakSurface.setSelected(cavesSettings.isSurfaceBreaking());
        ((SpinnerNumberModel) spinnerCavesMinLevel.getModel()).setMinimum(minHeight);
        ((SpinnerNumberModel) spinnerCavesMinLevel.getModel()).setMaximum(maxHeight);
        spinnerCavesMinLevel.setValue((cavesSettings.getMinimumLevel() == Integer.MIN_VALUE) ? (minHeight + 8) : Math.max(cavesSettings.getMinimumLevel(), minHeight));
        ((SpinnerNumberModel) spinnerCavesMaxLevel.getModel()).setMinimum(minHeight);
        ((SpinnerNumberModel) spinnerCavesMaxLevel.getModel()).setMaximum(maxHeight);
        spinnerCavesMaxLevel.setValue(Math.min(cavesSettings.getMaximumLevel(), maxHeight));
        CaveDecorationSettings decorationSettings = cavesSettings.getCaveDecorationSettings();
        checkBoxDecorateCaves.setSelected(decorationSettings != null);

        // caverns
        CavernsSettings cavernsSettings = (CavernsSettings) dimension.getLayerSettings(Caverns.INSTANCE);
        if (cavernsSettings == null) {
            cavernsSettings = new CavernsSettings();
        }
        if (cavernsSettings.getCavernsEverywhereLevel() > 0) {
            checkBoxCavernsEverywhere.setSelected(true);
            sliderCavernsEverywhereLevel.setValue(cavernsSettings.getCavernsEverywhereLevel());
        } else {
            checkBoxCavernsEverywhere.setSelected(false);
            sliderCavernsEverywhereLevel.setValue(8);
        }
        ((SpinnerNumberModel) spinnerCavernsFloodLevel.getModel()).setMinimum(minHeight);
        ((SpinnerNumberModel) spinnerCavernsFloodLevel.getModel()).setMaximum(maxHeight);
        if (cavernsSettings.getWaterLevel() >= minHeight) {
            checkBoxFloodCaverns.setSelected(true);
            spinnerCavernsFloodLevel.setValue(cavernsSettings.getWaterLevel());
        } else {
            checkBoxFloodCaverns.setSelected(false);
            spinnerCavernsFloodLevel.setValue(minHeight + 8);
        }
        checkBoxCavernsFloodWithLava.setSelected(cavernsSettings.isFloodWithLava());
        checkBoxCavernsBreakSurface.setSelected(cavernsSettings.isSurfaceBreaking());
        checkBoxCavernsRemoveWater.setSelected(! cavernsSettings.isLeaveWater());
        ((SpinnerNumberModel) spinnerCavernsMinLevel.getModel()).setMinimum(minHeight);
        ((SpinnerNumberModel) spinnerCavernsMinLevel.getModel()).setMaximum(maxHeight);
        spinnerCavernsMinLevel.setValue(Math.max(cavernsSettings.getMinimumLevel(), minHeight));
        ((SpinnerNumberModel) spinnerCavernsMaxLevel.getModel()).setMinimum(minHeight);
        ((SpinnerNumberModel) spinnerCavernsMaxLevel.getModel()).setMaximum(maxHeight);
        spinnerCavernsMaxLevel.setValue(Math.min(cavernsSettings.getMaximumLevel(), maxHeight));
        CaveDecorationSettings cavernDecorationSettings = cavernsSettings.getCaveDecorationSettings();
        if (checkBoxDecorateCaverns.isEnabled()) {
            checkBoxDecorateCaverns.setSelected(cavernDecorationSettings != null);
        }
        if (decorationSettings == null) {
            decorationSettings = cavernDecorationSettings;
        }

        // chasms
        ChasmsSettings chasmsSettings = (ChasmsSettings) dimension.getLayerSettings(Chasms.INSTANCE);
        if (chasmsSettings == null) {
            chasmsSettings = new ChasmsSettings();
        }
        if (chasmsSettings.getChasmsEverywhereLevel() > 0) {
            checkBoxChasmsEverywhere.setSelected(true);
            sliderChasmsEverywhereLevel.setValue(chasmsSettings.getChasmsEverywhereLevel());
        } else {
            checkBoxChasmsEverywhere.setSelected(false);
            sliderChasmsEverywhereLevel.setValue(8);
        }
        checkBoxChasmsBreakSurface.setSelected(chasmsSettings.isSurfaceBreaking());
        ((SpinnerNumberModel) spinnerChasmsMinLevel.getModel()).setMinimum(minHeight);
        ((SpinnerNumberModel) spinnerChasmsMinLevel.getModel()).setMaximum(maxHeight);
        spinnerChasmsMinLevel.setValue(Math.max(chasmsSettings.getMinimumLevel(), minHeight));
        ((SpinnerNumberModel) spinnerChasmsMaxLevel.getModel()).setMinimum(minHeight);
        ((SpinnerNumberModel) spinnerChasmsMaxLevel.getModel()).setMaximum(maxHeight);
        spinnerChasmsMaxLevel.setValue(Math.min(chasmsSettings.getMaximumLevel(), maxHeight));
        CaveDecorationSettings chasmDecorationSettings = chasmsSettings.getCaveDecorationSettings();
        if (checkBoxDecorateChasms.isEnabled()) {
            checkBoxDecorateChasms.setSelected(chasmDecorationSettings != null);
        }
        if (decorationSettings == null) {
            decorationSettings = chasmDecorationSettings;
        }

        // cave decoration settings
        if (decorationSettings == null) {
            decorationSettings = new CaveDecorationSettings();
        }
        checkBoxDecorationBrownMushrooms.setSelected(decorationSettings.isEnabled(BROWN_MUSHROOM));
        checkBoxDecorationGlowLichen.setSelected(decorationSettings.isEnabled(GLOW_LICHEN));
        checkBoxDecorationLushCaves.setSelected(decorationSettings.isEnabled(LUSH_CAVE_PATCHES));
        checkBoxDecorationDripstoneCaves.setSelected(decorationSettings.isEnabled(DRIPSTONE_CAVE_PATCHES));

        // populate
        checkBoxPopulate.setSelected(dimension.isPopulate());
        
        // deciduous
        TreeLayerSettings<DeciduousForest> deciduousSettings = (TreeLayerSettings<DeciduousForest>) dimension.getLayerSettings(DeciduousForest.INSTANCE);
        if (deciduousSettings == null) {
            deciduousSettings = new TreeLayerSettings<>(DeciduousForest.INSTANCE);
        }
        if (deciduousSettings.getMinimumLevel() > 0) {
            checkBoxDeciduousEverywhere.setSelected(true);
            sliderDeciduousLevel.setValue(deciduousSettings.getMinimumLevel());
        } else {
            checkBoxDeciduousEverywhere.setSelected(false);
            sliderDeciduousLevel.setValue(8);
        }
        
        // pine
        TreeLayerSettings<PineForest> pineSettings = (TreeLayerSettings<PineForest>) dimension.getLayerSettings(PineForest.INSTANCE);
        if (pineSettings == null) {
            pineSettings = new TreeLayerSettings<>(PineForest.INSTANCE);
        }
        if (pineSettings.getMinimumLevel() > 0) {
            checkBoxPineEverywhere.setSelected(true);
            sliderPineLevel.setValue(pineSettings.getMinimumLevel());
        } else {
            checkBoxPineEverywhere.setSelected(false);
            sliderPineLevel.setValue(8);
        }
        
        // jungle
        TreeLayerSettings<Jungle> jungleSettings = (TreeLayerSettings<Jungle>) dimension.getLayerSettings(Jungle.INSTANCE);
        if (jungleSettings == null) {
            jungleSettings = new TreeLayerSettings<>(Jungle.INSTANCE);
        }
        if (jungleSettings.getMinimumLevel() > 0) {
            checkBoxJungleEverywhere.setSelected(true);
            sliderJungleLevel.setValue(jungleSettings.getMinimumLevel());
        } else {
            checkBoxJungleEverywhere.setSelected(false);
            sliderJungleLevel.setValue(8);
        }
        
        // swamp
        TreeLayerSettings<SwampLand> swampLandSettings = (TreeLayerSettings<SwampLand>) dimension.getLayerSettings(SwampLand.INSTANCE);
        if (swampLandSettings == null) {
            swampLandSettings = new TreeLayerSettings<>(SwampLand.INSTANCE);
        }
        if (swampLandSettings.getMinimumLevel() > 0) {
            checkBoxSwamplandEverywhere.setSelected(true);
            jSlider6.setValue(swampLandSettings.getMinimumLevel());
        } else {
            checkBoxSwamplandEverywhere.setSelected(false);
            jSlider6.setValue(8);
        }
        
        // frost
        FrostSettings frostSettings = (FrostSettings) dimension.getLayerSettings(Frost.INSTANCE);
        if (frostSettings == null) {
            frostSettings = new FrostSettings();
        }
        checkBoxFrostEverywhere.setSelected(frostSettings.isFrostEverywhere());
        checkBoxSmoothSnow.setSelected((frostSettings.getMode() == 2) || (frostSettings.getMode() == 3));
        checkBoxSnowUnderTrees.setSelected(frostSettings.isSnowUnderTrees());

        if (mode != DEFAULT_SETTINGS) {
            // resources
            ResourcesExporterSettings resourcesSettings = (ResourcesExporterSettings) dimension.getLayerSettings(Resources.INSTANCE);
            if (resourcesSettings == null) {
                resourcesSettings = ResourcesExporterSettings.defaultSettings(platform, dimension.getAnchor(), dimension.getMinHeight(), dimension.getMaxHeight());
                resourcesSettings.setMinimumLevel(0);
            }
            jCheckBox8.setSelected(resourcesSettings.isApplyEverywhere());
            if (resourcesSettings.isApplyEverywhere()) {
                jSlider4.setValue(resourcesSettings.getMinimumLevel());
            } else {
                jSlider4.setValue(8);
            }
            loadResourceSettings(resourcesSettings, minHeight, maxHeight);
        }
        
        // terrain ranges
        if ((mode != Mode.EXPORT)
                && (dimension.getTileFactory() instanceof HeightMapTileFactory)
                && (((HeightMapTileFactory) dimension.getTileFactory()).getTheme() instanceof SimpleTheme)
                && (((SimpleTheme) ((HeightMapTileFactory) dimension.getTileFactory()).getTheme()).getTerrainRanges() != null)) {
            themeEditor.setTheme((SimpleTheme) ((HeightMapTileFactory) dimension.getTileFactory()).getTheme());
        }

        // annotations
        AnnotationsSettings annotationsSettings = (AnnotationsSettings) dimension.getLayerSettings(Annotations.INSTANCE);
        if (annotationsSettings == null) {
            annotationsSettings = new AnnotationsSettings();
        }
        checkBoxExportAnnotations.setSelected(annotationsSettings.isExport());
        
        // custom layers
        if (mode == Mode.EXPORT) {
            final List<CustomLayer> customLayers = dimension.getCustomLayers(true);
            // Don't show layers which cannot be exported, such as custom annotations:
            customLayers.removeIf(layer -> layer.getExporterType() == null);
            if (! customLayers.isEmpty()) {
                customLayersTableModel = new CustomLayersTableModel(customLayers);
                tableCustomLayers.setModel(customLayersTableModel);
                orderPristine = customLayers.stream().noneMatch(layer -> layer.getExportIndex() != null);
            }
        }

        // world generation settings
        endlessBorder = (dimension.getBorder() != null) && dimension.getBorder().isEndless();
        final MapGenerator generator = dimension.getGenerator();
        comboBoxGenerator.setSelectedItem(endlessBorder ? FLAT : ((generator != null) ? generator.getType() : null));
        if (generator != null) {
            savedGeneratorType = generator.getType();
            generatorName = (generator instanceof CustomGenerator) ? ((CustomGenerator) generator).getName() : null;
            customGeneratorSettings = (generator instanceof CustomGenerator) ? ((CustomGenerator) generator).getSettings() : null;
            superflatPreset = (generator instanceof SuperflatGenerator) ? ((SuperflatGenerator) generator).getSettings() : null;
        }

        setControlStates();
    }

    private void loadResourceSettings(ResourcesExporterSettings resourcesSettings, int minZ, int maxZ) {
        // TODOMC118: encode minHeight as Integer.MIN_VALUE and maxHeight as Integer.MAX_VALUE so they adjust automatically
        //  (Or maybe only do this for maxHeight, otherwise _everything_ with minHeight 0 in 1.15 will be extended down for 1.18, which is not correct? Or just accept that?)

        spinnerGoldChance.setValue(resourcesSettings.getChance(GOLD_ORE));
        ((SpinnerNumberModel) spinnerGoldMinLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerGoldMinLevel.getModel()).setMaximum(maxZ);
        spinnerGoldMinLevel.setValue(clamp(minZ, resourcesSettings.getMinLevel(GOLD_ORE), maxZ));
        ((SpinnerNumberModel) spinnerGoldMaxLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerGoldMaxLevel.getModel()).setMaximum(maxZ);
        spinnerGoldMaxLevel.setValue(clamp(minZ, resourcesSettings.getMaxLevel(GOLD_ORE), maxZ));
        spinnerIronChance.setValue(resourcesSettings.getChance(IRON_ORE));
        ((SpinnerNumberModel) spinnerIronMinLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerIronMinLevel.getModel()).setMaximum(maxZ);
        spinnerIronMinLevel.setValue(clamp(minZ, resourcesSettings.getMinLevel(IRON_ORE), maxZ));
        ((SpinnerNumberModel) spinnerIronMaxLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerIronMaxLevel.getModel()).setMaximum(maxZ);
        spinnerIronMaxLevel.setValue(clamp(minZ, resourcesSettings.getMaxLevel(IRON_ORE), maxZ));
        spinnerCoalChance.setValue(resourcesSettings.getChance(COAL));
        ((SpinnerNumberModel) spinnerCoalMinLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerCoalMinLevel.getModel()).setMaximum(maxZ);
        spinnerCoalMinLevel.setValue(clamp(minZ, resourcesSettings.getMinLevel(COAL), maxZ));
        ((SpinnerNumberModel) spinnerCoalMaxLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerCoalMaxLevel.getModel()).setMaximum(maxZ);
        spinnerCoalMaxLevel.setValue(clamp(minZ, resourcesSettings.getMaxLevel(COAL), maxZ));
        spinnerLapisChance.setValue(resourcesSettings.getChance(LAPIS_LAZULI_ORE));
        ((SpinnerNumberModel) spinnerLapisMinLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerLapisMinLevel.getModel()).setMaximum(maxZ);
        spinnerLapisMinLevel.setValue(clamp(minZ, resourcesSettings.getMinLevel(LAPIS_LAZULI_ORE), maxZ));
        ((SpinnerNumberModel) spinnerLapisMaxLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerLapisMaxLevel.getModel()).setMaximum(maxZ);
        spinnerLapisMaxLevel.setValue(clamp(minZ, resourcesSettings.getMaxLevel(LAPIS_LAZULI_ORE), maxZ));
        spinnerDiamondChance.setValue(resourcesSettings.getChance(DIAMOND_ORE));
        ((SpinnerNumberModel) spinnerDiamondMinLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerDiamondMinLevel.getModel()).setMaximum(maxZ);
        spinnerDiamondMinLevel.setValue(clamp(minZ, resourcesSettings.getMinLevel(DIAMOND_ORE), maxZ));
        ((SpinnerNumberModel) spinnerDiamondMaxLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerDiamondMaxLevel.getModel()).setMaximum(maxZ);
        spinnerDiamondMaxLevel.setValue(clamp(minZ, resourcesSettings.getMaxLevel(DIAMOND_ORE), maxZ));
        spinnerRedstoneChance.setValue(resourcesSettings.getChance(REDSTONE_ORE));
        ((SpinnerNumberModel) spinnerRedstoneMinLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerRedstoneMinLevel.getModel()).setMaximum(maxZ);
        spinnerRedstoneMinLevel.setValue(clamp(minZ, resourcesSettings.getMinLevel(REDSTONE_ORE), maxZ));
        ((SpinnerNumberModel) spinnerRedstoneMaxLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerRedstoneMaxLevel.getModel()).setMaximum(maxZ);
        spinnerRedstoneMaxLevel.setValue(clamp(minZ, resourcesSettings.getMaxLevel(REDSTONE_ORE), maxZ));
        spinnerWaterChance.setValue(resourcesSettings.getChance(STATIONARY_WATER));
        ((SpinnerNumberModel) spinnerWaterMinLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerWaterMinLevel.getModel()).setMaximum(maxZ);
        spinnerWaterMinLevel.setValue(clamp(minZ, resourcesSettings.getMinLevel(STATIONARY_WATER), maxZ));
        ((SpinnerNumberModel) spinnerWaterMaxLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerWaterMaxLevel.getModel()).setMaximum(maxZ);
        spinnerWaterMaxLevel.setValue(clamp(minZ, resourcesSettings.getMaxLevel(STATIONARY_WATER), maxZ));
        spinnerLavaChance.setValue(resourcesSettings.getChance(STATIONARY_LAVA));
        ((SpinnerNumberModel) spinnerLavaMinLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerLavaMinLevel.getModel()).setMaximum(maxZ);
        spinnerLavaMinLevel.setValue(clamp(minZ, resourcesSettings.getMinLevel(STATIONARY_LAVA), maxZ));
        ((SpinnerNumberModel) spinnerLavaMaxLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerLavaMaxLevel.getModel()).setMaximum(maxZ);
        spinnerLavaMaxLevel.setValue(clamp(minZ, resourcesSettings.getMaxLevel(STATIONARY_LAVA), maxZ));
        spinnerDirtChance.setValue(resourcesSettings.getChance(DIRT));
        ((SpinnerNumberModel) spinnerDirtMinLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerDirtMinLevel.getModel()).setMaximum(maxZ);
        spinnerDirtMinLevel.setValue(clamp(minZ, resourcesSettings.getMinLevel(DIRT), maxZ));
        ((SpinnerNumberModel) spinnerDirtMaxLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerDirtMaxLevel.getModel()).setMaximum(maxZ);
        spinnerDirtMaxLevel.setValue(clamp(minZ, resourcesSettings.getMaxLevel(DIRT), maxZ));
        spinnerGravelChance.setValue(resourcesSettings.getChance(GRAVEL));
        ((SpinnerNumberModel) spinnerGravelMinLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerGravelMinLevel.getModel()).setMaximum(maxZ);
        spinnerGravelMinLevel.setValue(clamp(minZ, resourcesSettings.getMinLevel(GRAVEL), maxZ));
        ((SpinnerNumberModel) spinnerGravelMaxLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerGravelMaxLevel.getModel()).setMaximum(maxZ);
        spinnerGravelMaxLevel.setValue(clamp(minZ, resourcesSettings.getMaxLevel(GRAVEL), maxZ));
        spinnerEmeraldChance.setValue(resourcesSettings.getChance(EMERALD_ORE));
        ((SpinnerNumberModel) spinnerEmeraldMinLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerEmeraldMinLevel.getModel()).setMaximum(maxZ);
        spinnerEmeraldMinLevel.setValue(clamp(minZ, resourcesSettings.getMinLevel(EMERALD_ORE), maxZ));
        ((SpinnerNumberModel) spinnerEmeraldMaxLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerEmeraldMaxLevel.getModel()).setMaximum(maxZ);
        spinnerEmeraldMaxLevel.setValue(clamp(minZ, resourcesSettings.getMaxLevel(EMERALD_ORE), maxZ));
        spinnerQuartzChance.setValue(resourcesSettings.getChance(QUARTZ_ORE));
        ((SpinnerNumberModel) spinnerQuartzMinLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerQuartzMinLevel.getModel()).setMaximum(maxZ);
        spinnerQuartzMinLevel.setValue(clamp(minZ, resourcesSettings.getMinLevel(QUARTZ_ORE), maxZ));
        ((SpinnerNumberModel) spinnerQuartzMaxLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerQuartzMaxLevel.getModel()).setMaximum(maxZ);
        spinnerQuartzMaxLevel.setValue(clamp(minZ, resourcesSettings.getMaxLevel(QUARTZ_ORE), maxZ));
        spinnerCopperChance.setValue(resourcesSettings.getChance(COPPER_ORE));
        ((SpinnerNumberModel) spinnerCopperMinLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerCopperMinLevel.getModel()).setMaximum(maxZ);
        spinnerCopperMinLevel.setValue(clamp(minZ, resourcesSettings.getMinLevel(COPPER_ORE), maxZ));
        ((SpinnerNumberModel) spinnerCopperMaxLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerCopperMaxLevel.getModel()).setMaximum(maxZ);
        spinnerCopperMaxLevel.setValue(clamp(minZ, resourcesSettings.getMaxLevel(COPPER_ORE), maxZ));
        spinnerAncientDebrisChance.setValue(resourcesSettings.getChance(ANCIENT_DEBRIS));
        ((SpinnerNumberModel) spinnerAncientDebrisMinLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerAncientDebrisMinLevel.getModel()).setMaximum(maxZ);
        spinnerAncientDebrisMinLevel.setValue(clamp(minZ, resourcesSettings.getMinLevel(ANCIENT_DEBRIS), maxZ));
        ((SpinnerNumberModel) spinnerAncientDebrisMaxLevel.getModel()).setMinimum(minZ);
        ((SpinnerNumberModel) spinnerAncientDebrisMaxLevel.getModel()).setMaximum(maxZ);
        spinnerAncientDebrisMaxLevel.setValue(clamp(minZ, resourcesSettings.getMaxLevel(ANCIENT_DEBRIS), maxZ));
    }

    private void setControlStates() {
        final boolean enabled = isEnabled();
        final Anchor anchor = (dimension != null) ? dimension.getAnchor() : null;
        final boolean dim0 = (anchor != null) && (anchor.dim == Constants.DIM_NORMAL) && (anchor.role == DETAIL) && (! anchor.invert);
        final boolean ceiling = (anchor != null) && anchor.invert;
        final boolean caveFloor = (anchor != null) && (anchor.role == CAVE_FLOOR);
        final boolean floatingFloor = (anchor != null) && (anchor.role == FLOATING_FLOOR);
        final boolean floorDimension = caveFloor || floatingFloor;
        final boolean master = (anchor != null) && (anchor.role == MASTER);
        final boolean decorations = checkBoxDecorateCaverns.isSelected() || checkBoxDecorateCaves.isSelected() || checkBoxDecorateChasms.isSelected();
        final Set<Platform.Capability> capabilities = platform.capabilities;
        setEnabled(radioButtonLavaBorder, enabled && (! ceiling) && (! floorDimension) && (! master));
        setEnabled(radioButtonNoBorder, enabled && (! ceiling) && (! floorDimension) && (! master));
        setEnabled(radioButtonVoidBorder, enabled && (! ceiling) && (! floorDimension) && (! master));
        setEnabled(radioButtonWaterBorder, enabled && (! ceiling) && (! floorDimension) && (! master));
        setEnabled(radioButtonBarrierBorder, enabled && (! ceiling) && (! floorDimension) && (! master));
        setEnabled(spinnerBorderLevel, enabled && (! ceiling) && (! floorDimension) && (! master) && (radioButtonLavaBorder.isSelected() || radioButtonWaterBorder.isSelected()));
        setEnabled(radioButtonFixedBorder, enabled && (! ceiling) && (! floorDimension) && (! master) && (! radioButtonNoBorder.isSelected()));
        setEnabled(radioButtonEndlessBorder, enabled && (capabilities.contains(GENERATOR_PER_DIMENSION) || dim0) && (! ceiling) && (! floorDimension) && (! master) && (! radioButtonNoBorder.isSelected()));
        setEnabled(spinnerBorderSize, enabled && (! ceiling) && (! floorDimension) && (! master) && (! radioButtonNoBorder.isSelected()) && radioButtonFixedBorder.isSelected());
        setEnabled(sliderCavesEverywhereLevel, enabled && checkBoxCavesEverywhere.isSelected());
        setEnabled(sliderCavernsEverywhereLevel, enabled && checkBoxCavernsEverywhere.isSelected());
        setEnabled(sliderChasmsEverywhereLevel, enabled && checkBoxChasmsEverywhere.isSelected());
        setEnabled(spinnerCavernsFloodLevel, enabled && checkBoxFloodCaverns.isSelected());
        setEnabled(checkBoxCavernsFloodWithLava, enabled && checkBoxFloodCaverns.isSelected());
        setEnabled(sliderDeciduousLevel, enabled && checkBoxDeciduousEverywhere.isSelected());
        setEnabled(sliderPineLevel, enabled && checkBoxPineEverywhere.isSelected());
        setEnabled(sliderJungleLevel, enabled && checkBoxJungleEverywhere.isSelected());
        setEnabled(jSlider6, enabled && checkBoxSwamplandEverywhere.isSelected());
        setEnabled(jSlider4, enabled && jCheckBox8.isSelected());
        setEnabled(spinnerMinecraftSeed, (mode != Mode.DEFAULT_SETTINGS) && enabled && dim0);
        setEnabled(checkBoxPopulate, capabilities.contains(POPULATE) && enabled && dim0);
        setEnabled(checkBoxCavernsRemoveWater, enabled && (checkBoxCavesBreakSurface.isSelected() || checkBoxCavernsBreakSurface.isSelected() || checkBoxChasmsBreakSurface.isSelected()));
        setEnabled(spinnerCeilingHeight, enabled && ceiling);
        final int[] selectedRows = tableCustomLayers.getSelectedRows();
        boolean headerIncluded = false, disabledLayersFound = false, enabledLayersFound = false;
        if (selectedRows.length > 0) {
            for (int row = selectedRows[0]; row <= selectedRows[selectedRows.length - 1]; row++) {
                if (customLayersTableModel.isHeaderRow(row)) {
                    headerIncluded = true;
                } else if ((boolean) customLayersTableModel.getValueAt(row, COLUMN_EXPORT)) {
                    enabledLayersFound = true;
                } else {
                    disabledLayersFound = true;
                }
            }
        }
        setEnabled(buttonSelectPaint, enabled && (customLayersTableModel != null));
        setEnabled(buttonCustomLayerUp, enabled && (selectedRows.length > 0) && (! headerIncluded) && (! customLayersTableModel.isHeaderRow(selectedRows[0])) && (selectedRows[0] > 0) && (! customLayersTableModel.isHeaderRow(selectedRows[0] - 1)));
        setEnabled(buttonCustomLayerTop, buttonCustomLayerUp.isEnabled());
        setEnabled(buttonCustomLayerDown, enabled && (selectedRows.length > 0) && (! headerIncluded) && (! customLayersTableModel.isHeaderRow(selectedRows[selectedRows.length - 1])) && (selectedRows[selectedRows.length - 1] < (tableCustomLayers.getRowCount() - 1)) && (! customLayersTableModel.isHeaderRow(selectedRows[selectedRows.length - 1] + 1)));
        setEnabled(buttonCustomLayerBottom, buttonCustomLayerDown.isEnabled());
        setEnabled(buttonDisableLayers, enabled && enabledLayersFound);
        setEnabled(buttonEnableLayers, enabled && disabledLayersFound);
        setEnabled(buttonReset, enabled && (! orderPristine));
        if (! enabled) {
            setEnabled(comboBoxUndergroundLayerAnchor, false);
        } else {
            Terrain subsurfaceTerrain = (Terrain) comboBoxSubsurfaceMaterial.getSelectedItem();
            if ((subsurfaceTerrain != null) && subsurfaceTerrain.isCustom()) {
                MixedMaterial material = Terrain.getCustomMaterial(subsurfaceTerrain.getCustomTerrainIndex());
                setEnabled(comboBoxUndergroundLayerAnchor, material.getMode() == MixedMaterial.Mode.LAYERED);
            } else {
                setEnabled(comboBoxUndergroundLayerAnchor, false);
            }
        }
        setEnabled(comboBoxGenerator, enabled && (! endlessBorder) && (! ceiling) && (! floorDimension) && (! master));
        setEnabled(buttonGeneratorOptions, enabled && (! endlessBorder) && (! ceiling) && (! floorDimension)
                && (! master) && ((comboBoxGenerator.getSelectedItem() == Generator.FLAT)
                || ((comboBoxGenerator.getSelectedItem() == CUSTOM) && (customGeneratorSettings == null))));
        setEnabled(checkBoxWall, enabled && (! endlessBorder) && (! ceiling) && (! floorDimension) && (! master));
        setEnabled(radioButtonBedrockWall, enabled && (! endlessBorder) && checkBoxWall.isSelected());
        setEnabled(radioButtonBarrierWall, enabled && (! endlessBorder) && checkBoxWall.isSelected());
        setEnabled(checkBoxRoof, enabled && (! ceiling) && (! floorDimension) && (! master));
        setEnabled(radioButtonBedrockRoof, enabled && checkBoxRoof.isSelected());
        setEnabled(radioButtonBarrierRoof, enabled && checkBoxRoof.isSelected());
        setEnabled(checkBoxDecorateCaverns, enabled);
        setEnabled(checkBoxDecorateCaves, enabled);
        setEnabled(checkBoxDecorateChasms, enabled);
        setEnabled(checkBoxDecorationBrownMushrooms, enabled && decorations);
        final boolean mcVersionAtLeast1_17 = platform.getAttribute(ATTRIBUTE_MC_VERSION).isAtLeast(V_1_17);
        setEnabled(checkBoxDecorationGlowLichen, enabled && decorations && mcVersionAtLeast1_17);
        setEnabled(checkBoxDecorationLushCaves, enabled && decorations && mcVersionAtLeast1_17);
        setEnabled(checkBoxDecorationDripstoneCaves, enabled && decorations && mcVersionAtLeast1_17);
        setEnabled(checkBoxCoverSteepTerrain, enabled && (! caveFloor) && (! master)); // TODO make it possible for this to be different for the master dimension
        setEnabled(comboBoxSurfaceLayerAnchor, enabled);
        setEnabled(comboBoxSubsurfaceMaterial, enabled && (! caveFloor) && (! master)); // TODO make it possible for this to be different for the master dimension
        setEnabled(comboBoxUndergroundLayerAnchor, enabled && (! caveFloor) && (! master)); // TODO make it possible for this to be different for the master dimension
        setEnabled(checkBoxBottomless, enabled && (! floorDimension) && (! master)); // TODO make it possible for this to be different for the master dimension
        setEnabled(comboBoxSubsurfaceBiome, enabled && ((capabilities.contains(BIOMES_3D) || capabilities.contains(NAMED_BIOMES))) && (! caveFloor) && (! master) && (! ceiling)); // TODO make it possible for this to be different for the master dimension TODO make this work for ceiling dimensions
    }
    
    private void setEnabled(Component component, boolean enabled) {
        if (component.isEnabled() != enabled) {
            component.setEnabled(enabled);
        }
    }

    private void configureSpinners(final JSpinner chanceSpinner, final JSpinner minSpinner, final JSpinner maxSpinner) {
        if (chanceSpinner != null) {
            chanceSpinner.setEditor(new NumberEditor(chanceSpinner, "0"));
            minSpinner.setEnabled((int) chanceSpinner.getValue() != 0);
            maxSpinner.setEnabled((int) chanceSpinner.getValue() != 0);
            chanceSpinner.addChangeListener(e -> {
                minSpinner.setEnabled((int) chanceSpinner.getValue() != 0);
                maxSpinner.setEnabled((int) chanceSpinner.getValue() != 0);
            });
        }
        minSpinner.setEditor(new NumberEditor(minSpinner, "0"));
        minSpinner.addChangeListener(e -> {
            int newMinValue = (Integer) minSpinner.getValue();
            int currentMaxValue = (Integer) maxSpinner.getValue();
            if (newMinValue > currentMaxValue) {
                maxSpinner.setValue(newMinValue);
            }
        });
        maxSpinner.setEditor(new NumberEditor(maxSpinner, "0"));
        maxSpinner.addChangeListener(e -> {
            int newMaxValue = (Integer) maxSpinner.getValue();
            int currentMinValue = (Integer) minSpinner.getValue();
            if (newMaxValue < currentMinValue) {
                minSpinner.setValue(newMaxValue);
            }
        });
    }

    private void borderChanged() {
        final boolean previousEndlessBorder = endlessBorder;
        Dimension.Border border = getSelectedBorder();
        endlessBorder = (border != null) && border.isEndless();
        if (endlessBorder != previousEndlessBorder) {
            programmaticChange = true;
            try {
                if (endlessBorder) {
                    savedGeneratorType = (Generator) comboBoxGenerator.getSelectedItem();
                    comboBoxGenerator.setSelectedItem(FLAT);
                } else {
                    comboBoxGenerator.setSelectedItem(savedGeneratorType);
                }
            } finally {
                programmaticChange = false;
            }
        }
    }

    private void updateGeneratorButtonTooltip() {
        if (comboBoxGenerator.getSelectedItem() != null) {
            switch ((Generator) comboBoxGenerator.getSelectedItem()) {
                case FLAT:
                    buttonGeneratorOptions.setToolTipText("Edit the Superflat mode preset");
                    break;
                case CUSTOM:
                    buttonGeneratorOptions.setToolTipText("Set the custom world generator name");
                    break;
                default:
                    buttonGeneratorOptions.setToolTipText(null);
                    break;
            }
        } else {
            buttonGeneratorOptions.setToolTipText(null);
        }
    }

    private void disableSelectedLayers() {
        for (int row: tableCustomLayers.getSelectedRows()) {
            if (! customLayersTableModel.isHeaderRow(row)) {
                customLayersTableModel.setExport(row, false);
            }
        }
        setControlStates();
    }

    private void enableSelectedLayers() {
        for (int row: tableCustomLayers.getSelectedRows()) {
            if (! customLayersTableModel.isHeaderRow(row)) {
                customLayersTableModel.setExport(row, true);
            }
        }
        setControlStates();
    }

    private void selectPaintOnMap() {
        Container parent = getParent();
        while ((parent != null) && (! (parent instanceof WPDialogWithPaintSelection))) {
            parent = parent.getParent();
        }
        if (parent != null) {
            ((WPDialogWithPaintSelection) parent).selectFromMap(singleton(LAYER), new Eyedropper.SelectionListener() {
                @Override
                public void layerSelected(Layer layer, int value) {
                    if (layer instanceof CustomLayer) {
                        final int index = customLayersTableModel.getLayerIndex((CustomLayer) layer);
                        if (index != -1) {
                            tableCustomLayers.getSelectionModel().setSelectionInterval(index, index);
                            tableCustomLayers.scrollRectToVisible(tableCustomLayers.getCellRect(index, 0, true));
                        } else {
                            beepAndShowError(DimensionPropertiesEditor.this, "Layer " + layer.getName() + " not in list", "Not In List");
                        }
                    } else {
                        beepAndShowError(DimensionPropertiesEditor.this, "Layer " + layer.getName() + " is not a Custom Layer", "Not A Custom Layer");
                    }
                }

                @Override public void terrainSelected(Terrain terrain) {}
                @Override public void selectionCancelled(boolean byUser) {}
            });
        } else {
            DesktopUtils.beep();
        }
    }

    private void resetOrder() {
        if (JOptionPane.showConfirmDialog(this, "Do you want to reset the order of all custom layers to the default?\nThis cannot be undone!", "Confirm Order Reset", YES_NO_OPTION) != YES_OPTION) {
            return;
        }
        final List<CustomLayer> customLayers = dimension.getCustomLayers(true);
        // Don't show layers which cannot be exported, such as custom annotations:
        customLayers.removeIf(layer -> layer.getExporterType() == null);
        customLayers.forEach(layer -> layer.setExportIndex(null));
        customLayersTableModel = new CustomLayersTableModel(customLayers);
        tableCustomLayers.setModel(customLayersTableModel);
        orderPristine = true;
        setControlStates();
    }

    private void resetResources() {
        if (JOptionPane.showConfirmDialog(this, "Do you want to reset the resource settings to Minecraft-like defaults?", "Confirm Resources Reset", YES_NO_OPTION) != YES_OPTION) {
            return;
        }
        loadResourceSettings(ResourcesExporterSettings.defaultSettings(platform, dimension.getAnchor(), dimension.getMinHeight(), dimension.getMaxHeight()), dimension.getMinHeight(), dimension.getMaxHeight());
    }

    /**
     * This method is called from within the constructor to
     * initialize the form.
     * WARNING: Do NOT modify this code. The content of this method is
     * always regenerated by the Form Editor.
     */
    private void initComponents() {


        buttonGroup1 = new javax.swing.ButtonGroup();
        buttonGroup3 = new javax.swing.ButtonGroup();
        buttonGroup5 = new javax.swing.ButtonGroup();
        buttonGroup2 = new javax.swing.ButtonGroup();
        jTabbedPane1 = new javax.swing.JTabbedPane();
        comboBoxSubsurfaceMaterial = new javax.swing.JComboBox<>();
        spinnerMinSurfaceDepth = new javax.swing.JSpinner();
        spinnerMaxSurfaceDepth = new javax.swing.JSpinner();
        checkBoxBottomless = new javax.swing.JCheckBox();
        checkBoxCoverSteepTerrain = new javax.swing.JCheckBox();
        spinnerCeilingHeight = new javax.swing.JSpinner();
        comboBoxSurfaceLayerAnchor = new javax.swing.JComboBox<>();
        comboBoxUndergroundLayerAnchor = new javax.swing.JComboBox<>();
        checkBoxWall = new javax.swing.JCheckBox();
        spinnerBorderLevel = new javax.swing.JSpinner();
        radioButtonWaterBorder = new javax.swing.JRadioButton();
        radioButtonEndlessBorder = new javax.swing.JRadioButton();
        spinnerBorderSize = new javax.swing.JSpinner();
        radioButtonBedrockRoof = new javax.swing.JRadioButton();
        radioButtonLavaBorder = new javax.swing.JRadioButton();
        radioButtonNoBorder = new javax.swing.JRadioButton();
        radioButtonBarrierRoof = new javax.swing.JRadioButton();
        checkBoxRoof = new javax.swing.JCheckBox();
        radioButtonFixedBorder = new javax.swing.JRadioButton();
        radioButtonBedrockWall = new javax.swing.JRadioButton();
        radioButtonVoidBorder = new javax.swing.JRadioButton();
        radioButtonBarrierWall = new javax.swing.JRadioButton();
        radioButtonBarrierBorder = new javax.swing.JRadioButton();
        buttonGeneratorOptions = new javax.swing.JButton();
        spinnerMinecraftSeed = new javax.swing.JSpinner();
        comboBoxGenerator = new javax.swing.JComboBox<>();
        comboBoxSubsurfaceBiome = new javax.swing.JComboBox<>();
        themeEditor = new org.pepsoft.worldpainter.themes.impl.simple.SimpleThemeEditor();
        checkBoxCavesEverywhere = new javax.swing.JCheckBox();
        sliderCavesEverywhereLevel = new javax.swing.JSlider();
        checkBoxCavernsEverywhere = new javax.swing.JCheckBox();
        sliderCavernsEverywhereLevel = new javax.swing.JSlider();
        checkBoxChasmsEverywhere = new javax.swing.JCheckBox();
        sliderChasmsEverywhereLevel = new javax.swing.JSlider();
        spinnerCavesMinLevel = new javax.swing.JSpinner();
        spinnerCavesMaxLevel = new javax.swing.JSpinner();
        spinnerCavernsMinLevel = new javax.swing.JSpinner();
        spinnerCavernsMaxLevel = new javax.swing.JSpinner();
        spinnerChasmsMinLevel = new javax.swing.JSpinner();
        spinnerChasmsMaxLevel = new javax.swing.JSpinner();
        checkBoxFloodCaverns = new javax.swing.JCheckBox();
        spinnerCavernsFloodLevel = new javax.swing.JSpinner();
        checkBoxCavernsFloodWithLava = new javax.swing.JCheckBox();
        checkBoxCavesBreakSurface = new javax.swing.JCheckBox();
        checkBoxCavernsBreakSurface = new javax.swing.JCheckBox();
        checkBoxChasmsBreakSurface = new javax.swing.JCheckBox();
        checkBoxCavernsRemoveWater = new javax.swing.JCheckBox();
        checkBoxDecorationBrownMushrooms = new javax.swing.JCheckBox();
        checkBoxDecorationGlowLichen = new javax.swing.JCheckBox();
        checkBoxDecorationLushCaves = new javax.swing.JCheckBox();
        checkBoxDecorationDripstoneCaves = new javax.swing.JCheckBox();
        checkBoxDecorateCaves = new javax.swing.JCheckBox();
        checkBoxDecorateCaverns = new javax.swing.JCheckBox();
        checkBoxDecorateChasms = new javax.swing.JCheckBox();
        jCheckBox8 = new javax.swing.JCheckBox();
        jSlider4 = new javax.swing.JSlider();
        spinnerIronMaxLevel = new javax.swing.JSpinner();
        spinnerWaterChance = new javax.swing.JSpinner();
        spinnerWaterMinLevel = new javax.swing.JSpinner();
        spinnerEmeraldMinLevel = new javax.swing.JSpinner();
        spinnerCoalChance = new javax.swing.JSpinner();
        spinnerCoalMaxLevel = new javax.swing.JSpinner();
        spinnerCoalMinLevel = new javax.swing.JSpinner();
        spinnerEmeraldMaxLevel = new javax.swing.JSpinner();
        spinnerLapisChance = new javax.swing.JSpinner();
        spinnerIronChance = new javax.swing.JSpinner();
        spinnerGoldChance = new javax.swing.JSpinner();
        spinnerLapisMinLevel = new javax.swing.JSpinner();
        spinnerGoldMaxLevel = new javax.swing.JSpinner();
        spinnerDiamondMinLevel = new javax.swing.JSpinner();
        spinnerWaterMaxLevel = new javax.swing.JSpinner();
        spinnerLapisMaxLevel = new javax.swing.JSpinner();
        spinnerDiamondMaxLevel = new javax.swing.JSpinner();
        spinnerLavaMinLevel = new javax.swing.JSpinner();
        spinnerLavaMaxLevel = new javax.swing.JSpinner();
        spinnerIronMinLevel = new javax.swing.JSpinner();
        spinnerGoldMinLevel = new javax.swing.JSpinner();
        spinnerLavaChance = new javax.swing.JSpinner();
        spinnerEmeraldChance = new javax.swing.JSpinner();
        spinnerDiamondChance = new javax.swing.JSpinner();
        spinnerCopperMinLevel = new javax.swing.JSpinner();
        spinnerGravelChance = new javax.swing.JSpinner();
        spinnerRedstoneMinLevel = new javax.swing.JSpinner();
        spinnerCopperChance = new javax.swing.JSpinner();
        spinnerDirtChance = new javax.swing.JSpinner();
        spinnerRedstoneChance = new javax.swing.JSpinner();
        spinnerGravelMaxLevel = new javax.swing.JSpinner();
        spinnerCopperMaxLevel = new javax.swing.JSpinner();
        spinnerGravelMinLevel = new javax.swing.JSpinner();
        spinnerDirtMinLevel = new javax.swing.JSpinner();
        spinnerDirtMaxLevel = new javax.swing.JSpinner();
        spinnerRedstoneMaxLevel = new javax.swing.JSpinner();
        spinnerQuartzChance = new javax.swing.JSpinner();
        spinnerQuartzMaxLevel = new javax.swing.JSpinner();
        spinnerAncientDebrisMaxLevel = new javax.swing.JSpinner();
        spinnerAncientDebrisMinLevel = new javax.swing.JSpinner();
        spinnerAncientDebrisChance = new javax.swing.JSpinner();
        spinnerQuartzMinLevel = new javax.swing.JSpinner();
        jButton1 = new javax.swing.JButton();
        checkBoxPopulate = new javax.swing.JCheckBox();
        checkBoxDeciduousEverywhere = new javax.swing.JCheckBox();
        sliderDeciduousLevel = new javax.swing.JSlider();
        checkBoxFrostEverywhere = new javax.swing.JCheckBox();
        checkBoxPineEverywhere = new javax.swing.JCheckBox();
        sliderPineLevel = new javax.swing.JSlider();
        checkBoxSmoothSnow = new javax.swing.JCheckBox();
        checkBoxJungleEverywhere = new javax.swing.JCheckBox();
        sliderJungleLevel = new javax.swing.JSlider();
        checkBoxSwamplandEverywhere = new javax.swing.JCheckBox();
        jSlider6 = new javax.swing.JSlider();
        checkBoxSnowUnderTrees = new javax.swing.JCheckBox();
        checkBoxExportAnnotations = new javax.swing.JCheckBox();
        jPanel7 = new javax.swing.JPanel();
        jLabel82 = new javax.swing.JLabel();
        jScrollPane1 = new javax.swing.JScrollPane();
        tableCustomLayers = new javax.swing.JTable();
        buttonCustomLayerUp = new javax.swing.JButton();
        buttonCustomLayerDown = new javax.swing.JButton();
        buttonCustomLayerTop = new javax.swing.JButton();
        buttonCustomLayerBottom = new javax.swing.JButton();
        buttonDisableLayers = new javax.swing.JButton();
        buttonEnableLayers = new javax.swing.JButton();
        buttonSelectPaint = new javax.swing.JButton();
        buttonReset = new javax.swing.JButton();

        comboBoxSubsurfaceMaterial.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                comboBoxSubsurfaceMaterialActionPerformed(evt);
            }
        });

        spinnerMinSurfaceDepth.setModel(new javax.swing.SpinnerNumberModel(3, 1, 255, 1));
        spinnerMinSurfaceDepth.addChangeListener(new javax.swing.event.ChangeListener() {
            public void stateChanged(javax.swing.event.ChangeEvent evt) {
                spinnerMinSurfaceDepthStateChanged(evt);
            }
        });

        spinnerMaxSurfaceDepth.setModel(new javax.swing.SpinnerNumberModel(7, 1, 255, 1));
        spinnerMaxSurfaceDepth.addChangeListener(new javax.swing.event.ChangeListener() {
            public void stateChanged(javax.swing.event.ChangeEvent evt) {
                spinnerMaxSurfaceDepthStateChanged(evt);
            }
        });

        checkBoxBottomless.setText("Bottomless world");
        checkBoxBottomless.setToolTipText("<html>Generate a bottomless map:\n<ul><li>No bedrock at the bottom of the map\n<li>Caverns and chasms are open to the void</html>");

        checkBoxCoverSteepTerrain.setText("Keep steep terrain covered");
        checkBoxCoverSteepTerrain.setToolTipText("<html>Enable this to extend the top layer<br>\ndownwards on steep terrain such as cliffs <br>\nso that the underground material is never exposed.</html>");

        spinnerCeilingHeight.setModel(new javax.swing.SpinnerNumberModel(256, 1, 256, 1));

        comboBoxSurfaceLayerAnchor.setModel(new javax.swing.DefaultComboBoxModel<>(new String[] { "Bedrock", "Terrain" }));

        comboBoxUndergroundLayerAnchor.setModel(new javax.swing.DefaultComboBoxModel<>(new String[] { "Bedrock", "Terrain" }));
        comboBoxUndergroundLayerAnchor.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                comboBoxUndergroundLayerAnchorActionPerformed(evt);
            }
        });

        checkBoxWall.setText("Wall:");
        checkBoxWall.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxWallActionPerformed(evt);
            }
        });

        spinnerBorderLevel.setModel(new javax.swing.SpinnerNumberModel(62, 0, 127, 1));
        spinnerBorderLevel.setEnabled(false);

        buttonGroup1.add(radioButtonWaterBorder);
        radioButtonWaterBorder.setText("Water");
        radioButtonWaterBorder.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                radioButtonWaterBorderActionPerformed(evt);
            }
        });

        buttonGroup3.add(radioButtonEndlessBorder);
        radioButtonEndlessBorder.setText("Endless");
        radioButtonEndlessBorder.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                radioButtonEndlessBorderActionPerformed(evt);
            }
        });

        spinnerBorderSize.setModel(new javax.swing.SpinnerNumberModel(256, 128, null, 128));
        spinnerBorderSize.setEnabled(false);
        spinnerBorderSize.addChangeListener(new javax.swing.event.ChangeListener() {
            public void stateChanged(javax.swing.event.ChangeEvent evt) {
                spinnerBorderSizeStateChanged(evt);
            }
        });

        buttonGroup5.add(radioButtonBedrockRoof);
        radioButtonBedrockRoof.setSelected(true);
        radioButtonBedrockRoof.setText("Bedrock");
        radioButtonBedrockRoof.setEnabled(false);
        radioButtonBedrockRoof.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                radioButtonBedrockRoofActionPerformed(evt);
            }
        });

        buttonGroup1.add(radioButtonLavaBorder);
        radioButtonLavaBorder.setText("Lava");
        radioButtonLavaBorder.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                radioButtonLavaBorderActionPerformed(evt);
            }
        });

        buttonGroup1.add(radioButtonNoBorder);
        radioButtonNoBorder.setText("None");
        radioButtonNoBorder.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                radioButtonNoBorderActionPerformed(evt);
            }
        });

        buttonGroup5.add(radioButtonBarrierRoof);
        radioButtonBarrierRoof.setText("Barrier");
        radioButtonBarrierRoof.setEnabled(false);
        radioButtonBarrierRoof.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                radioButtonBarrierRoofActionPerformed(evt);
            }
        });

        checkBoxRoof.setText("Roof:");
        checkBoxRoof.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxRoofActionPerformed(evt);
            }
        });

        buttonGroup3.add(radioButtonFixedBorder);
        radioButtonFixedBorder.setSelected(true);
        radioButtonFixedBorder.setText("Fixed:");
        radioButtonFixedBorder.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                radioButtonFixedBorderActionPerformed(evt);
            }
        });

        buttonGroup2.add(radioButtonBedrockWall);
        radioButtonBedrockWall.setSelected(true);
        radioButtonBedrockWall.setText("Bedrock");
        radioButtonBedrockWall.setEnabled(false);
        radioButtonBedrockWall.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                radioButtonBedrockWallActionPerformed(evt);
            }
        });

        buttonGroup1.add(radioButtonVoidBorder);
        radioButtonVoidBorder.setText("Void");
        radioButtonVoidBorder.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                radioButtonVoidBorderActionPerformed(evt);
            }
        });

        buttonGroup2.add(radioButtonBarrierWall);
        radioButtonBarrierWall.setText("Barrier");
        radioButtonBarrierWall.setEnabled(false);
        radioButtonBarrierWall.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                radioButtonBarrierWallActionPerformed(evt);
            }
        });

        buttonGroup1.add(radioButtonBarrierBorder);
        radioButtonBarrierBorder.setText("Barrier");
        radioButtonBarrierBorder.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                radioButtonBarrierBorderActionPerformed(evt);
            }
        });

        buttonGeneratorOptions.setText("...");
        buttonGeneratorOptions.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                buttonGeneratorOptionsActionPerformed(evt);
            }
        });

        spinnerMinecraftSeed.setModel(new javax.swing.SpinnerNumberModel(-9223372036854775808L, null, null, 1L));
        spinnerMinecraftSeed.setEditor(new javax.swing.JSpinner.NumberEditor(spinnerMinecraftSeed, "0"));

        comboBoxGenerator.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                comboBoxGeneratorActionPerformed(evt);
            }
        });

        comboBoxSubsurfaceBiome.setEnabled(false);

        checkBoxCavesEverywhere.setText("Caves everywhere");
        checkBoxCavesEverywhere.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxCavesEverywhereActionPerformed(evt);
            }
        });

        sliderCavesEverywhereLevel.setMajorTickSpacing(1);
        sliderCavesEverywhereLevel.setMaximum(15);
        sliderCavesEverywhereLevel.setMinimum(1);
        sliderCavesEverywhereLevel.setPaintTicks(true);
        sliderCavesEverywhereLevel.setSnapToTicks(true);
        sliderCavesEverywhereLevel.setValue(8);

        checkBoxCavernsEverywhere.setText("Caverns everywhere");
        checkBoxCavernsEverywhere.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxCavernsEverywhereActionPerformed(evt);
            }
        });

        sliderCavernsEverywhereLevel.setMajorTickSpacing(1);
        sliderCavernsEverywhereLevel.setMaximum(15);
        sliderCavernsEverywhereLevel.setMinimum(1);
        sliderCavernsEverywhereLevel.setPaintTicks(true);
        sliderCavernsEverywhereLevel.setSnapToTicks(true);
        sliderCavernsEverywhereLevel.setValue(8);

        checkBoxChasmsEverywhere.setText("Chasms everywhere");
        checkBoxChasmsEverywhere.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxChasmsEverywhereActionPerformed(evt);
            }
        });

        sliderChasmsEverywhereLevel.setMajorTickSpacing(1);
        sliderChasmsEverywhereLevel.setMaximum(15);
        sliderChasmsEverywhereLevel.setMinimum(1);
        sliderChasmsEverywhereLevel.setPaintTicks(true);
        sliderChasmsEverywhereLevel.setSnapToTicks(true);
        sliderChasmsEverywhereLevel.setValue(8);

        spinnerCavesMinLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 255, 1));

        spinnerCavesMaxLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 255, 1));

        spinnerCavernsMinLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 255, 1));

        spinnerCavernsMaxLevel.setModel(new javax.swing.SpinnerNumberModel(255, 0, 255, 1));

        spinnerChasmsMinLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 255, 1));

        spinnerChasmsMaxLevel.setModel(new javax.swing.SpinnerNumberModel(255, 0, 255, 1));

        checkBoxFloodCaverns.setText("Flood up to level:");
        checkBoxFloodCaverns.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxFloodCavernsActionPerformed(evt);
            }
        });

        spinnerCavernsFloodLevel.setModel(new javax.swing.SpinnerNumberModel(16, 1, 127, 1));

        checkBoxCavernsFloodWithLava.setText("Lava instead of water");

        checkBoxCavesBreakSurface.setText("Break the surface");
        checkBoxCavesBreakSurface.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxCavesBreakSurfaceActionPerformed(evt);
            }
        });

        checkBoxCavernsBreakSurface.setText("Break the surface");
        checkBoxCavernsBreakSurface.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxCavernsBreakSurfaceActionPerformed(evt);
            }
        });

        checkBoxChasmsBreakSurface.setText("Break the surface");
        checkBoxChasmsBreakSurface.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxChasmsBreakSurfaceActionPerformed(evt);
            }
        });

        checkBoxCavernsRemoveWater.setSelected(true);
        checkBoxCavernsRemoveWater.setText("Remove water and lava above openings");
        checkBoxCavernsRemoveWater.setEnabled(false);

        checkBoxDecorationBrownMushrooms.setText("Brown mushrooms");

        checkBoxDecorationGlowLichen.setText("Glow lichen");

        checkBoxDecorationLushCaves.setText("Patches of lush cave");

        checkBoxDecorationDripstoneCaves.setText("Patches of dripstone cave");

        checkBoxDecorateCaves.setText("Decorate");
        checkBoxDecorateCaves.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxDecorateCavesActionPerformed(evt);
            }
        });

        checkBoxDecorateCaverns.setText("Decorate");
        checkBoxDecorateCaverns.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxDecorateCavernsActionPerformed(evt);
            }
        });

        checkBoxDecorateChasms.setText("Decorate");
        checkBoxDecorateChasms.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxDecorateChasmsActionPerformed(evt);
            }
        });

        jCheckBox8.setText("Resources everywhere");
        jCheckBox8.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                jCheckBox8ActionPerformed(evt);
            }
        });

        jSlider4.setMajorTickSpacing(1);
        jSlider4.setMaximum(15);
        jSlider4.setMinimum(1);
        jSlider4.setPaintTicks(true);
        jSlider4.setSnapToTicks(true);
        jSlider4.setValue(8);

        spinnerIronMaxLevel.setModel(new javax.swing.SpinnerNumberModel(1, 0, 127, 1));

        spinnerWaterChance.setModel(new javax.swing.SpinnerNumberModel(0, 0, 1000, 1));

        spinnerWaterMinLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 127, 1));

        spinnerEmeraldMinLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 127, 1));

        spinnerCoalChance.setModel(new javax.swing.SpinnerNumberModel(0, 0, 1000, 1));

        spinnerCoalMaxLevel.setModel(new javax.swing.SpinnerNumberModel(1, 0, 127, 1));

        spinnerCoalMinLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 127, 1));

        spinnerEmeraldMaxLevel.setModel(new javax.swing.SpinnerNumberModel(1, 0, 127, 1));

        spinnerLapisChance.setModel(new javax.swing.SpinnerNumberModel(0, 0, 1000, 1));

        spinnerIronChance.setModel(new javax.swing.SpinnerNumberModel(0, 0, 1000, 1));

        spinnerGoldChance.setModel(new javax.swing.SpinnerNumberModel(0, 0, 1000, 1));

        spinnerLapisMinLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 127, 1));

        spinnerGoldMaxLevel.setModel(new javax.swing.SpinnerNumberModel(1, 0, 127, 1));

        spinnerDiamondMinLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 127, 1));

        spinnerWaterMaxLevel.setModel(new javax.swing.SpinnerNumberModel(1, 0, 127, 1));

        spinnerLapisMaxLevel.setModel(new javax.swing.SpinnerNumberModel(1, 0, 127, 1));

        spinnerDiamondMaxLevel.setModel(new javax.swing.SpinnerNumberModel(1, 0, 127, 1));

        spinnerLavaMinLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 127, 1));

        spinnerLavaMaxLevel.setModel(new javax.swing.SpinnerNumberModel(1, 0, 127, 1));

        spinnerIronMinLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 127, 1));

        spinnerGoldMinLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 127, 1));

        spinnerLavaChance.setModel(new javax.swing.SpinnerNumberModel(0, 0, 1000, 1));

        spinnerEmeraldChance.setModel(new javax.swing.SpinnerNumberModel(0, 0, 1000, 1));

        spinnerDiamondChance.setModel(new javax.swing.SpinnerNumberModel(0, 0, 1000, 1));

        spinnerCopperMinLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 127, 1));

        spinnerGravelChance.setModel(new javax.swing.SpinnerNumberModel(0, 0, 1000, 1));

        spinnerRedstoneMinLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 127, 1));

        spinnerCopperChance.setModel(new javax.swing.SpinnerNumberModel(0, 0, 1000, 1));

        spinnerDirtChance.setModel(new javax.swing.SpinnerNumberModel(0, 0, 1000, 1));

        spinnerRedstoneChance.setModel(new javax.swing.SpinnerNumberModel(0, 0, 1000, 1));

        spinnerGravelMaxLevel.setModel(new javax.swing.SpinnerNumberModel(1, 0, 127, 1));

        spinnerCopperMaxLevel.setModel(new javax.swing.SpinnerNumberModel(1, 0, 127, 1));

        spinnerGravelMinLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 127, 1));

        spinnerDirtMinLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 127, 1));

        spinnerDirtMaxLevel.setModel(new javax.swing.SpinnerNumberModel(1, 0, 127, 1));

        spinnerRedstoneMaxLevel.setModel(new javax.swing.SpinnerNumberModel(1, 0, 127, 1));

        spinnerQuartzChance.setModel(new javax.swing.SpinnerNumberModel(0, 0, 1000, 1));

        spinnerQuartzMaxLevel.setModel(new javax.swing.SpinnerNumberModel(1, 0, 127, 1));

        spinnerAncientDebrisMaxLevel.setModel(new javax.swing.SpinnerNumberModel(1, 0, 127, 1));

        spinnerAncientDebrisMinLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 127, 1));

        spinnerAncientDebrisChance.setModel(new javax.swing.SpinnerNumberModel(0, 0, 1000, 1));

        spinnerQuartzMinLevel.setModel(new javax.swing.SpinnerNumberModel(0, 0, 127, 1));

        jButton1.setText("Reset resources");
        jButton1.setToolTipText("Reset the resource settings to Minecraft-like defaults");
        jButton1.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                jButton1ActionPerformed(evt);
            }
        });

        checkBoxPopulate.setText("Allow Minecraft to populate the entire terrain");
        checkBoxPopulate.setToolTipText("<html>This will mark the entire terrain as unpopulated, causing Minecraft to generate trees,<br/>\nwater and lava pools, pockets of dirt, gravel, coal, ore, etc. (but not caverns) as the<br/>\nchunks are loaded. This will slow down the initial loading of each chunk, and you have<br/>\nno control over where trees, snow, etc. appear.</html>");
        checkBoxPopulate.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxPopulateActionPerformed(evt);
            }
        });

        checkBoxDeciduousEverywhere.setText("Deciduous forest everywhere");
        checkBoxDeciduousEverywhere.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxDeciduousEverywhereActionPerformed(evt);
            }
        });

        sliderDeciduousLevel.setMajorTickSpacing(1);
        sliderDeciduousLevel.setMaximum(15);
        sliderDeciduousLevel.setMinimum(1);
        sliderDeciduousLevel.setPaintTicks(true);
        sliderDeciduousLevel.setSnapToTicks(true);
        sliderDeciduousLevel.setValue(8);

        checkBoxFrostEverywhere.setText("Frost everywhere");

        checkBoxPineEverywhere.setText("Pine forest everywhere");
        checkBoxPineEverywhere.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxPineEverywhereActionPerformed(evt);
            }
        });

        sliderPineLevel.setMajorTickSpacing(1);
        sliderPineLevel.setMaximum(15);
        sliderPineLevel.setMinimum(1);
        sliderPineLevel.setPaintTicks(true);
        sliderPineLevel.setSnapToTicks(true);
        sliderPineLevel.setValue(8);

        checkBoxSmoothSnow.setText("Smooth snow");

        checkBoxJungleEverywhere.setText("Jungle everywhere");
        checkBoxJungleEverywhere.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxJungleEverywhereActionPerformed(evt);
            }
        });

        sliderJungleLevel.setMajorTickSpacing(1);
        sliderJungleLevel.setMaximum(15);
        sliderJungleLevel.setMinimum(1);
        sliderJungleLevel.setPaintTicks(true);
        sliderJungleLevel.setSnapToTicks(true);
        sliderJungleLevel.setValue(8);

        checkBoxSwamplandEverywhere.setText("Swampland everywhere");
        checkBoxSwamplandEverywhere.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxSwamplandEverywhereActionPerformed(evt);
            }
        });

        jSlider6.setMajorTickSpacing(1);
        jSlider6.setMaximum(15);
        jSlider6.setMinimum(1);
        jSlider6.setPaintTicks(true);
        jSlider6.setSnapToTicks(true);
        jSlider6.setValue(8);

        checkBoxSnowUnderTrees.setText("Frost under trees");

        checkBoxExportAnnotations.setText("Export the annotations (as coloured wool)");
        checkBoxExportAnnotations.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                checkBoxExportAnnotationsActionPerformed(evt);
            }
        });

        jLabel82.setText("<html>On this page you can configure the export order of your custom layers, as well as prevent certain layers from being exported.<br>\nHigher layers in the list are exported <em>before</em> lower layers. Layers cannot be moved between first or second pass.<br>\n<strong>Note:</strong> once you customise the order on this screen, new layers will be added to the end of the list.</html>");

        tableCustomLayers.setSelectionMode(javax.swing.ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        jScrollPane1.setViewportView(tableCustomLayers);

        buttonCustomLayerUp.setIcon(new javax.swing.ImageIcon(getClass().getResource("/org/pepsoft/worldpainter/icons/up.png")));
        buttonCustomLayerUp.setText("Up");
        buttonCustomLayerUp.setToolTipText("Move the selected layer(s) up");
        buttonCustomLayerUp.setHorizontalAlignment(javax.swing.SwingConstants.LEADING);
        buttonCustomLayerUp.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                buttonCustomLayerUpActionPerformed(evt);
            }
        });

        buttonCustomLayerDown.setIcon(new javax.swing.ImageIcon(getClass().getResource("/org/pepsoft/worldpainter/icons/down.png")));
        buttonCustomLayerDown.setText("Down");
        buttonCustomLayerDown.setToolTipText("Move the selected layer(s) down");
        buttonCustomLayerDown.setHorizontalAlignment(javax.swing.SwingConstants.LEADING);
        buttonCustomLayerDown.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                buttonCustomLayerDownActionPerformed(evt);
            }
        });

        buttonCustomLayerTop.setIcon(new javax.swing.ImageIcon(getClass().getResource("/org/pepsoft/worldpainter/icons/top.png")));
        buttonCustomLayerTop.setText("To Top");
        buttonCustomLayerTop.setToolTipText("Move the selected layer(s) to the start of their pass");
        buttonCustomLayerTop.setHorizontalAlignment(javax.swing.SwingConstants.LEADING);
        buttonCustomLayerTop.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                buttonCustomLayerTopActionPerformed(evt);
            }
        });

        buttonCustomLayerBottom.setIcon(new javax.swing.ImageIcon(getClass().getResource("/org/pepsoft/worldpainter/icons/bottom.png")));
        buttonCustomLayerBottom.setText("To Bottom");
        buttonCustomLayerBottom.setToolTipText("Move the selected layer(s) to the end of their pass");
        buttonCustomLayerBottom.setHorizontalAlignment(javax.swing.SwingConstants.LEADING);
        buttonCustomLayerBottom.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                buttonCustomLayerBottomActionPerformed(evt);
            }
        });

        buttonDisableLayers.setText("Disable");
        buttonDisableLayers.setToolTipText("Disable the selected layer(s)");
        buttonDisableLayers.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                buttonDisableLayersActionPerformed(evt);
            }
        });

        buttonEnableLayers.setText("Enable");
        buttonEnableLayers.setToolTipText("Enable the selected layer(s)");
        buttonEnableLayers.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                buttonEnableLayersActionPerformed(evt);
            }
        });

        buttonSelectPaint.setIcon(org.pepsoft.worldpainter.axiom.LineIcon.load("eyedropper"));
        buttonSelectPaint.setText("Select");
        buttonSelectPaint.setHorizontalAlignment(javax.swing.SwingConstants.LEADING);
        buttonSelectPaint.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                buttonSelectPaintActionPerformed(evt);
            }
        });

        buttonReset.setText("Reset Order");
        buttonReset.setToolTipText("Put the layers back in their original order");
        buttonReset.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                buttonResetActionPerformed(evt);
            }
        });

        javax.swing.GroupLayout jPanel7Layout = new javax.swing.GroupLayout(jPanel7);
        jPanel7.setLayout(jPanel7Layout);
        jPanel7Layout.setHorizontalGroup(
            jPanel7Layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
            .addGroup(jPanel7Layout.createSequentialGroup()
                .addContainerGap()
                .addGroup(jPanel7Layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
                    .addGroup(jPanel7Layout.createSequentialGroup()
                        .addComponent(jLabel82, javax.swing.GroupLayout.PREFERRED_SIZE, javax.swing.GroupLayout.DEFAULT_SIZE, javax.swing.GroupLayout.PREFERRED_SIZE)
                        .addGap(0, 0, Short.MAX_VALUE))
                    .addGroup(jPanel7Layout.createSequentialGroup()
                        .addComponent(jScrollPane1)
                        .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                        .addGroup(jPanel7Layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING, false)
                            .addComponent(buttonCustomLayerBottom, javax.swing.GroupLayout.DEFAULT_SIZE, javax.swing.GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE)
                            .addComponent(buttonCustomLayerDown, javax.swing.GroupLayout.DEFAULT_SIZE, javax.swing.GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE)
                            .addComponent(buttonCustomLayerUp, javax.swing.GroupLayout.DEFAULT_SIZE, javax.swing.GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE)
                            .addComponent(buttonDisableLayers, javax.swing.GroupLayout.DEFAULT_SIZE, javax.swing.GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE)
                            .addComponent(buttonEnableLayers, javax.swing.GroupLayout.DEFAULT_SIZE, javax.swing.GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE)
                            .addComponent(buttonCustomLayerTop, javax.swing.GroupLayout.DEFAULT_SIZE, javax.swing.GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE)
                            .addComponent(buttonSelectPaint, javax.swing.GroupLayout.DEFAULT_SIZE, javax.swing.GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE)
                            .addComponent(buttonReset, javax.swing.GroupLayout.DEFAULT_SIZE, javax.swing.GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE))))
                .addContainerGap())
        );
        jPanel7Layout.setVerticalGroup(
            jPanel7Layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
            .addGroup(jPanel7Layout.createSequentialGroup()
                .addContainerGap()
                .addComponent(jLabel82, javax.swing.GroupLayout.PREFERRED_SIZE, javax.swing.GroupLayout.DEFAULT_SIZE, javax.swing.GroupLayout.PREFERRED_SIZE)
                .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                .addGroup(jPanel7Layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
                    .addComponent(jScrollPane1, javax.swing.GroupLayout.DEFAULT_SIZE, 320, Short.MAX_VALUE)
                    .addGroup(jPanel7Layout.createSequentialGroup()
                        .addComponent(buttonSelectPaint)
                        .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                        .addComponent(buttonCustomLayerTop)
                        .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                        .addComponent(buttonCustomLayerUp)
                        .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                        .addComponent(buttonCustomLayerDown)
                        .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                        .addComponent(buttonCustomLayerBottom)
                        .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                        .addComponent(buttonDisableLayers)
                        .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                        .addComponent(buttonEnableLayers)
                        .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                        .addComponent(buttonReset)
                        .addGap(0, 0, Short.MAX_VALUE)))
                .addContainerGap())
        );
    }

    private void createLayout() {
        final boolean easyMode = (Configuration.getInstance() != null) && Configuration.getInstance().isEasyMode();

        comboBoxSurfaceLayerAnchor.setToolTipText("Where the layers of a custom material with layers start");
        comboBoxUndergroundLayerAnchor.setToolTipText("Where the layers of a custom material with layers start");
        formGeneral.section("Top layer")
                .row("Depth:", spinnerMinSurfaceDepth, "to", spinnerMaxSurfaceDepth, "blocks")
                .option(checkBoxCoverSteepTerrain)
                .row("Layers relative to:", comboBoxSurfaceLayerAnchor)
            .section("Underground")
                .row("Material:", comboBoxSubsurfaceMaterial)
                .row("Layers relative to:", comboBoxUndergroundLayerAnchor)
                .row("Biome:", comboBoxSubsurfaceBiome)
                .option(checkBoxBottomless)
                .row("Ceiling height:", spinnerCeilingHeight, "blocks");
        if (! easyMode) {
            panelBorderWallRoof.section("Border")
                .row("Kind:", radioButtonNoBorder, radioButtonVoidBorder, radioButtonWaterBorder, radioButtonLavaBorder, radioButtonBarrierBorder)
                .row("Water or lava level:", spinnerBorderLevel, SettingsForm.createNote("Minecraft default: 62"))
                .row("Size:", radioButtonFixedBorder, spinnerBorderSize, "blocks", radioButtonEndlessBorder)
                .row(checkBoxWall, radioButtonBedrockWall, radioButtonBarrierWall);
        }
        panelBorderWallRoof.row(checkBoxRoof, radioButtonBedrockRoof, radioButtonBarrierRoof)
            .section("Minecraft")
                .row("World type:", comboBoxGenerator, buttonGeneratorOptions);
        if (! easyMode) {
            panelBorderWallRoof.row("Seed:", spinnerMinecraftSeed);
        }
        spinnerBorderSize.setToolTipText("In steps of 128 blocks");

        final int gap = SettingsForm.scale(9);
        final JPanel panelTheme = new JPanel(new BorderLayout(0, gap));
        panelTheme.setBorder(BorderFactory.createEmptyBorder(gap, gap, gap, gap));
        panelTheme.add(SettingsForm.createNote("The terrain types and layers that the Mountain tool uses, and that come back when you right-click with a terrain type selected."), BorderLayout.NORTH);
        panelTheme.add(themeEditor, BorderLayout.CENTER);

        final JPanel panelCaves = SettingsForm.page(
            SettingsForm.columns(
                createCavesForm("Caves", checkBoxCavesEverywhere, sliderCavesEverywhereLevel, spinnerCavesMinLevel, spinnerCavesMaxLevel, checkBoxCavesBreakSurface, checkBoxDecorateCaves),
                createCavesForm("Caverns", checkBoxCavernsEverywhere, sliderCavernsEverywhereLevel, spinnerCavernsMinLevel, spinnerCavernsMaxLevel, checkBoxCavernsBreakSurface, checkBoxDecorateCaverns),
                createCavesForm("Chasms", checkBoxChasmsEverywhere, sliderChasmsEverywhereLevel, spinnerChasmsMinLevel, spinnerChasmsMaxLevel, checkBoxChasmsBreakSurface, checkBoxDecorateChasms)),
            SettingsForm.columns(
                new SettingsForm().section("Water and lava")
                    .row(checkBoxFloodCaverns, spinnerCavernsFloodLevel)
                    .wide(checkBoxCavernsFloodWithLava)
                    .wide(checkBoxCavernsRemoveWater),
                new SettingsForm().section("Decorations")
                    .wide(checkBoxDecorationBrownMushrooms)
                    .wide(checkBoxDecorationGlowLichen)
                    .wide(checkBoxDecorationLushCaves)
                    .wide(checkBoxDecorationDripstoneCaves),
                new JPanel()),
            SettingsForm.createNote("Everything except \"everywhere\" also applies to Caves, Caverns and Chasms that you paint yourself."));

        final SettingsForm overworldResources = new SettingsForm().section("Resources");
        addResource(overworldResources, "Gold:", spinnerGoldChance, spinnerGoldMinLevel, spinnerGoldMaxLevel);
        addResource(overworldResources, "Iron:", spinnerIronChance, spinnerIronMinLevel, spinnerIronMaxLevel);
        addResource(overworldResources, "Coal:", spinnerCoalChance, spinnerCoalMinLevel, spinnerCoalMaxLevel);
        addResource(overworldResources, "Lapis Lazuli:", spinnerLapisChance, spinnerLapisMinLevel, spinnerLapisMaxLevel);
        addResource(overworldResources, "Diamond:", spinnerDiamondChance, spinnerDiamondMinLevel, spinnerDiamondMaxLevel);
        addResource(overworldResources, "Emerald:", spinnerEmeraldChance, spinnerEmeraldMinLevel, spinnerEmeraldMaxLevel);
        addResource(overworldResources, "Redstone:", spinnerRedstoneChance, spinnerRedstoneMinLevel, spinnerRedstoneMaxLevel);
        addResource(overworldResources, "Copper:", spinnerCopperChance, spinnerCopperMinLevel, spinnerCopperMaxLevel);
        final SettingsForm otherResources = new SettingsForm().section("Dirt, gravel and pools");
        addResource(otherResources, "Dirt:", spinnerDirtChance, spinnerDirtMinLevel, spinnerDirtMaxLevel);
        addResource(otherResources, "Gravel:", spinnerGravelChance, spinnerGravelMinLevel, spinnerGravelMaxLevel);
        addResource(otherResources, "Water:", spinnerWaterChance, spinnerWaterMinLevel, spinnerWaterMaxLevel);
        addResource(otherResources, "Lava:", spinnerLavaChance, spinnerLavaMinLevel, spinnerLavaMaxLevel);
        otherResources.section("Nether");
        addResource(otherResources, "Nether Quartz:", spinnerQuartzChance, spinnerQuartzMinLevel, spinnerQuartzMaxLevel);
        addResource(otherResources, "Ancient Debris:", spinnerAncientDebrisChance, spinnerAncientDebrisMinLevel, spinnerAncientDebrisMaxLevel);
        final JPanel panelResources = SettingsForm.page(
            new SettingsForm().row(jCheckBox8, jSlider4, jButton1),
            SettingsForm.columns(overworldResources, otherResources),
            SettingsForm.createNote("The amounts at an intensity of 50%. They also apply to Resources that you paint yourself."));

        final SettingsForm others = new SettingsForm()
            .section("Frost")
                .wide(checkBoxFrostEverywhere)
                .wide(checkBoxSmoothSnow)
                .wide(checkBoxSnowUnderTrees)
                .wide(SettingsForm.createNote("The last two also apply to Frost that you paint yourself"))
            .section("Export");
        if (! easyMode) {
            others.wide(checkBoxPopulate);
        }
        others.wide(checkBoxExportAnnotations);
        final JPanel panelOtherLayers = SettingsForm.page(SettingsForm.columns(
            new SettingsForm()
                .section("Forests")
                    .wide(checkBoxDeciduousEverywhere)
                    .wide(sliderDeciduousLevel)
                    .wide(checkBoxPineEverywhere)
                    .wide(sliderPineLevel)
                    .wide(checkBoxJungleEverywhere)
                    .wide(sliderJungleLevel)
                    .wide(checkBoxSwamplandEverywhere)
                    .wide(jSlider6),
            others));

        // Keep this in the order of the TAB_ constants
        jTabbedPane1.addTab("General", SettingsForm.page(SettingsForm.columns(formGeneral, panelBorderWallRoof)));
        jTabbedPane1.addTab("Theme", panelTheme);
        jTabbedPane1.addTab("Caves, Caverns and Chasms", panelCaves);
        jTabbedPane1.addTab("Resources", panelResources);
        jTabbedPane1.addTab("Other Layers", panelOtherLayers);
        jTabbedPane1.addTab("Custom Layers", jPanel7);
        setLayout(new BorderLayout());
        add(jTabbedPane1, BorderLayout.CENTER);
    }

    private static SettingsForm createCavesForm(String title, JCheckBox everywhere, JSlider intensity, JSpinner minLevel, JSpinner maxLevel, JCheckBox breakSurface, JCheckBox decorate) {
        return new SettingsForm().section(title)
            .wide(everywhere)
            .wide(intensity)
            .row("Levels:", minLevel, "to", maxLevel)
            .wide(breakSurface)
            .wide(decorate);
    }

    private static void addResource(SettingsForm form, String name, JSpinner chance, JSpinner minLevel, JSpinner maxLevel) {
        form.row(name, chance, "‰, levels", minLevel, "to", maxLevel);
    }

    private void radioButtonWaterBorderActionPerformed(java.awt.event.ActionEvent evt) {
        borderChanged();
        setControlStates();
        if ((Integer) spinnerBorderLevel.getValue() == (dimension.getMaxHeight() - 1)) {
            spinnerBorderLevel.setValue(dimension.getBorderLevel());
        }
    }

    private void radioButtonNoBorderActionPerformed(java.awt.event.ActionEvent evt) {
        borderChanged();
        setControlStates();
    }

    private void checkBoxPopulateActionPerformed(java.awt.event.ActionEvent evt) {
        if (checkBoxPopulate.isSelected() && jCheckBox8.isSelected() && (! endlessBorder)) {
            jCheckBox8.setSelected(false);
            setControlStates();
            showInfo(this, "\"Resources everywhere\" disabled on the Resources tab,\nto avoid duplicate resources. You may enable it again manually.", "Resources Everywhere Disabled");
        }
    }

    private void radioButtonVoidBorderActionPerformed(java.awt.event.ActionEvent evt) {
        borderChanged();
        setControlStates();
    }

    private void radioButtonLavaBorderActionPerformed(java.awt.event.ActionEvent evt) {
        borderChanged();
        setControlStates();
        if ((Integer) spinnerBorderLevel.getValue() == (dimension.getMaxHeight() - 1)) {
            spinnerBorderLevel.setValue(dimension.getBorderLevel());
        }
    }

    private void comboBoxSubsurfaceMaterialActionPerformed(java.awt.event.ActionEvent evt) {
        Terrain terrain = (Terrain) comboBoxSubsurfaceMaterial.getSelectedItem();
        if ((terrain != null) && terrain.isCustom()) {
            MixedMaterial material = Terrain.getCustomMaterial(terrain.getCustomTerrainIndex());
            if (material.getMode() == MixedMaterial.Mode.LAYERED) {
                comboBoxUndergroundLayerAnchor.setSelectedIndex(subsurfaceLayerAnchor.ordinal());
            } else {
                comboBoxUndergroundLayerAnchor.setSelectedItem(null);
            }
        } else {
            comboBoxUndergroundLayerAnchor.setSelectedItem(null);
        }
        setControlStates();
    }

    private void checkBoxDeciduousEverywhereActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void checkBoxPineEverywhereActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void spinnerBorderSizeStateChanged(javax.swing.event.ChangeEvent evt) {
        int value = (Integer) spinnerBorderSize.getValue();
        value = Math.round(value / 128f) * 128;
        if (value < 128) {
            value = 128;
        }
        spinnerBorderSize.setValue(value);
    }

    private void jCheckBox8ActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void spinnerMinSurfaceDepthStateChanged(javax.swing.event.ChangeEvent evt) {
        int topLevelMinDepth = (Integer) spinnerMinSurfaceDepth.getValue();
        int topLevelMaxDepth = (Integer) spinnerMaxSurfaceDepth.getValue();
        if (topLevelMinDepth > topLevelMaxDepth) {
            spinnerMaxSurfaceDepth.setValue(topLevelMinDepth);
        }
    }

    private void spinnerMaxSurfaceDepthStateChanged(javax.swing.event.ChangeEvent evt) {
        int topLevelMinDepth = (Integer) spinnerMinSurfaceDepth.getValue();
        int topLevelMaxDepth = (Integer) spinnerMaxSurfaceDepth.getValue();
        if (topLevelMaxDepth < topLevelMinDepth) {
            spinnerMinSurfaceDepth.setValue(topLevelMaxDepth);
        }
    }

    private void checkBoxJungleEverywhereActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void checkBoxSwamplandEverywhereActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void checkBoxExportAnnotationsActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void buttonCustomLayerUpActionPerformed(java.awt.event.ActionEvent evt) {
        moveSelectedRowsUp(1);
    }

    private void moveSelectedRowsUp(int noOfRows) {
        programmaticChange = true;
        try {
            for (int i = 0; i < noOfRows; i++) {
                int[] rowIndices = tableCustomLayers.getSelectedRows();
                tableCustomLayers.clearSelection();
                for (int rowIndex: rowIndices) {
                    customLayersTableModel.swap(rowIndex - 1, rowIndex);
                    tableCustomLayers.getSelectionModel().addSelectionInterval(rowIndex - 1, rowIndex - 1);
                }
            }
        } finally {
            programmaticChange = false;
        }
        tableCustomLayers.scrollRectToVisible(tableCustomLayers.getCellRect(tableCustomLayers.getSelectedRows()[0], 0, true));
        orderPristine = false;
        setControlStates();
    }

    private void buttonCustomLayerDownActionPerformed(java.awt.event.ActionEvent evt) {
        moveSelectedRowsDown(1);
    }

    private void moveSelectedRowsDown(int noOfRows) {
        programmaticChange = true;
        try {
            for (int i = 0; i < noOfRows; i++) {
                int[] rowIndices = tableCustomLayers.getSelectedRows();
                tableCustomLayers.clearSelection();
                for (int j = rowIndices.length - 1; j >= 0; j--) {
                    customLayersTableModel.swap(rowIndices[j] + 1, rowIndices[j]);
                    tableCustomLayers.getSelectionModel().addSelectionInterval(rowIndices[j] + 1, rowIndices[j] + 1);
                }
            }
        } finally {
            programmaticChange = false;
        }
        tableCustomLayers.scrollRectToVisible(tableCustomLayers.getCellRect(tableCustomLayers.getSelectedRows()[tableCustomLayers.getSelectedRowCount() - 1], 0, true));
        orderPristine = false;
        setControlStates();
    }

    private void radioButtonFixedBorderActionPerformed(java.awt.event.ActionEvent evt) {
        borderChanged();
        setControlStates();
    }

    private void radioButtonEndlessBorderActionPerformed(java.awt.event.ActionEvent evt) {
        borderChanged();
        setControlStates();
    }

    private void comboBoxUndergroundLayerAnchorActionPerformed(java.awt.event.ActionEvent evt) {
        int selectedIndex = comboBoxUndergroundLayerAnchor.getSelectedIndex();
        if (selectedIndex >= 0) {
            subsurfaceLayerAnchor = LayerAnchor.values()[selectedIndex];
        }
    }

    private void checkBoxCavernsEverywhereActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void checkBoxCavernsBreakSurfaceActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void checkBoxChasmsBreakSurfaceActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void checkBoxFloodCavernsActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void checkBoxChasmsEverywhereActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void checkBoxCavesEverywhereActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void checkBoxCavesBreakSurfaceActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void buttonGeneratorOptionsActionPerformed(java.awt.event.ActionEvent evt) {
        if (comboBoxGenerator.getSelectedItem() == CUSTOM) {
            String editedGeneratorOptions = JOptionPane.showInputDialog(this, "Edit the custom world generator name:", generatorName);
            if (editedGeneratorOptions != null) {
                generatorName = editedGeneratorOptions;
            }
        } else {
            if (generatorName != null) {
                String editedGeneratorOptions = JOptionPane.showInputDialog(this, "Edit the Superflat mode preset:", generatorName);
                if (editedGeneratorOptions != null) {
                    generatorName = editedGeneratorOptions;
                }
            } else {
                SuperflatPreset mySuperflatPreset = (superflatPreset != null)
                        ? superflatPreset
                        : SuperflatPreset.defaultPreset(platform);
                EditSuperflatPresetDialog dialog = new EditSuperflatPresetDialog(SwingUtilities.windowForComponent(this), platform, mySuperflatPreset);
                dialog.setVisible(true);
                if (! dialog.isCancelled()) {
                    superflatPreset = mySuperflatPreset;
                }
            }
        }
    }

    private void comboBoxGeneratorActionPerformed(java.awt.event.ActionEvent evt) {
        updateGeneratorButtonTooltip();
        setControlStates();
    }

    private void buttonCustomLayerTopActionPerformed(java.awt.event.ActionEvent evt) {
        int[] selectedRows = tableCustomLayers.getSelectedRows();
        int topSelectedRow = selectedRows[0];
        int headerRow = -1;
        for (int row = topSelectedRow - 1; row >= 0; row--) {
            if (customLayersTableModel.isHeaderRow(row)) {
                headerRow = row;
                break;
            }
        }
        if (headerRow == -1) {
            throw new IllegalStateException("No header row found above selected rows");
        }
        moveSelectedRowsUp(topSelectedRow - headerRow - 1);
    }

    private void buttonCustomLayerBottomActionPerformed(java.awt.event.ActionEvent evt) {
        final int[] selectedRows = tableCustomLayers.getSelectedRows();
        final int bottomSelectedRow = selectedRows[selectedRows.length - 1];
        final int rowCount = tableCustomLayers.getRowCount();
        int headerRow = -1;
        for (int row = bottomSelectedRow + 1; row < rowCount; row++) {
            if (customLayersTableModel.isHeaderRow(row)) {
                headerRow = row;
                break;
            }
        }
        if (headerRow == -1) {
            // "Virtual" header at the end of the table
            headerRow = rowCount;
        }
        moveSelectedRowsDown(headerRow - bottomSelectedRow - 1);
    }

    private void checkBoxRoofActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void checkBoxWallActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void radioButtonBedrockRoofActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void radioButtonBarrierRoofActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void radioButtonBarrierBorderActionPerformed(java.awt.event.ActionEvent evt) {
        borderChanged();
        setControlStates();
    }

    private void radioButtonBedrockWallActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void radioButtonBarrierWallActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void checkBoxDecorateCavesActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void checkBoxDecorateCavernsActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void checkBoxDecorateChasmsActionPerformed(java.awt.event.ActionEvent evt) {
        setControlStates();
    }

    private void buttonDisableLayersActionPerformed(java.awt.event.ActionEvent evt) {
        disableSelectedLayers();
    }

    private void buttonEnableLayersActionPerformed(java.awt.event.ActionEvent evt) {
        enableSelectedLayers();
    }

    private void buttonSelectPaintActionPerformed(java.awt.event.ActionEvent evt) {
        selectPaintOnMap();
    }

    private void buttonResetActionPerformed(java.awt.event.ActionEvent evt) {
        resetOrder();
    }

    private void jButton1ActionPerformed(java.awt.event.ActionEvent evt) {
        resetResources();
    }

    private final SettingsForm formGeneral = new SettingsForm(), panelBorderWallRoof = new SettingsForm();
    private javax.swing.JButton buttonCustomLayerBottom;
    private javax.swing.JButton buttonCustomLayerDown;
    private javax.swing.JButton buttonCustomLayerTop;
    private javax.swing.JButton buttonCustomLayerUp;
    private javax.swing.JButton buttonDisableLayers;
    private javax.swing.JButton buttonEnableLayers;
    private javax.swing.JButton buttonGeneratorOptions;
    private javax.swing.ButtonGroup buttonGroup1;
    private javax.swing.ButtonGroup buttonGroup2;
    private javax.swing.ButtonGroup buttonGroup3;
    private javax.swing.ButtonGroup buttonGroup5;
    private javax.swing.JButton buttonReset;
    private javax.swing.JButton buttonSelectPaint;
    private javax.swing.JCheckBox checkBoxBottomless;
    private javax.swing.JCheckBox checkBoxCavernsBreakSurface;
    private javax.swing.JCheckBox checkBoxCavernsEverywhere;
    private javax.swing.JCheckBox checkBoxCavernsFloodWithLava;
    private javax.swing.JCheckBox checkBoxCavernsRemoveWater;
    private javax.swing.JCheckBox checkBoxCavesBreakSurface;
    private javax.swing.JCheckBox checkBoxCavesEverywhere;
    private javax.swing.JCheckBox checkBoxChasmsBreakSurface;
    private javax.swing.JCheckBox checkBoxChasmsEverywhere;
    private javax.swing.JCheckBox checkBoxCoverSteepTerrain;
    private javax.swing.JCheckBox checkBoxDeciduousEverywhere;
    private javax.swing.JCheckBox checkBoxDecorateCaverns;
    private javax.swing.JCheckBox checkBoxDecorateCaves;
    private javax.swing.JCheckBox checkBoxDecorateChasms;
    private javax.swing.JCheckBox checkBoxDecorationBrownMushrooms;
    private javax.swing.JCheckBox checkBoxDecorationDripstoneCaves;
    private javax.swing.JCheckBox checkBoxDecorationGlowLichen;
    private javax.swing.JCheckBox checkBoxDecorationLushCaves;
    private javax.swing.JCheckBox checkBoxExportAnnotations;
    private javax.swing.JCheckBox checkBoxFloodCaverns;
    private javax.swing.JCheckBox checkBoxFrostEverywhere;
    private javax.swing.JCheckBox checkBoxJungleEverywhere;
    private javax.swing.JCheckBox checkBoxPineEverywhere;
    private javax.swing.JCheckBox checkBoxPopulate;
    private javax.swing.JCheckBox checkBoxRoof;
    private javax.swing.JCheckBox checkBoxSmoothSnow;
    private javax.swing.JCheckBox checkBoxSnowUnderTrees;
    private javax.swing.JCheckBox checkBoxSwamplandEverywhere;
    private javax.swing.JCheckBox checkBoxWall;
    private javax.swing.JComboBox<Generator> comboBoxGenerator;
    private javax.swing.JComboBox<Integer> comboBoxSubsurfaceBiome;
    private javax.swing.JComboBox<Terrain> comboBoxSubsurfaceMaterial;
    private javax.swing.JComboBox<String> comboBoxSurfaceLayerAnchor;
    private javax.swing.JComboBox<String> comboBoxUndergroundLayerAnchor;
    private javax.swing.JButton jButton1;
    private javax.swing.JCheckBox jCheckBox8;
    private javax.swing.JLabel jLabel82;
    private javax.swing.JPanel jPanel7;
    private javax.swing.JScrollPane jScrollPane1;
    private javax.swing.JSlider jSlider4;
    private javax.swing.JSlider jSlider6;
    private javax.swing.JTabbedPane jTabbedPane1;
    private javax.swing.JRadioButton radioButtonBarrierBorder;
    private javax.swing.JRadioButton radioButtonBarrierRoof;
    private javax.swing.JRadioButton radioButtonBarrierWall;
    private javax.swing.JRadioButton radioButtonBedrockRoof;
    private javax.swing.JRadioButton radioButtonBedrockWall;
    private javax.swing.JRadioButton radioButtonEndlessBorder;
    private javax.swing.JRadioButton radioButtonFixedBorder;
    private javax.swing.JRadioButton radioButtonLavaBorder;
    private javax.swing.JRadioButton radioButtonNoBorder;
    private javax.swing.JRadioButton radioButtonVoidBorder;
    private javax.swing.JRadioButton radioButtonWaterBorder;
    private javax.swing.JSlider sliderCavernsEverywhereLevel;
    private javax.swing.JSlider sliderCavesEverywhereLevel;
    private javax.swing.JSlider sliderChasmsEverywhereLevel;
    private javax.swing.JSlider sliderDeciduousLevel;
    private javax.swing.JSlider sliderJungleLevel;
    private javax.swing.JSlider sliderPineLevel;
    private javax.swing.JSpinner spinnerAncientDebrisChance;
    private javax.swing.JSpinner spinnerAncientDebrisMaxLevel;
    private javax.swing.JSpinner spinnerAncientDebrisMinLevel;
    private javax.swing.JSpinner spinnerBorderLevel;
    private javax.swing.JSpinner spinnerBorderSize;
    private javax.swing.JSpinner spinnerCavernsFloodLevel;
    private javax.swing.JSpinner spinnerCavernsMaxLevel;
    private javax.swing.JSpinner spinnerCavernsMinLevel;
    private javax.swing.JSpinner spinnerCavesMaxLevel;
    private javax.swing.JSpinner spinnerCavesMinLevel;
    private javax.swing.JSpinner spinnerCeilingHeight;
    private javax.swing.JSpinner spinnerChasmsMaxLevel;
    private javax.swing.JSpinner spinnerChasmsMinLevel;
    private javax.swing.JSpinner spinnerCoalChance;
    private javax.swing.JSpinner spinnerCoalMaxLevel;
    private javax.swing.JSpinner spinnerCoalMinLevel;
    private javax.swing.JSpinner spinnerCopperChance;
    private javax.swing.JSpinner spinnerCopperMaxLevel;
    private javax.swing.JSpinner spinnerCopperMinLevel;
    private javax.swing.JSpinner spinnerDiamondChance;
    private javax.swing.JSpinner spinnerDiamondMaxLevel;
    private javax.swing.JSpinner spinnerDiamondMinLevel;
    private javax.swing.JSpinner spinnerDirtChance;
    private javax.swing.JSpinner spinnerDirtMaxLevel;
    private javax.swing.JSpinner spinnerDirtMinLevel;
    private javax.swing.JSpinner spinnerEmeraldChance;
    private javax.swing.JSpinner spinnerEmeraldMaxLevel;
    private javax.swing.JSpinner spinnerEmeraldMinLevel;
    private javax.swing.JSpinner spinnerGoldChance;
    private javax.swing.JSpinner spinnerGoldMaxLevel;
    private javax.swing.JSpinner spinnerGoldMinLevel;
    private javax.swing.JSpinner spinnerGravelChance;
    private javax.swing.JSpinner spinnerGravelMaxLevel;
    private javax.swing.JSpinner spinnerGravelMinLevel;
    private javax.swing.JSpinner spinnerIronChance;
    private javax.swing.JSpinner spinnerIronMaxLevel;
    private javax.swing.JSpinner spinnerIronMinLevel;
    private javax.swing.JSpinner spinnerLapisChance;
    private javax.swing.JSpinner spinnerLapisMaxLevel;
    private javax.swing.JSpinner spinnerLapisMinLevel;
    private javax.swing.JSpinner spinnerLavaChance;
    private javax.swing.JSpinner spinnerLavaMaxLevel;
    private javax.swing.JSpinner spinnerLavaMinLevel;
    private javax.swing.JSpinner spinnerMaxSurfaceDepth;
    private javax.swing.JSpinner spinnerMinSurfaceDepth;
    private javax.swing.JSpinner spinnerMinecraftSeed;
    private javax.swing.JSpinner spinnerQuartzChance;
    private javax.swing.JSpinner spinnerQuartzMaxLevel;
    private javax.swing.JSpinner spinnerQuartzMinLevel;
    private javax.swing.JSpinner spinnerRedstoneChance;
    private javax.swing.JSpinner spinnerRedstoneMaxLevel;
    private javax.swing.JSpinner spinnerRedstoneMinLevel;
    private javax.swing.JSpinner spinnerWaterChance;
    private javax.swing.JSpinner spinnerWaterMaxLevel;
    private javax.swing.JSpinner spinnerWaterMinLevel;
    private javax.swing.JTable tableCustomLayers;
    private org.pepsoft.worldpainter.themes.impl.simple.SimpleThemeEditor themeEditor;

    private Dimension dimension;
    private Platform platform;
    private PlatformProvider platformProvider;
    private CustomLayersTableModel customLayersTableModel;
    private Mode mode;
    private Dimension.LayerAnchor subsurfaceLayerAnchor;
    private String generatorName;
    private SuperflatPreset superflatPreset;
    private boolean endlessBorder, programmaticChange, orderPristine = true;
    private Tag customGeneratorSettings;
    private Generator savedGeneratorType;
    private Eyedropper.SelectionListener selectionListener;
    private CustomBiomeManager customBiomeManager;

    private static final int TAB_GENERAL       = 0;
    private static final int TAB_THEME         = 1;
    private static final int TAB_CAVES         = 2;
    private static final int TAB_RESOURCES     = 3;
    private static final int TAB_OTHER_LAYERS  = 4;
    private static final int TAB_CUSTOM_LAYERS = 5;

    private static final Logger logger = LoggerFactory.getLogger(DimensionPropertiesEditor.class);
    private static final long serialVersionUID = 1L;

    public enum Mode {EXPORT, DEFAULT_SETTINGS, EDITOR}
}