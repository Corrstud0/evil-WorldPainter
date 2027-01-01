package org.pepsoft.worldpainter.sync;

import org.pepsoft.util.ProgressReceiver;
import org.pepsoft.util.ProgressReceiver.OperationCancelled;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.exporting.JavaChunkStore;
import org.pepsoft.worldpainter.layers.Layer;
import org.pepsoft.worldpainter.layers.NotPresent;
import org.pepsoft.worldpainter.layers.ReadOnly;
import org.pepsoft.worldpainter.sync.Builds.Build;
import org.pepsoft.worldpainter.sync.Builds.Placement;

import java.awt.*;
import java.util.List;
import java.util.*;

import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_MASK;

/**
 * The result of a merge, which has to be recorded in the world. The merge may consist of several parts.
 */
final class Merger {
    /**
     * @param edits Everything that should be merged.
     */
    Merger(World2 world, MergePlanner edits) {
        this.world = world;
        this.edits = edits;
        existingMap = ExistingMap.get(world);
    }

    /**
     * Record that a part has been merged.
     *
     * @param planner       What has been merged.
     * @param skippedChunks The chunks which the server did not change, because someone else was changing them.
     */
    void add(MergePlanner planner, Set<Point> skippedChunks) {
        partChunks.clear();
        partChunks.addAll(planner.getEditedChunks());
        partChunks.removeAll(planner.builtChunks);
        partChunks.removeAll(planner.missingChunks);
        for (Point coords: skippedChunks) {
            if (partChunks.remove(coords)) {
                this.skippedChunks.add(coords);
            }
        }
        mergedChunks.addAll(partChunks);
        partBuilds.clear();
        for (Build build: planner.getBuilds()) {
            final String buildProblem = planner.getBuildProblems().get(build);
            if (buildProblem != null) {
                buildProblems.put(build, buildProblem);
            } else if (Collections.disjoint(build.getChangedChunks(), skippedChunks)) {
                partBuilds.add(build);
                skippedBuilds.remove(build);
            } else {
                skippedBuilds.add(build);
            }
        }
        finishedBuilds.addAll(partBuilds);
        chunksToLock.addAll(planner.builtChunks);
        missingChunks.addAll(planner.missingChunks);
        if (! partChunks.isEmpty()) {
            changeCount += planner.changeCount;
        }
        for (Point coords: planner.getEditedChunks()) {
            final BitSet columns = new BitSet();
            columns.or(skippedColumns.getOrDefault(coords, new BitSet()));
            columns.or(planner.skippedColumns.getOrDefault(coords, new BitSet()));
            final BitSet waiting = partChunks.contains(coords) ? planner.waitingColumns.get(coords) : null;
            if (waiting != null) {
                waitingColumns.put(coords, waiting);
            } else if (partChunks.contains(coords)) {
                waitingColumns.remove(coords);
            }
            if (! columns.isEmpty()) {
                skippedColumns.put(coords, columns);
            }
        }
    }

    /**
     * Determine the new state of the existing map after a part has been merged.
     *
     * @param landscape The landscape that is on the server now, or {@code null} if that is not known.
     * @param store     The map that is on the server now, or {@code null} if that is not known.
     */
    void update(Dimension landscape, JavaChunkStore store, ProgressReceiver progressReceiver) throws OperationCancelled {
        final Set<Point> builtChunks = new HashSet<>();
        final ExistingMap previousMap = existingMap;
        final Map<Point, BitSet> holes = (landscape != null) ? findHoles(landscape) : Collections.emptyMap();
        existingMap = previousMap.update(world, landscape, store, partChunks, getUnfinishedColumns(), holes, builtChunks, progressReceiver);
        // The world has to become the same, except what the user has edited
        holes.forEach((coords, columns) -> {
            final Point tileCoords = new Point(coords.x >> 3, coords.y >> 3);
            final Tile tile = landscape.getTile(tileCoords);
            final ExistingMap.Landscape previousLandscape = previousMap.getLandscape(tileCoords.x, tileCoords.y);
            final int chunk = (coords.x & 7) | ((coords.y & 7) << 3);
            if ((tile != null) && (previousLandscape != null) && previousLandscape.present[chunk]) {
                changedGround.add(new ChangedGround(tileCoords, new ExistingMap.TileChanges(tile, previousLandscape), columns.stream().map(column -> ExistingMap.getIndex(chunk, column)).toArray()));
            }
        });
        if (landscape != null) {
            moveLocks(builtChunks);
        } else if (! partBuilds.isEmpty()) {
            // It would be shown in the wrong place
            final Set<Point> tiles = new HashSet<>();
            partBuilds.forEach(build -> build.getChunks().forEach(coords -> tiles.add(new Point(coords.x >> 3, coords.y >> 3))));
            existingMap.forgetObjects(tiles);
        }
        // Protect what was built since the world was pulled, except where the user has just been working
        for (Point coords: builtChunks) {
            if (! mergedChunks.contains(coords)) {
                final ExistingMap.Landscape previousLandscape = previousMap.getLandscape(coords.x >> 3, coords.y >> 3);
                if ((previousLandscape == null) || (! previousLandscape.built[(coords.x & 7) | ((coords.y & 7) << 3)])) {
                    chunksToLock.add(coords);
                }
            }
        }
    }

    /**
     * Get the columns, per chunk, in which a hole was made for what was moved or copied, or in which one was filled.
     */
    private Map<Point, BitSet> findHoles(Dimension landscape) {
        final Map<Point, BitSet> result = new HashMap<>();
        for (Build build: partBuilds) {
            if (build.blocks.cellar == null) {
                continue;
            }
            final List<Placement> placements = new ArrayList<>(build.placements);
            if (build.removed) {
                placements.add(Placement.ORIGINAL);
            }
            for (Placement placement: placements) {
                for (Cellar.ChunkCellar chunk: build.blocks.cellar.getChunks()) {
                    for (int column: chunk.columns) {
                        final int sourceX = (chunk.x << 4) | (column & 0xf), sourceZ = (chunk.z << 4) | (column >> 4);
                        final int x = placement.getX(sourceX, sourceZ), z = placement.getZ(sourceX, sourceZ);
                        final Point coords = new Point(x >> 4, z >> 4);
                        if (partChunks.contains(coords)) {
                            result.computeIfAbsent(coords, key -> new BitSet()).set((x & 0xf) | ((z & 0xf) << 4));
                        }
                    }
                }
            }
        }
        result.keySet().removeIf(coords -> (! landscape.isTilePresent(coords.x >> 3, coords.y >> 3)) || landscape.getTile(coords.x >> 3, coords.y >> 3).getBitLayerValue(NotPresent.INSTANCE, (coords.x & 7) << 4, (coords.y & 7) << 4));
        return result;
    }

    /**
     * Whether nothing more has to be done with something that was moved, copied or deleted.
     */
    boolean isFinished(Build build) {
        return finishedBuilds.contains(build) || buildProblems.containsKey(build);
    }

    /**
     * Protect what was moved and copied in its new location, like when the world is pulled, and no longer protect the
     * chunks from which everything that was built has been taken away.
     *
     * @param builtChunks The chunks in which something stands now that was built.
     */
    private void moveLocks(Set<Point> builtChunks) {
        for (Build build: partBuilds) {
            for (Placement placement: build.placements) {
                for (Point coords: build.blocks.getTargetChunks(placement)) {
                    if (builtChunks.contains(coords)) {
                        placedChunks.add(coords);
                        chunksToUnlock.remove(coords);
                    }
                }
            }
            if (build.removed && build.blocks.building) {
                for (Point coords: build.blocks.chunkCoords) {
                    if ((! builtChunks.contains(coords)) && (! chunksToLock.contains(coords)) && (! placedChunks.contains(coords))) {
                        chunksToUnlock.add(coords);
                    }
                }
            }
        }
    }

    /**
     * Get the columns, per chunk, that have not been changed although the rest of the chunk was.
     */
    private Map<Point, BitSet> getUnfinishedColumns() {
        final Map<Point, BitSet> result = new HashMap<>(skippedColumns);
        waitingColumns.forEach((coords, columns) -> result.merge(coords, columns, (first, second) -> {
            final BitSet combined = (BitSet) first.clone();
            combined.or(second);
            return combined;
        }));
        return result;
    }

    /**
     * Update the world. Has to be invoked on the event dispatch thread.
     */
    void apply() {
        final Dimension dimension = world.getDimension(Dimension.Anchor.NORMAL_DETAIL);
        final Map<Point, BitSet> unfinishedColumns = getUnfinishedColumns();
        // What could be merged by merging again
        final Set<Point> unmergedChunks = new HashSet<>(edits.getEditedChunks());
        unmergedChunks.addAll(edits.otherChunks);
        unmergedChunks.removeAll(mergedChunks);
        unmergedChunks.removeAll(chunksToLock);
        dimension.setEventsInhibited(true);
        try {
            // The trees, etc. that were added are real blocks now. Remove the layers, or they would be added again
            for (Point coords: mergedChunks) {
                final Tile tile = dimension.getTile(coords.x >> 3, coords.y >> 3);
                final List<Layer> layers = (tile != null) ? new ArrayList<>(tile.getLayers()) : new ArrayList<>();
                layers.removeAll(ExistingMap.PERMANENT_LAYERS);
                if (layers.isEmpty() || isNextTo(coords, unmergedChunks)) {
                    // Trees next to a chunk that has not been merged may be incomplete. They will be completed with it
                    continue;
                }
                layersRemoved = true;
                final Tile editableTile = dimension.getTileForEditing(coords.x >> 3, coords.y >> 3);
                final BitSet columns = unfinishedColumns.getOrDefault(coords, new BitSet());
                for (int column = 0; column < 256; column++) {
                    if (! columns.get(column)) {
                        final int index = ExistingMap.getIndex((coords.x & 7) | ((coords.y & 7) << 3), column);
                        editableTile.clearLayerData(index & TILE_SIZE_MASK, index >> TILE_SIZE_BITS, ExistingMap.PERMANENT_LAYERS);
                    }
                }
            }
            for (ChangedGround ground: changedGround) {
                if (dimension.isTilePresent(ground.tileCoords.x, ground.tileCoords.y)) {
                    final Tile tile = dimension.getTileForEditing(ground.tileCoords.x, ground.tileCoords.y);
                    for (int index: ground.columns) {
                        ground.changes.change(tile, index, false);
                    }
                }
            }
            final Set<Point> allChunksToLock = new HashSet<>(chunksToLock);
            allChunksToLock.addAll(placedChunks);
            for (boolean lock: new boolean[] {false, true}) {
                for (Point coords: lock ? allChunksToLock : chunksToUnlock) {
                    if (dimension.isTilePresent(coords.x >> 3, coords.y >> 3)) {
                        dimension.setBitLayerValueAt(ReadOnly.INSTANCE, coords.x << 4, coords.y << 4, lock);
                    }
                }
            }
        } finally {
            dimension.setEventsInhibited(false);
        }
        existingMap.setBuilt(chunksToUnlock, false);
        existingMap.setBuilt(chunksToLock, true);
        existingMap.setBuilt(placedChunks, true);
        existingMap.store(world);
        // Either they are part of the map now, or they are shown where they are on the server again
        final Set<Build> doneBuilds = new HashSet<>(finishedBuilds);
        doneBuilds.addAll(buildProblems.keySet());
        if (! doneBuilds.isEmpty()) {
            Builds.get(dimension).without(doneBuilds).store(dimension);
        }
        // Undoing it would not undo it on the server
        dimension.clearUndo();
        dimension.armSavePoint();
    }

    private static boolean isNextTo(Point coords, Set<Point> chunks) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                if (chunks.contains(new Point(coords.x + dx, coords.y + dy))) {
                    return true;
                }
            }
        }
        return false;
    }

    ExistingMap getExistingMap() {
        return existingMap;
    }

    /**
     * Record that the rest was not merged.
     *
     * @param problem The reason, or {@code null} if the user cancelled it.
     */
    void setInterrupted(String problem) {
        interrupted = true;
        this.problem = problem;
    }

    /**
     * Get a description of what has and has not been merged.
     */
    String getReport(String serverWorld) {
        final StringBuilder report = new StringBuilder();
        final Map<Point, BitSet> unfinishedColumns = getUnfinishedColumns();
        final boolean complete = edits.getLockedChunks().isEmpty() && buildProblems.isEmpty() && skippedBuilds.isEmpty() && edits.getOtherBuilds().isEmpty() && mergedChunks.containsAll(edits.getEditedChunks()) && unfinishedColumns.isEmpty();
        report.append((changeCount == 0) ? (complete ? (serverWorld + " was already up to date.") : ("Nothing was changed in " + serverWorld + ".")) : ((interrupted ? "Not finished: " : "Done: ") + String.format("%,d", changeCount) + " blocks were changed in " + serverWorld + "."));
        final long movedCount = finishedBuilds.stream().filter(build -> build.removed && (! build.placements.isEmpty())).count(), deletedCount = finishedBuilds.stream().filter(build -> build.placements.isEmpty()).count();
        if (! finishedBuilds.isEmpty()) {
            final StringJoiner joiner = new StringJoiner(", ", "\nBuilds: ", ".");
            if (movedCount > 0) {
                joiner.add(movedCount + " moved");
            }
            if (finishedBuilds.size() > movedCount + deletedCount) {
                joiner.add((finishedBuilds.size() - movedCount - deletedCount) + " copied");
            }
            if (deletedCount > 0) {
                joiner.add(deletedCount + " deleted");
            }
            report.append(joiner);
        }
        buildProblems.forEach((build, buildProblem) -> report.append("\n\nThe build near ").append(getLocation(build.blocks.chunkCoords)).append(" was left alone, because ").append(buildProblem).append(".\nIt is shown the way it is on the server again."));
        if (! skippedBuilds.isEmpty()) {
            report.append("\n\nNot finished: ").append((skippedBuilds.size() == 1) ? "1 build" : (skippedBuilds.size() + " builds")).append(", because a player was changing something there at the same time. Merge again to finish that.");
        }
        if (! edits.getOtherBuilds().isEmpty()) {
            report.append("\n\nNot done: ").append((edits.getOtherBuilds().size() == 1) ? "1 build that you changed is" : (edits.getOtherBuilds().size() + " builds that you changed are")).append(" (partly) outside the area that is selected on the server.");
        }
        if (interrupted) {
            final Set<Point> remaining = new HashSet<>(edits.getEditedChunks());
            remaining.removeAll(mergedChunks);
            report.append("\n\nNot merged: the last ").append(getCount(remaining)).append(", because ").append((problem != null) ? ("of a problem:\n" + problem) : "you cancelled it.").append("\nWhat was merged has been remembered. Merge again to finish the rest.");
        }
        if (! edits.getLockedChunks().isEmpty()) {
            report.append("\n\nNot merged: ").append(getCount(edits.getLockedChunks())).append(" that you edited in locked areas.\nTo merge that too, remove the Read Only layer there and merge again.");
        }
        if (! edits.otherChunks.isEmpty()) {
            report.append("\n\nNot merged: ").append(getCount(edits.otherChunks)).append(" that you edited outside the area that is selected on the server.");
        }
        // What went wrong with a build has already been reported
        final Set<Point> builtChunks = new HashSet<>(chunksToLock);
        builtChunks.retainAll(edits.getEditedChunks());
        builtChunks.removeIf(edits::isUnedited);
        if (! builtChunks.isEmpty()) {
            report.append("\n\nNot merged: ").append(getCount(builtChunks)).append(" in which something was built that was not there before, or deep below the ground.\nThat has been locked now. See around ").append(getLocation(builtChunks)).append(". To merge it anyway, remove the Read Only layer there and merge again.");
        }
        final Set<Point> changedChunks = new HashSet<>(skippedChunks);
        changedChunks.removeAll(chunksToLock);
        changedChunks.removeIf(edits::isUnedited);
        if (! changedChunks.isEmpty()) {
            report.append("\n\nNot merged: ").append(getCount(changedChunks)).append(" that a player was changing at the same time, near ").append(getLocation(changedChunks)).append(".\nMerge again to finish that.");
        }
        missingChunks.removeIf(edits::isUnedited);
        if (! missingChunks.isEmpty()) {
            report.append("\n\nNot merged: ").append(getCount(missingChunks)).append(" at the edge of the map that the server has not finished generating, near ").append(getLocation(missingChunks)).append(".\nGo there in the game first, and then merge again.");
        }
        unfinishedColumns.keySet().removeAll(edits.getLockedChunks());
        if ((! unfinishedColumns.isEmpty()) && (! interrupted)) {
            report.append("\n\nThe ground under some trees or buildings was left as it is, because they extend into a locked or unedited area.");
        }
        if (edits.isVoidSkipped()) {
            report.append("\n\nThe Void layer can't be merged, so it was ignored.");
        }
        if (layersRemoved) {
            report.append("\n\nThe trees and other layers you added are real blocks on the server now, so the layers were removed here.\nYou can still see them in the 3D view.");
        }
        report.append("\n\nSave your world, so that WorldPainter remembers what has been merged.");
        return report.toString();
    }

    private static String getCount(Set<Point> chunks) {
        return (chunks.size() == 1) ? "1 chunk" : (String.format("%,d", chunks.size()) + " chunks");
    }

    private static String getLocation(Set<Point> chunks) {
        final Point coords = Collections.min(chunks, Comparator.<Point>comparingInt(point -> point.x).thenComparingInt(point -> point.y));
        return "x " + ((coords.x << 4) + 8) + ", z " + ((coords.y << 4) + 8);
    }

    private final World2 world;
    private final MergePlanner edits;
    /** The chunks of which the changes are on the server now, apart from some columns. */
    final Set<Point> mergedChunks = new HashSet<>();
    final Set<Point> skippedChunks = new HashSet<>(), chunksToLock = new HashSet<>();
    /** The columns, per chunk, that still have to be changed because of something that stands on the edge of a part. */
    final Map<Point, BitSet> waitingColumns = new HashMap<>();
    private final Map<Point, BitSet> skippedColumns = new HashMap<>();
    private final Set<Point> missingChunks = new HashSet<>(), partChunks = new HashSet<>();
    /** What was moved, copied or deleted: everything that is done, the part of that in the most recent part, and what has to be tried again. */
    private final Set<Build> finishedBuilds = new HashSet<>(), partBuilds = new HashSet<>(), skippedBuilds = new HashSet<>();
    /** What could not be moved, copied or deleted, and why. */
    private final Map<Build, String> buildProblems = new LinkedHashMap<>();
    /** The chunks in which something was put, and the ones in which nothing that was built is left. */
    private final Set<Point> placedChunks = new HashSet<>(), chunksToUnlock = new HashSet<>();
    /** Where the ground is different on the server because of what was moved, copied or deleted. */
    private final List<ChangedGround> changedGround = new ArrayList<>();
    private long changeCount;
    private ExistingMap existingMap;
    private boolean layersRemoved, interrupted;
    private String problem;

    private static final class ChangedGround {
        ChangedGround(Point tileCoords, ExistingMap.TileChanges changes, int[] columns) {
            this.tileCoords = tileCoords;
            this.changes = changes;
            this.columns = columns;
        }

        final Point tileCoords;
        final ExistingMap.TileChanges changes;
        /** The indices of the columns in the tile. */
        final int[] columns;
    }
}
