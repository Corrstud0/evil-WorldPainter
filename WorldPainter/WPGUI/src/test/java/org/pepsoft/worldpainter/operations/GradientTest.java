package org.pepsoft.worldpainter.operations;

import org.junit.Test;
import org.pepsoft.worldpainter.Terrain;
import org.pepsoft.worldpainter.operations.Gradient.Shape;
import org.pepsoft.worldpainter.operations.Gradient.Transition;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;
import static org.pepsoft.worldpainter.Terrain.*;

public class GradientTest {
    /** Every block has an equal part, and the ends continue unless the user does not want that. */
    @Test
    public void testBands() {
        final Gradient gradient = create(Shape.LINE, Transition.BANDS, false);
        assertEquals(GRASS, gradient.getTerrain(-50, 0, 0, 0, 0));
        assertEquals(GRASS, gradient.getTerrain(33, 20, 0, 0, 0));
        assertEquals(DIRT, gradient.getTerrain(34, -20, 0, 0, 0));
        assertEquals(STONE, gradient.getTerrain(67, 0, 0, 0, 0));
        assertEquals(STONE, gradient.getTerrain(150, 0, 0, 0, 0));
        final Gradient onlyBetween = create(Shape.LINE, Transition.BANDS, true);
        assertNull(onlyBetween.getTerrain(-1, 0, 0, 0, 0));
        assertEquals(GRASS, onlyBetween.getTerrain(0, 0, 0, 0, 0));
        assertEquals(STONE, onlyBetween.getTerrain(100, 0, 0, 0, 0));
        assertNull(onlyBetween.getTerrain(101, 0, 0, 0, 0));
    }

    /** Halfway between two blocks there is as much of one as of the other. */
    @Test
    public void testMix() {
        for (Transition transition: new Transition[] {Transition.EVEN, Transition.SMOOTH}) {
            final Gradient gradient = create(Shape.LINE, transition, false);
            int dirt = 0;
            for (int y = 0; y < 10000; y++) {
                final Terrain terrain = gradient.getTerrain(25, y, 0, 25, y);
                assertTrue((terrain == GRASS) || (terrain == DIRT));
                assertEquals(terrain, gradient.getTerrain(25, y, 0, 25, y));
                if (terrain == DIRT) {
                    dirt++;
                }
            }
            assertEquals(5000, dirt, 300);
        }
    }

    @Test
    public void testShapes() {
        final Gradient circle = create(Shape.CIRCLE, Transition.BANDS, false), height = create(Shape.HEIGHT, Transition.BANDS, false);
        assertEquals(0.5, circle.getPosition(0, -50, 0), 1e-9);
        assertEquals(0.5, circle.getPosition(-50, 0, 0), 1e-9);
        assertEquals(0.25, height.getPosition(1000, 1000, 70), 1e-9);
        assertFalse(height.isEmpty());
        assertTrue(new Gradient(TERRAINS, Shape.HEIGHT, Transition.EVEN, false, 0, 0, 0, 60, 100, 0, 60.2f).isEmpty());
        assertTrue(new Gradient(TERRAINS, Shape.LINE, Transition.EVEN, false, 0, 5, 5, 60, 5, 5, 90).isEmpty());
    }

    private static Gradient create(Shape shape, Transition transition, boolean onlyBetween) {
        return new Gradient(TERRAINS, shape, transition, onlyBetween, 42, 0, 0, 60, 100, 0, 100);
    }

    private static final List<Terrain> TERRAINS = Arrays.asList(GRASS, DIRT, STONE);
}
