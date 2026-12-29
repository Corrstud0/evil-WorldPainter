package org.pepsoft.worldpainter.sync;

import org.pepsoft.util.ProgressReceiver;
import org.pepsoft.util.ProgressReceiver.OperationCancelled;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.exporting.JavaChunkStore;
import org.pepsoft.worldpainter.layers.Layer;
import org.pepsoft.worldpainter.layers.ReadOnly;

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
        chunksToLock.addAll(planner.builtChunks);
        missingChunks.addAll(planner.missingChunks);
        changeCount += planner.changeCount;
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
        existingMap = previousMap.update(world, landscape, store, partChunks, getUnfinishedColumns(), builtChunks, progressReceiver);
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
            for (Point coords: chunksToLock) {
                if (dimension.isTilePresent(coords.x >> 3, coords.y >> 3)) {
                    dimension.setBitLayerValueAt(ReadOnly.INSTANCE, coords.x << 4, coords.y << 4, true);
                }
            }
        } finally {
            dimension.setEventsInhibited(false);
        }
        existingMap.setBuilt(chunksToLock);
        existingMap.store(world);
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
        final boolean complete = edits.getLockedChunks().isEmpty() && mergedChunks.containsAll(edits.getEditedChunks()) && unfinishedColumns.isEmpty();
        report.append((changeCount == 0) ? (complete ? (serverWorld + " was already up to date.") : ("Nothing was changed in " + serverWorld + ".")) : ((interrupted ? "Not finished: " : "Done: ") + String.format("%,d", changeCount) + " blocks were changed in " + serverWorld + "."));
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
        final Set<Point> builtChunks = new HashSet<>(chunksToLock);
        builtChunks.retainAll(edits.getEditedChunks());
        if (! builtChunks.isEmpty()) {
            report.append("\n\nNot merged: ").append(getCount(builtChunks)).append(" in which something was built that was not there before, or deep below the ground.\nThat has been locked now. See around ").append(getLocation(builtChunks)).append(". To merge it anyway, remove the Read Only layer there and merge again.");
        }
        final Set<Point> changedChunks = new HashSet<>(skippedChunks);
        changedChunks.removeAll(chunksToLock);
        if (! changedChunks.isEmpty()) {
            report.append("\n\nNot merged: ").append(getCount(changedChunks)).append(" that a player was changing at the same time, near ").append(getLocation(changedChunks)).append(".\nMerge again to finish that.");
        }
        if (! missingChunks.isEmpty()) {
            report.append("\n\nNot merged: ").append(getCount(missingChunks)).append(" at the edge of the map that the server has not finished generating, near ").append(getLocation(missingChunks)).append(".\nGo there in the game first, and then merge again.");
        }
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
    private long changeCount;
    private ExistingMap existingMap;
    private boolean layersRemoved, interrupted;
    private String problem;
}
