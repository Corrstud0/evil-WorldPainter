package org.pepsoft.worldpainter.threedeeview;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryUtil;
import org.pepsoft.worldpainter.operations.Highlight;
import org.pepsoft.worldpainter.operations.Symmetry;
import org.pepsoft.worldpainter.threedeeview.PerspectiveRenderer.Camera;
import org.pepsoft.worldpainter.threedeeview.PerspectiveRenderer.Scene;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL43.*;
import static org.pepsoft.worldpainter.Constants.*;
import static org.pepsoft.worldpainter.threedeeview.TerrainTile.*;

/**
 * Does the same as {@link PerspectiveRenderer}, but on the graphics card: {@code perspective.frag} traces a ray for every
 * pixel. The result is copied back into an ordinary image, so that the rest of the 3D view does not have to know about it.
 *
 * <p>Everything that has to do with OpenGL happens on one thread, which is shared by all instances. If anything goes wrong
 * the graphics card is not used any more until {@link #retry()} is invoked or the program is restarted.
 */
final class GpuRenderer {
    /**
     * @param palette The palette with which the tiles were created.
     */
    GpuRenderer(BlockPalette palette, int waterColour, int skyColour, int horizonColour) {
        this.palette = palette;
        this.waterColour = waterColour;
        this.skyColour = skyColour;
        this.horizonColour = horizonColour;
    }

    /**
     * Render an image.
     *
     * @param highlight The area to highlight, or {@code null} for none.
     * @param lines     The mirrors to show on the ground, or {@code null} for none.
     * @param samples   The number of samples per pixel in each direction, for anti-aliasing.
     * @param complete  Whether everything has to be shown. If not, tiles for which there is no time yet may be missing.
     * @param cancelled Checked regularly. If it returns {@code true} rendering is aborted.
     * @return {@code true} if the image was completed; {@code false} if rendering was aborted.
     * @throws GpuException If the graphics card can't be used.
     */
    boolean render(Scene scene, Camera camera, Highlight highlight, Symmetry.Lines lines, int[] buffer, int width, int height, int samples, boolean textures, boolean shadows, boolean complete, BooleanSupplier cancelled) throws GpuException {
        return execute(() -> {
            if (disposed) {
                return false;
            }
            if (generation != currentGeneration) {
                // Everything has been lost after a problem
                reset();
                generation = currentGeneration;
            }
            if (tileBuffer == 0) {
                createBuffers();
            }
            if (! updateTiles(scene, complete, cancelled)) {
                return false;
            }
            updatePalette();
            updateHighlight(highlight);
            if (! draw(scene, camera, highlight, lines, buffer, width, height, samples, textures, shadows, cancelled)) {
                return false;
            }
            checkError();
            if (complete && (! proven)) {
                proven = true;
                setStarting(false);
            }
            return true;
        });
    }

    /**
     * Get the number of tiles in each direction for which there is room for all details. Further away only the ground is
     * shown.
     */
    int getDetailRadius() {
        return detailRadius;
    }

    /**
     * Whether there was not even enough memory to show all of the ground.
     */
    boolean isTilesMissing() {
        return tilesMissing;
    }

    /**
     * Release the memory on the graphics card.
     */
    void dispose() {
        final Executor executor;
        synchronized (GpuRenderer.class) {
            if (thread == null) {
                return;
            }
            executor = thread;
        }
        executor.execute(() -> {
            disposed = true;
            if ((tileBuffer != 0) && (generation == currentGeneration)) {
                for (int i = 0; i < 7; i++) {
                    glBindBufferBase(GL_SHADER_STORAGE_BUFFER, i, 0);
                }
                for (int name: new int[] {tileBuffer, tableBuffer, materialBuffer, textureBuffer, highlightBuffer, quadBuffer}) {
                    glDeleteBuffers(name);
                }
                // Make sure that it happens right away
                glFinish();
            }
            reset();
        });
    }

    private void reset() {
        tileBuffer = 0;
        highlightBits = null;
        slots.clear();
        free.clear();
        staleTiles.clear();
        changedEntries.clear();
        scene = null;
        paletteVersion = -1;
        detailedCount = 0;
        detailedLength = 0;
    }

    // Tiles

    private void createBuffers() {
        tileBuffer = glGenBuffers();
        tableBuffer = glGenBuffers();
        materialBuffer = glGenBuffers();
        textureBuffer = glGenBuffers();
        quadBuffer = glGenBuffers();
        highlightBuffer = glGenBuffers();
        capacity = Math.min(INITIAL_CAPACITY, maxCapacity);
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, tileBuffer);
        glBufferData(GL_SHADER_STORAGE_BUFFER, capacity * 4L, GL_DYNAMIC_DRAW);
        free.put(0, capacity);
    }

    /**
     * Copy the tiles that have changed to the graphics card, nearest first.
     *
     * @return {@code false} if it was aborted.
     */
    private boolean updateTiles(Scene scene, boolean complete, BooleanSupplier cancelled) {
        final int radius = scene.size / 2;
        if (scene != this.scene) {
            this.scene = scene;
            // There may be tens of thousands of tiles, and this happens many times per second while moving
            final Slot[] grid = new Slot[scene.size * scene.size];
            for (Iterator<Slot> i = slots.values().iterator(); i.hasNext(); ) {
                final Slot slot = i.next();
                final int x = slot.x - scene.tileX, y = slot.y - scene.tileY;
                if ((x < 0) || (y < 0) || (x >= scene.size) || (y >= scene.size) || (scene.tiles[x + y * scene.size] == null)) {
                    release(slot);
                    i.remove();
                } else {
                    grid[x + y * scene.size] = slot;
                }
            }
            // If there is not enough memory for all of the details, leave them out in the distance. First reserve room for
            // the tiles without details, and use larger columns for those if they take up too much
            final long[] counts = new long[4];
            for (TerrainTile tile: scene.tiles) {
                if (tile != null) {
                    counts[tile.lod]++;
                }
            }
            final int coarseLod = ((counts[0] + counts[2]) * getCoarseLength(2) + counts[3] * getCoarseLength(3) < maxCapacity / 2) ? 2 : 3;
            final long reserved = (counts[0] + ((coarseLod == 2) ? counts[2] : 0)) * getCoarseLength(coarseLod) + (counts[3] + ((coarseLod == 2) ? 0 : counts[2])) * getCoarseLength(3);
            // The size of a tile depends on what is on it
            final double detailedTiles = Math.max(maxCapacity * 0.95 - reserved, 0) / ((detailedCount > 0) ? ((double) detailedLength / detailedCount) : (4.0 * TILE_SIZE * TILE_SIZE));
            tilesMissing = false;
            detailRadius = Math.min(Math.max((int) (Math.sqrt(detailedTiles) - 1) / 2, MIN_DETAIL_RADIUS), maxDetailRadius);
            final List<int[]> stale = new ArrayList<>();
            for (int y = 0; y < scene.size; y++) {
                for (int x = 0; x < scene.size; x++) {
                    final TerrainTile tile = scene.tiles[x + y * scene.size];
                    if (tile == null) {
                        continue;
                    }
                    final Slot slot = grid[x + y * scene.size];
                    final int distance = Math.max(Math.abs(x - radius), Math.abs(y - radius));
                    // Keep the current state a bit longer, to avoid copying tiles again and again when going back and forth
                    final boolean detailed = (tile.lod == 0) && (distance <= (((slot != null) && (slot.lod == 0)) ? (detailRadius + 1) : detailRadius));
                    final int lod = detailed ? 0 : Math.max(tile.lod, coarseLod);
                    if ((slot == null) || (slot.tile != tile) || (slot.lod != lod)) {
                        stale.add(new int[] {x + scene.tileX, y + scene.tileY, lod,
                                // Start with the ones that will take up less memory
                                ((slot != null) && (lod > slot.lod)) ? -1 : ((x - radius) * (x - radius) + (y - radius) * (y - radius))});
                    }
                }
            }
            stale.sort(Comparator.comparingInt(entry -> entry[3]));
            staleTiles = new ArrayDeque<>(stale);
            table = new int[scene.size * scene.size * 4];
            for (int i = 0; i < grid.length; i++) {
                setTableEntry(i, grid[i]);
            }
            tableChanged = true;
        }
        final long end = System.nanoTime() + MAX_COPY_TIME;
        while (! staleTiles.isEmpty()) {
            if (complete ? cancelled.getAsBoolean() : (System.nanoTime() > end)) {
                break;
            }
            final int[] entry = staleTiles.poll();
            final int index = (entry[0] - scene.tileX) + (entry[1] - scene.tileY) * scene.size;
            setTableEntry(index, copyTile(entry[0], entry[1], scene.tiles[index], entry[2]));
            changedEntries.add(index);
        }
        if (tilesMissing && (detailRadius > MIN_DETAIL_RADIUS)) {
            // The tiles are larger than expected. Show fewer details instead of leaving out the ground in the distance
            maxDetailRadius = Math.max(detailRadius * 7 / 8, MIN_DETAIL_RADIUS);
            this.scene = null;
            if (complete && (! cancelled.getAsBoolean())) {
                return updateTiles(scene, true, cancelled);
            }
        }
        if (tableChanged || (changedEntries.size() > MAX_TABLE_CHANGES)) {
            setBuffer(tableBuffer, table);
        } else if (! changedEntries.isEmpty()) {
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, tableBuffer);
            for (int index: changedEntries) {
                System.arraycopy(table, index * 4, tableEntry, 0, 4);
                glBufferSubData(GL_SHADER_STORAGE_BUFFER, index * 16L, tableEntry);
            }
        }
        tableChanged = false;
        changedEntries.clear();
        return ! (complete && cancelled.getAsBoolean());
    }

    /** Record where a tile is. */
    private void setTableEntry(int index, Slot slot) {
        if (slot == null) {
            table[index * 4] = -1;
            return;
        }
        table[index * 4] = slot.offset;
        table[index * 4 + 1] = (slot.tile.max & 0xffff) | (slot.lod << 16) | (hasOutlines(slot.tile) ? (1 << 24) : 0);
        table[index * 4 + 2] = slot.tile.stoneColour;
        table[index * 4 + 3] = (slot.tile.stoneMaterial & 0xffff) | (slot.tile.deepMaterial << 16);
    }

    /**
     * Copy a tile to the graphics card, replacing the current version, if any.
     *
     * @return Where it is, or {@code null} if there is no room.
     */
    private Slot copyTile(int x, int y, TerrainTile tile, int lod) {
        final int length = pack(tile, lod);
        final Slot previous = slots.remove(getKey(x, y));
        if (previous != null) {
            release(previous);
        }
        final int offset = allocate(length);
        if (offset < 0) {
            tilesMissing = true;
            return null;
        }
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, tileBuffer);
        glBufferSubData(GL_SHADER_STORAGE_BUFFER, offset * 4L, getStagingBuffer(packed, length));
        final Slot slot = new Slot(x, y, tile, lod, offset, length);
        if (lod == 0) {
            detailedCount++;
            detailedLength += length;
        }
        slots.put(getKey(x, y), slot);
        return slot;
    }

    /**
     * Put a tile in the form in which the graphics card needs it in {@link #packed}. It consists of:
     *
     * <ul><li>The height of every cell; two per number.
     * <li>Per column the level of the surface (13 bits), the level of the water (13 bits) and how far objects stick out
     * above the surface (6 bits; the highest number means that or more). If there are details the columns are in order of
     * cell, because ones that are next to each other are needed together.
     * <li>Per column the colour of the surface and the lowest eight bits of its material.
     * <li>Per column the colour of the sides, if there are no details. Otherwise the offset from the start of the tile of
     * what is in the column (or zero if there is nothing) and the highest eight bits of the material of the surface.
     * <li>Only if there are no details, but there are outlines of buildings: per column the offset as described above.
     * <li>For every column of which more is visible than the surface: the number of blocks below the surface (12 bits), the
     * number of blocks above it (12 bits) and the number of caves (8 bits), the level of the lowest one above it, the colours of the ones below it from top to
     * bottom, the shapes and colours of the ones above it from bottom to top, and the materials of all of those, two per
     * number. Then the caves, in the form described in {@link TileObjects}.</ul>
     *
     * @return The length.
     */
    private int pack(TerrainTile tile, int lod) {
        final int bits = TILE_SIZE_BITS - lod, size = 1 << bits, step = lod - tile.lod, count = size * size;
        final boolean hasOutlines = (lod != 0) && hasOutlines(tile);
        int length = CELL_WORDS + count * (hasOutlines ? 4 : 3);
        if (packed.length < length) {
            packed = new int[length * 2];
        }
        for (int i = 0; i < CELL_WORDS; i++) {
            packed[i] = (tile.cellMax[i * 2] & 0xffff) | (tile.cellMax[i * 2 + 1] << 16);
        }
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                final int source = (x << step) | ((y << step) << (TILE_SIZE_BITS - tile.lod));
                final int target = CELL_WORDS + ((lod == 0) ? ((((x >> CELL_BITS) | ((y >> CELL_BITS) << (TILE_SIZE_BITS - CELL_BITS))) << (CELL_BITS * 2)) | (x & (CELL_SIZE - 1)) | ((y & (CELL_SIZE - 1)) << CELL_BITS)) : (x | (y << bits)));
                final int top = tile.tops[source], colour = tile.colours[source] & 0xffffff;
                int surface = (top & 0x1fff) | ((Math.max(tile.water[source], MIN_LEVEL) & 0x1fff) << 13);
                final int objects = (lod == 0) ? ((tile.objectOffsets != null) ? tile.objectOffsets[source] : -1) : (hasOutlines ? getOutline(tile, source, step) : -1);
                final int strip = (lod == 0) ? tile.stripOffsets[source] : -1;
                final int objectCount = (objects >= 0) ? tile.objects[objects + 1] : 0, stripCount = (strip >= 0) ? tile.strips[strip] : 0;
                final int cave = ((lod == 0) && (tile.caveOffsets != null)) ? tile.caveOffsets[source] : -1, caveCount = (cave >= 0) ? tile.caves[cave] : 0;
                int start = 0;
                if ((objectCount > 0) || (stripCount > 0) || (caveCount > 0)) {
                    start = length;
                    final int total = stripCount + objectCount, newLength = length + 2 + total + (total + 1) / 2 + caveCount * 2;
                    if (packed.length < newLength) {
                        packed = Arrays.copyOf(packed, newLength * 2);
                    }
                    packed[length++] = stripCount | (objectCount << 12) | (caveCount << 24);
                    packed[length++] = (objectCount > 0) ? tile.objects[objects] : 0;
                    for (int i = 0; i < stripCount; i++) {
                        packed[length++] = tile.strips[strip + 1 + i] & 0xffffff;
                    }
                    for (int i = 0; i < objectCount; i++) {
                        packed[length++] = tile.objects[objects + 2 + i];
                    }
                    for (int i = 0; i < total; i += 2) {
                        packed[length++] = getMaterial(tile, i, strip, stripCount, objects) | ((i + 1 < total) ? (getMaterial(tile, i + 1, strip, stripCount, objects) << 16) : 0);
                    }
                    for (int i = 1; i <= caveCount * 2; i++) {
                        packed[length++] = tile.caves[cave + i];
                    }
                    if (objectCount > 0) {
                        surface |= Math.max(1, Math.min(tile.objects[objects] + objectCount - 1 - top, 63)) << 26;
                    }
                }
                if (lod != 0) {
                    packed[target + count] = colour;
                    packed[target + count * 2] = tile.getSideColour(source, top - 1);
                    if (hasOutlines) {
                        packed[target + count * 3] = start;
                    }
                } else {
                    final int material = tile.topMaterials[source] & 0xffff;
                    packed[target + count] = colour | (material << 24);
                    packed[target + count * 2] = start | ((material >> 8) << 24);
                }
                packed[target] = surface;
            }
        }
        return length;
    }

    /** Whether there are outlines of buildings on a tile without details. */
    private static boolean hasOutlines(TerrainTile tile) {
        return (tile.lod != 0) && (tile.objectOffsets != null);
    }

    /**
     * Get the offset of the outline of a building in one of the columns of a tile that are combined into one, or -1 if there
     * is none.
     */
    private static int getOutline(TerrainTile tile, int source, int step) {
        for (int y = 0; y < 1 << step; y++) {
            for (int x = 0; x < 1 << step; x++) {
                final int offset = tile.objectOffsets[source + x + (y << (TILE_SIZE_BITS - tile.lod))];
                if (offset >= 0) {
                    return offset;
                }
            }
        }
        return -1;
    }

    private static int getMaterial(TerrainTile tile, int index, int strip, int stripCount, int objects) {
        return ((index < stripCount) ? tile.stripMaterials[strip + 1 + index] : tile.objectMaterials[objects + 2 + index - stripCount]) & 0xffff;
    }

    /**
     * Find room for a tile, making the buffer larger if necessary and possible.
     *
     * @return The offset, or -1 if there is no room.
     */
    private int allocate(int length) {
        length = getAllocatedLength(length);
        while (true) {
            for (Map.Entry<Integer, Integer> entry: free.entrySet()) {
                if (entry.getValue() >= length) {
                    final int offset = entry.getKey(), rest = entry.getValue() - length;
                    free.remove(offset);
                    if (rest > 0) {
                        free.put(offset + length, rest);
                    }
                    return offset;
                }
            }
            if ((capacity >= maxCapacity) || (! grow())) {
                return -1;
            }
        }
    }

    private boolean grow() {
        final int newCapacity = (int) Math.min(capacity * 3L / 2, maxCapacity) & ~0x7f, newBuffer = glGenBuffers();
        checkError();
        glBindBuffer(GL_COPY_WRITE_BUFFER, newBuffer);
        glBufferData(GL_COPY_WRITE_BUFFER, newCapacity * 4L, GL_DYNAMIC_DRAW);
        if (glGetError() != GL_NO_ERROR) {
            logger.info("The graphics card has no more than {} MB available for the 3D view", capacity >> 18);
            glDeleteBuffers(newBuffer);
            maxCapacity = capacity;
            return false;
        }
        glBindBuffer(GL_COPY_READ_BUFFER, tileBuffer);
        glCopyBufferSubData(GL_COPY_READ_BUFFER, GL_COPY_WRITE_BUFFER, 0, 0, capacity * 4L);
        glDeleteBuffers(tileBuffer);
        tileBuffer = newBuffer;
        final int added = newCapacity - capacity;
        free.put(capacity, added);
        merge(capacity);
        capacity = newCapacity;
        return true;
    }

    private void release(Slot slot) {
        free.put(slot.offset, getAllocatedLength(slot.length));
        merge(slot.offset);
        if (slot.lod == 0) {
            detailedCount--;
            detailedLength -= slot.length;
        }
    }

    /** Combine a free area with the ones next to it. */
    private void merge(int offset) {
        final Map.Entry<Integer, Integer> next = free.higherEntry(offset), previous = free.lowerEntry(offset);
        if ((next != null) && (offset + free.get(offset) == next.getKey())) {
            free.put(offset, free.get(offset) + next.getValue());
            free.remove(next.getKey());
        }
        if ((previous != null) && (previous.getKey() + previous.getValue() == offset)) {
            free.put(previous.getKey(), previous.getValue() + free.get(offset));
            free.remove(offset);
        }
    }

    /** Get the size of a tile without details. */
    private static long getCoarseLength(int lod) {
        return getAllocatedLength(CELL_WORDS + 3 * (TILE_SIZE >> lod) * (TILE_SIZE >> lod));
    }

    /** Round up, so that there won't be lots of useless small areas in between. */
    private static int getAllocatedLength(int length) {
        return (length + 0x7f) & ~0x7f;
    }

    private static long getKey(int x, int y) {
        return ((long) x << 32) | (y & 0xffffffffL);
    }

    // Materials

    private void updatePalette() {
        final int version = palette.getVersion();
        if (version == paletteVersion) {
            return;
        }
        final int count = palette.getCount();
        // They might be replaced while this is busy
        final BlockModel[] models = new BlockModel[count + 1];
        for (int i = 1; i <= count; i++) {
            models[i] = palette.getModel(i);
        }
        final int[] materials = new int[(count + 1) * 8];
        int quadCount = 0;
        for (int i = 1; i <= count; i++) {
            materials[i * 8 + 6] = palette.getBlock(i) & 0xffffff;
            final BlockModel model = models[i];
            if (model != null) {
                materials[i * 8 + 7] = (quadCount << 8) | model.quads.length;
                quadCount += model.quads.length;
            }
            final BlockTextures blockTextures = palette.getTextures(i);
            if (blockTextures == null) {
                continue;
            }
            for (int face = 0; face < 5; face++) {
                final Object texture = blockTextures.getTexture(face);
                materials[i * 8 + face] = (texture == null) ? -1
                        : (textureNumbers.computeIfAbsent(texture, key -> textureNumbers.size()) | (blockTextures.getOrientation(face) << 28));
            }
            materials[i * 8 + 5] = 1;
        }
        setBuffer(materialBuffer, materials);
        final int[] quads = new int[Math.max(quadCount, 1) * QUAD_LENGTH];
        int offset = 0;
        for (int i = 1; i <= count; i++) {
            final BlockModel model = models[i];
            if (model != null) {
                for (BlockModel.Quad quad: model.quads) {
                    for (int j = 0; j < BlockModel.Quad.LENGTH; j++) {
                        quads[offset + j] = Float.floatToRawIntBits(quad.data[j]);
                    }
                    quads[offset + BlockModel.Quad.LENGTH] = textureNumbers.computeIfAbsent(quad.texture, key -> textureNumbers.size());
                    quads[offset + BlockModel.Quad.LENGTH + 1] = quad.face | (quad.castsShadow ? 8 : 0);
                    offset += QUAD_LENGTH;
                }
            }
        }
        setBuffer(quadBuffer, quads);
        if ((textureCount != textureNumbers.size()) || (paletteVersion == -1)) {
            final int[] pixels = new int[Math.max(textureNumbers.size(), 1) * BlockTextures.TEXTURE_LENGTH];
            textureNumbers.forEach((texture, number) -> BlockTextures.getPixels(texture, pixels, number * BlockTextures.TEXTURE_LENGTH));
            setBuffer(textureBuffer, pixels);
            textureCount = textureNumbers.size();
        }
        paletteVersion = version;
    }

    private void updateHighlight(Highlight highlight) {
        // It often moves, but then stays the same otherwise
        final int[] bits = (highlight != null) ? highlight.bits : ((highlightBits != null) ? highlightBits : new int[1]);
        if (bits != highlightBits) {
            setBuffer(highlightBuffer, bits);
            highlightBits = bits;
        }
    }

    // Drawing

    private boolean draw(Scene scene, Camera camera, Highlight highlight, Symmetry.Lines lines, int[] buffer, int width, int height, int samples, boolean textures, boolean shadows, BooleanSupplier cancelled) {
        setImageSize(width, height);
        glBindFramebuffer(GL_FRAMEBUFFER, frameBuffer);
        glViewport(0, 0, width, height);
        glUseProgram(program);
        glBindVertexArray(vertexArray);
        final int[] buffers = {tileBuffer, tableBuffer, materialBuffer, textureBuffer, shapeBuffer, highlightBuffer, quadBuffer};
        for (int i = 0; i < buffers.length; i++) {
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, i, buffers[i]);
        }
        final int baseX = (int) Math.floor(camera.x) >> TILE_SIZE_BITS, baseY = (int) Math.floor(camera.y) >> TILE_SIZE_BITS;
        glUniform2i(getUniform("baseTile"), baseX, baseY);
        glUniform2i(getUniform("sceneTile"), scene.tileX - baseX, scene.tileY - baseY);
        glUniform1i(getUniform("sceneSize"), scene.size);
        glUniform1i(getUniform("minHeight"), scene.minHeight);
        glUniform1i(getUniform("maxHeight"), scene.max);
        glUniform1i(getUniform("samples"), samples);
        glUniform1f(getUniform("viewDistance"), (float) scene.viewDistance);
        glUniform1f(getUniform("focalLength"), (float) (height / 2.0 / Math.tan(PerspectiveRenderer.FIELD_OF_VIEW / 2)));
        glUniform2f(getUniform("imageSize"), width, height);
        glUniform3f(getUniform("camera"), (float) (camera.x - (baseX << TILE_SIZE_BITS)), (float) (camera.y - (baseY << TILE_SIZE_BITS)), (float) camera.z);
        glUniform3f(getUniform("forward"), (float) camera.forwardX, (float) camera.forwardY, (float) camera.forwardZ);
        glUniform3f(getUniform("right"), (float) camera.rightX, (float) camera.rightY, 0.0f);
        glUniform3f(getUniform("up"), (float) camera.upX, (float) camera.upY, (float) camera.upZ);
        if (highlight != null) {
            final int colour = PerspectiveRenderer.getHighlightColour(highlight);
            glUniform4i(getUniform("highlightArea"), highlight.x - (baseX << TILE_SIZE_BITS), highlight.y - (baseY << TILE_SIZE_BITS), highlight.width, highlight.height);
            // Calculate with coordinates relative to the first tile, as the shader does
            final int offsetX = baseX << TILE_SIZE_BITS, offsetY = baseY << TILE_SIZE_BITS;
            glUniform1i(getUniform("highlightCopies"), highlight.turnsBack.size());
            for (int i = 0; i < highlight.turnsBack.size(); i++) {
                final Symmetry.Turn turn = highlight.turnsBack.get(i);
                glUniform4i(getUniform("highlightTurns[" + i + "]"), turn.xx, turn.xy, turn.yx, turn.yy);
                glUniform2i(getUniform("highlightOffsets[" + i + "]"), turn.getX(offsetX, offsetY) - offsetX, turn.getY(offsetX, offsetY) - offsetY);
            }
            glUniform4f(getUniform("highlightColour"), ((colour >> 16) & 0xff) / 255.0f, ((colour >> 8) & 0xff) / 255.0f, (colour & 0xff) / 255.0f, (colour >>> 24) / 255.0f);
        } else {
            glUniform4i(getUniform("highlightArea"), 0, 0, 0, 0);
        }
        glUniform4i(getUniform("symmetryLines"), (lines != null) ? 1 : 0, ((lines != null) && lines.leftRight) ? 1 : 0, ((lines != null) && lines.topBottom) ? 1 : 0, ((lines != null) && lines.diagonal) ? 1 : 0);
        if (lines != null) {
            glUniform2f(getUniform("symmetryCentre"), (float) (lines.x - (baseX << TILE_SIZE_BITS)), (float) (lines.y - (baseY << TILE_SIZE_BITS)));
            setColour("symmetryColour", PerspectiveRenderer.LINE_COLOUR);
        }
        setColour("waterColour", waterColour);
        setColour("skyColour", skyColour);
        setColour("horizonColour", horizonColour);
        glUniform1i(getUniform("showTextures"), textures ? 1 : 0);
        glUniform1i(getUniform("showShadows"), shadows ? 1 : 0);

        // Windows restarts the graphics driver if something takes longer than two seconds, and nothing else can be drawn in
        // the meantime, so on a slow graphics card do it in parts
        glEnable(GL_SCISSOR_TEST);
        for (int row = 0; row < height; ) {
            if (cancelled.getAsBoolean()) {
                return false;
            }
            final int rows = (int) Math.max(1, Math.min(MAX_DRAW_TIME / (sampleTime * width * samples * samples), height - row));
            final long start = System.nanoTime();
            glScissor(0, row, width, rows);
            glDrawArrays(GL_TRIANGLES, 0, 3);
            glFinish();
            final double newSampleTime = (double) (System.nanoTime() - start) / ((double) rows * width * samples * samples);
            // The next part may be more difficult
            sampleTime = Math.max(newSampleTime * 1.5, sampleTime * 0.5);
            row += rows;
        }
        glReadPixels(0, 0, width, height, GL_BGRA, GL_UNSIGNED_INT_8_8_8_8_REV, buffer);
        return true;
    }

    private static void setColour(String name, int colour) {
        glUniform3f(getUniform(name), ((colour >> 16) & 0xff) / 255.0f, ((colour >> 8) & 0xff) / 255.0f, (colour & 0xff) / 255.0f);
    }

    private static int getUniform(String name) {
        return uniforms.computeIfAbsent(name, key -> glGetUniformLocation(program, key));
    }

    private static void setImageSize(int width, int height) {
        if ((width > imageWidth) || (height > imageHeight)) {
            imageWidth = Math.max(width, imageWidth);
            imageHeight = Math.max(height, imageHeight);
            glBindRenderbuffer(GL_RENDERBUFFER, renderBuffer);
            glRenderbufferStorage(GL_RENDERBUFFER, GL_RGBA8, imageWidth, imageHeight);
            glBindFramebuffer(GL_FRAMEBUFFER, frameBuffer);
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, renderBuffer);
            if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("The graphics card can't create an image of " + imageWidth + " by " + imageHeight);
            }
        }
    }

    // OpenGL

    private static void setBuffer(int buffer, int[] contents) {
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, buffer);
        glBufferData(GL_SHADER_STORAGE_BUFFER, contents, GL_DYNAMIC_DRAW);
    }

    private static IntBuffer getStagingBuffer(int[] contents, int length) {
        if ((stagingBuffer == null) || (stagingBuffer.capacity() < length)) {
            MemoryUtil.memFree(stagingBuffer);
            stagingBuffer = null;
            stagingBuffer = MemoryUtil.memAllocInt(length * 2);
        }
        stagingBuffer.clear();
        stagingBuffer.put(contents, 0, length).flip();
        return stagingBuffer;
    }

    private static void checkError() {
        final int error = glGetError();
        if (error != GL_NO_ERROR) {
            throw new IllegalStateException("OpenGL error 0x" + Integer.toHexString(error));
        }
    }

    /**
     * Get the name of the graphics card, or {@code null} if it has not been used yet or can't be used.
     */
    static synchronized String getDevice() {
        return (problem == null) ? device : null;
    }

    /**
     * Get the reason why the graphics card can't be used, or {@code null} if, as far as is known, it can.
     */
    static synchronized String getProblem() {
        if ((problem == null) && (thread == null) && PREFERENCES.getBoolean(KEY_STARTING, false)) {
            problem = "WorldPainter stopped the last time that it started using the graphics card";
        }
        return problem;
    }

    /**
     * Try again after a problem.
     */
    static synchronized void retry() {
        if (getProblem() != null) {
            setStarting(false);
            problem = null;
        }
    }

    private static <T> T execute(Callable<T> task) throws GpuException {
        final Future<T> future;
        synchronized (GpuRenderer.class) {
            if (getProblem() != null) {
                throw new GpuException(problem, null);
            }
            if (thread == null) {
                thread = new ScheduledThreadPoolExecutor(1, runnable -> {
                    final Thread result = new Thread(runnable, "3D View Graphics Card");
                    result.setDaemon(true);
                    return result;
                });
                initialisationError = null;
                final ExecutorService previous = previousThread;
                thread.execute(() -> {
                    try {
                        if (previous != null) {
                            previous.awaitTermination(10, TimeUnit.SECONDS);
                        }
                        initialise();
                    } catch (Throwable e) {
                        initialisationError = e;
                    }
                });
                // The invisible window would otherwise look like a program that hangs to Windows
                thread.scheduleWithFixedDelay(() -> {
                    if (window != 0) {
                        glfwPollEvents();
                    }
                }, 100, 100, TimeUnit.MILLISECONDS);
            }
            future = thread.submit(() -> {
                if (initialisationError != null) {
                    throw new GpuException(initialisationError.getMessage(), initialisationError);
                }
                return task.call();
            });
        }
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException();
        } catch (ExecutionException e) {
            // This includes errors, such as when the library for this operating system is missing
            synchronized (GpuRenderer.class) {
                if (problem == null) {
                    problem = String.valueOf(e.getCause().getMessage());
                    // It did not take the program with it, so it is not dangerous to try it again the next time
                    setStarting(false);
                    logger.warn("Not using the graphics card for the 3D view", e.getCause());
                    thread.execute(GpuRenderer::close);
                    // This first finishes what was already waiting
                    thread.shutdown();
                    previousThread = thread;
                    thread = null;
                }
                throw new GpuException(problem, e.getCause());
            }
        }
    }

    private static void setStarting(boolean starting) {
        try {
            PREFERENCES.putBoolean(KEY_STARTING, starting);
            PREFERENCES.flush();
        } catch (BackingStoreException | RuntimeException e) {
            logger.warn("Could not store the state of the graphics card", e);
        }
    }

    private static void close() {
        currentGeneration++;
        uniforms.clear();
        imageWidth = 0;
        imageHeight = 0;
        if (window != 0) {
            final long previousWindow = window;
            window = 0;
            GL.setCapabilities(null);
            glfwDestroyWindow(previousWindow);
            glfwTerminate();
        }
    }

    private static void initialise() throws IOException {
        proven = false;
        setStarting(true);
        // Closing the program in the meantime doesn't mean that there is a problem
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            if (! proven) {
                setStarting(false);
            }
        }));
        if (System.getProperty("os.name").toLowerCase().contains("linux")) {
            // Java itself doesn't use Wayland either
            glfwInitHint(GLFW_PLATFORM, GLFW_PLATFORM_X11);
        }
        if (! glfwInit()) {
            throw new IllegalStateException("OpenGL is not available");
        }
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        // If the driver has to restart, report that instead of stopping the program
        glfwWindowHint(GLFW_CONTEXT_ROBUSTNESS, GLFW_LOSE_CONTEXT_ON_RESET);
        window = glfwCreateWindow(16, 16, "WorldPainter 3D view", MemoryUtil.NULL, MemoryUtil.NULL);
        if (window == MemoryUtil.NULL) {
            throw new IllegalStateException("The graphics card or its driver is too old (OpenGL 4.3 is needed)");
        }
        glfwMakeContextCurrent(window);
        final GLCapabilities capabilities = GL.createCapabilities();
        final String name = glGetString(GL_RENDERER);
        logger.info("Graphics card for the 3D view: {} ({}, OpenGL {})", name, glGetString(GL_VENDOR), glGetString(GL_VERSION));
        for (String software: SOFTWARE_RENDERERS) {
            if (name.toLowerCase().contains(software)) {
                throw new IllegalStateException("There is no driver for the graphics card (" + name + ")");
            }
        }

        // The amount of memory, in kilobytes
        long memory = MAX_MEMORY >> 9;
        while (glGetError() != GL_NO_ERROR) {
            // Ignore errors that have nothing to do with us
        }
        if (capabilities.GL_NVX_gpu_memory_info) {
            memory = glGetInteger(0x9048);
        } else if (capabilities.GL_ATI_meminfo) {
            final int[] info = new int[4];
            glGetIntegerv(0x87fb, info);
            memory = (long) info[0] + info[2];
        }
        if ((glGetError() != GL_NO_ERROR) || (memory <= 0)) {
            memory = MAX_MEMORY >> 9;
        }
        final long maxBufferSize = Math.min(glGetInteger64(GL_MAX_SHADER_STORAGE_BLOCK_SIZE), Math.min(MAX_MEMORY, Math.max(memory * 1024 / 2, MIN_MEMORY)));
        maxCapacity = (int) (maxBufferSize / 4) & ~0x7f;
        logger.debug("Using at most {} MB of its memory", maxBufferSize >> 20);

        program = glCreateProgram();
        final int vertexShader = createShader(GL_VERTEX_SHADER, "#version 430 core\n"
                + "void main() { gl_Position = vec4((gl_VertexID == 1) ? 3.0 : -1.0, (gl_VertexID == 2) ? 3.0 : -1.0, 0.0, 1.0); }\n");
        final int fragmentShader;
        try (InputStream in = GpuRenderer.class.getResourceAsStream("perspective.frag")) {
            fragmentShader = createShader(GL_FRAGMENT_SHADER, new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        glAttachShader(program, vertexShader);
        glAttachShader(program, fragmentShader);
        glLinkProgram(program);
        if (glGetProgrami(program, GL_LINK_STATUS) == GL_FALSE) {
            throw new IllegalStateException("The graphics card doesn't support the 3D view: " + glGetProgramInfoLog(program));
        }
        glDeleteShader(vertexShader);
        glDeleteShader(fragmentShader);
        vertexArray = glGenVertexArrays();
        frameBuffer = glGenFramebuffers();
        renderBuffer = glGenRenderbuffers();

        // The boxes of which blocks consist
        int boxCount = 0;
        for (double[][] boxes: BlockShapes.BOXES) {
            boxCount += (boxes != null) ? boxes.length : 0;
        }
        final int[] shapes = new int[512 + boxCount * 6];
        int box = 0;
        for (int shape = 0; shape < 256; shape++) {
            final double[][] boxes = BlockShapes.BOXES[shape];
            if (boxes != null) {
                shapes[shape * 2] = box;
                shapes[shape * 2 + 1] = boxes.length;
                for (double[] coordinates: boxes) {
                    for (int i = 0; i < 6; i++) {
                        shapes[512 + box * 6 + i] = Float.floatToRawIntBits((float) coordinates[i]);
                    }
                    box++;
                }
            }
        }
        shapeBuffer = glGenBuffers();
        setBuffer(shapeBuffer, shapes);
        checkError();
        synchronized (GpuRenderer.class) {
            // Leave out the technical details
            device = name.replaceAll("\\s*\\(.*|/PCIe.*", "");
        }
    }

    private static int createShader(int type, String source) {
        final int shader = glCreateShader(type);
        glShaderSource(shader, source);
        glCompileShader(shader);
        if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) {
            throw new IllegalStateException("The graphics card doesn't support the 3D view: " + glGetShaderInfoLog(shader));
        }
        return shader;
    }

    private final BlockPalette palette;
    private final int waterColour, skyColour, horizonColour;

    // Everything below is only used on the thread for the graphics card, except if specified otherwise

    private final Map<Long, Slot> slots = new HashMap<>();
    /** The unused areas of the buffer for the tiles: the offsets and the lengths. */
    private final TreeMap<Integer, Integer> free = new TreeMap<>();
    /** The coordinates of the tiles that have to be copied to the graphics card, and whether to leave out the details. */
    private Deque<int[]> staleTiles = new ArrayDeque<>();
    private final Map<Object, Integer> textureNumbers = new IdentityHashMap<>();
    private Scene scene;
    private int tileBuffer, tableBuffer, materialBuffer, textureBuffer, highlightBuffer, quadBuffer, capacity, paletteVersion = -1, textureCount, detailedCount;
    private long detailedLength;
    /** What is in the buffer for the highlight. */
    private int[] highlightBits;
    private volatile int detailRadius = Integer.MAX_VALUE;
    private int maxDetailRadius = Integer.MAX_VALUE;
    private int generation = -1;
    private volatile boolean tilesMissing;
    /** What is in the buffer for the table, or will be soon: four numbers per tile of the scene. */
    private int[] table;
    private final int[] tableEntry = new int[4];
    /** Whether all of the table has to be copied, and otherwise the tiles of which the entry has to be. */
    private boolean tableChanged;
    private final Set<Integer> changedEntries = new HashSet<>();
    private boolean disposed;

    /** Guarded by the class. */
    private static ScheduledThreadPoolExecutor thread;
    /** Guarded by the class. */
    private static String problem, device;
    /** Guarded by the class. */
    private static ExecutorService previousThread;
    private static volatile Throwable initialisationError;
    /** Changes when everything on the graphics card is lost. */
    private static int currentGeneration;
    private static long window;
    private static int program, vertexArray, frameBuffer, renderBuffer, shapeBuffer, imageWidth, imageHeight;
    /** The size of the buffer for the tiles, in numbers of four bytes. */
    private static int maxCapacity;
    /** An estimate of how long it takes to trace one ray, in nanoseconds. Starts very high, to be on the safe side. */
    private static double sampleTime = 3000.0;
    /** Whether an entire image has been rendered, which means that the graphics card works. */
    private static volatile boolean proven;
    private static int[] packed = new int[100_000];
    private static IntBuffer stagingBuffer;
    private static final Map<String, Integer> uniforms = new HashMap<>();

    private static final int QUAD_LENGTH = BlockModel.Quad.LENGTH + 2;
    private static final int CELL_WORDS = CELLS * CELLS / 2, MIN_DETAIL_RADIUS = 2, MIN_LEVEL = -4096, INITIAL_CAPACITY = 16 << 20;
    private static final long MAX_MEMORY = 1L << 30, MIN_MEMORY = 512L << 20;
    /** In nanoseconds. */
    /** From how many changes it is faster to replace the whole table. */
    private static final int MAX_TABLE_CHANGES = 64;
    private static final long MAX_COPY_TIME = 3_000_000, MAX_DRAW_TIME = 100_000_000;
    private static final String[] SOFTWARE_RENDERERS = {"llvmpipe", "softpipe", "swiftshader", "gdi generic", "basic render"};
    private static final Preferences PREFERENCES = Preferences.userNodeForPackage(GpuRenderer.class);
    private static final String KEY_STARTING = "startingGraphicsCard";
    private static final Logger logger = LoggerFactory.getLogger(GpuRenderer.class);

    /** A tile in the memory of the graphics card. */
    private static final class Slot {
        Slot(int x, int y, TerrainTile tile, int lod, int offset, int length) {
            this.x = x;
            this.y = y;
            this.tile = tile;
            this.lod = lod;
            this.offset = offset;
            this.length = length;
        }

        final int x, y, lod, offset, length;
        final TerrainTile tile;
    }

    static final class GpuException extends Exception {
        GpuException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
