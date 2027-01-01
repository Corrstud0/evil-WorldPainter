package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.App;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.WorldPainter;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.beans.PropertyChangeListener;
import java.beans.PropertyVetoException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.pepsoft.worldpainter.Constants.TILE_SIZE;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;

/**
 * Selects what the user draws a line around, either by dragging or by clicking the corners, or a combination of both.
 */
public class LassoSelect extends MouseOrTabletOperation implements FilteredOperation, PreviewOperation {
    public LassoSelect(WorldPainter view) {
        super("Lasso Select", "Select an area by drawing around it", view, INTERVAL, "operation.selection.lasso", "lasso_select");
        mapView = view;
        updateLine();
    }

    @Override
    public JPanel getOptionsPanel() {
        return optionsPanel;
    }

    // FilteredOperation

    @Override
    public Filter getFilter() {
        return filter;
    }

    @Override
    public void setFilter(Filter filter) {
        this.filter = filter;
    }

    // PreviewOperation

    @Override
    public void hover(Point location) {
        if (! isActive()) {
            return;
        }
        // Make a copy because it may be a location that knows more, and is not equal to a normal one
        mouse = (location != null) ? new Point(location) : null;
        if (! points.isEmpty()) {
            updateLine();
        }
    }

    @Override
    public void addPreviewListener(Consumer<Highlight> listener) {
        previewListeners.add(listener);
        updateHighlight();
    }

    @Override
    public void removePreviewListener(Consumer<Highlight> listener) {
        previewListeners.remove(listener);
    }

    // MouseOrTabletOperation

    @Override
    protected void activate() throws PropertyVetoException {
        super.activate();
        getView().addMouseListener(mouseListener);
        getView().addMouseMotionListener(mouseListener);
        getView().addPropertyChangeListener("dimension", dimensionListener);
        if (linesDimension.get() != getDimension()) {
            clear();
        }
        result = null;
        updateLine();
    }

    @Override
    protected void deactivate() {
        getView().removePropertyChangeListener("dimension", dimensionListener);
        getView().removeMouseMotionListener(mouseListener);
        getView().removeMouseListener(mouseListener);
        // Don't change the selection because of a line that is not finished
        cancelLine();
        super.deactivate();
        mouse = null;
        highlightTimer.stop();
        mapView.setHighlight(null);
        previewListeners.forEach(listener -> listener.accept(null));
    }

    @Override
    protected void tick(int centreX, int centreY, boolean inverse, boolean first, float dynamicLevel) {
        final Dimension dimension = getDimension();
        if (dimension == null) {
            return;
        }
        final Point location = new Point(centreX, centreY);
        mouse = location;
        if (first) {
            result = null;
            dragged = finishing = false;
            drawing = true;
            if (points.isEmpty()) {
                removing = inverse;
                replacing = isCtrlDown() && (! inverse);
                linesDimension = new WeakReference<>(dimension);
            } else if (inverse != removing) {
                // The other button takes back the last corner or line
                points.subList(lineStarts.remove(lineStarts.size() - 1), points.size()).clear();
                drawing = false;
                updateLine();
                return;
            } else if ((points.size() > 2) && (isNear(location, points.get(0), FINISH_DISTANCE) || location.equals(points.get(points.size() - 1)))) {
                finishing = true;
                drawing = false;
                return;
            }
            lineStarts.add(points.size());
            points.add(location);
            updateLine();
        } else if (drawing && (! location.equals(points.get(points.size() - 1)))) {
            points.add(location);
            if (! isNear(location, points.get(lineStarts.get(lineStarts.size() - 1)), DRAG_DISTANCE)) {
                dragged = true;
            }
            updateLine();
        }
    }

    @Override
    protected void finished() {
        if (drawing) {
            drawing = false;
            final int start = lineStarts.get(lineStarts.size() - 1);
            if (! dragged) {
                // Just a click; don't make more than one corner if the mouse has moved a little
                points.subList(start + 1, points.size()).clear();
            } else if ((start == 0) || isNear(points.get(points.size() - 1), points.get(0), FINISH_DISTANCE)) {
                finishing = true;
            }
        }
        if (finishing) {
            finishing = false;
            select();
        }
        updateLine();
    }

    /** Change the selection, and forget the line. */
    private void select() {
        final Dimension dimension = getDimension();
        if ((dimension != null) && (linesDimension.get() == dimension) && (! points.isEmpty())) {
            final Rectangle extent = dimension.getExtent();
            final Outline area = new Outline(points, new Rectangle(extent.x << TILE_SIZE_BITS, extent.y << TILE_SIZE_BITS, extent.width << TILE_SIZE_BITS, extent.height << TILE_SIZE_BITS));
            area.removeExcluded(dimension, filter);
            if ((area.getCount() > 0) || replacing) {
                MagicSelect.select(dimension, area, ! removing, replacing);
            }
            result = (area.getCount() == 0) ? "There is nothing there that can be selected. Check the Brush Settings."
                    : (MagicSelect.format(area.getCount()) + (removing ? " removed from the selection." : (replacing ? " selected." : " added to the selection.")));
        }
        clear();
    }

    /** Finish because the user has clicked the button, as opposed to the map. */
    private void finishWithButton() {
        final Dimension dimension = getDimension();
        if (dimension == null) {
            return;
        }
        App.getInstance().pauseAutosave();
        try {
            select();
            dimension.armSavePoint();
        } finally {
            App.getInstance().resumeAutosave();
        }
        updateLine();
    }

    private void clear() {
        points.clear();
        lineStarts.clear();
        drawing = finishing = false;
    }

    private void cancelLine() {
        if (drawing) {
            points.subList(lineStarts.remove(lineStarts.size() - 1), points.size()).clear();
        }
        drawing = finishing = false;
    }

    /**
     * @param distance The distance in pixels on the map. In other views it is a fixed number of blocks, because the size
     *                 of a block is different everywhere there.
     */
    private boolean isNear(Point location1, Point location2, int distance) {
        final double blocks = (getSource() == getView()) ? Math.max(distance * (getView().viewToWorld(1000, 0).x - getView().viewToWorld(0, 0).x) / 1000.0, 1.0) : (distance / 4.0);
        return location1.distance(location2) <= blocks;
    }

    private void updateLine() {
        final int corners = lineStarts.size();
        final boolean selectable = points.size() > 2;
        finishButton.setEnabled(selectable);
        clearButton.setEnabled(! points.isEmpty());
        if (points.isEmpty()) {
            statusText.setText((result != null) ? result : "Hold the mouse button and draw around an area, or click its corners.");
        } else if (drawing && dragged && (corners == 1)) {
            statusText.setText("Let go to " + (removing ? "remove this from the selection." : "select this."));
        } else {
            statusText.setText(selectable ? "Click the next corner, or click the first one to finish." : "Click the next corner.");
        }
        if (! isActive()) {
            return;
        }
        if (points.isEmpty()) {
            mapView.setHighlight(null);
        } else {
            final List<Point> points = getShownPoints();
            final List<Point> corner = new ArrayList<>();
            lineStarts.forEach(index -> corner.add(this.points.get(index)));
            final boolean removing = this.removing;
            mapView.setHighlight(g2 -> paint(g2, points, corner, removing));
        }
        if (! previewListeners.isEmpty()) {
            if (! highlightTimer.isRunning()) {
                highlightTimer.start();
            }
        }
    }

    /** Get the points, including the location of the mouse. */
    private List<Point> getShownPoints() {
        final List<Point> shownPoints = new ArrayList<>(points);
        if ((mouse != null) && (! drawing)) {
            shownPoints.add(mouse);
        }
        return shownPoints;
    }

    /** Show it in the other views. */
    private void updateHighlight() {
        final long start = System.nanoTime();
        Highlight highlight = null;
        if (isActive() && (! points.isEmpty())) {
            final List<Point> points = getShownPoints();
            // Only what is near, because it is updated all the time
            final Point centre = points.get(points.size() - 1);
            final Rectangle bounds = new Rectangle(((centre.x >> TILE_SIZE_BITS) - HIGHLIGHT_RADIUS) * TILE_SIZE, ((centre.y >> TILE_SIZE_BITS) - HIGHLIGHT_RADIUS) * TILE_SIZE,
                    (HIGHLIGHT_RADIUS * 2 + 1) * TILE_SIZE, (HIGHLIGHT_RADIUS * 2 + 1) * TILE_SIZE);
            final Rectangle used = new Rectangle(centre);
            points.forEach(used::add);
            used.grow(1, 1);
            final Outline area = new Outline(points, bounds.intersection(used));
            if (removing) {
                // For the colour
                area.setIncomplete();
            }
            highlight = area.createHighlight(centre);
        }
        final Highlight newHighlight = highlight;
        previewListeners.forEach(listener -> listener.accept(newHighlight));
        // Leave enough time for drawing
        highlightTimer.setInitialDelay(Math.max(HIGHLIGHT_INTERVAL, (int) ((System.nanoTime() - start) / 1_000_000L) * 3));
    }

    private static void paint(Graphics2D g2, List<Point> points, List<Point> corners, boolean removing) {
        final Graphics2D g = (Graphics2D) g2.create();
        try {
            final double pixel = PointsOperation.getPixelSize(g);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            final Path2D path = new Path2D.Double(Path2D.WIND_NON_ZERO, points.size() + 1);
            path.moveTo(points.get(0).x + 0.5, points.get(0).y + 0.5);
            for (Point point: points.subList(1, points.size())) {
                path.lineTo(point.x + 0.5, point.y + 0.5);
            }
            g.setColor(removing ? REMOVE_COLOUR : ADD_COLOUR);
            g.fill(path);
            for (int pass = 0; pass < 2; pass++) {
                g.setColor((pass == 0) ? Color.BLACK : Color.WHITE);
                g.setStroke(new BasicStroke((float) (((pass == 0) ? 4 : 2) * pixel), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g.draw(path);
                final double size = ((pass == 0) ? 5 : 4) * pixel;
                for (Point corner: corners) {
                    g.fill(new Ellipse2D.Double(corner.x + 0.5 - size, corner.y + 0.5 - size, size * 2, size * 2));
                }
            }
        } finally {
            g.dispose();
        }
    }

    private final WorldPainter mapView;
    private final List<Consumer<Highlight>> previewListeners = new ArrayList<>();
    private Filter filter;
    private final List<Point> points = new ArrayList<>();
    /** For every time that the user pressed the button: where it starts in the points. */
    private final List<Integer> lineStarts = new ArrayList<>();
    /** Weak, because this should not keep a world in memory that has been closed. */
    private WeakReference<Dimension> linesDimension = new WeakReference<>(null);
    /** Whether the area will be removed from the selection instead of added to it. */
    private boolean removing;
    /** Whether the previous selection will be cleared. */
    private boolean replacing;
    /** Whether the mouse button is down, and if so, whether the mouse has moved far enough for it not to be a click. */
    private boolean drawing, dragged;
    /** Whether it will be finished once the mouse button is released. */
    private boolean finishing;
    private Point mouse;
    private String result;
    private final Timer highlightTimer = new Timer(HIGHLIGHT_INTERVAL, event -> updateHighlight());
    {
        highlightTimer.setRepeats(false);
    }
    private final MouseAdapter mouseListener = new MouseAdapter() {
        @Override
        public void mouseMoved(MouseEvent e) {
            hover(getView().viewToWorld(e.getX(), e.getY()));
        }

        @Override
        public void mouseExited(MouseEvent e) {
            if (! drawing) {
                hover(null);
            }
        }
    };
    /** What has been drawn is not valid for another map. */
    private final PropertyChangeListener dimensionListener = event -> {
        clear();
        result = null;
        updateLine();
    };
    private final JTextArea statusText = new StatusText(3);
    private final JButton finishButton = new JButton("Finish"), clearButton = new JButton("Clear");
    private final JPanel optionsPanel = new StandardOptionsPanel("Lasso Select", "<ul><li>Left-drag around an area to add it\n" +
            "<li>Right-drag to remove it\n" +
            "<li>Ctrl+drag for a new selection\n" +
            "<li>Or click the corners. The other button takes back the last one</ul>") {
        @Override
        protected void addAdditionalComponents(GridBagConstraints constraints) {
            finishButton.setToolTipText("Connect the last corner to the first one");
            finishButton.addActionListener(event -> finishWithButton());
            clearButton.setToolTipText("Remove the corners. Does not change the selection");
            clearButton.addActionListener(event -> {
                clear();
                result = null;
                updateLine();
            });
            add(statusText, constraints);
            add(finishButton, constraints);
            add(clearButton, constraints);
        }
    };

    /** In milliseconds. */
    private static final int INTERVAL = 10, HIGHLIGHT_INTERVAL = 40;
    /** In pixels. */
    private static final int DRAG_DISTANCE = 5, FINISH_DISTANCE = 10;
    /** In tiles. */
    private static final int HIGHLIGHT_RADIUS = 20;
    private static final Color ADD_COLOUR = new Color(0x5a40a0ff, true), REMOVE_COLOUR = new Color(0x5aff4040, true);
}
