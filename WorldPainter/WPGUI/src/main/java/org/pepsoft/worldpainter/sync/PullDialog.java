package org.pepsoft.worldpainter.sync;

import org.pepsoft.worldpainter.Configuration;
import org.pepsoft.worldpainter.ImportWarningsDialog;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.sync.SyncClient.PulledWorld;
import org.pepsoft.worldpainter.sync.SyncClient.SyncException;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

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
            rememberPull(serverWorld, (area != null) ? area.toString() : null);
            showProblems(this, result.value);
            world = result.value.world;
            ok();
        }
    }

    /**
     * Get the name of the world that {@link #pullAgain(Window)} would pull, or {@code null} if nothing was pulled yet.
     */
    public static String getLastPulledWorld() {
        return Configuration.getInstance().getSyncPulledWorld();
    }

    /**
     * Pull the same world, or the same part of it, as the last time, without asking anything.
     *
     * @return The world, or {@code null} if it was cancelled or failed, in which case the user has been told why.
     */
    public static World2 pullAgain(Window parent) {
        final Configuration config = Configuration.getInstance();
        return pull(parent, config.getSyncServerAddress(), config.getSyncServerKey(), config.getSyncPulledWorld(), config.getSyncPulledArea());
    }

    /**
     * Pull one of the worlds from {@link Configuration#getSyncRecentWorlds()}, without asking anything. If that succeeds its
     * server becomes the current one.
     *
     * @return The world, or {@code null} if it was cancelled or failed, in which case the user has been told why.
     */
    public static World2 pull(Window parent, Map<String, String> entry) {
        return pull(parent, entry.get("address"), entry.get("key"), entry.get("world"), entry.get("area"));
    }

    private static World2 pull(Window parent, String address, String key, String serverWorld, String areaText) {
        final Result<PulledWorld> result = execute(parent, "Pull from Server", "Pulling " + serverWorld, null, progressReceiver -> {
            progressReceiver.setMessage("Connecting to the server");
            final SyncClient client = new SyncClient(address, key);
            final Properties status = client.getStatus();
            if (! SyncClient.getPullWorlds(status).contains(serverWorld)) {
                throw new SyncException("The world " + serverWorld + " is no longer available on the server.\nUse File > Pull from server to select another world.");
            }
            return client.pull(serverWorld, (areaText != null) ? MapArea.parse(areaText) : null, false, status, progressReceiver);
        });
        if ((result == null) || (result.value == null)) {
            return null;
        }
        final Configuration config = Configuration.getInstance();
        config.setSyncServerAddress(address);
        config.setSyncServerKey(key);
        rememberPull(serverWorld, areaText);
        showProblems(parent, result.value);
        return result.value.world;
    }

    private static void rememberPull(String serverWorld, String area) {
        final Configuration config = Configuration.getInstance();
        config.setSyncPulled(serverWorld, area);
        try {
            config.save();
        } catch (IOException e) {
            logger.error("I/O error while saving configuration", e);
        }
    }

    /**
     * Get the worlds that can be pulled from a server. This can take a while, so it should not be invoked on the event thread.
     *
     * @return The names of the worlds, or {@code null} if the server can't be reached.
     */
    public static Set<String> getAvailableWorlds(String address, String key) {
        try {
            return new HashSet<>(SyncClient.getPullWorlds(new SyncClient(address, key, 5000).getStatus()));
        } catch (SyncException | RuntimeException e) {
            logger.debug("Server not available", e);
            return null;
        }
    }

    /**
     * Whether two worlds were pulled from the same world on the server.
     */
    public static boolean isSameWorld(World2 world, World2 otherWorld) {
        final String name = world.getAttribute(SyncClient.ATTRIBUTE_PULLED_FROM).orElse(null);
        return (name != null) && name.equals(otherWorld.getAttribute(SyncClient.ATTRIBUTE_PULLED_FROM).orElse(null));
    }

    private static void showProblems(Window parent, PulledWorld result) {
        if (result.warnings != null) {
            final ImportWarningsDialog dialog = new ImportWarningsDialog(parent, "Pull from Server", "There were problems with parts of the world:");
            dialog.setWarnings(result.warnings);
            dialog.setVisible(true);
        }
        final int tileCount = result.world.getDimension(NORMAL_DETAIL).getTileCount();
        if (result.missingObjectCount > 0) {
            beepAndShowWarning(parent, "There are too many trees and buildings on this map to fit in memory.\nThey are left out of the 3D view on " + result.missingObjectCount + " of the " + tileCount + " tiles (128 by 128 blocks).\n\nNothing is lost on the server, and they are kept when you merge.\nTo see them, close other programs, or pull a smaller area.", "Pull from Server");
        }
        if (result.missingCaveCount > 0) {
            beepAndShowWarning(parent, "There are too many caves on this map to fit in memory.\nThey are left out of the 3D view on " + result.missingCaveCount + " of the " + tileCount + " tiles (128 by 128 blocks).\n\nNothing is lost on the server, and they are kept when you merge.\nTo see them, pull a smaller area.", "Pull from Server");
        }
    }

    private final JCheckBox checkBoxEverything = new JCheckBox("Receive everything again");
    private World2 world;

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(PullDialog.class);
    private static final long serialVersionUID = 1L;
}
