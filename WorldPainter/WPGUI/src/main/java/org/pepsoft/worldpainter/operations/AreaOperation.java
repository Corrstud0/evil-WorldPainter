package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.WorldPainter;
import org.pepsoft.worldpainter.WorldPainterView;
import org.pepsoft.worldpainter.layers.Layer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.beans.PropertyChangeListener;
import java.beans.PropertyVetoException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static org.pepsoft.worldpainter.Constants.*;

/**
 * A tool that changes an area which it determines from the location of the mouse. Shows which area that is while the mouse
 * is moved over the map.
 */
abstract class AreaOperation extends MouseOrTabletOperation implements FilteredOperation, PreviewOperation {
    /**
     * @param hint What to show in the options when the mouse is not over the map.
     */
    AreaOperation(String name, String description, WorldPainter view, String statisticsKey, String iconName, String hint) {
        super(name, description, view, statisticsKey, iconName);
        this.hint = hint;
    }

    /**
     * Get what determines the area for a location, with the current settings. It will be used on another thread.
     */
    abstract Finder createFinder();

    /**
     * Describe what will be done with an area.
     */
    abstract String describe(ConnectedArea area);

    /**
     * Explain why there is no area at a location for which there is a tile.
     */
    abstract String getReason(Dimension dimension, int x, int y);

    /**
     * Whether the area is different for every location, as opposed to being the same for all locations in it.
     */
    boolean isDifferentPerColumn() {
        return false;
    }

    /**
     * Whether there is something to show when the mouse is not over the map, for instance points that have been chosen
     * before. If so, {@link Finder#findWithoutMouse} determines what.
     */
    boolean isShownWithoutMouse() {
        return false;
    }

    interface Finder {
        /**
         * @return The area, or {@code null} if there is none, or if it was cancelled.
         */
        ConnectedArea find(Dimension dimension, int x, int y, BooleanSupplier cancelled);

        /**
         * @return The area, or {@code null} if there is none, or if it was cancelled.
         */
        default ConnectedArea findWithoutMouse(Dimension dimension, BooleanSupplier cancelled) {
            return null;
        }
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
            lastLocation = location;
        }
        if ((location != null) || isShownWithoutMouse()) {
            updatePreview();
        } else {
            updateTimer.stop();
            clearPreview();
            setStatus(null);
        }
    }

    @Override
    public void addPreviewListener(Consumer<Highlight> previewListener) {
        previewListeners.add(previewListener);
        // Show it there as well
        updateSoon();
    }

    @Override
    public void removePreviewListener(Consumer<Highlight> previewListener) {
        previewListeners.remove(previewListener);
    }

    @Override
    protected void activate() throws PropertyVetoException {
        super.activate();
        getView().addMouseListener(mouseListener);
        getView().addMouseMotionListener(mouseListener);
        getView().addPropertyChangeListener("dimension", dimensionListener);
        setStatus(null);
    }

    @Override
    protected void deactivate() {
        getView().removePropertyChangeListener("dimension", dimensionListener);
        getView().removeMouseMotionListener(mouseListener);
        getView().removeMouseListener(mouseListener);
        location = null;
        updateTimer.stop();
        clearPreview();
        super.deactivate();
    }

    final void setStatus(String status) {
        statusText.setText((status != null) ? status : getHint());
    }

    /** Get what to show when there is nothing to say about an area. */
    String getHint() {
        return hint;
    }

    /**
     * Update the preview after a short while, in case more changes follow.
     */
    final void updateSoon() {
        previewStale = true;
        if ((location != null) || isShownWithoutMouse()) {
            updateTimer.restart();
        } else if (preview != null) {
            clearPreview();
        }
    }

    /**
     * Show what is connected to the current location. That is determined in the background because it can take a while.
     */
    private void updatePreview() {
        final Dimension dimension = getDimension();
        final Point location = this.location;
        if ((dimension == null) || ((location == null) && (! isShownWithoutMouse()))) {
            clearPreview();
            return;
        } else if ((preview != null) && (! previewStale) && (previewDimension == dimension) && ((isDifferentPerColumn() || (location == null)) ? Objects.equals(location, previewLocation) : preview.contains(location.x, location.y))) {
            // Still the same area
            return;
        }
        final int currentSearch = ++search;
        final Finder finder = createFinder();
        final boolean createHighlight = ! previewListeners.isEmpty();
        final Point highlightLocation = lastLocation;
        previewStale = false;
        executor.execute(() -> {
            if (search != currentSearch) {
                return;
            }
            try {
                final BooleanSupplier cancelled = () -> search != currentSearch;
                final ConnectedArea area = (location != null) ? finder.find(dimension, location.x, location.y, cancelled) : finder.findWithoutMouse(dimension, cancelled);
                final List<PreviewTile> images = new ArrayList<>();
                if (area != null) {
                    for (ConnectedArea.Part part: area.getParts()) {
                        if (search != currentSearch) {
                            return;
                        }
                        images.add(new PreviewTile(area, part));
                    }
                }
                final Highlight highlight = (createHighlight && (area != null) && (area.getCount() > 0) && (highlightLocation != null)) ? area.createHighlight(highlightLocation) : null;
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
        previewListeners.forEach(listener -> listener.accept(highlight));
        preview = area;
        previewLocation = location;
        previewDimension = dimension;
        if (area == null) {
            mapView.setHighlight(null);
            setStatus(((location != null) && dimension.isTilePresent(location.x >> TILE_SIZE_BITS, location.y >> TILE_SIZE_BITS)) ? getReason(dimension, location.x, location.y) : null);
            return;
        }
        for (ConnectedArea.Part part: area.getParts()) {
            final Tile tile = dimension.getTile(part.x, part.y);
            if (tile != null) {
                tile.addListener(tileListener);
                listenedTiles.add(tile);
            }
        }
        mapView.setHighlight(g2 -> {
            images.forEach(image -> image.paint(g2));
            area.paint(g2);
        });
        setStatus(describe(area));
    }

    private void clearPreview() {
        search++;
        removeListeners();
        preview = null;
        previewDimension = null;
        mapView.setHighlight(null);
        previewListeners.forEach(listener -> listener.accept(null));
    }

    private void removeListeners() {
        listenedTiles.forEach(tile -> tile.removeListener(tileListener));
        listenedTiles.clear();
    }

    final JTextArea statusText = new StatusText(3);
    private final String hint;
    private WorldPainter mapView;
    private Filter filter;
    private final List<Consumer<Highlight>> previewListeners = new ArrayList<>();
    /** The location of the mouse on the map, or {@code null} if it isn't there. */
    private Point location;
    /** The last location of the mouse on the map. */
    private Point lastLocation;
    private ConnectedArea preview;
    private Point previewLocation;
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
    /** What is shown is not valid for another map. */
    private final PropertyChangeListener dimensionListener = event -> {
        clearPreview();
        updateSoon();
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
                SwingUtilities.invokeLater(AreaOperation.this::updateSoon);
            }
        }
    };

    private static final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        final Thread thread = new Thread(runnable, "Area Preview");
        thread.setDaemon(true);
        return thread;
    });
    /** In milliseconds. */
    private static final int UPDATE_DELAY = 100;
    private static final Logger logger = LoggerFactory.getLogger(AreaOperation.class);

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
