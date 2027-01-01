package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Terrain;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.layers.Biome;
import org.pepsoft.worldpainter.layers.FloodWithLava;
import org.pepsoft.worldpainter.layers.Layer;
import org.pepsoft.worldpainter.layers.NotPresent;
import org.pepsoft.worldpainter.layers.NotPresentBlock;
import org.pepsoft.worldpainter.layers.ReadOnly;
import org.pepsoft.worldpainter.layers.Void;

import java.awt.*;
import java.util.List;
import java.util.*;
import java.util.function.BooleanSupplier;

import static org.pepsoft.worldpainter.Constants.*;

/**
 * An area of columns that are connected to each other and at about the same height. Every column of the area has the same
 * area, so it does not matter from which one it is determined.
 */
class ConnectedArea {
    ConnectedArea() {
        // Do nothing
    }

    /**
     * Find the area that a column is part of. Columns that are locked, that are not there, or that are excluded by the
     * filter are not part of any area.
     *
     * @param maxStep    How many blocks columns next to each other may differ in height to be connected.
     * @param sameGround Whether to include only columns with the same type of terrain.
     * @param filter     The filter to apply, or {@code null}.
     * @param maxCount   Stop when this many columns have been found.
     * @param cancelled  Checked regularly to determine whether to stop.
     * @return The area, or {@code null} if the column is not part of any, or if it was cancelled.
     */
    static ConnectedArea find(Dimension dimension, int x, int y, int maxStep, boolean sameGround, Filter filter, int maxCount, BooleanSupplier cancelled) {
        return find(dimension, x, y, new Criteria(maxStep, Criteria.UNLIMITED, sameGround, false, false, true), filter, maxCount, cancelled);
    }

    /**
     * Find the area that a column is part of. Columns that are not there, or that are excluded by the filter are not part
     * of any area.
     *
     * @param criteria  What columns must have in common to be part of the same area.
     * @param filter    The filter to apply, or {@code null}.
     * @param maxCount  Stop when this many columns have been found.
     * @param cancelled Checked regularly to determine whether to stop.
     * @return The area, or {@code null} if the column is not part of any, or if it was cancelled.
     */
    static ConnectedArea find(Dimension dimension, int x, int y, Criteria criteria, Filter filter, int maxCount, BooleanSupplier cancelled) {
        final Tile firstTile = dimension.getTile(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS);
        if (firstTile == null) {
            return null;
        }
        final ConnectedArea area = new ConnectedArea();
        final Search search = new Search(dimension, criteria.match(dimension, firstTile, x & TILE_SIZE_MASK, y & TILE_SIZE_MASK), filter);
        final Part firstPart = search.getPart(firstTile.getX(), firstTile.getY());
        final int firstIndex = getIndex(x & TILE_SIZE_MASK, y & TILE_SIZE_MASK);
        if (! search.isAllowed(firstPart, firstIndex)) {
            return null;
        }
        search.add(firstPart, firstIndex);
        // One tile at a time, because that is much faster than going back and forth between them
        while (! search.pending.isEmpty()) {
            if (cancelled.getAsBoolean()) {
                return null;
            } else if (search.count >= maxCount) {
                area.complete = false;
                break;
            }
            search.process(search.pending.poll());
        }
        search.parts.values().forEach(area::add);
        return area;
    }

    /**
     * Find all columns that have something in common with a column, whether they are connected to it or not.
     *
     * @param criteria What the columns must have in common. Steps in height do not matter.
     * @see #find(Dimension, int, int, Criteria, Filter, int, BooleanSupplier)
     */
    static ConnectedArea findEverywhere(Dimension dimension, int x, int y, Criteria criteria, Filter filter, int maxCount, BooleanSupplier cancelled) {
        final Tile firstTile = dimension.getTile(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS);
        if (firstTile == null) {
            return null;
        }
        final Search search = new Search(dimension, criteria.match(dimension, firstTile, x & TILE_SIZE_MASK, y & TILE_SIZE_MASK), filter);
        if (! search.isAllowed(search.load(firstTile), getIndex(x & TILE_SIZE_MASK, y & TILE_SIZE_MASK))) {
            return null;
        }
        final ConnectedArea area = new ConnectedArea();
        // The nearest tiles first, in case there are too many
        final List<Tile> tiles = new ArrayList<>(dimension.getTiles());
        tiles.sort(Comparator.comparingLong(tile -> {
            final long dx = tile.getX() - firstTile.getX(), dy = tile.getY() - firstTile.getY();
            return dx * dx + dy * dy;
        }));
        for (Tile tile: tiles) {
            if (cancelled.getAsBoolean()) {
                return null;
            } else if (area.count >= maxCount) {
                area.complete = false;
                break;
            }
            final Part part = search.load(tile);
            for (int i = part.blocked.nextClearBit(0); i < COLUMNS_PER_TILE; i = part.blocked.nextClearBit(i + 1)) {
                if (search.isAllowed(part, i)) {
                    part.columns.set(i);
                }
            }
            part.count = part.columns.cardinality();
            area.add(part);
        }
        return area;
    }

    private void add(Part part) {
        if ((part != null) && (part.count > 0)) {
            parts.put(new Point(part.x, part.y), part);
            count += part.count;
            // No longer needed
            part.heights = null;
            part.queue = null;
            part.blocked = null;
        }
    }

    /**
     * Add a row of columns. May overlap with what is already there.
     *
     * @param x1 The x coordinate of the first one.
     * @param x2 The x coordinate of the last one.
     */
    final void addRow(int x1, int x2, int y) {
        for (int tileX = x1 >> TILE_SIZE_BITS; tileX <= x2 >> TILE_SIZE_BITS; tileX++) {
            final Part part = parts.computeIfAbsent(new Point(tileX, y >> TILE_SIZE_BITS), coords -> new Part(coords.x, coords.y));
            final int from = Math.max(x1 - (tileX << TILE_SIZE_BITS), 0), to = Math.min(x2 - (tileX << TILE_SIZE_BITS), TILE_SIZE_MASK), previousCount = part.count;
            final int start = getIndex(0, y & TILE_SIZE_MASK);
            for (int x = from; x <= to; x++) {
                if (! part.columns.get(start + x)) {
                    part.count++;
                }
            }
            part.columns.set(start + from, start + to + 1);
            count += part.count - previousCount;
        }
    }

    /**
     * Remove columns that don't exist or are excluded by a filter.
     *
     * @param filter The filter to apply, or {@code null}.
     */
    final void removeExcluded(Dimension dimension, Filter filter) {
        for (Iterator<Part> i = parts.values().iterator(); i.hasNext(); ) {
            final Part part = i.next();
            final Tile tile = dimension.getTile(part.x, part.y);
            final int previousCount = part.columns.cardinality();
            if (tile == null) {
                part.columns.clear();
            } else {
                for (Layer layer: ABSENT_LAYERS) {
                    if (tile.hasLayer(layer)) {
                        for (int j = part.columns.nextSetBit(0); j >= 0; j = part.columns.nextSetBit(j + 1)) {
                            if (tile.getBitLayerValue(layer, j & TILE_SIZE_MASK, j >> TILE_SIZE_BITS)) {
                                part.columns.clear(j);
                            }
                        }
                    }
                }
                if (filter != null) {
                    for (int j = part.columns.nextSetBit(0); j >= 0; j = part.columns.nextSetBit(j + 1)) {
                        if (filter.modifyStrength((part.x << TILE_SIZE_BITS) | (j & TILE_SIZE_MASK), (part.y << TILE_SIZE_BITS) | (j >> TILE_SIZE_BITS), 1.0f) <= 0.0f) {
                            part.columns.clear(j);
                        }
                    }
                }
            }
            count -= previousCount - part.columns.cardinality();
            if (part.columns.isEmpty()) {
                i.remove();
            }
        }
    }

    /**
     * Add a column that is not part of the area yet.
     */
    final void add(int x, int y) {
        parts.computeIfAbsent(new Point(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS), coords -> new Part(coords.x, coords.y)).columns.set(getIndex(x & TILE_SIZE_MASK, y & TILE_SIZE_MASK));
        count++;
    }

    boolean contains(int x, int y) {
        final Part part = parts.get(new Point(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS));
        return (part != null) && part.columns.get(getIndex(x & TILE_SIZE_MASK, y & TILE_SIZE_MASK));
    }

    /**
     * Whether a column that is part of the area is next to one that is not.
     *
     * @param x The x coordinate of the column relative to the tile.
     * @param y The y coordinate of the column relative to the tile.
     */
    boolean isEdge(Part part, int x, int y) {
        if ((x > 0) && (x < TILE_SIZE_MASK) && (y > 0) && (y < TILE_SIZE_MASK)) {
            final int index = getIndex(x, y);
            return ! (part.columns.get(index - 1) && part.columns.get(index + 1) && part.columns.get(index - TILE_SIZE) && part.columns.get(index + TILE_SIZE));
        }
        x += part.x << TILE_SIZE_BITS;
        y += part.y << TILE_SIZE_BITS;
        return ! (contains(x - 1, y) && contains(x + 1, y) && contains(x, y - 1) && contains(x, y + 1));
    }

    /**
     * Create a highlight of this area, or if it is very large, of the part of it around a location.
     */
    Highlight createHighlight(Point location) {
        int lowestX = Integer.MAX_VALUE, lowestY = Integer.MAX_VALUE, highestX = Integer.MIN_VALUE, highestY = Integer.MIN_VALUE;
        for (Point coords: parts.keySet()) {
            lowestX = Math.min(lowestX, coords.x);
            lowestY = Math.min(lowestY, coords.y);
            highestX = Math.max(highestX, coords.x);
            highestY = Math.max(highestY, coords.y);
        }
        lowestX = Math.max(lowestX, (location.x >> TILE_SIZE_BITS) - HIGHLIGHT_RADIUS);
        lowestY = Math.max(lowestY, (location.y >> TILE_SIZE_BITS) - HIGHLIGHT_RADIUS);
        highestX = Math.min(highestX, (location.x >> TILE_SIZE_BITS) + HIGHLIGHT_RADIUS);
        highestY = Math.min(highestY, (location.y >> TILE_SIZE_BITS) + HIGHLIGHT_RADIUS);
        final int width = (highestX - lowestX + 1) * TILE_SIZE, height = (highestY - lowestY + 1) * TILE_SIZE, stride = Highlight.getStride(width);
        final int[] bits = new int[stride * height];
        for (Part part: parts.values()) {
            if ((part.x < lowestX) || (part.y < lowestY) || (part.x > highestX) || (part.y > highestY)) {
                continue;
            }
            final int start = (((part.x - lowestX) * TILE_SIZE) >> 5) + (part.y - lowestY) * TILE_SIZE * stride;
            final long[] columns = part.columns.toLongArray();
            for (int i = 0; i < columns.length; i++) {
                // There are two of these per row of a tile
                final int target = start + (i >> 1) * stride + (i & 1) * 2;
                bits[target] = (int) columns[i];
                bits[target + 1] = (int) (columns[i] >>> 32);
            }
        }
        return new Highlight(lowestX * TILE_SIZE, lowestY * TILE_SIZE, width, height, bits, isTooLarge() ? Highlight.Style.PROBLEM : Highlight.Style.AREA);
    }

    /**
     * Paint anything that should be shown on the map in addition to the columns, in world coordinates.
     */
    void paint(Graphics2D g2) {
        // Nothing by default
    }

    /**
     * Indicate that this is only a part of the area, because it is too large.
     */
    final void setIncomplete() {
        complete = false;
    }

    /**
     * Indicate that it is not a problem if this is only a part of the area.
     */
    final void setLargeAllowed() {
        largeAllowed = true;
    }

    /**
     * Whether this area is so large that it can't be used.
     */
    final boolean isTooLarge() {
        return ! (complete || largeAllowed);
    }

    /**
     * Get the number of columns.
     */
    int getCount() {
        return count;
    }

    /**
     * Whether this is the whole area, as opposed to only a part of it because it is too large.
     */
    boolean isComplete() {
        return complete;
    }

    Collection<Part> getParts() {
        return parts.values();
    }

    private static int getIndex(int x, int y) {
        return x | (y << TILE_SIZE_BITS);
    }

    private final Map<Point, Part> parts = new HashMap<>();
    private int count;
    private boolean complete = true, largeAllowed;

    /** Locked chunks, and where there is no ground. */
    static final List<Layer> BLOCKING_LAYERS = Arrays.asList(ReadOnly.INSTANCE, NotPresent.INSTANCE, NotPresentBlock.INSTANCE, Void.INSTANCE);
    /** Where there is no ground. */
    private static final List<Layer> ABSENT_LAYERS = Arrays.asList(NotPresent.INSTANCE, NotPresentBlock.INSTANCE, Void.INSTANCE);
    private static final int COLUMNS_PER_TILE = TILE_SIZE * TILE_SIZE;
    /** In tiles. */
    private static final int HIGHLIGHT_RADIUS = 20;

    /**
     * The part of an area that is on one tile.
     */
    /**
     * Remember the heights before changing them, so that water can {@link WaterFlow#flow() flow} to ground that is lowered.
     *
     * @return {@code null} if the user does not want that.
     */
    final WaterFlow rememberHeights(Dimension dimension) {
        if (! WaterFlow.isEnabled()) {
            return null;
        }
        final WaterFlow waterFlow = new WaterFlow(dimension);
        getParts().forEach(part -> waterFlow.rememberTile(part.x, part.y));
        return waterFlow;
    }

    static final class Part {
        Part(int x, int y) {
            this.x = x;
            this.y = y;
        }

        /** The coordinates of the tile. */
        final int x, y;
        /** Which columns are part of the area: x plus 128 times y, relative to the tile. */
        final BitSet columns = new BitSet(COLUMNS_PER_TILE);

        // Only used while searching
        private int[] heights;
        private BitSet blocked;
        private int[] queue = new int[256];
        private int queueStart, queueSize, count;
        private boolean pending;
    }

    private static final class Search {
        Search(Dimension dimension, Match match, Filter filter) {
            this.dimension = dimension;
            this.match = match;
            maxStep = match.criteria.maxStep;
            this.filter = filter;
        }

        /**
         * Process all columns of a tile that have been found so far, and those that are found on it because of that.
         */
        void process(Part part) {
            part.pending = false;
            while (part.queueSize > 0) {
                final int index = part.queue[part.queueStart], height = getHeights(part)[index];
                part.queueStart = (part.queueStart + 1) & (part.queue.length - 1);
                part.queueSize--;
                final int x = index & TILE_SIZE_MASK, y = index >> TILE_SIZE_BITS;
                if (x > 0) {
                    visit(part, index - 1, height);
                } else {
                    visit(getPart(part.x - 1, part.y), index + TILE_SIZE_MASK, height);
                }
                if (x < TILE_SIZE_MASK) {
                    visit(part, index + 1, height);
                } else {
                    visit(getPart(part.x + 1, part.y), index - TILE_SIZE_MASK, height);
                }
                if (y > 0) {
                    visit(part, index - TILE_SIZE, height);
                } else {
                    visit(getPart(part.x, part.y - 1), index + (COLUMNS_PER_TILE - TILE_SIZE), height);
                }
                if (y < TILE_SIZE_MASK) {
                    visit(part, index + TILE_SIZE, height);
                } else {
                    visit(getPart(part.x, part.y + 1), index - (COLUMNS_PER_TILE - TILE_SIZE), height);
                }
            }
        }

        private void visit(Part part, int index, int height) {
            if ((part != null) && (! part.columns.get(index)) && (Math.abs(getHeights(part)[index] - height) <= maxStep) && isAllowed(part, index)) {
                add(part, index);
            }
        }

        void add(Part part, int index) {
            part.columns.set(index);
            part.count++;
            count++;
            if (part.queueSize == part.queue.length) {
                final int[] queue = new int[part.queue.length * 2];
                for (int i = 0; i < part.queueSize; i++) {
                    queue[i] = part.queue[(part.queueStart + i) & (part.queue.length - 1)];
                }
                part.queue = queue;
                part.queueStart = 0;
            }
            part.queue[(part.queueStart + part.queueSize++) & (part.queue.length - 1)] = index;
            if (! part.pending) {
                part.pending = true;
                pending.add(part);
            }
        }

        boolean isAllowed(Part part, int index) {
            if (part.blocked.get(index)) {
                return false;
            }
            if ((filter != null) && (filter.modifyStrength((part.x << TILE_SIZE_BITS) | (index & TILE_SIZE_MASK), (part.y << TILE_SIZE_BITS) | (index >> TILE_SIZE_BITS), 1.0f) <= 0.0f)) {
                // Don't ask again
                part.blocked.set(index);
                return false;
            }
            return true;
        }

        /**
         * Get what is known about a tile, or {@code null} if it doesn't exist.
         */
        Part getPart(int x, int y) {
            if ((lastPart != null) && (lastPart.x == x) && (lastPart.y == y)) {
                return lastPart;
            }
            final Point coords = new Point(x, y);
            Part part = parts.get(coords);
            if ((part == null) && (! parts.containsKey(coords))) {
                final Tile tile = dimension.getTile(x, y);
                part = (tile != null) ? load(tile) : null;
                parts.put(coords, part);
            }
            if (part != null) {
                lastPart = part;
            }
            return part;
        }

        Part load(Tile tile) {
            final Part part = new Part(tile.getX(), tile.getY());
            part.blocked = match.getBlocked(tile);
            return part;
        }

        /** Get the heights of a tile. Only those of the last tiles are kept, because a map can have a great many. */
        private int[] getHeights(Part part) {
            if (part.heights == null) {
                final Tile tile = dimension.getTile(part.x, part.y);
                part.heights = new int[COLUMNS_PER_TILE];
                for (int i = 0; i < COLUMNS_PER_TILE; i++) {
                    part.heights[i] = tile.getIntHeight(i & TILE_SIZE_MASK, i >> TILE_SIZE_BITS);
                }
                partsWithHeights.add(part);
                final int[] heights = part.heights;
                if (partsWithHeights.size() > MAX_PARTS_WITH_HEIGHTS) {
                    partsWithHeights.poll().heights = null;
                }
                return heights;
            }
            return part.heights;
        }

        final Map<Point, Part> parts = new HashMap<>();
        final Deque<Part> pending = new ArrayDeque<>();
        int count;
        private final Dimension dimension;
        private final Match match;
        private final int maxStep;
        private final Filter filter;
        private final Deque<Part> partsWithHeights = new ArrayDeque<>();
        private Part lastPart;

        /** 64 MB. */
        private static final int MAX_PARTS_WITH_HEIGHTS = 1000;
    }

    /**
     * What the columns of an area have in common.
     */
    static final class Criteria {
        /**
         * @param maxStep       How many blocks columns next to each other may differ in height.
         * @param maxDifference How many blocks columns may differ in height from the first one.
         * @param sameGround    Whether to include only columns with the same type of terrain.
         * @param sameBiome     Whether to include only columns with the same biome.
         * @param sameFluid     Whether to include only columns that are, like the first one, dry or below water or lava.
         * @param excludeLocked Whether to leave out locked chunks.
         */
        Criteria(int maxStep, int maxDifference, boolean sameGround, boolean sameBiome, boolean sameFluid, boolean excludeLocked) {
            this.maxStep = maxStep;
            this.maxDifference = maxDifference;
            this.sameGround = sameGround;
            this.sameBiome = sameBiome;
            this.sameFluid = sameFluid;
            this.excludeLocked = excludeLocked;
        }

        private Match match(Dimension dimension, Tile tile, int x, int y) {
            return new Match(this, dimension, tile, x, y);
        }

        private final int maxStep, maxDifference;
        private final boolean sameGround, sameBiome, sameFluid, excludeLocked;

        static final int UNLIMITED = Integer.MAX_VALUE;
    }

    /**
     * The criteria together with the properties of the first column.
     */
    private static final class Match {
        Match(Criteria criteria, Dimension dimension, Tile tile, int x, int y) {
            this.criteria = criteria;
            this.dimension = dimension;
            terrain = tile.getTerrain(x, y);
            height = tile.getIntHeight(x, y);
            biome = criteria.sameBiome ? getBiome(tile, x, y) : 0;
            fluid = getFluid(tile, x, y);
        }

        /** Get the columns of a tile that can't be part of the area. */
        BitSet getBlocked(Tile tile) {
            final BitSet blocked = new BitSet(COLUMNS_PER_TILE);
            final List<Layer> layers = new ArrayList<>(criteria.excludeLocked ? BLOCKING_LAYERS : ABSENT_LAYERS);
            layers.removeIf(layer -> ! tile.hasLayer(layer));
            for (int i = 0; i < COLUMNS_PER_TILE; i++) {
                if (isBlocked(tile, layers, i & TILE_SIZE_MASK, i >> TILE_SIZE_BITS)) {
                    blocked.set(i);
                }
            }
            return blocked;
        }

        private boolean isBlocked(Tile tile, List<Layer> layers, int x, int y) {
            if ((criteria.sameGround && (tile.getTerrain(x, y) != terrain))
                    || ((criteria.maxDifference != Criteria.UNLIMITED) && (Math.abs(tile.getIntHeight(x, y) - height) > criteria.maxDifference))
                    || (criteria.sameFluid && (getFluid(tile, x, y) != fluid))
                    || (criteria.sameBiome && (getBiome(tile, x, y) != biome))) {
                return true;
            }
            for (Layer layer: layers) {
                if (tile.getBitLayerValue(layer, x, y)) {
                    return true;
                }
            }
            return false;
        }

        private int getBiome(Tile tile, int x, int y) {
            final int biome = tile.getLayerValue(Biome.INSTANCE, x, y);
            return (biome != Biome.INSTANCE.getDefaultValue()) ? biome : dimension.getAutoBiome(tile, x, y);
        }

        private static Fluid getFluid(Tile tile, int x, int y) {
            return (tile.getWaterLevel(x, y) <= tile.getIntHeight(x, y)) ? Fluid.NONE : (tile.getBitLayerValue(FloodWithLava.INSTANCE, x, y) ? Fluid.LAVA : Fluid.WATER);
        }

        final Criteria criteria;
        private final Dimension dimension;
        private final Terrain terrain;
        private final int height, biome;
        private final Fluid fluid;

        private enum Fluid {NONE, WATER, LAVA}
    }
}
