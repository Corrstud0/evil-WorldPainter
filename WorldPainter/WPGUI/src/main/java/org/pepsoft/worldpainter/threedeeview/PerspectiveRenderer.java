package org.pepsoft.worldpainter.threedeeview;

import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.WorldPainter;
import org.pepsoft.worldpainter.operations.Highlight;
import org.pepsoft.worldpainter.operations.Symmetry;
import java.util.concurrent.ForkJoinPool;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_MASK;
import static org.pepsoft.worldpainter.threedeeview.BlockTextures.*;
import static org.pepsoft.worldpainter.threedeeview.TerrainTile.*;

/**
 * Renders terrain and the objects on it in perspective, by tracing a ray through the columns of blocks for every pixel. World coordinates are
 * in blocks, with x pointing east, y pointing south and z pointing up. {@link GpuRenderer} does the same on the graphics card, and should be
 * kept the same.
 */
final class PerspectiveRenderer {
    /**
     * @param palette The palette with which the tiles were created.
     */
    PerspectiveRenderer(BlockPalette palette, int waterColour, int skyColour, int horizonColour) {
        this.palette = palette;
        this.waterColour = waterColour;
        this.skyColour = skyColour;
        this.horizonColour = horizonColour;
    }

    /**
     * Set whether to show the textures of blocks, if available.
     */
    void setTextures(boolean textures) {
        this.textures = textures;
    }

    /**
     * Set whether objects and terrain cast shadows.
     */
    void setShadows(boolean shadows) {
        this.shadows = shadows;
    }

    boolean isTextures() {
        return textures;
    }

    boolean isShadows() {
        return shadows;
    }

    /**
     * Render an image.
     *
     * @param highlight The area to highlight, or {@code null} for none.
     * @param lines     The mirrors to show on the ground, or {@code null} for none.
     * @param samples   The number of samples per pixel in each direction, for anti-aliasing.
     * @param cancelled Checked regularly. If it returns {@code true} rendering is aborted.
     * @return {@code true} if the image was completed; {@code false} if rendering was aborted.
     */
    boolean render(Scene scene, Camera camera, Highlight highlight, Symmetry.Lines lines, int[] buffer, int width, int height, int samples, BooleanSupplier cancelled) {
        final double focalLength = height / 2.0 / Math.tan(FIELD_OF_VIEW / 2);
        POOL.submit(() -> IntStream.range(0, height).parallel().forEach(row -> {
            if (cancelled.getAsBoolean()) {
                return;
            }
            final Hit hit = new Hit();
            hit.textures = textures;
            hit.shadows = shadows;
            hit.pixelSize = 1.0 / focalLength / samples;
            hit.highlight = highlight;
            hit.lines = lines;
            hit.lineSize = 2.0 / focalLength;
            for (int column = 0; column < width; column++) {
                int red = 0, green = 0, blue = 0;
                for (int sample = 0; sample < samples * samples; sample++) {
                    final double sx = column + (sample % samples + 0.5) / samples - width / 2.0;
                    final double sy = height / 2.0 - row - (sample / samples + 0.5) / samples;
                    final int colour = trace(scene, camera, sx / focalLength, sy / focalLength, hit);
                    red += (colour >> 16) & 0xff;
                    green += (colour >> 8) & 0xff;
                    blue += colour & 0xff;
                }
                final int count = samples * samples;
                buffer[column + row * width] = ((red / count) << 16) | ((green / count) << 8) | (blue / count);
            }
        })).join();
        return ! cancelled.getAsBoolean();
    }

    /**
     * Find the distance from the camera to the terrain at a location in the view.
     *
     * @return The distance in blocks, or {@link Double#POSITIVE_INFINITY} if there is no terrain there.
     */
    double getDistance(Scene scene, Camera camera, int x, int y, int width, int height) {
        final double focalLength = height / 2.0 / Math.tan(FIELD_OF_VIEW / 2);
        final Hit hit = new Hit();
        trace(scene, camera, (x + 0.5 - width / 2.0) / focalLength, (height / 2.0 - y - 0.5) / focalLength, hit);
        return hit.distance;
    }

    /**
     * Find the block at a location in the view.
     *
     * @return The block, or {@code null} if there is none, or if it is too far away to know which one it is.
     */
    Target getTarget(Scene scene, Camera camera, double x, double y, int width, int height) {
        final double focalLength = height / 2.0 / Math.tan(FIELD_OF_VIEW / 2);
        final Hit hit = new Hit();
        // Look through the openings in the textures
        hit.textures = true;
        trace(scene, camera, (x - width / 2.0) / focalLength, (height / 2.0 - y) / focalLength, hit);
        final Material material = ((hit.distance != Double.POSITIVE_INFINITY) && (hit.material != 0)) ? palette.getMaterial(hit.material) : null;
        return (material != null) ? new Target(material, hit.x, hit.y, hit.z - palette.getPartOffset(hit.material)) : null;
    }

    private int trace(Scene scene, Camera camera, double sx, double sy, Hit hit) {
        double dx = camera.forwardX + sx * camera.rightX + sy * camera.upX;
        double dy = camera.forwardY + sx * camera.rightY + sy * camera.upY;
        double dz = camera.forwardZ + sy * camera.upZ;
        final double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        dx /= length;
        dy /= length;
        dz /= length;
        int colour = march(scene, camera.x, camera.y, camera.z, dx, dy, dz, scene.viewDistance, hit);
        if (hit.shadows && (hit.distance != Double.POSITIVE_INFINITY)) {
            colour = shade(colour, getSunlight(scene, camera.x, camera.y, camera.z, dx, dy, dz, hit));
        }

        final int sky = (dz > 0) ? mix(horizonColour, skyColour, Math.min(dz * 2.0, 1.0)) : horizonColour;
        if (hit.distance == Double.POSITIVE_INFINITY) {
            colour = sky;
        } else {
            colour = mix(colour, sky, getFog(hit.distance, scene.viewDistance));
        }
        if (hit.waterStart >= 0) {
            int water = mix(colour, waterColour, 1.0 - 0.6 * Math.exp(-hit.waterLength * 0.15));
            if (hit.waterFromAbove) {
                // The lower the angle, the more the water reflects the sky
                final double fresnel = 1.0 + dz;
                water = mix(water, mix(horizonColour, skyColour, Math.min(-dz * 2.0, 1.0)), 0.05 + 0.6 * fresnel * fresnel * fresnel * fresnel);
            }
            colour = mix(water, sky, getFog(hit.waterStart, scene.viewDistance));
            if (hit.waterStart < hit.distance) {
                hit.distance = hit.waterStart;
                hit.face = FACE_TOP;
            }
        }
        if ((hit.lines != null) && (hit.distance != Double.POSITIVE_INFINITY)) {
            colour = applyLines(colour, hit.lines, camera.x + dx * hit.distance, camera.y + dy * hit.distance, dx, dy, dz, hit.distance * hit.lineSize / 2, hit.face);
        }
        if ((hit.highlight != null) && (hit.distance != Double.POSITIVE_INFINITY)) {
            final double distance = hit.distance + HIGHLIGHT_OFFSET;
            colour = applyHighlight(colour, hit.highlight, (int) Math.floor(camera.x + dx * distance), (int) Math.floor(camera.y + dy * distance), Math.max(1, (int) Math.ceil(hit.distance * hit.lineSize)));
        }
        return colour;
    }

    /**
     * Show whether there is a mirror at a location, as a blue line with black edges. Must do the same as the shader.
     *
     * @param pixel The size of a pixel at this distance.
     */
    private static int applyLines(int colour, Symmetry.Lines lines, double x, double y, double dx, double dy, double dz, double pixel, int face) {
        if (face == FACE_PLANT) {
            return colour;
        }
        final double offsetX = x - lines.x, offsetY = y - lines.y;
        double distance = Double.MAX_VALUE;
        if (lines.leftRight) {
            distance = Math.max(Math.abs(offsetX), 1e-6) * getVisibleSize(1, 0, dx, dy, dz, face);
        }
        if (lines.topBottom) {
            distance = Math.min(distance, Math.max(Math.abs(offsetY), 1e-6) * getVisibleSize(0, 1, dx, dy, dz, face));
        }
        if (lines.diagonal) {
            distance = Math.min(distance, Math.abs(offsetX - offsetY) * SQRT_HALF * getVisibleSize(SQRT_HALF, -SQRT_HALF, dx, dy, dz, face));
            distance = Math.min(distance, Math.abs(offsetX + offsetY) * SQRT_HALF * getVisibleSize(SQRT_HALF, SQRT_HALF, dx, dy, dz, face));
        }
        final double centreDistance = Math.sqrt(offsetX * offsetX + offsetY * offsetY), radius = Math.max(pixel * 8, 1.5);
        if (centreDistance < radius * 2) {
            final double length = Math.max(centreDistance, 1e-6);
            distance = Math.min(distance, Math.abs(centreDistance - radius) * getVisibleSize(offsetX / length, offsetY / length, dx, dy, dz, face));
        }
        if (distance < pixel * 1.25) {
            return mix(colour, LINE_COLOUR, 0.9);
        } else if (distance < pixel * 2.5) {
            return mix(colour, 0, 0.5);
        }
        return colour;
    }

    /**
     * Get how wide something looks that is one block wide, compared to looking straight at it. This keeps lines equally
     * wide, no matter from which side they are seen.
     *
     * @param nx The direction in which it is measured, perpendicular to the line. Has a length of one.
     */
    private static double getVisibleSize(double nx, double ny, double dx, double dy, double dz, int face) {
        final double size;
        if ((face == FACE_EAST_WEST) || (face == FACE_NORTH_SOUTH)) {
            final boolean eastWest = face == FACE_EAST_WEST;
            final double across = Math.abs(eastWest ? ny : nx);
            if (across < 0.01) {
                // The line lies exactly against the side of the block. Don't paint the whole side
                return Double.MAX_VALUE;
            }
            size = Math.abs(eastWest ? dx : dy) / Math.max(Math.sqrt(dx * dx + dy * dy), 1e-6) / across;
        } else {
            final double along = ny * dx - nx * dy;
            size = Math.abs(dz) / Math.sqrt(Math.max(1 - along * along, 1e-6));
        }
        return Math.max(size, 0.1);
    }

    /** Show whether a location is part of the highlighted area, with a white and black line around it. */
    private static int applyHighlight(int colour, Highlight highlight, int x, int y, int lineSize) {
        if (! highlight.contains(x, y)) {
            return colour;
        } else if (isHighlightEdge(highlight, x, y, lineSize)) {
            return mix(colour, 0xffffff, 0.85);
        } else if (isHighlightEdge(highlight, x, y, lineSize * 2)) {
            return mix(colour, 0, 0.5);
        }
        final int tint = getHighlightColour(highlight);
        return mix(colour, tint & 0xffffff, (tint >>> 24) / 255.0);
    }

    private static boolean isHighlightEdge(Highlight highlight, int x, int y, int size) {
        return ! (highlight.contains(x - size, y) && highlight.contains(x + size, y) && highlight.contains(x, y - size) && highlight.contains(x, y + size));
    }

    /** Get the colour of the inside of a highlighted area, including how strong it is. */
    static int getHighlightColour(Highlight highlight) {
        switch (highlight.style) {
            case BRUSH:
                return 0x18ffffff;
            case AREA:
                return 0x6040a0ff;
            default:
                return 0x70ff4040;
        }
    }

    /**
     * Find the first solid block that a ray hits, and the amount of water in front of it.
     *
     * @return The colour of the block. The other details are stored in {@code hit}.
     */
    private int march(Scene scene, double ox, double oy, double oz, double dx, double dy, double dz, double maxDistance, Hit hit) {
        final double inverseX = (dx != 0) ? 1 / dx : 0, inverseY = (dy != 0) ? 1 / dy : 0;
        int x = (int) Math.floor(ox), y = (int) Math.floor(oy);
        double t = 0.0, waterLength = 0.0, waterStart = -1.0;
        boolean waterFromAbove = false, crossedX = false;
        int colour = 0;
        hit.distance = Double.POSITIVE_INFINITY;
        hit.material = 0;
        trace:
        while (t < maxDistance) {
            final double z = oz + dz * t;
            if ((dz > 0) ? (z >= scene.max) : (z < scene.minHeight)) {
                break;
            }
            final int tileX = (x >> TILE_SIZE_BITS) - scene.tileX, tileY = (y >> TILE_SIZE_BITS) - scene.tileY;
            if ((tileX < 0) || (tileY < 0) || (tileX >= scene.size) || (tileY >= scene.size)) {
                break;
            }
            final TerrainTile tile = scene.tiles[tileX + tileY * scene.size];

            // Take the largest possible step which does not skip any terrain
            int mask = TILE_SIZE_MASK;
            double planeX = (dx > 0) ? (x | mask) + 1 : x & ~mask, planeY = (dy > 0) ? (y | mask) + 1 : y & ~mask;
            double tX = (dx != 0) ? (planeX - ox) * inverseX : Double.MAX_VALUE, tY = (dy != 0) ? (planeY - oy) * inverseY : Double.MAX_VALUE;
            if ((tile != null) && (Math.min(z, oz + dz * Math.min(tX, tY)) < tile.max)) {
                mask = CELL_SIZE - 1;
                planeX = (dx > 0) ? (x | mask) + 1 : x & ~mask;
                planeY = (dy > 0) ? (y | mask) + 1 : y & ~mask;
                tX = (dx != 0) ? (planeX - ox) * inverseX : Double.MAX_VALUE;
                tY = (dy != 0) ? (planeY - oy) * inverseY : Double.MAX_VALUE;
                final int cell = ((x & TILE_SIZE_MASK) >> CELL_BITS) + ((y & TILE_SIZE_MASK) >> CELL_BITS) * CELLS;
                if (Math.min(z, oz + dz * Math.min(tX, tY)) < tile.cellMax[cell]) {
                    // Check the columns in this cell one by one
                    final int cellX = x >> CELL_BITS, cellY = y >> CELL_BITS;
                    // In the distance columns consist of more than one block
                    final int lod = tile.lod, columnBits = TILE_SIZE_BITS - lod, columnMask = (1 << columnBits) - 1;
                    int columnX = x >> lod, columnY = y >> lod;
                    final int nextX = (dx > 0) ? 1 : 0, nextY = (dy > 0) ? 1 : 0;
                    tX = (dx != 0) ? (((columnX + nextX) << lod) - ox) * inverseX : Double.MAX_VALUE;
                    tY = (dy != 0) ? (((columnY + nextY) << lod) - oy) * inverseY : Double.MAX_VALUE;
                    double columnZ = z;
                    while (true) {
                        final int index = (columnX & columnMask) | ((columnY & columnMask) << columnBits);
                        final double tExit = Math.min(tX, tY), exitZ = oz + dz * tExit;
                        if (Math.min(columnZ, exitZ) < tile.columnMax[index]) {
                            final int top = tile.tops[index], surface = top + 1;
                            double tHit = -1.0;
                            final int cave = ((columnZ < surface) && (tile.caveOffsets != null)) ? tile.findCave(index, (int) Math.floor(columnZ)) : -1;
                            if (cave >= 0) {
                                // Inside a cave or below an overhang
                                final int floor = (short) tile.caves[cave], ceiling = (tile.caves[cave] >> 16) + 1;
                                int material = 0;
                                if ((dz < 0) && (floor > scene.minHeight) && (exitZ < floor)) {
                                    tHit = Math.max((floor - oz) / dz, t);
                                    hit.face = FACE_TOP;
                                    material = tile.caves[cave + 1] & 0xffff;
                                } else if ((dz > 0) && (exitZ >= ceiling)) {
                                    tHit = Math.max((ceiling - oz) / dz, t);
                                    hit.face = FACE_BOTTOM;
                                    material = tile.caves[cave + 1] >>> 16;
                                }
                                if ((tHit >= 0) && (! hit.shadowRay)) {
                                    hit.material = (material != 0) ? material : tile.stoneMaterial;
                                    hit.z = (hit.face == FACE_TOP) ? (floor - 1) : ceiling;
                                    colour = (material != 0) ? (palette.getBlock(material) & 0xffffff) : tile.stoneColour;
                                    final int textureColour = applyTexture(material, hit.face, colour, ox + dx * tHit - x, oy + dy * tHit - y, 1.0, dx, dy, dz, tHit, hit);
                                    colour = shade((textureColour != -1) ? textureColour : colour, getShade(hit.face));
                                }
                            } else if (columnZ < surface) {
                                // Hit the side
                                tHit = t;
                                final int blockZ = Math.min((int) Math.floor(columnZ), top);
                                hit.face = crossedX ? FACE_EAST_WEST : FACE_NORTH_SOUTH;
                                colour = (blockZ == top) ? tile.colours[index] : tile.getSideColour(index, blockZ);
                                hit.z = blockZ;
                                if (hit.textures && (lod == 0)) {
                                    final int material = (blockZ == top) ? (tile.topMaterials[index] & 0xffff) : tile.getSideMaterial(index, blockZ);
                                    hit.material = material;
                                    final int textureColour = applyTexture(material, hit.face, colour, ox + dx * t - x, oy + dy * t - y, columnZ - blockZ, dx, dy, dz, t, hit);
                                    colour = (textureColour != -1) ? textureColour : colour;
                                }
                                colour = shade(colour, getShade(hit.face));
                            } else {
                                if ((dz < 0) && (surface > scene.minHeight) && (exitZ < surface)) {
                                    // Hit the top
                                    tHit = (surface - oz) / dz;
                                }
                                if ((tile.objectOffsets != null) && (tile.objectOffsets[index] >= 0) && (tHit != t)
                                        && traceObjects(tile, x, y, index, ox, oy, oz, dx, dy, dz, t, (tHit >= 0) ? tHit : tExit, crossedX, hit)) {
                                    tHit = hit.objectDistance;
                                    colour = hit.objectColour;
                                    hit.material = hit.objectMaterial;
                                    hit.z = hit.objectZ;
                                    hit.face = hit.objectFace;
                                } else if (tHit >= 0) {
                                    float shade = 1.0f;
                                    if ((lod == 0) && (tHit < OCCLUSION_DISTANCE) && (! hit.shadowRay)) {
                                        shade = getOcclusion(scene, x, y, ox + dx * tHit - x, oy + dy * tHit - y, top);
                                    }
                                    hit.face = FACE_TOP;
                                    colour = tile.colours[index];
                                    hit.z = top;
                                    if (hit.textures && (lod == 0)) {
                                        hit.material = tile.topMaterials[index] & 0xffff;
                                        final int textureColour = applyTexture(tile.topMaterials[index] & 0xffff, FACE_TOP, colour, ox + dx * tHit - x, oy + dy * tHit - y, 1.0, dx, dy, dz, tHit, hit);
                                        colour = (textureColour != -1) ? textureColour : colour;
                                    }
                                    colour = shade(colour, shade);
                                }
                            }
                            if ((tile.water[index] > top) && (cave < 0)) {
                                // Measure how much water the ray passes through
                                final double waterSurface = tile.water[index] + WATER_SURFACE;
                                double tIn = t, tOut = (tHit >= 0) ? tHit : tExit;
                                if (dz < 0) {
                                    tIn = Math.max(tIn, (waterSurface - oz) / dz);
                                } else if (dz > 0) {
                                    tOut = Math.min(tOut, (waterSurface - oz) / dz);
                                } else if (columnZ >= waterSurface) {
                                    tOut = tIn;
                                }
                                if (tOut > tIn) {
                                    if (waterStart < 0) {
                                        waterStart = tIn;
                                        waterFromAbove = tIn > t;
                                    }
                                    waterLength += tOut - tIn;
                                }
                            }
                            if (tHit >= 0) {
                                hit.distance = tHit;
                                hit.x = x;
                                hit.y = y;
                                break trace;
                            }
                        }

                        // Move to the next column
                        final boolean leftCell;
                        if (tX < tY) {
                            t = Math.max(t, tX);
                            columnX += (dx > 0) ? 1 : -1;
                            tX = (((columnX + nextX) << lod) - ox) * inverseX;
                            crossedX = true;
                            leftCell = ((columnX << lod) >> CELL_BITS) != cellX;
                        } else {
                            t = Math.max(t, tY);
                            columnY += (dy > 0) ? 1 : -1;
                            tY = (((columnY + nextY) << lod) - oy) * inverseY;
                            crossedX = false;
                            leftCell = ((columnY << lod) >> CELL_BITS) != cellY;
                        }
                        if (lod == 0) {
                            x = columnX;
                            y = columnY;
                        } else if (leftCell) {
                            final int size = 1 << lod, columnStartX = columnX << lod, columnStartY = columnY << lod;
                            if (crossedX) {
                                x = (dx > 0) ? columnStartX : (columnStartX + size - 1);
                                y = Math.max(columnStartY, Math.min((int) Math.floor(oy + dy * t), columnStartY + size - 1));
                            } else {
                                x = Math.max(columnStartX, Math.min((int) Math.floor(ox + dx * t), columnStartX + size - 1));
                                y = (dy > 0) ? columnStartY : (columnStartY + size - 1);
                            }
                        }
                        if (leftCell) {
                            continue trace;
                        }
                        columnZ = oz + dz * t;
                        if ((t >= maxDistance) || (columnZ < scene.minHeight)) {
                            break trace;
                        }
                    }
                }
            }

            // Move to the next cell or tile
            if (tX < tY) {
                t = Math.max(t, tX);
                x = (dx > 0) ? (int) planeX : (int) planeX - 1;
                y = Math.max(y & ~mask, Math.min((int) Math.floor(oy + dy * t), y | mask));
                crossedX = true;
            } else {
                t = Math.max(t, tY);
                y = (dy > 0) ? (int) planeY : (int) planeY - 1;
                x = Math.max(x & ~mask, Math.min((int) Math.floor(ox + dx * t), x | mask));
                crossedX = false;
            }
        }

        hit.waterStart = waterStart;
        hit.waterLength = waterLength;
        hit.waterFromAbove = waterFromAbove;
        return colour;
    }

    /**
     * Find the first block above the surface of a column that a ray hits.
     *
     * @param t1 The distance at which the ray enters the column.
     * @param t2 The distance at which the ray leaves the column or hits the surface.
     * @return Whether a block was hit, in which case the details are stored in {@code hit}.
     */
    private boolean traceObjects(TerrainTile tile, int x, int y, int index, double ox, double oy, double oz, double dx, double dy, double dz, double t1, double t2, boolean crossedX, Hit hit) {
        final int[] objects = tile.objects;
        final int offset = tile.objectOffsets[index], lowest = objects[offset], highest = lowest + objects[offset + 1] - 1;
        final double z1 = oz + dz * t1, z2 = oz + dz * t2;
        final int from = Math.max((int) Math.floor(Math.min(z1, z2)), lowest), to = Math.min((int) Math.floor(Math.max(z1, z2)), highest);
        final int step = (dz < 0) ? -1 : 1;
        for (int z = (dz < 0) ? to : from; (z >= from) && (z <= to); z += step) {
            final int block = objects[offset + 2 + z - lowest];
            if (block == 0) {
                continue;
            }
            final int shape = block >>> 24;
            final int material = tile.objectMaterials[offset + 2 + z - lowest] & 0xffff;
            // In case this is the one
            hit.objectMaterial = material;
            hit.objectZ = z;
            if ((shape == BlockShapes.PLANT) || (shape == BlockShapes.FLOWER)) {
                if ((! hit.shadowRay) && tracePlant(block, material, x, y, z, ox, oy, oz, dx, dy, dz, t1, t2, hit)) {
                    return true;
                }
            } else if (shape <= BlockShapes.LEAVES) {
                final double tVertical = (dz != 0) ? (((dz < 0) ? z + 1 : z) - oz) / dz : -1.0;
                final int face;
                final double t;
                if (tVertical > t1) {
                    t = tVertical;
                    face = (dz < 0) ? FACE_TOP : FACE_BOTTOM;
                } else if (t1 > 0) {
                    t = t1;
                    face = crossedX ? FACE_EAST_WEST : FACE_NORTH_SOUTH;
                } else {
                    // The camera is inside this block
                    continue;
                }
                final int colour = applyTexture(material, face, block & 0xffffff, ox + dx * t - x, oy + dy * t - y, oz + dz * t - z, dx, dy, dz, t, hit);
                if (colour == -1) {
                    // An opening between leaves, for instance
                    continue;
                }
                hit.objectDistance = t;
                hit.objectFace = face;
                hit.objectColour = shade(colour, getShade(face));
                return true;
            } else if ((shape == BlockShapes.MODEL) || (shape == BlockShapes.PLANT_MODEL)) {
                if (traceModel(palette.getModel(material), block, x, y, z, ox, oy, oz, dx, dy, dz, t1, t2, hit)) {
                    return true;
                }
            } else if (hit.shadowRay && BlockShapes.isFlat(shape)) {
                continue;
            } else if ((shape >= BlockShapes.SLOPE) && (shape < BlockShapes.SLOPE + 4)) {
                if (traceSlope(shape - BlockShapes.SLOPE, block, material, x, y, z, ox, oy, oz, dx, dy, dz, t1, t2, hit)) {
                    return true;
                }
            } else if (traceBoxes(BlockShapes.BOXES[shape], block, material, x, y, z, ox, oy, oz, dx, dy, dz, t1, t2, hit)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Trace a block which consists of one or more boxes.
     */
    private boolean traceBoxes(double[][] boxes, int block, int material, int x, int y, int z, double ox, double oy, double oz, double dx, double dy, double dz, double t1, double t2, Hit hit) {
        final boolean flat = BlockShapes.isFlat(block >>> 24);
        double nearest = Double.MAX_VALUE;
        for (double[] box: boxes) {
            double tIn = 0.0, tOut = t2 + 1e-9;
            int face = -1;
            for (int axis = 0; axis < 3; axis++) {
                final double origin = (axis == 0) ? ox : ((axis == 1) ? oy : oz), direction = (axis == 0) ? dx : ((axis == 1) ? dy : dz);
                final double min = ((axis == 0) ? x : ((axis == 1) ? y : z)) + box[axis], max = ((axis == 0) ? x : ((axis == 1) ? y : z)) + box[axis + 3];
                if (direction == 0) {
                    if ((origin < min) || (origin > max)) {
                        tOut = -1.0;
                    }
                    continue;
                }
                final double tNear = (((direction > 0) ? min : max) - origin) / direction, tFar = (((direction > 0) ? max : min) - origin) / direction;
                if (tNear > tIn) {
                    tIn = tNear;
                    face = (axis == 0) ? FACE_EAST_WEST : ((axis == 1) ? FACE_NORTH_SOUTH : ((dz < 0) ? FACE_TOP : FACE_BOTTOM));
                }
                tOut = Math.min(tOut, tFar);
            }
            if ((tIn >= tOut) || (face == -1) || (Math.max(tIn, t1) >= nearest) || (flat && ((face == FACE_EAST_WEST) || (face == FACE_NORTH_SOUTH)))) {
                continue;
            }
            final double t = Math.max(tIn, t1);
            final int colour = applyTexture(material, face, block & 0xffffff, ox + dx * t - x, oy + dy * t - y, oz + dz * t - z, dx, dy, dz, t, hit);
            if (colour != -1) {
                nearest = t;
                hit.objectFace = face;
                hit.objectColour = shade(colour, getShade(face));
            }
        }
        hit.objectDistance = nearest;
        return nearest != Double.MAX_VALUE;
    }

    /**
     * Trace a block which consists of rectangles in any orientation.
     */
    private boolean traceModel(BlockModel model, int block, int x, int y, int z, double ox, double oy, double oz, double dx, double dy, double dz, double t1, double t2, Hit hit) {
        double nearest = Double.MAX_VALUE;
        final double startX = ox - x, startY = oy - y, startZ = oz - z;
        for (BlockModel.Quad quad: model.quads) {
            final float[] data = quad.data;
            final double angle = data[0] * dx + data[1] * dy + data[2] * dz;
            if ((angle >= -1e-6) || (hit.shadowRay && (! quad.castsShadow))) {
                // Seen from behind
                continue;
            }
            final double t = -(data[0] * startX + data[1] * startY + data[2] * startZ + data[3]) / angle;
            // The last one of several in the same place is on top
            if ((t <= 0) || (t < t1 - MARGIN) || (t > t2 + MARGIN) || (t > nearest + 1e-5)) {
                continue;
            }
            final double hitX = startX + dx * t, hitY = startY + dy * t, hitZ = startZ + dz * t;
            final double a = data[4] * hitX + data[5] * hitY + data[6] * hitZ + data[7], b = data[8] * hitX + data[9] * hitY + data[10] * hitZ + data[11];
            if ((a < -MARGIN) || (a > 1 + MARGIN) || (b < -MARGIN) || (b > 1 + MARGIN)) {
                continue;
            }
            int colour = block & 0xffffff;
            if (! hit.shadowRay) {
                final double size = t * hit.pixelSize * data[19] / Math.sqrt(Math.max(-angle, 0.05));
                final int textureColour = quad.texture.apply(colour, data[12] + a * data[13] + b * data[14], data[15] + a * data[16] + b * data[17], size);
                if (textureColour == -1) {
                    continue;
                }
                colour = hit.textures ? textureColour : colour;
            }
            nearest = t;
            hit.objectFace = quad.face;
            hit.objectColour = shade(colour, data[18]);
        }
        hit.objectDistance = nearest;
        return nearest != Double.MAX_VALUE;
    }

    /**
     * Trace a sheet that goes up from one side of a block to the other.
     *
     * @param direction The side where it is highest: 0 for north, 1 for east, 2 for south and 3 for west.
     */
    private boolean traceSlope(int direction, int block, int material, int x, int y, int z, double ox, double oy, double oz, double dx, double dy, double dz, double t1, double t2, Hit hit) {
        final boolean alongX = (direction & 1) != 0, increasing = (direction == 1) || (direction == 2);
        final double origin = alongX ? (ox - x) : (oy - y), speed = alongX ? dx : dy;
        final double height = increasing ? origin : (1.0 - origin), climb = increasing ? speed : -speed;
        if (dz == climb) {
            return false;
        }
        final double t = (height + z - oz) / (dz - climb);
        if ((t <= 0) || (t < t1) || (t > t2)) {
            return false;
        }
        final double hitHeight = height + climb * t;
        if ((hitHeight < 0) || (hitHeight > 1)) {
            return false;
        }
        final int colour = applyTexture(material, FACE_TOP, block & 0xffffff, ox + dx * t - x, oy + dy * t - y, hitHeight, dx, dy, dz, t, hit);
        if (colour == -1) {
            return false;
        }
        hit.objectDistance = t;
        hit.objectFace = FACE_TOP;
        hit.objectColour = shade(colour, getShade(FACE_TOP));
        return true;
    }

    /**
     * Trace a plant, which consists of two crossed vertical planes. Without textures these show blades of different
     * heights, or a flower.
     */
    private boolean tracePlant(int block, int material, int x, int y, int z, double ox, double oy, double oz, double dx, double dy, double dz, double t1, double t2, Hit hit) {
        final boolean flower = (block >>> 24) == BlockShapes.FLOWER;
        final BlockTextures blockTextures = hit.textures ? palette.getTextures(material) : null;
        double nearest = Double.MAX_VALUE;
        int colour = block & 0xffffff;
        for (int plane = 0; plane < 2; plane++) {
            final double speed = (plane == 0) ? dx - dy : dx + dy;
            if (speed == 0) {
                continue;
            }
            final double t = ((plane == 0) ? (x - y) - (ox - oy) : (x + y + 1) - (ox + oy)) / speed;
            if ((t <= 0) || (t < t1) || (t > t2) || (t >= nearest)) {
                continue;
            }
            final double height = oz + dz * t - z, across = ox + dx * t - x;
            if ((height < 0) || (height >= 1) || (across < 0) || (across >= 1)) {
                continue;
            }
            if (blockTextures != null) {
                final int textureColour = blockTextures.apply(BlockTextures.FACE_PLANT, block & 0xffffff, across, 1.0 - height, t * hit.pixelSize);
                if (textureColour != -1) {
                    nearest = t;
                    colour = textureColour;
                }
                continue;
            }
            if (flower) {
                // A stem with a flower on top
                final double distance = Math.abs(across - 0.5);
                if ((height < 0.35) ? (distance < 0.06) : ((height < 0.7) && (distance < 0.2))) {
                    nearest = t;
                    colour = (height < 0.35) ? STEM_COLOUR : block & 0xffffff;
                }
                continue;
            }
            int hash = (x * 31 + y * 17 + plane * 7 + (int) (across * 10)) * 0x2c1b3c6d;
            hash ^= hash >>> 15;
            if (((hash & 3) != 0) && (height < 0.4 + 0.2 * ((hash >> 2) & 3))) {
                nearest = t;
            }
        }
        if (nearest == Double.MAX_VALUE) {
            return false;
        }
        hit.objectDistance = nearest;
        hit.objectFace = FACE_PLANT;
        hit.objectColour = shade(colour, getShade(FACE_PLANT));
        return true;
    }

    /**
     * Apply the texture of a block, if any, to its colour.
     *
     * @param x The location on the block, from zero to one. Likewise for {@code y} and {@code z}.
     * @param t The distance from the camera.
     * @return The colour, or {@code -1} if the block is transparent here.
     */
    private int applyTexture(int material, int face, int colour, double x, double y, double z, double dx, double dy, double dz, double t, Hit hit) {
        final BlockTextures blockTextures = hit.textures ? palette.getTextures(material) : null;
        if (blockTextures == null) {
            return colour;
        }
        // The shallower the angle, the more of the texture is covered by a pixel
        final double angle = Math.abs((face == FACE_EAST_WEST) ? dx : ((face == FACE_NORTH_SOUTH) ? dy : dz));
        final double size = t * hit.pixelSize / Math.sqrt(Math.max(angle, 0.05));
        switch (face) {
            case FACE_EAST_WEST:
                return blockTextures.apply(face, colour, y, 1.0 - z, size);
            case FACE_NORTH_SOUTH:
                return blockTextures.apply(face, colour, x, 1.0 - z, size);
            default:
                return blockTextures.apply(face, colour, x, y, size);
        }
    }

    private static float getShade(int face) {
        switch (face) {
            case FACE_EAST_WEST:
                return SHADE_EAST_WEST;
            case FACE_NORTH_SOUTH:
                return SHADE_NORTH_SOUTH;
            case FACE_BOTTOM:
                return SHADE_BOTTOM;
            case FACE_PLANT:
                return 0.92f;
            default:
                return 1.0f;
        }
    }

    /**
     * Determine how much sunlight reaches the location that was hit by a ray.
     */
    private float getSunlight(Scene scene, double ox, double oy, double oz, double dx, double dy, double dz, Hit hit) {
        final double distance = hit.distance, reach = Math.min(SHADOW_DISTANCE, scene.viewDistance);
        final double strength = Math.min((reach - distance) / (reach * 0.3), 1.0);
        if (strength <= 0.0) {
            return 1.0f;
        }
        double x = ox + dx * distance, y = oy + dy * distance, z = oz + dz * distance;
        boolean shadow = false;
        switch (hit.face) {
            // The sides which are turned away from the sun are always in shadow
            case FACE_EAST_WEST:
                shadow = dx < 0;
                x -= SHADOW_OFFSET;
                break;
            case FACE_NORTH_SOUTH:
                shadow = dy < 0;
                y -= SHADOW_OFFSET;
                break;
            case FACE_BOTTOM:
                shadow = true;
                break;
            case FACE_TOP:
                z += SHADOW_OFFSET;
                break;
            default:
                break;
        }
        if (! shadow) {
            if (hit.shadow == null) {
                hit.shadow = new Hit();
                hit.shadow.shadowRay = true;
            }
            march(scene, x, y, z, SUN_X, SUN_Y, SUN_Z, SHADOW_LENGTH, hit.shadow);
            shadow = hit.shadow.distance != Double.POSITIVE_INFINITY;
        }
        return shadow ? (float) (1.0 - (1.0 - SHADOW) * strength) : 1.0f;
    }

    /**
     * Darken the edges of a block's top which are next to a higher block.
     */
    private static float getOcclusion(Scene scene, int x, int y, double fractionX, double fractionY, int top) {
        double occlusion = 0.0;
        final int sideX = (fractionX < 0.5) ? x - 1 : x + 1, sideY = (fractionY < 0.5) ? y - 1 : y + 1;
        final double distanceX = Math.min(fractionX, 1.0 - fractionX), distanceY = Math.min(fractionY, 1.0 - fractionY);
        if (scene.isGround(sideX, y, top + 1)) {
            occlusion = 0.5 - distanceX;
        }
        if (scene.isGround(x, sideY, top + 1)) {
            occlusion += 0.5 - distanceY;
        }
        if ((occlusion == 0.0) && scene.isGround(sideX, sideY, top + 1)) {
            occlusion = 0.5 - Math.max(distanceX, distanceY);
        }
        return (float) (1.0 - 0.6 * Math.max(0.0, Math.min(occlusion, 0.7)));
    }

    private static double getFog(double distance, double viewDistance) {
        final double fog = Math.max(0.0, Math.min((distance / viewDistance - 0.6) / 0.4, 1.0));
        return fog * fog * (3.0 - 2.0 * fog);
    }

    private static int shade(int colour, float amount) {
        return ((int) (((colour >> 16) & 0xff) * amount) << 16) | ((int) (((colour >> 8) & 0xff) * amount) << 8) | (int) ((colour & 0xff) * amount);
    }

    private static int mix(int colour1, int colour2, double amount) {
        final int weight = (int) (amount * 256);
        final int red = ((colour1 >> 16) & 0xff) * (256 - weight) + ((colour2 >> 16) & 0xff) * weight;
        final int green = ((colour1 >> 8) & 0xff) * (256 - weight) + ((colour2 >> 8) & 0xff) * weight;
        final int blue = (colour1 & 0xff) * (256 - weight) + (colour2 & 0xff) * weight;
        return ((red >> 8) << 16) | ((green >> 8) << 8) | (blue >> 8);
    }

    private final BlockPalette palette;

    /** Make sure that nothing falls in between two columns. */
    private static final double MARGIN = 1e-4;
    private final int waterColour, skyColour, horizonColour;
    private volatile boolean textures, shadows;

    /** To find the block that was hit, instead of the one in front of it. */
    static final double HIGHLIGHT_OFFSET = 0.002;
    private static final double SQRT_HALF = Math.sqrt(0.5);
    static final int LINE_COLOUR = WorldPainter.SYMMETRY_COLOUR.getRGB() & 0xffffff;
    /** The feet of a player are on the ground, and not behind it. */
    private static final double SIGHT_MARGIN = 0.02;
    static final double FIELD_OF_VIEW = Math.toRadians(60);

    private static final double WATER_SURFACE = 0.875, OCCLUSION_DISTANCE = 200;
    static final float SHADE_NORTH_SOUTH = 0.8f, SHADE_EAST_WEST = 0.65f, SHADE_BOTTOM = 0.55f;
    private static final double SHADOW = 0.68, SHADOW_DISTANCE = 1000, SHADOW_LENGTH = 200, SHADOW_OFFSET = 0.001;
    /** The direction of the sun, which is in the northwest, like in the 2D view. */
    private static final double SUN_X = -0.5145, SUN_Y = -0.3430, SUN_Z = 0.7859;
    private static final int STEM_COLOUR = 0x4a7a2c;
    // Leave a processor free for the rest of the application
    private static final ForkJoinPool POOL = new ForkJoinPool(Math.max(1, Runtime.getRuntime().availableProcessors() - 1));

    static final class Target {
        Target(Material material, int x, int y, int z) {
            this.material = material;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        final Material material;
        /** The location in world coordinates, where Z is the height. */
        final int x, y, z;
    }

    private static final class Hit {
        Highlight highlight;
        Symmetry.Lines lines;
        /** The width of the line around the highlight, per block of distance. */
        double lineSize;
        // Settings
        boolean textures, shadows, shadowRay;
        /** The size of a pixel at a distance of one block. */
        double pixelSize;
        // Results
        double distance, objectDistance, waterStart, waterLength;
        int face, objectColour, objectFace, objectMaterial, objectZ;
        /** The number of the material (zero if it is not known) and the location of the block. */
        int material, x, y, z;
        boolean waterFromAbove;
        /** For tracing shadows. */
        Hit shadow;
    }

    /**
     * Determines what is between the camera and something that is not part of the scene. For use by one thread.
     */
    final class Sight {
        /**
         * @param pixelSize The size of a pixel at a distance of one block.
         */
        Sight(Scene scene, Camera camera, double pixelSize) {
            this.scene = scene;
            this.camera = camera;
            hit.textures = textures;
            hit.pixelSize = pixelSize;
        }

        /**
         * Check whether there is something solid in front of a location.
         *
         * @param distance The distance from the camera to the location, in the specified direction.
         */
        boolean isBlocked(double dx, double dy, double dz, double distance) {
            march(scene, camera.x, camera.y, camera.z, dx, dy, dz, distance, hit);
            waterLength = (hit.waterStart >= 0) ? Math.max(Math.min(hit.waterLength, distance - hit.waterStart), 0.0) : 0.0;
            return hit.distance < distance - SIGHT_MARGIN;
        }

        /**
         * Get the amount of water in front of the last location.
         */
        double getWaterLength() {
            return waterLength;
        }

        /**
         * Apply the water and fog in front of a location to its colour.
         */
        int applyAir(int colour, double dz, double distance, double waterLength) {
            if (waterLength > 0) {
                colour = mix(colour, waterColour, 1.0 - 0.6 * Math.exp(-waterLength * 0.15));
            }
            final int sky = (dz > 0) ? mix(horizonColour, skyColour, Math.min(dz * 2.0, 1.0)) : horizonColour;
            return mix(colour, sky, getFog(distance, scene.viewDistance));
        }

        private final Scene scene;
        private final Camera camera;
        private final Hit hit = new Hit();
        private double waterLength;
    }

    /**
     * The tiles around the camera. Immutable.
     */
    static final class Scene {
        /**
         * @param tileX The X coordinate of the first tile.
         * @param tileY The Y coordinate of the first tile.
         * @param size  The number of tiles in each direction.
         * @param tiles The tiles, row by row. Tiles may be missing.
         */
        Scene(int tileX, int tileY, int size, TerrainTile[] tiles, int minHeight, double viewDistance) {
            this.tileX = tileX;
            this.tileY = tileY;
            this.size = size;
            this.tiles = tiles;
            this.minHeight = minHeight;
            this.viewDistance = viewDistance;
            int max = minHeight;
            for (TerrainTile tile: tiles) {
                if (tile != null) {
                    max = Math.max(max, tile.max);
                }
            }
            this.max = max;
        }

        /** Get the same scene with a new version of one of its tiles. */
        Scene withTile(int index, TerrainTile tile) {
            final TerrainTile[] newTiles = tiles.clone();
            newTiles[index] = tile;
            return new Scene(tileX, tileY, size, newTiles, minHeight, viewDistance);
        }

        /** Determine whether there is solid ground somewhere, and not air or a cave or space below an overhang. */
        boolean isGround(int x, int y, int z) {
            final int column = (x >> TILE_SIZE_BITS) - tileX, row = (y >> TILE_SIZE_BITS) - tileY;
            if ((column < 0) || (row < 0) || (column >= size) || (row >= size)) {
                return false;
            }
            final TerrainTile tile = tiles[column + row * size];
            if (tile == null) {
                return false;
            }
            final int index = ((x & TILE_SIZE_MASK) >> tile.lod) | (((y & TILE_SIZE_MASK) >> tile.lod) << (TILE_SIZE_BITS - tile.lod));
            return (z <= tile.tops[index]) && ((tile.lod != 0) || (tile.findCave(index, z) < 0));
        }

        final int tileX, tileY, size, minHeight, max;
        final TerrainTile[] tiles;
        final double viewDistance;
    }

    /**
     * A location and viewing direction. Immutable.
     */
    static final class Camera {
        /**
         * @param yaw   The compass direction in radians; zero is north and east is positive.
         * @param pitch The angle above the horizon in radians.
         */
        Camera(double x, double y, double z, double yaw, double pitch) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            forwardX = Math.sin(yaw) * Math.cos(pitch);
            forwardY = -Math.cos(yaw) * Math.cos(pitch);
            forwardZ = Math.sin(pitch);
            rightX = Math.cos(yaw);
            rightY = Math.sin(yaw);
            upX = -Math.sin(yaw) * Math.sin(pitch);
            upY = Math.cos(yaw) * Math.sin(pitch);
            upZ = Math.cos(pitch);
        }

        final double x, y, z, yaw, pitch, forwardX, forwardY, forwardZ, rightX, rightY, upX, upY, upZ;
    }
}
