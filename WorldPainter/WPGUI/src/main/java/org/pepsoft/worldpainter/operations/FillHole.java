package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.WorldPainter;
import org.pepsoft.worldpainter.layers.ReadOnly;

import javax.swing.*;
import java.awt.*;

import static org.pepsoft.worldpainter.App.INT_NUMBER_FORMAT;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;

/**
 * Fills a hole up to its rim.
 */
public class FillHole extends AreaOperation {
    public FillHole(WorldPainter view) {
        super("Fill Hole", "Fill a hole or pit up to its rim", view, "operation.fillHole", "fill_hole", "Move the mouse over a hole to see what will be filled.");
    }

    @Override
    public JPanel getOptionsPanel() {
        return optionsPanel;
    }

    @Override
    Finder createFinder() {
        final int maxSize = (Integer) sizeSpinner.getValue();
        final Filter filter = getFilter();
        return (dimension, x, y, cancelled) -> Hole.find(dimension, x, y, maxSize, filter, cancelled);
    }

    @Override
    String describe(ConnectedArea area) {
        final Hole hole = (Hole) area;
        return INT_NUMBER_FORMAT.format(hole.getCount()) + ((hole.getCount() == 1) ? " column" : " columns") + " will be filled, up to " + hole.getDepth()
                + ((hole.getDepth() == 1) ? " block" : " blocks") + " deep. The rim is at height " + hole.getLevel() + ".";
    }

    @Override
    String getReason(Dimension dimension, int x, int y) {
        return dimension.getBitLayerValueAt(ReadOnly.INSTANCE, x, y) ? "This chunk is locked. Remove the Read Only layer to change it."
                : "There is no hole here that can be filled. If there is, it may be larger than the largest size above.";
    }

    @Override
    protected void tick(int centreX, int centreY, boolean inverse, boolean first, float dynamicLevel) {
        final Dimension dimension = getDimension();
        if (inverse || (dimension == null) || (! dimension.isTilePresent(centreX >> TILE_SIZE_BITS, centreY >> TILE_SIZE_BITS))) {
            return;
        }
        final Component source = getSource();
        final Cursor previousCursor = source.getCursor();
        source.setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
        try {
            // Don't use the preview because that may not be up to date
            final Hole hole = (Hole) createFinder().find(dimension, centreX, centreY, () -> false);
            if (hole == null) {
                Toolkit.getDefaultToolkit().beep();
                setStatus(getReason(dimension, centreX, centreY));
                return;
            }
            hole.fill(dimension, slopeCheckBox.isSelected(), terrainCheckBox.isSelected());
        } finally {
            source.setCursor(previousCursor);
        }
    }

    private final JSpinner sizeSpinner = new JSpinner(new SpinnerNumberModel(64, 1, 500, 1));
    private final JCheckBox slopeCheckBox = new JCheckBox("Follow the slope around it"), terrainCheckBox = new JCheckBox("Use the ground around it", true);
    private final JPanel optionsPanel = new StandardOptionsPanel("Fill Hole", "<ul><li>Left-click to fill the highlighted hole\n" +
            "</ul>") {
        @Override
        protected void addAdditionalComponents(GridBagConstraints constraints) {
            sizeSpinner.setToolTipText("Holes that are wider than this many blocks are left alone. Lower it if too much is highlighted");
            sizeSpinner.addChangeListener(e -> updateSoon());
            slopeCheckBox.setToolTipText("Let the ground run from one side to the other, for instance on a hill. Otherwise it is filled flat, up to the lowest part of the rim");
            terrainCheckBox.setToolTipText("Cover it with the type of ground that is next to the hole, for instance grass. Otherwise the ground of the bottom is kept");
            final JPanel panel = new JPanel(new BorderLayout(4, 0));
            panel.setOpaque(false);
            final JLabel label = new JLabel("Largest size:");
            label.setLabelFor(sizeSpinner);
            panel.add(label, BorderLayout.CENTER);
            panel.add(sizeSpinner, BorderLayout.LINE_END);
            add(panel, constraints);
            add(slopeCheckBox, constraints);
            add(terrainCheckBox, constraints);
            add(statusText, constraints);
        }
    };
}
