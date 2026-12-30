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

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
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
                    add(Type.CHAT, text);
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
            add(type, PlainTextComponentSerializer.plainText().serialize(message));
        }
    }

    private synchronized void add(Type type, String text) {
        text = clean(text);
        if (text.isEmpty()) {
            return;
        }
        if (messages.size() >= MAX_MESSAGES) {
            messages.removeFirst();
        }
        messages.addLast(new Message(++lastId, type, shorten(text, MAX_SHOWN_LENGTH)));
    }

    /**
     * Report what has been said. May be invoked on any thread.
     *
     * @param position What the previous response contained, or an empty string to get the latest messages.
     */
    synchronized void describe(String position, Properties response) {
        if (! plugin.getConfig().getBoolean("chat", true)) {
            return;
        }
        final int p = position.indexOf('.');
        long after = -1;
        if ((p != -1) && position.substring(0, p).equals(session)) {
            try {
                after = Long.parseLong(position.substring(p + 1));
            } catch (NumberFormatException e) {
                // Send everything
            }
        }
        final long first = after;
        final List<Message> newMessages = messages.stream().filter(message -> message.id > first).toList();
        for (int i = 0; i < newMessages.size(); i++) {
            response.setProperty("message." + i, newMessages.get(i).type.name() + " " + newMessages.get(i).text);
        }
        response.setProperty("messages", Integer.toString(newMessages.size()));
        response.setProperty("chat", session + "." + lastId);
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
        name = Cameras.cleanName(name);
        text = clean(text);
        if (text.isEmpty()) {
            throw new SyncException("There is nothing to say.");
        } else if (text.startsWith("/")) {
            throw new SyncException("Commands can't be used from WorldPainter.");
        } else if (text.length() > MAX_LENGTH) {
            throw new SyncException("The message is too long.");
        }
        synchronized (this) {
            final long now = System.nanoTime();
            while ((! times.isEmpty()) && (now - times.peekFirst() > PERIOD)) {
                times.removeFirst();
            }
            if (times.size() >= MAX_MESSAGES_PER_PERIOD) {
                throw new SyncException("Too many messages; wait a few seconds.");
            }
            times.addLast(now);
        }
        final String sender = name, said = text;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> sayInDiscord(sender, said));
        final String line = name.isEmpty() ? text : ("<" + name + "> " + text);
        final Component message = Component.text(PREFIX, COLOUR).append(Component.text(line, NamedTextColor.WHITE));
        Bukkit.getScheduler().runTask(plugin, () -> {
            // To all players and the console
            Bukkit.getServer().sendMessage(message);
            add(Type.WORLDPAINTER, PREFIX + line);
        });
    }

    /**
     * Leave out line breaks, formatting codes, and everything that can change the order of the text around it.
     */
    private static String clean(String text) {
        return text.replaceAll("\u00a7.?|[\\p{Cc}\u2028-\u202e\u2066-\u2069]", " ").replaceAll(" +", " ").strip();
    }

    private static String shorten(String text, int length) {
        return (text.length() > length) ? (text.substring(0, Character.isHighSurrogate(text.charAt(length - 1)) ? (length - 1) : length) + "...") : text;
    }

    private final SyncPlugin plugin;
    /** The last one is the latest. */
    private final Deque<Message> messages = new ArrayDeque<>();
    /** When the latest messages were sent from WorldPainter. */
    private final Deque<Long> times = new ArrayDeque<>();
    /** Different every time the server starts, because then the numbers start over. */
    private final String session = UUID.randomUUID().toString();
    private long lastId;
    /** {@code null} if DiscordSRV is not running. */
    private volatile DiscordChat discord;

    private static final int MAX_MESSAGES = 50, MAX_LENGTH = 256, MAX_SHOWN_LENGTH = 500, MAX_MESSAGES_PER_PERIOD = 10;
    /** In nanoseconds. */
    private static final long PERIOD = TimeUnit.SECONDS.toNanos(10);
    private static final String PREFIX = "[WorldPainter] ", DISCORD_PLUGIN = "DiscordSRV";
    private static final TextColor COLOUR = TextColor.color(0x55c8ff);

    private enum Type {CHAT, EVENT, WORLDPAINTER}

    private record Message(long id, Type type, String text) {}
}
