package org.pepsoft.worldpainter.syncplugin;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Random;
import java.util.logging.Level;
import java.util.stream.Collectors;

/**
 * Receives maps from WorldPainter and replaces worlds with them, or merges changes into them, while the server is running.
 */
public final class SyncPlugin extends JavaPlugin {
    @Override
    public void onLoad() {
        swapper = new WorldSwapper(this);
        // Before any plugin gets the chance to load the world
        swapper.recover();
        swapper.deleteOldUploads();
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        selections = new Selections(this);
        tracker = new ChangeTracker(this);
        cameras = new Cameras(this);
        spectators = new Spectators(this, cameras);
        players = new Players(this);
        chat = new Chat(this);
        getServer().getPluginManager().registerEvents(selections, this);
        getServer().getPluginManager().registerEvents(tracker, this);
        getServer().getPluginManager().registerEvents(chat, this);
        getServer().getPluginManager().registerEvents(spectators, this);
        chat.connectDiscord();
        getServer().getScheduler().runTaskTimer(this, tracker::tick, 1, 1);
        getServer().getScheduler().runTaskTimer(this, cameras::tick, 2, 2);
        getServer().getScheduler().runTaskTimer(this, spectators::tick, 1, 1);
        getServer().getScheduler().runTaskTimer(this, players::tick, 2, 2);
        getServer().getScheduler().runTaskTimerAsynchronously(this, tracker::save, 6000, 6000);
        start();
    }

    @Override
    public void onDisable() {
        stop();
        if (spectators != null) {
            spectators.clear();
        }
        if (cameras != null) {
            cameras.clear();
        }
        if (tracker != null) {
            tracker.save();
        }
        if (chat != null) {
            chat.disconnectDiscord();
        }
    }

    @Override
    public ChunkGenerator getDefaultWorldGenerator(String worldName, String id) {
        return new VoidGenerator();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        // These have commands of their own because they have their own permission
        final String action = command.getName().equals("wpcamera") ? "camera" : command.getName().equals("wpspectate") ? "spectate" : ((args.length > 0) ? args[0] : "status");
        switch (action) {
            case "status":
                sender.sendMessage((syncServer != null) ? ("Listening for WorldPainter on port " + getConfig().getInt("port")) : "Not listening for WorldPainter; see the server log");
                sender.sendMessage("Can be pulled: " + Bukkit.getWorlds().stream().filter(Worlds::canBePulled).map(World::getName).collect(Collectors.joining(", ")));
                sender.sendMessage("Can be changed (from config.yml): " + String.join(", ", getWorlds()));
                final String missingWorlds = getWorlds().stream().filter(name -> Bukkit.getWorld(name) == null).collect(Collectors.joining(", "));
                if (! missingWorlds.isEmpty()) {
                    sender.sendMessage("In config.yml, but not loaded on the server: " + missingWorlds + ". Check the name, or load it with /mv load <name>");
                }
                final String discordStatus = chat.getDiscordStatus();
                if (discordStatus != null) {
                    sender.sendMessage("Chat with Discord: " + discordStatus);
                }
                sender.sendMessage("Last sync: " + swapper.getStatus().message());
                return true;
            case "key":
                if (sender instanceof ConsoleCommandSender) {
                    sender.sendMessage("Key to enter in WorldPainter: " + getConfig().getString("key"));
                } else {
                    sender.sendMessage("For safety the key is only shown on the server console, and in plugins/WorldPainterSync/config.yml");
                }
                return true;
            case "reload":
                if (swapper.getStatus().isBusy()) {
                    sender.sendMessage("A sync is in progress; try again later");
                    return true;
                }
                stop();
                reloadConfig();
                start();
                sender.sendMessage("Reloaded");
                return true;
            case "camera":
                if (sender instanceof Player player) {
                    cameras.teleport(player, getCameraName(command, args));
                } else {
                    sender.sendMessage(cameras.getLabels().isEmpty() ? "No WorldPainter camera is shown now" : ("Only players can be teleported to a camera. These are shown now: " + String.join(", ", cameras.getLabels())));
                }
                return true;
            case "spectate":
                if (sender instanceof Player player) {
                    spectators.toggle(player, getCameraName(command, args));
                } else {
                    sender.sendMessage("Only players can look through a camera");
                }
                return true;
            case "wand":
                if (sender instanceof Player player) {
                    player.getInventory().addItem(selections.createWand());
                    sender.sendMessage("Left click a block with the golden axe for position 1, and right click one for position 2");
                } else {
                    sender.sendMessage("Only players can use the wand. Type: wpsync pos1 <x> <z> <world>");
                }
                return true;
            case "pos1":
            case "pos2":
                return setCorner(sender, action.equals("pos1"), args);
            case "area":
            case "clear":
                final String world = (args.length > 1) ? String.join(" ", Arrays.copyOfRange(args, 1, args.length)) : ((sender instanceof Player player) ? player.getWorld().getName() : null);
                if (world == null) {
                    sender.sendMessage("Type: wpsync " + action + " <world>");
                } else if (action.equals("clear")) {
                    sender.sendMessage(selections.clear(world) ? ("The area in " + world + " is no longer selected") : ("No area was selected in " + world));
                } else {
                    final Area area = selections.get(world);
                    sender.sendMessage((area != null) ? ("Selected in " + world + ": " + area.getDescription()) : ("No area is selected in " + world + ". Use /wpsync wand, or /wpsync pos1 and /wpsync pos2"));
                }
                return true;
            default:
                return false;
        }
    }

    /**
     * Select one of the corners of an area: where the player is, or at the specified coordinates.
     */
    private boolean setCorner(CommandSender sender, boolean first, String[] args) {
        final Player player = (sender instanceof Player) ? (Player) sender : null;
        if (args.length == 2) {
            return false;
        }
        final String world = (args.length > 3) ? String.join(" ", Arrays.copyOfRange(args, 3, args.length)) : ((player != null) ? player.getWorld().getName() : null);
        if ((world == null) || (getServer().getWorld(world) == null) || ((args.length < 3) && (player == null))) {
            sender.sendMessage((world == null) ? "Type: wpsync pos1 <x> <z> <world>" : ("There is no world named " + world));
            return true;
        }
        final int x, z;
        try {
            x = (args.length > 2) ? Integer.parseInt(args[1]) : player.getLocation().getBlockX();
            z = (args.length > 2) ? Integer.parseInt(args[2]) : player.getLocation().getBlockZ();
        } catch (NumberFormatException e) {
            return false;
        }
        if (Math.max(Math.abs((long) x), Math.abs((long) z)) > 30000000) {
            return false;
        }
        sender.sendMessage(selections.setCorner(world, first, x, z));
        return true;
    }

    /**
     * Get what was typed after /wpcamera, /wpspectate, /wpsync camera or /wpsync spectate. A name may contain spaces.
     */
    private static String getCameraName(Command command, String[] args) {
        final int start = command.getName().equals("wpsync") ? 1 : 0;
        return (args.length > start) ? String.join(" ", Arrays.copyOfRange(args, start, args.length)) : "";
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if ((! command.getName().equals("wpsync")) || ((args.length > 1) && (args[0].equals("camera") || args[0].equals("spectate")))) {
            // Only the last word can be completed, also if the name consists of several
            final String typed = getCameraName(command, args);
            final int start = typed.lastIndexOf(' ') + 1;
            return cameras.getLabels().stream().filter(label -> label.regionMatches(true, 0, typed, 0, typed.length())).map(label -> label.substring(start)).toList();
        }
        return (args.length == 1) ? ACTIONS.stream().filter(action -> action.startsWith(args[0])).toList() : List.of();
    }

    Selections getSelections() {
        return selections;
    }

    Cameras getCameras() {
        return cameras;
    }

    Spectators getSpectators() {
        return spectators;
    }

    Players getPlayers() {
        return players;
    }

    Chat getChat() {
        return chat;
    }

    ChangeTracker getTracker() {
        return tracker;
    }

    List<String> getWorlds() {
        return getConfig().getStringList("worlds");
    }

    private void start() {
        String key = getConfig().getString("key", "").trim();
        if (key.isEmpty()) {
            final byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            key = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            getConfig().set("key", key);
            saveConfig();
            getLogger().info("Generated a key. Type \"wpsync key\" on this console to see it, and enter it in WorldPainter");
        } else if (key.length() < 20) {
            getLogger().severe("The key in config.yml is too short to be safe. Clear it to have a new one generated. Not listening for WorldPainter");
            return;
        }
        try {
            syncServer = new SyncServer(this, swapper, key);
            getLogger().info("Listening for WorldPainter on port " + getConfig().getInt("port"));
        } catch (IOException | IllegalArgumentException e) {
            getLogger().log(Level.SEVERE, "Could not listen on port " + getConfig().getInt("port") + "; is it already in use?", e);
        }
    }

    private void stop() {
        if (syncServer != null) {
            syncServer.close();
            syncServer = null;
        }
    }

    private WorldSwapper swapper;
    private Selections selections;
    private ChangeTracker tracker;
    private Cameras cameras;
    private Spectators spectators;
    private Players players;
    private Chat chat;
    private SyncServer syncServer;

    private static final List<String> ACTIONS = List.of("status", "wand", "pos1", "pos2", "area", "clear", "camera", "spectate", "key", "reload");

    /**
     * Generates nothing, so that the map is surrounded by void.
     */
    private static final class VoidGenerator extends ChunkGenerator {
        @Override
        public Location getFixedSpawnLocation(World world, Random random) {
            return new Location(world, 0.5, 65, 0.5);
        }
    }
}
