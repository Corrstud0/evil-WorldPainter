package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.WorldPainter;
import org.pepsoft.worldpainter.WorldPainterView;
import org.pepsoft.worldpainter.layers.Layer;
import org.pepsoft.worldpainter.layers.ReadOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.beans.PropertyVetoException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import static org.pepsoft.util.swing.MessageUtils.showWarning;
import static org.pepsoft.worldpainter.App.INT_NUMBER_FORMAT;
import static org.pepsoft.worldpainter.Constants.*;

/**
 * Raises or lowers everything that is connected to a column at about the same height, with straight edges. Shows which area
 * that is while the mouse is moved over the map.
 */
public class Extrude extends MouseOrTabletOperation implements FilteredOperation, PreviewOperation {
    public Extrude(WorldPainter view) {
        super("Extrude", "Raise or lower a connected area at the same height as a whole", view, "operation.extrude", "extrude");
    }

    @Override
    public void setView(WorldPainterView view) {
        super.setView(view);
        mapView = (WorldPainter) view;
    }

    @Override
    public Filter getFilter() {
        return filter;
    }

    @Override
    public void setFilter(Filter filter) {
        this.filter = filter;
        updateSoon();
    }

    // PreviewOperation

    @Override
    public void hover(Point location) {
        if (! isActive()) {
            return;
        }
        this.location = location;
        if (location != null) {
            updatePreview();
        } else {
            updateTimer.stop();
            clearPreview();
            setStatus(null);
        }
    }

    @Override
    public void setPreviewListener(Consumer<Highlight> previewListener) {
        this.previewListener = previewListener;
        // Show it there as well
        updateSoon();
    }

    @Override
    public JPanel getOptionsPanel() {
        return optionsPanel;
    }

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
        location = null;
        updateTimer.stop();
        clearPreview();
        super.deactivate();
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
            final ConnectedArea area = ConnectedArea.find(dimension, centreX, centreY, getMaxStep(), sameGroundCheckBox.isSelected(), filter, MAX_COLUMNS, () -> false);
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
        return changed;
    }

    private int getDistance() {
        return (Integer) distanceSpinner.getValue();
    }

    private int getMaxStep() {
        return (Integer) stepSpinner.getValue();
    }

    /**
     * Explain why there is no area at a location.
     */
    private static String getReason(Dimension dimension, int x, int y) {
        if (! dimension.isTilePresent(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS)) {
            return null;
        }
        return dimension.getBitLayerValueAt(ReadOnly.INSTANCE, x, y) ? "This chunk is locked. Remove the Read Only layer to change it." : "Nothing can be moved here with these settings.";
    }

    private void setStatus(String status) {
        statusText.setText((status != null) ? status : "Move the mouse over the map to see what will be moved.");
    }

    /**
     * Update the preview after a short while, in case more changes follow.
     */
    private void updateSoon() {
        if (location != null) {
            previewStale = true;
            updateTimer.restart();
        }
    }

    /**
     * Show what is connected to the current location. That is determined in the background because it can take a while.
     */
    private void updatePreview() {
        final Dimension dimension = getDimension();
        final Point location = this.location;
        if ((dimension == null) || (location == null)) {
            clearPreview();
            return;
        } else if ((preview != null) && (! previewStale) && (previewDimension == dimension) && preview.contains(location.x, location.y)) {
            // Still the same area
            return;
        }
        final int currentSearch = ++search, maxStep = getMaxStep();
        final boolean sameGround = sameGroundCheckBox.isSelected();
        final Filter filter = this.filter;
        final boolean createHighlight = previewListener != null;
        previewStale = false;
        executor.execute(() -> {
            if (search != currentSearch) {
                return;
            }
            try {
                final ConnectedArea area = ConnectedArea.find(dimension, location.x, location.y, maxStep, sameGround, filter, MAX_COLUMNS, () -> search != currentSearch);
                final List<PreviewTile> images = new ArrayList<>();
                if (area != null) {
                    for (ConnectedArea.Part part: area.getParts()) {
                        if (search != currentSearch) {
                            return;
                        }
                        images.add(new PreviewTile(area, part));
                    }
                }
                final Highlight highlight = (createHighlight && (area != null)) ? area.createHighlight(location) : null;
                SwingUtilities.invokeLater(() -> {
                    if (search == currentSearch) {
                        showPreview(dimension, location, area, images, highlight);
                    }
                });
            } catch (RuntimeException e) {
                // Most likely the user changed the map in the meantime, in which case it will be tried again
                logger.debug("Could not determine what is connected", e);
            }
        });
    }

    private void showPreview(Dimension dimension, Point location, ConnectedArea area, List<PreviewTile> images, Highlight highlight) {
        removeListeners();
        if (previewListener != null) {
            previewListener.accept(highlight);
        }
        preview = area;
        previewDimension = dimension;
        if (area == null) {
            mapView.setHighlight(null);
            setStatus(getReason(dimension, location.x, location.y));
            return;
        }
        for (ConnectedArea.Part part: area.getParts()) {
            final Tile tile = dimension.getTile(part.x, part.y);
            if (tile != null) {
                tile.addListener(tileListener);
                listenedTiles.add(tile);
            }
        }
        mapView.setHighlight(g2 -> images.forEach(image -> image.paint(g2)));
        setStatus(area.isComplete() ? (INT_NUMBER_FORMAT.format(area.getCount()) + ((area.getCount() == 1) ? " column" : " columns") + " will be moved.")
                : ("Too large: more than " + INT_NUMBER_FORMAT.format(MAX_COLUMNS) + " columns. Mark a part with Edit Selection and tick \"Inside the selection\"."));
    }

    private void clearPreview() {
        search++;
        removeListeners();
        preview = null;
        previewDimension = null;
        mapView.setHighlight(null);
        if (previewListener != null) {
            previewListener.accept(null);
        }
    }

    private void removeListeners() {
        listenedTiles.forEach(tile -> tile.removeListener(tileListener));
        listenedTiles.clear();
    }

    private final JSpinner distanceSpinner = new JSpinner(new SpinnerNumberModel(5, 1, 4096, 1)), stepSpinner = new JSpinner(new SpinnerNumberModel(0, 0, 64, 1));
    private final JCheckBox sameGroundCheckBox = new JCheckBox("Only the same type of ground");
    /** Has a fixed size, so that the panel does not change size when the text does. */
    private final JTextArea statusText = new JTextArea(3, 1);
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
            statusText.setEditable(false);
            statusText.setFocusable(false);
            statusText.setOpaque(false);
            statusText.setBorder(null);
            statusText.setLineWrap(true);
            statusText.setWrapStyleWord(true);
            statusText.setFont(sameGroundCheckBox.getFont());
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
    private WorldPainter mapView;
    private Filter filter;
    private Consumer<Highlight> previewListener;
    /** The location of the mouse on the map, or {@code null} if it isn't there. */
    private Point location;
    private ConnectedArea preview;
    private Dimension previewDimension;
    private boolean previewStale;
    private volatile int search;
    private final List<Tile> listenedTiles = new ArrayList<>();
    private final Timer updateTimer = new Timer(UPDATE_DELAY, e -> updatePreview());
    {
        updateTimer.setRepeats(false);
    }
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
    private final Tile.Listener tileListener = new Tile.Listener() {
        @Override public void heightMapChanged(Tile tile) {changed();}
        @Override public void terrainChanged(Tile tile) {changed();}
        @Override public void waterLevelChanged(Tile tile) {}
        @Override public void layerDataChanged(Tile tile, Set<Layer> changedLayers) {changed();}
        @Override public void allBitLayerDataChanged(Tile tile) {changed();}
        @Override public void allNonBitlayerDataChanged(Tile tile) {changed();}
        @Override public void seedsChanged(Tile tile) {}

        private void changed() {
            if (SwingUtilities.isEventDispatchThread()) {
                updateSoon();
            } else {
                SwingUtilities.invokeLater(Extrude.this::updateSoon);
            }
        }
    };

    private static final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        final Thread thread = new Thread(runnable, "Extrude Preview");
        thread.setDaemon(true);
        return thread;
    });
    /** Limits the time that it takes, and the memory that is needed to undo it. */
    static final int MAX_COLUMNS = 10_000_000;
    /** In milliseconds. */
    private static final int UPDATE_DELAY = 100;
    private static final Logger logger = LoggerFactory.getLogger(Extrude.class);

    /**
     * The highlight for one tile. Has only two bits per column, because there can be hundreds of them.
     */
    private static final class PreviewTile {
        PreviewTile(ConnectedArea area, ConnectedArea.Part part) {
            x = part.x << TILE_SIZE_BITS;
            y = part.y << TILE_SIZE_BITS;
            image = new BufferedImage(TILE_SIZE, TILE_SIZE, BufferedImage.TYPE_BYTE_BINARY, area.isComplete() ? COLOURS : TOO_LARGE_COLOURS);
            final byte[] row = new byte[1];
            for (int i = part.columns.nextSetBit(0); i >= 0; i = part.columns.nextSetBit(i + 1)) {
                final int columnX = i & TILE_SIZE_MASK, columnY = i >> TILE_SIZE_BITS;
                row[0] = (byte) (area.isEdge(part, columnX, columnY) ? 2 : 1);
                image.getRaster().setDataElements(columnX, columnY, row);
            }
        }

        void paint(Graphics2D g2) {
            if (g2.hitClip(x, y, TILE_SIZE, TILE_SIZE)) {
                g2.drawImage(image, x, y, null);
            }
        }

        private final int x, y;
        private final BufferedImage image;

        /** Nothing, the inside and the edge. */
        private static final IndexColorModel COLOURS = createColours(0x5a40a0ff, 0xe0ffffff), TOO_LARGE_COLOURS = createColours(0x5aff4040, 0xe0ff4040);

        private static IndexColorModel createColours(int inside, int edge) {
            return new IndexColorModel(2, 4, new int[] {0, inside, edge, 0}, 0, true, -1, java.awt.image.DataBuffer.TYPE_BYTE);
        }
    }
}
