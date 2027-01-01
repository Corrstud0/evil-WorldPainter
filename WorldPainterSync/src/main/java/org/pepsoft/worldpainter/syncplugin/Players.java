package org.pepsoft.worldpainter.syncplugin;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.metadata.MetadataValue;
import org.bukkit.profile.PlayerTextures;

import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

/**
 * Tells WorldPainter where the players are. Their locations are only collected while a 3D view is asking for them.
 */
final class Players {
    Players(SyncPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Collect the locations. Has to be invoked regularly, on the main thread.
     */
    void tick() {
        if ((! requested) || (System.nanoTime() - lastRequest > MAX_AGE)) {
            requested = false;
            players = Map.of();
            return;
        }
        final Map<String, List<PlayerInfo>> newPlayers = new HashMap<>();
        if (plugin.getConfig().getBoolean("show-players", true)) {
            for (Player player: Bukkit.getOnlinePlayers()) {
                if (plugin.getSpectators().isSpectating(player)) {
                    // They would be in front of that camera, and in the way in the 3D view
                    continue;
                }
                if (! isHidden(player)) {
                    newPlayers.computeIfAbsent(player.getWorld().getName(), key -> new ArrayList<>()).add(new PlayerInfo(describe(player), getScale(player), getSkin(player)));
                }
            }
        }
        players = newPlayers;
    }

    /**
     * Report how many players are online, if that is allowed. Can be invoked on any thread.
     */
    void count(Properties response) {
        if (plugin.getConfig().getBoolean("show-players", true)) {
            response.setProperty("players", Long.toString(Bukkit.getOnlinePlayers().stream().filter(player -> ! isHidden(player)).count()));
        }
    }

    /** Set by the plugins with which moderators can hide themselves. */
    private static boolean isHidden(Player player) {
        return player.getMetadata("vanished").stream().anyMatch(MetadataValue::asBoolean);
    }

    private static String describe(Player player) {
        final Location location = player.getLocation();
        final Posture posture;
        if (player.getGameMode() == GameMode.SPECTATOR) {
            posture = Posture.SPECTATING;
        } else if (player.isInsideVehicle()) {
            posture = Posture.SITTING;
        } else {
            posture = switch (player.getPose()) {
                case SNEAKING -> Posture.SNEAKING;
                case SWIMMING, FALL_FLYING, SPIN_ATTACK, SLEEPING, DYING -> Posture.LYING;
                default -> Posture.STANDING;
            };
        }
        return CameraList.round(location.getX()) + " " + CameraList.round(location.getY()) + " " + CameraList.round(location.getZ()) + " " + CameraList.round(player.getBodyYaw()) + " " + CameraList.round(location.getYaw()) + " " + CameraList.round(location.getPitch()) + " " + posture + " " + player.getName();
    }

    /** How large a player is compared to normal, including the effects of items and so on. */
    private static double getScale(Player player) {
        final AttributeInstance scale = player.getAttribute(Attribute.SCALE);
        // Small players can be 0.0625, so more precise than the locations
        return (scale != null) ? (Math.round(scale.getValue() * 10000) / 10000.0) : 1.0;
    }

    /** Get the last part of the address of the skin on the server of Minecraft, and the shape of the arms. */
    private static String getSkin(Player player) {
        final PlayerTextures textures = player.getPlayerProfile().getTextures();
        final URL address = textures.getSkin();
        if ((address == null) || (! "textures.minecraft.net".equals(address.getHost()))) {
            return null;
        }
        return address.getPath().substring(address.getPath().lastIndexOf('/') + 1) + ((textures.getSkinModel() == PlayerTextures.SkinModel.SLIM) ? " slim" : " wide");
    }

    /**
     * Report where the players in a world are. May be invoked on any thread.
     */
    void describe(String world, Properties response) {
        lastRequest = System.nanoTime();
        requested = true;
        final List<PlayerInfo> list = players.getOrDefault(world, List.of());
        for (int i = 0; i < list.size(); i++) {
            final PlayerInfo player = list.get(i);
            response.setProperty("player." + i, player.description);
            if (player.scale != 1.0) {
                // Separate, because versions of WorldPainter that don't know it would take it for a part of the name
                response.setProperty("player." + i + ".scale", Double.toString(player.scale));
            }
            if (player.skin != null) {
                response.setProperty("player." + i + ".skin", player.skin);
            }
        }
        response.setProperty("players", Integer.toString(list.size()));
    }

    private final SyncPlugin plugin;
    /** The players in each world. Replaced, never changed. */
    private volatile Map<String, List<PlayerInfo>> players = Map.of();
    private volatile boolean requested;
    private volatile long lastRequest;

    /** In nanoseconds. */
    private static final long MAX_AGE = TimeUnit.SECONDS.toNanos(10);

    /** @param skin The name of the skin, or {@code null} if it is not known. */
    private record PlayerInfo(String description, double scale, String skin) {}

    private enum Posture {STANDING, SNEAKING, SITTING, LYING, SPECTATING}
}
