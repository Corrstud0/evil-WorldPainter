package org.pepsoft.worldpainter.syncplugin;

/**
 * A rectangle of chunks, including the corners.
 */
record Area(int x1, int z1, int x2, int z2) {
    /**
     * @throws SyncException If the text does not describe an area.
     */
    static Area parse(String text) throws SyncException {
        final String[] parts = text.split(",");
        try {
            final Area area = new Area(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
            if ((parts.length == 4) && (area.x1 <= area.x2) && (area.z1 <= area.z2) && (Math.max(Math.max(-area.x1, area.x2), Math.max(-area.z1, area.z2)) <= 1875000)) {
                return area;
            }
        } catch (ArrayIndexOutOfBoundsException | NumberFormatException e) {
            // Report it below
        }
        throw new SyncException("Invalid area: " + text);
    }

    boolean contains(int x, int z) {
        return (x >= x1) && (x <= x2) && (z >= z1) && (z <= z2);
    }

    boolean containsRegion(int x, int z) {
        return contains(x << 5, z << 5) && contains((x << 5) | 31, (z << 5) | 31);
    }

    boolean intersects(int x1, int z1, int x2, int z2) {
        return (x1 <= this.x2) && (x2 >= this.x1) && (z1 <= this.z2) && (z2 >= this.z1);
    }

    boolean intersectsRegion(int x, int z) {
        return (x >= (x1 >> 5)) && (x <= (x2 >> 5)) && (z >= (z1 >> 5)) && (z <= (z2 >> 5));
    }

    @Override
    public String toString() {
        return x1 + "," + z1 + "," + x2 + "," + z2;
    }

    String getDescription() {
        final int width = x2 - x1 + 1, depth = z2 - z1 + 1;
        return "%,d x %,d blocks (%,d chunks), from x %d, z %d to x %d, z %d".formatted(width * 16, depth * 16, (long) width * depth, x1 << 4, z1 << 4, (x2 << 4) + 15, (z2 << 4) + 15);
    }
}
