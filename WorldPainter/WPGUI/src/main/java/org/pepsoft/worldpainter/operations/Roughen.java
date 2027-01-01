package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.WorldPainter;
import org.pepsoft.worldpainter.layers.ReadOnly;

import javax.swing.*;
import java.awt.*;
import java.util.Random;

import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;

/**
 * Makes the edges of the terrain jagged, by removing and adding single blocks at random. Only blocks with enough
 * exposed sides are removed, and only places where a block would touch the ground on as many sides are filled. By
 * default those are the corners of steps, so that flat ground stays flat. As every change creates new corners, the edges
 * become more irregular the longer the mouse button is held down.
 */
public class Roughen extends AbstractBrushOperation {
    public Roughen(WorldPainter view) {
        super("Roughen", "Make the edges of slopes and cliffs jagged", view, 250, "operation.roughen");
    }

    @Override
    public JPanel getOptionsPanel() {
        return optionsPanel;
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
        if (dimension == null) {
            // Probably some kind of race condition
            return;
        }
        final boolean add = addCheckBox.isSelected(), remove = removeCheckBox.isSelected();
        if (! (add || remove)) {
            return;
        }
        if (first) {
            changed = locked = false;
        }
        final int radius = getEffectiveRadius(), minFaces = (Integer) facesSpinner.getValue();
        final int lowest = dimension.getMinHeight(), highest = dimension.getMaxHeight() - 1;
        final boolean applyTheme = options.isApplyTheme();
        // The heights before this pass, including those directly around the brush, so that the order does not matter
        final int size = radius * 2 + 3, offsetX = centreX - radius - 1, offsetY = centreY - radius - 1;
        if ((heights == null) || (heights.length < size * size)) {
            heights = new int[size * size];
        }
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                heights[x + y * size] = isPresent(dimension, offsetX + x, offsetY + y) ? dimension.getIntHeightAt(offsetX + x, offsetY + y) : NOT_PRESENT;
            }
        }
        dimension.setEventsInhibited(true);
        try {
            for (int y = 1; y < size - 1; y++) {
                for (int x = 1; x < size - 1; x++) {
                    final int index = x + y * size, height = heights[index], worldX = offsetX + x, worldY = offsetY + y;
                    if (height == NOT_PRESENT) {
                        continue;
                    }
                    // With the square root most of the brush is at almost full strength, with only a narrow soft edge
                    final float strength = dynamicLevel * getLevel() * (float) Math.sqrt(getFullStrength(centreX, centreY, worldX, worldY));
                    if ((strength <= 0.0f) || (random.nextFloat() >= strength)) {
                        continue;
                    }
                    int change = remove ? getChange(index, size, -1, minFaces) : 0;
                    if (add && ((change == 0) || random.nextBoolean())) {
                        final int addition = getChange(index, size, 1, minFaces);
                        change = (addition != 0) ? addition : change;
                    }
                    if ((change == 0) || (height + change < lowest) || (height + change > highest)) {
                        continue;
                    } else if (dimension.getBitLayerValueAt(ReadOnly.INSTANCE, worldX, worldY)) {
                        locked = true;
                        continue;
                    }
                    changed = true;
                    dimension.setHeightAt(worldX, worldY, dimension.getHeightAt(worldX, worldY) + change);
                    if (applyTheme) {
                        dimension.applyTheme(worldX, worldY);
                    }
                }
            }
        } finally {
            dimension.setEventsInhibited(false);
        }
        // Say so if chunks are skipped, because otherwise it looks as if the tool does not work
        statusText.setText((! locked) ? "" : (changed ? "Locked chunks are skipped." : "Everything here is locked. Remove the Read Only layer to change it."));
    }

    /**
     * Determine by how much to change a column. That is one block, or if few faces are needed and it is next to a higher
     * step also a random part of that step, because there can be no holes in the side of the ground.
     *
     * @param direction -1 to remove blocks or 1 to add them.
     * @return The number of blocks to add, or zero if there is no block (or place for one) with enough faces.
     */
    private int getChange(int index, int size, int direction, int minFaces) {
        int step = 1;
        for (int neighbour: new int[] {index - 1, index + 1, index - size, index + size}) {
            step = Math.max(step, getStep(index, neighbour, direction));
        }
        final int change = (step > 1) ? (1 + random.nextInt(step)) : 1;
        if ((change > 1) && (getFaces(index, size, direction, change) >= minFaces)) {
            return change * direction;
        }
        return (getFaces(index, size, direction, 1) >= minFaces) ? direction : 0;
    }

    /**
     * Count the exposed sides of a block, or if blocks are being added, the sides on which a new block would touch the
     * ground.
     *
     * @param distance Which block: 1 for the highest block of the column or the first one above it, 2 for the next, etc.
     */
    private int getFaces(int index, int size, int direction, int distance) {
        // The top of the highest block, or the bottom of the first new one
        int faces = (distance == 1) ? 1 : 0;
        for (int neighbour: new int[] {index - 1, index + 1, index - size, index + size}) {
            if (getStep(index, neighbour, direction) >= distance) {
                faces++;
            }
        }
        return faces;
    }

    /** Get how many blocks lower (when removing) or higher (when adding) a neighbour is. */
    private int getStep(int index, int neighbour, int direction) {
        return (heights[neighbour] != NOT_PRESENT) ? ((heights[neighbour] - heights[index]) * direction) : 0;
    }

    private static boolean isPresent(Dimension dimension, int x, int y) {
        return dimension.isTilePresent(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS);
    }

    private final JSpinner facesSpinner = new JSpinner(new SpinnerNumberModel(3, 1, 4, 1));
    private final StatusText statusText = new StatusText(2);
    private final JCheckBox addCheckBox = new JCheckBox("Add", true), removeCheckBox = new JCheckBox("Remove", true);
    private final TerrainShapingOptions<Roughen> options = new TerrainShapingOptions<>();
    private final TerrainShapingOptionsPanel optionsPanel = new TerrainShapingOptionsPanel("Roughen", "<ul><li>Click to make the edges of steps jagged<li>Hold the button for more<li>Intensity sets how many blocks change at a time</ul>", options) {
        @Override
        protected void addAdditionalComponents(GridBagConstraints constraints) {
            facesSpinner.setToolTipText("<html>Only change blocks with at least this many open sides.<br>1: everything, also flat ground<br>2: all edges, very rough<br>3: the corners of edges<br>4: only what sticks out</html>");
            addCheckBox.setToolTipText("Add blocks in the corners of steps");
            removeCheckBox.setToolTipText("Remove blocks from the edges of steps");
            final JPanel facesPanel = new JPanel(new BorderLayout(4, 0));
            facesPanel.setOpaque(false);
            final JLabel label = new JLabel("Min faces:");
            label.setLabelFor(facesSpinner);
            facesPanel.add(label, BorderLayout.CENTER);
            facesPanel.add(facesSpinner, BorderLayout.LINE_END);
            add(facesPanel, constraints);
            add(addCheckBox, constraints);
            add(removeCheckBox, constraints);
            super.addAdditionalComponents(constraints);
            add(statusText, constraints);
        }
    };
    private final Random random = new Random();
    private int[] heights;
    /** Whether anything was changed, or skipped because it is locked, since the mouse button was pressed. */
    private boolean changed, locked;

    private static final int NOT_PRESENT = Integer.MIN_VALUE;
}
