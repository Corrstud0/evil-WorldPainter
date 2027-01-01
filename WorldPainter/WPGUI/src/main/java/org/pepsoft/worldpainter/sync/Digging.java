package org.pepsoft.worldpainter.sync;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.sync.Builds.*;
import org.pepsoft.worldpainter.sync.Cellar.ChunkCellar;

import java.awt.*;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static org.pepsoft.worldpainter.Constants.*;

/**
 * What digging a hole for the cellar of a build would do to the ground in some location.
 */
public final class Digging {
    private Digging(int blockCount, int depth, boolean cave, boolean caveUnknown, boolean water, boolean uncovered) {
        this.blockCount = blockCount;
        this.depth = depth;
        this.cave = cave;
        this.caveUnknown = caveUnknown;
        this.water = water;
        this.uncovered = uncovered;
    }

    /**
     * @param newBuilds What there would be if it is put there.
     * @param target    Where it would be put, compared to where it is now.
     */
    public static Digging check(Dimension dimension, Builds newBuilds, BuildSelection selection, Placement target) {
        final ExistingMap existingMap = ExistingMap.get(dimension.getWorld());
        // Per column the lowest and highest level that is dug out
        final Map<Point, int[]> columns = new HashMap<>();
        int count = 0, uncoveredCount = 0, depth = 0;
        boolean water = false;
        for (BuildSelection.Part part: selection.parts) {
            final Cellar cellar = part.blocks.cellar;
            if (cellar == null) {
                continue;
            }
            final Placement placement = (part.placement != null) ? part.placement.add(target) : target;
            final int shift = part.blocks.getShift(dimension, newBuilds, placement) + dimension.getMinHeight();
            for (ChunkCellar chunk: cellar.getChunks()) {
                final ChunkBlocks blocks = part.blocks.getChunk(ObjectGroups.getKey(chunk.x, chunk.z));
                for (int position: IntStream.concat(Arrays.stream(chunk.open), Arrays.stream(blocks.positions).filter(chunk::contains)).toArray()) {
                    final int sourceX = (chunk.x << 4) | (position & 0xf), sourceZ = (chunk.z << 4) | ((position >> 4) & 0xf);
                    final int x = placement.getX(sourceX, sourceZ), z = placement.getZ(sourceX, sourceZ), y = (position >> 8) + shift;
                    final int height = dimension.getIntHeightAt(x, z, Integer.MIN_VALUE);
                    if (height == Integer.MIN_VALUE) {
                        continue;
                    }
                    final int ground = height + newBuilds.getRise(x, z);
                    if (y > ground) {
                        uncoveredCount++;
                        continue;
                    }
                    count++;
                    depth = Math.max(depth, ground - y + 1);
                    water |= dimension.getWaterLevelAt(x, z) > ground;
                    final int[] range = columns.computeIfAbsent(new Point(x, z), key -> new int[] {y, y});
                    range[0] = Math.min(range[0], y);
                    range[1] = Math.max(range[1], y);
                }
            }
        }
        final Set<Point> tiles = new HashSet<>();
        for (Point column: columns.keySet()) {
            for (int direction = 0; direction < 4; direction++) {
                final int x = column.x + DX[direction], z = column.y + DZ[direction];
                tiles.add(new Point(x >> TILE_SIZE_BITS, z >> TILE_SIZE_BITS));
                if (! columns.containsKey(new Point(x, z))) {
                    final int height = dimension.getIntHeightAt(x, z, Integer.MIN_VALUE);
                    water |= (height != Integer.MIN_VALUE) && (dimension.getWaterLevelAt(x, z) > height) && (dimension.getWaterLevelAt(x, z) >= columns.get(column)[0]);
                }
            }
        }
        final boolean[] cave = new boolean[1];
        boolean caveUnknown = (existingMap == null) || (! existingMap.hasCaves());
        for (Point tile: tiles) {
            if (caveUnknown || existingMap.getMissingCaves().contains(tile)) {
                caveUnknown = true;
                break;
            }
            existingMap.visitCaves(dimension, tile.x, tile.y, (index, low, high, ceiling, floor) -> {
                final int x = (tile.x << TILE_SIZE_BITS) | (index & TILE_SIZE_MASK), z = (tile.y << TILE_SIZE_BITS) | (index >> TILE_SIZE_BITS);
                for (int direction = 0; (! cave[0]) && (direction < 5); direction++) {
                    final int[] range = columns.get((direction < 4) ? new Point(x + DX[direction], z + DZ[direction]) : new Point(x, z));
                    final int margin = (direction < 4) ? 0 : 1;
                    cave[0] = (range != null) && (low <= range[1] + margin) && (high >= range[0] - margin);
                }
            });
        }
        return new Digging(count, depth, cave[0], caveUnknown && (! columns.isEmpty()), water, uncoveredCount * 5 > uncoveredCount + count);
    }

    /** How many blocks are dug out, or replaced by those of the build. */
    public final int blockCount;
    /** How far below the surface it goes. */
    public final int depth;
    /** Whether it runs into a cave, and whether that is not known. */
    public final boolean cave, caveUnknown;
    /** Whether there is water above or next to it. */
    public final boolean water;
    /** Whether a large part of it would not be in the ground, because that is lower there. */
    public final boolean uncovered;

    private static final int[] DX = {1, -1, 0, 0}, DZ = {0, 0, 1, -1};
}
