package org.pepsoft.worldpainter.threedeeview;

import org.pepsoft.worldpainter.sync.ServerView;
import org.pepsoft.worldpainter.sync.ServerView.Entity;
import org.pepsoft.worldpainter.sync.ServerView.Message;
import org.pepsoft.worldpainter.sync.ServerView.Position;
import org.pepsoft.worldpainter.threedeeview.PerspectiveRenderer.Camera;
import org.pepsoft.worldpainter.threedeeview.PerspectiveRenderer.Scene;

import javax.swing.*;
import javax.swing.text.AbstractDocument;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DocumentFilter;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.*;
import java.util.List;
import java.util.stream.Collectors;
import javax.swing.Timer;

import static org.pepsoft.util.GUIUtils.getUIScale;

/**
 * Paints the players and the other cameras on the server over a {@link PerspectiveView}, and the chat. This way the ground
 * doesn't have to be rendered again every time that a player moves. All methods have to be invoked on the event dispatch
 * thread, except where specified otherwise.
 */
final class ServerOverlay {
    ServerOverlay(JComponent view, PerspectiveRenderer renderer, ServerView serverView) {
        this.view = view;
        this.renderer = renderer;
        this.serverView = serverView;
        sharpenTimer.setRepeats(false);
        chatField.setVisible(false);
        chatField.putClientProperty("JTextField.placeholderText", "Say something on the server. Enter sends it, Esc closes this");
        ((AbstractDocument) chatField.getDocument()).setDocumentFilter(new DocumentFilter() {
            @Override
            public void insertString(FilterBypass bypass, int offset, String text, AttributeSet attributes) throws BadLocationException {
                replace(bypass, offset, 0, text, attributes);
            }

            @Override
            public void replace(FilterBypass bypass, int offset, int length, String text, AttributeSet attributes) throws BadLocationException {
                final int room = ServerView.MAX_MESSAGE_LENGTH - bypass.getDocument().getLength() + length;
                super.replace(bypass, offset, length, ((text != null) && (text.length() > room)) ? text.substring(0, Math.max(room, 0)) : text, attributes);
            }
        });
        chatField.addActionListener(e -> {
            final String text = chatField.getText().trim();
            chatField.setText("");
            closeChat();
            if (! text.isEmpty()) {
                serverView.say(text);
            }
        });
        chatField.addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                if ((! e.isTemporary()) && chatField.isVisible()) {
                    // Keep what was typed for the next time
                    hideChatField();
                }
            }
        });
        final InputMap inputMap = chatField.getInputMap();
        final ActionMap actionMap = chatField.getActionMap();
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "closeChat");
        actionMap.put("closeChat", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                chatField.setText("");
                closeChat();
            }
        });
        view.add(chatField);
    }

    /**
     * Stop, because the view is closed.
     */
    void stop() {
        timer.stop();
        sharpenTimer.stop();
        sprites.clear();
    }

    /**
     * There is something new to show.
     */
    void update() {
        repaintAll();
        if (view.isShowing()) {
            timer.start();
        }
    }

    /**
     * Set whether to show the chat, and not only the players and cameras.
     */
    void setChatShown(boolean chatShown) {
        this.chatShown = chatShown;
    }

    void openChat() {
        chatField.setVisible(true);
        chatField.requestFocusInWindow();
        view.repaint();
    }

    private void closeChat() {
        hideChatField();
        view.requestFocusInWindow();
    }

    private void hideChatField() {
        chatField.setVisible(false);
        view.repaint();
        timer.start();
    }

    private void tick() {
        final long now = System.nanoTime();
        final Set<String> moving = serverView.getEntities().stream().filter(entity -> entity.isMoving(now)).map(ServerOverlay::getKey).collect(Collectors.toSet());
        // One more time after they stopped
        moved.addAll(moving);
        if (! moved.isEmpty()) {
            repaintEntities(now, moved);
        }
        final List<Message> messages = serverView.getMessages();
        final boolean fading = (! messages.isEmpty()) && (now - messages.get(messages.size() - 1).time < SHOW_TIME + 1_000_000_000L);
        if (fading && (! chatArea.isEmpty())) {
            view.repaint(chatArea);
        }
        if (moved.isEmpty() && (! fading)) {
            timer.stop();
        }
        moved = moving;
    }

    private void sharpen() {
        final Set<String> keys = sprites.entrySet().stream().filter(entry -> ! entry.getValue().sharp).map(Map.Entry::getKey).collect(Collectors.toSet());
        if (! keys.isEmpty()) {
            repaintEntities(System.nanoTime(), keys);
        }
    }

    private void repaintAll() {
        // Those that are moving are repainted while they do. The rest only if they have appeared, disappeared or changed
        final long now = System.nanoTime();
        final Set<String> keys = new HashSet<>(paintedPositions.keySet());
        for (Entity entity: serverView.getEntities()) {
            final String key = getKey(entity);
            if (paintedPositions.get(key) == entity.getPosition(now)) {
                keys.remove(key);
            } else {
                keys.add(key);
            }
        }
        if (! keys.isEmpty()) {
            repaintEntities(now, keys);
        }
        final List<Message> messages = serverView.getMessages();
        final Message message = messages.isEmpty() ? null : messages.get(messages.size() - 1);
        if (message != lastMessage) {
            lastMessage = message;
            view.repaint(getLargestChatArea());
        }
    }

    /** Repaint only where some players and cameras were and where they are now. */
    private void repaintEntities(long now, Set<String> keys) {
        paintedAreas.forEach((key, areas) -> {
            if (keys.contains(key)) {
                areas.forEach(area -> view.repaint(area));
            }
        });
        if (lastCamera != null) {
            final Projection projection = new Projection(lastCamera, view.getWidth(), view.getHeight());
            for (Entity entity: serverView.getEntities()) {
                if (! keys.contains(getKey(entity))) {
                    continue;
                }
                final Position position = entity.getPosition(now);
                final Rectangle area = projection.getBounds(entity, position), label = getLabelArea(projection, entity, position, getLabel(entity, projection.getDistance(position)));
                if (area != null) {
                    view.repaint(area);
                }
                if (label != null) {
                    view.repaint(label);
                }
            }
        }
    }

    /**
     * Paint everything.
     *
     * @param scene  What is on the picture below it.
     * @param camera From where that was rendered.
     */
    void paint(Graphics2D g, Scene scene, Camera camera) {
        final Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            lastCamera = camera;
            paintEntities(g2, scene, camera);
            if (chatShown) {
                paintChat(g2);
            } else {
                chatArea.setBounds(0, 0, 0, 0);
            }
        } finally {
            g2.dispose();
        }
    }

    private void paintEntities(Graphics2D g2, Scene scene, Camera camera) {
        final List<Entity> entities = serverView.getEntities();
        final Rectangle screen = new Rectangle(0, 0, view.getWidth(), view.getHeight()), clip = (g2.getClipBounds() != null) ? g2.getClipBounds() : screen;
        // Remember what is still on the screen outside the part that is being painted now
        paintedAreas.values().forEach(areas -> areas.removeIf(clip::contains));
        paintedAreas.values().removeIf(List::isEmpty);
        paintedPositions.keySet().retainAll(paintedAreas.keySet());
        if (entities.isEmpty()) {
            sprites.clear();
            return;
        }
        final long now = System.nanoTime();
        final Projection projection = new Projection(camera, view.getWidth(), view.getHeight());
        final Map<Entity, Position> positions = new HashMap<>();
        entities.forEach(entity -> positions.put(entity, entity.getPosition(now)));
        final List<Entity> sorted = new ArrayList<>(entities);
        // The nearest ones on top
        sorted.sort(Comparator.comparingDouble((Entity entity) -> projection.getDistance(positions.get(entity))).reversed());
        final Map<String, Sprite> newSprites = new HashMap<>();
        for (Entity entity: sorted) {
            final String key = getKey(entity);
            final List<Rectangle> areas = new ArrayList<>(2);
            final Position position = positions.get(entity);
            final double distance = projection.getDistance(position);
            final Rectangle bounds = ((distance < scene.viewDistance) && (! projection.isInside(entity, position))) ? projection.getBounds(entity, position) : null;
            Sprite sprite = null;
            if ((bounds != null) && (bounds.height >= MIN_HEIGHT)) {
                sprite = sprites.get(key);
                final double swing = Math.min(entity.getSpeed(now) / WALKING_SPEED, 1.2) * Math.sin(now / 1e9 * Math.PI * 2 * STEPS_PER_SECOND);
                final BufferedImage skin = (entity.skin != null) ? Skins.get(entity.skin) : null;
                final boolean same = (sprite != null) && (sprite.skin == skin) && (sprite.scene == scene) && (sprite.camera == camera) && (sprite.position == position) && (swing == 0.0) && (! sprite.moving) && sprite.bounds.equals(bounds);
                final boolean sharpen = same && (! sprite.sharp) && (now - sprite.time > SHARPEN_DELAY * 1_000_000L) && clip.contains(bounds);
                if ((! same) || sharpen) {
                    sprite = new Sprite(scene, camera, position, skin, bounds, swing != 0.0, sharpen, now);
                    sprite.render(Figure.create(entity, position, skin, swing), projection);
                    if ((! sprite.sharp) && (! sprite.moving)) {
                        // Take more time for it when neither it nor the camera moves any more
                        sharpenTimer.restart();
                    }
                }
                newSprites.put(key, sprite);
                if (sprite.image != null) {
                    final Composite composite = g2.getComposite();
                    if (sprite.ghost) {
                        g2.setComposite(AlphaComposite.SrcOver.derive(0.5f));
                    }
                    g2.drawImage(sprite.image, sprite.area.x, sprite.area.y, sprite.area.width, sprite.area.height, null);
                    g2.setComposite(composite);
                }
                areas.add(bounds);
            }
            final String label = getLabel(entity, distance);
            final Rectangle area = getLabelArea(projection, entity, position, label);
            if (area != null) {
                paintLabel(g2, area, label, entity.camera ? new Color(entity.colour) : Color.WHITE, (sprite == null) || (sprite.image != null));
                areas.add(area.intersection(screen));
            }
            if (areas.stream().allMatch(clip::contains)) {
                paintedPositions.put(key, position);
            }
            paintedAreas.computeIfAbsent(key, k -> new ArrayList<>()).addAll(areas);
        }
        sprites = newSprites;
    }

    private static String getKey(Entity entity) {
        return entity.camera ? ("camera " + entity.name) : (entity.posture + " " + entity.name);
    }

    private static String getLabel(Entity entity, double distance) {
        return (distance < NEAR) ? entity.name : (entity.name + "  " + String.format("%,d", Math.round(distance)) + " m");
    }

    private Rectangle getLabelArea(Projection projection, Entity entity, Position position, String label) {
        final double[] point = projection.project(position.x, position.z, position.y + (entity.camera ? 0.6 : (((entity.posture == ServerView.Posture.LYING) ? 0.8 : 2.05) * position.scale)));
        if (point == null) {
            return null;
        }
        final FontMetrics metrics = view.getFontMetrics(getLabelFont());
        final int padding = Math.round(4 * getUIScale()), width = metrics.stringWidth(label) + padding * 2, height = metrics.getHeight() + padding / 2;
        final Rectangle area = new Rectangle((int) Math.round(point[0]) - width / 2, (int) Math.round(point[1]) - height, width, height);
        if (projection.getBounds(entity, position) != null) {
            // The figure can be seen, so make sure that the name can be, too
            area.x = Math.max(0, Math.min(area.x, view.getWidth() - width));
            area.y = Math.max(0, Math.min(area.y, view.getHeight() - height));
            return area;
        }
        return area.intersects(0, 0, view.getWidth(), view.getHeight()) ? area : null;
    }

    private Font getLabelFont() {
        return view.getFont().deriveFont(Font.BOLD);
    }

    private void paintLabel(Graphics2D g2, Rectangle area, String label, Color colour, boolean visible) {
        final Composite composite = g2.getComposite();
        if (! visible) {
            // It is behind something
            g2.setComposite(AlphaComposite.SrcOver.derive(0.6f));
        }
        g2.setColor(new Color(0x90000000, true));
        final int arc = Math.round(6 * getUIScale());
        g2.fillRoundRect(area.x, area.y, area.width, area.height, arc, arc);
        g2.setFont(getLabelFont());
        final FontMetrics metrics = g2.getFontMetrics();
        g2.setColor(colour);
        g2.drawString(label, area.x + (area.width - metrics.stringWidth(label)) / 2, area.y + (area.height - metrics.getHeight()) / 2 + metrics.getAscent());
        g2.setComposite(composite);
    }

    // Chat

    private Rectangle getLargestChatArea() {
        // To the right of the compass
        final float scale = getUIScale();
        final int x = Math.round(62 * scale), margin = Math.round(8 * scale), width = Math.min(Math.max(view.getWidth() / 2, Math.round(360 * scale)), view.getWidth() - x - margin), height = view.getHeight() / 2;
        return new Rectangle(x, view.getHeight() - margin - height, Math.max(width, 0), height);
    }

    private void paintChat(Graphics2D g2) {
        final Rectangle largest = getLargestChatArea();
        final boolean open = chatField.isVisible();
        int bottom = largest.y + largest.height;
        if (open) {
            final int height = chatField.getPreferredSize().height;
            final Rectangle fieldArea = new Rectangle(largest.x, bottom - height, largest.width, height);
            if (! fieldArea.equals(chatField.getBounds())) {
                chatField.setBounds(fieldArea);
            }
            bottom -= height + Math.round(4 * getUIScale());
        }
        g2.setFont(view.getFont());
        final FontMetrics metrics = g2.getFontMetrics();
        final int padding = Math.round(4 * getUIScale()), lineHeight = metrics.getHeight();
        final List<Message> messages = serverView.getMessages();
        final long now = System.nanoTime();
        int y = bottom;
        messages:
        for (int i = messages.size() - 1; i >= 0; i--) {
            final Message message = messages.get(i);
            final double left = (SHOW_TIME - (now - message.time)) / 1e9;
            if ((! open) && (left <= 0)) {
                break;
            }
            final float opacity = open ? 1.0f : (float) Math.min(left, 1.0);
            final List<String> lines = wrap(message.text, metrics, largest.width - padding * 2);
            for (int j = lines.size() - 1; j >= 0; j--) {
                if (y - lineHeight < largest.y) {
                    break messages;
                }
                y -= lineHeight;
                g2.setColor(new Color(0.0f, 0.0f, 0.0f, 0.55f * opacity));
                g2.fillRect(largest.x, y, largest.width, lineHeight);
                final Color colour = COLOURS.get(message.type);
                g2.setColor(new Color(colour.getRed(), colour.getGreen(), colour.getBlue(), Math.round(255 * opacity)));
                g2.drawString(lines.get(j), largest.x + padding, y + metrics.getAscent());
            }
        }
        chatArea.setBounds(largest.x, y, largest.width, bottom - y);
    }

    /** Divide a message into lines, between the words if possible. */
    static List<String> wrap(String text, FontMetrics metrics, int width) {
        final List<String> lines = new ArrayList<>();
        while (metrics.stringWidth(text) > width) {
            // Find how much fits
            int low = 1, high = text.length();
            while (low < high) {
                final int middle = (low + high + 1) >>> 1;
                if (metrics.stringWidth(text.substring(0, middle)) <= width) {
                    low = middle;
                } else {
                    high = middle - 1;
                }
            }
            final int space = text.lastIndexOf(' ', low);
            int end = (space > 0) ? space : low;
            if ((end < text.length()) && (end > 1) && Character.isLowSurrogate(text.charAt(end))) {
                end--;
            }
            lines.add(text.substring(0, end));
            text = text.substring(end).trim();
            if (text.isEmpty()) {
                return lines;
            }
        }
        lines.add(text);
        return lines;
    }

    private final JComponent view;
    private boolean chatShown = true;
    private final PerspectiveRenderer renderer;
    private final ServerView serverView;
    private final JTextField chatField = new JTextField() {
        @Override
        protected boolean processKeyBinding(KeyStroke keyStroke, KeyEvent event, int condition, boolean pressed) {
            // Keep everything that is typed from the shortcuts of the window, which would for example turn the tools on or off,
            // move the camera, or undo changes to the map
            return super.processKeyBinding(keyStroke, event, condition, pressed) || (condition == WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
        }
    };
    private final Timer timer = new Timer(FRAME_INTERVAL, e -> tick());
    private final Timer sharpenTimer = new Timer(SHARPEN_DELAY + 50, e -> sharpen());
    /** The pictures of the players and cameras that can be used again if nothing has changed. */
    private Map<String, Sprite> sprites = new HashMap<>();
    /** Where they were painted the last time. */
    private final Map<String, List<Rectangle>> paintedAreas = new HashMap<>();
    private final Map<String, Position> paintedPositions = new HashMap<>();
    private Message lastMessage;
    /** Who was moving the last time. */
    private Set<String> moved = new HashSet<>();
    private final Rectangle chatArea = new Rectangle();
    private Camera lastCamera;

    /** In milliseconds. */
    private static final int FRAME_INTERVAL = 30, SHARPEN_DELAY = 150;
    /** How long to show a message, in nanoseconds. */
    private static final long SHOW_TIME = 12_000_000_000L;
    /** Up to where to leave out the distance, in blocks. */
    private static final double NEAR = 20.0;
    /** In pixels. */
    private static final int MIN_HEIGHT = 3;
    private static final double WALKING_SPEED = 4.3, STEPS_PER_SECOND = 1.6;
    private static final int MAX_SAMPLES = 25000, MAX_SHARP_SAMPLES = 250000;
    private static final Map<Message.Type, Color> COLOURS = new EnumMap<>(Message.Type.class);
    static {
        COLOURS.put(Message.Type.CHAT, Color.WHITE);
        COLOURS.put(Message.Type.EVENT, new Color(0xffe680));
        COLOURS.put(Message.Type.WORLDPAINTER, new Color(0x8ad8ff));
        COLOURS.put(Message.Type.PROBLEM, new Color(0xff9a90));
    }

    /**
     * Determines where on the screen a location is.
     */
    static final class Projection {
        Projection(Camera camera, int width, int height) {
            this.camera = camera;
            this.width = width;
            this.height = height;
            focalLength = height / 2.0 / Math.tan(PerspectiveRenderer.FIELD_OF_VIEW / 2);
        }

        /**
         * @return The location on the screen, or {@code null} if it is behind the camera.
         */
        double[] project(double x, double y, double z) {
            final double dx = x - camera.x, dy = y - camera.y, dz = z - camera.z;
            final double depth = dx * camera.forwardX + dy * camera.forwardY + dz * camera.forwardZ;
            if (depth < 0.05) {
                return null;
            }
            return new double[] {width / 2.0 + (dx * camera.rightX + dy * camera.rightY) / depth * focalLength,
                    height / 2.0 - (dx * camera.upX + dy * camera.upY + dz * camera.upZ) / depth * focalLength};
        }

        double getDistance(Position position) {
            final double dx = position.x - camera.x, dy = position.z - camera.y, dz = position.y - camera.z;
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }

        /**
         * Whether the camera is inside a player in spectator mode, who can be anywhere and would hide everything else.
         */
        boolean isInside(Entity entity, Position position) {
            if (entity.posture != ServerView.Posture.SPECTATING) {
                return false;
            }
            final double dz = camera.z - position.y;
            return (Math.max(Math.abs(position.x - camera.x), Math.abs(position.z - camera.y)) < SIZE * position.scale) && (dz > -0.5 * position.scale) && (dz < 2.5 * position.scale);
        }

        /**
         * Get the part of the screen that a player or camera can be on, or {@code null} if it can't be seen.
         */
        Rectangle getBounds(Entity entity, Position position) {
            final double minZ = position.y - (entity.camera ? 1.2 : 0.3) * position.scale, maxZ = position.y + (entity.camera ? 1.2 : 2.1) * position.scale, size = SIZE * position.scale;
            double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
            int behind = 0;
            for (int i = 0; i < 8; i++) {
                final double[] point = project(position.x + (((i & 1) == 0) ? -size : size), position.z + (((i & 2) == 0) ? -size : size), ((i & 4) == 0) ? minZ : maxZ);
                if (point == null) {
                    behind++;
                    continue;
                }
                minX = Math.min(minX, point[0]);
                minY = Math.min(minY, point[1]);
                maxX = Math.max(maxX, point[0]);
                maxY = Math.max(maxY, point[1]);
            }
            if (behind == 8) {
                return null;
            } else if (behind > 0) {
                // Very near
                return new Rectangle(0, 0, width, height);
            }
            return getArea(minX, minY, maxX, maxY);
        }

        /** Get the part of an area that is on the screen, or {@code null} if there is none. */
        Rectangle getArea(double minX, double minY, double maxX, double maxY) {
            final int x = (int) Math.floor(Math.max(minX, 0)), y = (int) Math.floor(Math.max(minY, 0));
            final Rectangle area = new Rectangle(x, y, (int) Math.ceil(Math.min(maxX, width)) - x, (int) Math.ceil(Math.min(maxY, height)) - y);
            return area.isEmpty() ? null : area;
        }

        final Camera camera;
        final int width, height;
        final double focalLength;

        /** How far a figure can extend in each direction. */
        private static final double SIZE = 1.2;
    }

    /**
     * A picture of a player or camera, without the parts that are behind something else.
     */
    private final class Sprite {
        Sprite(Scene scene, Camera camera, Position position, BufferedImage skin, Rectangle bounds, boolean moving, boolean sharp, long now) {
            this.scene = scene;
            this.camera = camera;
            this.position = position;
            this.skin = skin;
            this.bounds = bounds;
            this.moving = moving;
            this.sharp = sharp;
            time = now;
        }

        void render(Figure figure, Projection projection) {
            ghost = figure.ghost;
            area = figure.prepare(projection);
            if (area == null) {
                return;
            }
            // If it is very large, use less than one sample for each pixel, and if it is small more
            final int maxSamples = sharp ? MAX_SHARP_SAMPLES : MAX_SAMPLES;
            final double size = (double) area.width * area.height, divisor = Math.max(1.0, Math.sqrt(size / maxSamples));
            final int width = Math.max((int) (area.width / divisor), 1), height = Math.max((int) (area.height / divisor), 1), samples = (size * 4 <= maxSamples) ? 2 : 1;
            final double scaleX = (double) area.width / width, scaleY = (double) area.height / height;
            // Looking for what is in front of it takes longer, so don't do that for every pixel of a large figure
            final double distance = projection.getDistance(position);
            final int cellSize = Math.max(1, (int) (projection.focalLength / Math.max(distance, 0.5) / CELLS_PER_BLOCK / scaleY));
            final int cellsX = width / cellSize + 1, cellsY = height / cellSize + 1;
            final byte[] cells = new byte[cellsX * cellsY];
            final double[] water = new double[cellsX * cellsY];
            final PerspectiveRenderer.Sight sight = renderer.new Sight(scene, camera, 1.0 / projection.focalLength);
            final BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            final int[] pixels = ((DataBufferInt) result.getRaster().getDataBuffer()).getData();
            final double[] hit = new double[1];
            boolean visible = false;
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int count = 0, red = 0, green = 0, blue = 0;
                    for (int sample = 0; sample < samples * samples; sample++) {
                        final double px = area.x + (x + (sample % samples + 0.5) / samples) * scaleX, py = area.y + (y + (sample / samples + 0.5) / samples) * scaleY;
                        final double sx = (px - projection.width / 2.0) / projection.focalLength, sy = (projection.height / 2.0 - py) / projection.focalLength;
                        double dx = camera.forwardX + sx * camera.rightX + sy * camera.upX, dy = camera.forwardY + sx * camera.rightY + sy * camera.upY, dz = camera.forwardZ + sy * camera.upZ;
                        final double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
                        dx /= length;
                        dy /= length;
                        dz /= length;
                        int colour = figure.trace(px, py, dx, dy, dz, hit);
                        if (colour == -1) {
                            continue;
                        }
                        final int cell = x / cellSize + y / cellSize * cellsX;
                        if (cells[cell] == 0) {
                            cells[cell] = sight.isBlocked(dx, dy, dz, hit[0]) ? BLOCKED : FREE;
                            water[cell] = sight.getWaterLength();
                        }
                        if (cells[cell] == BLOCKED) {
                            continue;
                        }
                        colour = sight.applyAir(colour, dz, hit[0], water[cell]);
                        count++;
                        red += (colour >> 16) & 0xff;
                        green += (colour >> 8) & 0xff;
                        blue += colour & 0xff;
                    }
                    if (count > 0) {
                        visible = true;
                        pixels[x + y * width] = ((255 * count / (samples * samples)) << 24) | ((red / count) << 16) | ((green / count) << 8) | (blue / count);
                    }
                }
            }
            image = visible ? result : null;
        }

        final Scene scene;
        final Camera camera;
        final Position position;
        final BufferedImage skin;
        final Rectangle bounds;
        final boolean moving, sharp;
        /** When it was created. */
        final long time;
        /** Where on the screen the image has to be painted. */
        Rectangle area;
        /** {@code null} if it is entirely behind something. */
        BufferedImage image;
        boolean ghost;

        private static final int CELLS_PER_BLOCK = 24;
        private static final byte FREE = 1, BLOCKED = 2;
    }
}
