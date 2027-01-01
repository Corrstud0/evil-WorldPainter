#version 430 core

// The same algorithm as PerspectiveRenderer, which is used if there is no suitable graphics card; keep them the same. All
// coordinates are relative to the tile that contains the camera, because the graphics card has less precision. For the
// layout of the buffers see GpuRenderer.

layout(std430, binding = 0) readonly buffer TileData { uint data[]; };
// Per tile: offset in data (or -1), highest block (16 bits), level of detail (8 bits) and whether there are outlines of
// buildings on a tile without details, colour of stone, material of stone (16 bits) and what is there instead of that
// below level zero (16 bits; zero if it is the same)
layout(std430, binding = 1) readonly buffer Tiles { ivec4 tiles[]; };
// Per material: for each of the five faces the number of the texture (-1 for none), plus 0x40000000 if it is turned; then
// whether there are any textures; the colour; and the number of the first rectangle (24 bits) and the number of rectangles of
// which it consists, if it has an exact shape
layout(std430, binding = 2) readonly buffer Materials { int materials[]; };
layout(std430, binding = 3) readonly buffer Textures { uint texels[]; };
// Per shape the number of the first box and the number of boxes, followed by the boxes
layout(std430, binding = 4) readonly buffer Shapes { ivec2 shapes[256]; float boxes[]; };

// Which columns to highlight, row by row; one bit per column
layout(std430, binding = 5) readonly buffer Highlight { uint highlighted[]; };

// The rectangles of which blocks consist; see BlockModel.Quad. The last two are the number of the texture, and the kind of
// side plus eight if it casts a shadow.
layout(std430, binding = 6) readonly buffer Quads { float quads[]; };

uniform ivec2 baseTile, sceneTile;
// The location and size in blocks. The width is zero if there is nothing to highlight
uniform ivec4 highlightArea;
uniform vec4 highlightColour;
// For every copy: how to get from a location in it to the one in the original
uniform int highlightCopies;
uniform ivec4 highlightTurns[8];
uniform ivec2 highlightOffsets[8];
// Where the mirrors are, if the user wants symmetry: whether there are any, and then whether there is one from north to
// south, one from west to east, and two diagonal ones
uniform ivec4 symmetryLines;
uniform vec2 symmetryCentre;
uniform vec3 symmetryColour;
uniform int sceneSize, minHeight, maxHeight, samples;
uniform float viewDistance, focalLength;
uniform vec2 imageSize;
uniform vec3 camera, forward, right, up;
uniform vec3 waterColour, skyColour, horizonColour;
uniform bool showTextures, showShadows;

out vec4 result;

const int TILE_BITS = 7, TILE_MASK = 127, CELL_BITS = 3, CELL_MASK = 7, CELL_WORDS = 128;
const int CUBE = 1, LEAVES = 2, PLANT = 3, FLOWER = 8, FIRST_FLAT = 200, LAST_FLAT = 237, SLOPE = 234, MODEL = 254, PLANT_MODEL = 253;
const int QUAD_LENGTH = 22;
const float MARGIN = 0.0005;
const int EAST_WEST = 0, NORTH_SOUTH = 1, TOP = 2, BOTTOM = 3, PLANT_FACE = 4;
const float WATER_SURFACE = 0.875, OCCLUSION_DISTANCE = 200.0;
const float SHADOW = 0.68, SHADOW_DISTANCE = 1000.0, SHADOW_LENGTH = 200.0, SHADOW_OFFSET = 0.004;
const vec3 SUN = vec3(-0.5145, -0.3430, 0.7859);
const vec3 STEM_COLOUR = vec3(74.0, 122.0, 44.0) / 255.0;
const float SHADES[5] = float[5](0.65, 0.8, 1.0, 0.55, 0.92);
const float FAR = 1e30;

struct Hit {
    float distance, waterStart, waterLength;
    int face;
    bool waterFromAbove;
};

struct ObjectHit {
    float distance;
    int face;
    vec3 colour;
};

float pixelSize;

vec3 unpackColour(uint colour) {
    return vec3((colour >> 16) & 0xffu, (colour >> 8) & 0xffu, colour & 0xffu) / 255.0;
}

int columnIndex(ivec2 column, int lod) {
    return (lod == 0)
            ? ((((column.x >> 3) | ((column.y >> 3) << 4)) << 6) | (column.x & 7) | ((column.y & 7) << 3))
            : (column.x | (column.y << (TILE_BITS - lod)));
}

/** The level of the surface. */
int getSurface(uint word) {
    return int(word << 19) >> 19;
}

/** The level of the highest water block. */
int getWater(uint word) {
    return int(word << 6) >> 19;
}

/** The top of the highest block, including water and objects. */
int getColumnMax(uint word) {
    const int surface = getSurface(word), objects = int(word >> 26);
    return max(surface + ((objects == 63) ? 8192 : objects), getWater(word)) + 1;
}

/**
 * Apply the texture of a block to its colour.
 *
 * @return Whether the block is opaque here.
 */
bool applyTexels(int entry, int level, inout vec3 colour, vec2 location) {
    const int bits = 4 - level, limit = (1 << bits) - 1;
    const ivec2 texel = clamp(ivec2(location * float(limit + 1)), ivec2(0), ivec2(limit));
    // The axes may trade places, and may run in the other direction
    ivec2 position = ((entry & 0x10000000) != 0) ? texel.yx : texel;
    position.x = ((entry & 0x20000000) != 0) ? (limit - position.x) : position.x;
    position.y = ((entry & 0x40000000) != 0) ? (limit - position.y) : position.y;
    const int start = (entry & 0x0fffffff) * 340 + ((level == 0) ? 0 : ((level == 1) ? 256 : ((level == 2) ? 320 : 336)));
    const uint pixel = texels[start + (position.x | (position.y << bits))];
    const uint kind = pixel >> 24;
    if (kind == 0u) {
        return false;
    } else if (kind == 2u) {
        colour = unpackColour(pixel);
    } else {
        colour = min(colour * unpackColour(pixel) * (255.0 / 128.0), vec3(1.0));
    }
    return true;
}

int getLevel(float size) {
    return clamp(int(ceil(log2(max(size * 16.0, 0.5)))), 0, 4);
}

bool applyPixels(int textures, int face, inout vec3 colour, vec2 location, float size) {
    const int entry = materials[textures + face];
    if (entry == -1) {
        return true;
    }
    int level = getLevel(size);
    if (level == 4) {
        // Too small to see any details
        if (face != PLANT_FACE) {
            return true;
        }
        level = 3;
    }
    return applyTexels(entry, level, colour, location);
}

bool applyTexture(int material, int face, inout vec3 colour, vec3 location, vec3 d, float t) {
    const int textures = material * 8;
    if (materials[textures + 5] == 0) {
        return true;
    }
    // The shallower the angle, the more of the texture is covered by a pixel
    const float angle = abs((face == EAST_WEST) ? d.x : ((face == NORTH_SOUTH) ? d.y : d.z));
    const float size = t * pixelSize / sqrt(max(angle, 0.05));
    const vec2 uv = (face == EAST_WEST) ? vec2(location.y, 1.0 - location.z) : ((face == NORTH_SOUTH) ? vec2(location.x, 1.0 - location.z) : location.xy);
    return applyPixels(textures, face, colour, uv, size);
}

/** A plant consists of two crossed vertical planes. */
bool tracePlant(uint block, int material, ivec3 position, vec3 o, vec3 d, float t1, float t2, inout ObjectHit hit) {
    const bool flower = int(block >> 24) == FLOWER;
    const int textures = material * 8;
    const bool textured = showTextures && (materials[textures + 5] != 0);
    const vec3 blockColour = unpackColour(block);
    float nearest = FAR;
    vec3 colour = blockColour;
    for (int plane = 0; plane < 2; plane++) {
        const float speed = (plane == 0) ? (d.x - d.y) : (d.x + d.y);
        if (speed == 0.0) {
            continue;
        }
        const float t = ((plane == 0) ? (float(position.x - position.y) - (o.x - o.y)) : (float(position.x + position.y + 1) - (o.x + o.y))) / speed;
        if ((t <= 0.0) || (t < t1) || (t > t2) || (t >= nearest)) {
            continue;
        }
        const float height = o.z + d.z * t - float(position.z), across = o.x + d.x * t - float(position.x);
        if ((height < 0.0) || (height >= 1.0) || (across < 0.0) || (across >= 1.0)) {
            continue;
        }
        if (textured) {
            vec3 pixel = blockColour;
            if (applyPixels(textures, PLANT_FACE, pixel, vec2(across, 1.0 - height), t * pixelSize)) {
                nearest = t;
                colour = pixel;
            }
        } else if (flower) {
            // A stem with a flower on top
            const float side = abs(across - 0.5);
            if ((height < 0.35) ? (side < 0.06) : ((height < 0.7) && (side < 0.2))) {
                nearest = t;
                colour = (height < 0.35) ? STEM_COLOUR : blockColour;
            }
        } else {
            const ivec2 world = position.xy + (baseTile << TILE_BITS);
            uint hash = uint(world.x * 31 + world.y * 17 + plane * 7 + int(across * 10.0)) * 0x2c1b3c6du;
            hash ^= hash >> 15;
            if (((hash & 3u) != 0u) && (height < 0.4 + 0.2 * float((hash >> 2) & 3u))) {
                nearest = t;
            }
        }
    }
    if (nearest == FAR) {
        return false;
    }
    hit = ObjectHit(nearest, PLANT_FACE, colour * SHADES[PLANT_FACE]);
    return true;
}

/** A block which consists of rectangles in any orientation. */
bool traceModel(uint block, int material, ivec3 position, vec3 o, vec3 d, float t1, float t2, bool shadowRay, inout ObjectHit hit) {
    const int model = materials[material * 8 + 7], first = model >> 8, count = model & 0xff;
    const vec3 start = o - vec3(position);
    float nearest = FAR;
    for (int i = first; i < first + count; i++) {
        const int quad = i * QUAD_LENGTH;
        const vec3 normal = vec3(quads[quad], quads[quad + 1], quads[quad + 2]);
        const float angle = dot(normal, d);
        const int kind = floatBitsToInt(quads[quad + 21]);
        if ((angle >= -1e-6) || (shadowRay && ((kind & 8) == 0))) {
            // Seen from behind
            continue;
        }
        const float t = -(dot(normal, start) + quads[quad + 3]) / angle;
        // The last one of several in the same place is on top
        if ((t <= 0.0) || (t < t1 - MARGIN) || (t > t2 + MARGIN) || (t > nearest + 1e-4)) {
            continue;
        }
        const vec3 location = start + d * t;
        const float a = dot(vec3(quads[quad + 4], quads[quad + 5], quads[quad + 6]), location) + quads[quad + 7];
        const float b = dot(vec3(quads[quad + 8], quads[quad + 9], quads[quad + 10]), location) + quads[quad + 11];
        if ((a < -MARGIN) || (a > 1.0 + MARGIN) || (b < -MARGIN) || (b > 1.0 + MARGIN)) {
            continue;
        }
        vec3 colour = unpackColour(block);
        if (! shadowRay) {
            const vec2 uv = vec2(quads[quad + 12] + a * quads[quad + 13] + b * quads[quad + 14], quads[quad + 15] + a * quads[quad + 16] + b * quads[quad + 17]);
            vec3 pixel = colour;
            if (! applyTexels(floatBitsToInt(quads[quad + 20]), min(getLevel(t * pixelSize * quads[quad + 19] / sqrt(max(-angle, 0.05))), 3), pixel, uv)) {
                continue;
            }
            colour = showTextures ? pixel : colour;
        }
        nearest = t;
        hit = ObjectHit(t, kind & 7, colour * quads[quad + 18]);
    }
    return nearest != FAR;
}

/** A sheet that goes up from one side of a block to the other. The direction is 0 for north, 1 for east, etc. */
bool traceSlope(int direction, uint block, int material, ivec3 position, vec3 o, vec3 d, float t1, float t2, inout ObjectHit hit) {
    const bool alongX = (direction & 1) != 0, increasing = (direction == 1) || (direction == 2);
    const float start = alongX ? (o.x - float(position.x)) : (o.y - float(position.y)), speed = alongX ? d.x : d.y;
    const float height = increasing ? start : (1.0 - start), climb = increasing ? speed : -speed;
    if (d.z == climb) {
        return false;
    }
    const float t = (height + float(position.z) - o.z) / (d.z - climb);
    const float hitHeight = height + climb * t;
    if ((t <= 0.0) || (t < t1) || (t > t2) || (hitHeight < 0.0) || (hitHeight > 1.0)) {
        return false;
    }
    vec3 colour = unpackColour(block);
    if (showTextures && (! applyTexture(material, TOP, colour, o + d * t - vec3(position), d, t))) {
        return false;
    }
    hit = ObjectHit(t, TOP, colour * SHADES[TOP]);
    return true;
}

bool traceBoxes(uint block, int material, ivec3 position, vec3 o, vec3 d, float t1, float t2, bool shadowRay, inout ObjectHit hit) {
    const ivec2 shape = shapes[block >> 24];
    const bool flatShape = (int(block >> 24) >= FIRST_FLAT) && (int(block >> 24) <= LAST_FLAT);
    const vec3 inverse = 1.0 / d;
    float nearest = FAR;
    for (int i = shape.x; i < shape.x + shape.y; i++) {
        const vec3 low = vec3(position) + vec3(boxes[i * 6], boxes[i * 6 + 1], boxes[i * 6 + 2]);
        const vec3 high = vec3(position) + vec3(boxes[i * 6 + 3], boxes[i * 6 + 4], boxes[i * 6 + 5]);
        const vec3 ta = (low - o) * inverse, tb = (high - o) * inverse, tNear = min(ta, tb), tFar = max(ta, tb);
        const float tIn = max(max(tNear.x, tNear.y), tNear.z), tOut = min(min(min(tFar.x, tFar.y), tFar.z), t2 + 1e-4);
        const float t = max(tIn, t1);
        if ((tIn <= 0.0) || (tIn >= tOut) || (t >= nearest)) {
            continue;
        }
        const int face = (tIn == tNear.x) ? EAST_WEST : ((tIn == tNear.y) ? NORTH_SOUTH : ((d.z < 0.0) ? TOP : BOTTOM));
        if (flatShape && ((face == EAST_WEST) || (face == NORTH_SOUTH))) {
            continue;
        }
        vec3 colour = unpackColour(block);
        if (shadowRay || (! showTextures) || applyTexture(material, face, colour, o + d * t - vec3(position), d, t)) {
            nearest = t;
            hit = ObjectHit(t, face, colour * SHADES[face]);
        }
    }
    return nearest != FAR;
}

/** Find the first block above the surface of a column that a ray hits. */
bool traceObjects(int start, ivec2 column, vec3 o, vec3 d, float t1, float t2, bool crossedX, bool shadowRay, inout ObjectHit hit) {
    const uint counts = data[start];
    const int stripCount = int(counts & 0xfffu), count = int((counts >> 12) & 0xfffu), lowest = int(data[start + 1]), highest = lowest + count - 1;
    const int blocks = start + 2 + stripCount, blockMaterials = blocks + count;
    const float z1 = o.z + d.z * t1, z2 = o.z + d.z * t2;
    const int from = max(int(floor(min(z1, z2))), lowest), to = min(int(floor(max(z1, z2))), highest), direction = (d.z < 0.0) ? -1 : 1;
    for (int z = (d.z < 0.0) ? to : from; (z >= from) && (z <= to); z += direction) {
        const uint block = data[blocks + z - lowest];
        if (block == 0u) {
            continue;
        }
        const int shape = int(block >> 24);
        const ivec3 position = ivec3(column, z);
        int material = 0;
        const bool exact = (shape == MODEL) || (shape == PLANT_MODEL);
        if (exact || (showTextures && (! shadowRay))) {
            const int number = stripCount + z - lowest;
            material = int((data[blockMaterials + (number >> 1)] >> ((number & 1) << 4)) & 0xffffu);
        }
        if ((shape == PLANT) || (shape == FLOWER)) {
            if ((! shadowRay) && tracePlant(block, material, position, o, d, t1, t2, hit)) {
                return true;
            }
        } else if (shape <= LEAVES) {
            const float tVertical = (float((d.z < 0.0) ? (z + 1) : z) - o.z) / d.z;
            int face;
            float t;
            if (tVertical > t1) {
                t = tVertical;
                face = (d.z < 0.0) ? TOP : BOTTOM;
            } else if (t1 > 0.0) {
                t = t1;
                face = crossedX ? EAST_WEST : NORTH_SOUTH;
            } else {
                // The camera is inside this block
                continue;
            }
            vec3 colour = unpackColour(block);
            if ((! shadowRay) && showTextures && (! applyTexture(material, face, colour, o + d * t - vec3(position), d, t))) {
                // An opening between leaves, for instance
                continue;
            }
            hit = ObjectHit(t, face, colour * SHADES[face]);
            return true;
        } else if (exact) {
            if (traceModel(block, material, position, o, d, t1, t2, shadowRay, hit)) {
                return true;
            }
        } else if (shadowRay && (shape >= FIRST_FLAT) && (shape <= LAST_FLAT)) {
            continue;
        } else if ((shape >= SLOPE) && (shape < SLOPE + 4)) {
            if (traceSlope(shape - SLOPE, block, material, position, o, d, t1, t2, hit)) {
                return true;
            }
        } else if (traceBoxes(block, material, position, o, d, t1, t2, shadowRay, hit)) {
            return true;
        }
    }
    return false;
}

/**
 * Find the open space below the surface that contains a block.
 *
 * @param start Where the details of the column are, or zero if there are none.
 * @return Its location, or -1 if there is none.
 */
int findCave(int start, int z) {
    if (start == 0) {
        return -1;
    }
    const uint counts = data[start];
    const int total = int(counts & 0xfffu) + int((counts >> 12) & 0xfffu), first = start + 2 + total + ((total + 1) >> 1);
    for (int i = first; i < first + int(counts >> 24) * 2; i += 2) {
        const int levels = int(data[i]);
        if (z > (levels >> 16)) {
            break;
        } else if (z >= ((levels << 16) >> 16)) {
            return i;
        }
    }
    return -1;
}

/** Determine whether there is solid ground somewhere, and not air or a cave or space below an overhang. */
bool isGround(ivec2 position, int z) {
    const ivec2 tile = (position >> TILE_BITS) - sceneTile;
    if (any(lessThan(tile, ivec2(0))) || any(greaterThanEqual(tile, ivec2(sceneSize)))) {
        return false;
    }
    const ivec4 info = tiles[tile.x + tile.y * sceneSize];
    if (info.x < 0) {
        return false;
    }
    const int lod = (info.y >> 16) & 0xff, index = columnIndex((position & TILE_MASK) >> lod, lod);
    if (z > getSurface(data[info.x + CELL_WORDS + index])) {
        return false;
    } else if (lod != 0) {
        return true;
    }
    const int start = int(data[info.x + CELL_WORDS + (2 << (2 * TILE_BITS)) + index] & 0xffffffu);
    return findCave((start != 0) ? (info.x + start) : 0, z) < 0;
}

/** Darken the edges of a block's top which are next to a higher block. */
float getOcclusion(ivec2 position, vec2 fraction, int top) {
    float occlusion = 0.0;
    const ivec2 side = position + ivec2((fraction.x < 0.5) ? -1 : 1, (fraction.y < 0.5) ? -1 : 1);
    const vec2 edge = min(fraction, 1.0 - fraction);
    if (isGround(ivec2(side.x, position.y), top + 1)) {
        occlusion = 0.5 - edge.x;
    }
    if (isGround(ivec2(position.x, side.y), top + 1)) {
        occlusion += 0.5 - edge.y;
    }
    if ((occlusion == 0.0) && isGround(side, top + 1)) {
        occlusion = 0.5 - max(edge.x, edge.y);
    }
    return 1.0 - 0.6 * clamp(occlusion, 0.0, 0.7);
}

/** Find the first solid block that a ray hits, and the amount of water in front of it. The distance is FAR if there is none. */
vec3 march(vec3 o, vec3 d, float maxDistance, bool shadowRay, out Hit hit) {
    hit = Hit(FAR, -1.0, 0.0, TOP, false);
    const vec2 inverse = 1.0 / d.xy;
    const ivec2 direction = ivec2((d.x > 0.0) ? 1 : -1, (d.y > 0.0) ? 1 : -1), next = ivec2((d.x > 0.0) ? 1 : 0, (d.y > 0.0) ? 1 : 0);
    ivec2 position = ivec2(floor(o.xy));
    float t = 0.0;
    bool crossedX = false;
    vec3 colour = vec3(0.0);
    // Just to be sure that it always ends
    for (int steps = 0; (steps < 8192) && (t < maxDistance); steps++) {
        const float z = o.z + d.z * t;
        if ((d.z > 0.0) ? (z >= float(maxHeight)) : (z < float(minHeight))) {
            break;
        }
        const ivec2 tile = (position >> TILE_BITS) - sceneTile;
        if (any(lessThan(tile, ivec2(0))) || any(greaterThanEqual(tile, ivec2(sceneSize)))) {
            break;
        }
        const ivec4 info = tiles[tile.x + tile.y * sceneSize];

        // Take the largest possible step which does not skip any terrain
        int mask = TILE_MASK;
        ivec2 plane = (position & ~mask) + next * (mask + 1);
        vec2 tNext = (vec2(plane) - o.xy) * inverse;
        if ((info.x >= 0) && (min(z, o.z + d.z * min(tNext.x, tNext.y)) < float((info.y << 16) >> 16))) {
            mask = CELL_MASK;
            plane = (position & ~mask) + next * (mask + 1);
            tNext = (vec2(plane) - o.xy) * inverse;
            const ivec2 cell = (position & TILE_MASK) >> CELL_BITS;
            const int cellIndex = cell.x | (cell.y << 4), cellMax = (int(data[info.x + (cellIndex >> 1)]) << (16 - ((cellIndex & 1) << 4))) >> 16;
            if (min(z, o.z + d.z * min(tNext.x, tNext.y)) < float(cellMax)) {
                // Check the columns in this cell one by one
                const ivec2 thisCell = position >> CELL_BITS;
                // In the distance columns consist of more than one block
                const int lod = (info.y >> 16) & 0xff, columnMask = (1 << (TILE_BITS - lod)) - 1, columnCount = 1 << ((TILE_BITS - lod) * 2);
                const int surfaces = info.x + CELL_WORDS, colours = surfaces + columnCount, extras = colours + columnCount;
                ivec2 column = position >> lod;
                tNext = (vec2((column + next) << lod) - o.xy) * inverse;
                float columnZ = z;
                bool leftCell = false;
                for (int i = 0; (i < 32) && (! leftCell); i++) {
                    const int index = columnIndex(column & columnMask, lod);
                    const uint word = data[surfaces + index];
                    const float tExit = min(tNext.x, tNext.y), exitZ = o.z + d.z * tExit;
                    if (min(columnZ, exitZ) < float(getColumnMax(word))) {
                        const int top = getSurface(word), surface = top + 1;
                        float tHit = -1.0;
                        int cave = -1;
                        if ((columnZ < float(surface)) && (lod == 0)) {
                            const int start = int(data[extras + index] & 0xffffffu);
                            cave = findCave((start != 0) ? (info.x + start) : 0, int(floor(columnZ)));
                        }
                        if (cave >= 0) {
                            // Inside a cave or below an overhang
                            const int levels = int(data[cave]), caveFloor = (levels << 16) >> 16, ceiling = (levels >> 16) + 1;
                            int material = 0;
                            if ((d.z < 0.0) && (caveFloor > minHeight) && (exitZ < float(caveFloor))) {
                                tHit = max((float(caveFloor) - o.z) / d.z, t);
                                hit.face = TOP;
                                material = int(data[cave + 1] & 0xffffu);
                            } else if ((d.z > 0.0) && (exitZ >= float(ceiling))) {
                                tHit = max((float(ceiling) - o.z) / d.z, t);
                                hit.face = BOTTOM;
                                material = int(data[cave + 1] >> 16);
                            }
                            if ((tHit >= 0.0) && (! shadowRay)) {
                                colour = unpackColour((material != 0) ? uint(materials[material * 8 + 6]) : uint(info.z));
                                if (showTextures) {
                                    vec3 pixel = colour;
                                    if (applyTexture(material, hit.face, pixel, vec3(o.xy + d.xy * tHit - vec2(position), 1.0), d, tHit)) {
                                        colour = pixel;
                                    }
                                }
                                colour *= SHADES[hit.face];
                            }
                        } else if (columnZ < float(surface)) {
                            // Hit the side
                            tHit = t;
                            hit.face = crossedX ? EAST_WEST : NORTH_SOUTH;
                            if (! shadowRay) {
                                const int blockZ = min(int(floor(columnZ)), top);
                                const uint topColour = data[colours + index], extra = data[extras + index];
                                int material = -1;
                                uint blockColour;
                                if (blockZ == top) {
                                    blockColour = topColour;
                                    material = int((topColour >> 24) | ((extra >> 24) << 8));
                                } else if (lod != 0) {
                                    blockColour = extra;
                                } else {
                                    const int depth = top - 1 - blockZ, start = int(extra & 0xffffffu);
                                    const uint counts = (start != 0) ? data[info.x + start] : 0u;
                                    const int stripCount = int(counts & 0xfffu);
                                    if (depth < stripCount) {
                                        blockColour = data[info.x + start + 2 + depth];
                                        material = int((data[info.x + start + 2 + stripCount + int((counts >> 12) & 0xfffu) + (depth >> 1)] >> ((depth & 1) << 4)) & 0xffffu);
                                    } else {
                                        const int deepMaterial = (info.w >> 16) & 0xffff;
                                        const bool deep = (blockZ < 0) && (deepMaterial != 0);
                                        material = deep ? deepMaterial : (info.w & 0xffff);
                                        blockColour = deep ? uint(materials[deepMaterial * 8 + 6]) : uint(info.z);
                                    }
                                }
                                colour = unpackColour(blockColour);
                                if (showTextures && (lod == 0)) {
                                    vec3 pixel = colour;
                                    if (applyTexture(material, hit.face, pixel, vec3(o.xy + d.xy * t - vec2(position), columnZ - float(blockZ)), d, t)) {
                                        colour = pixel;
                                    }
                                }
                                colour *= SHADES[hit.face];
                            }
                        } else {
                            if ((d.z < 0.0) && (surface > minHeight) && (exitZ < float(surface))) {
                                // Hit the top
                                tHit = (float(surface) - o.z) / d.z;
                            }
                            ObjectHit objectHit;
                            if (((word >> 26) != 0u) && (tHit != t)
                                    && traceObjects(info.x + int(data[extras + index + ((lod == 0) ? 0 : columnCount)] & 0xffffffu), position, o, d, t, (tHit >= 0.0) ? tHit : tExit, crossedX, shadowRay, objectHit)) {
                                tHit = objectHit.distance;
                                colour = objectHit.colour;
                                hit.face = objectHit.face;
                            } else if (tHit >= 0.0) {
                                hit.face = TOP;
                                if (! shadowRay) {
                                    const vec2 fraction = o.xy + d.xy * tHit - vec2(position);
                                    const uint topColour = data[colours + index];
                                    colour = unpackColour(topColour);
                                    if (lod == 0) {
                                        if (showTextures) {
                                            vec3 pixel = colour;
                                            if (applyTexture(int((topColour >> 24) | ((data[extras + index] >> 24) << 8)), TOP, pixel, vec3(fraction, 1.0), d, tHit)) {
                                                colour = pixel;
                                            }
                                        }
                                        if (tHit < OCCLUSION_DISTANCE) {
                                            colour *= getOcclusion(position, fraction, top);
                                        }
                                    }
                                }
                            }
                        }
                        const int water = getWater(word);
                        if ((water > top) && (cave < 0) && (! shadowRay)) {
                            // Measure how much water the ray passes through
                            const float waterSurface = float(water) + WATER_SURFACE;
                            float tIn = t, tOut = (tHit >= 0.0) ? tHit : tExit;
                            if (d.z < 0.0) {
                                tIn = max(tIn, (waterSurface - o.z) / d.z);
                            } else {
                                tOut = min(tOut, (waterSurface - o.z) / d.z);
                            }
                            if (tOut > tIn) {
                                if (hit.waterStart < 0.0) {
                                    hit.waterStart = tIn;
                                    hit.waterFromAbove = tIn > t;
                                }
                                hit.waterLength += tOut - tIn;
                            }
                        }
                        if (tHit >= 0.0) {
                            hit.distance = tHit;
                            return colour;
                        }
                    }

                    // Move to the next column
                    crossedX = tNext.x < tNext.y;
                    if (crossedX) {
                        t = max(t, tNext.x);
                        column.x += direction.x;
                        tNext.x = (float((column.x + next.x) << lod) - o.x) * inverse.x;
                        leftCell = ((column.x << lod) >> CELL_BITS) != thisCell.x;
                    } else {
                        t = max(t, tNext.y);
                        column.y += direction.y;
                        tNext.y = (float((column.y + next.y) << lod) - o.y) * inverse.y;
                        leftCell = ((column.y << lod) >> CELL_BITS) != thisCell.y;
                    }
                    if (lod == 0) {
                        position = column;
                    } else if (leftCell) {
                        const int size = 1 << lod;
                        const ivec2 start = column << lod, end = start + size - 1;
                        const ivec2 exact = clamp(ivec2(floor(o.xy + d.xy * t)), start, end);
                        position = crossedX ? ivec2((d.x > 0.0) ? start.x : end.x, exact.y) : ivec2(exact.x, (d.y > 0.0) ? start.y : end.y);
                    }
                    columnZ = o.z + d.z * t;
                    if ((! leftCell) && ((t >= maxDistance) || (columnZ < float(minHeight)))) {
                        return colour;
                    }
                }
                continue;
            }
        }

        // Move to the next cell or tile
        const ivec2 start = position & ~mask, end = position | mask;
        crossedX = tNext.x < tNext.y;
        if (crossedX) {
            t = max(t, tNext.x);
            position = ivec2((d.x > 0.0) ? plane.x : (plane.x - 1), clamp(int(floor(o.y + d.y * t)), start.y, end.y));
        } else {
            t = max(t, tNext.y);
            position = ivec2(clamp(int(floor(o.x + d.x * t)), start.x, end.x), (d.y > 0.0) ? plane.y : (plane.y - 1));
        }
    }
    return colour;
}

/** Determine how much sunlight reaches the location that was hit by a ray. */
float getSunlight(vec3 d, Hit hit) {
    const float reach = min(SHADOW_DISTANCE, viewDistance), strength = min((reach - hit.distance) / (reach * 0.3), 1.0);
    if (strength <= 0.0) {
        return 1.0;
    }
    vec3 location = camera + d * hit.distance;
    bool shadow = false;
    // The sides which are turned away from the sun are always in shadow
    if (hit.face == EAST_WEST) {
        shadow = d.x < 0.0;
        location.x -= SHADOW_OFFSET;
    } else if (hit.face == NORTH_SOUTH) {
        shadow = d.y < 0.0;
        location.y -= SHADOW_OFFSET;
    } else if (hit.face == BOTTOM) {
        shadow = true;
    } else if (hit.face == TOP) {
        location.z += SHADOW_OFFSET;
    }
    if (! shadow) {
        Hit shadowHit;
        march(location, SUN, SHADOW_LENGTH, true, shadowHit);
        shadow = shadowHit.distance != FAR;
    }
    return shadow ? (1.0 - (1.0 - SHADOW) * strength) : 1.0;
}

float getFog(float distance) {
    return smoothstep(0.6, 1.0, distance / viewDistance);
}

bool isOriginalHighlighted(ivec2 position) {
    position -= highlightArea.xy;
    return all(greaterThanEqual(position, ivec2(0))) && all(lessThan(position, highlightArea.zw))
            && (((highlighted[position.y * ((highlightArea.z + 31) >> 5) + (position.x >> 5)] >> (position.x & 31)) & 1u) != 0u);
}

bool isHighlighted(ivec2 position) {
    for (int i = 0; i < highlightCopies; i++) {
        const ivec4 turn = highlightTurns[i];
        if (isOriginalHighlighted(ivec2(turn.x * position.x + turn.y * position.y, turn.z * position.x + turn.w * position.y) + highlightOffsets[i])) {
            return true;
        }
    }
    return false;
}

/** Whether a location is this close to the edge of the highlighted area. */
bool isHighlightEdge(ivec2 position, int size) {
    return ! (isHighlighted(position - ivec2(size, 0)) && isHighlighted(position + ivec2(size, 0))
            && isHighlighted(position - ivec2(0, size)) && isHighlighted(position + ivec2(0, size)));
}

/** Show whether the location that was hit is part of the highlighted area, with a white and black line around it. */
vec3 applyHighlight(vec3 colour, vec3 d, float distance) {
    // Slightly inside the block, so that the sides belong to the right column
    const ivec2 position = ivec2(floor(camera.xy + d.xy * (distance + 0.002 + distance * 1e-5)));
    if (! isHighlighted(position)) {
        return colour;
    }
    // The line should be visible at any distance
    const int size = max(1, int(ceil(distance / focalLength * 2.0)));
    if (isHighlightEdge(position, size)) {
        return mix(colour, vec3(1.0), 0.85);
    } else if (isHighlightEdge(position, size * 2)) {
        return mix(colour, vec3(0.0), 0.5);
    }
    return mix(colour, highlightColour.rgb, highlightColour.a);
}

/**
 * How wide something looks that is one block wide, compared to looking straight at it. The normal is the direction in
 * which it is measured, perpendicular to the line.
 */
float getVisibleSize(vec2 normal, vec3 d, int face) {
    float size;
    if ((face == EAST_WEST) || (face == NORTH_SOUTH)) {
        const float across = abs((face == EAST_WEST) ? normal.y : normal.x);
        if (across < 0.01) {
            // The line lies exactly against the side of the block. Don't paint the whole side
            return FAR;
        }
        size = abs((face == EAST_WEST) ? d.x : d.y) / max(length(d.xy), 1e-6) / across;
    } else {
        const float along = normal.y * d.x - normal.x * d.y;
        size = abs(d.z) / sqrt(max(1.0 - along * along, 1e-6));
    }
    return max(size, 0.1);
}

/** Show whether there is a mirror where something was hit. Must do the same as PerspectiveRenderer.applyLines(). */
vec3 applyLines(vec3 colour, vec3 d, float hitDistance, int face) {
    if (face == PLANT_FACE) {
        return colour;
    }
    const vec2 position = camera.xy + d.xy * hitDistance - symmetryCentre;
    const float pixel = hitDistance / focalLength, diagonal = sqrt(0.5);
    float size = FAR;
    if (symmetryLines.y != 0) {
        size = max(abs(position.x), 1e-6) * getVisibleSize(vec2(1.0, 0.0), d, face);
    }
    if (symmetryLines.z != 0) {
        size = min(size, max(abs(position.y), 1e-6) * getVisibleSize(vec2(0.0, 1.0), d, face));
    }
    if (symmetryLines.w != 0) {
        size = min(size, abs(position.x - position.y) * diagonal * getVisibleSize(vec2(diagonal, -diagonal), d, face));
        size = min(size, abs(position.x + position.y) * diagonal * getVisibleSize(vec2(diagonal, diagonal), d, face));
    }
    const float centreDistance = length(position), radius = max(pixel * 8.0, 1.5);
    if (centreDistance < radius * 2.0) {
        size = min(size, abs(centreDistance - radius) * getVisibleSize(position / max(centreDistance, 1e-6), d, face));
    }
    if (size < pixel * 1.25) {
        return mix(colour, symmetryColour, 0.9);
    } else if (size < pixel * 2.5) {
        return mix(colour, vec3(0.0), 0.5);
    }
    return colour;
}

vec3 trace(vec2 offset) {
    vec3 d = normalize(forward + offset.x * right + offset.y * up);
    // Avoid dividing by zero
    d = mix(d, vec3(1e-7), lessThan(abs(d), vec3(1e-7)));
    Hit hit;
    vec3 colour = march(camera, d, viewDistance, false, hit);
    if (showShadows && (hit.distance != FAR)) {
        colour *= getSunlight(d, hit);
    }
    const vec3 sky = mix(horizonColour, skyColour, clamp(d.z * 2.0, 0.0, 1.0));
    colour = (hit.distance == FAR) ? sky : mix(colour, sky, getFog(hit.distance));
    if (hit.waterStart >= 0.0) {
        vec3 water = mix(colour, waterColour, 1.0 - 0.6 * exp(-hit.waterLength * 0.15));
        if (hit.waterFromAbove) {
            // The lower the angle, the more the water reflects the sky
            const float fresnel = 1.0 + d.z;
            water = mix(water, mix(horizonColour, skyColour, clamp(-d.z * 2.0, 0.0, 1.0)), 0.05 + 0.6 * fresnel * fresnel * fresnel * fresnel);
        }
        colour = mix(water, sky, getFog(hit.waterStart));
        if (hit.waterStart < hit.distance) {
            hit.distance = hit.waterStart;
            hit.face = TOP;
        }
    }
    if ((symmetryLines.x != 0) && (hit.distance != FAR)) {
        colour = applyLines(colour, d, hit.distance, hit.face);
    }
    if ((highlightArea.z > 0) && (hit.distance != FAR)) {
        colour = applyHighlight(colour, d, hit.distance);
    }
    return colour;
}

void main() {
    pixelSize = 1.0 / focalLength / float(samples);
    // The first row is the top of the image
    const vec2 corner = gl_FragCoord.xy - 0.5;
    vec3 total = vec3(0.0);
    for (int sampleY = 0; sampleY < samples; sampleY++) {
        for (int sampleX = 0; sampleX < samples; sampleX++) {
            const vec2 location = corner + (vec2(sampleX, sampleY) + 0.5) / float(samples);
            total += trace(vec2(location.x - imageSize.x / 2.0, imageSize.y / 2.0 - location.y) / focalLength);
        }
    }
    result = vec4(total / float(samples * samples), 1.0);
}
