package org.pepsoft.worldpainter.sync;

import org.pepsoft.minecraft.Material;
import org.pepsoft.util.AttributeKey;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.CoordinateTransform;
import org.pepsoft.worldpainter.Terrain;
import org.pepsoft.worldpainter.layers.NotPresent;
import org.pepsoft.worldpainter.sync.Cellar.ChunkCellar;

import java.awt.*;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.ref.SoftReference;
import java.util.List;
import java.util.*;
import java.util.stream.IntStream;

import static org.pepsoft.worldpainter.Constants.*;
import static org.pepsoft.worldpainter.sync.ExistingMap.*;

/**
 * The buildings, trees, etc. from the server that the user has moved, copied or deleted, but which have not been merged
 * yet. Immutable.
 *
 * <p>It is stored in the dimension, so that it can be undone like everything else. That is done as classes from the JDK
 * only, so that the world can still be opened by versions of WorldPainter without this class.
 */
public final class Builds {
    Builds(List<Build> list) {
        this.list = Collections.unmodifiableList(list);
        data = new ArrayList<>();
        list.forEach(build -> data.add(build.map));
    }

    private Builds(ArrayList<HashMap<String, Object>> data) {
        final List<Build> list = new ArrayList<>();
        final Builds recent = Builds.recent;
        for (HashMap<String, Object> map: data) {
            if (Integer.valueOf(VERSION).equals(map.get("version")) || Integer.valueOf(VERSION_TURNED).equals(map.get("version"))) {
                // If something was undone, most of it is still the same
                final Build previous = (recent != null) ? recent.list.stream().filter(build -> build.map == map).findFirst().orElse(null) : null;
                list.add((previous != null) ? previous : new Build(map));
            }
        }
        this.list = Collections.unmodifiableList(list);
        this.data = data;
    }

    /**
     * Get what has been done with the things on the server from which a dimension was pulled.
     */
    public static Builds get(Dimension dimension) {
        final ArrayList<HashMap<String, Object>> data = dimension.getAttribute(ATTRIBUTE_BUILDS);
        if ((data == null) || data.isEmpty() || (! dimension.getAnchor().equals(Dimension.Anchor.NORMAL_DETAIL)) || (ExistingMap.get(dimension.getWorld()) == null)) {
            return NONE;
        }
        final Builds recent = Builds.recent;
        if ((recent != null) && (recent.data == data)) {
            return recent;
        }
        return Builds.recent = new Builds(data);
    }

    /**
     * Store this in a dimension. Has to be invoked on the event dispatch thread.
     */
    public void store(Dimension dimension) {
        recent = this;
        dimension.setAttribute(ATTRIBUTE_BUILDS, data, true);
    }

    public boolean isEmpty() {
        return list.isEmpty();
    }

    // Editing

    public Builds delete(BuildSelection selection) {
        return edit(selection, true, null);
    }

    /**
     * @param placement Where it should be, compared to where it is now.
     * @return The new version, or {@code null} if the selection is no longer there.
     */
    public Builds move(BuildSelection selection, Placement placement) {
        return edit(selection, true, placement);
    }

    /**
     * @param placement Where it should be, compared to where it is now.
     * @return The new version, or {@code null} if the selection is no longer there.
     */
    public Builds copy(BuildSelection selection, Placement placement) {
        return edit(selection, false, placement);
    }

    private Builds edit(BuildSelection selection, boolean remove, Placement target) {
        final List<Build> newList = new ArrayList<>(list);
        for (BuildSelection.Part part: selection.parts) {
            Build build = null;
            for (Build candidate: newList) {
                if ((part.placement == null) ? candidate.blocks.equals(part.blocks) : ((candidate.blocks == part.source) && candidate.placements.contains(part.placement))) {
                    build = candidate;
                    break;
                }
            }
            if ((part.placement != null) && (build == null)) {
                return null;
            }
            Blocks blocks = part.blocks;
            boolean removed = (build != null) && build.removed;
            final List<Placement> placements = (build != null) ? new ArrayList<>(build.placements) : new ArrayList<>();
            if (build != null) {
                newList.remove(build);
                if (part.rest != null) {
                    // Only part of it is selected. The rest stays as it is
                    newList.add(new Build(part.rest, build.removed, build.placements));
                } else {
                    blocks = build.blocks;
                }
            }
            if (part.placement == null) {
                removed |= remove;
            } else if (remove) {
                placements.remove(part.placement);
            }
            if (target != null) {
                placements.add((part.placement != null) ? part.placement.add(target) : target);
            }
            if (removed && placements.remove(Placement.ORIGINAL)) {
                // It has been put back
                removed = false;
            }
            if (removed || (! placements.isEmpty())) {
                newList.add(new Build(blocks, removed, placements));
            }
        }
        return new Builds(newList);
    }

    /**
     * Get a version without some of the builds, which are then shown the way they are on the server.
     */
    Builds without(Collection<Build> builds) {
        final List<Build> newList = new ArrayList<>(list);
        newList.removeAll(builds);
        return new Builds(newList);
    }

    /**
     * Check whether a selection can be put somewhere.
     *
     * @param newBuilds What there would be then.
     * @return What the problem is, or {@code null} if there is none.
     */
    public static String check(Dimension dimension, Builds newBuilds, BuildSelection selection, Placement target) {
        for (BuildSelection.Part part: selection.parts) {
            final Placement placement = (part.placement != null) ? part.placement.add(target) : target;
            for (Point coords: part.blocks.getTargetChunks(placement)) {
                final Tile tile = dimension.getTile(coords.x >> 3, coords.y >> 3);
                if ((tile == null) || tile.getBitLayerValue(NotPresent.INSTANCE, (coords.x & 7) << 4, (coords.y & 7) << 4)) {
                    return "That is outside the map.";
                }
            }
            final int shift = part.blocks.getShift(dimension, newBuilds, placement);
            if (part.blocks.highest + shift >= dimension.getMaxHeight() - dimension.getMinHeight()) {
                return "That is too high: it would stick out of the top of the world.";
            } else if (part.blocks.lowest + shift < 0) {
                return "That is too low: it would stick out of the bottom of the world.";
            }
        }
        return null;
    }

    // Showing

    /**
     * Get the tiles on which something looks different in another version of this.
     */
    public Set<Point> getChangedTiles(Builds other) {
        final Set<Point> tiles = new HashSet<>();
        for (int i = 0; i < 2; i++) {
            final Set<Build> builds = Collections.newSetFromMap(new IdentityHashMap<>());
            builds.addAll(((i == 0) ? this : other).list);
            ((i == 0) ? other : this).list.forEach(builds::remove);
            for (Build build: builds) {
                // The sides of a hole belong to what is next to it
                final int margin = (build.blocks.cellar != null) ? 1 : 0;
                build.getChunks().forEach(coords -> {
                    for (int tileX = (coords.x - margin) >> 3; tileX <= (coords.x + margin) >> 3; tileX++) {
                        for (int tileY = (coords.y - margin) >> 3; tileY <= (coords.y + margin) >> 3; tileY++) {
                            tiles.add(new Point(tileX, tileY));
                        }
                    }
                });
            }
        }
        return tiles;
    }

    /**
     * Get how much higher the ground is in a column because a hole has been filled in which something stood that has been
     * moved or deleted.
     */
    int getRise(int x, int z) {
        int result = 0;
        for (Build build: list) {
            if (build.removed && (build.blocks.cellar != null)) {
                result = Math.max(result, build.blocks.cellar.getRise(x, z));
            }
        }
        return result;
    }

    /**
     * Get a tile the way it will be: with the holes in which something stood filled, and with holes where that has been
     * put.
     *
     * @param tile The tile, or {@code null}.
     * @return The tile itself if nothing about it is different.
     */
    public Tile getShownTile(Dimension dimension, Tile tile) {
        if (tile == null) {
            return null;
        }
        Tile result = tile;
        // First everything that is filled, because something may have been put there again
        for (int pass = 0; pass < 2; pass++) {
            for (Build build: list) {
                final Cellar cellar = build.blocks.cellar;
                if (cellar == null) {
                    continue;
                }
                for (Placement placement: (pass > 0) ? build.placements : (build.removed ? Collections.singletonList(Placement.ORIGINAL) : Collections.<Placement>emptyList())) {
                    if (! build.blocks.isOn(placement, tile.getX(), tile.getY())) {
                        continue;
                    } else if (result == tile) {
                        result = tile.transform(CoordinateTransform.NOOP);
                    }
                    final int shift = (pass > 0) ? (build.blocks.getShift(dimension, this, placement) + dimension.getMinHeight()) : 0;
                    for (ChunkCellar chunk: cellar.getChunks()) {
                        for (int i = 0; i < chunk.columns.length; i++) {
                            final int sourceX = (chunk.x << 4) | (chunk.columns[i] & 0xf), sourceZ = (chunk.z << 4) | (chunk.columns[i] >> 4);
                            final int worldX = placement.getX(sourceX, sourceZ), worldZ = placement.getZ(sourceX, sourceZ);
                            if ((worldX >> TILE_SIZE_BITS != tile.getX()) || (worldZ >> TILE_SIZE_BITS != tile.getY())) {
                                continue;
                            }
                            final int x = worldX & TILE_SIZE_MASK, z = worldZ & TILE_SIZE_MASK, height = result.getIntHeight(x, z);
                            if (pass == 0) {
                                result.setHeight(x, z, height + chunk.surfaces[i] - chunk.grounds[i]);
                                if (dimension.isTilePresent(chunk.rimX[i] >> TILE_SIZE_BITS, chunk.rimZ[i] >> TILE_SIZE_BITS)) {
                                    result.setTerrain(x, z, dimension.getTerrainAt(chunk.rimX[i], chunk.rimZ[i]));
                                }
                            } else if ((cellar.getFloor(chunk, i) + shift < height) && (chunk.surfaces[i] + shift >= height)) {
                                // If the ground is higher here, that stays on top of it
                                result.setHeight(x, z, cellar.getFloor(chunk, i) + shift);
                                result.setTerrain(x, z, (height - cellar.getFloor(chunk, i) - shift > SOIL_DEPTH) ? Terrain.STONE : Terrain.DIRT);
                            }
                        }
                    }
                }
            }
        }
        return result;
    }

    /**
     * Whether something has been put on a tile.
     */
    boolean isPlacedOn(int tileX, int tileY) {
        for (Build build: list) {
            for (Placement placement: build.placements) {
                if (build.blocks.isOn(placement, tileX, tileY)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Get what has been taken away from a chunk.
     */
    Removed getRemoved(int chunkX, int chunkZ) {
        final long key = ObjectGroups.getKey(chunkX, chunkZ);
        List<Build> builds = null;
        for (Build build: list) {
            if (build.removed && build.blocks.hasChunk(key)) {
                if (builds == null) {
                    builds = new ArrayList<>();
                }
                builds.add(build);
            }
        }
        if (builds == null) {
            return null;
        }
        final List<Build> found = builds;
        return (position, name) -> {
            for (Build build: found) {
                final ChunkBlocks chunk = build.blocks.getChunk(key);
                final int index = Arrays.binarySearch(chunk.positions, position);
                // If there is something else now it was put there later, so that is still there
                if ((index >= 0) && isSameBlock(build.blocks.palette.get(chunk.materials[index]), name)) {
                    return true;
                }
            }
            return false;
        };
    }

    @FunctionalInterface
    interface Removed {
        boolean contains(int position, String name);
    }

    /**
     * Visit everything that has been put on a tile.
     */
    void visit(Dimension dimension, int tileX, int tileY, boolean showPlants, boolean showBuildings, ObjectVisitor visitor) {
        for (Build build: list) {
            for (Placement placement: build.placements) {
                if (! build.blocks.isOn(placement, tileX, tileY)) {
                    continue;
                }
                final int offset = build.blocks.getShift(dimension, this, placement) + dimension.getMinHeight();
                for (Point coords: build.blocks.chunkCoords) {
                    final int baseX = placement.getLowestX(coords), baseZ = placement.getLowestZ(coords);
                    if ((baseX + 15 < tileX << TILE_SIZE_BITS) || (baseX >= (tileX + 1) << TILE_SIZE_BITS) || (baseZ + 15 < tileY << TILE_SIZE_BITS) || (baseZ >= (tileY + 1) << TILE_SIZE_BITS)) {
                        continue;
                    }
                    final ChunkBlocks chunk = build.blocks.getChunk(ObjectGroups.getKey(coords.x, coords.y));
                    for (int i = 0; i < chunk.positions.length; i++) {
                        final int sourceX = (coords.x << 4) | (chunk.positions[i] & 0xf), sourceZ = (coords.y << 4) | ((chunk.positions[i] >> 4) & 0xf);
                        final int x = placement.getX(sourceX, sourceZ), z = placement.getZ(sourceX, sourceZ);
                        if (((x >> TILE_SIZE_BITS) == tileX) && ((z >> TILE_SIZE_BITS) == tileY) && ((build.blocks.building && isSolid(chunk.kinds[i])) ? showBuildings : showPlants)) {
                            visitor.visit(x, z, (chunk.positions[i] >> 8) + offset, build.blocks.getMaterial(chunk.materials[i], placement.turns));
                        }
                    }
                }
            }
        }
    }

    static boolean isSolid(byte kind) {
        return (kind == BlockKind.LOG.ordinal()) || (kind == BlockKind.BUILDING.ordinal());
    }

    /**
     * Whether something is still the same block, even if it looks different because of something that happens by itself, or
     * because someone has used it.
     */
    static boolean isSameBlock(String name1, String name2) {
        return name1.equals(name2) || getBaseName(name1).equals(getBaseName(name2));
    }

    private static String getBaseName(String name) {
        final int p = name.indexOf('[');
        String result = (p != -1) ? name.substring(0, p) : name;
        if (result.contains("copper") || result.contains("cut_copper") || result.contains("lightning_rod")) {
            result = result.replace("waxed_", "").replace("exposed_", "").replace("weathered_", "").replace("oxidized_", "").replace(":copper_block", ":copper");
        } else if (result.endsWith("cauldron")) {
            // Rain and snow
            return "minecraft:cauldron";
        }
        return result.replace(":attached_", ":");
    }

    final List<Build> list;
    private final ArrayList<HashMap<String, Object>> data;

    public static final Builds NONE = new Builds(Collections.<Build>emptyList());
    /** How many blocks can be moved at the same time. */
    static final int MAX_BLOCKS = 1_000_000;
    /** How many blocks of soil there usually are on top of the stone. */
    private static final int SOIL_DEPTH = 4;
    /** Versions of WorldPainter that can't turn builds ignore the second one, instead of showing it in the wrong place. */
    private static final int VERSION = 1, VERSION_TURNED = 2;
    private static final AttributeKey<ArrayList<HashMap<String, Object>>> ATTRIBUTE_BUILDS = new AttributeKey<>("org.pepsoft.worldpainter.sync.builds");
    /** The one that was used the most recently, because it would take time to read it again. */
    private static volatile Builds recent;

    /**
     * Something on the server that has been moved, copied or deleted. Immutable.
     */
    static final class Build {
        Build(Blocks blocks, boolean removed, List<Placement> placements) {
            this.blocks = blocks;
            this.removed = removed;
            this.placements = Collections.unmodifiableList(new ArrayList<>(placements));
            map = new HashMap<>();
            map.put("version", placements.stream().anyMatch(placement -> placement.turns != 0) ? VERSION_TURNED : VERSION);
            map.put("blocks", blocks.data);
            map.put("removed", removed);
            final ArrayList<int[]> list = new ArrayList<>();
            placements.forEach(placement -> list.add((placement.turns != 0) ? new int[] {placement.dx, placement.dy, placement.dz, placement.turns} : new int[] {placement.dx, placement.dy, placement.dz}));
            map.put("placements", list);
        }

        @SuppressWarnings("unchecked") // Guaranteed by the code
        private Build(HashMap<String, Object> map) {
            blocks = new Blocks((HashMap<String, Object>) map.get("blocks"));
            removed = (Boolean) map.get("removed");
            final List<Placement> list = new ArrayList<>();
            ((List<int[]>) map.get("placements")).forEach(array -> list.add(new Placement(array[0], array[1], array[2], (array.length > 3) ? array[3] : 0)));
            placements = Collections.unmodifiableList(list);
            this.map = map;
        }

        /**
         * Get the chunks that change, and the ones from which something is copied.
         */
        Set<Point> getChunks() {
            final Set<Point> chunks = getChangedChunks();
            chunks.addAll(blocks.chunkCoords);
            return chunks;
        }

        Set<Point> getChangedChunks() {
            final Set<Point> chunks = new HashSet<>(removed ? blocks.chunkCoords : Collections.emptySet());
            placements.forEach(placement -> chunks.addAll(blocks.getTargetChunks(placement)));
            return chunks;
        }

        final Blocks blocks;
        /** Whether it is no longer in its original location. */
        final boolean removed;
        final List<Placement> placements;
        private final HashMap<String, Object> map;
    }

    /**
     * Where something has been put, compared to where it was on the server. It stays at the same height above the ground,
     * apart from {@code dy}. If it is turned, that is done around the column at 0,0 first.
     */
    public static final class Placement {
        Placement(int dx, int dy, int dz, int turns) {
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
            this.turns = turns & 3;
        }

        /**
         * @param from  The column by which it is held, and around which it turns.
         * @param to    Where that column should go.
         * @param dy    How much higher than the ground it should be, compared to where it was.
         * @param turns The number of quarter turns, clockwise as seen from above.
         */
        public static Placement of(Point from, Point to, int dy, int turns) {
            return new Placement(to.x - Turning.getX(from.x, from.y, turns), dy, to.y - Turning.getZ(from.x, from.y, turns), turns);
        }

        /** Whether it stays where it is. */
        public boolean isOriginal() {
            return equals(ORIGINAL);
        }

        /**
         * Get where something ends up that is moved like this first, and then like something else.
         */
        Placement add(Placement placement) {
            return new Placement(placement.getX(dx, dz), dy + placement.dy, placement.getZ(dx, dz), turns + placement.turns);
        }

        int getX(int x, int z) {
            return Turning.getX(x, z, turns) + dx;
        }

        int getZ(int x, int z) {
            return Turning.getZ(x, z, turns) + dz;
        }

        /** Get from where what is in some location comes. */
        int getSourceX(int x, int z) {
            return Turning.getX(x - dx, z - dz, -turns);
        }

        int getSourceZ(int x, int z) {
            return Turning.getZ(x - dx, z - dz, -turns);
        }

        Rectangle getSourceArea(Rectangle area) {
            final int x1 = getSourceX(area.x, area.y), z1 = getSourceZ(area.x, area.y);
            final int x2 = getSourceX(area.x + area.width - 1, area.y + area.height - 1), z2 = getSourceZ(area.x + area.width - 1, area.y + area.height - 1);
            return new Rectangle(Math.min(x1, x2), Math.min(z1, z2), Math.abs(x2 - x1) + 1, Math.abs(z2 - z1) + 1);
        }

        /** Get the lowest x coordinate of where a chunk ends up. */
        int getLowestX(Point chunk) {
            final int x = chunk.x << 4, z = chunk.y << 4;
            return Math.min(getX(x, z), getX(x + 15, z + 15));
        }

        int getLowestZ(Point chunk) {
            final int x = chunk.x << 4, z = chunk.y << 4;
            return Math.min(getZ(x, z), getZ(x + 15, z + 15));
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof Placement) && (((Placement) o).dx == dx) && (((Placement) o).dy == dy) && (((Placement) o).dz == dz) && (((Placement) o).turns == turns);
        }

        @Override
        public int hashCode() {
            return ((dx * 31 + dy) * 31 + dz) * 31 + turns;
        }

        final int dx, dy, dz;
        /** The number of quarter turns, from 0 to 3. */
        final int turns;

        static final Placement ORIGINAL = new Placement(0, 0, 0, 0);
    }

    /**
     * The blocks of which something consists, where they are on the server. Immutable.
     */
    static final class Blocks {
        /**
         * @param chunks    May not be empty.
         * @param contacts  The alternating x and z coordinates of (a sample of) the columns in which it touches the ground.
         * @param heights   How high the ground is on the server in those columns; see {@link #getBase(Dimension, Builds, int, int)}.
         * @param floating  Whether it doesn't touch the ground anywhere.
         * @param cellar    The hole in the ground in which part of it stands, or {@code null} if there is none.
         */
        Blocks(Collection<ChunkBlocks> chunks, List<String> palette, int[] contacts, int[] heights, boolean floating, Cellar cellar) {
            this.palette = palette;
            this.contacts = contacts;
            this.heights = heights;
            this.floating = floating;
            this.cellar = cellar;
            final List<ChunkBlocks> sortedChunks = new ArrayList<>(chunks);
            sortedChunks.sort(Comparator.<ChunkBlocks>comparingInt(chunk -> chunk.z).thenComparingInt(chunk -> chunk.x));
            final Map<Long, ChunkBlocks> map = new HashMap<>();
            final int[] coords = new int[sortedChunks.size() * 2];
            int count = 0, lowest = Integer.MAX_VALUE, highest = Integer.MIN_VALUE;
            boolean building = false;
            for (int i = 0; i < coords.length; i += 2) {
                final ChunkBlocks chunk = sortedChunks.get(i / 2);
                coords[i] = chunk.x;
                coords[i + 1] = chunk.z;
                map.put(ObjectGroups.getKey(chunk.x, chunk.z), chunk);
                count += chunk.positions.length;
                if (chunk.positions.length > 0) {
                    lowest = Math.min(lowest, chunk.positions[0] >> 8);
                    highest = Math.max(highest, chunk.positions[chunk.positions.length - 1] >> 8);
                }
                for (byte kind: chunk.kinds) {
                    building |= kind == BlockKind.BUILDING.ordinal();
                }
            }
            this.count = count;
            this.lowest = lowest;
            this.highest = highest;
            this.building = building;
            chunkCoords = createChunkCoords(coords);
            bytes = compress(out -> {
                // Per property, because that compresses better
                for (int property = 0; property < 3; property++) {
                    for (ChunkBlocks chunk: sortedChunks) {
                        if (property == 0) {
                            writeNumber(out, chunk.positions.length);
                        } else if (property == 2) {
                            out.write(chunk.kinds);
                            continue;
                        }
                        int previous = 0;
                        for (int i = 0; i < chunk.positions.length; i++) {
                            if (property == 0) {
                                writeNumber(out, chunk.positions[i] - previous);
                                previous = chunk.positions[i];
                            } else {
                                writeNumber(out, chunk.materials[i]);
                            }
                        }
                    }
                }
            });
            data = new HashMap<>();
            data.put("bytes", bytes);
            data.put("chunks", coords);
            data.put("palette", new ArrayList<>(palette));
            data.put("contacts", contacts);
            data.put("heights", heights);
            data.put("info", new int[] {count, lowest, highest, building ? 1 : 0, floating ? 1 : 0});
            if (cellar != null) {
                // Older versions ignore this, and leave the hole as it is
                data.put("cellar", cellar.bytes);
            }
            this.chunks = new SoftReference<>(map);
        }

        @SuppressWarnings("unchecked") // Guaranteed by the code
        private Blocks(HashMap<String, Object> data) {
            this.data = data;
            bytes = (byte[]) data.get("bytes");
            chunkCoords = createChunkCoords((int[]) data.get("chunks"));
            palette = (List<String>) data.get("palette");
            contacts = (int[]) data.get("contacts");
            heights = (int[]) data.get("heights");
            final int[] info = (int[]) data.get("info");
            count = info[0];
            lowest = info[1];
            highest = info[2];
            building = info[3] != 0;
            floating = info[4] != 0;
            cellar = data.containsKey("cellar") ? new Cellar((byte[]) data.get("cellar")) : null;
            chunks = new SoftReference<>(null);
        }

        private static Set<Point> createChunkCoords(int[] array) {
            final Set<Point> result = new LinkedHashSet<>();
            for (int i = 0; i < array.length; i += 2) {
                result.add(new Point(array[i], array[i + 1]));
            }
            return Collections.unmodifiableSet(result);
        }

        private synchronized Map<Long, ChunkBlocks> getChunks() {
            Map<Long, ChunkBlocks> result = chunks.get();
            if (result == null) {
                result = new HashMap<>();
                try (DataInputStream in = decompress(bytes)) {
                    final List<ChunkBlocks> list = new ArrayList<>();
                    for (Point coords: chunkCoords) {
                        final int[] positions = new int[readNumber(in)];
                        int previous = 0;
                        for (int i = 0; i < positions.length; i++) {
                            positions[i] = previous += readNumber(in);
                        }
                        final ChunkBlocks chunk = new ChunkBlocks(coords.x, coords.y, positions, new int[positions.length], new byte[positions.length]);
                        list.add(chunk);
                        result.put(ObjectGroups.getKey(coords.x, coords.y), chunk);
                    }
                    for (ChunkBlocks chunk: list) {
                        for (int i = 0; i < chunk.materials.length; i++) {
                            chunk.materials[i] = readNumber(in);
                        }
                    }
                    for (ChunkBlocks chunk: list) {
                        in.readFully(chunk.kinds);
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                chunks = new SoftReference<>(result);
            }
            return result;
        }

        ChunkBlocks getChunk(long key) {
            return getChunks().get(key);
        }

        boolean hasChunk(long key) {
            return chunkCoords.contains(new Point((int) (key >> 32), (int) key));
        }

        /**
         * @param turns How many quarter turns it has been turned.
         */
        synchronized Material getMaterial(int number, int turns) {
            if (turns == 0) {
                return getMaterial(number);
            }
            if (turnedMaterials[turns] == null) {
                turnedMaterials[turns] = new Material[palette.size()];
            }
            if (turnedMaterials[turns][number] == null) {
                turnedMaterials[turns][number] = Turning.turn(getMaterial(number), turns);
            }
            return turnedMaterials[turns][number];
        }

        synchronized Material getMaterial(int number) {
            if (materials == null) {
                materials = new Material[palette.size()];
            }
            if (materials[number] == null) {
                materials[number] = toMaterial(palette.get(number));
            }
            return materials[number];
        }

        /**
         * Get only what is above the ground, and the floor on top of the cellar. The rest of the cellar stays where it is,
         * and is closed at the top.
         *
         * @return {@code null} if nothing is left.
         */
        Blocks withoutCellar() {
            if ((cellar == null) || (! cellar.complete)) {
                return this;
            }
            final List<ChunkBlocks> newChunks = new ArrayList<>();
            final List<ChunkCellar> newCellars = new ArrayList<>();
            for (Point coords: chunkCoords) {
                final long key = ObjectGroups.getKey(coords.x, coords.y);
                final ChunkCellar hole = cellar.getChunk(key);
                ChunkBlocks chunk = getChunk(key);
                if (hole != null) {
                    final BitSet kept = new BitSet();
                    for (int i = 0; i < chunk.positions.length; i++) {
                        final int index = hole.find(chunk.positions[i] & 0xff);
                        kept.set(i, (index < 0) || (chunk.positions[i] >> 8 >= hole.surfaces[index]));
                    }
                    if (kept.isEmpty()) {
                        continue;
                    }
                    chunk = chunk.getPart(kept);
                    newCellars.add(new ChunkCellar(hole.x, hole.z, hole.columns, hole.grounds, hole.surfaces, hole.rimX, hole.rimZ,
                            Arrays.stream(hole.open).filter(position -> position >> 8 == hole.surfaces[hole.find(position & 0xff)]).toArray()));
                }
                newChunks.add(chunk);
            }
            newCellars.removeIf(hole -> newChunks.stream().noneMatch(chunk -> (chunk.x == hole.x) && (chunk.z == hole.z)));
            return newChunks.isEmpty() ? null : new Blocks(newChunks, palette, contacts, heights, floating, newCellars.isEmpty() ? null : new Cellar(newCellars, false));
        }

        /**
         * Get the chunks in which the blocks end up. It might be a few more.
         */
        Set<Point> getTargetChunks(Placement placement) {
            final Set<Point> result = new HashSet<>();
            for (Point coords: chunkCoords) {
                final int baseX = placement.getLowestX(coords), baseZ = placement.getLowestZ(coords);
                final ChunkBlocks chunk = ((baseX | baseZ) & 0xf) != 0 ? getChunk(ObjectGroups.getKey(coords.x, coords.y)) : null;
                if (chunk == null) {
                    result.add(new Point(baseX >> 4, baseZ >> 4));
                    continue;
                }
                int found = 0;
                final ChunkCellar hole = (cellar != null) ? cellar.getChunk(ObjectGroups.getKey(coords.x, coords.y)) : null;
                for (int position: (hole != null) ? IntStream.concat(Arrays.stream(chunk.positions), Arrays.stream(hole.columns)).toArray() : chunk.positions) {
                    final int x = (coords.x << 4) | (position & 0xf), z = (coords.y << 4) | ((position >> 4) & 0xf);
                    final int part = ((placement.getX(x, z) >> 4) - (baseX >> 4)) | (((placement.getZ(x, z) >> 4) - (baseZ >> 4)) << 1);
                    if ((found & (1 << part)) == 0) {
                        found |= 1 << part;
                        result.add(new Point((baseX >> 4) + (part & 1), (baseZ >> 4) + (part >> 1)));
                        if (found == 0xf) {
                            break;
                        }
                    }
                }
            }
            return result;
        }

        /**
         * Whether there may be something on a tile.
         */
        boolean isOn(Placement placement, int tileX, int tileY) {
            for (Point coords: chunkCoords) {
                final int x = placement.getLowestX(coords), z = placement.getLowestZ(coords);
                if ((x >> TILE_SIZE_BITS <= tileX) && ((x + 15) >> TILE_SIZE_BITS >= tileX) && (z >> TILE_SIZE_BITS <= tileY) && ((z + 15) >> TILE_SIZE_BITS >= tileY)) {
                    return true;
                }
            }
            return false;
        }

        /**
         * Determine how much higher the blocks are in a location.
         *
         * @param builds Everything that has been moved, because the ground is higher where something with a cellar was.
         */
        int getShift(Dimension dimension, Builds builds, Placement placement) {
            return getShift(placement, (x, z) -> dimension.isTilePresent(x >> TILE_SIZE_BITS, z >> TILE_SIZE_BITS) ? getBase(dimension, builds, x, z) : Integer.MIN_VALUE);
        }

        /**
         * @param base Provides how high the ground is, or {@link Integer#MIN_VALUE} if that is not known.
         */
        int getShift(Placement placement, ObjectGroups.ShiftProvider base) {
            final int[] shifts = new int[heights.length];
            int count = 0;
            for (int i = 0; i < heights.length; i++) {
                final int height = base.getShift(placement.getX(contacts[i * 2], contacts[i * 2 + 1]), placement.getZ(contacts[i * 2], contacts[i * 2 + 1]));
                if (height != Integer.MIN_VALUE) {
                    shifts[count++] = height - heights[i];
                }
            }
            Arrays.sort(shifts, 0, count);
            return ((count > 0) ? shifts[count / 2] : 0) + placement.dy;
        }

        /**
         * Get the height of what it stands on or floats above.
         */
        private int getBase(Dimension dimension, Builds builds, int x, int z) {
            final int height = dimension.getIntHeightAt(x, z) + builds.getRise(x, z);
            return floating ? Math.max(height, dimension.getWaterLevelAt(x, z)) : height;
        }

        @Override
        public boolean equals(Object o) {
            return (o == this) || ((o instanceof Blocks) && (((Blocks) o).count == count) && ((Blocks) o).chunkCoords.equals(chunkCoords) && ((Blocks) o).palette.equals(palette) && Arrays.equals(((Blocks) o).bytes, bytes) && Objects.equals(((Blocks) o).cellar, cellar));
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(bytes);
        }

        final Set<Point> chunkCoords;
        /** Block names, with their properties. */
        final List<String> palette;
        final int count, lowest, highest;
        /** Whether it was built, rather than a tree. */
        final boolean building;
        final boolean floating;
        final int[] contacts, heights;
        /** The hole in the ground in which part of it stands, or {@code null} if there is none. Always in the same chunks. */
        final Cellar cellar;
        private final byte[] bytes;
        private final HashMap<String, Object> data;
        private SoftReference<Map<Long, ChunkBlocks>> chunks;
        private Material[] materials;
        private final Material[][] turnedMaterials = new Material[4][];
    }

    /**
     * The blocks in one chunk. At least one, unless part of the {@link Cellar} is in it.
     */
    static final class ChunkBlocks {
        ChunkBlocks(int x, int z, int[] positions, int[] materials, byte[] kinds) {
            this.x = x;
            this.z = z;
            this.positions = positions;
            this.materials = materials;
            this.kinds = kinds;
        }

        /**
         * @param selected The indices of some of the blocks.
         */
        ChunkBlocks getPart(BitSet selected) {
            final int[] indices = selected.stream().toArray();
            final byte[] newKinds = new byte[indices.length];
            for (int i = 0; i < newKinds.length; i++) {
                newKinds[i] = kinds[indices[i]];
            }
            return new ChunkBlocks(x, z, Arrays.stream(indices).map(i -> positions[i]).toArray(), Arrays.stream(indices).map(i -> materials[i]).toArray(), newKinds);
        }

        final int x, z;
        /** Per block the level above the bottom of the world, times 256, plus the column. Ascending. */
        final int[] positions;
        /** Per block the number in the palette. */
        final int[] materials;
        /** Per block the {@link BlockKind}. */
        final byte[] kinds;
    }
}
