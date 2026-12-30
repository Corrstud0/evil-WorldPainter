package org.pepsoft.worldpainter.sync;

import org.pepsoft.worldpainter.operations.Highlight;

import java.awt.*;
import java.util.List;

/**
 * Something on the server, or something that was moved or copied before, that the user has selected. Immutable.
 */
public final class BuildSelection {
    BuildSelection(List<Part> parts, Highlight highlight, int blockCount, int height, boolean complete) {
        this.parts = parts;
        this.highlight = highlight;
        this.blockCount = blockCount;
        this.height = height;
        this.complete = complete;
    }

    /**
     * Get the columns in which it is, where it is shown now.
     */
    public Highlight getHighlight() {
        return highlight;
    }

    public Rectangle getBounds() {
        return new Rectangle(highlight.x, highlight.y, highlight.width, highlight.height);
    }

    public int getBlockCount() {
        return blockCount;
    }

    /** Get the number of levels from the lowest to the highest block. */
    public int getHeight() {
        return height;
    }

    /**
     * Whether this is all of it. If not, it is too large to do something with it.
     */
    public boolean isComplete() {
        return complete;
    }

    final List<Part> parts;
    private final Highlight highlight;
    private final int blockCount, height;
    private final boolean complete;

    /**
     * Everything that has been moved in the same way before.
     */
    static final class Part {
        /**
         * @param source    If it was moved or copied before, everything that was then.
         * @param placement If it was moved or copied before, where to.
         * @param blocks    What is selected.
         * @param rest      What is not selected of the source, or {@code null} if all of it is.
         */
        Part(Builds.Blocks source, Builds.Placement placement, Builds.Blocks blocks, Builds.Blocks rest) {
            this.source = source;
            this.placement = placement;
            this.blocks = blocks;
            this.rest = rest;
        }

        final Builds.Blocks source, blocks, rest;
        final Builds.Placement placement;
    }
}
