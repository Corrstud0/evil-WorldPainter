package org.pepsoft.worldpainter.threedeeview;

import org.pepsoft.minecraft.Chunk;
import org.pepsoft.minecraft.Entity;
import org.pepsoft.minecraft.Material;
import org.pepsoft.minecraft.TileEntity;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.*;
import org.pepsoft.worldpainter.exporting.FirstPassLayerExporter;
import org.pepsoft.worldpainter.exporting.LayerExporter;
import org.pepsoft.worldpainter.exporting.MinecraftWorld;
import org.pepsoft.worldpainter.exporting.SecondPassLayerExporter;
import org.pepsoft.worldpainter.exporting.VirtualChunk;
import org.pepsoft.worldpainter.layers.*;
import org.pepsoft.worldpainter.layers.groundcover.GroundCoverLayer;
import org.pepsoft.worldpainter.layers.plants.PlantLayer;
import org.pepsoft.worldpainter.objects.WPObject;
import org.pepsoft.worldpainter.sync.Builds;
import org.pepsoft.worldpainter.sync.ExistingMap;
import org.pepsoft.worldpainter.threedeeview.Tile3DRenderer.LayerVisibilityMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.*;
import java.util.List;
import java.util.*;

import static org.pepsoft.minecraft.Constants.*;
import static org.pepsoft.minecraft.Material.*;
import static org.pepsoft.worldpainter.Constants.*;
import static org.pepsoft.worldpainter.exporting.SecondPassLayerExporter.Stage.ADD_FEATURES;
import static org.pepsoft.worldpainter.threedeeview.Tile3DRenderer.DEFAULT_HIDDEN_LAYERS;

/**
 * The blocks of the trees, plants and custom objects that are placed on one tile. They may extend over the adjacent
 * tiles. Immutable.
 */
final class TileObjects {
    private TileObjects(long[][] parts) {
        this(parts, null, null, null);
    }

    private TileObjects(long[][] parts, int[] caveOffsets, int[] caves, Openings openings) {
        this.parts = parts;
        this.openings = openings;
        this.caveOffsets = caveOffsets;
        this.caves = caves;
    }

    /**
     * Get the blocks which are on this tile or one of the tiles around it.
     *
     * @param dx The X offset of the requested tile from this one, from -1 to 1.
     * @param dy The Y offset of the requested tile from this one, from -1 to 1.
     * @return The blocks, encoded with {@link #encode(int, int, int)} and in ascending order, or {@code null} if there
     * are none.
     */
    long[] getBlocks(int dx, int dy) {
        return parts[(dx + 1) + (dy + 1) * 3];
    }

    /**
     * @param index The index of the column in the tile.
     * @param level The height above the bottom of the world.
     * @param block The number of the material in the palette and the brightness of the block.
     */
    private static long encode(int index, int level, int block) {
        return ((long) index << 48) | ((long) level << 32) | (block & 0xffffffffL);
    }

    static int getIndex(long encodedBlock) {
        return (int) (encodedBlock >> 48);
    }

    static int getLevel(long encodedBlock) {
        return (int) (encodedBlock >> 32) & 0xffff;
    }

    /** Get the number of the material in the palette. */
    static int getMaterialId(long encodedBlock) {
        return (int) (encodedBlock >> 8) & 0xffff;
    }

    /** Get the brightness out of 256. It may be higher than that. */
    static int getBrightness(long encodedBlock) {
        return ((int) encodedBlock & 0xff) + LOWEST_BRIGHTNESS;
    }

    /**
     * Whether a layer consists of objects which are shown by this class.
     */
    static boolean isObjectLayer(Layer layer) {
        if (layer instanceof CombinedLayer) {
            return ((CombinedLayer) layer).isExport() && ((CombinedLayer) layer).getLayers().stream().anyMatch(TileObjects::isObjectLayer);
        }
        return (layer instanceof TreeLayer)
                || (((layer instanceof Bo2Layer) || (layer instanceof PlantLayer) || (layer instanceof GroundCoverLayer)) && ((CustomLayer) layer).isExport());
    }

    /**
     * Get the approximate number of bytes that is needed to show the objects.
     */
    long getMemoryUse() {
        long blockCount = 0;
        for (long[] part: parts) {
            if (part != null) {
                blockCount += part.length;
            }
        }
        // Includes the version in TerrainTile, in which there may be gaps between the blocks
        return blockCount * 18 + TILE_SIZE * TILE_SIZE * 10 + ((caves != null) ? ((caveOffsets.length + caves.length) * 4L) : 0) + ((openings != null) ? (TILE_SIZE * TILE_SIZE * 4L) : 0);
    }

    private final long[][] parts;
    /** Offset in {@link #caves} per column of this tile, or -1. {@code null} if there are none. */
    final int[] caveOffsets;
    /**
     * The open spaces below the surface. Per column the number of them, and then from top to bottom the lowest and
     * highest level (16 bits each) and the numbers in the palette of the materials below and above it (16 bits each, zero
     * if there is nothing).
     */
    final int[] caves;

    /** Where caves reach the surface, or {@code null} if there are no such places. */
    final Openings openings;

    /**
     * The columns of which the surface will be removed by a cave.
     */
    static final class Openings {
        final BitSet columns = new BitSet(TILE_SIZE * TILE_SIZE);
        /** The columns from which the water above the surface disappears too. */
        final BitSet dry = new BitSet(TILE_SIZE * TILE_SIZE);
        /** Per column the level of the highest block that remains, and the number of its material in the palette. */
        final short[] tops = new short[TILE_SIZE * TILE_SIZE], materials = new short[TILE_SIZE * TILE_SIZE];
    }

    static final TileObjects EMPTY = new TileObjects(new long[9][]);

    private static final int LOWEST_BRIGHTNESS = 100;

    /**
     * Creates {@link TileObjects}, by having the exporters place the objects in memory, so that they are the same ones
     * that will be exported. Not thread safe.
     */
    static final class Builder {
        /**
         * @param builds      What has been moved, copied or deleted of what was on the server.
         * @param cavePreview Makes the caves that will be exported, or {@code null} to not show those.
         */
        Builder(Dimension dimension, Builds builds, CavePreview cavePreview, BlockPalette palette, LayerVisibilityMode layerVisibility, Set<Layer> hiddenLayers) {
            this.builds = builds;
            this.cavePreview = cavePreview;
            this.dimension = new TileDimension(dimension);
            this.palette = palette;
            this.layerVisibility = layerVisibility;
            this.hiddenLayers = (layerVisibility == LayerVisibilityMode.SYNC) ? hiddenLayers : DEFAULT_HIDDEN_LAYERS;
            platform = dimension.getWorld().getPlatform();
            minHeight = dimension.getMinHeight();
            maxHeight = dimension.getMaxHeight();
            // This only exists for the surface
            existingMap = dimension.getAnchor().equals(Dimension.Anchor.NORMAL_DETAIL) ? ExistingMap.get(dimension.getWorld()) : null;
            final Configuration config = Configuration.getInstance();
            showExistingPlants = (config == null) || config.isThreeDeeExistingPlants();
            showExistingBuildings = (config == null) || config.isThreeDeeExistingBuildings();
            showExistingCaves = (config == null) || config.isThreeDeeExistingCaveShapes();
        }

        TileObjects build(Tile currentTile) {
            // Including the holes in which something stands that was moved or copied
            final Tile originalTile = builds.getShownTile(dimension.getOriginal(), currentTile);
            if (layerVisibility == LayerVisibilityMode.NONE) {
                if (existingMap == null) {
                    return addCaves(originalTile, EMPTY);
                }
                final World world = new World(originalTile);
                placeExistingObjects(originalTile, world);
                return addCaves(originalTile, world.getObjects());
            }
            final Set<Layer> layers = new HashSet<>(originalTile.getLayers(dimension.getMinimumLayers()));
            final Tile tile = applyCombinedLayers(originalTile, layers);
            layers.removeIf(layer -> hiddenLayers.contains(layer) || ((! isObjectLayer(layer)) && (! (layer instanceof Frost))));
            dimension.setTile(tile);
            try {
                final World world = new World(tile);
                placeSurfaceObjects(tile, world);
                placeExistingObjects(tile, world);
                final Rectangle area = new Rectangle(tile.getX() << TILE_SIZE_BITS, tile.getY() << TILE_SIZE_BITS, TILE_SIZE, TILE_SIZE);
                final List<Layer> sortedLayers = new ArrayList<>(layers);
                Collections.sort(sortedLayers);
                // Ground cover is placed first during an export, and other objects are placed on or through it
                sortedLayers.sort(Comparator.comparing(layer -> ! (layer instanceof GroundCoverLayer)));
                for (Layer layer: sortedLayers) {
                    try {
                        placeLayer(layer, area, world);
                    } catch (RuntimeException e) {
                        // Don't let one bad object hide all the others
                        if (failedLayers.add(layer)) {
                            logger.error("Could not show layer {} in the 3D view", layer.getName(), e);
                        }
                    }
                }
                return addCaves(tile, world.getObjects());
            } finally {
                dimension.setTile(null);
            }
        }

        /**
         * Only get the caves and overhangs, which take up much less memory than everything else.
         */
        TileObjects buildCaves(Tile tile) {
            return addCaves(tile, EMPTY);
        }

        /**
         * Add the caves and overhangs that were on the server from which the world was pulled, and the ones that will be
         * made when it is exported.
         */
        private TileObjects addCaves(Tile tile, TileObjects objects) {
            // Per column, from top to bottom: the lowest and highest level and the materials below and above it
            final List<int[]>[] spaces = createLists();
            if ((existingMap != null) && showExistingCaves) {
                existingMap.visitCaves(dimension, tile.getX(), tile.getY(), (index, low, high, ceiling, floor) -> {
                    if (! isMissing(tile, index & TILE_SIZE_MASK, index >> TILE_SIZE_BITS)) {
                        add(spaces, index, new int[] {low, high, (floor != null) ? palette.getId(floor) : 0, (ceiling != null) ? palette.getId(ceiling) : 0});
                    }
                });
            }
            Openings openings = null;
            if ((cavePreview != null) && cavePreview.hasCaves(tile.getX(), tile.getY())) {
                final CavedWorld world = new CavedWorld(dimension.getOriginal().getTile(tile.getX(), tile.getY()));
                cavePreview.carve(tile.getX(), tile.getY(), world);
                openings = world.collect(spaces);
            }
            final int[] offsets = new int[TILE_SIZE * TILE_SIZE];
            Arrays.fill(offsets, -1);
            int[] caves = new int[1024];
            int length = 0;
            for (int index = 0; index < offsets.length; index++) {
                if (spaces[index] == null) {
                    continue;
                }
                offsets[index] = length;
                if (length + 1 + spaces[index].size() * 2 > caves.length) {
                    caves = Arrays.copyOf(caves, Math.max(caves.length * 2, length + 1 + spaces[index].size() * 2));
                }
                caves[length++] = spaces[index].size();
                for (int[] space: spaces[index]) {
                    caves[length++] = (space[0] & 0xffff) | (space[1] << 16);
                    caves[length++] = space[2] | (space[3] << 16);
                }
            }
            if ((length == 0) && (openings == null)) {
                return objects;
            }
            long[][] parts = objects.parts;
            if ((openings != null) && (parts[4] != null)) {
                // Plants can't grow where the ground is gone
                final BitSet columns = openings.columns;
                parts = parts.clone();
                parts[4] = Arrays.stream(parts[4]).filter(block -> {
                    final int shape = palette.getBlock(getMaterialId(block)) >>> 24;
                    return ! (columns.get(getIndex(block)) && BlockShapes.isPlant(shape));
                }).toArray();
            }
            return new TileObjects(parts, (length > 0) ? offsets : null, (length > 0) ? Arrays.copyOf(caves, length) : null, openings);
        }

        @SuppressWarnings("unchecked") // Generic arrays can't be created directly
        private static List<int[]>[] createLists() {
            return (List<int[]>[]) new List<?>[TILE_SIZE * TILE_SIZE];
        }

        /**
         * Add an open space to those of a column, combining it with the ones that it touches.
         */
        private static void add(List<int[]>[] spaces, int index, int[] space) {
            if (spaces[index] == null) {
                spaces[index] = new ArrayList<>(2);
            }
            final List<int[]> column = spaces[index];
            int i = 0;
            while ((i < column.size()) && (column.get(i)[0] > space[1] + 1)) {
                i++;
            }
            while ((i < column.size()) && (column.get(i)[1] >= space[0] - 1)) {
                final int[] other = column.remove(i);
                space = new int[] {Math.min(space[0], other[0]), Math.max(space[1], other[1]), (other[0] < space[0]) ? other[2] : space[2], (other[1] > space[1]) ? other[3] : space[3]};
            }
            column.add(i, space);
        }

        /**
         * Replace combined layers with their constituent layers, on a copy of the tile.
         */
        private Tile applyCombinedLayers(Tile tile, Set<Layer> layers) {
            Tile copy = null;
            // Combined layers may themselves contain combined layers. Guard against infinite recursion
            for (int i = 0; i < 10; i++) {
                boolean found = false;
                for (Layer layer: new ArrayList<>(layers)) {
                    if (layer instanceof CombinedLayer) {
                        layers.remove(layer);
                        if (isObjectLayer(layer) && (! hiddenLayers.contains(layer))) {
                            if (copy == null) {
                                copy = tile.transform(CoordinateTransform.NOOP);
                            }
                            layers.addAll(((CombinedLayer) layer).apply(copy));
                            found = true;
                        }
                    }
                }
                if (! found) {
                    break;
                }
            }
            return (copy != null) ? copy : tile;
        }

        private void placeLayer(Layer layer, Rectangle area, World world) {
            if ((layer instanceof Frost) && world.isEmpty()) {
                // The snow on the ground is already part of the terrain
                return;
            }
            final LayerExporter exporter = layer.getExporter(dimension, platform, dimension.getLayerSettings(layer));
            if (layer instanceof GroundCoverLayer) {
                final Tile tile = dimension.getTile(new Point(area.x >> TILE_SIZE_BITS, area.y >> TILE_SIZE_BITS));
                for (int x = 0; x < TILE_SIZE; x += 16) {
                    for (int y = 0; y < TILE_SIZE; y += 16) {
                        ((FirstPassLayerExporter) exporter).render(tile, new VirtualChunk(world, (area.x + x) >> 4, (area.y + y) >> 4));
                    }
                }
                return;
            }
            world.setIgnoreSnowOnGround(layer instanceof Frost);
            if ((exporter instanceof SecondPassLayerExporter) && ((SecondPassLayerExporter) exporter).getStages().contains(ADD_FEATURES)) {
                // The object provider of a custom object layer contains a random generator which is not thread safe
                final Object mutex = ((layer instanceof Bo2Layer) && (((Bo2Layer) layer).getObjectProvider() != null)) ? ((Bo2Layer) layer).getObjectProvider() : this;
                synchronized (mutex) {
                    // Every object belongs to the tile it starts on, so don't let the exporter hold back objects that
                    // extend over the edge
                    if (layer instanceof Bo2Layer) {
                        ((SecondPassLayerExporter) exporter).addFeatures(area, EVERYWHERE, world);
                    } else {
                        ((SecondPassLayerExporter) exporter).addFeatures(area, area, world);
                    }
                }
            }
        }

        /**
         * Place the plants which are part of the terrain types.
         */
        private void placeSurfaceObjects(Tile tile, World world) {
            final long seed = dimension.getSeed();
            for (int x = 0; x < TILE_SIZE; x++) {
                for (int y = 0; y < TILE_SIZE; y++) {
                    if (isMissing(tile, x, y)) {
                        continue;
                    }
                    final int height = tile.getIntHeight(x, y), waterDepth = Math.max(tile.getWaterLevel(x, y) - height, 0);
                    if ((waterDepth > 0) && tile.getBitLayerValue(FloodWithLava.INSTANCE, x, y)) {
                        continue;
                    }
                    final int worldX = (tile.getX() << TILE_SIZE_BITS) | x, worldY = (tile.getY() << TILE_SIZE_BITS) | y;
                    final WPObject object = tile.getTerrain(x, y).getSurfaceObject(platform, seed, worldX, worldY, waterDepth);
                    if (object != null) {
                        final int objectHeight = object.getDimensions().z;
                        for (int z = 0; z < objectHeight; z++) {
                            if (object.getMask(0, 0, z)) {
                                world.setMaterialAt(worldX, worldY, height + 1 + z, object.getMaterial(0, 0, z));
                            }
                        }
                    }
                }
            }
        }

        /**
         * Place what was on the server from which the world was pulled.
         */
        private void placeExistingObjects(Tile tile, World world) {
            if ((existingMap != null) && (showExistingPlants || showExistingBuildings)) {
                existingMap.visitObjects(dimension.getOriginal(), builds, tile.getX(), tile.getY(), showExistingPlants, showExistingBuildings, world::setMaterialAt);
            }
        }

        private static boolean isMissing(Tile tile, int x, int y) {
            return tile.getBitLayerValue(org.pepsoft.worldpainter.layers.Void.INSTANCE, x, y)
                    || tile.getBitLayerValue(NotPresent.INSTANCE, x, y)
                    || tile.getBitLayerValue(NotPresentBlock.INSTANCE, x, y);
        }

        /**
         * Get the block to store for a material, consisting of its number in the palette and its brightness, or zero if it
         * is not shown.
         */
        private int getBlock(Material material, int x, int y, int z) {
            if (material != lastMaterial) {
                lastId = palette.getId(material);
                lastShape = palette.getBlock(lastId) >>> 24;
                lastMaterial = material;
            }
            if (lastShape == 0) {
                return 0;
            }
            int brightness = 256;
            if ((lastShape == BlockShapes.LEAVES) || (lastShape == BlockShapes.PLANT)) {
                // Vary the brightness a little so that individual blocks can be distinguished
                int hash = x * 0x1f1f1f1f ^ y * 0x5f356495 ^ z * 0x2c9277b5;
                hash = (hash ^ (hash >>> 15)) * 0x2c1b3c6d;
                brightness = 224 + ((hash >>> 16) & 0x3f);
            }
            return (lastId << 8) | (brightness - LOWEST_BRIGHTNESS);
        }

        private final TileDimension dimension;
        private final LayerVisibilityMode layerVisibility;
        private final Set<Layer> hiddenLayers;
        private final Platform platform;
        private final int minHeight, maxHeight;
        private final ExistingMap existingMap;
        private final Builds builds;
        private final CavePreview cavePreview;
        private final boolean showExistingPlants, showExistingBuildings, showExistingCaves;
        private final BlockPalette palette;
        private Material lastMaterial;
        private int lastId, lastShape;
        private final Set<Layer> failedLayers = new HashSet<>();

        private static final Rectangle EVERYWHERE = new Rectangle(-0x20000000, -0x20000000, 0x40000000, 0x40000000);
        private static final Logger logger = LoggerFactory.getLogger(TileObjects.class);

        /**
         * A dimension in which one tile can be substituted.
         */
        private static final class TileDimension extends RODelegatingDimension<Tile> {
            TileDimension(Dimension dimension) {
                super(dimension);
            }

            void setTile(Tile tile) {
                this.tile = tile;
            }

            Dimension getOriginal() {
                return dimension;
            }

            @Override
            public Tile getTile(Point coords) {
                return ((tile != null) && (tile.getX() == coords.x) && (tile.getY() == coords.y)) ? tile : dimension.getTile(coords);
            }

            @Override
            public int getLayerValueAt(Layer layer, int x, int y) {
                return isOnTile(x, y) ? tile.getLayerValue(layer, x & TILE_SIZE_MASK, y & TILE_SIZE_MASK) : super.getLayerValueAt(layer, x, y);
            }

            @Override
            public boolean getBitLayerValueAt(Layer layer, int x, int y) {
                return isOnTile(x, y) ? tile.getBitLayerValue(layer, x & TILE_SIZE_MASK, y & TILE_SIZE_MASK) : super.getBitLayerValueAt(layer, x, y);
            }

            private boolean isOnTile(int x, int y) {
                return (tile != null) && ((x >> TILE_SIZE_BITS) == tile.getX()) && ((y >> TILE_SIZE_BITS) == tile.getY());
            }

            private Tile tile;
        }

        /**
         * The levels of the surface of a tile, per column.
         */
        private static final class Surface {
            Surface(Tile tile) {
                for (int y = 0; y < TILE_SIZE; y++) {
                    for (int x = 0; x < TILE_SIZE; x++) {
                        final int index = x | (y << TILE_SIZE_BITS);
                        terrain[index] = tile.getIntHeight(x, y);
                        highest[index] = isMissing(tile, x, y) ? Integer.MIN_VALUE : Math.max(terrain[index], tile.getWaterLevel(x, y));
                    }
                }
            }

            /** The level of the terrain, and that of the highest block of terrain or fluid, if any. */
            final int[] terrain = new int[TILE_SIZE * TILE_SIZE], highest = new int[TILE_SIZE * TILE_SIZE];
        }

        /**
         * A world which consists of the terrain, and records the blocks that are placed in it.
         */
        private class World implements MinecraftWorld {
            World(Tile tile) {
                tileX = tile.getX();
                tileY = tile.getY();
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        tiles[(dx + 1) + (dy + 1) * 3] = ((dx == 0) && (dy == 0)) ? tile : builds.getShownTile(dimension.getOriginal(), dimension.getTile(new Point(tileX + dx, tileY + dy)));
                    }
                }
            }

            boolean isEmpty() {
                return chunks.isEmpty();
            }

            /**
             * Set whether to ignore snow that is placed on the ground, because it is already part of the terrain.
             */
            void setIgnoreSnowOnGround(boolean ignoreSnowOnGround) {
                this.ignoreSnowOnGround = ignoreSnowOnGround;
            }

            /**
             * Collect the placed blocks which are above, or replace, the surface.
             */
            TileObjects getObjects() {
                if (chunks.isEmpty()) {
                    return EMPTY;
                }
                final long[][] parts = new long[9][];
                final int[] counts = new int[9];
                for (Map.Entry<Point, Material[][]> entry: chunks.entrySet()) {
                    final Point coords = entry.getKey();
                    final int dx = (coords.x >> 3) - tileX, dy = (coords.y >> 3) - tileY;
                    if ((dx < -1) || (dx > 1) || (dy < -1) || (dy > 1)) {
                        // Only for objects that are larger than a tile
                        continue;
                    }
                    final int part = (dx + 1) + (dy + 1) * 3;
                    if (tiles[part] == null) {
                        continue;
                    }
                    final int[] partHeights = getSurface(part).terrain;
                    final Material[][] sections = entry.getValue();
                    for (int section = 0; section < sections.length; section++) {
                        if (sections[section] == null) {
                            continue;
                        }
                        for (int i = 0; i < 4096; i++) {
                            final Material material = sections[section][i];
                            if (material == null) {
                                continue;
                            }
                            final int x = (coords.x << 4) | (i & 0xf), y = (coords.y << 4) | ((i >> 4) & 0xf), level = (section << 4) | (i >> 8);
                            final int xInTile = x & TILE_SIZE_MASK, yInTile = y & TILE_SIZE_MASK, z = level + minHeight;
                            final int height = partHeights[xInTile | (yInTile << TILE_SIZE_BITS)];
                            if (z < height) {
                                // Underground
                                continue;
                            }
                            final int block = getBlock(material, x, y, z);
                            if (block == 0) {
                                continue;
                            }
                            if (parts[part] == null) {
                                parts[part] = new long[1024];
                            } else if (counts[part] == parts[part].length) {
                                parts[part] = Arrays.copyOf(parts[part], counts[part] * 2);
                            }
                            parts[part][counts[part]++] = encode(xInTile | (yInTile << TILE_SIZE_BITS), level, block);
                        }
                    }
                }
                for (int i = 0; i < 9; i++) {
                    if (parts[i] != null) {
                        parts[i] = Arrays.copyOf(parts[i], counts[i]);
                        Arrays.sort(parts[i]);
                    }
                }
                return new TileObjects(parts);
            }

            Material[][] getSections(int x, int y, boolean create) {
                final int chunkX = x >> 4, chunkY = y >> 4;
                if ((lastSections == null) || (chunkX != lastCoords.x) || (chunkY != lastCoords.y)) {
                    final Point coords = new Point(chunkX, chunkY);
                    Material[][] sections = chunks.get(coords);
                    if (sections == null) {
                        if (! create) {
                            return null;
                        }
                        sections = new Material[(maxHeight - minHeight + 15) >> 4][];
                        chunks.put(coords, sections);
                    }
                    lastCoords = coords;
                    lastSections = sections;
                }
                return lastSections;
            }

            private Tile getTile(int x, int y) {
                final int dx = (x >> TILE_SIZE_BITS) - tileX, dy = (y >> TILE_SIZE_BITS) - tileY;
                return ((dx >= -1) && (dx <= 1) && (dy >= -1) && (dy <= 1))
                        ? tiles[(dx + 1) + (dy + 1) * 3]
                        : dimension.getTile(new Point(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS));
            }

            Surface getSurface(int index) {
                if (surfaces[index] == null) {
                    surfaces[index] = new Surface(tiles[index]);
                }
                return surfaces[index];
            }

            Material getTerrainMaterial(int x, int y, int z) {
                final int dx = (x >> TILE_SIZE_BITS) - tileX, dy = (y >> TILE_SIZE_BITS) - tileY;
                if ((dx >= -1) && (dx <= 1) && (dy >= -1) && (dy <= 1)) {
                    // Most requests are for the air above the surface, so make those fast
                    final int part = (dx + 1) + (dy + 1) * 3;
                    if ((tiles[part] == null) || (z > getSurface(part).highest[(x & TILE_SIZE_MASK) | ((y & TILE_SIZE_MASK) << TILE_SIZE_BITS)])) {
                        return AIR;
                    }
                }
                final Tile tile = getTile(x, y);
                final int xInTile = x & TILE_SIZE_MASK, yInTile = y & TILE_SIZE_MASK;
                if ((tile == null) || isMissing(tile, xInTile, yInTile)) {
                    return AIR;
                }
                final int height = tile.getIntHeight(xInTile, yInTile);
                if (z > height) {
                    return (z <= tile.getWaterLevel(xInTile, yInTile))
                            ? (tile.getBitLayerValue(FloodWithLava.INSTANCE, xInTile, yInTile) ? LAVA : WATER)
                            : AIR;
                } else if (z < height - 3) {
                    return STONE;
                }
                final Terrain terrain = tile.getTerrain(xInTile, yInTile);
                int offset = 0;
                if (terrain.isCustom() && (dimension.getTopLayerAnchor() == Dimension.LayerAnchor.TERRAIN)) {
                    final MixedMaterial material = Terrain.getCustomMaterial(terrain.getCustomTerrainIndex());
                    if (material.getMode() == MixedMaterial.Mode.LAYERED) {
                        offset = -(height - material.getPatternHeight() + 1);
                    }
                }
                return terrain.getMaterial(platform, dimension.getSeed(), x, y, z + offset, height + offset);
            }

            // MinecraftWorld

            @Override
            public Material getMaterialAt(int x, int y, int height) {
                if ((height < minHeight) || (height >= maxHeight)) {
                    return AIR;
                }
                final Material[][] sections = getSections(x, y, false);
                if (sections != null) {
                    final int level = height - minHeight;
                    final Material[] section = sections[level >> 4];
                    if (section != null) {
                        final Material material = section[(x & 0xf) | ((y & 0xf) << 4) | ((level & 0xf) << 8)];
                        if (material != null) {
                            return material;
                        }
                    }
                }
                return getTerrainMaterial(x, y, height);
            }

            @Override
            public void setMaterialAt(int x, int y, int height, Material material) {
                if ((height < minHeight) || (height >= maxHeight)) {
                    return;
                }
                if (ignoreSnowOnGround && material.isNamed(MC_SNOW)) {
                    final Tile tile = getTile(x, y);
                    if ((tile != null) && (height == tile.getIntHeight(x & TILE_SIZE_MASK, y & TILE_SIZE_MASK) + 1)) {
                        return;
                    }
                }
                final Material[][] sections = getSections(x, y, true);
                final int level = height - minHeight;
                if (sections[level >> 4] == null) {
                    sections[level >> 4] = new Material[4096];
                }
                sections[level >> 4][(x & 0xf) | ((y & 0xf) << 4) | ((level & 0xf) << 8)] = material;
            }

            @Override
            public int getHighestNonAirBlock(int x, int y) {
                final Tile tile = getTile(x, y);
                final int xInTile = x & TILE_SIZE_MASK, yInTile = y & TILE_SIZE_MASK;
                final int surface = ((tile == null) || isMissing(tile, xInTile, yInTile))
                        ? Integer.MIN_VALUE
                        : Math.max(tile.getIntHeight(xInTile, yInTile), tile.getWaterLevel(xInTile, yInTile));
                final Material[][] sections = getSections(x, y, false);
                if (sections != null) {
                    for (int section = sections.length - 1; section >= 0; section--) {
                        if (sections[section] != null) {
                            for (int i = 15; i >= 0; i--) {
                                final Material material = sections[section][(x & 0xf) | ((y & 0xf) << 4) | (i << 8)];
                                if ((material != null) && (material != AIR)) {
                                    return Math.max(surface, ((section << 4) | i) + minHeight);
                                }
                            }
                        }
                    }
                }
                return surface;
            }

            @Override
            public int getBlockTypeAt(int x, int y, int height) {
                return getMaterialAt(x, y, height).blockType;
            }

            @Override
            public int getDataAt(int x, int y, int height) {
                return getMaterialAt(x, y, height).data;
            }

            @Override
            public void setBlockTypeAt(int x, int y, int height, int blockType) {
                setMaterialAt(x, y, height, Material.get(blockType, getDataAt(x, y, height)));
            }

            @Override
            public void setDataAt(int x, int y, int height, int data) {
                setMaterialAt(x, y, height, Material.get(getBlockTypeAt(x, y, height), data));
            }

            @Override public int getMinHeight() {return minHeight;}
            @Override public int getMaxHeight() {return maxHeight;}
            @Override public boolean isChunkPresent(int x, int y) {return getTile(x << 4, y << 4) != null;}
            @Override public Chunk getChunk(int x, int z) {return isChunkPresent(x, z) ? new VirtualChunk(this, x, z) : null;}
            @Override public Chunk getChunkForEditing(int x, int z) {return getChunk(x, z);}
            @Override public void addChunk(Chunk chunk) {throw new UnsupportedOperationException();}

            // Only blocks are shown, so ignore everything else

            @Override public void markForUpdateWorld(int x, int y, int height) {}
            @Override public void addEntity(double x, double y, double height, Entity entity) {}
            @Override public void addTileEntity(int x, int y, int height, TileEntity tileEntity) {}
            @Override public int getBlockLightLevel(int x, int y, int height) {return 0;}
            @Override public void setBlockLightLevel(int x, int y, int height, int blockLightLevel) {}
            @Override public int getSkyLightLevel(int x, int y, int height) {return 15;}
            @Override public void setSkyLightLevel(int x, int y, int height, int skyLightLevel) {}
            @Override public void close() {}

            private final int tileX, tileY;
            final Tile[] tiles = new Tile[9];
            private final Surface[] surfaces = new Surface[9];
            private final Map<Point, Material[][]> chunks = new HashMap<>();
            private Point lastCoords;
            private Material[][] lastSections;
            private boolean ignoreSnowOnGround;
        }

        /**
         * A world in which caves can be made on one tile.
         */
        private final class CavedWorld extends World implements CavePreview.CaveWorld {
            CavedWorld(Tile tile) {
                super(tile);
                this.tile = tile;
            }

            @Override
            public void setDetailed(boolean detailed) {
                this.detailed = detailed;
            }

            /**
             * Find the open spaces that were made.
             *
             * @param spaces Where to add them.
             * @return Where they reach the surface, or {@code null} if that is nowhere.
             */
            Openings collect(List<int[]>[] spaces) {
                Openings openings = null;
                final int[] terrain = getSurface(4).terrain;
                for (int index = 0; index < TILE_SIZE * TILE_SIZE; index++) {
                    final int x = (tile.getX() << TILE_SIZE_BITS) | (index & TILE_SIZE_MASK), y = (tile.getY() << TILE_SIZE_BITS) | (index >> TILE_SIZE_BITS);
                    final Material[][] sections = getSections(x, y, false);
                    if (sections == null) {
                        continue;
                    }
                    final int column = (x & 0xf) | ((y & 0xf) << 4), surface = terrain[index];
                    int high = Integer.MIN_VALUE;
                    for (int z = Math.min(surface, maxHeight - 1); z >= minHeight - 1; z--) {
                        final int level = z - minHeight;
                        if ((high == Integer.MIN_VALUE) && (level >= 0) && (sections[level >> 4] == null)) {
                            // Nothing was changed here
                            z = ((level >> 4) << 4) + minHeight;
                            continue;
                        }
                        final Material material = ((level >= 0) && (sections[level >> 4] != null)) ? sections[level >> 4][column | ((level & 0xf) << 8)] : null;
                        final boolean open = (material != null) && (material.air || (material == AIR) || material.isNamed(MC_LIGHT));
                        if (open && (high == Integer.MIN_VALUE)) {
                            high = z;
                        } else if ((! open) && (high != Integer.MIN_VALUE)) {
                            final int floor = (z >= minHeight) ? palette.getId(getMaterialAt(x, y, z)) : 0;
                            if (high == surface) {
                                if (openings == null) {
                                    openings = new Openings();
                                }
                                openings.columns.set(index);
                                openings.tops[index] = (short) z;
                                openings.materials[index] = (short) floor;
                                if ((tile.getWaterLevel(index & TILE_SIZE_MASK, index >> TILE_SIZE_BITS) > surface) && (getMaterialAt(x, y, surface + 1) == AIR)) {
                                    openings.dry.set(index);
                                }
                                // Whatever was on the server above this is part of the opening
                                if (spaces[index] != null) {
                                    final int top = z;
                                    spaces[index].removeIf(space -> space[1] >= top);
                                    if (spaces[index].isEmpty()) {
                                        spaces[index] = null;
                                    }
                                }
                            } else {
                                add(spaces, index, new int[] {z + 1, high, floor, palette.getId(getMaterialAt(x, y, high + 1))});
                            }
                            high = Integer.MIN_VALUE;
                        }
                    }
                }
                return openings;
            }

            @Override
            Material getTerrainMaterial(int x, int y, int z) {
                if (detailed && isOnTile(x, y)) {
                    final int height = getSurface(4).terrain[(x & TILE_SIZE_MASK) | ((y & TILE_SIZE_MASK) << TILE_SIZE_BITS)];
                    if (z <= height - dimension.getTopLayerDepth(x, y, height)) {
                        return isMissing(tile, x & TILE_SIZE_MASK, y & TILE_SIZE_MASK) ? AIR : subsurfaceMaterial.getMaterial(platform, dimension.getSeed(), x, y, isRandom(z) ? 0 : z, height);
                    }
                }
                return super.getTerrainMaterial(x, y, z);
            }

            @Override
            public void setMaterialAt(int x, int y, int height, Material material) {
                if (isOnTile(x, y)) {
                    super.setMaterialAt(x, y, height, material);
                }
            }

            /** What is locked, or not there, will not be changed. */
            @Override
            public boolean isChunkPresent(int x, int y) {
                final int xInTile = (x << 4) & TILE_SIZE_MASK, yInTile = (y << 4) & TILE_SIZE_MASK;
                return isOnTile(x << 4, y << 4) && (! tile.getBitLayerValue(ReadOnly.INSTANCE, xInTile, yInTile)) && (! tile.getBitLayerValue(NotPresent.INSTANCE, xInTile, yInTile));
            }

            @Override
            public Chunk getChunk(int x, int z) {
                return isChunkPresent(x, z) ? new VirtualChunk(this, x, z) {
                    @Override
                    public void setHeight(int x, int z, int height) {
                        // Only used for light
                    }
                } : null;
            }

            /** Whether there is a random mix of stone and deepslate, which would look different every time. */
            private boolean isRandom(int z) {
                return (z < 0) && (z >= -4);
            }

            private boolean isOnTile(int x, int y) {
                return ((x >> TILE_SIZE_BITS) == tile.getX()) && ((y >> TILE_SIZE_BITS) == tile.getY());
            }

            private final Tile tile;
            private final Terrain subsurfaceMaterial = dimension.getSubsurfaceMaterial();
            private boolean detailed;
        }
    }
}
