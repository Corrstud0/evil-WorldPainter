package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Terrain;
import org.pepsoft.worldpainter.Tile;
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
        final Tile firstTile = dimension.getTile(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS);
        if (firstTile == null) {
            return null;
        }
        final ConnectedArea area = new ConnectedArea();
        final Search search = new Search(dimension, maxStep, sameGround ? firstTile.getTerrain(x & TILE_SIZE_MASK, y & TILE_SIZE_MASK) : null, filter);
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
        for (Part part: search.parts.values()) {
            if ((part != null) && (part.count > 0)) {
                area.parts.put(new Point(part.x, part.y), part);
                area.count += part.count;
                // No longer needed
                part.heights = null;
                part.queue = null;
                part.blocked = null;
            }
        }
        return area;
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
        return new Highlight(lowestX * TILE_SIZE, lowestY * TILE_SIZE, width, height, bits, complete ? Highlight.Style.AREA : Highlight.Style.PROBLEM);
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
    private boolean complete = true;

    /** Locked chunks, and where there is no ground. */
    static final List<Layer> BLOCKING_LAYERS = Arrays.asList(ReadOnly.INSTANCE, NotPresent.INSTANCE, NotPresentBlock.INSTANCE, Void.INSTANCE);
    private static final int COLUMNS_PER_TILE = TILE_SIZE * TILE_SIZE;
    /** In tiles. */
    private static final int HIGHLIGHT_RADIUS = 20;

    /**
     * The part of an area that is on one tile.
     */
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
        Search(Dimension dimension, int maxStep, Terrain terrain, Filter filter) {
            this.dimension = dimension;
            this.maxStep = maxStep;
            this.terrain = terrain;
            this.filter = filter;
        }

        /**
         * Process all columns of a tile that have been found so far, and those that are found on it because of that.
         */
        void process(Part part) {
            part.pending = false;
            while (part.queueSize > 0) {
                final int index = part.queue[part.queueStart], height = part.heights[index];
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
            if ((part != null) && (! part.columns.get(index)) && (Math.abs(part.heights[index] - height) <= maxStep) && isAllowed(part, index)) {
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

        private Part load(Tile tile) {
            final Part part = new Part(tile.getX(), tile.getY());
            part.heights = new int[COLUMNS_PER_TILE];
            part.blocked = new BitSet(COLUMNS_PER_TILE);
            final List<Layer> layers = new ArrayList<>(BLOCKING_LAYERS);
            layers.removeIf(layer -> ! tile.hasLayer(layer));
            for (int y = 0; y < TILE_SIZE; y++) {
                for (int x = 0; x < TILE_SIZE; x++) {
                    final int index = getIndex(x, y);
                    part.heights[index] = tile.getIntHeight(x, y);
                    boolean blocked = (terrain != null) && (tile.getTerrain(x, y) != terrain);
                    for (int i = 0; (i < layers.size()) && (! blocked); i++) {
                        blocked = tile.getBitLayerValue(layers.get(i), x, y);
                    }
                    if (blocked) {
                        part.blocked.set(index);
                    }
                }
            }
            return part;
        }

        final Map<Point, Part> parts = new HashMap<>();
        final Deque<Part> pending = new ArrayDeque<>();
        int count;
        private final Dimension dimension;
        private final int maxStep;
        private final Terrain terrain;
        private final Filter filter;
        private Part lastPart;
    }
}
