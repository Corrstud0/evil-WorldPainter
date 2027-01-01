package org.pepsoft.worldpainter.syncplugin;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Remembers the latest chat messages so that WorldPainter can show them, and checks what is typed in WorldPainter. Does not
 * depend on the kind of server, and may be used on any thread.
 */
final class ChatLog {
    synchronized void add(Type type, String text) {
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
     * Report what has been said.
     *
     * @param position What the previous response contained, or an empty string to get the latest messages.
     */
    synchronized void describe(String position, Properties response) {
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
     * Check whether something may be said from WorldPainter.
     *
     * @return The text without anything that doesn't belong in it.
     */
    String check(String text) throws SyncException {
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
        return text;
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

    /** The last one is the latest. */
    private final Deque<Message> messages = new ArrayDeque<>();
    /** When the latest messages were sent from WorldPainter. */
    private final Deque<Long> times = new ArrayDeque<>();
    /** Different every time the server starts, because then the numbers start over. */
    private final String session = UUID.randomUUID().toString();
    private long lastId;

    /** What is shown before everything that is said from WorldPainter, so that nobody can be mistaken for a player. */
    static final String PREFIX = "[WorldPainter] ";
    static final int COLOUR = 0x55c8ff;
    private static final int MAX_MESSAGES = 50, MAX_LENGTH = 256, MAX_SHOWN_LENGTH = 500, MAX_MESSAGES_PER_PERIOD = 10;
    /** In nanoseconds. */
    private static final long PERIOD = TimeUnit.SECONDS.toNanos(10);

    enum Type {CHAT, EVENT, WORLDPAINTER}

    private record Message(long id, Type type, String text) {}
}
