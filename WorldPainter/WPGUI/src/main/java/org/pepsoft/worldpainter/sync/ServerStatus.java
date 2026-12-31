package org.pepsoft.worldpainter.sync;

import org.pepsoft.worldpainter.sync.SyncClient.SyncException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.Properties;
import java.util.Set;

/**
 * Whether a server with the WorldPainterSync plugin can be used, and if not, why.
 */
public final class ServerStatus {
    private ServerStatus(Problem problem, String description, Set<String> worlds, int playerCount, Properties properties) {
        this.problem = problem;
        this.description = description;
        this.worlds = worlds;
        this.playerCount = playerCount;
        this.properties = properties;
    }

    /**
     * Ask a server how it is doing. This can take a few seconds, so it should not be invoked on the event thread.
     */
    public static ServerStatus check(String address, String key) {
        try {
            final Properties status = new SyncClient(address, key, TIMEOUT).getStatus();
            // Not provided by older versions of the plugin, or if it is not allowed to
            final String players = status.getProperty("players");
            return new ServerStatus(null, "The server is running, and its worlds can be pulled.", new HashSet<>(SyncClient.getPullWorlds(status)), (players != null) ? Integer.parseInt(players) : -1, status);
        } catch (SyncException e) {
            logger.debug("Server not available", e);
            return new ServerStatus(e.problem, e.getMessage(), Set.of(), -1, null);
        } catch (RuntimeException e) {
            logger.warn("Unexpected answer from server", e);
            return new ServerStatus(Problem.OTHER, "The server sent an unexpected answer.", Set.of(), -1, null);
        }
    }

    public boolean isOnline() {
        return problem == null;
    }

    /**
     * Whether it might just have been a hiccup of the server or the network.
     */
    public boolean isTemporaryProblem() {
        return (problem != null) && (problem != Problem.WRONG_KEY) && (problem != Problem.OLD_PLUGIN);
    }

    public boolean hasWorld(String name) {
        return worlds.contains(name);
    }

    /**
     * Get a few words for the user.
     */
    public String getText() {
        if (problem != null) {
            return problem.text;
        }
        return (playerCount < 0) ? "Online" : (playerCount == 0) ? "Online, no players" : (playerCount == 1) ? "Online, 1 player" : ("Online, " + playerCount + " players");
    }

    /**
     * Get an explanation for the user, including what to do about it. May consist of several lines.
     */
    public String getDescription() {
        return description;
    }

    /**
     * Whether the address or the key has to be changed.
     */
    boolean isWrongServer() {
        return (problem == Problem.WRONG_KEY) || (problem == Problem.UNKNOWN_ADDRESS);
    }

    /**
     * Get everything that the server told, or {@code null} if there is a problem.
     */
    Properties getProperties() {
        return properties;
    }

    private final Problem problem;
    private final String description;
    private final Set<String> worlds;
    private final int playerCount;
    private final Properties properties;

    private static final int TIMEOUT = 5000;
    private static final Logger logger = LoggerFactory.getLogger(ServerStatus.class);

    enum Problem {
        OFFLINE("Offline"),
        UNKNOWN_ADDRESS("Address not found"),
        /** There is something at that address, but it does not (properly) answer. */
        NO_ANSWER("No answer from the plugin"),
        WRONG_KEY("Wrong key"),
        OLD_PLUGIN("Plugin too old"),
        OTHER("Plugin error");

        Problem(String text) {
            this.text = text;
        }

        final String text;
    }
}
