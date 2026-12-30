package org.pepsoft.worldpainter.sync;

import org.pepsoft.worldpainter.Configuration;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.sync.SyncClient.ServerChanges;
import org.pepsoft.worldpainter.sync.SyncClient.SyncException;

import javax.swing.*;
import java.awt.*;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Properties;

import static javax.swing.JOptionPane.*;
import static org.pepsoft.util.swing.MessageUtils.showInfo;
import static org.pepsoft.util.swing.ProgressDialog.NOT_CANCELABLE;

/**
 * Replaces a world on a Minecraft server with the current world, or merges the changes since it was pulled into it.
 */
public class SyncDialog extends ServerDialog {
    public SyncDialog(Window parent, World2 world) {
        super(parent, "Sync to Server", "Sync", null);
        this.world = world;
        pulledFrom = world.getAttribute(SyncClient.ATTRIBUTE_PULLED_FROM).orElse(null);
        final JLabel note = new JLabel();
        if (pulledFrom != null) {
            final boolean canMerge = ExistingMap.get(world) != null;
            radioButtonMerge.setText("Merge: only change what I edited");
            radioButtonMerge.setEnabled(canMerge);
            if (! canMerge) {
                radioButtonMerge.setToolTipText("Pull the world from the server again to be able to merge");
            }
            (canMerge ? radioButtonMerge : radioButtonReplace).setSelected(true);
            final ButtonGroup buttonGroup = new ButtonGroup();
            buttonGroup.add(radioButtonMerge);
            buttonGroup.add(radioButtonReplace);
            radioButtonMerge.addActionListener(e -> modeChanged(note));
            radioButtonReplace.addActionListener(e -> modeChanged(note));
            addOption(radioButtonMerge);
            addOption(radioButtonReplace);
        }
        addOption(note);
        modeChanged(note);
    }

    private void modeChanged(JLabel note) {
        final boolean merge = isMerge();
        note.setText(merge
                ? "<html>Caves, buildings and trees on the server are <b>kept</b>, and players can stay.<br>Locked areas (the Read Only layer) are not changed. The areas in which<br>something was built were locked when you pulled the world.<br>The server keeps a backup of the last few merges.</html>"
                : "<html>The world on the server is <b>replaced</b> by this one,<br>including everything that was built there.<br>The server keeps the last few versions as backups.</html>");
        final String previousWorld = Configuration.getInstance().getSyncServerWorld();
        List<String> worlds = merge ? Collections.singletonList(pulledFrom) : ((previousWorld != null) ? Collections.singletonList(previousWorld) : Collections.emptyList());
        if ((! merge) && (getLastStatus() != null)) {
            try {
                worlds = getWorlds(getLastStatus());
            } catch (SyncException e) {
                // The user will be told when they press one of the buttons
            }
        }
        setWorlds(worlds);
        pack();
    }

    private boolean isMerge() {
        return (pulledFrom != null) && radioButtonMerge.isSelected();
    }

    @Override
    List<String> getWorlds(Properties status) throws SyncException {
        if (isMerge()) {
            if (! SyncClient.getMergeWorlds(status).contains(pulledFrom)) {
                throw new SyncException("The server does not allow " + pulledFrom + " to be changed, or it is not loaded.\nAdd it to the list in plugins/WorldPainterSync/config.yml,\nand type \"wpsync reload\" on the server console.");
            }
            return Collections.singletonList(pulledFrom);
        }
        final List<String> worlds = SyncClient.getWorlds(status);
        if (worlds.isEmpty()) {
            throw new SyncException("No worlds may be replaced on this server.\nAdd one in plugins/WorldPainterSync/config.yml.");
        }
        return worlds;
    }

    @Override
    void perform(SyncClient client, String serverWorld, MapArea area, Properties status) throws SyncException {
        if (isMerge()) {
            merge(client, serverWorld, area, status);
            return;
        }
        SyncClient.check(world, serverWorld, status);
        final MapArea pulledArea = SyncClient.getPulledArea(world);
        if ((area == null) && (pulledArea != null)) {
            throw new SyncException("This is only part of a map: " + pulledArea.getDescription() + ".\nIf it replaced all of " + serverWorld + ", the rest would be lost.\n\nSelect the area on the server that you want to replace, or choose Merge.");
        }
        final String target = (area != null) ? ("the selected area of " + serverWorld) : serverWorld;
        if (serverWorld.equals(pulledFrom)) {
            if (showOptionDialog(this, "This world was pulled from " + pulledFrom + " on the server.\nOnly the landscape was pulled. If you replace it, all buildings, trees, caves and\nother things that are in " + target + " now will be lost!\n\nAre you sure you want to replace " + target + "?",
                    getTitle(), YES_NO_OPTION, WARNING_MESSAGE, null, new Object[] {"Replace", "Cancel"}, "Cancel") != 0) {
                return;
            }
        } else if (! confirmChanges(client, serverWorld, target, status)) {
            return;
        }
        // Remember it for the next time
        Configuration.getInstance().setSyncServerWorld(serverWorld);
        saveSettings();
        final Result<String> result = execute("Syncing to " + serverWorld, null, progressReceiver -> client.sync(world, serverWorld, area, status, progressReceiver));
        if ((result != null) && (result.value != null)) {
            showInfo(this, "Done: " + result.value + ".", getTitle());
            ok();
        }
    }

    /**
     * If the world has been changed on the server since it was last replaced by this one, ask whether that may be lost.
     */
    private boolean confirmChanges(SyncClient client, String serverWorld, String target, Properties status) {
        final HashMap<String, String> origin = world.getAttribute(SyncClient.ATTRIBUTE_ORIGIN).orElse(null);
        if ((origin == null) || (! serverWorld.equals(origin.get("world"))) || (! SyncClient.isCurrent(status))) {
            return true;
        }
        final Result<ServerChanges> result = execute("Looking for changes on the server", NOT_CANCELABLE, progressReceiver -> client.getChanges(origin));
        if ((result == null) || (result.value == null)) {
            return false;
        }
        final ServerChanges changes = result.value;
        return ((! changes.replaced) && (changes.columnCount == 0))
                || (showOptionDialog(this, SyncMonitor.describe(changes) + "\n\nIf you replace " + target + " now, those changes will be lost there.\nAre you sure you want to replace it?",
                        getTitle(), YES_NO_OPTION, WARNING_MESSAGE, null, new Object[] {"Replace", "Cancel"}, "Cancel") == 0);
    }

    private void merge(SyncClient client, String serverWorld, MapArea area, Properties status) throws SyncException {
        SyncClient.checkFormat(world);
        final ExistingMap existingMap = ExistingMap.get(world);
        final Dimension dimension = world.getDimension(Dimension.Anchor.NORMAL_DETAIL);
        if (! existingMap.isCompatible(dimension)) {
            throw new SyncException("The lowest or highest level of this world has been changed since it was pulled,\nso it can't be merged.");
        }
        final Result<MergePlanner> planner = execute("Finding your changes", NOT_CANCELABLE, progressReceiver -> new MergePlanner(world, existingMap, (x, y) -> (area == null) || area.contains(x, y)));
        if ((planner == null) || (planner.value == null)) {
            return;
        }
        final int editedCount = planner.value.getEditedChunks().size(), lockedCount = planner.value.getLockedChunks().size(), buildCount = planner.value.getBuilds().size();
        final int partCount = planner.value.getParts().size();
        if (editedCount == 0) {
            throw new SyncException(((! planner.value.otherChunks.isEmpty()) || (! planner.value.getOtherBuilds().isEmpty()))
                    ? ("You have not changed anything that can be merged in the area that is selected\non the server, only in other parts of the map.")
                    : (lockedCount == 0)
                    ? ("There is nothing to merge: you have not changed anything since\nthis world was pulled or last merged.")
                    : ("Everything you changed is in locked areas.\nTo merge it anyway, remove the Read Only layer there first."));
        }
        if (showOptionDialog(this, "You changed " + String.format("%,d", editedCount) + ((editedCount == 1) ? " chunk" : " chunks") + " (areas of 16 by 16 blocks), which will be merged into " + serverWorld + "."
                        + ((buildCount > 0) ? ("\nThat includes " + ((buildCount == 1) ? "1 build that was" : (String.format("%,d", buildCount) + " builds that were")) + " moved, copied or deleted. Those are changed even in locked chunks.") : "")
                        + ((lockedCount > 0) ? ("\n" + String.format("%,d", lockedCount) + " more " + ((lockedCount == 1) ? "chunk is" : "chunks are") + " locked and will not be changed.") : "")
                        + (planner.value.otherChunks.isEmpty() ? "" : ("\n" + String.format("%,d", planner.value.otherChunks.size()) + " more outside the area that is selected on the server will not be changed."))
                        + (planner.value.getOtherBuilds().isEmpty() ? "" : ("\nBuilds that are (partly) outside that area will not be changed either."))
                        + ((partCount > 1) ? ("\n\nIt will be done in " + partCount + " parts. If you cancel it, the parts that are done remain.") : "")
                        + "\n\nThis can't be undone from WorldPainter.",
                getTitle(), YES_NO_OPTION, QUESTION_MESSAGE, null, new Object[] {"Merge", "Cancel"}, "Merge") != 0) {
            return;
        }
        final Result<Merger> result = execute("Merging into " + serverWorld, null, progressReceiver -> client.merge(world, serverWorld, planner.value, status, progressReceiver));
        if ((result != null) && (result.value != null)) {
            result.value.apply();
            showInfo(this, result.value.getReport(serverWorld), getTitle());
            ok();
        }
    }

    private final World2 world;
    /** The name of the world on the server from which the world was pulled, or {@code null} if it wasn't. */
    private final String pulledFrom;
    private final JRadioButton radioButtonMerge = new JRadioButton(), radioButtonReplace = new JRadioButton("Replace the whole world");

    private static final long serialVersionUID = 1L;
}
