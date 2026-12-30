package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.WorldPainter;
import org.pepsoft.worldpainter.layers.ReadOnly;

import javax.swing.*;
import java.awt.*;
import java.beans.PropertyVetoException;

import static org.pepsoft.util.swing.MessageUtils.showWarning;
import static org.pepsoft.worldpainter.App.INT_NUMBER_FORMAT;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;

/**
 * Makes an even slope between two points, for instance for a road.
 */
public class Slope extends AreaOperation {
    public Slope(WorldPainter view) {
        super("Slope", "Make an even slope between two points", view, "operation.slope", "slope", "Click where the slope should start.");
    }

    @Override
    public JPanel getOptionsPanel() {
        return optionsPanel;
    }

    @Override
    boolean isDifferentPerColumn() {
        return true;
    }

    @Override
    Finder createFinder() {
        final Dimension dimension = getDimension();
        final Point start = (startDimension == dimension) ? this.start : null;
        final float startHeight = this.startHeight;
        final int width = getValue(widthSpinner), sideWidth = getValue(sideSpinner);
        final boolean raise = raiseCheckBox.isSelected(), lower = lowerCheckBox.isSelected();
        final Filter filter = getFilter();
        return (dim, x, y, cancelled) -> {
            if ((dim.getTile(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS) == null)) {
                return null;
            } else if ((start == null) || ((start.x == x) && (start.y == y))) {
                // Only show where it would start
                final ConnectedArea area = new ConnectedArea();
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        area.add(x + dx, y + dy);
                    }
                }
                return area;
            }
            final Ramp ramp = new Ramp(start, startHeight, new Point(x, y), dim.getHeightAt(x, y), width, sideWidth, raise, lower);
            return (ramp.findColumns(dim, filter, MAX_COLUMNS, cancelled) && (ramp.getCount() > 0)) ? ramp : null;
        };
    }

    @Override
    String describe(ConnectedArea area) {
        if (! (area instanceof Ramp)) {
            return (start == null) ? null : "Click where the slope should end, or right-click to cancel.";
        } else if (! area.isComplete()) {
            return "Too large: more than " + INT_NUMBER_FORMAT.format(MAX_COLUMNS) + " columns.";
        }
        final Ramp ramp = (Ramp) area;
        final int from = Math.round(ramp.startHeight), to = Math.round(ramp.endHeight);
        final double difference = Math.abs(ramp.endHeight - ramp.startHeight);
        return INT_NUMBER_FORMAT.format(Math.round(ramp.getLength())) + " blocks long, from height " + from + " to " + to
                + ((from == to) ? " (level)." : (" (" + Math.max(Math.round(Math.toDegrees(Math.atan2(difference, ramp.getLength()))), 1) + "\u00b0).")) + " Click to make it, or right-click to cancel.";
    }

    @Override
    String getReason(Dimension dimension, int x, int y) {
        return dimension.getBitLayerValueAt(ReadOnly.INSTANCE, x, y) ? "Everything here is locked. Remove the Read Only layer to change it." : "Nothing can be changed here with these settings.";
    }

    @Override
    protected void deactivate() {
        start = null;
        startDimension = null;
        super.deactivate();
    }

    @Override
    protected void tick(int centreX, int centreY, boolean inverse, boolean first, float dynamicLevel) {
        final Dimension dimension = getDimension();
        if (inverse) {
            if (start != null) {
                start = null;
                setStatus("Cancelled.");
                updateSoon();
            }
            return;
        } else if ((dimension == null) || (! dimension.isTilePresent(centreX >> TILE_SIZE_BITS, centreY >> TILE_SIZE_BITS))) {
            return;
        } else if ((start == null) || (startDimension != dimension)) {
            start = new Point(centreX, centreY);
            startHeight = dimension.getHeightAt(centreX, centreY);
            startDimension = dimension;
            setStatus("Click where the slope should end, or right-click to cancel.");
            return;
        } else if ((start.x == centreX) && (start.y == centreY)) {
            // Most likely a double click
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
                showWarning(source, "This slope is too large: more than " + INT_NUMBER_FORMAT.format(MAX_COLUMNS) + " columns.\nMake it narrower, or make it in parts.", "Slope Too Large");
                return;
            }
            final boolean changed = ((Ramp) area).apply(dimension, getFilter());
            start = null;
            if (changed) {
                setStatus("Done. Ctrl+Z undoes it.");
            } else {
                Toolkit.getDefaultToolkit().beep();
                setStatus("There was nothing to change with these settings.");
            }
        } finally {
            source.setCursor(previousCursor);
        }
    }

    private static int getValue(JSpinner spinner) {
        return (Integer) spinner.getValue();
    }

    private final JSpinner widthSpinner = new JSpinner(new SpinnerNumberModel(9, 1, 1000, 1)), sideSpinner = new JSpinner(new SpinnerNumberModel(5, 0, 1000, 1));
    private final JCheckBox raiseCheckBox = new JCheckBox("Raise lower ground", true), lowerCheckBox = new JCheckBox("Lower higher ground", true);
    private final JPanel optionsPanel = new StandardOptionsPanel("Slope", "<ul><li>Click where it should start,<br>and click again where it should end\n" +
            "<li>Right-click to cancel\n" +
            "</ul>") {
        @Override
        protected void addAdditionalComponents(GridBagConstraints constraints) {
            sideSpinner.setToolTipText("Over how many blocks on both sides it blends into the ground around it. Zero makes straight edges");
            raiseCheckBox.setToolTipText("Fill up what is below the slope");
            lowerCheckBox.setToolTipText("Dig away what is above the slope");
            addSetting("Width:", widthSpinner, constraints);
            addSetting("Soften sides by:", sideSpinner, constraints);
            for (JSpinner spinner: new JSpinner[] {widthSpinner, sideSpinner}) {
                spinner.addChangeListener(e -> updateSoon());
            }
            add(raiseCheckBox, constraints);
            add(lowerCheckBox, constraints);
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
    /** Where the slope starts, or {@code null} if that has not been chosen yet. */
    private Point start;
    private float startHeight;
    private Dimension startDimension;

    /** Limits the time that it takes, and the memory that is needed to undo it. */
    private static final int MAX_COLUMNS = 10_000_000;
}
