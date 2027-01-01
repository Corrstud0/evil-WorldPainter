package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.WorldPainter;
import org.pepsoft.worldpainter.operations.ConnectedArea.Criteria;
import org.pepsoft.worldpainter.selection.SelectionHelper;

import javax.swing.*;
import java.awt.*;

import static org.pepsoft.worldpainter.App.INT_NUMBER_FORMAT;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;

/**
 * Selects everything that is connected to a column and has something in common with it, for instance the type of ground.
 */
public class MagicSelect extends AreaOperation {
    public MagicSelect(WorldPainter view) {
        super("Magic Select", "Select a connected area with the same ground, height, biome or water", view, "operation.selection.magic", "magic_select", HINT);
        settingsChanged();
    }

    @Override
    public JPanel getOptionsPanel() {
        return optionsPanel;
    }

    @Override
    Finder createFinder() {
        return createFinder(MAX_PREVIEW_COLUMNS);
    }

    private Finder createFinder(int maxCount) {
        final Criteria criteria = new Criteria(stepCheckBox.isSelected() ? (Integer) stepSpinner.getValue() : Criteria.UNLIMITED,
                heightCheckBox.isSelected() ? (Integer) heightSpinner.getValue() : Criteria.UNLIMITED,
                groundCheckBox.isSelected(), biomeCheckBox.isSelected(), fluidCheckBox.isSelected(), lockedCheckBox.isSelected());
        final boolean everywhere = everywhereCheckBox.isSelected();
        final Filter filter = getFilter();
        return (dimension, x, y, cancelled) -> {
            final ConnectedArea area = everywhere
                    ? ConnectedArea.findEverywhere(dimension, x, y, criteria, filter, maxCount, cancelled)
                    : ConnectedArea.find(dimension, x, y, criteria, filter, maxCount, cancelled);
            if (area != null) {
                // All of it can be selected, even if only a part of it is shown
                area.setLargeAllowed();
            }
            return area;
        };
    }

    @Override
    boolean isDifferentPerColumn() {
        return heightCheckBox.isSelected();
    }

    @Override
    String describe(ConnectedArea area) {
        return area.isComplete() ? (format(area.getCount()) + '.')
                : ("More than " + INT_NUMBER_FORMAT.format(MAX_PREVIEW_COLUMNS) + " columns. Only a part is shown, but a click selects all of it. That can take a while.");
    }

    @Override
    String getReason(Dimension dimension, int x, int y) {
        return "Nothing can be selected here with these settings.";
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
            // Don't use the preview because that may not be up to date or complete
            final ConnectedArea area = createFinder(Integer.MAX_VALUE).find(dimension, centreX, centreY, () -> false);
            if (area == null) {
                Toolkit.getDefaultToolkit().beep();
                setStatus(getReason(dimension, centreX, centreY));
                return;
            }
            select(dimension, area, ! inverse, isCtrlDown() && (! inverse));
        } finally {
            source.setCursor(previousCursor);
        }
    }

    /**
     * Change the selection.
     *
     * @param add     Whether to add the area to the selection, as opposed to removing it from the selection.
     * @param replace Whether to clear the selection first.
     */
    static void select(Dimension dimension, ConnectedArea area, boolean add, boolean replace) {
        dimension.setEventsInhibited(true);
        try {
            final SelectionHelper selectionHelper = new SelectionHelper(dimension);
            if (replace) {
                selectionHelper.clearSelection();
            }
            for (ConnectedArea.Part part: area.getParts()) {
                selectionHelper.editSelection(part.x, part.y, part.columns, add);
            }
        } finally {
            dimension.setEventsInhibited(false);
        }
    }

    static String format(int columns) {
        return INT_NUMBER_FORMAT.format(columns) + ((columns == 1) ? " column" : " columns");
    }

    private void settingsChanged() {
        // Steps only matter between columns that are next to each other
        stepCheckBox.setEnabled(! everywhereCheckBox.isSelected());
        stepSpinner.setEnabled(stepCheckBox.isSelected() && stepCheckBox.isEnabled());
        heightSpinner.setEnabled(heightCheckBox.isSelected());
        updateSoon();
    }

    private final JCheckBox groundCheckBox = new JCheckBox("Same type of ground", true), fluidCheckBox = new JCheckBox("Stop at the waterline", true), biomeCheckBox = new JCheckBox("Same biome"),
            stepCheckBox = new JCheckBox("Steps up to:"), heightCheckBox = new JCheckBox("Height within:"), everywhereCheckBox = new JCheckBox("Everywhere on the map"), lockedCheckBox = new JCheckBox("Leave out locked chunks");
    private final JSpinner stepSpinner = new JSpinner(new SpinnerNumberModel(1, 0, 64, 1)), heightSpinner = new JSpinner(new SpinnerNumberModel(5, 0, 4096, 1));
    private final JPanel optionsPanel = new StandardOptionsPanel("Magic Select", "<ul><li>Left-click to add the highlighted area\n" +
            "<li>Right-click to remove it\n" +
            "<li>Ctrl+click for a new selection</ul>") {
        @Override
        protected void addAdditionalComponents(GridBagConstraints constraints) {
            groundCheckBox.setToolTipText("Stop where the type of ground changes, for instance from grass to sand");
            fluidCheckBox.setToolTipText("Click on land to select only land, or on a lake to select only what is under water");
            biomeCheckBox.setToolTipText("Stop where the biome changes");
            stepCheckBox.setToolTipText("How many blocks columns next to each other may differ in height. Stops at cliffs");
            heightCheckBox.setToolTipText("How many blocks higher or lower than the place you click it may be");
            everywhereCheckBox.setToolTipText("Also select what is the same in other places, not only what is connected to where you click");
            lockedCheckBox.setToolTipText("Don't select chunks with the Read Only layer");
            for (JCheckBox checkBox: new JCheckBox[] {groundCheckBox, fluidCheckBox, biomeCheckBox}) {
                add(checkBox, constraints);
            }
            add(createSetting(stepCheckBox, stepSpinner), constraints);
            add(createSetting(heightCheckBox, heightSpinner), constraints);
            add(everywhereCheckBox, constraints);
            add(lockedCheckBox, constraints);
            add(statusText, constraints);
            for (JCheckBox checkBox: new JCheckBox[] {groundCheckBox, fluidCheckBox, biomeCheckBox, stepCheckBox, heightCheckBox, everywhereCheckBox, lockedCheckBox}) {
                checkBox.addActionListener(event -> settingsChanged());
            }
            stepSpinner.addChangeListener(event -> updateSoon());
            heightSpinner.addChangeListener(event -> updateSoon());
        }

        private JPanel createSetting(JCheckBox checkBox, JSpinner spinner) {
            final JPanel panel = new JPanel(new BorderLayout(4, 0));
            panel.setOpaque(false);
            panel.add(checkBox, BorderLayout.CENTER);
            panel.add(spinner, BorderLayout.LINE_END);
            return panel;
        }
    };

    private static final String HINT = "Move the mouse over the map to see what will be selected.";
    /** More than this takes too long while the mouse is being moved. */
    private static final int MAX_PREVIEW_COLUMNS = 10_000_000;
}
