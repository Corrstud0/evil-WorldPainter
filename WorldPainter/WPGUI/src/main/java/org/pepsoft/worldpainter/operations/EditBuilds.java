package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.WorldPainter;
import org.pepsoft.worldpainter.WorldPainterView;
import org.pepsoft.worldpainter.sync.BuildFinder;
import org.pepsoft.worldpainter.sync.BuildSelection;
import org.pepsoft.worldpainter.sync.Builds;
import org.pepsoft.worldpainter.sync.Digging;
import org.pepsoft.worldpainter.sync.ExistingMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.IndexColorModel;
import java.beans.PropertyVetoException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import static org.pepsoft.util.swing.MessageUtils.showWarning;
import static org.pepsoft.worldpainter.App.INT_NUMBER_FORMAT;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;

/**
 * Moves, copies and deletes the buildings and trees that were on the server from which a world was pulled. They can only
 * be seen in the 3D view.
 */
public class EditBuilds extends MouseOrTabletOperation implements PreviewOperation {
    public EditBuilds(WorldPainter view) {
        super("Builds", "Move, copy or delete buildings and trees that are on the server (use this in the 3D view)", view, DRAG_INTERVAL, "operation.editBuilds", "builds");
    }

    @Override
    public void setView(WorldPainterView view) {
        super.setView(view);
        mapView = (WorldPainter) view;
    }

    @Override
    public JPanel getOptionsPanel() {
        return optionsPanel;
    }

    /**
     * Change how much higher than before something will be put down.
     */
    public void changeHeight(int steps) {
        final SpinnerNumberModel model = (SpinnerNumberModel) heightSpinner.getModel();
        heightSpinner.setValue(Math.max((Integer) model.getMinimum(), Math.min((Integer) heightSpinner.getValue() + steps, (Integer) model.getMaximum())));
    }

    /**
     * Turn what has been picked up.
     *
     * @param turns The number of quarter turns, clockwise.
     * @return Whether something has been picked up.
     */
    public boolean turn(int turns) {
        if (carried == null) {
            return false;
        }
        setTurns(carriedTurns + turns);
        setStatus(((carriedTurns == 0) ? "Not turned." : ("Turned " + carriedTurns * 90 + "\u00b0 clockwise.")) + " Click where it should go, or right-click to cancel.");
        updatePreview();
        return true;
    }

    private void setTurns(int turns) {
        carriedTurns = turns & 3;
        // As if it was picked up at 0,0
        carriedHighlight = carried.getHighlight().move(-carriedFrom.x, -carriedFrom.y).turn(carriedTurns);
        carriedImage = new HighlightImage(carriedHighlight);
    }

    // PreviewOperation

    @Override
    public void hover(Point location) {
        hover(location, null);
    }

    @Override
    public void hover(Point location, Integer height) {
        if (! isActive()) {
            return;
        }
        this.location = location;
        this.height = height;
        if (start == null) {
            updatePreview();
        }
    }

    @Override
    public void addPreviewListener(Consumer<Highlight> previewListener) {
        previewListeners.add(previewListener);
        updatePreview();
    }

    @Override
    public void removePreviewListener(Consumer<Highlight> previewListener) {
        previewListeners.remove(previewListener);
    }

    // MouseOrTabletOperation

    @Override
    protected void activate() throws PropertyVetoException {
        super.activate();
        getView().addMouseListener(mouseListener);
        getView().addMouseMotionListener(mouseListener);
        setStatus(null);
    }

    @Override
    protected void deactivate() {
        getView().removeMouseMotionListener(mouseListener);
        getView().removeMouseListener(mouseListener);
        super.deactivate();
        location = null;
        carried = null;
        finder = null;
        clearPreview();
    }

    @Override
    protected void tick(int centreX, int centreY, boolean inverse, boolean first, float dynamicLevel) {
        final Dimension dimension = getDimension();
        if (dimension == null) {
            return;
        }
        if (first) {
            start = new Point(centreX, centreY);
            // What the mouse was over when the button was pressed. Not known if the map was clicked
            startHeight = ((location != null) && (location.x == centreX) && (location.y == centreY)) ? height : null;
            dragged = false;
            handled = true;
            if (inverse) {
                if (carried != null) {
                    carried = null;
                    heightSpinner.setValue(0);
                    setStatus("Cancelled.");
                }
            } else if (! isSupported(dimension)) {
                beep(REASON_NOT_PULLED);
            } else if (carried != null) {
                putDown(dimension, centreX, centreY);
            } else {
                handled = false;
            }
        }
        end = new Point(centreX, centreY);
        if (! handled) {
            dragged |= (Math.abs(end.x - start.x) >= MIN_DRAG_DISTANCE) || (Math.abs(end.y - start.y) >= MIN_DRAG_DISTANCE);
            if (dragged) {
                showArea(getDraggedArea());
            }
        }
    }

    @Override
    protected void finished() {
        final Dimension dimension = getDimension();
        try {
            if ((! handled) && (start != null) && (dimension != null)) {
                final Component source = getSource();
                final Cursor previousCursor = source.getCursor();
                source.setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
                try {
                    select(dimension);
                } finally {
                    source.setCursor(previousCursor);
                }
            }
        } finally {
            start = null;
            preview = null;
            if (question != null) {
                SwingUtilities.invokeLater(question);
                question = null;
            }
            // Leave some time to read what has happened
            keepStatusUntil = System.currentTimeMillis() + STATUS_DURATION;
            updatePreview();
        }
    }

    /**
     * Do something with what the user has clicked, or dragged a rectangle around.
     */
    private void select(Dimension dimension) {
        search++;
        final BuildSelection selection;
        if (dragged) {
            final Rectangle area = getDraggedArea();
            if ((area.width > MAX_AREA_SIZE) || (area.height > MAX_AREA_SIZE)) {
                beep("That area is too large. It can be " + INT_NUMBER_FORMAT.format(MAX_AREA_SIZE) + " blocks long and wide at most.");
                return;
            }
            selection = getFinder(dimension).find(area, () -> false);
        } else {
            // Don't use the preview because that may not be up to date
            selection = getFinder(dimension).find(start.x, start.y, startHeight, () -> false);
        }
        if (selection == null) {
            beep(getReason(dimension, start, dragged));
        } else if (! selection.isComplete()) {
            showWarning(getSource(), "This is too large: more than a million blocks are connected to each other.\nTo do it in pieces, drag a rectangle around part of it.", "Build Too Large");
        } else if (deleteButton.isSelected()) {
            Builds.get(dimension).delete(selection).store(dimension);
            setStatus("Deleted: " + describe(selection) + ((selection.getCellarDepth() >= MIN_CELLAR_DEPTH) ? " Its cellar is filled with ground." : "") + " Ctrl+Z puts it back.");
        } else {
            carried = selection;
            carriedDimension = dimension;
            carriedFrom = start;
            diggingAllowed = false;
            setTurns(0);
            setStatus(describe(selection) + " Click where it should go. R turns it, right-click cancels.");
        }
    }

    private void putDown(Dimension dimension, int x, int y) {
        final Builds.Placement placement = Builds.Placement.of(carriedFrom, new Point(x, y), (Integer) heightSpinner.getValue(), carriedTurns);
        if ((carriedDimension != dimension) || (! getFinder(dimension).contains(carried))) {
            carried = null;
            beep("It has been changed in the meantime. Pick it up again.");
            return;
        } else if (moveButton.isSelected() && placement.isOriginal()) {
            carried = null;
            setStatus("It stays where it is.");
            return;
        }
        final Builds newBuilds = getNewBuilds(dimension, carried, placement);
        final String problem = Builds.check(dimension, newBuilds, carried, placement);
        if (problem != null) {
            beep(problem);
            return;
        }
        if (carried.getCellarDepth() >= MIN_CELLAR_DEPTH) {
            final Digging digging = Digging.check(dimension, newBuilds, carried, placement);
            final boolean risky = digging.cave || digging.water || digging.uncovered;
            if ((digging.depth >= MIN_CELLAR_DEPTH) && (risky || (! diggingAllowed))) {
                // Not while the mouse button is down
                question = () -> askToDig(dimension, placement, digging);
                return;
            }
        }
        store(dimension, newBuilds);
    }

    private Builds getNewBuilds(Dimension dimension, BuildSelection selection, Builds.Placement placement) {
        final Builds builds = Builds.get(dimension);
        return moveButton.isSelected() ? builds.move(selection, placement) : builds.copy(selection, placement);
    }

    /**
     * Ask whether a hole may be dug for the cellar of what is being put down.
     */
    private void askToDig(Dimension dimension, Builds.Placement placement, Digging digging) {
        if ((carried == null) || (carriedDimension != dimension) || (getDimension() != dimension)) {
            return;
        }
        final StringBuilder text = new StringBuilder("This build has a cellar, or something else that goes into the ground.\n"
                + "Putting it here digs a hole of " + INT_NUMBER_FORMAT.format(digging.blockCount) + " blocks, up to " + INT_NUMBER_FORMAT.format(digging.depth) + " deep.");
        if (moveButton.isSelected()) {
            text.append("\nThe hole it leaves behind is filled with ground.");
        }
        if (digging.cave) {
            text.append("\n\nWatch out: there is a cave here, so the hole will run into that.");
        } else if (digging.caveUnknown) {
            text.append("\n\nIt is not known whether there are caves here.");
        }
        if (digging.water) {
            text.append("\n\nWatch out: there is water here, which can flow in.");
        }
        if (digging.uncovered) {
            text.append("\n\nWatch out: the ground is lower here, so part of the cellar will stick out of it.");
        }
        final BuildSelection rest = carried.withoutCellar();
        final String dig = "Dig It", leave = "Leave the Cellar Behind", cancel = "Cancel";
        final String[] options = ((rest != null) && (rest != carried)) ? new String[] {dig, leave, cancel} : new String[] {dig, cancel};
        final int answer = JOptionPane.showOptionDialog(SwingUtilities.getWindowAncestor(getSource()), text.toString(), "Dig a Hole?", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, options, dig);
        final String choice = ((answer >= 0) && (answer < options.length)) ? options[answer] : cancel;
        if (choice.equals(cancel) || (carried == null)) {
            setStatus("Not put down. Click somewhere else, or right-click to cancel.");
            return;
        } else if (choice.equals(leave)) {
            carried = rest;
        } else {
            diggingAllowed = true;
        }
        dimension.armSavePoint();
        store(dimension, getNewBuilds(dimension, carried, placement));
        dimension.armSavePoint();
        updatePreview();
    }

    private void store(Dimension dimension, Builds newBuilds) {
        newBuilds.store(dimension);
        if (moveButton.isSelected()) {
            carried = null;
            // The next one should be on the ground again
            heightSpinner.setValue(0);
            setStatus("Moved. Merge with the server to do it there too.");
        } else {
            setStatus("Copied. Click again for another one, or right-click to stop.");
        }
    }

    private BuildFinder getFinder(Dimension dimension) {
        if ((finder == null) || (finderDimension != dimension) || (! finder.isCurrent())) {
            finder = new BuildFinder(dimension);
            finderDimension = dimension;
        }
        return finder;
    }

    private Rectangle getDraggedArea() {
        final Rectangle area = new Rectangle(start);
        area.add(end);
        // Include the last column
        area.width++;
        area.height++;
        return area;
    }

    private static boolean isSupported(Dimension dimension) {
        return dimension.getAnchor().equals(Dimension.Anchor.NORMAL_DETAIL) && (ExistingMap.get(dimension.getWorld()) != null);
    }

    private static String getReason(Dimension dimension, Point location, boolean area) {
        return ExistingMap.get(dimension.getWorld()).getMissingObjects().contains(new Point(location.x >> TILE_SIZE_BITS, location.y >> TILE_SIZE_BITS))
                ? "It is not known what stands here, because there was too much for the memory when the world was pulled."
                : (area ? "Nothing was built there." : "There is no build or tree here. Point at the build itself in the 3D view.");
    }

    private static String describe(BuildSelection selection) {
        final Rectangle bounds = selection.getBounds();
        return INT_NUMBER_FORMAT.format(bounds.width) + " x " + INT_NUMBER_FORMAT.format(bounds.height) + " blocks, " + INT_NUMBER_FORMAT.format(selection.getHeight()) + " high ("
                + INT_NUMBER_FORMAT.format(selection.getBlockCount()) + ((selection.getBlockCount() == 1) ? " block" : " blocks") + ((selection.getCellarDepth() >= MIN_CELLAR_DEPTH) ? (", " + INT_NUMBER_FORMAT.format(selection.getCellarDepth()) + " deep in the ground).") : ").");
    }

    private void beep(String status) {
        Toolkit.getDefaultToolkit().beep();
        setStatus(status);
    }

    private void setStatus(String status) {
        statusText.setText((status != null) ? status : "Point at a build in the 3D view to see what belongs to it.");
    }

    private void putEverythingBack() {
        final Dimension dimension = getDimension();
        if ((dimension == null) || Builds.get(dimension).isEmpty()) {
            beep("Nothing has been moved, copied or deleted since the last merge.");
            return;
        }
        carried = null;
        dimension.armSavePoint();
        Builds.NONE.store(dimension);
        dimension.armSavePoint();
        setStatus("Everything is back where it is on the server. Ctrl+Z undoes this.");
        updatePreview();
    }

    // Preview

    /**
     * Show what is at the location of the mouse, or where it would be put down. Finding it can take a while, so that is
     * done in the background.
     */
    private void updatePreview() {
        final Dimension dimension = getDimension();
        final Point location = this.location;
        if ((dimension == null) || (location == null) || (! isSupported(dimension))) {
            clearPreview();
            if ((dimension != null) && (location != null)) {
                setStatus(REASON_NOT_PULLED);
            }
            return;
        }
        if ((carried != null) && (carriedDimension == dimension)) {
            search++;
            preview = null;
            final HighlightImage image = carriedImage;
            show(carriedHighlight.move(location.x, location.y), g2 -> image.paint(g2, location.x, location.y));
            return;
        }
        carried = null;
        final BuildFinder finder = getFinder(dimension);
        if ((preview != null) && (previewFinder == finder) && ((height == null) || (preview.getBlockCount() > LARGE_BLOCK_COUNT)) && preview.getHighlight().contains(location.x, location.y)) {
            // Most likely still the same build
            return;
        }
        final int currentSearch = ++search;
        final Integer height = this.height;
        executor.execute(() -> {
            if (search != currentSearch) {
                return;
            }
            try {
                final BuildSelection selection = finder.find(location.x, location.y, height, () -> search != currentSearch);
                final HighlightImage image = (selection != null) ? new HighlightImage(selection.getHighlight()) : null;
                SwingUtilities.invokeLater(() -> {
                    if (search == currentSearch) {
                        preview = selection;
                        previewFinder = finder;
                        if (selection != null) {
                            show(selection.getHighlight(), g2 -> image.paint(g2, 0, 0));
                            if (System.currentTimeMillis() > keepStatusUntil) {
                                setStatus(selection.isComplete() ? describe(selection) : "Too large: more than a million blocks are connected. Drag a rectangle around part of it.");
                            }
                        } else {
                            show(null, null);
                        }
                    }
                });
            } catch (RuntimeException e) {
                logger.error("Could not find out what is at {},{}", location.x, location.y, e);
            }
        });
    }

    private void showArea(Rectangle area) {
        search++;
        preview = null;
        final boolean tooLarge = (area.width > MAX_AREA_SIZE) || (area.height > MAX_AREA_SIZE);
        // Only the outline matters, and that would take up too much memory if it is too large
        final int[] bits = tooLarge ? null : new int[Highlight.getStride(area.width) * area.height];
        if (! tooLarge) {
            Arrays.fill(bits, -1);
        }
        show(tooLarge ? null : new Highlight(area.x, area.y, area.width, area.height, bits, Highlight.Style.AREA), g2 -> {
            g2.setColor(new Color(tooLarge ? 0x5aff4040 : 0x5a40a0ff, true));
            g2.fill(area);
        });
        setStatus(tooLarge ? "Too large" : (INT_NUMBER_FORMAT.format(area.width) + " x " + INT_NUMBER_FORMAT.format(area.height) + " blocks: everything that was built in it, and the trees that stand in it."));
    }

    private void show(Highlight highlight, Consumer<Graphics2D> mapHighlight) {
        mapView.setHighlight(mapHighlight);
        previewListeners.forEach(listener -> listener.accept(highlight));
    }

    private void clearPreview() {
        search++;
        preview = null;
        show(null, null);
    }

    private final JTextArea statusText = new StatusText(4);
    private final JRadioButton moveButton = new JRadioButton("Move", true), copyButton = new JRadioButton("Copy"), deleteButton = new JRadioButton("Delete");
    private final JSpinner heightSpinner = new JSpinner(new SpinnerNumberModel(0, -4096, 4096, 1));
    // The lines should be short, because the panel becomes as wide as the longest one
    private final JPanel optionsPanel = new StandardOptionsPanel("Builds", "<ul><li>Use this in the 3D view (press T there)\n" +
            "<li>Click a build or tree to pick it up,<br>and click again to put it down\n" +
            "<li>Press R or L to turn it\n" +
            "<li>Drag a rectangle to take all in it,<br>or just part of a build\n" +
            "<li>Cellars come along. It asks first<br>before it digs a hole\n" +
            "<li>Right-click to cancel\n" +
            "</ul>") {
        @Override
        protected void addAdditionalComponents(GridBagConstraints constraints) {
            final ButtonGroup group = new ButtonGroup();
            final JPanel modePanel = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 0));
            modePanel.setOpaque(false);
            for (JRadioButton button: new JRadioButton[] {moveButton, copyButton, deleteButton}) {
                group.add(button);
                button.addActionListener(e -> {
                    carried = null;
                    setStatus(null);
                    updatePreview();
                });
                modePanel.add(button);
            }
            add(modePanel, constraints);
            final JPanel heightPanel = new JPanel(new BorderLayout(4, 0));
            heightPanel.setOpaque(false);
            final JLabel label = new JLabel("Blocks higher or lower:");
            label.setLabelFor(heightSpinner);
            heightSpinner.setToolTipText("Zero keeps it at the same height above the ground. In the 3D view you can also use Ctrl and the mouse wheel");
            heightPanel.add(label, BorderLayout.CENTER);
            heightPanel.add(heightSpinner, BorderLayout.LINE_END);
            add(heightPanel, constraints);
            final JPanel turnPanel = new JPanel(new GridLayout(1, 2, 4, 0));
            turnPanel.setOpaque(false);
            for (int turns = -1; turns <= 1; turns += 2) {
                final int finalTurns = turns;
                final JButton turnButton = new JButton((turns < 0) ? "Turn left" : "Turn right");
                turnButton.setToolTipText("Turn what you have picked up by 90 degrees (" + ((turns < 0) ? "L" : "R") + " in the 3D view)");
                turnButton.addActionListener(e -> {
                    if (! turn(finalTurns)) {
                        beep("Click a build first to pick it up.");
                    }
                });
                turnPanel.add(turnButton);
            }
            add(turnPanel, constraints);
            add(statusText, constraints);
            final JButton button = new JButton("Put everything back");
            button.setToolTipText("Undo everything that has been moved, copied or deleted since the last merge with the server");
            button.addActionListener(e -> putEverythingBack());
            add(button, constraints);
        }
    };
    private WorldPainter mapView;
    private final List<Consumer<Highlight>> previewListeners = new ArrayList<>();
    /** The location of the mouse, or {@code null} if it is somewhere else. */
    private Point location;
    /** The height of what the mouse is over, or {@code null} if that is not known. */
    private Integer height;
    private BuildFinder finder, previewFinder;
    private Dimension finderDimension, carriedDimension;
    /** What the mouse is over, if that is known. */
    private BuildSelection preview;
    /** What will be put down with the next click, or {@code null} if nothing has been picked up. */
    private BuildSelection carried;
    private Point carriedFrom;
    /** What still has to be asked once the mouse button is released, or {@code null}. */
    private Runnable question;
    /** Whether the user has been asked about digging a hole for what has been picked up. */
    private boolean diggingAllowed;
    /** The number of quarter turns, clockwise. */
    private int carriedTurns;
    /** Where it would be put down if the mouse is at 0,0. */
    private Highlight carriedHighlight;
    private HighlightImage carriedImage;
    /** Where the button was pressed and where the mouse is now, while the button is down. */
    private Point start, end;
    private Integer startHeight;
    /** Until when the status should not be replaced by what the mouse is over. */
    private long keepStatusUntil;
    private boolean dragged, handled;
    private volatile int search;
    private final MouseAdapter mouseListener = new MouseAdapter() {
        @Override
        public void mouseMoved(MouseEvent e) {
            hover(getView().viewToWorld(e.getX(), e.getY()));
        }

        @Override
        public void mouseExited(MouseEvent e) {
            hover(null);
        }
    };

    private static final String REASON_NOT_PULLED = "This only works for the surface of a world that was pulled from the server.";
    private static final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        final Thread thread = new Thread(runnable, "Build Preview");
        thread.setDaemon(true);
        return thread;
    });
    /** In milliseconds. */
    private static final int DRAG_INTERVAL = 40, STATUS_DURATION = 4000;
    private static final int MIN_DRAG_DISTANCE = 2, MAX_AREA_SIZE = 2048, LARGE_BLOCK_COUNT = 20_000, MIN_CELLAR_DEPTH = 2;
    private static final Logger logger = LoggerFactory.getLogger(EditBuilds.class);

    /**
     * What a highlight looks like on the map.
     */
    private static final class HighlightImage {
        HighlightImage(Highlight highlight) {
            x = highlight.x;
            y = highlight.y;
            if ((long) highlight.width * highlight.height > MAX_IMAGE_SIZE) {
                image = null;
                return;
            }
            image = new BufferedImage(highlight.width, highlight.height, BufferedImage.TYPE_BYTE_BINARY, (highlight.style == Highlight.Style.PROBLEM) ? PROBLEM_COLOURS : COLOURS);
            final byte[] value = new byte[1];
            for (int dy = 0; dy < highlight.height; dy++) {
                for (int dx = 0; dx < highlight.width; dx++) {
                    if (highlight.contains(x + dx, y + dy)) {
                        final boolean inside = highlight.contains(x + dx - 1, y + dy) && highlight.contains(x + dx + 1, y + dy) && highlight.contains(x + dx, y + dy - 1) && highlight.contains(x + dx, y + dy + 1);
                        value[0] = (byte) (inside ? 1 : 2);
                        image.getRaster().setDataElements(dx, dy, value);
                    }
                }
            }
        }

        void paint(Graphics2D g2, int dx, int dy) {
            if ((image != null) && g2.hitClip(x + dx, y + dy, image.getWidth(), image.getHeight())) {
                g2.drawImage(image, x + dx, y + dy, null);
            }
        }

        private final int x, y;
        private final BufferedImage image;

        private static final int MAX_IMAGE_SIZE = 16_000_000;
        /** Nothing, the inside and the edge. */
        private static final IndexColorModel COLOURS = createColours(0x5a40a0ff, 0xe0ffffff), PROBLEM_COLOURS = createColours(0x5aff4040, 0xe0ff4040);

        private static IndexColorModel createColours(int inside, int edge) {
            return new IndexColorModel(2, 4, new int[] {0, inside, edge, 0}, 0, true, -1, DataBuffer.TYPE_BYTE);
        }
    }
}
