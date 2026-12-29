package org.pepsoft.worldpainter.exporting;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Tile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.*;
import java.util.concurrent.Semaphore;

/**
 * Makes sure that no more regions are being generated at the same time than fit in memory. How much memory a region needs
 * depends strongly on how high the terrain is, so this looks at the actual terrain of each region.
 */
final class RegionMemoryLimiter {
    RegionMemoryLimiter() {
        final Runtime runtime = Runtime.getRuntime();
        final long available = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory());
        // Leave some room for the garbage collector
        permits = (int) Math.max((available >> 20) * 3 / 4, 1);
        semaphore = new Semaphore(permits, true);
    }

    /**
     * Wrap a task that generates a region, so that it waits until there is enough memory for it. A region that needs
     * more memory than there is will be generated on its own, in the hope that it will fit after all.
     */
    Runnable limit(Dimension dimension, Dimension ceiling, Point regionCoords, Runnable task) {
        final int required = Math.min(getRequiredMemory(dimension, ceiling, regionCoords), permits);
        return () -> {
            if (! semaphore.tryAcquire(required)) {
                logger.debug("Waiting for {} MB of memory for region {},{}", required, regionCoords.x, regionCoords.y);
                semaphore.acquireUninterruptibly(required);
            }
            try {
                task.run();
            } finally {
                semaphore.release(required);
            }
        };
    }

    /**
     * Estimate how much memory is needed to generate a region, in MB.
     */
    static int getRequiredMemory(Dimension dimension, Dimension ceiling, Point regionCoords) {
        long sectionCount = 0;
        for (int tileX = (regionCoords.x << 2) - 1; tileX <= (regionCoords.x << 2) + 4; tileX++) {
            for (int tileY = (regionCoords.y << 2) - 1; tileY <= (regionCoords.y << 2) + 4; tileY++) {
                // Of the tiles around the region only one row of chunks is generated
                final int chunkCount = (((tileX >> 2) == regionCoords.x) ? 8 : 1) * (((tileY >> 2) == regionCoords.y) ? 8 : 1);
                final Tile tile = dimension.getTile(tileX, tileY);
                if (tile != null) {
                    sectionCount += (long) chunkCount * (((Math.min(tile.getHighestIntHeight() + OBJECT_HEIGHT, dimension.getMaxHeight()) - dimension.getMinHeight()) >> 4) + 1);
                }
                final Tile ceilingTile = (ceiling != null) ? ceiling.getTile(tileX, tileY) : null;
                if (ceilingTile != null) {
                    sectionCount += (long) chunkCount * (((ceilingTile.getHighestIntHeight() - ceiling.getMinHeight()) >> 4) + 1);
                }
            }
        }
        return BASE_MEMORY + (int) ((sectionCount * MEMORY_PER_SECTION) >> 20);
    }

    private final int permits;
    private final Semaphore semaphore;

    /** Room for trees and such above the ground, in blocks. */
    private static final int OBJECT_HEIGHT = 32;
    /** What is needed apart from the blocks, in MB. */
    private static final int BASE_MEMORY = 100;
    /** For 16x16x16 blocks, including light and what is needed to save them, in bytes. */
    private static final int MEMORY_PER_SECTION = 4000;
    private static final Logger logger = LoggerFactory.getLogger(RegionMemoryLimiter.class);
}
