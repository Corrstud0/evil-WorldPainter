package org.pepsoft.worldpainter.sync;

import org.pepsoft.worldpainter.ImportWarningsDialog;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.sync.SyncClient.PulledWorld;
import org.pepsoft.worldpainter.sync.SyncClient.SyncException;

import javax.swing.*;
import java.awt.*;
import java.util.List;
import java.util.Properties;

import static org.pepsoft.util.swing.MessageUtils.beepAndShowWarning;
import static org.pepsoft.worldpainter.Dimension.Anchor.NORMAL_DETAIL;

/**
 * Creates a new world with the landscape of a world on a Minecraft server.
 */
public class PullDialog extends ServerDialog {
    public PullDialog(Window parent) {
        super(parent, "Pull from Server", "Pull", "The <b>landscape</b> is opened as a new world in WorldPainter:<br>height, water, ground and biomes.<br>Trees, buildings and caves are shown in the 3D view.<br>Areas in which something was built are locked (Read Only layer).<br>Nothing changes on the server.<br>If you have pulled it before, only what has changed is received.");
        checkBoxEverything.setToolTipText("<html>Receive the whole world again, instead of only what has changed since the last time.<br>This is slower, and normally never necessary.</html>");
        addOption(checkBoxEverything);
        pack();
        setLocationRelativeTo(parent);
    }

    /**
     * Get the world that was pulled, or {@code null} if the dialog was cancelled.
     */
    public World2 getWorld() {
        return world;
    }

    @Override
    List<String> getWorlds(Properties status) throws SyncException {
        final List<String> worlds = SyncClient.getPullWorlds(status);
        if (worlds.isEmpty()) {
            throw new SyncException("There are no worlds on this server that can be pulled.");
        }
        return worlds;
    }

    @Override
    void perform(SyncClient client, String serverWorld, MapArea area, Properties status) {
        final boolean everything = checkBoxEverything.isSelected();
        final Result<PulledWorld> result = execute("Pulling " + serverWorld, null, progressReceiver -> client.pull(serverWorld, area, everything, status, progressReceiver));
        if ((result != null) && (result.value != null)) {
            if (result.value.warnings != null) {
                final ImportWarningsDialog dialog = new ImportWarningsDialog(this, "Pull from Server", "There were problems with parts of the world:");
                dialog.setWarnings(result.value.warnings);
                dialog.setVisible(true);
            }
            if (result.value.missingObjectCount > 0) {
                beepAndShowWarning(this, "There are too many trees and buildings on this map to fit in memory.\nThey are left out of the 3D view on " + result.value.missingObjectCount + " of the " + result.value.world.getDimension(NORMAL_DETAIL).getTileCount() + " tiles (128 by 128 blocks).\n\nNothing is lost on the server, and they are kept when you merge.\nTo see them, close other programs, or pull a smaller area.", getTitle());
            }
            if (result.value.missingCaveCount > 0) {
                beepAndShowWarning(this, "There are too many caves on this map to fit in memory.\nThey are left out of the 3D view on " + result.value.missingCaveCount + " of the " + result.value.world.getDimension(NORMAL_DETAIL).getTileCount() + " tiles (128 by 128 blocks).\n\nNothing is lost on the server, and they are kept when you merge.\nTo see them, pull a smaller area.", getTitle());
            }
            world = result.value.world;
            ok();
        }
    }

    private final JCheckBox checkBoxEverything = new JCheckBox("Receive everything again");
    private World2 world;

    private static final long serialVersionUID = 1L;
}
