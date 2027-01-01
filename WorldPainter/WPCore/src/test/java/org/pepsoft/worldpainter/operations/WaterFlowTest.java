package org.pepsoft.worldpainter.operations;

import org.junit.Test;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.TestData;
import org.pepsoft.worldpainter.layers.FloodWithLava;
import org.pepsoft.worldpainter.layers.ReadOnly;

import java.awt.*;

import static org.junit.Assert.*;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE;

public class WaterFlowTest {
    /** Water flows to an island that is lowered, but not to a pit that was already dry. */
    @Test
    public void testOnlyLoweredGround() {
        final Dimension dimension = createSea(false);
        setHeight(dimension, 60, 60, 20, 30); // The pit, with a wall of one block around it
        final WaterFlow waterFlow = new WaterFlow(dimension);
        waterFlow.remember(0, 0, TILE_SIZE - 1, TILE_SIZE - 1);
        setHeight(dimension, 20, 20, 10, 40);
        setHeight(dimension, 65, 65, 5, 20);
        assertEquals(100, waterFlow.flow());
        assertEquals(62, dimension.getWaterLevelAt(25, 25));
        assertEquals(0, dimension.getWaterLevelAt(67, 67));
    }

    /** Lava stays lava, and protected chunks stay dry. */
    @Test
    public void testLavaAndReadOnly() {
        final Dimension dimension = createSea(true);
        dimension.setBitLayerValueAt(ReadOnly.INSTANCE, 16, 16, true);
        final WaterFlow waterFlow = new WaterFlow(dimension);
        waterFlow.remember(0, 0, TILE_SIZE - 1, TILE_SIZE - 1);
        setHeight(dimension, 20, 20, 20, 40);
        assertEquals(20 * 20 - 12 * 12, waterFlow.flow());
        assertEquals(62, dimension.getWaterLevelAt(35, 35));
        assertTrue(dimension.getBitLayerValueAt(FloodWithLava.INSTANCE, 35, 35));
        assertEquals(0, dimension.getWaterLevelAt(25, 25));
    }

    /** Everywhere, water also flows to what was lowered before. */
    @Test
    public void testEverywhere() throws Exception {
        final Dimension dimension = createSea(false);
        setHeight(dimension, 20, 20, 20, 40);
        assertEquals(20 * 20, WaterFlow.flowEverywhere(dimension, null, null));
        assertEquals(0, WaterFlow.flowEverywhere(dimension, null, null));
    }

    /** A sea (or lava) at 62 with two islands, which are dry. */
    private static Dimension createSea(boolean lava) {
        final Dimension dimension = TestData.createDimension(new Rectangle(0, 0, TILE_SIZE, TILE_SIZE), 40);
        for (int x = 0; x < TILE_SIZE; x++) {
            for (int y = 0; y < TILE_SIZE; y++) {
                final boolean land = ((x >= 20) && (x < 40) && (y >= 20) && (y < 40)) || ((x >= 50) && (x < 90) && (y >= 50) && (y < 90));
                dimension.setHeightAt(x, y, land ? 70 : 40);
                dimension.setWaterLevelAt(x, y, land ? 0 : 62);
                dimension.setBitLayerValueAt(FloodWithLava.INSTANCE, x, y, lava && (! land));
            }
        }
        return dimension;
    }

    private static void setHeight(Dimension dimension, int x, int y, int size, int height) {
        for (int dx = 0; dx < size; dx++) {
            for (int dy = 0; dy < size; dy++) {
                dimension.setHeightAt(x + dx, y + dy, height);
            }
        }
    }
}
