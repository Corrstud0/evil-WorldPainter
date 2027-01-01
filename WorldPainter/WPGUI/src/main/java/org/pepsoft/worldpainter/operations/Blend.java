package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Terrain;
import org.pepsoft.worldpainter.WorldPainter;
import org.pepsoft.worldpainter.layers.ReadOnly;

import javax.swing.*;
import java.awt.*;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

import static org.pepsoft.worldpainter.Constants.*;

/**
 * Blends the borders between different kinds of terrain, by giving every column the terrain of a random column near it.
 * Every column is changed at most once for as long as the mouse button is held down, based on how the ground was before
 * that, so that the result does not depend on how fast the mouse is moved.
 */
public class Blend extends AbstractBrushOperation {
    public Blend(WorldPainter view) {
        super("Blend", "Blend the borders between different kinds of terrain", view, 100, "operation.blend");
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
    protected void tick(int centreX, int centreY, boolean inverse, boolean first, float dynamicLevel) {
        final Dimension dimension = getDimension();
        if ((dimension == null) || inverse) {
            return;
        }
        if (first) {
            originalTiles.clear();
            seed = random.nextLong();
            changed = locked = false;
        }
        final int distance = (Integer) distanceSpinner.getValue(), radius = getEffectiveRadius();
        final double power = ((Number) powerSpinner.getValue()).doubleValue();
        if (power <= 0.0) {
            return;
        }
        // With an exponent of one half the distances are spread evenly over the circle, with a higher one more of them
        // are short
        final double exponent = 0.5 / power;
        final boolean falloff = falloffCheckBox.isSelected();
        dimension.setEventsInhibited(true);
        try {
            for (int y = centreY - radius; y <= centreY + radius; y++) {
                for (int x = centreX - radius; x <= centreX + radius; x++) {
                    final float strength = dynamicLevel * getFullStrength(centreX, centreY, x, y);
                    if ((strength <= 0.0f) || (falloff && (strength < getThreshold(x, y)))) {
                        continue;
                    }
                    final OriginalTile tile = getOriginalTile(dimension, x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS);
                    final int index = getIndex(x, y);
                    if ((tile.terrain == null) || tile.done.get(index)) {
                        continue;
                    }
                    tile.done.set(index);
                    final double angle = random.nextDouble() * 2 * Math.PI, length = distance * Math.pow(random.nextDouble(), exponent);
                    final int sourceX = x + (int) Math.round(Math.cos(angle) * length), sourceY = y + (int) Math.round(Math.sin(angle) * length);
                    final OriginalTile sourceTile = getOriginalTile(dimension, sourceX >> TILE_SIZE_BITS, sourceY >> TILE_SIZE_BITS);
                    if (sourceTile.terrain == null) {
                        continue;
                    }
                    final short terrain = sourceTile.terrain[getIndex(sourceX, sourceY)];
                    if ((terrain == tile.terrain[index])
                            // The foot of a high cliff is not near its top
                            || (Math.abs(dimension.getIntHeightAt(sourceX, sourceY) - dimension.getIntHeightAt(x, y)) > distance * MAX_STEEPNESS)) {
                        continue;
                    } else if (dimension.getBitLayerValueAt(ReadOnly.INSTANCE, x, y)) {
                        locked = true;
                        continue;
                    }
                    dimension.setTerrainAt(x, y, TERRAINS[terrain]);
                    changed = true;
                }
            }
        } finally {
            dimension.setEventsInhibited(false);
        }
        // Say so if chunks are skipped, because otherwise it looks as if the tool does not work
        statusText.setText((! locked) ? "" : (changed ? "Locked chunks are skipped." : "Everything here is locked. Remove the Read Only layer to change it."));
    }

    /**
     * Get a number between zero and one which stays the same for a column while the mouse button is held down, so that
     * the edge of the brush stays soft when the button is held down for longer.
     */
    private float getThreshold(int x, int y) {
        long hash = seed + x * 0x9E3779B97F4A7C15L + y * 0xC2B2AE3D27D4EB4FL;
        hash = (hash ^ (hash >>> 30)) * 0xBF58476D1CE4E5B9L;
        hash = (hash ^ (hash >>> 27)) * 0x94D049BB133111EBL;
        return ((hash ^ (hash >>> 31)) >>> 40) / (float) (1 << 24);
    }

    /** Get the terrain of a tile as it was when the mouse button was pressed. */
    private OriginalTile getOriginalTile(Dimension dimension, int tileX, int tileY) {
        return originalTiles.computeIfAbsent(new Point(tileX, tileY), coords -> new OriginalTile(dimension, tileX, tileY));
    }

    private static int getIndex(int x, int y) {
        return (x & TILE_SIZE_MASK) | ((y & TILE_SIZE_MASK) << TILE_SIZE_BITS);
    }

    private final JSpinner distanceSpinner = new JSpinner(new SpinnerNumberModel(4, 1, 64, 1));
    private final JSpinner powerSpinner = new JSpinner(new SpinnerNumberModel(0.75, 0.05, 1.0, 0.05));
    private final StatusText statusText = new StatusText(2);
    private final JCheckBox falloffCheckBox = new JCheckBox("Falloff");
    private final JPanel optionsPanel = new StandardOptionsPanel("Blend", "<ul><li>Click or drag over the border between two terrains to blend them<li>Go over it again to blend it more</ul>") {
        @Override
        protected void addAdditionalComponents(GridBagConstraints constraints) {
            distanceSpinner.setToolTipText("How far the terrains may spread into each other, in blocks");
            powerSpinner.setToolTipText("<html>How strongly the terrains spread.<br>Low: mostly right at the border<br>High: mixed over the whole distance</html>");
            falloffCheckBox.setToolTipText("Blend less towards the edge of the brush");
            add(createRow("Spread distance:", distanceSpinner), constraints);
            add(createRow("Spread power:", powerSpinner), constraints);
            add(falloffCheckBox, constraints);
            add(statusText, constraints);
        }

        private JPanel createRow(String text, JSpinner spinner) {
            final JPanel row = new JPanel(new BorderLayout(4, 0));
            row.setOpaque(false);
            final JLabel label = new JLabel(text);
            label.setLabelFor(spinner);
            row.add(label, BorderLayout.CENTER);
            row.add(spinner, BorderLayout.LINE_END);
            return row;
        }
    };
    private final Random random = new Random();
    /** The tiles used since the mouse button was pressed. The ones not used for longest are forgotten first. */
    private final Map<Point, OriginalTile> originalTiles = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Point, OriginalTile> eldest) {
            return size() > MAX_TILES;
        }
    };
    private long seed;
    /** Whether anything was changed, or skipped because it is locked, since the mouse button was pressed. */
    private boolean changed, locked;

    private static final Terrain[] TERRAINS = Terrain.values();
    private static final int MAX_STEEPNESS = 2, MAX_TILES = 1000;

    private static final class OriginalTile {
        OriginalTile(Dimension dimension, int tileX, int tileY) {
            if (dimension.isTilePresent(tileX, tileY)) {
                terrain = new short[TILE_SIZE * TILE_SIZE];
                for (int y = 0; y < TILE_SIZE; y++) {
                    for (int x = 0; x < TILE_SIZE; x++) {
                        terrain[x | (y << TILE_SIZE_BITS)] = (short) dimension.getTerrainAt((tileX << TILE_SIZE_BITS) | x, (tileY << TILE_SIZE_BITS) | y).ordinal();
                    }
                }
            } else {
                terrain = null;
            }
        }

        /** The ordinals of the terrain types, or {@code null} if there is no tile here. */
        final short[] terrain;
        final BitSet done = new BitSet();
    }
}
