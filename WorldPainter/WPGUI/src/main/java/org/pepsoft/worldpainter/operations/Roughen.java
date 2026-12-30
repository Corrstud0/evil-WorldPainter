package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.WorldPainter;
import org.pepsoft.worldpainter.layers.ReadOnly;

import javax.swing.*;
import java.awt.*;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import static org.pepsoft.worldpainter.Constants.*;

/**
 * Makes the terrain rugged, by removing or adding chunks at random places. A chunk reaches a number of blocks into the
 * ground from all sides, so that slopes and cliffs are pushed back (or forward) there. Every column is changed only once
 * until the mouse button is released, so that it does not matter how long or how often the brush is over it.
 */
public class Roughen extends AbstractBrushOperation {
    public Roughen(WorldPainter view) {
        super("Roughen", "Make the terrain rough and jagged", view, 100, "operation.roughen");
    }

    @Override
    public JPanel getOptionsPanel() {
        return optionsPanel;
    }

    @Override
    protected void tick(int centreX, int centreY, boolean inverse, boolean first, float dynamicLevel) {
        final Dimension dimension = getDimension();
        if (dimension == null) {
            // Probably some kind of race condition
            return;
        }
        if (first) {
            changes.clear();
            seed = random.nextLong();
        }
        final int radius = getEffectiveRadius(), minFaces = (Integer) facesSpinner.getValue(), size = (Integer) sizeSpinner.getValue(), direction = inverse ? 1 : -1;
        final float lowest = dimension.getMinHeight(), highest = dimension.getMaxHeight() - 1;
        final boolean applyTheme = options.isApplyTheme();
        dimension.setEventsInhibited(true);
        try {
            for (int x = centreX - radius; x <= centreX + radius; x++) {
                for (int y = centreY - radius; y <= centreY + radius; y++) {
                    final float strength = dynamicLevel * getStrength(centreX, centreY, x, y);
                    if ((strength <= 0.0f) || (getChange(x, y) != 0) || (! isPresent(dimension, x, y))
                            || dimension.getBitLayerValueAt(ReadOnly.INSTANCE, x, y)) {
                        continue;
                    }
                    final Point chunk = getChunk(x, y, size);
                    if (getRandom(chunk.x, chunk.y, 0) >= strength * MAX_RATIO) {
                        continue;
                    }
                    final int change = getNewChange(dimension, x, y, direction, 1 + (int) (getRandom(chunk.x, chunk.y, 1) * size), minFaces);
                    if (change == 0) {
                        continue;
                    }
                    final float height = dimension.getHeightAt(x, y), newHeight = height + change;
                    if ((newHeight < lowest) || (newHeight > highest)) {
                        continue;
                    }
                    dimension.setHeightAt(x, y, newHeight);
                    setChange(x, y, change);
                    if (applyTheme) {
                        dimension.applyTheme(x, y);
                    }
                }
            }
        } finally {
            dimension.setEventsInhibited(false);
        }
    }

    /**
     * Determine by how much to change a column, from the terrain as it was when the mouse button was pressed.
     *
     * @param direction -1 to remove blocks or 1 to add them.
     * @param reach     How many blocks to reach into (or out of) the ground, straight down as well as from the sides.
     * @param minFaces  How many exposed sides a block should have.
     * @return The number of blocks to add, or zero if there are not enough exposed sides within reach.
     */
    private int getNewChange(Dimension dimension, int x, int y, int direction, int reach, int minFaces) {
        final int height = getOriginalHeight(dimension, x, y);
        int largest = reach;
        boolean exposed = false;
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dy = -reach; dy <= reach; dy++) {
                final int distance = dx * dx + dy * dy;
                if ((distance > reach * reach) || (! isPresent(dimension, x + dx, y + dy))) {
                    continue;
                }
                largest = Math.max(largest, (getOriginalHeight(dimension, x + dx, y + dy) - height) * direction);
                // The outermost ones are only what it is pushed back to
                exposed = exposed || ((distance <= (reach - 1) * (reach - 1)) && ((minFaces <= 1) || (getFaces(dimension, x + dx, y + dy, direction) >= minFaces)));
            }
        }
        return exposed ? (largest * direction) : 0;
    }

    /**
     * Count the exposed sides of the highest block of a column, or if blocks are being added, the sides on which the new
     * block would touch the ground.
     */
    private int getFaces(Dimension dimension, int x, int y, int direction) {
        final int height = getOriginalHeight(dimension, x, y);
        // There is always one at the top, or at the bottom of a new block
        int faces = 1;
        for (int[] offset: NEIGHBOURS) {
            if (isPresent(dimension, x + offset[0], y + offset[1]) && ((getOriginalHeight(dimension, x + offset[0], y + offset[1]) - height) * direction > 0)) {
                faces++;
            }
        }
        return faces;
    }

    /**
     * Divide the world in irregular chunks of about the specified size.
     *
     * @return The coordinates of the chunk that a column is in. They are only meant to tell chunks apart.
     */
    private Point getChunk(int x, int y, int size) {
        if (size == 1) {
            return new Point(x, y);
        }
        final int spacing = size + 1, gridX = Math.floorDiv(x, spacing), gridY = Math.floorDiv(y, spacing);
        final Point nearest = new Point();
        float smallestDistance = Float.MAX_VALUE;
        for (int cellX = gridX - 1; cellX <= gridX + 1; cellX++) {
            for (int cellY = gridY - 1; cellY <= gridY + 1; cellY++) {
                final float dx = (cellX + getRandom(cellX, cellY, 2)) * spacing - x, dy = (cellY + getRandom(cellX, cellY, 3)) * spacing - y;
                final float distance = dx * dx + dy * dy;
                if (distance < smallestDistance) {
                    smallestDistance = distance;
                    nearest.setLocation(cellX, cellY);
                }
            }
        }
        return nearest;
    }

    private static boolean isPresent(Dimension dimension, int x, int y) {
        return dimension.isTilePresent(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS);
    }

    private int getOriginalHeight(Dimension dimension, int x, int y) {
        return dimension.getIntHeightAt(x, y) - getChange(x, y);
    }

    /**
     * Get a random number from 0 to 1 (exclusive) for a location, which remains the same until the mouse button is released.
     *
     * @param index Which random number to get.
     */
    private float getRandom(int x, int y, int index) {
        long hash = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (y * 0xC2B2AE3D27D4EB4FL) ^ (index * 0x165667B19E3779F9L);
        hash = (hash ^ (hash >>> 30)) * 0xBF58476D1CE4E5B9L;
        hash = (hash ^ (hash >>> 27)) * 0x94D049BB133111EBL;
        return ((hash ^ (hash >>> 31)) >>> 40) / (float) (1 << 24);
    }

    /**
     * Get by how much a column has been changed since the mouse button was pressed.
     */
    private int getChange(int x, int y) {
        final short[] changes = this.changes.get(new Point(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS));
        return (changes != null) ? changes[(x & TILE_SIZE_MASK) | ((y & TILE_SIZE_MASK) << TILE_SIZE_BITS)] : 0;
    }

    private void setChange(int x, int y, int change) {
        changes.computeIfAbsent(new Point(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS), coords -> new short[TILE_SIZE * TILE_SIZE])[(x & TILE_SIZE_MASK) | ((y & TILE_SIZE_MASK) << TILE_SIZE_BITS)] = (short) change;
    }

    private final JSpinner facesSpinner = new JSpinner(new SpinnerNumberModel(1, 1, 4, 1)), sizeSpinner = new JSpinner(new SpinnerNumberModel(2, 1, 8, 1));
    private final TerrainShapingOptions<Roughen> options = new TerrainShapingOptions<>();
    private final TerrainShapingOptionsPanel optionsPanel = new TerrainShapingOptionsPanel("Roughen", "<ul><li>Left-click to chip blocks away<li>Right-click to add blocks<li>Click again for more<li>Intensity sets how much is changed</ul>", options) {
        @Override
        protected void addAdditionalComponents(GridBagConstraints constraints) {
            facesSpinner.setToolTipText("<html>Only change blocks with at least this many open sides.<br>1: everywhere, also flat ground<br>2 or 3: only the edges of steps, slopes and cliffs<br>4: only what sticks out</html>");
            sizeSpinner.setToolTipText("<html>How large the chunks are, and how many blocks deep they are at most.<br>1: single blocks</html>");
            addSetting("Faces:", facesSpinner, constraints);
            addSetting("Chunk size:", sizeSpinner, constraints);
            super.addAdditionalComponents(constraints);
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
    private final Random random = new Random();
    /** By how much every column has been changed since the mouse button was pressed, per tile. */
    private final Map<Point, short[]> changes = new HashMap<>();
    private long seed;

    /** Changing half of the columns is the roughest. With more than that it would become smoother again. */
    private static final float MAX_RATIO = 0.5f;
    private static final int[][] NEIGHBOURS = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
}
