package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.App;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.NoisePreset;
import org.pepsoft.worldpainter.NoisePresets;
import org.pepsoft.worldpainter.Terrain;
import org.pepsoft.worldpainter.WorldPainter;
import org.pepsoft.worldpainter.painting.Paint;

import javax.swing.*;
import java.awt.*;
import java.beans.PropertyVetoException;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.pepsoft.util.swing.MessageUtils.showWarning;
import static org.pepsoft.worldpainter.App.INT_NUMBER_FORMAT;
import static org.pepsoft.worldpainter.operations.PathArea.Curve;
import static org.pepsoft.worldpainter.operations.PathArea.Ground;

/**
 * Makes a road, a river bed or anything else that is long and narrow, along a line through a number of points.
 */
public class PathTool extends PointsOperation implements PaintOperation {
    public PathTool(WorldPainter view) {
        super("Path", "Make a road or river bed through a number of points", view, "operation.path", "path", "Click where the path should start.");
        groundChanged();
    }

    @Override
    public JPanel getOptionsPanel() {
        return optionsPanel;
    }

    // PaintOperation

    @Override
    public Paint getPaint() {
        return paint;
    }

    @Override
    public void setPaint(Paint paint) {
        this.paint = paint;
    }

    @Override
    protected void activate() throws PropertyVetoException {
        // They may have been changed with the Noise Painter
        final Object selected = coverComboBox.getSelectedItem();
        final DefaultComboBoxModel<Object> model = new DefaultComboBoxModel<>(new Object[] {COVER_PAINT, COVER_NOTHING});
        Object newSelected = (selected == COVER_NOTHING) ? COVER_NOTHING : COVER_PAINT;
        for (NoisePreset preset: NoisePresets.getAll()) {
            model.addElement(preset);
            if ((selected instanceof NoisePreset) && preset.name.equals(((NoisePreset) selected).name)) {
                newSelected = preset;
            }
        }
        model.setSelectedItem(newSelected);
        coverComboBox.setModel(model);
        super.activate();
    }

    @Override
    String getHint() {
        return (result != null) ? result : super.getHint();
    }

    @Override
    void pointsChanged() {
        result = null;
        super.pointsChanged();
        final int count = getNodes(getDimension()).size();
        makeButton.setEnabled(count > 1);
        clearButton.setEnabled(count > 0);
    }

    @Override
    ConnectedArea createArea(Dimension dimension, List<Node> nodes, int fixed, BooleanSupplier cancelled) {
        final PathArea area = new PathArea(nodes, settings);
        return area.findColumns(dimension, getFilter(), MAX_COLUMNS, cancelled) ? area : null;
    }

    @Override
    String describe(ConnectedArea area) {
        if (! area.isComplete()) {
            return "Too large: more than " + INT_NUMBER_FORMAT.format(MAX_COLUMNS) + " columns.";
        }
        final int count = getNodes(getDimension()).size();
        if ((count == 0) || (result != null)) {
            return getHint();
        }
        return INT_NUMBER_FORMAT.format(Math.round(((PathArea) area).getLength())) + " blocks long. "
                + ((count == 1) ? "Click the next point." : "Click the next point, or click the last one again to make the path.");
    }

    @Override
    String getReason(Dimension dimension, int x, int y) {
        return null;
    }

    @Override
    void finish() {
        final Dimension dimension = getDimension();
        final List<Node> nodes = getNodes(dimension);
        if (nodes.size() < 2) {
            return;
        }
        final Object cover = coverComboBox.getSelectedItem();
        if ((cover == COVER_NOTHING) && (settings.ground == Ground.UNCHANGED)) {
            Toolkit.getDefaultToolkit().beep();
            setStatus("Nothing would change. Choose what to cover the path with, or what to do with the ground.");
            return;
        }
        final Component source = getSource();
        final Cursor previousCursor = source.getCursor();
        source.setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
        try {
            final PathArea area = new PathArea(nodes, settings);
            area.findColumns(dimension, getFilter(), MAX_COLUMNS, () -> false);
            if (! area.isComplete()) {
                showWarning(source, "This path is too large: more than " + INT_NUMBER_FORMAT.format(MAX_COLUMNS) + " columns.\nMake it narrower, or make it in parts.", "Path Too Large");
                return;
            } else if (area.getCount() == 0) {
                Toolkit.getDefaultToolkit().beep();
                setStatus("Nothing can be changed here. It may be locked, which you can undo by removing the Read Only layer, or excluded in the brush settings.");
                return;
            }
            Terrain terrain = null;
            if (cover instanceof NoisePreset) {
                terrain = NoisePainter.findTerrain((NoisePreset) cover);
                if (terrain == null) {
                    Toolkit.getDefaultToolkit().beep();
                    setStatus(NoisePainter.NO_ROOM);
                    return;
                }
            }
            area.apply(dimension, getFilter(), terrain, (cover == COVER_PAINT) ? paint : null);
            if (! keepCheckBox.isSelected()) {
                clearNodes();
            }
            result = "Done. Ctrl+Z undoes it." + (area.isBlocked() ? " Locked or excluded parts were skipped." : "");
            setStatus(result);
        } finally {
            source.setCursor(previousCursor);
        }
    }

    /** Make the path because the user has clicked the button, as opposed to the map. */
    private void make() {
        final Dimension dimension = getDimension();
        if (dimension == null) {
            return;
        }
        App.getInstance().pauseAutosave();
        try {
            finish();
            dimension.armSavePoint();
        } finally {
            App.getInstance().resumeAutosave();
        }
    }

    private void settingsChanged() {
        result = null;
        settings = new PathArea.Settings((Curve) curveComboBox.getSelectedItem(), closedCheckBox.isSelected(), getValue(widthSpinner), getValue(unevennessSpinner),
                (Ground) groundComboBox.getSelectedItem(), getValue(depthSpinner), getValue(sideSpinner));
        updateSoon();
    }

    private void groundChanged() {
        final Object ground = groundComboBox.getSelectedItem();
        depthSpinner.setEnabled(ground == Ground.DIG);
        sideSpinner.setEnabled(ground != Ground.UNCHANGED);
        settingsChanged();
    }

    private static int getValue(JSpinner spinner) {
        return (Integer) spinner.getValue();
    }

    private static JSpinner createSpinner(int value, int minimum, int maximum) {
        return new JSpinner(new SpinnerNumberModel(value, minimum, maximum, 1));
    }

    private static final String COVER_PAINT = "Selected paint", COVER_NOTHING = "Nothing";

    private final JComboBox<Object> coverComboBox = new JComboBox<>(new Object[] {COVER_PAINT, COVER_NOTHING});
    private final JComboBox<Curve> curveComboBox = new JComboBox<>(Curve.values());
    private final JComboBox<Ground> groundComboBox = new JComboBox<>(Ground.values());
    private final JSpinner widthSpinner = createSpinner(5, 1, 1000), unevennessSpinner = createSpinner(0, 0, 100), depthSpinner = createSpinner(4, 1, 500), sideSpinner = createSpinner(5, 0, 1000);
    private final JCheckBox closedCheckBox = new JCheckBox("Looped"), keepCheckBox = new JCheckBox("Keep the points afterwards");
    private final JButton makeButton = new JButton("Make Path"), clearButton = new JButton("Clear");
    private final JPanel optionsPanel = new StandardOptionsPanel("Path", "<ul><li>Click the points it should go through\n" +
            "<li>Click the last point again to make it\n" +
            "<li>Right-click to remove the last point\n" +
            "<li>Ctrl+click to move the nearest one</ul>") {
        @Override
        protected void addAdditionalComponents(GridBagConstraints constraints) {
            coverComboBox.setToolTipText("<html>What to cover the path with: the terrain, layer or biome that is<br>selected on the left, or one of the presets of the Noise Painter</html>");
            curveComboBox.setToolTipText("<html>Catmull-Rom spline: a curve through all points<br>Bezier curve: an even smoother curve, which only goes near the points<br>Straight line: straight lines between the points</html>");
            unevennessSpinner.setToolTipText("How many blocks the edges may be off, to make them look more natural");
            groundComboBox.setToolTipText("<html>Even out: follow the heights of the points, for a road<br>Dig: lower the ground, for a river bed</html>");
            depthSpinner.setToolTipText("How many blocks to dig");
            sideSpinner.setToolTipText("Over how many blocks on both sides it blends into the ground around it");
            closedCheckBox.setToolTipText("Also connect the last point to the first one");
            keepCheckBox.setToolTipText("Leave the points on the map when the path has been made, to change something and make it again");
            // Long names should not make the panel wider
            coverComboBox.setPrototypeDisplayValue("Selected paint");
            // At the top, so that it can always be seen
            final JPanel buttons = new JPanel(new GridLayout(1, 2, 4, 0));
            buttons.setOpaque(false);
            buttons.add(makeButton);
            buttons.add(clearButton);
            add(buttons, constraints);
            add(statusText, constraints);
            add(createSetting("Cover with:", coverComboBox), constraints);
            add(createSetting("Curve:", curveComboBox), constraints);
            add(createSetting("Width:", widthSpinner), constraints);
            add(createSetting("Uneven edges:", unevennessSpinner), constraints);
            add(createSetting("Ground:", groundComboBox), constraints);
            add(createSetting("Depth:", depthSpinner), constraints);
            add(createSetting("Soften sides by:", sideSpinner), constraints);
            add(closedCheckBox, constraints);
            add(keepCheckBox, constraints);
            groundComboBox.addActionListener(event -> groundChanged());
            curveComboBox.addActionListener(event -> settingsChanged());
            closedCheckBox.addActionListener(event -> settingsChanged());
            for (JSpinner spinner: new JSpinner[] {widthSpinner, unevennessSpinner, depthSpinner, sideSpinner}) {
                spinner.addChangeListener(event -> settingsChanged());
            }
            makeButton.addActionListener(event -> make());
            clearButton.addActionListener(event -> clearNodes());
        }
    };
    private Paint paint;
    /** What to show until something else is changed, or {@code null}. */
    private String result;
    /** Read by the thread that determines the preview. */
    private volatile PathArea.Settings settings;

    /** Limits the time that it takes, and the memory that is needed to undo it. */
    private static final int MAX_COLUMNS = 4_000_000;
}
