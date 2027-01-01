package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.NoisePattern;
import org.pepsoft.worldpainter.Terrain;
import org.pepsoft.worldpainter.WorldPainter;
import org.pepsoft.worldpainter.layers.ReadOnly;

import javax.swing.*;
import java.awt.*;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

import static org.pepsoft.worldpainter.Constants.*;

/**
 * Bends the ground, by moving every part of it a little in a direction that changes gradually from place to place. Based
 * on how the ground was when the mouse button was pressed, so that it does not get worse the longer that is held down.
 */
public class Distort extends AbstractBrushOperation {
    public Distort(WorldPainter view) {
        super("Distort", "Bend slopes and flat ground into natural looking shapes", view, 100, "operation.distort");
    }

    @Override
    public JPanel getOptionsPanel() {
        return optionsPanel;
    }

    @Override
    protected void deactivate() {
        originalTiles.clear();
        super.deactivate();
    }

    @Override
    public boolean isSymmetrySupported() {
        return true;
    }

    @Override
    protected boolean changesHeight() {
        return true;
    }

    @Override
    protected void tick(int centreX, int centreY, boolean inverse, boolean first, float dynamicLevel) {
        final Dimension dimension = getDimension();
        if ((dimension == null) || inverse) {
            return;
        }
        if (first) {
            originalTiles.clear();
            changed = locked = false;
            final int scale = (Integer) scaleSpinner.getValue();
            final long seed = getSeed();
            for (int i = 0; i < patterns.length; i++) {
                patterns[i] = NoisePattern.parse("type=SIMPLEX;3d=false;octaves=2;scaleX=" + scale + ";scaleZ=" + scale + ";seed=" + (seed + i * 0x9E3779B9L));
            }
        }
        final double distance = ((Number) distanceSpinner.getValue()).doubleValue() / AVERAGE_NOISE;
        final double heightDistance = ((Number) (separateCheckBox.isSelected() ? heightSpinner : distanceSpinner).getValue()).doubleValue() / AVERAGE_HEIGHT_NOISE;
        final boolean smoothEdges = smoothCheckBox.isSelected(), moveTerrain = terrainCheckBox.isSelected(), applyTheme = options.isApplyTheme();
        final float lowest = dimension.getMinHeight(), highest = dimension.getMaxHeight() - 1;
        final int radius = getEffectiveRadius();
        final Symmetry symmetry = Symmetry.getInstance();
        dimension.setEventsInhibited(true);
        try {
            for (int y = centreY - radius; y <= centreY + radius; y++) {
                for (int x = centreX - radius; x <= centreX + radius; x++) {
                    float strength = dynamicLevel * getFullStrength(centreX, centreY, x, y);
                    if (strength <= 0.0f) {
                        continue;
                    }
                    // Only the edge of the brush should be soft
                    strength = smoothEdges ? Math.min(strength * 3, 1.0f) : 1.0f;
                    final OriginalTile tile = getOriginalTile(dimension, x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS);
                    final int index = getIndex(x, y), level = Math.round(strength * 100);
                    if ((tile.heights == null) || (level <= tile.levels[index])) {
                        // Already done, or it was closer to the centre of the brush before
                        continue;
                    }
                    if (dimension.getBitLayerValueAt(ReadOnly.INSTANCE, x, y)) {
                        locked = true;
                        continue;
                    }
                    tile.levels[index] = (byte) level;
                    // The same on every side if the user wants symmetry
                    final Symmetry.Turn turn = symmetry.getTurnToSource(x, y), turnBack = turn.invert();
                    final int noiseX = turn.getX(x, y), noiseY = turn.getY(x, y);
                    final double moveX = patterns[0].getValue(noiseX, noiseY, 0) * distance * strength, moveY = patterns[1].getValue(noiseX, noiseY, 0) * distance * strength;
                    final double sourceX = x + turnBack.xx * moveX + turnBack.xy * moveY, sourceY = y + turnBack.yx * moveX + turnBack.yy * moveY;
                    final float originalHeight = tile.heights[index];
                    final double height = getHeight(dimension, sourceX, sourceY, originalHeight) + patterns[2].getValue(noiseX, noiseY, 0) * heightDistance * strength;
                    final float newHeight = Math.max(lowest, Math.min((float) height, highest));
                    if (newHeight != dimension.getHeightAt(x, y)) {
                        dimension.setHeightAt(x, y, newHeight);
                        changed = true;
                    }
                    if (moveTerrain && (! applyTheme)) {
                        final int terrainX = (int) Math.round(sourceX), terrainY = (int) Math.round(sourceY);
                        final OriginalTile terrainTile = getOriginalTile(dimension, terrainX >> TILE_SIZE_BITS, terrainY >> TILE_SIZE_BITS);
                        if (terrainTile.heights != null) {
                            final Terrain terrain = TERRAINS[terrainTile.terrain[getIndex(terrainX, terrainY)]];
                            if (terrain != dimension.getTerrainAt(x, y)) {
                                dimension.setTerrainAt(x, y, terrain);
                                changed = true;
                            }
                        }
                    }
                    if (applyTheme) {
                        dimension.applyTheme(x, y);
                    }
                }
            }
        } finally {
            dimension.setEventsInhibited(false);
        }
        // Say so if chunks are skipped, because otherwise it looks as if the tool does not work
        statusText.setText((! locked) ? "" : (changed ? "Locked chunks are skipped." : "Everything here is locked. Remove the Read Only layer to change it."));
    }

    /** Get the original height at a location between four columns. */
    private double getHeight(Dimension dimension, double x, double y, float defaultHeight) {
        final int column = (int) Math.floor(x), row = (int) Math.floor(y);
        final double dx = x - column, dy = y - row;
        final double north = getHeight(dimension, column, row, defaultHeight) * (1 - dx) + getHeight(dimension, column + 1, row, defaultHeight) * dx;
        final double south = getHeight(dimension, column, row + 1, defaultHeight) * (1 - dx) + getHeight(dimension, column + 1, row + 1, defaultHeight) * dx;
        return north * (1 - dy) + south * dy;
    }

    private float getHeight(Dimension dimension, int x, int y, float defaultHeight) {
        final OriginalTile tile = getOriginalTile(dimension, x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS);
        return (tile.heights != null) ? tile.heights[getIndex(x, y)] : defaultHeight;
    }

    /** Get a tile as it was when the mouse button was pressed. */
    private OriginalTile getOriginalTile(Dimension dimension, int tileX, int tileY) {
        return originalTiles.computeIfAbsent(new Point(tileX, tileY), coords -> new OriginalTile(dimension, tileX, tileY));
    }

    private static int getIndex(int x, int y) {
        return (x & TILE_SIZE_MASK) | ((y & TILE_SIZE_MASK) << TILE_SIZE_BITS);
    }

    /** Get the seed. Like in Minecraft it can be any text. */
    private long getSeed() {
        final String text = seedField.getText().trim();
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return text.hashCode();
        }
    }

    private final JSpinner scaleSpinner = new JSpinner(new SpinnerNumberModel(100, 2, 1000, 1));
    private final JSpinner distanceSpinner = new JSpinner(new SpinnerNumberModel(2.0, 0.0, 64.0, 0.5)), heightSpinner = new JSpinner(new SpinnerNumberModel(2.0, 0.0, 64.0, 0.5));
    private final JCheckBox separateCheckBox = new JCheckBox("Separate height"), smoothCheckBox = new JCheckBox("Smooth edges", true), terrainCheckBox = new JCheckBox("Move the terrain types too", true);
    private final JTextField seedField = new JTextField("1", 6);
    private final StatusText statusText = new StatusText(2);
    private final TerrainShapingOptions<Distort> options = new TerrainShapingOptions<>();
    private final TerrainShapingOptionsPanel optionsPanel = new TerrainShapingOptionsPanel("Distort", "<ul><li>Click or drag to bend the ground<li>Go over it again for more</ul>", options) {
        @Override
        protected void addAdditionalComponents(GridBagConstraints constraints) {
            scaleSpinner.setToolTipText("The size of the bends, in blocks. Smaller is rougher");
            distanceSpinner.setToolTipText("How far the ground is moved on average, in blocks");
            heightSpinner.setToolTipText("How far the ground is moved up or down on average, in blocks");
            separateCheckBox.setToolTipText("Move the ground up and down by a different distance than sideways");
            smoothCheckBox.setToolTipText("Move the ground less at the edge of the brush, so that it fits the ground around it");
            seedField.setToolTipText("Change this for different bends");
            heightSpinner.setEnabled(false);
            separateCheckBox.addActionListener(event -> heightSpinner.setEnabled(separateCheckBox.isSelected()));
            final JButton randomButton = new JButton("Random");
            randomButton.addActionListener(event -> seedField.setText(Integer.toString(random.nextInt(1_000_000))));
            final JPanel seedPanel = new JPanel(new BorderLayout(4, 0));
            seedPanel.setOpaque(false);
            seedPanel.add(new JLabel("Seed:"), BorderLayout.LINE_START);
            seedPanel.add(seedField, BorderLayout.CENTER);
            seedPanel.add(randomButton, BorderLayout.LINE_END);
            add(PointsOperation.createSetting("Scale:", scaleSpinner), constraints);
            add(PointsOperation.createSetting("Distance:", distanceSpinner), constraints);
            add(separateCheckBox, constraints);
            add(PointsOperation.createSetting("Height distance:", heightSpinner), constraints);
            add(smoothCheckBox, constraints);
            add(terrainCheckBox, constraints);
            add(seedPanel, constraints);
            super.addAdditionalComponents(constraints);
            add(statusText, constraints);
        }
    };
    private final Random random = new Random();
    /** The noise for the distances from west to east, from north to south and in height. */
    private final NoisePattern[] patterns = new NoisePattern[3];
    /** The tiles used since the mouse button was pressed. The ones not used for longest are forgotten first. */
    private final Map<Point, OriginalTile> originalTiles = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Point, OriginalTile> eldest) {
            return size() > MAX_TILES;
        }
    };
    /** Whether anything was changed, or skipped because it is locked, since the mouse button was pressed. */
    private boolean changed, locked;

    private static final Terrain[] TERRAINS = Terrain.values();
    /** The average distance of the noise in two directions together, and in one direction. */
    private static final double AVERAGE_NOISE = 0.6, AVERAGE_HEIGHT_NOISE = 0.39;
    private static final int MAX_TILES = 400;

    private static final class OriginalTile {
        OriginalTile(Dimension dimension, int tileX, int tileY) {
            if (dimension.isTilePresent(tileX, tileY)) {
                heights = new float[TILE_SIZE * TILE_SIZE];
                terrain = new short[TILE_SIZE * TILE_SIZE];
                levels = new byte[TILE_SIZE * TILE_SIZE];
                for (int y = 0; y < TILE_SIZE; y++) {
                    for (int x = 0; x < TILE_SIZE; x++) {
                        final int index = getIndex(x, y), worldX = (tileX << TILE_SIZE_BITS) | x, worldY = (tileY << TILE_SIZE_BITS) | y;
                        heights[index] = dimension.getHeightAt(worldX, worldY);
                        terrain[index] = (short) dimension.getTerrainAt(worldX, worldY).ordinal();
                    }
                }
            } else {
                heights = null;
                terrain = null;
                levels = null;
            }
        }

        /** {@code null} if there is no tile here. */
        final float[] heights;
        /** The ordinals of the terrain types. */
        final short[] terrain;
        /** How far the ground has been moved, in percent of the distance. */
        final byte[] levels;
    }
}
