package org.pepsoft.worldpainter.syncplugin;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Lets players look through the cameras of WorldPainter. They are temporarily put in spectator mode, looking through an
 * invisible entity that follows the camera, and are taken back to where they were afterwards. Only used on the main thread.
 */
final class Spectators implements Listener {
    Spectators(SyncPlugin plugin, Cameras cameras) {
        this.plugin = plugin;
        this.cameras = cameras;
        originKey = new NamespacedKey(plugin, "spectating_from");
    }

    /**
     * Let a player look through a camera, or stop if they already are and don't choose another one.
     *
     * @param label The name of the camera, or an empty string for the one that was moved last.
     */
    void toggle(Player player, String label) {
        final Session session = sessions.get(player.getUniqueId());
        if ((session != null) && label.isEmpty()) {
            stop(session, null);
            return;
        }
        final String client = cameras.findClient(player, label);
        if (client == null) {
            return;
        }
        if (session != null) {
            if (! session.client.equals(client)) {
                showAll(session);
                session.client = client;
                session.phase = Phase.LEAVING;
            }
        } else if (player.isDead() || player.isSleeping()) {
            player.sendMessage("You can't do that now");
            return;
        } else if (player.getPersistentDataContainer().has(originKey)) {
            player.sendMessage("You are still on your way back. Try again in a moment");
            return;
        } else {
            // Stored with the player, so that they can also be taken back if they leave or the server stops
            final Origin origin = Origin.of(player);
            player.getPersistentDataContainer().set(originKey, PersistentDataType.STRING, origin.toString());
            sessions.put(player.getUniqueId(), new Session(player, client, origin));
        }
        player.sendMessage("You are looking through " + cameras.getLabel(client) + ". Sneak to go back to where you were");
    }

    /**
     * Whether a player is looking through a camera, so that they are not really where they seem to be.
     */
    boolean isSpectating(Player player) {
        return sessions.containsKey(player.getUniqueId());
    }

    /**
     * Follow the cameras. Has to be invoked every tick.
     */
    void tick() {
        for (Session session: new ArrayList<>(sessions.values())) {
            try {
                update(session);
            } catch (RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, session.player.getName() + " can't look through a camera any more because of an error", e);
                stop(session, "You can't look through the camera any more because of an error");
            }
        }
    }

    private void update(Session session) {
        final Player player = session.player;
        final Location location = cameras.getLocation(session.client);
        if (location == null) {
            stop(session, "The camera is not shown any more");
            return;
        }
        session.ticks++;
        if (session.phase == Phase.LEAVING) {
            leave(session);
            session.phase = Phase.TRAVELLING;
            session.ticks = 0;
            player.leaveVehicle();
            player.teleportAsync(location).whenComplete((success, exception) -> {
                if (session.stopped) {
                    if ((exception == null) && success && player.isOnline()) {
                        // They were taken back before they got there
                        player.teleportAsync(session.origin.getLocation());
                    }
                    return;
                } else if ((exception != null) || (! success)) {
                    stop(session, "You could not be teleported to the camera");
                    return;
                }
                session.phase = Phase.ARRIVING;
                session.ticks = 0;
            });
            return;
        } else if (session.phase == Phase.TRAVELLING) {
            return;
        }
        if ((! player.getWorld().equals(location.getWorld())) || ((session.location != null) && (session.location.distanceSquared(location) > MAX_STEP * MAX_STEP))) {
            // Too far to follow it there: the player would lose sight of it
            session.phase = Phase.LEAVING;
            return;
        }
        if (session.phase == Phase.ARRIVING) {
            arrive(session, location);
            return;
        }
        if (player.getGameMode() != GameMode.SPECTATOR) {
            if (session.ticks < SETTLE_TICKS) {
                // Multiverse gives players the game mode of the world shortly after they enter it
                session.phase = Phase.ARRIVING;
            } else {
                // Someone chose another one, so keep that
                session.newMode = player.getGameMode();
                stop(session, null);
            }
            return;
        }
        if (! session.eye.isValid() || (! session.eye.getTrackedBy().contains(player))) {
            session.phase = Phase.LEAVING;
            return;
        } else if (! session.eye.equals(player.getSpectatorTarget())) {
            // They sneaked, or went to another player
            stop(session, null);
            return;
        }
        hideFrom(session);
        if (! location.equals(session.location)) {
            if (location.isChunkLoaded()) {
                session.eye.teleport(location);
                session.location = location;
            } else if (! session.loading) {
                session.loading = true;
                location.getWorld().getChunkAtAsync(location).whenComplete((chunk, exception) -> session.loading = false);
            }
        }
    }

    /**
     * Wait until the game of the player knows the entity, because otherwise it can't look through it.
     */
    private void arrive(Session session, Location location) {
        final Player player = session.player;
        if (session.ticks > MAX_WAIT) {
            stop(session, "You can't look through the camera now. Try again later");
            return;
        }
        if (player.getGameMode() != GameMode.SPECTATOR) {
            player.setGameMode(GameMode.SPECTATOR);
            if (player.getGameMode() != GameMode.SPECTATOR) {
                stop(session, "Another plugin does not allow you to be in spectator mode here");
                return;
            }
        }
        hideFrom(session);
        if ((session.eye == null) || (! session.eye.isValid())) {
            if (! location.isChunkLoaded()) {
                return;
            }
            session.eye = location.getWorld().spawn(location, ItemDisplay.class, display -> {
                // Without an item it can't be seen
                display.setPersistent(false);
                display.setVisibleByDefault(false);
                display.setTeleportDuration(Cameras.MOVE_TICKS);
                display.addScoreboardTag("worldpainter_camera");
            });
            session.location = location;
            player.showEntity(plugin, session.eye);
        } else if (session.eye.getTrackedBy().contains(player)) {
            player.setSpectatorTarget(session.eye);
            if (session.eye.equals(player.getSpectatorTarget())) {
                session.phase = Phase.WATCHING;
            }
        }
    }

    /** Let go of the entity. */
    private void leave(Session session) {
        if ((session.eye != null) && (session.player.getGameMode() == GameMode.SPECTATOR) && session.eye.equals(session.player.getSpectatorTarget())) {
            session.player.setSpectatorTarget(null);
        }
        if (session.eye != null) {
            session.eye.remove();
            session.eye = null;
        }
        session.location = null;
    }

    /** Hide what would be in front of their eyes: the marker of the camera, and the others who are looking through it. */
    private void hideFrom(Session session) {
        for (Entity entity: cameras.getMarker(session.client)) {
            if (session.hidden.add(entity)) {
                session.player.hideEntity(plugin, entity);
            }
        }
        for (Session other: sessions.values()) {
            if ((other != session) && other.client.equals(session.client) && session.hidden.add(other.player)) {
                session.player.hidePlayer(plugin, other.player);
            }
        }
    }

    private void showAll(Session session) {
        session.hidden.forEach(entity -> show(session.player, entity));
        session.hidden.clear();
        for (Session other: sessions.values()) {
            if (other.hidden.remove(session.player)) {
                show(other.player, session.player);
            }
        }
    }

    private void show(Player player, Entity entity) {
        if (entity instanceof Player other) {
            player.showPlayer(plugin, other);
        } else if (entity.isValid()) {
            player.showEntity(plugin, entity);
        }
    }

    /** Stop following the camera, and show everything again. */
    private void end(Session session) {
        session.stopped = true;
        leave(session);
        showAll(session);
        sessions.remove(session.player.getUniqueId());
    }

    private void stop(Session session, String message) {
        end(session);
        if (message != null) {
            session.player.sendMessage(message);
        }
        goBack(session.player, session.newMode);
    }

    /**
     * Take a player back to where they were.
     *
     * @param newMode The game mode to give them, or {@code null} for the one they had.
     */
    private void goBack(Player player, GameMode newMode) {
        final Origin origin = getOrigin(player);
        if (origin == null) {
            return;
        }
        player.teleportAsync(origin.getLocation()).whenComplete((success, exception) -> {
            if (! player.isOnline()) {
                // Will be done when they come back
                return;
            } else if ((exception != null) || (! success)) {
                // They might fall if they were given their old game mode here
                player.getPersistentDataContainer().remove(originKey);
                player.sendMessage("You could not be teleported back to where you were");
                return;
            }
            final GameMode mode = (newMode != null) ? newMode : origin.mode;
            restore(player, mode, origin.flying, 0);
        });
    }

    /** Repeated for a while, because of Multiverse. */
    private void restore(Player player, GameMode mode, boolean flying, int tick) {
        if (player.getGameMode() != mode) {
            player.setGameMode(mode);
            player.setFallDistance(0.0f);
            if (flying && player.getAllowFlight()) {
                player.setFlying(true);
            }
        }
        if (tick >= RESTORE_TICKS) {
            player.getPersistentDataContainer().remove(originKey);
        } else {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (player.isOnline()) {
                    restore(player, mode, flying, tick + 1);
                }
            }, 1);
        }
    }

    /**
     * Take everyone back immediately, because the plugin is being disabled or a world is about to be replaced.
     */
    void clear() {
        new ArrayList<>(sessions.values()).forEach(this::end);
        // Also those who are on their way back
        for (Player player: Bukkit.getOnlinePlayers()) {
            final Origin origin = getOrigin(player);
            if (origin != null) {
                player.teleport(origin.getLocation());
                player.setGameMode(origin.mode);
                if (origin.flying && player.getAllowFlight()) {
                    player.setFlying(true);
                }
                player.getPersistentDataContainer().remove(originKey);
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        final Session session = sessions.get(event.getPlayer().getUniqueId());
        if (session != null) {
            end(session);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        final Player player = event.getPlayer();
        if (player.getPersistentDataContainer().has(originKey)) {
            // They left, or the server crashed, while they were looking through a camera
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (player.isOnline()) {
                    goBack(player, null);
                }
            }, 1);
        }
    }

    private Origin getOrigin(Player player) {
        final String text = player.getPersistentDataContainer().get(originKey, PersistentDataType.STRING);
        return (text != null) ? Origin.parse(text) : null;
    }

    private final SyncPlugin plugin;
    private final Cameras cameras;
    private final NamespacedKey originKey;
    private final Map<UUID, Session> sessions = new HashMap<>();

    /** In blocks. Entities can be seen from at least this far away. */
    private static final double MAX_STEP = 30.0;
    /** In ticks. */
    private static final int MAX_WAIT = 200, SETTLE_TICKS = 40, RESTORE_TICKS = 20;

    private enum Phase {LEAVING, TRAVELLING, ARRIVING, WATCHING}

    private static final class Session {
        Session(Player player, String client, Origin origin) {
            this.player = player;
            this.origin = origin;
            this.client = client;
        }

        final Player player;
        final Origin origin;
        /** What the player can't see for now. */
        final Set<Entity> hidden = new HashSet<>();
        String client;
        Phase phase = Phase.LEAVING;
        /** What the player looks through, and where it is. */
        ItemDisplay eye;
        Location location;
        /** Since the player arrived. */
        int ticks;
        boolean loading, stopped;
        GameMode newMode;
    }

    /**
     * Where a player was, and how.
     */
    private record Origin(double x, double y, double z, float yaw, float pitch, GameMode mode, boolean flying, String world) {
        static Origin of(Player player) {
            final Location location = player.getLocation();
            return new Origin(location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch(), player.getGameMode(), player.isFlying(), location.getWorld().getName());
        }

        static Origin parse(String text) {
            final String[] parts = text.split(" ", 8);
            return new Origin(Double.parseDouble(parts[0]), Double.parseDouble(parts[1]), Double.parseDouble(parts[2]), Float.parseFloat(parts[3]), Float.parseFloat(parts[4]), GameMode.valueOf(parts[5]), Boolean.parseBoolean(parts[6]), parts[7]);
        }

        Location getLocation() {
            final World world = Bukkit.getWorld(this.world);
            return (world != null) ? new Location(world, x, y, z, yaw, pitch) : Bukkit.getWorlds().getFirst().getSpawnLocation();
        }

        @Override
        public String toString() {
            // The name of the world last, because it may contain spaces
            return String.join(" ", List.of(Double.toString(x), Double.toString(y), Double.toString(z), Float.toString(yaw), Float.toString(pitch), mode.name(), Boolean.toString(flying), world));
        }
    }
}
