package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.WorldPainter;
import org.pepsoft.worldpainter.layers.ReadOnly;

import javax.swing.*;
import java.awt.*;

import static org.pepsoft.util.swing.MessageUtils.showWarning;
import static org.pepsoft.worldpainter.App.INT_NUMBER_FORMAT;
import static org.pepsoft.worldpainter.Constants.*;

/**
 * Raises or lowers everything that is connected to a column at about the same height, with straight edges.
 */
public class Extrude extends AreaOperation {
    public Extrude(WorldPainter view) {
        super("Extrude", "Raise or lower a connected area at the same height as a whole", view, "operation.extrude", "extrude", "Move the mouse over the map to see what will be moved.");
    }

    @Override
    public JPanel getOptionsPanel() {
        return optionsPanel;
    }

    @Override
    Finder createFinder() {
        final int maxStep = getMaxStep();
        final boolean sameGround = sameGroundCheckBox.isSelected();
        final Filter filter = getFilter();
        return (dimension, x, y, cancelled) -> ConnectedArea.find(dimension, x, y, maxStep, sameGround, filter, MAX_COLUMNS, cancelled);
    }

    @Override
    String describe(ConnectedArea area) {
        return area.isComplete() ? (INT_NUMBER_FORMAT.format(area.getCount()) + ((area.getCount() == 1) ? " column" : " columns") + " will be moved.")
                : ("Too large: more than " + INT_NUMBER_FORMAT.format(MAX_COLUMNS) + " columns. Mark a part with Edit Selection and tick \"Inside the selection\".");
    }

    @Override
    String getReason(Dimension dimension, int x, int y) {
        return dimension.getBitLayerValueAt(ReadOnly.INSTANCE, x, y) ? "This chunk is locked. Remove the Read Only layer to change it." : "Nothing can be moved here with these settings.";
    }

    @Override
    protected void tick(int centreX, int centreY, boolean inverse, boolean first, float dynamicLevel) {
        final Dimension dimension = getDimension();
        if ((dimension == null) || (! dimension.isTilePresent(centreX >> TILE_SIZE_BITS, centreY >> TILE_SIZE_BITS))) {
            return;
        }
        final Component source = getSource();
        final Cursor previousCursor = source.getCursor();
        source.setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
        try {
            // Don't use the preview because that may not be up to date
            final ConnectedArea area = createFinder().find(dimension, centreX, centreY, () -> false);
            if (area == null) {
                Toolkit.getDefaultToolkit().beep();
                setStatus(getReason(dimension, centreX, centreY));
                return;
            } else if (! area.isComplete()) {
                showWarning(source, "This area is too large: more than " + INT_NUMBER_FORMAT.format(MAX_COLUMNS) + " columns are connected to each other.\n"
                        + "To move part of it, mark that part with Edit Selection, and tick \"Inside the selection\" in the Brush Settings.", "Area Too Large");
                return;
            }
            if (! move(dimension, area, inverse ? -getDistance() : getDistance())) {
                Toolkit.getDefaultToolkit().beep();
                setStatus("This is already as " + (inverse ? "low" : "high") + " as possible.");
            }
        } finally {
            source.setCursor(previousCursor);
        }
    }

    /**
     * Move an area up or down, as far as the height limits allow.
     *
     * @return Whether anything has changed.
     */
    static boolean move(Dimension dimension, ConnectedArea area, int distance) {
        final float lowest = dimension.getMinHeight(), highest = dimension.getMaxHeight() - 1;
        boolean changed = false;
        final WaterFlow waterFlow = area.rememberHeights(dimension);
        dimension.setEventsInhibited(true);
        try {
            for (ConnectedArea.Part part: area.getParts()) {
                final Tile tile = dimension.getTileForEditing(part.x, part.y);
                for (int i = part.columns.nextSetBit(0); i >= 0; i = part.columns.nextSetBit(i + 1)) {
                    final int x = i & TILE_SIZE_MASK, y = i >> TILE_SIZE_BITS;
                    final float height = tile.getHeight(x, y), newHeight = Math.max(lowest, Math.min(height + distance, highest));
                    // The highest columns can be slightly above the limit, but should never be moved the wrong way
                    if ((distance > 0) ? (newHeight > height) : (newHeight < height)) {
                        tile.setHeight(x, y, newHeight);
                        changed = true;
                    }
                }
            }
        } finally {
            dimension.setEventsInhibited(false);
        }
        if (waterFlow != null) {
            waterFlow.flow();
        }
        return changed;
    }

    private int getDistance() {
        return (Integer) distanceSpinner.getValue();
    }

    private int getMaxStep() {
        return (Integer) stepSpinner.getValue();
    }

    private final JSpinner distanceSpinner = new JSpinner(new SpinnerNumberModel(5, 1, 4096, 1)), stepSpinner = new JSpinner(new SpinnerNumberModel(0, 0, 64, 1));
    private final JCheckBox sameGroundCheckBox = new JCheckBox("Only the same type of ground");
    private final JPanel optionsPanel = new StandardOptionsPanel("Extrude", "<ul><li>Left-click to raise the highlighted area\n" +
            "<li>Right-click to lower it\n" +
            "</ul>") {
        @Override
        protected void addAdditionalComponents(GridBagConstraints constraints) {
            stepSpinner.setToolTipText("How many blocks columns next to each other may differ in height. Zero only includes ground that is completely flat");
            stepSpinner.addChangeListener(e -> updateSoon());
            sameGroundCheckBox.setToolTipText("Stop where the type of ground changes, for instance from grass to sand");
            sameGroundCheckBox.addActionListener(e -> updateSoon());
            addSetting("Blocks to move:", distanceSpinner, constraints);
            addSetting("Include steps up to:", stepSpinner, constraints);
            add(sameGroundCheckBox, constraints);
            add(statusText, constraints);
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

    /** Limits the time that it takes, and the memory that is needed to undo it. */
    static final int MAX_COLUMNS = 10_000_000;
}
