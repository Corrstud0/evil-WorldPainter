package org.pepsoft.worldpainter.threedeeview;

import org.pepsoft.minecraft.Material;
import org.pepsoft.util.ColourUtils;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.*;
import org.pepsoft.worldpainter.biomeschemes.CustomBiomeManager;
import org.pepsoft.worldpainter.layers.*;
import org.pepsoft.worldpainter.layers.exporters.AnnotationsExporter;
import org.pepsoft.worldpainter.sync.Builds;
import org.pepsoft.worldpainter.sync.ExistingMap;
import org.pepsoft.worldpainter.threedeeview.Tile3DRenderer.LayerVisibilityMode;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.*;
import java.util.List;

import static java.util.Collections.singleton;
import static java.util.stream.Collectors.toSet;
import static org.pepsoft.minecraft.Material.*;
import static org.pepsoft.worldpainter.Constants.*;
import static org.pepsoft.worldpainter.TileRenderer.FLUIDS_AS_LAYER;
import static org.pepsoft.worldpainter.threedeeview.Tile3DRenderer.ALWAYS_HIDDEN_LAYERS;
import static org.pepsoft.worldpainter.threedeeview.Tile3DRenderer.DEFAULT_HIDDEN_LAYERS;

/**
 * An immutable snapshot of the shape and colours of one tile, in a form that can be ray traced quickly by
 * {@link PerspectiveRenderer}.
 */
final class TerrainTile {
    // Use Builder
    private TerrainTile() {
        lod = 0;
        sideColours = null;
        tops = new short[TILE_SIZE * TILE_SIZE];
        water = new short[TILE_SIZE * TILE_SIZE];
        colours = new int[TILE_SIZE * TILE_SIZE];
        columnMax = new short[TILE_SIZE * TILE_SIZE];
        cellMax = new short[CELLS * CELLS];
        stripOffsets = new int[TILE_SIZE * TILE_SIZE];
        topMaterials = new short[TILE_SIZE * TILE_SIZE];
    }

    /**
     * Create a tile with less detail.
     */
    private TerrainTile(int lod) {
        this.lod = lod;
        final int size = TILE_SIZE >> lod;
        tops = new short[size * size];
        water = new short[size * size];
        colours = new int[size * size];
        sideColours = new int[size * size];
        columnMax = new short[size * size];
        cellMax = new short[CELLS * CELLS];
        stripOffsets = null;
        topMaterials = null;
    }

    private TerrainTile(TerrainTile terrain, int[] colours, boolean hasObjects, boolean hasOpenings) {
        lod = 0;
        sideColours = null;
        tops = hasOpenings ? terrain.tops.clone() : terrain.tops;
        water = hasOpenings ? terrain.water.clone() : terrain.water;
        this.colours = colours;
        columnMax = hasObjects ? terrain.columnMax.clone() : terrain.columnMax;
        cellMax = hasObjects ? terrain.cellMax.clone() : terrain.cellMax;
        max = terrain.max;
        stripOffsets = hasOpenings ? terrain.stripOffsets.clone() : terrain.stripOffsets;
        strips = terrain.strips;
        stripMaterials = terrain.stripMaterials;
        stoneColour = terrain.stoneColour;
        stoneMaterial = terrain.stoneMaterial;
        deepColour = terrain.deepColour;
        deepMaterial = terrain.deepMaterial;
        topMaterials = (hasObjects || hasOpenings) ? terrain.topMaterials.clone() : terrain.topMaterials;
    }

    static TerrainTile createEmpty(int minHeight, int lod) {
        final TerrainTile result = (lod == 0) ? new TerrainTile() : new TerrainTile(lod);
        Arrays.fill(result.tops, (short) (minHeight - 1));
        Arrays.fill(result.water, Short.MIN_VALUE);
        Arrays.fill(result.columnMax, (short) minHeight);
        Arrays.fill(result.cellMax, (short) minHeight);
        if (result.stripOffsets != null) {
            Arrays.fill(result.stripOffsets, -1);
        }
        result.max = minHeight;
        return result;
    }

    /**
     * Create a version of this tile with trees and other objects on it.
     *
     * @param palette      The palette with which the blocks were created.
     * @param blocks       The blocks from this and surrounding tiles, in order of precedence.
     * @param ownObjects   The objects of this tile, for the caves, or {@code null} if they are not shown. In that case the
     *                     patterns with which the layers that contain the objects are painted on the terrain are shown
     *                     instead.
     */
    TerrainTile withObjects(BlockPalette palette, List<long[]> blocks, TileObjects ownObjects, int minHeight) {
        final boolean hidePatterns = ownObjects != null;
        final int[] baseColours = (hidePatterns && (coloursWithoutPatterns != null)) ? coloursWithoutPatterns : colours;
        final TileObjects.Openings openings = (ownObjects != null) ? ownObjects.openings : null;
        final TerrainTile result = new TerrainTile(this, (blocks.isEmpty() && (openings == null)) ? baseColours : baseColours.clone(), ! blocks.isEmpty(), openings != null);
        if (openings != null) {
            for (int index = openings.columns.nextSetBit(0); index >= 0; index = openings.columns.nextSetBit(index + 1)) {
                final int material = openings.materials[index] & 0xffff;
                result.tops[index] = openings.tops[index];
                result.colours[index] = (material != 0) ? (palette.getBlock(material) & 0xffffff) : stoneColour;
                result.topMaterials[index] = (short) material;
                // These were for the blocks that are gone
                result.stripOffsets[index] = -1;
                if (openings.dry.get(index)) {
                    result.water[index] = Short.MIN_VALUE;
                }
            }
        }
        if (ownObjects != null) {
            result.caveOffsets = ownObjects.caveOffsets;
            result.caves = ownObjects.caves;
        }
        if (blocks.isEmpty()) {
            return result;
        }

        // Merge the blocks, keeping the first one if there are multiple in the same location
        long[] merged = blocks.get(0);
        for (int i = 1; i < blocks.size(); i++) {
            merged = merge(merged, blocks.get(i));
        }

        final int[] offsets = new int[TILE_SIZE * TILE_SIZE];
        Arrays.fill(offsets, -1);
        int[] data = new int[merged.length * 2 + 16];
        short[] materials = new short[data.length];
        int length = 0;
        final boolean[] covered = new boolean[TILE_SIZE * TILE_SIZE];
        for (int start = 0, end; start < merged.length; start = end) {
            final int index = TileObjects.getIndex(merged[start]);
            end = start + 1;
            while ((end < merged.length) && (TileObjects.getIndex(merged[end]) == index)) {
                end++;
            }
            // Below the bottom of the world if there is no ground here, for instance because of the Void layer. There can
            // still be something above that
            final int surface = result.tops[index];
            int first = start;
            while ((first < end) && (TileObjects.getLevel(merged[first]) + minHeight <= surface)) {
                if (TileObjects.getLevel(merged[first]) + minHeight == surface) {
                    // Replaces the surface
                    result.colours[index] = getBlock(palette, merged[first]) & 0xffffff;
                    result.topMaterials[index] = (short) TileObjects.getMaterialId(merged[first]);
                }
                first++;
            }
            if (first == end) {
                continue;
            }
            int lowest = TileObjects.getLevel(merged[first]), highest = TileObjects.getLevel(merged[end - 1]);
            if ((palette.getOtherPart(TileObjects.getMaterialId(merged[first])) < 0) && (lowest - 1 + minHeight > surface)) {
                lowest--;
            }
            if (palette.getOtherPart(TileObjects.getMaterialId(merged[end - 1])) > 0) {
                highest++;
            }
            final int count = highest - lowest + 1;
            if (length + count + 2 > data.length) {
                data = Arrays.copyOf(data, Math.max(data.length * 2, length + count + 2));
                materials = Arrays.copyOf(materials, data.length);
            }
            offsets[index] = length;
            data[length++] = lowest + minHeight;
            data[length++] = count;
            for (int i = first; i < end; i++) {
                int block = getBlock(palette, merged[i]);
                final int shape = block >>> 24, level = TileObjects.getLevel(merged[i]);
                if (shape == BlockShapes.LEAVES) {
                    // Less light reaches the lower leaves
                    block = (block & 0xff000000) | ColourUtils.multiply(block & 0xffffff, 256 - Math.min(highest - level, 6) * 10);
                }
                if ((! BlockShapes.isPlant(shape)) && (shape != BlockShapes.CARPET)) {
                    covered[index] = true;
                }
                data[length + level - lowest] = block;
                materials[length + level - lowest] = (short) TileObjects.getMaterialId(merged[i]);
            }
            for (int i = first; i < end; i++) {
                // Some blocks stick out above or below their own location
                final int otherPart = palette.getOtherPart(TileObjects.getMaterialId(merged[i]));
                final int location = length + TileObjects.getLevel(merged[i]) - lowest + Integer.signum(otherPart);
                if ((otherPart != 0) && (location >= length) && (location < length + count) && (data[location] == 0)) {
                    data[location] = palette.getBlock(Math.abs(otherPart));
                    materials[location] = (short) Math.abs(otherPart);
                }
            }
            length += count;

            final int cell = ((index & TILE_SIZE_MASK) >> CELL_BITS) + (index >> (TILE_SIZE_BITS + CELL_BITS)) * CELLS;
            result.columnMax[index] = (short) Math.max(result.columnMax[index], highest + minHeight + 1);
            result.cellMax[cell] = (short) Math.max(result.cellMax[cell], highest + minHeight + 1);
            result.max = Math.max(result.max, highest + minHeight + 1);
        }
        if (length > 0) {
            result.objectOffsets = offsets;
            result.objects = Arrays.copyOf(data, length);
            result.objectMaterials = Arrays.copyOf(materials, length);
            addShadows(result.colours, covered);
        }
        return result;
    }

    /** Get the shape (in the highest eight bits) and colour of a block. */
    private static int getBlock(BlockPalette palette, long encodedBlock) {
        final int block = palette.getBlock(TileObjects.getMaterialId(encodedBlock)), brightness = TileObjects.getBrightness(encodedBlock);
        return (brightness == 256) ? block : ((block & 0xff000000)
                | (Math.min((((block >> 16) & 0xff) * brightness) >> 8, 255) << 16)
                | (Math.min((((block >> 8) & 0xff) * brightness) >> 8, 255) << 8)
                | Math.min(((block & 0xff) * brightness) >> 8, 255));
    }

    private static long[] merge(long[] blocks1, long[] blocks2) {
        final long[] result = new long[blocks1.length + blocks2.length];
        int i = 0, j = 0, length = 0;
        while ((i < blocks1.length) || (j < blocks2.length)) {
            final long location1 = (i < blocks1.length) ? blocks1[i] >>> 32 : Long.MAX_VALUE, location2 = (j < blocks2.length) ? blocks2[j] >>> 32 : Long.MAX_VALUE;
            if (location1 <= location2) {
                result[length++] = blocks1[i++];
                if (location1 == location2) {
                    j++;
                }
            } else {
                result[length++] = blocks2[j++];
            }
        }
        return (length < result.length) ? Arrays.copyOf(result, length) : result;
    }

    /**
     * Darken the ground beneath and close to objects.
     */
    private static void addShadows(int[] colours, boolean[] covered) {
        for (int y = 0; y < TILE_SIZE; y++) {
            for (int x = 0; x < TILE_SIZE; x++) {
                int count = 0, total = 0;
                for (int y2 = Math.max(y - SHADOW_RADIUS, 0); y2 <= Math.min(y + SHADOW_RADIUS, TILE_SIZE - 1); y2++) {
                    for (int x2 = Math.max(x - SHADOW_RADIUS, 0); x2 <= Math.min(x + SHADOW_RADIUS, TILE_SIZE - 1); x2++) {
                        total++;
                        if (covered[x2 | (y2 << TILE_SIZE_BITS)]) {
                            count++;
                        }
                    }
                }
                if (count > 0) {
                    final int index = x | (y << TILE_SIZE_BITS);
                    colours[index] = ColourUtils.multiply(colours[index], 256 - 110 * count / total);
                }
            }
        }
    }

    /**
     * Find the open space below the surface that contains a block.
     *
     * @return Its offset in {@link #caves}, or -1 if there is none.
     */
    int findCave(int index, int z) {
        final int offset = (caveOffsets != null) ? caveOffsets[index] : -1;
        if (offset >= 0) {
            for (int i = offset + 1, end = i + caves[offset] * 2; i < end; i += 2) {
                if (z > (caves[i] >> 16)) {
                    break;
                } else if (z >= (short) caves[i]) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** Get the colour of a block below the surface of a column. */
    int getSideColour(int index, int z) {
        if (sideColours != null) {
            return sideColours[index];
        }
        final int offset = stripOffsets[index], depth = tops[index] - 1 - z;
        return ((offset >= 0) && (depth < strips[offset])) ? strips[offset + 1 + depth] : (((z < 0) && (deepMaterial != 0)) ? deepColour : stoneColour);
    }

    /** Get the number of the material of a block below the surface of a column. */
    int getSideMaterial(int index, int z) {
        final int offset = stripOffsets[index], depth = tops[index] - 1 - z;
        return (((offset >= 0) && (depth < strips[offset])) ? stripMaterials[offset + 1 + depth] : (((z < 0) && (deepMaterial != 0)) ? deepMaterial : stoneMaterial)) & 0xffff;
    }

    /**
     * The level of detail: zero for all details, otherwise the binary logarithm of the size of the columns in blocks. In
     * that case there are no materials and objects. At most {@link #CELL_BITS}.
     */
    final int lod;
    /** The colour of the sides per column, or {@code null} if this tile has all details. */
    private final int[] sideColours;
    /** The level of the highest solid block per column, or one below the bottom of the world if there is none. */
    final short[] tops;
    /** The level of the highest water block per column. Only relevant if higher than the top. */
    final short[] water;
    /** The colour of the highest solid block per column. */
    final int[] colours;
    /** The number in the palette of the material of the highest solid block per column. */
    final short[] topMaterials;
    /** The colours without the layers that are shown as objects, or {@code null} if there are none. */
    private int[] coloursWithoutPatterns;
    /** The top of the highest block, including water and objects, per column. */
    final short[] columnMax;
    /** The top of the highest block in every area of {@link #CELL_SIZE} by {@link #CELL_SIZE} blocks. */
    final short[] cellMax;
    /** The top of the highest block in the tile. */
    int max;
    /** Offset in {@link #strips} of the exposed side colours per column (first the count, then top to bottom), or -1. Below those it is stone. */
    final int[] stripOffsets;
    int[] strips;
    /** The materials that go with {@link #strips}. */
    short[] stripMaterials;
    int stoneColour;
    short stoneMaterial;
    /** What there is instead of stone below level zero. The material is zero if that is the same. */
    int deepColour;
    short deepMaterial;
    /** The caves, in the form described in {@link TileObjects}. {@code null} if there are none. */
    int[] caveOffsets, caves;
    /** Offset in {@link #objects} of the blocks above the surface per column, or -1. {@code null} if there are none. */
    int[] objectOffsets;
    /**
     * Blocks above the surface. Per column the level of the lowest block, the number of blocks and then from bottom to
     * top the shape (in the highest eight bits; zero for no block) and colour of each block.
     */
    int[] objects;
    /** The numbers in the palette of the materials of the blocks, at the same offsets as in {@link #objects}. */
    short[] objectMaterials;

    private static final int SHADOW_RADIUS = 2, MAX_GAP = 64;
    static final int CELL_BITS = 3, CELL_SIZE = 1 << CELL_BITS, CELLS = TILE_SIZE / CELL_SIZE;

    /**
     * Creates {@link TerrainTile}s. Not thread safe.
     */
    static final class Builder {
        Builder(Dimension dimension, Builds builds, CavePreview cavePreview, ColourScheme colourScheme, BlockPalette palette, CustomBiomeManager customBiomeManager, LayerVisibilityMode layerVisibility, Set<Layer> hiddenLayers) {
            this.builds = builds;
            this.cavePreview = cavePreview;
            this.dimension = dimension;
            this.colourScheme = colourScheme;
            this.palette = palette;
            this.customBiomeManager = customBiomeManager;
            this.layerVisibility = layerVisibility;
            this.hiddenLayers = hiddenLayers;
            minHeight = dimension.getMinHeight();
            tileRenderer = createTileRenderer(dimension, colourScheme, customBiomeManager, layerVisibility, hiddenLayers, 0);
            tileRendererWithoutPatterns = createTileRenderer(dimension, colourScheme, customBiomeManager, layerVisibility, hiddenLayers, 0);
            hideFrost = (layerVisibility == LayerVisibilityMode.NONE) || ((layerVisibility == LayerVisibilityMode.SYNC) && hiddenLayers.contains(Frost.INSTANCE));
            hideFluids = (layerVisibility == LayerVisibilityMode.SYNC) && hiddenLayers.contains(FLUIDS_AS_LAYER);
            switch (dimension.getAnchor().dim) {
                case DIM_NETHER:
                    stoneColour = colourScheme.getColour(NETHERRACK);
                    stoneMaterial = getId(NETHERRACK);
                    break;
                case DIM_END:
                    stoneColour = colourScheme.getColour(END_STONE);
                    stoneMaterial = getId(END_STONE);
                    break;
                default:
                    stoneColour = colourScheme.getColour(STONE);
                    stoneMaterial = getId(STONE);
                    break;
            }
            // Only for worlds that were pulled from a server, because there are caves in those
            if ((dimension.getAnchor().dim == DIM_NORMAL) && (ExistingMap.get(dimension.getWorld()) != null)) {
                deepColour = colourScheme.getColour(DEEPSLATE_Y);
                deepMaterial = getId(DEEPSLATE_Y);
            } else {
                deepColour = stoneColour;
                deepMaterial = 0;
            }
            waterColour = colourScheme.getColour(WATER);
            lavaColour = colourScheme.getColour(LAVA);
            iceColour = colourScheme.getColour(ICE);
            platform = tileRenderer.getPlatform();
            final Configuration config = Configuration.getInstance();
            // This only exists for the surface
            final ExistingMap surfaceMap = dimension.getAnchor().equals(Dimension.Anchor.NORMAL_DETAIL) ? ExistingMap.get(dimension.getWorld()) : null;
            existingMap = surfaceMap;
            markCaves = (config == null) || config.isThreeDeeExistingCaves();
            existingBuildings = ((config == null) || config.isThreeDeeExistingBuildings()) ? surfaceMap : null;
        }

        /**
         * Whether there are buildings on a tile that were on the server from which the world was pulled, and which should be
         * shown.
         */
        boolean hasBuildings(int tileX, int tileY) {
            return (existingBuildings != null) && existingBuildings.hasBuildings(builds, tileX, tileY);
        }

        /**
         * Get a tile, including the holes in which something stands that was moved or copied.
         */
        private Tile getTile(int x, int y) {
            return builds.getShownTile(dimension, dimension.getTile(x, y));
        }

        private static TileRenderer createTileRenderer(Dimension dimension, ColourScheme colourScheme, CustomBiomeManager customBiomeManager, LayerVisibilityMode layerVisibility, Set<Layer> hiddenLayers, int zoom) {
            final TileRenderer tileRenderer = new TileRenderer(dimension, colourScheme, customBiomeManager, zoom, true, null);
            tileRenderer.setContourLines(false);
            // The relief shading of the 2D view is too coarse for this; see updateRelief()
            tileRenderer.setLightOrigin(TileRenderer.LightOrigin.ABOVE);
            switch (layerVisibility) {
                case NONE:
                    tileRenderer.setHideAllLayers(true);
                    tileRenderer.addHiddenLayers(ALWAYS_HIDDEN_LAYERS);
                    break;
                case SYNC:
                    tileRenderer.addHiddenLayers(hiddenLayers);
                    tileRenderer.addHiddenLayers(ALWAYS_HIDDEN_LAYERS);
                    break;
                case SURFACE:
                    tileRenderer.addHiddenLayers(DEFAULT_HIDDEN_LAYERS);
                    break;
                default:
                    throw new InternalError();
            }
            if ((layerVisibility != LayerVisibilityMode.NONE) && ((dimension.getLayerSettings(Annotations.INSTANCE) == null) || (! ((AnnotationsExporter.AnnotationsSettings) dimension.getLayerSettings(Annotations.INSTANCE)).isExport()))) {
                tileRenderer.addHiddenLayers(singleton(Annotations.INSTANCE));
            }
            return tileRenderer;
        }

        TerrainTile build(Tile originalTile) {
            final Tile tile = builds.getShownTile(dimension, originalTile);
            final TerrainTile result = new TerrainTile();
            result.stoneColour = stoneColour;
            result.stoneMaterial = stoneMaterial;
            result.deepColour = deepColour;
            result.deepMaterial = deepMaterial;
            final int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
            tileRenderer.renderTile(tile, image, 0, 0);
            System.arraycopy(pixels, 0, result.colours, 0, result.colours.length);
            final Set<Layer> objectLayers = tile.getLayers(dimension.getMinimumLayers()).stream().filter(TileObjects::isObjectLayer).collect(toSet());
            if (! objectLayers.isEmpty()) {
                tileRendererWithoutPatterns.addHiddenLayers(objectLayers);
                tileRendererWithoutPatterns.renderTile(tile, image, 0, 0);
                result.coloursWithoutPatterns = pixels.clone();
            }

            // Gather the heights, including those of the edges of the adjacent tiles
            final Tile west = getTile(tile.getX() - 1, tile.getY()), east = getTile(tile.getX() + 1, tile.getY());
            final Tile north = getTile(tile.getX(), tile.getY() - 1), south = getTile(tile.getX(), tile.getY() + 1);
            for (int i = 0; i < TILE_SIZE; i++) {
                setHeights(west, TILE_SIZE - 1, i, -1, i);
                setHeights(east, 0, i, TILE_SIZE, i);
                setHeights(north, i, TILE_SIZE - 1, i, -1);
                setHeights(south, i, 0, i, TILE_SIZE);
                for (int x = 0; x < TILE_SIZE; x++) {
                    setHeights(tile, x, i, x, i);
                }
            }

            updateRelief(tile);

            // Caves may be made on it, from which the blocks just below the surface can be seen
            final boolean hasCavePreview = (cavePreview != null) && cavePreview.hasCaves(tile.getX(), tile.getY());
            final ExistingMap.Landscape existingLandscape = (existingMap != null) ? existingMap.getLandscape(tile.getX(), tile.getY()) : null;
            final long seed = dimension.getSeed();
            final boolean coverSteepTerrain = dimension.isCoverSteepTerrain(), topLayersRelativeToTerrain = dimension.getTopLayerAnchor() == Dimension.LayerAnchor.TERRAIN;
            stripsLength = 0;
            Arrays.fill(result.columnMax, (short) minHeight);
            Arrays.fill(result.cellMax, (short) minHeight);
            result.max = minHeight;
            for (int y = 0; y < TILE_SIZE; y++) {
                for (int x = 0; x < TILE_SIZE; x++) {
                    final int index = x | (y << TILE_SIZE_BITS), edgeIndex = edgeIndex(x, y);
                    final int top = tops[edgeIndex], terrainHeight = terrainHeights[edgeIndex];
                    result.tops[index] = (short) top;
                    result.stripOffsets[index] = -1;
                    result.water[index] = Short.MIN_VALUE;
                    if (top < minHeight) {
                        continue;
                    }
                    result.topMaterials[index] = getTopMaterial(tile, x, y, top, terrainHeight, seed, topLayersRelativeToTerrain);
                    if (top > terrainHeight) {
                        // Covered by an opaque fluid
                        result.colours[index] = tile.getBitLayerValue(FloodWithLava.INSTANCE, x, y) ? lavaColour : iceColour;
                        if (result.coloursWithoutPatterns != null) {
                            result.coloursWithoutPatterns[index] = result.colours[index];
                        }
                    } else if ((! hideFluids) && (tile.getWaterLevel(x, y) > top)) {
                        result.water[index] = (short) tile.getWaterLevel(x, y);
                    }
                    if (top == terrainHeight) {
                        final int sunlight = relief[index];
                        result.colours[index] = ColourUtils.multiply(result.colours[index], sunlight);
                        if (result.coloursWithoutPatterns != null) {
                            result.coloursWithoutPatterns[index] = ColourUtils.multiply(result.coloursWithoutPatterns[index], sunlight);
                        }
                    }
                    if ((existingLandscape != null) && markCaves) {
                        final int caveDepth = existingLandscape.getCaveDepth(index, terrainHeight);
                        if (caveDepth >= 0) {
                            // The thinner the ground above the cave, the stronger the colour
                            final int strength = Math.max(170 - caveDepth * 8, 40);
                            result.colours[index] = mix(result.colours[index], CAVE_COLOUR, strength);
                            if (result.coloursWithoutPatterns != null) {
                                result.coloursWithoutPatterns[index] = mix(result.coloursWithoutPatterns[index], CAVE_COLOUR, strength);
                            }
                        }
                    }
                    final int highest = Math.max(top, result.water[index]) + 1;
                    final int cell = (x >> CELL_BITS) + (y >> CELL_BITS) * CELLS;
                    result.columnMax[index] = (short) highest;
                    result.cellMax[cell] = (short) Math.max(result.cellMax[cell], highest);
                    result.max = Math.max(result.max, highest);

                    // Store the colours of the blocks that are exposed on the sides
                    int lowestNeighbour = Math.min(
                            Math.min(tops[edgeIndex - 1], tops[edgeIndex + 1]),
                            Math.min(tops[edgeIndex - EDGE_SIZE], tops[edgeIndex + EDGE_SIZE]));
                    if (hasCavePreview || ((existingLandscape != null) && isNextToCave(existingLandscape, x, y))) {
                        lowestNeighbour = Math.min(lowestNeighbour, top - 1 - CAVE_WALL_DEPTH);
                    }
                    lowestNeighbour = Math.max(lowestNeighbour, minHeight - 1);
                    if (top - 1 > lowestNeighbour) {
                        result.stripOffsets[index] = stripsLength;
                        final int count = top - 1 - lowestNeighbour;
                        if (stripsLength + count + 1 > strips.length) {
                            strips = Arrays.copyOf(strips, Math.max(strips.length * 2, stripsLength + count + 1));
                            stripMaterials = Arrays.copyOf(stripMaterials, strips.length);
                        }
                        final int start = stripsLength++;
                        addSideColours(tile, x, y, edgeIndex, terrainHeight, top - 1, lowestNeighbour + 1, seed, coverSteepTerrain, topLayersRelativeToTerrain);
                        strips[start] = stripsLength - start - 1;
                        if (strips[start] == 0) {
                            result.stripOffsets[index] = -1;
                            stripsLength = start;
                        }
                    }
                }
            }
            result.strips = Arrays.copyOf(strips, stripsLength);
            result.stripMaterials = Arrays.copyOf(stripMaterials, stripsLength);
            return result;
        }

        /** Whether the upper part of a column may be visible from inside a cave next to it. */
        private boolean isNextToCave(ExistingMap.Landscape landscape, int x, int y) {
            for (int direction = 0; direction < 4; direction++) {
                final int x2 = Math.max(0, Math.min(x + ((direction == 0) ? -1 : ((direction == 1) ? 1 : 0)), TILE_SIZE_MASK));
                final int y2 = Math.max(0, Math.min(y + ((direction == 2) ? -1 : ((direction == 3) ? 1 : 0)), TILE_SIZE_MASK));
                final int height = terrainHeights[edgeIndex(x2, y2)];
                if ((height != Integer.MAX_VALUE) && (landscape.getCaveDepth(x2 | (y2 << TILE_SIZE_BITS), height) >= 0)) {
                    return true;
                }
            }
            return false;
        }

        /**
         * Create a tile of which only one in so many columns is looked at, for use in the distance. This takes only a
         * fraction of the time and memory.
         *
         * @param lod The level of detail; see {@link TerrainTile#lod}. Not zero.
         */
        TerrainTile buildCoarse(Tile originalTile, int lod) {
            final Tile tile = builds.getShownTile(dimension, originalTile);
            final TerrainTile result = new TerrainTile(lod);
            final int size = TILE_SIZE >> lod, scale = 1 << lod;
            if (coarseTileRenderers[lod] == null) {
                coarseTileRenderers[lod] = createTileRenderer(dimension, colourScheme, customBiomeManager, layerVisibility, hiddenLayers, -lod);
                coarseImages[lod] = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
            }
            coarseTileRenderers[lod].renderTile(tile, coarseImages[lod], 0, 0);
            System.arraycopy(((DataBufferInt) coarseImages[lod].getRaster().getDataBuffer()).getData(), 0, result.colours, 0, size * size);
            // The heights in the northwest corners of the columns, because those are the colours too
            final Tile west = getTile(tile.getX() - 1, tile.getY()), east = getTile(tile.getX() + 1, tile.getY());
            final Tile north = getTile(tile.getX(), tile.getY() - 1), south = getTile(tile.getX(), tile.getY() + 1);
            for (int i = 0; i < size; i++) {
                setHeights(west, TILE_SIZE - scale, i << lod, -1, i);
                setHeights(east, 0, i << lod, size, i);
                setHeights(north, i << lod, TILE_SIZE - scale, i, -1);
                setHeights(south, i << lod, 0, i, size);
                for (int x = 0; x < size; x++) {
                    setHeights(tile, x << lod, i << lod, x, i);
                }
            }
            Arrays.fill(result.columnMax, (short) minHeight);
            Arrays.fill(result.cellMax, (short) minHeight);
            result.max = minHeight;
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    final int index = x + y * size, edgeIndex = edgeIndex(x, y), tileX = x << lod, tileY = y << lod;
                    final int top = tops[edgeIndex], terrainHeight = terrainHeights[edgeIndex];
                    result.tops[index] = (short) top;
                    result.water[index] = Short.MIN_VALUE;
                    if (top < minHeight) {
                        continue;
                    }
                    if (top > terrainHeight) {
                        result.colours[index] = tile.getBitLayerValue(FloodWithLava.INSTANCE, tileX, tileY) ? lavaColour : iceColour;
                    } else if ((! hideFluids) && (tile.getWaterLevel(tileX, tileY) > top)) {
                        result.water[index] = (short) tile.getWaterLevel(tileX, tileY);
                    }
                    int lowest = top;
                    float slope = 0.0f;
                    for (int direction = 0; direction < 2; direction++) {
                        final int step = (direction == 0) ? 1 : EDGE_SIZE;
                        final int before = tops[edgeIndex - step], after = tops[edgeIndex + step];
                        // At the edge of the world it goes down to the bottom, but that says nothing about the slope
                        final int from = (before >= minHeight) ? before : top, to = (after >= minHeight) ? after : top;
                        lowest = Math.min(lowest, Math.min(from, to));
                        slope += getSlope(top - from, to - top, Math.max(scale / 4, 1)) / (2 * scale);
                    }
                    if (top == terrainHeight) {
                        result.colours[index] = ColourUtils.multiply(result.colours[index], Math.round(256 * getRelief(slope)));
                    }
                    // Gentle slopes consist of small steps of which mostly the top is visible; cliffs show what is below it
                    final double steepness = (double) (top - lowest) / scale;
                    result.sideColours[index] = mix(result.colours[index], stoneColour, (int) (Math.max(0.0, Math.min(steepness - 1.0, 1.0)) * 220));
                    final int highest = Math.max(top, result.water[index]) + 1, cell = (tileX >> CELL_BITS) + (tileY >> CELL_BITS) * CELLS;
                    result.columnMax[index] = (short) highest;
                    result.cellMax[cell] = (short) Math.max(result.cellMax[cell], highest);
                    result.max = Math.max(result.max, highest);
                }
            }
            if (existingBuildings != null) {
                addCoarseBuildings(tile, result);
            }
            return result;
        }

        /**
         * Put the outlines of the buildings that were on the server on a tile of which the columns consist of more than one
         * block. Things that are too small are left out, but lines and walls are made as thick as a column, because they
         * would be too thin to see.
         */
        private void addCoarseBuildings(Tile tile, TerrainTile result) {
            final int lod = result.lod, size = TILE_SIZE >> lod, scale = 1 << lod;
            // Per column and range of levels the number of blocks, the sums of their colours and the lowest and highest levels
            final TreeMap<Integer, long[]> cells = new TreeMap<>();
            existingBuildings.visitObjects(dimension, builds, tile.getX(), tile.getY(), false, true, (x, y, z, material) -> {
                final int block = palette.getBlock(getId(material) & 0xffff);
                if (((block >>> 24) == 0) || (z < minHeight)) {
                    return;
                }
                final int index = ((x & TILE_SIZE_MASK) >> lod) + ((y & TILE_SIZE_MASK) >> lod) * size;
                final long[] cell = cells.computeIfAbsent((index << 16) | ((z - minHeight) >> lod), key -> new long[] {0, 0, 0, 0, z, z});
                cell[0]++;
                cell[1] += (block >> 16) & 0xff;
                cell[2] += (block >> 8) & 0xff;
                cell[3] += block & 0xff;
                cell[4] = Math.min(cell[4], z);
                cell[5] = Math.max(cell[5], z);
            });
            cells.values().removeIf(cell -> cell[0] * 2 < scale);
            if (cells.isEmpty()) {
                return;
            }
            final int[] offsets = new int[size * size];
            Arrays.fill(offsets, -1);
            int[] data = new int[1024];
            int length = 0;
            for (int index = 0; index < size * size; index++) {
                final int top = result.tops[index];
                int lowest = Integer.MAX_VALUE, highest = Integer.MIN_VALUE;
                final List<long[]> column = new ArrayList<>();
                for (long[] cell: cells.subMap(index << 16, true, (index + 1) << 16, false).descendingMap().values()) {
                    if (cell[5] <= top) {
                        break;
                    } else if ((! column.isEmpty()) && (lowest - cell[5] > MAX_GAP)) {
                        // The space in between has to be stored too, which would take up too much memory
                        break;
                    }
                    column.add(cell);
                    cell[4] = Math.max(Math.min(cell[4], cell[5] - scale / 2 + 1), top + 1);
                    lowest = (int) Math.min(lowest, cell[4]);
                    highest = (int) Math.max(highest, cell[5]);
                }
                if (column.isEmpty()) {
                    continue;
                }
                final int count = highest - lowest + 1;
                if (length + count + 2 > data.length) {
                    data = Arrays.copyOf(data, Math.max(data.length * 2, length + count + 2));
                }
                offsets[index] = length;
                data[length] = lowest;
                data[length + 1] = count;
                for (long[] cell: column) {
                    final int block = (BlockShapes.CUBE << 24) | ((int) (cell[1] / cell[0]) << 16) | ((int) (cell[2] / cell[0]) << 8) | (int) (cell[3] / cell[0]);
                    for (int z = (int) cell[4]; z <= cell[5]; z++) {
                        data[length + 2 + z - lowest] = block;
                    }
                }
                length += count + 2;
                final int cell = (((index % size) << lod) >> CELL_BITS) + (((index / size) << lod) >> CELL_BITS) * CELLS;
                result.columnMax[index] = (short) Math.max(result.columnMax[index], highest + 1);
                result.cellMax[cell] = (short) Math.max(result.cellMax[cell], highest + 1);
                result.max = Math.max(result.max, highest + 1);
            }
            if (length > 0) {
                result.objectOffsets = offsets;
                result.objects = Arrays.copyOf(data, length);
                // There are no textures in the distance
                result.objectMaterials = new short[length];
            }
        }

        /** @param strength The strength of the second colour, out of 256. */
        private static int mix(int colour1, int colour2, int strength) {
            int result = 0;
            for (int shift = 0; shift < 24; shift += 8) {
                result |= ((((colour1 >> shift) & 0xff) * (256 - strength) + ((colour2 >> shift) & 0xff) * strength) >> 8) << shift;
            }
            return result;
        }

        private short getTopMaterial(Tile tile, int x, int y, int top, int terrainHeight, long seed, boolean topLayersRelativeToTerrain) {
            if (top > terrainHeight) {
                return getId(tile.getBitLayerValue(FloodWithLava.INSTANCE, x, y) ? LAVA : ICE);
            } else if ((! hideFrost) && tile.getBitLayerValue(Frost.INSTANCE, x, y) && (tile.getWaterLevel(x, y) <= top)) {
                return getId(SNOW_BLOCK);
            }
            final Terrain terrain = tile.getTerrain(x, y);
            final MixedMaterial mixedMaterial = terrain.isCustom() ? Terrain.getCustomMaterial(terrain.getCustomTerrainIndex()) : null;
            final int offset = getTopLayerOffset(mixedMaterial, terrainHeight, topLayersRelativeToTerrain);
            final int worldX = (tile.getX() << TILE_SIZE_BITS) | x, worldY = (tile.getY() << TILE_SIZE_BITS) | y;
            return getId((offset != 0)
                    ? mixedMaterial.getMaterial(seed, worldX, worldY, terrainHeight + offset)
                    : terrain.getMaterial(platform, seed, worldX, worldY, terrainHeight, terrainHeight));
        }

        private static int getTopLayerOffset(MixedMaterial mixedMaterial, int terrainHeight, boolean topLayersRelativeToTerrain) {
            return ((mixedMaterial != null) && topLayersRelativeToTerrain && (mixedMaterial.getMode() == MixedMaterial.Mode.LAYERED))
                    ? -(terrainHeight - mixedMaterial.getPatternHeight() + 1)
                    : 0;
        }

        private short getId(Material material) {
            if (material != lastMaterial) {
                lastId = (short) palette.getId(material);
                lastMaterial = material;
            }
            return lastId;
        }

        /**
         * Determine the amount of light on the surface, from the direction and steepness of the slope around it, with the sun
         * in the northwest.
         */
        private void updateRelief(Tile tile) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    final Tile neighbour = ((dx == 0) && (dy == 0)) ? tile : getTile(tile.getX() + dx, tile.getY() + dy);
                    for (int y = Math.max(-RELIEF_EDGE, dy * TILE_SIZE); y < Math.min(TILE_SIZE + RELIEF_EDGE, (dy + 1) * TILE_SIZE); y++) {
                        for (int x = Math.max(-RELIEF_EDGE, dx * TILE_SIZE); x < Math.min(TILE_SIZE + RELIEF_EDGE, (dx + 1) * TILE_SIZE); x++) {
                            reliefHeights[(x + RELIEF_EDGE) + (y + RELIEF_EDGE) * RELIEF_SIZE] = isPresent(neighbour, x & TILE_SIZE_MASK, y & TILE_SIZE_MASK)
                                    ? neighbour.getIntHeight(x & TILE_SIZE_MASK, y & TILE_SIZE_MASK)
                                    : Integer.MAX_VALUE;
                        }
                    }
                }
            }
            for (int y = SLOPE_DISTANCE; y < RELIEF_SIZE - SLOPE_DISTANCE; y++) {
                for (int x = SLOPE_DISTANCE; x < RELIEF_SIZE - SLOPE_DISTANCE; x++) {
                    final int index = x + y * RELIEF_SIZE, height = reliefHeights[index];
                    // Two blocks to four blocks away, so on average three
                    slopes[index] = (height != Integer.MAX_VALUE)
                            ? getRelief((getSlope(getRise(index, 1), -getRise(index, -1), 1) + getSlope(getRise(index, RELIEF_SIZE), -getRise(index, -RELIEF_SIZE), 1)) / 6)
                            : 1.0f;
                }
            }
            // Make it smooth, because the steps in the terrain would otherwise give flat ground stripes
            for (int y = SLOPE_DISTANCE; y < RELIEF_SIZE - SLOPE_DISTANCE; y++) {
                for (int x = RELIEF_EDGE; x < RELIEF_EDGE + TILE_SIZE; x++) {
                    final int index = x + y * RELIEF_SIZE;
                    blurredSlopes[index] = blur(slopes, index, 1);
                }
            }
            for (int y = 0; y < TILE_SIZE; y++) {
                for (int x = 0; x < TILE_SIZE; x++) {
                    relief[x | (y << TILE_SIZE_BITS)] = Math.round(256 * blur(blurredSlopes, (x + RELIEF_EDGE) + (y + RELIEF_EDGE) * RELIEF_SIZE, RELIEF_SIZE));
                }
            }
        }

        private static float blur(float[] values, int index, int step) {
            return (values[index - 2 * step] + values[index + 2 * step] + 2 * (values[index - step] + values[index + step]) + 3 * values[index]) / 9;
        }

        /**
         * Get how much higher the ground is in some direction. This is the median of a few columns, so that a single higher or
         * lower one makes no difference.
         */
        private int getRise(int index, int step) {
            final int height = reliefHeights[index];
            final int a = getHeight(index + (SLOPE_DISTANCE - 2) * step, height), b = getHeight(index + (SLOPE_DISTANCE - 1) * step, height), c = getHeight(index + SLOPE_DISTANCE * step, height);
            return Math.max(Math.min(a, b), Math.min(Math.max(a, b), c)) - height;
        }

        private int getHeight(int index, int defaultHeight) {
            final int height = reliefHeights[index];
            return (height != Integer.MAX_VALUE) ? height : defaultHeight;
        }

        /**
         * Combine how much the ground rises on both sides of a column. Something high or deep on only one side is a wall, a
         * building or the edge of a cliff. That does not make the ground next to it a slope.
         *
         * @param tolerance How much more it may rise on one side than on the other.
         */
        private static float getSlope(int before, int after, int tolerance) {
            final int common = ((before > 0) == (after > 0)) ? ((before > 0) ? Math.min(before, after) : Math.max(before, after)) : 0;
            return Math.max(common - tolerance, Math.min(before, common + tolerance)) + Math.max(common - tolerance, Math.min(after, common + tolerance));
        }

        /** Get the amount of light on ground that slopes this much towards the southeast. */
        private static float getRelief(float slope) {
            return Math.max(0.75f, Math.min(1.0f + slope * 0.2f, 1.2f));
        }

        private void addSideColours(Tile tile, int x, int y, int edgeIndex, int terrainHeight, int highest, int lowest, long seed, boolean coverSteepTerrain, boolean topLayersRelativeToTerrain) {
            final int worldX = (tile.getX() << TILE_SIZE_BITS) | x, worldY = (tile.getY() << TILE_SIZE_BITS) | y;
            int stoneHeight = Math.max(terrainHeight - dimension.getTopLayerDepth(worldX, worldY, terrainHeight), minHeight);
            if (coverSteepTerrain) {
                stoneHeight = Math.min(stoneHeight, Math.min(
                        Math.min(terrainHeights[edgeIndex - 1], terrainHeights[edgeIndex + 1]),
                        Math.min(terrainHeights[edgeIndex - EDGE_SIZE], terrainHeights[edgeIndex + EDGE_SIZE])));
            }
            final Terrain terrain = tile.getTerrain(x, y);
            final MixedMaterial mixedMaterial = terrain.isCustom() ? Terrain.getCustomMaterial(terrain.getCustomTerrainIndex()) : null;
            final int topLayerOffset = getTopLayerOffset(mixedMaterial, terrainHeight, topLayersRelativeToTerrain);
            for (int z = highest; z >= lowest; z--) {
                if ((z <= terrainHeight) && (z <= stoneHeight)) {
                    // From here on it is all stone, which is what is shown if there is nothing here. On worlds with high
                    // cliffs or floating islands this saves most of the memory
                    return;
                }
                final int colour;
                short id = 0;
                if (z > terrainHeight) {
                    colour = tile.getBitLayerValue(FloodWithLava.INSTANCE, x, y) ? lavaColour : waterColour;
                } else if ((mixedMaterial != null) && (mixedMaterial.getColour() != null)) {
                    colour = mixedMaterial.getColour();
                } else if (topLayerOffset != 0) {
                    final Material material = mixedMaterial.getMaterial(seed, worldX, worldY, z + topLayerOffset);
                    colour = colourScheme.getColour(material);
                    id = getId(material);
                } else {
                    Material material = terrain.getMaterial(platform, seed, worldX, worldY, z, terrainHeight);
                    if ((z < terrainHeight) && ((material == GRASS_BLOCK) || (material == MYCELIUM) || (material == FARMLAND))) {
                        material = DIRT;
                    }
                    colour = colourScheme.getColour(material);
                    id = getId(material);
                }
                stripMaterials[stripsLength] = id;
                strips[stripsLength++] = colour;
            }
        }

        private void setHeights(Tile tile, int x, int y, int edgeX, int edgeY) {
            final int index = edgeIndex(edgeX, edgeY);
            if (! isPresent(tile, x, y)) {
                tops[index] = minHeight - 1;
                terrainHeights[index] = Integer.MAX_VALUE;
                return;
            }
            final int height = tile.getIntHeight(x, y), fluidLevel = tile.getWaterLevel(x, y);
            terrainHeights[index] = height;
            final boolean opaqueFluid = (! hideFluids) && (fluidLevel > height)
                    && (tile.getBitLayerValue(FloodWithLava.INSTANCE, x, y) || ((! hideFrost) && tile.getBitLayerValue(Frost.INSTANCE, x, y)));
            tops[index] = opaqueFluid ? fluidLevel : height;
        }

        private static boolean isPresent(Tile tile, int x, int y) {
            return (tile != null)
                    && (! tile.getBitLayerValue(org.pepsoft.worldpainter.layers.Void.INSTANCE, x, y))
                    && (! tile.getBitLayerValue(NotPresent.INSTANCE, x, y))
                    && (! tile.getBitLayerValue(NotPresentBlock.INSTANCE, x, y));
        }

        private static int edgeIndex(int x, int y) {
            return (x + 1) + (y + 1) * EDGE_SIZE;
        }

        private final Dimension dimension;
        private final ColourScheme colourScheme;
        private final TileRenderer tileRenderer, tileRendererWithoutPatterns;
        /** By level of detail. */
        private final TileRenderer[] coarseTileRenderers = new TileRenderer[CELL_BITS + 1];
        private final BufferedImage[] coarseImages = new BufferedImage[CELL_BITS + 1];
        private final CustomBiomeManager customBiomeManager;
        private final LayerVisibilityMode layerVisibility;
        private final Set<Layer> hiddenLayers;
        private final Platform platform;
        private final ExistingMap existingMap, existingBuildings;
        private final Builds builds;
        private final boolean hideFrost, hideFluids, markCaves;
        private final CavePreview cavePreview;
        private final int minHeight, stoneColour, deepColour, waterColour, lavaColour, iceColour;
        private final BufferedImage image = new BufferedImage(TILE_SIZE, TILE_SIZE, BufferedImage.TYPE_INT_RGB);
        private final int[] tops = new int[EDGE_SIZE * EDGE_SIZE], terrainHeights = new int[EDGE_SIZE * EDGE_SIZE];
        private final int[] reliefHeights = new int[RELIEF_SIZE * RELIEF_SIZE], relief = new int[TILE_SIZE * TILE_SIZE];
        private final float[] slopes = new float[RELIEF_SIZE * RELIEF_SIZE], blurredSlopes = new float[RELIEF_SIZE * RELIEF_SIZE];
        private int[] strips = new int[TILE_SIZE * TILE_SIZE];
        private short[] stripMaterials = new short[TILE_SIZE * TILE_SIZE];
        private int stripsLength;
        private final BlockPalette palette;
        private final short stoneMaterial, deepMaterial;
        private Material lastMaterial;
        private short lastId;

        /** The colour of the ground above caves near the surface. */
        private static final int CAVE_COLOUR = 0xff5000;
        private static final int EDGE_SIZE = TILE_SIZE + 2, SLOPE_DISTANCE = 4, RELIEF_EDGE = SLOPE_DISTANCE + 2, RELIEF_SIZE = TILE_SIZE + 2 * RELIEF_EDGE, CAVE_WALL_DEPTH = 8;
    }
}
