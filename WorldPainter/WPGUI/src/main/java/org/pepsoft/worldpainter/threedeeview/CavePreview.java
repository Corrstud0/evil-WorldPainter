package org.pepsoft.worldpainter.threedeeview;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.*;
import org.pepsoft.worldpainter.exporting.LayerExporter;
import org.pepsoft.worldpainter.exporting.MinecraftWorld;
import org.pepsoft.worldpainter.exporting.SecondPassLayerExporter;
import org.pepsoft.worldpainter.layers.*;
import org.pepsoft.worldpainter.layers.exporters.CavesExporter;
import org.pepsoft.worldpainter.layers.exporters.ExporterSettings;
import org.pepsoft.worldpainter.layers.tunnel.TunnelLayer;
import org.pepsoft.worldpainter.layers.tunnel.TunnelLayerExporter;
import org.pepsoft.worldpainter.layers.tunnel.TunnelLayerHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.*;
import java.util.List;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static org.pepsoft.worldpainter.Constants.*;
import static org.pepsoft.worldpainter.exporting.SecondPassLayerExporter.Stage.CARVE;

/**
 * Makes the caves that will be there after exporting a dimension, by having the exporters carve them out of a world in
 * memory. Also remembers what takes a long time to determine. Thread safe.
 */
final class CavePreview {
    CavePreview(Dimension dimension) {
        this.dimension = new CaveDimension(dimension);
        platform = dimension.getWorld().getPlatform();
    }

    /**
     * Whether there will be, or may be, caves on a tile.
     */
    boolean hasCaves(int tileX, int tileY) {
        if (! getCaveLayers(tileX, tileY).isEmpty()) {
            return true;
        }
        // Tunnels stop at the edge of the layer, but are wide enough to stick out
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                if (getCaveLayers(tileX + dx, tileY + dy).contains(Caves.INSTANCE)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Carve out the caves of one tile.
     *
     * @param world Should consist of the terrain, and ignore what is changed outside the tile.
     */
    void carve(int tileX, int tileY, CaveWorld world) {
        final List<Layer> layers = new ArrayList<>(getCaveLayers(tileX, tileY));
        if ((! layers.contains(Caves.INSTANCE)) && hasCaves(tileX, tileY)) {
            layers.add(Caves.INSTANCE);
        }
        // The same order as during an export
        Collections.sort(layers);
        final Rectangle area = new Rectangle(tileX << TILE_SIZE_BITS, tileY << TILE_SIZE_BITS, TILE_SIZE, TILE_SIZE);
        for (Layer layer: layers) {
            // This takes a lot of time, and only the shape of these depends on it
            world.setDetailed(layer instanceof Caves);
            try {
                final LayerExporter exporter = createExporter(layer);
                if ((exporter instanceof SecondPassLayerExporter) && ((SecondPassLayerExporter) exporter).getStages().contains(CARVE)) {
                    ((SecondPassLayerExporter) exporter).carve(area, area, world);
                }
            } catch (RuntimeException e) {
                // Still show the others
                if (failedLayers.add(layer)) {
                    logger.error("Could not show the caves of layer {} in the 3D view", layer.getName(), e);
                }
            }
        }
    }

    /**
     * Forget what is known about a tile because it has been changed.
     *
     * @return The coordinates of the other tiles of which the caves may be different because of that.
     */
    Set<Point> tileChanged(Point coords) {
        final Set<Layer> layers = new HashSet<>(getCaveLayers(coords.x, coords.y));
        dimension.tiles.remove(coords);
        final List<?> oldStarts = caveStarts.remove(coords);
        layers.addAll(getCaveLayers(coords.x, coords.y));
        final Set<Point> affected = new HashSet<>();
        if (layers.contains(Caves.INSTANCE) || ((oldStarts != null) && (! oldStarts.isEmpty()))) {
            for (int dx = -CAVE_REACH; dx <= CAVE_REACH; dx++) {
                for (int dy = -CAVE_REACH; dy <= CAVE_REACH; dy++) {
                    affected.add(new Point(coords.x + dx, coords.y + dy));
                }
            }
        }
        for (Layer layer: new ArrayList<>(tunnelHelpers.keySet())) {
            // The distances to the edge may have changed. If the layer was removed completely it is no longer on the tile
            if (layers.contains(layer) || tunnelTiles.getOrDefault(layer, Collections.emptySet()).contains(coords)) {
                tunnelHelpers.remove(layer);
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        affected.add(new Point(coords.x + dx, coords.y + dy));
                    }
                }
            }
        }
        affected.remove(coords);
        return affected;
    }

    private LayerExporter createExporter(Layer layer) {
        final ExporterSettings settings = dimension.getLayerSettings(layer);
        if (layer instanceof Caves) {
            return new CavesExporter(dimension, platform, settings) {
                @Override
                protected List<CaveStart> getCaveStarts(Tile tile, int minZ, int maxZForWorld) {
                    final Point coords = new Point(tile.getX(), tile.getY());
                    @SuppressWarnings("unchecked") // Only these are put in it
                    List<CaveStart> starts = (List<CaveStart>) caveStarts.get(coords);
                    if (starts == null) {
                        starts = super.getCaveStarts(tile, minZ, maxZForWorld);
                        caveStarts.put(coords, starts);
                    }
                    return starts;
                }
            };
        } else if (layer instanceof TunnelLayer) {
            final TunnelLayerHelper helper = tunnelHelpers.computeIfAbsent(layer, key -> {
                final Set<Point> tiles = new HashSet<>();
                for (Tile tile: dimension.getOriginal().getTiles()) {
                    if (tile.hasLayer(layer)) {
                        tiles.add(new Point(tile.getX(), tile.getY()));
                    }
                }
                tunnelTiles.put(layer, tiles);
                return ((TunnelLayer) layer).getHelper(dimension.getOriginal());
            });
            return new TunnelLayerExporter(dimension, platform, (TunnelLayer) layer, helper);
        }
        return layer.getExporter(dimension, platform, settings);
    }

    /**
     * Get the layers that make caves on a tile.
     */
    private Set<Layer> getCaveLayers(int tileX, int tileY) {
        final Tile tile = dimension.getTile(new Point(tileX, tileY));
        if (tile == null) {
            return Collections.emptySet();
        }
        final Set<Layer> layers = new HashSet<>();
        for (Layer layer: tile.getLayers(dimension.getMinimumLayers())) {
            if (isCaveLayer(layer)) {
                layers.add(layer);
            }
        }
        return layers;
    }

    private static boolean isCaveLayer(Layer layer) {
        return (layer instanceof Caves) || (layer instanceof Caverns) || (layer instanceof Chasms)
                || ((layer instanceof TunnelLayer) && ((TunnelLayer) layer).isExport() && (((TunnelLayer) layer).getLayerMode() == TunnelLayer.LayerMode.CAVE));
    }

    /**
     * Whether there is anything on the map, or in the settings, that makes caves.
     */
    static boolean hasCaves(Dimension dimension) {
        for (Layer layer: dimension.getAllLayers(false)) {
            if (makesCaves(layer)) {
                return true;
            }
        }
        return dimension.getMinimumLayers().stream().anyMatch(CavePreview::isCaveLayer);
    }

    /**
     * Whether a layer makes caves, by itself or because of a layer it consists of.
     */
    static boolean makesCaves(Layer layer) {
        return isCaveLayer(layer) || containsCaveLayer(layer);
    }

    private static boolean containsCaveLayer(Layer layer) {
        return (layer instanceof CombinedLayer) && ((CombinedLayer) layer).isExport()
                && ((CombinedLayer) layer).getLayers().stream().anyMatch(part -> isCaveLayer(part) || containsCaveLayer(part));
    }

    private final CaveDimension dimension;
    private final Platform platform;
    /** Per tile the places where caves start. Caves can be over a hundred blocks long, so these are needed several times. */
    private final Map<Point, List<?>> caveStarts = new ConcurrentHashMap<>();
    /** These know how far every column is from the edge of the layer. */
    private final Map<Layer, TunnelLayerHelper> tunnelHelpers = new ConcurrentHashMap<>();
    private final Map<Layer, Set<Point>> tunnelTiles = new ConcurrentHashMap<>();
    private final Set<Layer> failedLayers = ConcurrentHashMap.newKeySet();

    /** In tiles. */
    private static final int CAVE_REACH = 2;
    private static final Logger logger = LoggerFactory.getLogger(CavePreview.class);

    interface CaveWorld extends MinecraftWorld {
        /**
         * Set whether the kind of stone below the surface matters.
         */
        void setDetailed(boolean detailed);
    }

    /**
     * A dimension in which combined layers with caves in them have been applied.
     */
    private static final class CaveDimension extends RODelegatingDimension<Tile> {
        CaveDimension(Dimension dimension) {
            super(dimension);
        }

        Dimension getOriginal() {
            return dimension;
        }

        @Override
        public Tile getTile(Point coords) {
            final Tile tile = dimension.getTile(coords);
            if ((tile == null) || tile.getLayers().stream().noneMatch(CavePreview::containsCaveLayer)) {
                return tile;
            }
            return tiles.computeIfAbsent(coords, key -> {
                final Tile copy = tile.transform(CoordinateTransform.NOOP);
                // Combined layers may themselves contain combined layers. Guard against infinite recursion
                for (int i = 0; i < 10; i++) {
                    boolean found = false;
                    for (Layer layer: new ArrayList<>(copy.getLayers())) {
                        if (containsCaveLayer(layer)) {
                            ((CombinedLayer) layer).apply(copy);
                            copy.clearLayerData(layer);
                            found = true;
                        }
                    }
                    if (! found) {
                        break;
                    }
                }
                return copy;
            });
        }

        @Override
        public int getLayerValueAt(Layer layer, int x, int y) {
            final Tile tile = getTile(new Point(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS));
            return (tile != null) ? tile.getLayerValue(layer, x & TILE_SIZE_MASK, y & TILE_SIZE_MASK) : layer.getDefaultValue();
        }

        /** The ones with combined layers. */
        final Map<Point, Tile> tiles = new ConcurrentHashMap<>();
    }
}
