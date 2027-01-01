package org.pepsoft.worldpainter.syncplugin;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;

import org.pepsoft.worldpainter.syncplugin.ChatLog.Type;

import java.util.Properties;
import java.util.logging.Level;

/**
 * Remembers the latest chat messages so that WorldPainter can show them, and says what is typed in WorldPainter.
 *
 * <p>Only what the console sees is passed on: messages that another plugin has cancelled, or that it only shows to some of
 * the players, are not.
 */
final class Chat implements Listener {
    Chat(SyncPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        if (event.viewers().contains(Bukkit.getConsoleSender())) {
            // The way it is shown to others, which may include a rank
            add(Type.CHAT, event.renderer().render(event.getPlayer(), event.getPlayer().displayName(), event.message(), Bukkit.getConsoleSender()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        add(Type.EVENT, event.joinMessage());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        add(Type.EVENT, event.quitMessage());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        add(Type.EVENT, event.deathMessage());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onAdvancement(PlayerAdvancementDoneEvent event) {
        add(Type.EVENT, event.message());
    }

    @EventHandler
    public void onPluginEnable(PluginEnableEvent event) {
        if (event.getPlugin().getName().equals(DISCORD_PLUGIN)) {
            connectDiscord();
        }
    }

    @EventHandler
    public void onPluginDisable(PluginDisableEvent event) {
        if (event.getPlugin().getName().equals(DISCORD_PLUGIN)) {
            disconnectDiscord();
        }
    }

    /**
     * Exchange messages with Discord too, if DiscordSRV is running.
     */
    void connectDiscord() {
        if ((discord != null) || (! Bukkit.getPluginManager().isPluginEnabled(DISCORD_PLUGIN))) {
            return;
        }
        try {
            final DiscordChat newDiscord = new DiscordChat(text -> {
                if (isDiscordEnabled()) {
                    log.add(Type.CHAT, text);
                }
            });
            newDiscord.connect();
            discord = newDiscord;
        } catch (RuntimeException | LinkageError e) {
            plugin.getLogger().log(Level.WARNING, "This version of DiscordSRV is not supported, so the chat of WorldPainter is not connected to Discord", e);
        }
    }

    void disconnectDiscord() {
        if (discord != null) {
            try {
                discord.disconnect();
            } catch (RuntimeException | LinkageError e) {
                plugin.getLogger().log(Level.WARNING, "Could not disconnect from DiscordSRV", e);
            }
            discord = null;
        }
    }

    /**
     * Get what to tell the user about the connection with Discord, or {@code null} if DiscordSRV is not installed.
     */
    String getDiscordStatus() {
        final DiscordChat discord = this.discord;
        if (discord == null) {
            return null;
        } else if (! isDiscordEnabled()) {
            return "turned off in config.yml";
        }
        try {
            return discord.getStatus();
        } catch (RuntimeException | LinkageError e) {
            return "this version of DiscordSRV is not supported (" + e + ")";
        }
    }

    private boolean isDiscordEnabled() {
        return plugin.getConfig().getBoolean("chat", true) && plugin.getConfig().getBoolean("discord", true);
    }

    private void sayInDiscord(String name, String text) {
        final DiscordChat discord = this.discord;
        if ((discord == null) || (! isDiscordEnabled())) {
            return;
        }
        try {
            discord.say(name, text);
        } catch (RuntimeException | LinkageError e) {
            plugin.getLogger().log(Level.WARNING, "Could not pass on a message from WorldPainter to DiscordSRV", e);
        }
    }

    private void add(Type type, Component message) {
        if (message != null) {
            log.add(type, PlainTextComponentSerializer.plainText().serialize(message));
        }
    }

    /**
     * Report what has been said. May be invoked on any thread.
     *
     * @param position What the previous response contained, or an empty string to get the latest messages.
     */
    void describe(String position, Properties response) {
        if (plugin.getConfig().getBoolean("chat", true)) {
            log.describe(position, response);
        }
    }

    /**
     * Say something to everyone on the server. It is always shown that it comes from WorldPainter, so that nobody can be
     * mistaken for a player. It is never executed as a command. May be invoked on any thread.
     *
     * @param name The name that the user has chosen. May be empty.
     */
    void say(String name, String text) throws SyncException {
        if (! plugin.getConfig().getBoolean("chat", true)) {
            throw new SyncException("The chat is turned off for WorldPainter in the config.yml of the plugin.");
        }
        name = CameraList.cleanName(name);
        text = log.check(text);
        final String sender = name, said = text;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> sayInDiscord(sender, said));
        final String line = name.isEmpty() ? text : ("<" + name + "> " + text);
        final Component message = Component.text(ChatLog.PREFIX, TextColor.color(ChatLog.COLOUR)).append(Component.text(line, NamedTextColor.WHITE));
        Bukkit.getScheduler().runTask(plugin, () -> {
            // To all players and the console
            Bukkit.getServer().sendMessage(message);
            log.add(Type.WORLDPAINTER, ChatLog.PREFIX + line);
        });
    }

    private final SyncPlugin plugin;
    private final ChatLog log = new ChatLog();
    /** {@code null} if DiscordSRV is not running. */
    private volatile DiscordChat discord;

    private static final String DISCORD_PLUGIN = "DiscordSRV";
}
