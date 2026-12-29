package org.pepsoft.worldpainter.sync;

import org.pepsoft.worldpainter.sync.SyncClient.SyncException;

import java.awt.*;
import java.util.Collection;

/**
 * A rectangle of chunks, including the corners.
 */
final class MapArea {
    MapArea(int x1, int z1, int x2, int z2) {
        this.x1 = x1;
        this.z1 = z1;
        this.x2 = x2;
        this.z2 = z2;
    }

    /**
     * Parse an area, in the format that is used by the plugin.
     */
    static MapArea parse(String text) throws SyncException {
        final String[] parts = text.split(",");
        try {
            return new MapArea(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
        } catch (ArrayIndexOutOfBoundsException | NumberFormatException e) {
            throw new SyncException("The server sent an invalid area.");
        }
    }

    /**
     * Get the smallest area that contains all of a number of chunks and the ones around them, and that consists of whole
     * tiles.
     */
    static MapArea around(Collection<Point> chunks, int margin) {
        int x1 = Integer.MAX_VALUE, z1 = Integer.MAX_VALUE, x2 = Integer.MIN_VALUE, z2 = Integer.MIN_VALUE;
        for (Point coords: chunks) {
            x1 = Math.min(x1, coords.x);
            z1 = Math.min(z1, coords.y);
            x2 = Math.max(x2, coords.x);
            z2 = Math.max(z2, coords.y);
        }
        return new MapArea((x1 - margin) & ~7, (z1 - margin) & ~7, (x2 + margin) | 7, (z2 + margin) | 7);
    }

    boolean contains(int chunkX, int chunkZ) {
        return (chunkX >= x1) && (chunkX <= x2) && (chunkZ >= z1) && (chunkZ <= z2);
    }

    boolean containsTile(int tileX, int tileY) {
        return contains(tileX << 3, tileY << 3) && contains((tileX << 3) | 7, (tileY << 3) | 7);
    }

    boolean intersectsTile(int tileX, int tileY) {
        return (tileX >= (x1 >> 3)) && (tileX <= (x2 >> 3)) && (tileY >= (z1 >> 3)) && (tileY <= (z2 >> 3));
    }

    long getChunkCount() {
        return (x2 - x1 + 1L) * (z2 - z1 + 1L);
    }

    String getDescription() {
        return String.format("%,d x %,d blocks, from x %d, z %d to x %d, z %d", (x2 - x1 + 1L) * 16, (z2 - z1 + 1L) * 16, x1 << 4, z1 << 4, (x2 << 4) + 15, (z2 << 4) + 15);
    }

    /**
     * Get the area in the format that is used by the plugin.
     */
    @Override
    public String toString() {
        return x1 + "," + z1 + "," + x2 + "," + z2;
    }

    final int x1, z1, x2, z2;
}
