package org.pepsoft.worldpainter.syncplugin;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;

/**
 * The connection with the part of the plugin that runs inside the Minecraft server. That connects to this program, to a
 * port that can only be reached from this computer, and proves with a token from a file that it may do so. See
 * {@code worldpaintersync.calx} for what they say to each other.
 */
final class Link {
    Link(Path folder, String version, int port, String bindAddress, String key, String overworldName, Logger logger) throws IOException {
        this.folder = folder;
        this.overworldName = overworldName;
        this.version = version;
        this.port = port;
        this.bindAddress = bindAddress;
        this.key = key;
        this.logger = logger;
        serverSocket = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        writePrivately(folder.resolve("link.txt"), serverSocket.getLocalPort() + " " + token);
        lastContact = System.nanoTime();
    }

    /**
     * Keep listening to the plugin, until there is no sign of it any more.
     */
    void run() throws IOException {
        // The Minecraft server may be restarting, in which case the plugin will connect again
        serverSocket.setSoTimeout(1000);
        while (System.nanoTime() - lastContact < TimeUnit.SECONDS.toNanos(MAX_SILENCE)) {
            try (Socket socket = serverSocket.accept()) {
                // Nothing arrives while the server is paused, which it is if nobody is on it, so there is no other limit
                socket.setSoTimeout(5000);
                if (! handle(socket)) {
                    return;
                }
            } catch (IOException e) {
                // It has disconnected, or nobody has connected yet
            } finally {
                disconnect();
            }
        }
        logger.info("The Minecraft server has stopped");
    }

    /**
     * @return Whether this program should go on.
     */
    private boolean handle(Socket socket) throws IOException {
        final BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        final String[] hello = Objects.requireNonNullElse(in.readLine(), "").split(" ", -1);
        if ((hello.length != 5) || (! hello[0].equals("hello")) || (! MessageDigest.isEqual(hello[1].getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8)))) {
            logger.warning("Something else than the plugin tried to connect");
            return true;
        }
        if (! (hello[2].equals(version) && hello[3].equals(Integer.toString(port)) && hello[4].equals(bindAddress))) {
            // The plugin will start the right version, or this one with the new settings
            logger.info("The plugin or its settings have changed");
            return false;
        }
        socket.setSoTimeout(0);
        synchronized (this) {
            out = socket.getOutputStream();
            lastContact = System.nanoTime();
        }
        send("key " + key);
        final Listener listener = this.listener;
        final Live live = this.live;
        boolean announced = false;
        String line;
        while ((line = in.readLine()) != null) {
            final String[] words = line.split(" ", 2);
            final String argument = (words.length == 2) ? words[1] : "";
            synchronized (this) {
                lastContact = System.nanoTime();
                switch (words[0]) {
                    case "worlds":
                        final Map<String, World> newWorlds = new LinkedHashMap<>();
                        for (String description: argument.split(" ")) {
                            final String[] parts = description.split(",");
                            final int minHeight = Integer.parseInt(parts[1]);
                            final World world = new World(parts[0], minHeight, minHeight + Integer.parseInt(parts[2]));
                            newWorlds.put(getName(world.id), world);
                        }
                        worlds = newWorlds;
                        break;
                    case "players":
                        players = Integer.parseInt(argument);
                        break;
                    case "settings":
                        final String[] settings = argument.split(" ", 5);
                        blocksPerTick = Math.clamp(Integer.parseInt(settings[0]), 1, 65536);
                        backupCount = Math.max(Integer.parseInt(settings[1]), 0);
                        showPlayers = settings[2].equals("true");
                        chat = settings[3].equals("true");
                        mergeWorlds = Set.of(new HashSet<>(Arrays.asList(settings[4].split("/"))).toArray(new String[0]));
                        break;
                    case "saved":
                        lastSaved = Math.max(lastSaved, Integer.parseInt(argument));
                        notifyAll();
                        break;
                    case "states":
                    case "who":
                        final String[] answer = argument.split(" ", 2);
                        complete(Integer.parseInt(answer[0]), (answer.length == 2) ? answer[1] : "");
                        break;
                    case "edited":
                        final String[] outcome = argument.split(" ", 2);
                        complete(Integer.parseInt(outcome[0]), outcome[1]);
                        break;
                    case "refused":
                        // What it was, its number if it has one, and why
                        final String[] refusal = argument.split(" ");
                        if (refusal[1].matches("\\d+")) {
                            final CompletableFuture<String> request = requests.remove(Integer.parseInt(refusal[1]));
                            if (request != null) {
                                request.completeExceptionally(new Refused("The server refused " + refusal[0] + " with error " + refusal[2], Integer.parseInt(refusal[2])));
                            }
                        } else {
                            logger.warning("The server refused " + argument);
                        }
                        break;
                }
            }
            if ((listener != null) && (! announced) && words[0].equals("worlds")) {
                announced = true;
                listener.connected();
                if (live != null) {
                    live.connected();
                }
            }
            if (live != null) {
                switch (words[0]) {
                    case "chat":
                        live.said(ChatLog.Type.CHAT, argument);
                        break;
                    case "event":
                        live.said(ChatLog.Type.EVENT, argument);
                        break;
                    case "died":
                        live.died(argument);
                        break;
                    case "at":
                        live.setPositions(argument);
                        break;
                    case "details":
                        live.setDetails(argument);
                        break;
                }
            }
            if ((listener != null) && (words[0].equals("changed") || words[0].equals("missed"))) {
                final String[] change = argument.split(" ", 2);
                if (words[0].equals("changed")) {
                    listener.changed(change[0], change[1]);
                } else {
                    listener.missed(change[0], Long.parseLong(change[1]));
                }
            }
        }
        return true;
    }

    private synchronized void disconnect() {
        if (out != null) {
            out = null;
            // Give the server the time to start again
            lastContact = System.nanoTime();
        }
        requests.values().forEach(request -> request.completeExceptionally(new IOException("The Minecraft server stopped")));
        requests.clear();
        notifyAll();
    }

    private void complete(int number, String answer) {
        final CompletableFuture<String> request = requests.remove(number);
        if (request != null) {
            request.complete(answer);
        }
    }

    /**
     * Ask the plugin for something that has an answer.
     *
     * @param arguments What comes after the number of the request.
     */
    private CompletableFuture<String> request(String command, String arguments) throws IOException {
        final CompletableFuture<String> request = new CompletableFuture<>();
        final int number;
        synchronized (this) {
            number = ++lastRequested;
            requests.put(number, request);
        }
        try {
            send(command + " " + number + arguments);
        } catch (IOException e) {
            requests.remove(number);
            throw e;
        }
        return request;
    }

    /**
     * Wait for an answer, for which the server must not be paused.
     */
    private <T> T await(CompletableFuture<T> request) throws IOException, InterruptedException {
        final long start = System.nanoTime();
        while (true) {
            keepAwake();
            try {
                return request.get(1, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(MAX_SAVE_TIME)) {
                    throw new IOException("The Minecraft server does not respond");
                }
            } catch (ExecutionException e) {
                throw (e.getCause() instanceof Refused refused) ? refused : new IOException(e.getCause());
            }
        }
    }

    /**
     * Find out which numbers the server uses for some blocks and biomes.
     *
     * @param names The names, after "b " for a block and "m " for a biome.
     * @return The numbers, which are -1 for what it doesn't know.
     */
    int[] resolve(List<String> names) throws IOException, InterruptedException {
        final Path file = folder.resolve("states.txt"), result = folder.resolve("states.txt.out");
        try {
            // Not with the line endings of Windows, because the plugin would see those as a part of the name
            Files.writeString(file, String.join("\n", names));
            await(request("states", " " + file.getFileName()));
            final int[] numbers = Files.readAllLines(result).stream().mapToInt(Integer::parseInt).toArray();
            if (numbers.length != names.size()) {
                throw new IOException("Expected " + names.size() + " blocks, but the server knows " + numbers.length);
            }
            return numbers;
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(result);
        }
    }

    /**
     * Have the server change something, if possible in one tick. It loads or creates the chunks that it needs. Has to be
     * followed by {@link #await(Edit)}.
     *
     * @param world The name that the server uses.
     * @param keep  Which edits to be able to undo.
     */
    Edit edit(String world, Rows rows, Keep keep) throws IOException {
        final Path file = folder.resolve("edit-" + UUID.randomUUID() + ".bin");
        Files.write(file, rows.toByteArray());
        try {
            return new Edit(file, request("edit", " " + world + " " + getBlocksPerTick() + " " + rows.getCount() + " " + keep.ordinal() + " " + file.getFileName()));
        } catch (IOException e) {
            Files.deleteIfExists(file);
            throw e;
        }
    }

    Outcome await(Edit edit) throws IOException, InterruptedException {
        final List<byte[]> undo = new ArrayList<>();
        try {
            final long[] numbers = Arrays.stream(await(edit.request).split(" ")).mapToLong(Long::parseLong).toArray();
            for (int i = 0; i < numbers[4]; i++) {
                undo.add(Files.readAllBytes(getUndoFile(edit.file, i)));
            }
            return new Outcome((numbers[0] == DONE) && (numbers[2] == 0) && (numbers[3] == 0), numbers[1], numbers[2] + numbers[3], undo);
        } finally {
            Files.deleteIfExists(edit.file);
            for (int i = 0; Files.deleteIfExists(getUndoFile(edit.file, i)); i++);
        }
    }

    private static Path getUndoFile(Path file, int number) {
        return file.resolveSibling(file.getFileName() + ".undo" + number);
    }

    /**
     * Get where the players are.
     *
     * @param world The name that the server uses.
     */
    List<Player> getPlayers(String world) throws IOException, InterruptedException {
        final List<Player> result = new ArrayList<>();
        for (String description: await(request("who", "")).split(" ")) {
            final String[] parts = description.split(",");
            if ((parts.length == 5) && parts[1].equals(world)) {
                final int p = parts[0].indexOf(':');
                result.add(new Player(new UUID(Long.parseUnsignedLong(parts[0].substring(0, p)), Long.parseUnsignedLong(parts[0].substring(p + 1))), Double.parseDouble(parts[2]), Double.parseDouble(parts[3]), Double.parseDouble(parts[4])));
            }
        }
        return result;
    }

    /**
     * Run a command on the console.
     */
    void run(String command) throws IOException {
        send("run " + command);
    }

    /**
     * Make sure that nothing falls off a wall in a world until {@link #unguard()}.
     *
     * @param x The coordinates of a chunk that exists.
     */
    void guard(String world, int x, int z) throws IOException {
        send("guard " + world + " " + x + " " + z);
    }

    void unguard() throws IOException {
        send("unguard");
    }

    /**
     * Ask to be told about all changes to a world.
     *
     * @param world The name that the server uses.
     */
    void watch(String world) throws IOException {
        send("watch " + world);
    }

    void setListener(Listener listener) {
        this.listener = listener;
    }

    void setLive(Live live) {
        this.live = live;
    }

    /**
     * Ask to be told where the players are for the next few seconds. Does nothing while the server is paused, because then
     * there are none.
     */
    void look() throws IOException {
        synchronized (this) {
            if (System.nanoTime() - lastLooked < TimeUnit.SECONDS.toNanos(3)) {
                return;
            }
            lastLooked = System.nanoTime();
        }
        send("look");
    }

    /**
     * Say something to all players and the console. It is shown that it comes from WorldPainter.
     */
    void say(String line) throws IOException {
        send("say " + line);
    }

    /**
     * Show a camera, or move it or change its name if it is shown already.
     *
     * @param world The name that the server uses.
     */
    void showCamera(int number, String world, CameraList.Camera camera) throws IOException {
        send("camera " + number + " " + world + " " + camera.x() + " " + camera.y() + " " + camera.z() + " " + camera.yaw() + " " + camera.pitch() + " " + camera.colour() + " " + camera.label());
    }

    void hideCamera(int number) throws IOException {
        send("hide " + number);
    }

    synchronized boolean mayShowPlayers() {
        return showPlayers;
    }

    synchronized boolean mayChat() {
        return chat;
    }

    synchronized Set<String> getMergeWorlds() {
        return mergeWorlds;
    }

    synchronized int getBackupCount() {
        return backupCount;
    }

    /**
     * Get how many blocks may be changed per tick.
     */
    private synchronized int getBlocksPerTick() {
        return (players > 0) ? blocksPerTick : 65536;
    }

    private void send(String line) throws IOException {
        final OutputStream out;
        synchronized (this) {
            out = this.out;
        }
        if (out == null) {
            throw new IOException("The Minecraft server is not connected");
        }
        synchronized (sendLock) {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    /**
     * Have the server save everything, and wait until it has.
     */
    synchronized void save() throws IOException, SyncException, InterruptedException {
        final int number = ++lastRequested;
        keepAwake();
        send("save " + number);
        final long start = System.nanoTime();
        while (lastSaved < number) {
            if (out == null) {
                throw new SyncException("The Minecraft server stopped while it was saving the world.");
            }
            final long time = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start);
            keepAwake();
            if (time >= MAX_SAVE_TIME) {
                throw new SyncException("The Minecraft server takes too long to save the world.");
            }
            wait(500);
        }
    }

    /**
     * Make sure that the server doesn't stop the game because nobody is on it, since it doesn't answer or change anything
     * then. This has to be invoked regularly while waiting for it.
     */
    private synchronized void keepAwake() throws IOException {
        final long time = System.nanoTime();
        if ((players <= 0) && (time - lastWoken > TimeUnit.SECONDS.toNanos(isPaused() ? 2 : 30))) {
            lastWoken = time;
            send("wake");
        }
    }

    /**
     * Whether the server has stopped the game because nobody is on it.
     */
    synchronized boolean isPaused() {
        return (System.nanoTime() - lastContact) > TimeUnit.SECONDS.toNanos(3);
    }

    synchronized boolean isConnected() {
        return (out != null) && (! worlds.isEmpty());
    }

    /**
     * Get the worlds, by the name they have in WorldPainter.
     */
    synchronized Map<String, World> getWorlds() {
        return new LinkedHashMap<>(worlds);
    }

    /**
     * @return The number of players, or -1 if it is not known.
     */
    synchronized int getPlayers() {
        return players;
    }

    /**
     * Get a name for a world that can also be used for a file. The first one is called what its folder is called, like on
     * other servers.
     */
    private String getName(String id) {
        if (id.equals("minecraft:overworld")) {
            return overworldName;
        }
        return (id.startsWith("minecraft:") ? id.substring(10) : id).replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    /**
     * Write a file that others on this computer can't read.
     */
    static void writePrivately(Path file, String contents) throws IOException {
        final Path newFile = file.resolveSibling(file.getFileName() + ".new");
        Files.deleteIfExists(newFile);
        try {
            Files.createFile(newFile, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } catch (UnsupportedOperationException e) {
            // Windows
            Files.createFile(newFile);
        }
        Files.writeString(newFile, contents);
        Files.move(newFile, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private final Path folder;
    /** By number, what the plugin has been asked and has not answered yet. */
    private final Map<Integer, CompletableFuture<String>> requests = new ConcurrentHashMap<>();
    private volatile Listener listener;
    private volatile Live live;
    private boolean showPlayers, chat;
    private long lastLooked = System.nanoTime() - TimeUnit.HOURS.toNanos(1);
    private Set<String> mergeWorlds = Set.of();
    /** When the server was last told not to pause. */
    private long lastWoken = System.nanoTime() - TimeUnit.HOURS.toNanos(1);
    private int blocksPerTick = 4096, backupCount = 3;
    private final String version, bindAddress, key, overworldName, token = Helper.createKey();
    private final int port;
    private final Logger logger;
    private final ServerSocket serverSocket;
    private final Object sendLock = new Object();
    private OutputStream out;
    private Map<String, World> worlds = Map.of();
    private int players = -1, lastRequested, lastSaved;
    private long lastContact;

    /** In seconds. */
    private static final int MAX_SILENCE = 60, MAX_SAVE_TIME = 300;
    private static final int DONE = 2;

    enum Keep {NOTHING, IF_FAILED, ALWAYS}

    /**
     * An edit that the server is working on.
     */
    record Edit(Path file, CompletableFuture<String> request) {}

    /**
     * What an edit has done.
     *
     * @param succeeded Whether everything was as expected.
     * @param changed   How many blocks and other things were changed.
     * @param problems  How many were not, because they were not as expected or because it was not possible.
     * @param undo      What undoes it, if that was asked for, the last change first.
     */
    record Outcome(boolean succeeded, long changed, long problems, List<byte[]> undo) {}

    record Player(UUID id, double x, double y, double z) {}

    static final class Refused extends IOException {
        private Refused(String message, int code) {
            super(message);
            this.code = code;
        }

        final int code;
    }

    /**
     * Is told what happens on the server. All methods are invoked on the thread that reads the connection, so they must not
     * wait for anything.
     */
    interface Listener {
        /**
         * The plugin has connected, perhaps not for the first time, and has told which worlds there are.
         */
        void connected() throws IOException;

        /**
         * @param world  The name that the server uses.
         * @param chunks See {@code look()} in {@code worldpaintersync.calx}.
         */
        void changed(String world, String chunks);

        /**
         * @param count How many changes were not reported, or -1 if the world has been closed.
         */
        void missed(String world, long count);
    }

    /**
     * @param id The name that the server uses, such as {@code minecraft:overworld}.
     */
    record World(String id, int minHeight, int maxHeight) {
        /** Whether it has a landscape that WorldPainter can show. */
        boolean canBePulled() {
            return ! (id.equals("minecraft:the_nether") || id.equals("minecraft:the_end"));
        }
    }
}
