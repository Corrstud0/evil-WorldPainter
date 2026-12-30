package org.pepsoft.worldpainter.syncplugin;

import github.scarsz.discordsrv.DiscordSRV;
import github.scarsz.discordsrv.api.ListenerPriority;
import github.scarsz.discordsrv.api.Subscribe;
import github.scarsz.discordsrv.api.events.DiscordGuildMessagePostBroadcastEvent;
import github.scarsz.discordsrv.dependencies.jda.api.JDA;
import github.scarsz.discordsrv.dependencies.jda.api.Permission;
import github.scarsz.discordsrv.dependencies.jda.api.entities.MessageEmbed;
import github.scarsz.discordsrv.dependencies.jda.api.entities.TextChannel;
import github.scarsz.discordsrv.dependencies.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import github.scarsz.discordsrv.util.DiscordUtil;
import github.scarsz.discordsrv.util.WebhookUtil;

import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Passes on chat messages from and to Discord by means of the plugin DiscordSRV. This class may only be used if that is
 * installed. It is public because DiscordSRV has to be able to invoke it.
 */
public final class DiscordChat {
    /**
     * @param listener Is told what is said in Discord, the way it is shown to the players. May be invoked on any thread.
     */
    DiscordChat(Consumer<String> listener) {
        this.listener = listener;
    }

    void connect() {
        DiscordSRV.api.subscribe(this);
    }

    void disconnect() {
        DiscordSRV.api.unsubscribe(this);
    }

    /**
     * Something from Discord was shown to the players. DiscordSRV has already filtered and formatted it.
     */
    @Subscribe(priority = ListenerPriority.MONITOR)
    public void onMessage(DiscordGuildMessagePostBroadcastEvent event) {
        final String channel = event.getChannel();
        // With some chat plugins there are other channels too, which may be private
        if ((channel == null) || channel.equalsIgnoreCase(getGameChannel())) {
            listener.accept(PlainTextComponentSerializer.plainText().serialize(event.getMessage()));
        }
    }

    /**
     * Say something in the Discord channel of the chat. The settings of DiscordSRV for what players say apply to this too.
     *
     * @param name The name that the user has chosen. May be empty.
     */
    void say(String name, String text) {
        final TextChannel channel = getTextChannel();
        if ((channel == null) || (! DiscordSRV.config().getBoolean("DiscordChatChannelMinecraftToDiscord"))
                || (text.startsWith(DiscordSRV.config().getString("DiscordChatChannelPrefixRequiredToProcessMessage")) == DiscordSRV.config().getBoolean("DiscordChatChannelPrefixActsAsBlacklist"))) {
            return;
        }
        // A zero width space prevents that it is a mention
        final String message = DiscordSRV.config().getBoolean("DiscordChatChannelTranslateMentions") ? DiscordUtil.convertMentionsFromNames(text, channel.getGuild()) : text.replace("@", "@\u200b");
        if (DiscordSRV.config().getBoolean("Experiment_WebhookChatMessageDelivery") && DiscordUtil.checkPermission(channel, Permission.MANAGE_WEBHOOKS)) {
            final String filtered = filter(message);
            if (! filtered.isBlank()) {
                WebhookUtil.deliverMessage(channel, name.isEmpty() ? "WorldPainter" : (name + " (WorldPainter)"), null, filtered, (MessageEmbed) null);
            }
        } else {
            // This ignores empty messages
            DiscordUtil.queueMessage(channel, filter("**[WorldPainter]** " + (name.isEmpty() ? "" : (DiscordUtil.escapeMarkdown(name) + " » ")) + message));
        }
    }

    /**
     * Get what to tell the user about the connection.
     */
    String getStatus() {
        final TextChannel channel = getTextChannel();
        return (channel != null) ? ("connected to #" + channel.getName()) : "DiscordSRV is not connected to Discord, or has no channel for the chat";
    }

    private static String getGameChannel() {
        return DiscordSRV.getPlugin().getOptionalChannel("global");
    }

    private static TextChannel getTextChannel() {
        final JDA jda = DiscordSRV.getPlugin().getJda();
        return ((jda != null) && (jda.getStatus() == JDA.Status.CONNECTED)) ? DiscordSRV.getPlugin().getDestinationTextChannelForGameChannelName(getGameChannel()) : null;
    }

    /**
     * Apply the filters for what players say from the configuration of DiscordSRV.
     */
    private static String filter(String message) {
        final Map<Pattern, String> filters = DiscordSRV.getPlugin().getGameRegexes();
        synchronized (filters) {
            for (Map.Entry<Pattern, String> entry: filters.entrySet()) {
                message = entry.getKey().matcher(message).replaceAll(entry.getValue());
                if (message.isBlank()) {
                    return "";
                }
            }
        }
        return message;
    }

    private final Consumer<String> listener;
}
