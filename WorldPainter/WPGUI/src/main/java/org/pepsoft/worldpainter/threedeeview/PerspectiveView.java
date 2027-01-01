package org.pepsoft.worldpainter.threedeeview;

import org.pepsoft.util.DesktopUtils;
import org.pepsoft.worldpainter.Compass;
import org.pepsoft.worldpainter.ColourScheme;
import org.pepsoft.worldpainter.Configuration;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Overlay;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.biomeschemes.CustomBiomeManager;
import org.pepsoft.worldpainter.brushes.Brush;
import org.pepsoft.worldpainter.layers.Layer;
import org.pepsoft.worldpainter.operations.*;
import org.pepsoft.worldpainter.tools.Eyedropper;
import org.pepsoft.worldpainter.selection.CopySelectionOperation;
import org.pepsoft.worldpainter.sync.CameraSender;
import org.pepsoft.worldpainter.sync.Builds;
import org.pepsoft.worldpainter.sync.ExistingMap;
import org.pepsoft.worldpainter.sync.ServerView;
import org.pepsoft.worldpainter.threedeeview.PerspectiveRenderer.Camera;
import org.pepsoft.worldpainter.threedeeview.PerspectiveRenderer.Scene;
import org.pepsoft.worldpainter.threedeeview.Tile3DRenderer.LayerVisibilityMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.Timer;
import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.Line2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.beans.PropertyChangeListener;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.util.List;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static java.awt.event.KeyEvent.*;
import static org.pepsoft.minecraft.Material.WATER;
import static org.pepsoft.util.GUIUtils.getUIScale;
import static org.pepsoft.worldpainter.Constants.*;
import static org.pepsoft.worldpainter.threedeeview.Tile3DRenderer.LayerVisibilityMode.*;

/**
 * A perspective view of a dimension with a camera that can be moved freely. Rendering and preparing the terrain happen
 * on background threads, which run while the component is displayable.
 */
class PerspectiveView extends JComponent implements Dimension.Listener, Tile.Listener {
    /**
     * @param memoryShare Which part to use of the memory that is available for 3D views, because there may be more of them.
     */
    PerspectiveView(Dimension dimension, ColourScheme colourScheme, CustomBiomeManager customBiomeManager, LayerVisibilityMode layerVisibility, Set<Layer> hiddenLayers, double memoryShare) {
        this.dimension = dimension;
        this.colourScheme = TextureColourScheme.create(colourScheme);
        this.customBiomeManager = customBiomeManager;
        this.layerVisibility = layerVisibility;
        this.hiddenLayers = (hiddenLayers != null) ? new HashSet<>(hiddenLayers) : new HashSet<>();
        // A ceiling is rendered as if it were a floor, and then displayed upside down
        upsideDown = dimension.getAnchor().invert;
        switch (dimension.getAnchor().dim) {
            case DIM_NETHER:
                skyColour = 0x200808;
                horizonColour = 0x3a1210;
                break;
            case DIM_END:
                skyColour = 0x0c0a12;
                horizonColour = 0x1c1826;
                break;
            default:
                skyColour = 0x7caaff;
                horizonColour = 0xc0d8ff;
                break;
        }
        palette = new BlockPalette(this.colourScheme);
        waterColour = colourScheme.getColour(WATER);
        renderer = new PerspectiveRenderer(palette, waterColour, skyColour, horizonColour);

        final Configuration config = Configuration.getInstance();
        final int viewDistance = Math.min((config != null) ? config.getThreeDeeViewDistance() : 2000, getMaxViewDistance(memoryShare));
        tileRadius = Math.max(3, (viewDistance + TILE_SIZE / 2) / TILE_SIZE);
        detailRadius = Math.min(tileRadius, getMaxDetailRadius(memoryShare));
        // Trees and other objects can take up much more memory than the terrain, so only show them closer by. They can
        // extend into the next tile, which therefore has to have all details
        objectRadius = Math.max(Math.min(Math.min(Math.max(MIN_OBJECT_RADIUS, tileRadius / 2), MAX_OBJECT_RADIUS), (detailRadius < tileRadius) ? (detailRadius - 1) : tileRadius), 1);
        maxObjectMemory = (long) (Runtime.getRuntime().maxMemory() / 6 * memoryShare);
        scene = new Scene(0, 0, 0, new TerrainTile[0], dimension.getMinHeight(), tileRadius * TILE_SIZE);

        cavePreview = createCavePreview();
        loadSettings();

        setOpaque(true);
        setFocusable(true);
        addMouseListener(mouseHandler);
        addMouseMotionListener(mouseHandler);
        addMouseWheelListener(mouseHandler);
        addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (MOVEMENT_KEYS.contains(e.getKeyCode()) && (! e.isControlDown()) && (! e.isAltDown())) {
                    if (pressedKeys.isEmpty()) {
                        lastMove = System.nanoTime();
                    }
                    pressedKeys.add(e.getKeyCode());
                    e.consume();
                    // The renderer moves the camera for every frame, until the keys are released
                    requestRender();
                }
                fast = e.isShiftDown();
            }

            @Override
            public void keyReleased(KeyEvent e) {
                pressedKeys.remove(e.getKeyCode());
                fast = e.isShiftDown();
            }
        });
        addFocusListener(new FocusAdapter() {
            @Override
            public void focusLost(FocusEvent e) {
                pressedKeys.clear();
                mouseHandler.stop();
                stopTool();
            }
        });
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                requestRender();
            }
        });
        moveTo(0, 0);
    }

    /**
     * Get the number of tiles around the camera that can be shown with all details without using more than about an eighth
     * of the memory.
     */
    private static int getMaxDetailRadius(double memoryShare) {
        final double maxTiles = Runtime.getRuntime().maxMemory() * memoryShare / 8 / BYTES_PER_TILE;
        return Math.max(3, Math.min((int) ((Math.sqrt(maxTiles) - 1) / 2), MAX_DETAIL_RADIUS));
    }

    /**
     * Get the largest view distance in blocks for which there is enough memory.
     */
    static int getMaxViewDistance(double memoryShare) {
        // The tiles in the distance may use about a tenth of the memory
        final double middleSize = getMaxDetailRadius(memoryShare) * 4 + 1;
        final double maxTiles = Math.max(Runtime.getRuntime().maxMemory() * memoryShare / 10.0 - middleSize * middleSize * BYTES_PER_MIDDLE_TILE, 0) / BYTES_PER_FAR_TILE;
        return Math.max((int) ((Math.sqrt(maxTiles) - 1) / 2), getMaxDetailRadius(memoryShare)) * TILE_SIZE;
    }

    /**
     * Get the distance in blocks up to which trees and other objects are shown.
     */
    int getObjectDistance() {
        return objectRadius * TILE_SIZE;
    }

    /**
     * Apply the settings from the configuration that can be changed while the view is open.
     */
    void loadSettings() {
        final Configuration config = Configuration.getInstance();
        if (config != null) {
            orbiting = config.isThreeDeeOrbiting();
            renderer.setTextures(config.isThreeDeeTextures());
            renderer.setShadows(config.isThreeDeeShadows());
            quality = config.getThreeDeeQuality();
            graphicsCard = config.isThreeDeeGraphicsCard();
            showBlockName = config.isThreeDeeBlockName();
            showBlockLocation = config.isThreeDeeBlockLocation();
        }
        requestRender();
    }

    /**
     * Get the world, or {@code null} if this is not the surface of it. May be invoked on any thread.
     */
    World2 getServerWorld() {
        return dimension.getAnchor().equals(Dimension.Anchor.NORMAL_DETAIL) ? dimension.getWorld() : null;
    }

    /**
     * Show the players, cameras and chat of the server.
     */
    void setServerView(ServerView serverView) {
        serverOverlay = new ServerOverlay(this, renderer, serverView);
        serverOverlay.setChatShown(active);
    }

    /**
     * Set whether this is the view that the user is working in, if there is another one next to it. What only has to be shown
     * once is shown there.
     */
    void setActive(boolean active) {
        if (active != this.active) {
            this.active = active;
            if (serverOverlay != null) {
                serverOverlay.setChatShown(active);
            }
            repaint();
        }
    }

    /**
     * There is something new to show from the server.
     */
    void updateServerView() {
        if (serverOverlay != null) {
            serverOverlay.update();
        }
    }

    void openChat() {
        if (serverOverlay != null) {
            serverOverlay.openChat();
        }
    }

    /**
     * Get the location and direction of the camera for showing it on a server. May be invoked on any thread.
     *
     * @return The camera, or {@code null} if this is not the surface of the world.
     */
    CameraSender.Camera getServerCamera() {
        if (! dimension.getAnchor().equals(Dimension.Anchor.NORMAL_DETAIL)) {
            return null;
        }
        final Camera camera = this.camera;
        return new CameraSender.Camera(dimension.getWorld(), camera.x, camera.z, camera.y, Math.IEEEremainder(Math.toDegrees(camera.yaw) + 180.0, 360.0), -Math.toDegrees(camera.pitch));
    }

    /**
     * Look at the same thing as another view.
     */
    void copyCamera(PerspectiveView view) {
        synchronized (cameraLock) {
            final Camera camera = view.camera;
            setCamera(camera.x, camera.y, camera.z, camera.yaw, camera.pitch);
        }
    }

    /**
     * Look at the same thing as another view, but from the other side.
     */
    void copyCameraFromOtherSide(PerspectiveView view) {
        final Camera camera = view.camera;
        if ((camera.pitch > MAX_OTHER_SIDE_PITCH) || (camera.z < dimension.getIntHeightAt((int) Math.floor(camera.x), (int) Math.floor(camera.y), dimension.getMinHeight()))) {
            // It is looking at the horizon, or is in a cave
            setCameraPosition(view.getCameraPosition());
        } else {
            double distance = view.getPivot(view.getWidth() / 2, view.getHeight() / 2)[3];
            if (distance >= DEFAULT_DISTANCE * 4) {
                // Nothing may have been loaded yet
                distance = DEFAULT_DISTANCE;
            }
            synchronized (cameraLock) {
                setCamera(camera.x + camera.forwardX * distance * 2, camera.y + camera.forwardY * distance * 2, camera.z, camera.yaw + Math.PI, camera.pitch);
            }
        }
    }

    /**
     * Get the location (X, Y and Z) and direction (yaw and pitch in radians) of the camera.
     */
    double[] getCameraPosition() {
        final Camera camera = this.camera;
        return new double[] {camera.x, camera.y, camera.z, camera.yaw, camera.pitch};
    }

    /**
     * Put the camera back at a position where it was before, which may have been in a cave.
     */
    void setCameraPosition(double[] position) {
        synchronized (cameraLock) {
            setCamera(position[0], position[1], position[2], position[3], position[4]);
            if ((position[2] < camera.z) && (Math.floor(position[0]) == Math.floor(camera.x)) && (Math.floor(position[1]) == Math.floor(camera.y))) {
                // It was below the ground, about which nothing is known yet if it is somewhere else
                camera = new Camera(camera.x, camera.y, position[2], camera.yaw, camera.pitch);
                requestRender();
            }
        }
    }

    /**
     * Look at a location, from the current direction, but always from above.
     */
    void moveTo(int x, int y) {
        synchronized (cameraLock) {
            final double distance = DEFAULT_DISTANCE;
            final int z = dimension.getIntHeightAt(x, y, dimension.getMinHeight());
            final Camera direction = new Camera(0, 0, 0, camera.yaw, Math.min(camera.pitch, Math.toRadians(-25)));
            setCamera(x + 0.5 - direction.forwardX * distance, y + 0.5 - direction.forwardY * distance, z + 1 - direction.forwardZ * distance, direction.yaw, direction.pitch);
        }
    }

    /**
     * Get the location that the camera is looking at.
     */
    Point getFocusPoint() {
        final double[] pivot = getPivot(getWidth() / 2, getHeight() / 2);
        return new Point((int) Math.floor(pivot[0]), (int) Math.floor(pivot[1]));
    }

    /**
     * Turn the camera around the location that it is looking at.
     */
    void rotate(double yaw) {
        synchronized (cameraLock) {
            orbit(getPivot(getWidth() / 2, getHeight() / 2), yaw, 0.0);
        }
    }

    /**
     * Move towards (or away from) the centre of the view.
     */
    void zoom(double steps) {
        synchronized (cameraLock) {
            zoom(getWidth() / 2, getHeight() / 2, steps);
        }
    }

    /**
     * Restore the default angle and distance, keeping the same location in view.
     */
    void reset() {
        synchronized (cameraLock) {
            final Point focusPoint = getFocusPoint();
            camera = new Camera(camera.x, camera.y, camera.z, DEFAULT_YAW, DEFAULT_PITCH);
            moveTo(focusPoint.x, focusPoint.y);
        }
    }

    void setLayerVisibility(LayerVisibilityMode layerVisibility) {
        if (layerVisibility != this.layerVisibility) {
            this.layerVisibility = layerVisibility;
            refresh();
        }
    }

    void setHiddenLayers(Set<Layer> hiddenLayers) {
        final Set<Layer> newHiddenLayers = (hiddenLayers != null) ? new HashSet<>(hiddenLayers) : new HashSet<>();
        if (! newHiddenLayers.equals(this.hiddenLayers)) {
            this.hiddenLayers = newHiddenLayers;
            if (layerVisibility == SYNC) {
                refresh();
            }
        }
    }

    /**
     * Update all tiles. The current ones stay visible until they have been replaced.
     */
    void refresh() {
        findMissingObjects();
        synchronized (lock) {
            // The settings of the layers may have been changed
            cavePreview = createCavePreview();
            settingsVersion++;
            buildingTiles.clear();
            editedTiles.clear();
            staleTiles.addAll(loadedTiles.keySet());
            nextTiles.clear();
            forgetIncompleteObjects(new HashSet<>(incompleteObjects));
            staleObjects.addAll(loadedObjects.keySet());
            staleObjects.addAll(loadingObjects);
            tilesChanged = true;
            lock.notifyAll();
        }
        requestSceneUpdate();
    }

    /**
     * Show what has changed on some tiles, which may include what is known about the server.
     */
    void refresh(Set<Point> tiles) {
        findMissingObjects();
        synchronized (lock) {
            // What is around it stays valid
            settingsVersion++;
            forgetIncompleteObjects(tiles);
            for (Point coords: tiles) {
                buildingTiles.remove(coords);
                if (loadedTiles.containsKey(coords) || loadingTiles.contains(coords)) {
                    editedTiles.remove(coords);
                    staleTiles.add(coords);
                }
                if (loadedObjects.containsKey(coords) || loadingObjects.contains(coords)) {
                    staleObjects.add(coords);
                }
            }
            nextTiles.clear();
            tilesChanged = true;
            lock.notifyAll();
        }
        requestSceneUpdate();
    }

    /**
     * Show what has been moved, copied or deleted, or that it was undone.
     */
    private void updateBuilds() {
        final Builds newBuilds = Builds.get(dimension);
        if (newBuilds != builds) {
            final Set<Point> tiles = newBuilds.getChangedTiles(builds);
            builds = newBuilds;
            refresh(tiles);
        }
    }

    /**
     * Render the current view in high quality.
     */
    BufferedImage renderImage(int width, int height) {
        final BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        renderer.render(scene, camera, null, null, ((DataBufferInt) result.getRaster().getDataBuffer()).getData(), width, height, 3, () -> false);
        if (upsideDown) {
            final BufferedImage flipped = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            final Graphics2D g2 = flipped.createGraphics();
            try {
                g2.drawImage(result, 0, height, width, -height, null);
            } finally {
                g2.dispose();
            }
            return flipped;
        }
        return result;
    }

    // Tools

    /**
     * Use the left and right mouse buttons for the tool that is selected in the main window, instead of for the camera.
     *
     * @param tools Provides the tool, or {@code null} to use them for the camera.
     */
    void setTools(Tools tools) {
        stopTool();
        mouseHandler.stop();
        this.tools = tools;
        updateTool();
        setCursor(getNormalCursor());
        requestRender();
        repaint();
    }

    /**
     * Turn the build that the user has picked up.
     *
     * @return Whether there is one.
     */
    boolean turnBuild(int turns) {
        return (tools != null) && (tool instanceof EditBuilds) && ((EditBuilds) tool).turn(turns);
    }

    /**
     * Check which tool and brush are selected. They can change at any time.
     */
    void updateTool() {
        final Operation newTool = (tools != null) ? tools.getTool() : null;
        if (newTool != tool) {
            final Operation previousTool = tool;
            tool = newTool;
            preview = null;
            brush = null;
            brushHighlight = null;
            hoverLocation = null;
            if (previousTool instanceof PreviewOperation) {
                ((PreviewOperation) previousTool).removePreviewListener(previewListener);
            }
            if (newTool instanceof PreviewOperation) {
                ((PreviewOperation) newTool).addPreviewListener(previewListener);
            }
            if (tools != null) {
                tools.toolChanged();
            }
            requestRender();
            repaint();
        }
        final Brush newBrush = (newTool instanceof BrushOperation) ? ((BrushOperation) newTool).getBrush() : null;
        if ((newBrush != brush) || ((newBrush != null) && (newBrush.getRadius() != brushRadius))) {
            brush = newBrush;
            brushRadius = (newBrush != null) ? newBrush.getRadius() : 0;
            brushHighlight = (newBrush != null) ? Highlight.of(newBrush) : null;
            requestRender();
        }
    }

    /** Whether a tool can be used here. The others need their own preview, which only exists for the map. */
    private static boolean isSupported(Operation tool) {
        return (tool instanceof MouseOrTabletOperation) && (! (tool instanceof Text)) && (! (tool instanceof CopySelectionOperation));
    }

    private void startTool(MouseEvent e) {
        if (activeTool != null) {
            // Another button while already using it
            return;
        }
        updateTool();
        if (! isSupported(tool)) {
            DesktopUtils.beep();
            repaint();
            return;
        }
        // While the ground is moving, keep looking at how it was. Otherwise it would be moving towards the camera
        toolScene = scene;
        if ((tool instanceof PreviewOperation) && (toolScene != null)) {
            // It may not know the exact location yet
            final Location location = getLocation(toolScene, e.getPoint());
            hoverLocation = location;
            ((PreviewOperation) tool).hover(location, (location != null) ? location.height : null);
        }
        activeTool = (MouseOrTabletOperation) tool;
        toolButton = e.getButton();
        boolean active = false;
        try {
            active = activeTool.start(this, () -> {
                final Point mouse = this.mouse;
                final Scene toolScene = this.toolScene;
                return ((mouse != null) && (toolScene != null)) ? getLocation(toolScene, mouse) : null;
            }, SwingUtilities.isRightMouseButton(e) || e.isAltDown() || e.isAltGraphDown(), e.isControlDown() || e.isMetaDown(), e.isShiftDown());
        } finally {
            if (! active) {
                activeTool = null;
                toolScene = null;
            }
        }
    }

    private void stopTool() {
        if (activeTool != null) {
            final MouseOrTabletOperation previousTool = activeTool;
            activeTool = null;
            toolScene = null;
            previousTool.interrupt();
            requestRender();
        }
    }

    private void setMouse(Point mouse) {
        this.mouse = mouse;
        updateTool();
        if ((mouse == null) && (hoverLocation != null)) {
            hoverLocation = null;
            if (tool instanceof PreviewOperation) {
                ((PreviewOperation) tool).hover(null);
            }
        }
        requestRender();
    }

    /**
     * Find the column that is at a location in the view.
     *
     * @return Its location in world coordinates, or {@code null} if there is no ground there.
     */
    private Location getLocation(Scene scene, Point location) {
        final int x = location.x, y = upsideDown ? (getHeight() - 1 - location.y) : location.y;
        final Camera camera = this.camera;
        final double distance = renderer.getDistance(scene, camera, x, y, Math.max(getWidth(), 1), Math.max(getHeight(), 1)) + PerspectiveRenderer.HIGHLIGHT_OFFSET;
        if (distance == Double.POSITIVE_INFINITY) {
            return null;
        }
        final double[] direction = getDirection(camera, x, y);
        return new Location((int) Math.floor(camera.x + direction[0] * distance), (int) Math.floor(camera.y + direction[1] * distance), (int) Math.floor(camera.z + direction[2] * distance));
    }

    /**
     * Get what should be highlighted in the next frame. This is determined for every frame, because the camera and the
     * ground can move while the mouse doesn't.
     */
    private Highlight getHighlight() {
        final Operation tool = this.tool;
        if ((tools == null) || (tool == null)) {
            return null;
        }
        final Highlight brushHighlight = this.brushHighlight;
        final Point mouse = mouseHandler.isLooking() ? null : this.mouse;
        final Scene toolScene = this.toolScene;
        final Location location = ((mouse != null) && ((brushHighlight != null) || (tool instanceof PreviewOperation))) ? getLocation((toolScene != null) ? toolScene : scene, mouse) : null;
        if (tool instanceof PreviewOperation) {
            if ((mouse != null) && (! Objects.equals(location, hoverLocation))) {
                hoverLocation = location;
                SwingUtilities.invokeLater(() -> {
                    if ((this.tool == tool) && (this.mouse != null)) {
                        ((PreviewOperation) tool).hover(location, (location != null) ? location.height : null);
                    }
                });
            }
            if ((preview != null) || (brushHighlight == null)) {
                return isSymmetric(tool) ? copyForSymmetry(preview) : preview;
            }
        }
        if ((location == null) || (brushHighlight == null)) {
            return null;
        }
        final Highlight highlight = brushHighlight.move(location.x, location.y);
        return isSymmetric(tool) ? copyForSymmetry(highlight) : highlight;
    }

    /** Get the mirrors to show, or {@code null} for none. As on the map, only if the tool can be used with them. */
    private Symmetry.Lines getSymmetryLines() {
        final Operation tool = this.tool;
        return ((tools != null) && ((tool == null) || (tool instanceof SetSymmetry) || isSymmetric(tool))) ? Symmetry.getInstance().getLines() : null;
    }

    private static boolean isSymmetric(Operation tool) {
        return (tool instanceof MouseOrTabletOperation) && ((MouseOrTabletOperation) tool).isSymmetrySupported();
    }

    private static Highlight copyForSymmetry(Highlight highlight) {
        return (highlight != null) ? highlight.copy(Symmetry.getInstance().getTurns()) : null;
    }

    private Cursor getNormalCursor() {
        return (tools != null) ? Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR) : null;
    }

    // JComponent

    /**
     * Set whether everything that has been loaded should be kept while the view is moved to another window, instead of loading
     * it again there.
     */
    void setMoving(boolean moving) {
        if (moving) {
            // It won't be told when the mouse button is released
            stopTool();
            mouseHandler.stop();
        }
        this.moving = moving;
    }

    @Override
    public void addNotify() {
        super.addNotify();
        if (moving) {
            return;
        }
        Skins.addListener(skinsListener);
        Symmetry.getInstance().addListener(symmetryListener);
        updateSkins();
        dimension.addDimensionListener(this);
        builds = Builds.get(dimension);
        dimension.addPropertyChangeListener(Dimension.PROPERTY_MANAGED_ATTRIBUTES, buildsListener);
        dimension.getTiles().forEach(tile -> tile.addListener(this));
        synchronized (lock) {
            final int session = ++currentSession;
            startThread("3D View Renderer", () -> renderFrames(session));
            startThread("3D View Scene", () -> updateScenes(session));
            for (int i = 0; i < LOADER_THREADS; i++) {
                startThread("3D View Loader " + (i + 1), () -> loadTiles(session));
            }
        }
        findMissingObjects();
        updateScene(true);
    }

    @Override
    public void removeNotify() {
        pressedKeys.clear();
        if (serverOverlay != null) {
            serverOverlay.stop();
        }
        setMouse(null);
        setTools(null);
        if (moving) {
            super.removeNotify();
            return;
        }
        Symmetry.getInstance().removeListener(symmetryListener);
        synchronized (lock) {
            // Makes the threads exit
            currentSession++;
            loadedTiles.clear();
            staleTiles.clear();
            nextTiles.clear();
            editedTiles.clear();
            loadingTiles.clear();
            loadedObjects.clear();
            staleObjects.clear();
            loadingObjects.clear();
            incompleteObjects.clear();
            shownTiles.clear();
            unmergedTiles.clear();
            lock.notifyAll();
        }
        requestRender();
        requestSceneUpdate();
        dimension.getTiles().forEach(tile -> tile.removeListener(this));
        dimension.removeDimensionListener(this);
        dimension.removePropertyChangeListener(Dimension.PROPERTY_MANAGED_ATTRIBUTES, buildsListener);
        super.removeNotify();
    }

    @Override
    protected void paintComponent(Graphics g) {
        final Graphics2D g2 = (Graphics2D) g;
        final BufferedImage image;
        final Scene scene;
        final Camera camera;
        synchronized (images) {
            image = frame;
            scene = frameScene;
            camera = frameCamera;
            paintedImage = image;
        }
        if (image != null) {
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            if (upsideDown) {
                g2.drawImage(image, 0, getHeight(), getWidth(), -getHeight(), null);
            } else {
                g2.drawImage(image, 0, 0, getWidth(), getHeight(), null);
            }
            synchronized (images) {
                paintedImage = null;
            }
            if ((serverOverlay != null) && (! upsideDown)) {
                serverOverlay.paint(g2, scene, camera);
            }
        } else {
            g2.setColor(getBackground());
            g2.fillRect(0, 0, getWidth(), getHeight());
        }
        paintCompass(g2);
        if (showBlockName && (scene != null) && (camera != null)) {
            paintBlockName(g2, scene, camera);
        }
        final List<String> notices = getNotices();
        if (! notices.isEmpty()) {
            paintNotices(g2, notices);
        }
    }

    /**
     * Get what the user should know about things that are not shown.
     */
    List<String> getNotices() {
        final List<String> notices = new ArrayList<>();
        if ((tools != null) && active) {
            final Operation tool = tools.getTool();
            if (tool == null) {
                notices.add("Choose a tool to use it here");
            } else if (tool instanceof Eyedropper) {
                notices.add("Click on the ground to select what is there as the paint");
            } else if (! isSupported(tool)) {
                notices.add(tool.getName() + " can only be used on the map in the main window");
            }
        }
        if (graphicsCard && (GpuRenderer.getProblem() != null)) {
            notices.add("The 3D view is slower, because the graphics card can't be used (see Options)");
        }
        if (objectsLeftOut || (graphicsCard && (gpuDetailRadius < objectRadius) && (GpuRenderer.getProblem() == null))) {
            notices.add("Not all trees and other objects are shown, because there is not enough memory");
        }
        if (graphicsCard && gpuTilesMissing && (GpuRenderer.getProblem() == null)) {
            notices.add("The view distance is too large for the memory of the graphics card, so not everything is shown");
        }
        if (objectsMissing) {
            notices.add("Not everything on the server is shown here, because it did not fit in memory when it was read");
        }
        return notices;
    }

    private void paintNotices(Graphics2D g, List<String> notices) {
        final Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2.setFont(getFont());
            final FontMetrics metrics = g2.getFontMetrics();
            final int padding = Math.round(6 * getUIScale()), height = metrics.getHeight() + padding;
            int y = padding;
            for (String notice: notices) {
                g2.setColor(new Color(0xb0000000, true));
                g2.fillRoundRect(padding, y, metrics.stringWidth(notice) + padding * 2, height, padding, padding);
                g2.setColor(new Color(0xffd070));
                g2.drawString(notice, padding * 2, y + padding / 2 + metrics.getAscent());
                y += height + padding / 2;
            }
        } finally {
            g2.dispose();
        }
    }

    /**
     * Show what the block in the middle of the view is, or the one under the mouse while using tools.
     */
    private void paintBlockName(Graphics2D g, Scene scene, Camera camera) {
        final Point mouse = this.mouse;
        final boolean centre = tools == null;
        if ((! centre) && ((mouse == null) || mouseHandler.isLooking())) {
            return;
        }
        final int width = Math.max(getWidth(), 1), height = Math.max(getHeight(), 1);
        final double x = centre ? (width / 2.0) : (mouse.x + 0.5), y = centre ? (height / 2.0) : (mouse.y + 0.5);
        final PerspectiveRenderer.Target target = renderer.getTarget(scene, camera, x, upsideDown ? (height - y) : y, width, height);
        final Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            final float scale = getUIScale();
            if (centre) {
                // A small cross where it is
                final int length = Math.round(5 * scale);
                for (int i = 0; i < 2; i++) {
                    g2.setColor((i == 0) ? new Color(0x80000000, true) : new Color(0xd0ffffff, true));
                    g2.setStroke(new BasicStroke(((i == 0) ? 3 : 1) * scale));
                    g2.draw(new Line2D.Double(x - length, y, x + length, y));
                    g2.draw(new Line2D.Double(x, y - length, x, y + length));
                }
            }
            if (target == null) {
                return;
            }
            final String location = showBlockLocation ? ("x " + target.x + "  y " + target.z + "  z " + target.y) : null;
            blockIndicator.paint(g2, target.material, location, width / 2, Math.round(6 * scale), getFont(), scale);
        } finally {
            g2.dispose();
        }
    }

    private void paintCompass(Graphics2D g) {
        final Compass compass = new Compass(-camera.yaw);
        final int margin = Math.round(5.4f * getUIScale());
        compass.paintIcon(this, g, margin, getHeight() - margin - compass.getIconHeight());
    }

    // Camera

    /** The camera can be moved by the event thread and by the renderer. */
    private void setCamera(double x, double y, double z, double yaw, double pitch) {
        // Stay out of the ground and in the vicinity of the map
        final double margin = tileRadius * TILE_SIZE / 2.0;
        x = clamp(x, dimension.getLowestX() * TILE_SIZE - margin, (dimension.getHighestX() + 1) * TILE_SIZE + margin);
        y = clamp(y, dimension.getLowestY() * TILE_SIZE - margin, (dimension.getHighestY() + 1) * TILE_SIZE + margin);
        final double lowest = getLowestAboveGround(x, y);
        if (z >= lowest) {
            z = Math.min(z, dimension.getMaxHeight() + margin);
        } else {
            final double[] location = moveBelowGround(x, y, z);
            if (location != null) {
                x = location[0];
                y = location[1];
                z = location[2];
            } else {
                z = lowest;
            }
        }
        camera = new Camera(x, y, z, yaw, clamp(pitch, -MAX_PITCH, MAX_PITCH));
        // This also updates the scene, and repaints everything when it is done
        requestRender();
    }

    private double getLowestAboveGround(double x, double y) {
        final int blockX = (int) Math.floor(x), blockY = (int) Math.floor(y), minHeight = dimension.getMinHeight();
        int height = dimension.getIntHeightAt(blockX, blockY, minHeight);
        final TerrainTile tile = getTileAt(blockX, blockY);
        if ((tile != null) && (tile.lod == 0) && (cavePreview != null)) {
            // A cave may have made a hole in the surface
            height = Math.min(height, tile.tops[(blockX & TILE_SIZE_MASK) | ((blockY & TILE_SIZE_MASK) << TILE_SIZE_BITS)]);
        }
        return Math.max(height, minHeight) + 2.5;
    }

    /**
     * Get the tile that is shown at a location, or {@code null} if there is none.
     */
    private TerrainTile getTileAt(int blockX, int blockY) {
        final Scene scene = this.scene;
        final int tileX = (blockX >> TILE_SIZE_BITS) - scene.tileX, tileY = (blockY >> TILE_SIZE_BITS) - scene.tileY;
        return ((tileX >= 0) && (tileY >= 0) && (tileX < scene.size) && (tileY < scene.size)) ? scene.tiles[tileX + tileY * scene.size] : null;
    }

    /**
     * Move the camera into the nearest cave. If it already is in one, go to another one.
     *
     * @return Whether there is one.
     */
    boolean goToCave() {
        synchronized (cameraLock) {
            final Camera camera = this.camera;
            final Scene scene = this.scene;
            final boolean inCave = (camera.z < getLowestAboveGround(camera.x, camera.y)) && isOpen(camera.x, camera.y, camera.z);
            double bestDistance = Double.MAX_VALUE;
            double[] best = null;
            for (int i = 0; i < scene.tiles.length; i++) {
                final TerrainTile tile = scene.tiles[i];
                if ((tile == null) || (tile.caveOffsets == null)) {
                    continue;
                }
                final int tileX = (scene.tileX + i % scene.size) << TILE_SIZE_BITS, tileY = (scene.tileY + i / scene.size) << TILE_SIZE_BITS;
                for (int index = 0; index < tile.caveOffsets.length; index++) {
                    final int offset = tile.caveOffsets[index];
                    if (offset < 0) {
                        continue;
                    }
                    final double x = tileX + (index & TILE_SIZE_MASK) + 0.5, y = tileY + (index >> TILE_SIZE_BITS) + 0.5;
                    final double dx = x - camera.x, dy = y - camera.y;
                    if (dx * dx + dy * dy >= bestDistance) {
                        continue;
                    }
                    for (int j = 0; j < tile.caves[offset]; j++) {
                        final int levels = tile.caves[offset + 1 + j * 2], low = (short) levels, high = (levels >> 16) + 1;
                        final double z = (low + high) / 2.0, distance = dx * dx + dy * dy + (z - camera.z) * (z - camera.z);
                        if ((high - low >= MIN_CAVE_HEIGHT) && (distance < bestDistance) && ((! inCave) || (distance > OTHER_CAVE_DISTANCE * OTHER_CAVE_DISTANCE))
                                && (! Double.isNaN(getOpenHeight(x, y, z, 0.0)))) {
                            bestDistance = distance;
                            best = new double[] {x, y, z};
                        }
                    }
                }
            }
            if (best == null) {
                return false;
            }
            this.camera = new Camera(best[0], best[1], best[2], camera.yaw, 0.0);
        }
        requestRender();
        return true;
    }

    /**
     * Move the camera into or through a cave.
     *
     * @return The new location, or {@code null} if the camera should stay above the ground.
     */
    private double[] moveBelowGround(double x, double y, double z) {
        if (camera == null) {
            return null;
        }
        final boolean inCave = (camera.z < getLowestAboveGround(camera.x, camera.y)) && isOpen(camera.x, camera.y, camera.z);
        // If there is a wall in the way, slide along it
        final double[][] locations = {{x, y}, {x, camera.y}, {camera.x, y}, {camera.x, camera.y}};
        for (int i = 0; i < (inCave ? locations.length : 1); i++) {
            final double newX = locations[i][0], newY = locations[i][1];
            // Step over small differences in height, but not through the ground from outside
            final double newZ = getOpenHeight(newX, newY, z, inCave ? 2.5 : 0.0);
            if ((! Double.isNaN(newZ)) && isPathOpen(newX, newY, newZ)) {
                final boolean outside = getOpenSpace(newX, newY, newZ)[1] == Double.POSITIVE_INFINITY;
                if (outside && (! inCave)) {
                    return null;
                }
                return new double[] {newX, newY, outside ? Math.max(newZ, getLowestAboveGround(newX, newY)) : newZ};
            }
        }
        if (inCave) {
            // Against the ceiling or the floor
            final double newZ = getOpenHeight(camera.x, camera.y, clamp(z, camera.z - 2.5, camera.z + 2.5), Double.MAX_VALUE);
            return new double[] {camera.x, camera.y, ((! Double.isNaN(newZ)) && isPathOpen(camera.x, camera.y, newZ)) ? newZ : camera.z};
        }
        return null;
    }

    /**
     * Get the height closest to the requested one at which there is room for the camera.
     *
     * @param maxDifference How far that may be from the requested height.
     * @return The height, or {@code NaN} if there is no such place.
     */
    private double getOpenHeight(double x, double y, double z, double maxDifference) {
        double low = Double.NEGATIVE_INFINITY, high = Double.POSITIVE_INFINITY;
        for (int corner = 0; corner < 4; corner++) {
            final double[] space = getOpenSpace(x + (((corner & 1) == 0) ? -WALL_MARGIN : WALL_MARGIN), y + (((corner & 2) == 0) ? -WALL_MARGIN : WALL_MARGIN), z);
            low = Math.max(low, space[0]);
            high = Math.min(high, space[1]);
        }
        low += CAMERA_MARGIN;
        high -= CAMERA_MARGIN;
        final double result = clamp(z, low, high);
        return ((low <= high) && (Math.abs(result - z) <= maxDifference)) ? result : Double.NaN;
    }

    /**
     * Get the lowest and highest point of the cave in a column that is closest to a height, or of the space above the
     * ground, in which case the highest point is infinite.
     */
    private double[] getOpenSpace(double x, double y, double z) {
        final int blockX = (int) Math.floor(x), blockY = (int) Math.floor(y);
        final TerrainTile tile = getTileAt(blockX, blockY);
        final int offset = ((tile != null) && (tile.caveOffsets != null)) ? tile.caveOffsets[(blockX & TILE_SIZE_MASK) | ((blockY & TILE_SIZE_MASK) << TILE_SIZE_BITS)] : -1;
        double[] result = {getLowestAboveGround(x, y) - 1.5, Double.POSITIVE_INFINITY};
        if (offset >= 0) {
            double distance = Math.max(result[0] - z, 0.0);
            for (int i = 0; i < tile.caves[offset]; i++) {
                final int levels = tile.caves[offset + 1 + i * 2], low = (short) levels, high = (levels >> 16) + 1;
                final double newDistance = Math.max(Math.max(low - z, z - high), 0.0);
                if (newDistance < distance) {
                    distance = newDistance;
                    result = new double[] {low, high};
                }
            }
        }
        return result;
    }

    private boolean isOpen(double x, double y, double z) {
        final double[] space = getOpenSpace(x, y, z);
        return (z >= space[0]) && (z <= space[1]);
    }

    /**
     * Whether there is nothing between the camera and another location.
     */
    private boolean isPathOpen(double x, double y, double z) {
        final double dx = x - camera.x, dy = y - camera.y, dz = z - camera.z;
        final int steps = (int) Math.ceil(Math.sqrt(dx * dx + dy * dy + dz * dz) * 2);
        // From close by it may be a small step up or down
        for (int i = 3; i < steps; i++) {
            if (! isOpen(camera.x + dx * i / steps, camera.y + dy * i / steps, camera.z + dz * i / steps)) {
                return false;
            }
        }
        return true;
    }

    private double[] getPivot(int x, int y) {
        final int width = Math.max(getWidth(), 1), height = Math.max(getHeight(), 1);
        final double distance = Math.min(renderer.getDistance(scene, camera, x, y, width, height), DEFAULT_DISTANCE * 4);
        final double[] direction = getDirection(x, y);
        return new double[] {camera.x + direction[0] * distance, camera.y + direction[1] * distance, camera.z + direction[2] * distance, distance};
    }

    private double[] getDirection(int x, int y) {
        return getDirection(camera, x, y);
    }

    private double[] getDirection(Camera camera, int x, int y) {
        final double focalLength = Math.max(getHeight(), 1) / 2.0 / Math.tan(PerspectiveRenderer.FIELD_OF_VIEW / 2);
        final double sx = (x + 0.5 - getWidth() / 2.0) / focalLength, sy = (getHeight() / 2.0 - y - 0.5) / focalLength;
        final double dx = camera.forwardX + sx * camera.rightX + sy * camera.upX;
        final double dy = camera.forwardY + sx * camera.rightY + sy * camera.upY;
        final double dz = camera.forwardZ + sy * camera.upZ;
        final double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return new double[] {dx / length, dy / length, dz / length};
    }

    private void orbit(double[] pivot, double yaw, double pitch) {
        // Express the location of the camera relative to the pivot in terms of the camera's own axes, and keep that the
        // same while rotating the axes
        final Camera from = camera, to = new Camera(0, 0, 0, from.yaw + yaw, clamp(from.pitch + pitch, -MAX_PITCH, MAX_PITCH));
        final double dx = from.x - pivot[0], dy = from.y - pivot[1], dz = from.z - pivot[2];
        final double forward = dx * from.forwardX + dy * from.forwardY + dz * from.forwardZ;
        final double right = dx * from.rightX + dy * from.rightY;
        final double up = dx * from.upX + dy * from.upY + dz * from.upZ;
        setCamera(pivot[0] + forward * to.forwardX + right * to.rightX + up * to.upX,
                pivot[1] + forward * to.forwardY + right * to.rightY + up * to.upY,
                pivot[2] + forward * to.forwardZ + up * to.upZ, to.yaw, to.pitch);
    }

    private void zoom(int x, int y, double steps) {
        final double distance = getPivot(x, y)[3];
        final double[] direction = getDirection(x, y);
        final double amount = (steps > 0)
                ? Math.max(distance - 3.0, 0.0) * (1.0 - Math.pow(0.8, steps))
                : -Math.max(distance, 10.0) * (Math.pow(1.25, -steps) - 1.0);
        setCamera(camera.x + direction[0] * amount, camera.y + direction[1] * amount, camera.z + direction[2] * amount, camera.yaw, camera.pitch);
    }

    /**
     * Move the camera according to how much time has passed. Invoked by the renderer for every frame, so that the movement
     * is as even as the frames are.
     */
    private void moveByKeys() {
        synchronized (cameraLock) {
            final long now = System.nanoTime();
            final double seconds = Math.min((now - lastMove) / 1e9, 0.1);
            lastMove = now;
            final int forward = getAxis(VK_W, VK_UP) - getAxis(VK_S, VK_DOWN), right = getAxis(VK_D, VK_RIGHT) - getAxis(VK_A, VK_LEFT);
            final int up = (getAxis(VK_E, VK_SPACE) - getAxis(VK_Q, VK_Q)) * (upsideDown ? -1 : 1);
            // Move faster when higher up
            final int ground = dimension.getIntHeightAt((int) Math.floor(camera.x), (int) Math.floor(camera.y), dimension.getMinHeight());
            final double speed = clamp((camera.z - ground) * 1.2, 20.0, 400.0) * (fast ? 3.0 : 1.0) * seconds;
            setCamera(camera.x + (Math.sin(camera.yaw) * forward + camera.rightX * right) * speed,
                    camera.y + (-Math.cos(camera.yaw) * forward + camera.rightY * right) * speed,
                    camera.z + up * speed * 0.7, camera.yaw, camera.pitch);
        }
    }

    private int getAxis(int key1, int key2) {
        return (pressedKeys.contains(key1) || pressedKeys.contains(key2)) ? 1 : 0;
    }

    // Terrain

    /**
     * Collect the available tiles around the camera and have missing ones loaded.
     *
     * @param force Whether to do so even if it was done very recently.
     */
    private void updateScene(boolean force) {
        synchronized (sceneLock) {
            doUpdateScene(force);
        }
    }

    private void doUpdateScene(boolean force) {
        final Camera camera = this.camera;
        final int size = tileRadius * 2 + 1;
        final int firstX = ((int) Math.floor(camera.x) >> TILE_SIZE_BITS) - tileRadius, firstY = ((int) Math.floor(camera.y) >> TILE_SIZE_BITS) - tileRadius;
        synchronized (lock) {
            if ((scene.size == size) && (scene.tileX == firstX) && (scene.tileY == firstY)
                    // Don't do this for every tile while many are being loaded
                    && ((! tilesChanged) || ((! force) && (System.nanoTime() - lastSceneUpdate < SCENE_UPDATE_INTERVAL)))) {
                return;
            }
        }
        // The dimension has its own lock, and may notify us while holding it, so don't invoke it while holding ours
        final boolean[] present = new boolean[size * size];
        for (int i = 0; i < present.length; i++) {
            present[i] = dimension.isTilePresent(firstX + i % size, firstY + i / size);
        }
        synchronized (lock) {
            tilesChanged = false;
            lastSceneUpdate = System.nanoTime();
            if ((scene.tileX != firstX) || (scene.tileY != firstY)) {
                // Other tiles are the nearest now
                nextTiles.clear();
            }
            loadedTiles.keySet().removeIf(coords -> ! isInRange(coords, firstX, firstY, size));
            editedTiles.keySet().removeIf(coords -> ! isInRange(coords, firstX, firstY, size));
            staleTiles.removeIf(coords -> ! isInRange(coords, firstX, firstY, size));
            shownTiles.keySet().removeIf(coords -> ! isInRange(coords, firstX, firstY, size));
            unmergedTiles.removeIf(coords -> ! isInRange(coords, firstX, firstY, size));
            final int objectsMargin = tileRadius - objectRadius, objectsSize = objectRadius * 2 + 1;
            // Keep one more row, to avoid reloading objects when going back and forth
            for (Iterator<Point> i = loadedObjects.keySet().iterator(); i.hasNext(); ) {
                final Point coords = i.next();
                if (! isInRange(coords, firstX + objectsMargin - 1, firstY + objectsMargin - 1, objectsSize + 2)) {
                    i.remove();
                    incompleteObjects.remove(coords);
                    addUnmergedTiles(coords);
                }
            }
            staleObjects.removeIf(coords -> ! isInRange(coords, firstX + objectsMargin - 1, firstY + objectsMargin - 1, objectsSize + 2));
            final TerrainTile[] tiles = new TerrainTile[size * size];
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    final Point coords = new Point(firstX + x, firstY + y);
                    if (present[x + y * size] && isInRange(coords, firstX + objectsMargin, firstY + objectsMargin, objectsSize)
                            && (! loadedObjects.containsKey(coords)) && (! loadingObjects.contains(coords))) {
                        staleObjects.add(coords);
                    }
                    final TerrainTile tile = shownTiles.get(coords);
                    if (tile != null) {
                        tiles[x + y * size] = tile;
                        final int distance = Math.max(Math.abs(x - tileRadius), Math.abs(y - tileRadius)), lod = getLod(coords, distance);
                        // Keep details a bit longer, to avoid loading tiles again and again when going back and forth
                        if (((lod < tile.lod) || (getLod(distance - 2) > tile.lod) || showsOutlines(coords, distance - 1, tile.lod)) && (! loadingTiles.contains(coords))) {
                            staleTiles.add(coords);
                        }
                    } else if ((! loadingTiles.contains(coords)) && present[x + y * size]) {
                        staleTiles.add(coords);
                    }
                }
            }
            final boolean wereObjectsMissing = objectsMissing;
            objectsMissing = false;
            for (Point coords: missingObjects) {
                if (isInRange(coords, firstX + objectsMargin, firstY + objectsMargin, objectsSize)) {
                    objectsMissing = true;
                    break;
                }
            }
            if (objectsMissing != wereObjectsMissing) {
                repaint();
            }
            scene = new Scene(firstX, firstY, size, tiles, dimension.getMinHeight(), tileRadius * TILE_SIZE);
            lock.notifyAll();
        }
    }

    /**
     * Keep the scene up to date until the session ends. With a large view distance that takes much longer than a frame, so
     * the renderer doesn't wait for it.
     */
    private void updateScenes(int session) {
        while (true) {
            synchronized (sceneMonitor) {
                try {
                    while ((session == currentSession) && (! sceneUpdateRequested)) {
                        sceneMonitor.wait();
                    }
                } catch (InterruptedException e) {
                    return;
                }
                sceneUpdateRequested = false;
            }
            if (session != currentSession) {
                return;
            }
            try {
                final Scene previousScene = scene;
                updateScene(false);
                if (scene != previousScene) {
                    requestRender();
                }
                final boolean busy;
                synchronized (lock) {
                    busy = tilesChanged;
                }
                if (busy) {
                    // Collect some more of them first
                    Thread.sleep(SCENE_UPDATE_INTERVAL / 4_000_000 + 1);
                    requestSceneUpdate();
                }
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                logger.error("Could not update the 3D view", e);
            }
        }
    }

    private void requestSceneUpdate() {
        synchronized (sceneMonitor) {
            sceneUpdateRequested = true;
            sceneMonitor.notifyAll();
        }
    }

    /** Whether the camera is on the tile in the middle of the scene. */
    private boolean isSceneCentred() {
        final Scene scene = this.scene;
        final Camera camera = this.camera;
        return (scene.size == tileRadius * 2 + 1) && (scene.tileX == ((int) Math.floor(camera.x) >> TILE_SIZE_BITS) - tileRadius) && (scene.tileY == ((int) Math.floor(camera.y) >> TILE_SIZE_BITS) - tileRadius);
    }

    /**
     * Get the level of detail of the tiles at a distance from the camera.
     */
    private int getLod(int tileDistance) {
        return (tileDistance <= detailRadius) ? 0 : ((tileDistance <= detailRadius * 2) ? 2 : 3);
    }

    private int getLod(Point coords, int tileDistance) {
        final int lod = getLod(tileDistance);
        return showsOutlines(coords, tileDistance, lod) ? 2 : lod;
    }

    /**
     * Whether to leave out the details of a tile that would otherwise have them, because it is too far away for objects, and
     * there are buildings on it of which the outlines can only be shown on a tile without details.
     */
    private boolean showsOutlines(Point coords, int tileDistance, int lod) {
        return (lod == 0) && (tileDistance > objectRadius) && buildingTiles.contains(coords);
    }

    private int getLod(Point coords) {
        final Camera camera = this.camera;
        return getLod(coords, Math.max(Math.abs(coords.x - ((int) Math.floor(camera.x) >> TILE_SIZE_BITS)), Math.abs(coords.y - ((int) Math.floor(camera.y) >> TILE_SIZE_BITS))));
    }

    private static boolean isInRange(Point coords, int firstX, int firstY, int size) {
        return (coords.x >= firstX) && (coords.y >= firstY) && (coords.x < firstX + size) && (coords.y < firstY + size);
    }

    /**
     * Load the terrain and then the objects on it, nearest first, until the session ends.
     */
    private void loadTiles(int session) {
        TerrainTile.Builder terrainBuilder = null;
        TileObjects.Builder objectsBuilder = null;
        int terrainVersion = -1, objectsVersion = -1;
        while (true) {
            Point coords;
            boolean loadTerrain = false, loadObjects = false, onlyCaves = false;
            final int version;
            synchronized (lock) {
                while (true) {
                    if (session != currentSession) {
                        return;
                    }
                    long delay = processEdits();
                    if ((! (loadingTiles.isEmpty() && loadingObjects.isEmpty())) && (getFreeMemory() < 0)) {
                        // Loading tiles takes a lot of memory for a short time, so do only one at a time
                        try {
                            lock.wait(500);
                        } catch (InterruptedException e) {
                            return;
                        }
                        continue;
                    }
                    final Point terrainCoords = getNextStaleTile();
                    // Finish what is close by before loading the terrain in the distance
                    final double maxDistance = (terrainCoords != null) ? (getDistance(terrainCoords) - TILE_SIZE * 1.5) : Double.MAX_VALUE;
                    if (((coords = getNearestTile(unmergedTiles, loadingTiles)) != null) && (getDistance(coords) < maxDistance)) {
                        unmergedTiles.remove(coords);
                        loadingTiles.add(coords);
                        break;
                    }
                    coords = getNearestTile(staleObjects, loadingObjects);
                    if ((coords == null) || (getDistance(coords) < maxDistance)) {
                        final boolean room = (coords == null) || makeRoomForObjects(coords);
                        if ((! room) || staleObjects.isEmpty()) {
                            setObjectsLeftOut(! room);
                        }
                        if (! room) {
                            // There may be room later, without anyone reporting that
                            delay = (delay > 0) ? Math.min(delay, 3000) : 3000;
                        }
                        if ((coords != null) && (! room)) {
                            // At least don't fill up what is below overhangs. The rest may still follow, so it remains stale
                            coords = getNearestTile(staleObjects, loadedObjects.keySet());
                            onlyCaves = (coords != null) && (! loadingObjects.contains(coords)) && (getDistance(coords) < maxDistance);
                        }
                        if ((coords != null) && (room || onlyCaves)) {
                            loadObjects = true;
                            if (! onlyCaves) {
                                staleObjects.remove(coords);
                            }
                            loadingObjects.add(coords);
                            break;
                        }
                    }
                    if (terrainCoords != null) {
                        coords = terrainCoords;
                        loadTerrain = true;
                        staleTiles.remove(coords);
                        loadingTiles.add(coords);
                        break;
                    }
                    try {
                        // Zero means until notified
                        lock.wait(delay);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                version = settingsVersion;
            }

            if (loadObjects) {
                TileObjects objects = TileObjects.EMPTY;
                try {
                    if (version != objectsVersion) {
                        objectsBuilder = new TileObjects.Builder(dimension, builds, cavePreview, palette, layerVisibility, hiddenLayers);
                        objectsVersion = version;
                    }
                    final Tile tile = dimension.getTile(coords);
                    if (tile != null) {
                        objects = onlyCaves ? objectsBuilder.buildCaves(tile) : objectsBuilder.build(tile);
                    }
                } catch (RuntimeException e) {
                    logger.error("Could not prepare the objects on tile {},{} for the 3D view", coords.x, coords.y, e);
                }
                synchronized (lock) {
                    if (session != currentSession) {
                        return;
                    }
                    loadingObjects.remove(coords);
                    loadedObjects.put(coords, objects);
                    if (onlyCaves) {
                        incompleteObjects.add(coords);
                        if (loadedTiles.containsKey(coords) || loadingTiles.contains(coords)) {
                            unmergedTiles.add(coords);
                        }
                    } else {
                        incompleteObjects.remove(coords);
                        addUnmergedTiles(coords);
                    }
                    lock.notifyAll();
                }
                continue;
            }

            final long start = System.nanoTime();
            TerrainTile terrainTile = null;
            if (loadTerrain) {
                try {
                    if (version != terrainVersion) {
                        terrainBuilder = new TerrainTile.Builder(dimension, builds, cavePreview, colourScheme, palette, customBiomeManager, layerVisibility, hiddenLayers);
                        terrainVersion = version;
                    }
                    final Tile tile = dimension.getTile(coords);
                    if (tile != null) {
                        int lod = getLod(coords);
                        if ((lod == 0) && (! buildingTiles.contains(coords)) && terrainBuilder.hasBuildings(coords.x, coords.y)) {
                            buildingTiles.add(coords);
                            lod = getLod(coords);
                        }
                        terrainTile = (lod == 0) ? terrainBuilder.build(tile) : terrainBuilder.buildCoarse(tile, lod);
                    }
                } catch (RuntimeException e) {
                    logger.error("Could not prepare tile {},{} for the 3D view", coords.x, coords.y, e);
                    // Leave a hole, rather than trying again and again
                    terrainTile = TerrainTile.createEmpty(dimension.getMinHeight(), getLod(coords));
                }
            }

            // Put the objects from this tile and the ones around it on the terrain
            final List<long[]> blocks = new ArrayList<>();
            final TileObjects ownObjects;
            synchronized (lock) {
                if (session != currentSession) {
                    return;
                }
                if (! loadTerrain) {
                    terrainTile = loadedTiles.get(coords);
                }
                ownObjects = loadedObjects.get(coords);
                if ((ownObjects != null) && (ownObjects.getBlocks(0, 0) != null)) {
                    blocks.add(ownObjects.getBlocks(0, 0));
                }
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        final TileObjects objects = ((dx != 0) || (dy != 0)) ? loadedObjects.get(new Point(coords.x + dx, coords.y + dy)) : null;
                        if ((objects != null) && (objects.getBlocks(-dx, -dy) != null)) {
                            blocks.add(objects.getBlocks(-dx, -dy));
                        }
                    }
                }
            }
            TerrainTile shownTile = terrainTile;
            if ((terrainTile != null) && (terrainTile.lod == 0) && ((ownObjects != null) || (! blocks.isEmpty()))) {
                try {
                    shownTile = terrainTile.withObjects(palette, blocks, ownObjects, dimension.getMinHeight());
                } catch (RuntimeException e) {
                    logger.error("Could not show the objects on tile {},{} in the 3D view", coords.x, coords.y, e);
                }
            }
            synchronized (lock) {
                if (session != currentSession) {
                    return;
                }
                loadingTiles.remove(coords);
                if (terrainTile != null) {
                    loadedTiles.put(coords, terrainTile);
                    shownTiles.put(coords, shownTile);
                }
                if (loadTerrain && (terrainTile != null) && (terrainTile.lod == 0)) {
                    tileLoadTime = tileLoadTime * 0.9 + (System.nanoTime() - start) / 1e6 * 0.1;
                }
                if (replaceTile(coords, shownTile)) {
                    requestRender();
                    lock.notifyAll();
                    continue;
                }
                tilesChanged = true;
                // This tile may have been marked again in the meantime
                lock.notifyAll();
            }
            requestSceneUpdate();
        }
    }

    /**
     * Show a new version of a tile right away, if that is all that has to change.
     *
     * @return Whether that was possible.
     */
    private boolean replaceTile(Point coords, TerrainTile tile) {
        final Scene scene = this.scene;
        if ((tile == null) || (staleTiles.size() > MAX_FAST_EDITS) || (! isInRange(coords, scene.tileX, scene.tileY, scene.size))) {
            return false;
        }
        final int index = (coords.x - scene.tileX) + (coords.y - scene.tileY) * scene.size;
        if ((scene.tiles[index] == null) || (scene.tiles[index].lod != tile.lod)) {
            return false;
        }
        this.scene = scene.withTile(index, tile);
        return true;
    }

    /**
     * If the objects take up too much memory, try to make room by removing the ones furthest from the camera.
     *
     * @return {@code true} if there is room for the objects of the specified tile.
     */
    private boolean makeRoomForObjects(Point coords) {
        if (loadedObjects.containsKey(coords) && (! incompleteObjects.contains(coords))) {
            // They are being replaced
            return true;
        }
        long memoryUse = 0;
        for (TileObjects objects: loadedObjects.values()) {
            memoryUse += objects.getMemoryUse();
        }
        final long limit = Math.min(maxObjectMemory, memoryUse + getFreeMemory() / 2);
        while (memoryUse > limit) {
            Point furthest = null;
            // Only if they are clearly further away, to avoid replacing objects over and over
            double furthestDistance = getDistance(coords) + TILE_SIZE;
            for (Point loadedCoords: loadedObjects.keySet()) {
                if ((getDistance(loadedCoords) > furthestDistance) && (! incompleteObjects.contains(loadedCoords))) {
                    furthest = loadedCoords;
                    furthestDistance = getDistance(loadedCoords);
                }
            }
            if (furthest == null) {
                return false;
            }
            memoryUse -= loadedObjects.remove(furthest).getMemoryUse();
            addUnmergedTiles(furthest);
        }
        return true;
    }

    /**
     * Get how much memory is really left, because the world itself may take up most of it. Some is kept free for everything
     * else. Negative if there is not even enough for that.
     */
    private static long getFreeMemory() {
        final long max = Runtime.getRuntime().maxMemory();
        // What was created recently is mostly temporary, so only count what has been in use for longer
        return (OLD_GENERATION != null) ? (max - max / 6 - OLD_GENERATION.getUsage().getUsed()) : max;
    }

    /**
     * Load the caves again on the tiles on which there is no room for anything else.
     */
    private void forgetIncompleteObjects(Set<Point> tiles) {
        for (Point coords: tiles) {
            if (incompleteObjects.remove(coords)) {
                loadedObjects.remove(coords);
                staleObjects.add(coords);
            }
        }
    }

    private void findMissingObjects() {
        final Configuration config = Configuration.getInstance();
        final ExistingMap existingMap = dimension.getAnchor().equals(Dimension.Anchor.NORMAL_DETAIL) ? ExistingMap.get(dimension.getWorld()) : null;
        final boolean shown = (config == null) || config.isThreeDeeExistingPlants() || config.isThreeDeeExistingBuildings();
        final Set<Point> missing = new HashSet<>();
        if ((existingMap != null) && shown) {
            missing.addAll(existingMap.getMissingObjects());
        }
        if ((existingMap != null) && ((config == null) || config.isThreeDeeExistingCaveShapes())) {
            missing.addAll(existingMap.getMissingCaves());
        }
        missingObjects = missing;
    }

    private void setObjectsLeftOut(boolean objectsLeftOut) {
        if (objectsLeftOut != this.objectsLeftOut) {
            this.objectsLeftOut = objectsLeftOut;
            repaint();
        }
    }

    private double getDistance(Point coords) {
        return Math.hypot((coords.x + 0.5) * TILE_SIZE - camera.x, (coords.y + 0.5) * TILE_SIZE - camera.y);
    }

    /**
     * Mark the tiles on which there may be objects from a tile.
     */
    private void addUnmergedTiles(Point coords) {
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                final Point neighbour = new Point(coords.x + dx, coords.y + dy);
                if (loadedTiles.containsKey(neighbour) || loadingTiles.contains(neighbour)) {
                    unmergedTiles.add(neighbour);
                }
            }
        }
    }

    /**
     * Get the nearest tile that has to be loaded. There may be very many, so this doesn't look at all of them every time.
     */
    private Point getNextStaleTile() {
        while (true) {
            Point coords;
            while ((coords = nextTiles.peek()) != null) {
                if (staleTiles.contains(coords) && (! loadingTiles.contains(coords))) {
                    return coords;
                }
                nextTiles.poll();
            }
            if (staleTiles.isEmpty() || loadingTiles.containsAll(staleTiles)) {
                return null;
            }
            final Camera camera = this.camera;
            staleTiles.stream().filter(tile -> ! loadingTiles.contains(tile))
                    .map(tile -> new AbstractMap.SimpleEntry<>(tile, Math.hypot((tile.x + 0.5) * TILE_SIZE - camera.x, (tile.y + 0.5) * TILE_SIZE - camera.y)))
                    .sorted(Comparator.comparingDouble(AbstractMap.SimpleEntry::getValue)).limit(Math.max(staleTiles.size() / 8, 32)).forEach(entry -> nextTiles.add(entry.getKey()));
        }
    }

    private Point getNearestTile(Set<Point> tiles, Set<Point> excludedTiles) {
        Point nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (Point coords: tiles) {
            final double distance = getDistance(coords);
            if ((distance < nearestDistance) && (! excludedTiles.contains(coords))) {
                nearest = coords;
                nearestDistance = distance;
            }
        }
        return nearest;
    }

    private void tileChanged(Tile tile, boolean shapeChanged) {
        synchronized (lock) {
            final Point tileCoords = new Point(tile.getX(), tile.getY());
            tileEdited(tileCoords, true);
            if (shapeChanged) {
                // The sides of blocks on the edges of the tiles around it may have become visible, and trees on those edges
                // may have to look different
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        final Point coords = new Point(tile.getX() + dx, tile.getY() + dy);
                        if (((dx != 0) || (dy != 0)) && loadedTiles.containsKey(coords)) {
                            tileEdited(coords, false);
                        }
                    }
                }
            }
            lock.notifyAll();
        }
    }

    /**
     * Schedule a tile to be updated. While the user is painting the same tiles change many times per second, so wait for
     * a pause.
     */
    private void tileEdited(Point coords, boolean itself) {
        if (! (loadedTiles.containsKey(coords) || loadingTiles.contains(coords))) {
            // Not visible yet, so show it as soon as possible
            staleTiles.add(coords);
            if (itself) {
                updateCavePreview(coords);
            }
            return;
        }
        final long now = System.nanoTime() / 1_000_000;
        // Show the first change right away, unless there are so many that it is better to wait until they are finished
        final Edit edit = editedTiles.computeIfAbsent(coords, key -> new Edit((itself && (editedTiles.size() < MAX_FAST_EDITS)) ? (now - EDIT_UPDATE_INTERVAL) : now));
        edit.last = now;
        edit.itself |= itself;
    }

    /**
     * Have the caves updated on the tiles around one that has been edited, because they can be longer than a tile.
     */
    private void updateCavePreview(Point coords) {
        if (cavePreview != null) {
            for (Point otherCoords: cavePreview.tileChanged(coords)) {
                forgetIncompleteObjects(Collections.singleton(otherCoords));
                if (loadedObjects.containsKey(otherCoords) || loadingObjects.contains(otherCoords)) {
                    staleObjects.add(otherCoords);
                }
            }
        }
    }

    private CavePreview createCavePreview() {
        return (isCavePreviewEnabled() && CavePreview.hasCaves(dimension)) ? new CavePreview(dimension) : null;
    }

    private static boolean isCavePreviewEnabled() {
        final Configuration config = Configuration.getInstance();
        return (config != null) && config.isThreeDeeCavePreview();
    }

    /**
     * Have the edited tiles updated for which it is time.
     *
     * @return The number of milliseconds until the next tile has to be updated, or zero if there are none.
     */
    private long processEdits() {
        if (editedTiles.isEmpty()) {
            return 0;
        }
        final long now = System.nanoTime() / 1_000_000;
        long delay = Long.MAX_VALUE;
        // As often as possible, but don't keep replacing the same tiles while others are waiting
        final int updateInterval = (int) clamp(editedTiles.size() * tileLoadTime * 1.5 / LOADER_THREADS, MIN_EDIT_UPDATE_INTERVAL, EDIT_UPDATE_INTERVAL);
        for (Iterator<Map.Entry<Point, Edit>> i = editedTiles.entrySet().iterator(); i.hasNext(); ) {
            final Map.Entry<Point, Edit> entry = i.next();
            final Point coords = entry.getKey();
            final Edit edit = entry.getValue();
            // Of the tiles around it only the sides of some blocks have changed
            final int interval = edit.itself ? updateInterval : EDIT_UPDATE_INTERVAL;
            final long untilPause = edit.last + EDIT_PAUSE - now, untilUpdate = edit.updated + interval - now;
            if (untilPause <= 0) {
                staleTiles.add(coords);
                nextTiles.addFirst(coords);
                if (edit.itself) {
                    updateCavePreview(coords);
                }
                forgetIncompleteObjects(Collections.singleton(coords));
                if (loadedObjects.containsKey(coords) || loadingObjects.contains(coords)) {
                    staleObjects.add(coords);
                }
                i.remove();
                continue;
            } else if (untilUpdate <= 0) {
                // The user is still painting. Show the terrain, which is quick, but not yet the objects
                staleTiles.add(coords);
                // What is being edited comes first
                nextTiles.addFirst(coords);
                edit.updated = now;
            }
            delay = Math.min(delay, Math.min(untilPause, edit.updated + interval - now));
        }
        return (delay != Long.MAX_VALUE) ? Math.max(delay, 1) : 0;
    }

    // Rendering

    /** Show the skins of heads and players that have been loaded. */
    private void updateSkins() {
        if (palette.updateSkins()) {
            requestRender();
        }
        if (serverOverlay != null) {
            repaint();
        }
    }

    /** This has its own lock, because the event thread should never have to wait until the scene has been updated. */
    private void requestRender() {
        synchronized (frameLock) {
            frameVersion++;
            frameLock.notifyAll();
        }
    }

    /** Get the shortest time between two frames in nanoseconds. More of them than the screen can show would be a waste. */
    private long getFrameInterval() {
        final GraphicsConfiguration graphicsConfiguration = getGraphicsConfiguration();
        final int rate = (graphicsConfiguration != null) ? graphicsConfiguration.getDevice().getDisplayMode().getRefreshRate() : DisplayMode.REFRESH_RATE_UNKNOWN;
        return 1_000_000_000L / ((rate >= 30) ? Math.min(rate, 144) : 60);
    }

    /**
     * Get an image that is not on the screen, or on its way there. Creating a new one for every frame would keep the garbage
     * collector busy.
     */
    private BufferedImage getFreeImage(int width, int height) {
        synchronized (images) {
            for (Iterator<BufferedImage> i = images.iterator(); i.hasNext(); ) {
                final BufferedImage image = i.next();
                if ((image == frame) || (image == paintedImage)) {
                    continue;
                } else if ((image.getWidth() == width) && (image.getHeight() == height)) {
                    return image;
                }
                i.remove();
            }
            final BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            images.add(image);
            return image;
        }
    }

    /**
     * Render frames until the session ends. While things are changing the resolution is adjusted to the speed of the
     * computer; afterwards the frame is rendered again at full resolution with anti-aliasing.
     */
    private void renderFrames(int session) {
        long renderedVersion = -1, lastFrame = 0;
        boolean refined = false;
        double scale = 2.0, wantedScale = scale;
        final GpuRenderer gpuRenderer = new GpuRenderer(palette, waterColour, skyColour, horizonColour);
        try {
            while (true) {
                final long version;
                final boolean refine;
                try {
                    final long delay = (lastFrame + getFrameInterval() - System.nanoTime()) / 1_000_000;
                    if (delay > 0) {
                        Thread.sleep(delay);
                    }
                } catch (InterruptedException e) {
                    return;
                }
                if (! pressedKeys.isEmpty()) {
                    moveByKeys();
                }
                synchronized (frameLock) {
                    try {
                        if ((frameVersion == renderedVersion) && (! refined)) {
                            frameLock.wait(REFINE_DELAY);
                        }
                        while ((session == currentSession) && (frameVersion == renderedVersion) && refined) {
                            frameLock.wait();
                        }
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (session != currentSession) {
                        return;
                    }
                    version = frameVersion;
                    refine = version == renderedVersion;
                }
                final int width = getWidth(), height = getHeight();
                if ((width <= 0) || (height <= 0)) {
                    renderedVersion = version;
                    refined = true;
                    continue;
                }
                try {
                    if (refine) {
                        // Make sure that nothing is missing from the last frame
                        updateScene(true);
                    } else if (! isSceneCentred()) {
                        requestSceneUpdate();
                    }
                    lastFrame = System.nanoTime();
                    final double divisor = refine ? 1.0 : scale;
                    final int imageWidth = Math.max((int) (width / divisor), 1), imageHeight = Math.max((int) (height / divisor), 1);
                    final BufferedImage image = getFreeImage(imageWidth, imageHeight);
                    final long start = System.nanoTime();
                    // The players are painted over it later, and have to match
                    final Scene scene = this.scene;
                    final Camera camera = this.camera;
                    final boolean completed = render(gpuRenderer, scene, camera, getHighlight(), getSymmetryLines(), ((DataBufferInt) image.getRaster().getDataBuffer()).getData(), imageWidth, imageHeight,
                            refine, () -> (refine && (frameVersion != version)) || (session != currentSession));
                    if (completed) {
                        synchronized (images) {
                            frame = image;
                            frameScene = scene;
                            frameCamera = camera;
                        }
                        repaint();
                        if (! refine) {
                            // The rendering time is proportional to the number of pixels. One slow frame should not make the
                            // next ones less sharp, and neither should the resolution change all the time
                            final double duration = (System.nanoTime() - start) / 1e6;
                            wantedScale = clamp(wantedScale * 0.7 + 0.3 * scale * Math.sqrt(clamp(duration / TARGET_FRAME_TIMES[quality], 0.25, 4.0)), 1.0, 5.0);
                            if ((Math.abs(wantedScale - scale) > scale * 0.12) || ((wantedScale < 1.05) && (scale > 1.0))) {
                                scale = (wantedScale < 1.05) ? 1.0 : wantedScale;
                            }
                        }
                    }
                    refined = refine && completed;
                } catch (RuntimeException e) {
                    logger.error("Could not render the 3D view", e);
                    refined = true;
                }
                renderedVersion = version;
            }
        } finally {
            gpuRenderer.dispose();
        }
    }

    /**
     * Render a frame on the graphics card, or if that is not possible, on the processor.
     */
    private boolean render(GpuRenderer gpuRenderer, Scene scene, Camera camera, Highlight highlight, Symmetry.Lines lines, int[] buffer, int width, int height, boolean refine, BooleanSupplier cancelled) {
        final int samples = refine ? REFINE_SAMPLES[quality] : 1;
        if (graphicsCard && (GpuRenderer.getProblem() == null)) {
            try {
                final boolean completed = gpuRenderer.render(scene, camera, highlight, lines, buffer, width, height, samples, renderer.isTextures(), renderer.isShadows(), refine, cancelled);
                gpuDetailRadius = gpuRenderer.getDetailRadius();
                gpuTilesMissing = gpuRenderer.isTilesMissing();
                return completed;
            } catch (GpuRenderer.GpuException e) {
                // This has already been logged
                repaint();
            }
        }
        return renderer.render(scene, camera, highlight, lines, buffer, width, height, samples, cancelled);
    }

    private static void startThread(String name, Runnable task) {
        final Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        thread.start();
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(value, max));
    }

    // Dimension.Listener

    @Override
    public void tilesAdded(Dimension dimension, Set<Tile> tiles) {
        tiles.forEach(tile -> {
            tile.addListener(this);
            tileChanged(tile, true);
        });
    }

    @Override
    public void tilesRemoved(Dimension dimension, Set<Tile> tiles) {
        synchronized (lock) {
            tiles.forEach(tile -> {
                tile.removeListener(this);
                tileChanged(tile, true);
                final Point coords = new Point(tile.getX(), tile.getY());
                staleTiles.remove(coords);
                editedTiles.remove(coords);
                loadedTiles.remove(coords);
                shownTiles.remove(coords);
                staleObjects.remove(coords);
                incompleteObjects.remove(coords);
                if (loadedObjects.remove(coords) != null) {
                    addUnmergedTiles(coords);
                }
            });
            tilesChanged = true;
        }
        requestSceneUpdate();
    }

    @Override public void overlayAdded(Dimension dimension, int index, Overlay overlay) {}
    @Override public void overlayRemoved(Dimension dimension, int index, Overlay overlay) {}

    // Tile.Listener

    @Override
    public void heightMapChanged(Tile tile) {
        tileChanged(tile, true);
    }

    @Override
    public void terrainChanged(Tile tile) {
        tileChanged(tile, false);
    }

    @Override
    public void waterLevelChanged(Tile tile) {
        tileChanged(tile, true);
    }

    @Override
    public void layerDataChanged(Tile tile, Set<Layer> changedLayers) {
        final boolean cavesChanged = isCavePreviewEnabled() && changedLayers.stream().anyMatch(CavePreview::makesCaves);
        if (cavesChanged) {
            synchronized (lock) {
                if (cavePreview == null) {
                    // These are the first caves
                    cavePreview = new CavePreview(dimension);
                    settingsVersion++;
                }
            }
        }
        for (Layer layer: changedLayers) {
            if ((layerVisibility == SYNC)
                    || (cavesChanged && CavePreview.makesCaves(layer))
                    || (layer instanceof org.pepsoft.worldpainter.layers.Void)
                    || ((layerVisibility == SURFACE) && (! Tile3DRenderer.DEFAULT_HIDDEN_LAYERS.contains(layer)))) {
                tileChanged(tile, layer instanceof org.pepsoft.worldpainter.layers.Void);
            }
        }
    }

    @Override
    public void allBitLayerDataChanged(Tile tile) {
        tileChanged(tile, true);
    }

    @Override
    public void allNonBitlayerDataChanged(Tile tile) {
        tileChanged(tile, false);
    }

    @Override
    public void seedsChanged(Tile tile) {
        // Seeds are not shown
    }

    private final Dimension dimension;
    private final ColourScheme colourScheme;
    private final CustomBiomeManager customBiomeManager;
    private final BlockPalette palette;
    private final PerspectiveRenderer renderer;
    private final int waterColour, skyColour, horizonColour;
    /** Whether to use the graphics card, if possible. */
    private volatile boolean graphicsCard = true;
    /** The number of tiles in each direction for which there is room for the details on the graphics card. */
    private volatile int gpuDetailRadius = Integer.MAX_VALUE;
    private volatile boolean gpuTilesMissing;
    private final boolean upsideDown;
    private final int tileRadius, detailRadius, objectRadius;
    /** What has been moved, copied or deleted of what is on the server. */
    private volatile Builds builds = Builds.NONE;
    private final PropertyChangeListener buildsListener = e -> updateBuilds();
    private final Runnable skinsListener = this::updateSkins;
    /** The tiles for which it is not known what stands on them on the server. */
    private volatile Set<Point> missingObjects = Collections.emptySet();
    /** The tiles on which there are buildings that were on the server, as far as is known. */
    private final Set<Point> buildingTiles = ConcurrentHashMap.newKeySet();
    private volatile boolean objectsLeftOut, objectsMissing;
    private final long maxObjectMemory;
    private final Set<Integer> pressedKeys = ConcurrentHashMap.newKeySet();
    private final MouseHandler mouseHandler = new MouseHandler();
    private volatile long lastMove;
    private volatile boolean fast, orbiting;
    /** Held while the camera is moved relative to where it is. */
    private final Object cameraLock = new Object();
    /** Held while the scene is updated. */
    private final Object sceneLock = new Object();
    /** Guards {@link #sceneUpdateRequested}. */
    private final Object sceneMonitor = new Object();
    private boolean sceneUpdateRequested;
    /** Guards {@link #frameVersion}. */
    private final Object frameLock = new Object();
    /** The images in which frames are rendered. Also guards which one is being painted. */
    private final List<BufferedImage> images = new ArrayList<>();
    private BufferedImage paintedImage;

    /** Guards the fields below, and is notified when any of them change. */
    private final Object lock = new Object();
    /** The terrain by itself, and combined with the objects on it. */
    private final Map<Point, TerrainTile> loadedTiles = new HashMap<>(), shownTiles = new HashMap<>();
    private final Map<Point, TileObjects> loadedObjects = new HashMap<>();
    private final Set<Point> staleObjects = new HashSet<>(), loadingObjects = new HashSet<>();
    /** The tiles of which only the caves have been loaded, because there was no room for the rest. */
    private final Set<Point> incompleteObjects = new HashSet<>();
    /** Tiles of which the terrain has to be combined with the objects again. */
    private final Set<Point> unmergedTiles = new HashSet<>();
    private final Set<Point> staleTiles = new HashSet<>(), loadingTiles = new HashSet<>();
    /** Tiles which have been changed recently and will become stale soon. */
    private final Map<Point, Edit> editedTiles = new HashMap<>();
    /** The nearest of the {@link #staleTiles}, in order of distance. May also contain others. */
    private final Deque<Point> nextTiles = new ArrayDeque<>();
    private boolean tilesChanged;
    private long lastSceneUpdate = System.nanoTime() - SCENE_UPDATE_INTERVAL;
    private int settingsVersion;
    /** Makes the caves that will be exported, or {@code null} if those are not shown. */
    private volatile CavePreview cavePreview;
    /** How long it takes to load a tile with all details, in milliseconds. */
    private double tileLoadTime = 10.0;
    private volatile int currentSession;
    private volatile long frameVersion;

    private volatile LayerVisibilityMode layerVisibility;
    private volatile Set<Layer> hiddenLayers;
    private volatile Camera camera = new Camera(0, 0, 0, DEFAULT_YAW, DEFAULT_PITCH);
    private volatile Scene scene;
    private volatile BufferedImage frame;
    /** What is on the {@link #frame}. Guarded by {@link #images}. */
    private Scene frameScene;
    private Camera frameCamera;
    private ServerOverlay serverOverlay;
    private volatile int quality = 1;
    private volatile boolean showBlockName = true, showBlockLocation;
    private boolean moving, active = true;
    private final BlockIndicator blockIndicator = new BlockIndicator(this::repaint);

    // The fields for the tools are only changed by the event thread, except where specified otherwise

    /** {@code null} if the mouse is used for the camera only. */
    private volatile Tools tools;
    /** The tool that is selected in the main window, which may not be supported here. */
    private volatile Operation tool;
    private Brush brush;
    private int brushRadius;
    private volatile Highlight brushHighlight, preview;
    private final Runnable symmetryListener = () -> {
        updateTool();
        requestRender();
    };
    private final Consumer<Highlight> previewListener = highlight -> {
        preview = highlight;
        requestRender();
    };
    /** Where the mouse is, or {@code null} if it is somewhere else. */
    private volatile Point mouse;
    /** The location that the tool knows about. Set by the renderer. */
    private volatile Point hoverLocation;
    /** The tool that is being used right now. */
    private MouseOrTabletOperation activeTool;
    private int toolButton;
    /** What the ground looked like when the user pressed the button. */
    private volatile Scene toolScene;

    private static final double DEFAULT_YAW = Math.toRadians(30), DEFAULT_PITCH = Math.toRadians(-35), MAX_PITCH = Math.toRadians(89), MAX_OTHER_SIDE_PITCH = Math.toRadians(-8);
    private static final double DEFAULT_DISTANCE = 250;
    private static final int BYTES_PER_TILE = 400_000, BYTES_PER_MIDDLE_TILE = 16_000, BYTES_PER_FAR_TILE = 4_800;
    private static final int MAX_DETAIL_RADIUS = 24, MIN_OBJECT_RADIUS = 8, MAX_OBJECT_RADIUS = 16;
    /** How far to stay away from the floor and ceiling, and from the walls, of a cave. */
    private static final double CAMERA_MARGIN = 0.4, WALL_MARGIN = 0.3;
    /** In nanoseconds. */
    private static final long SCENE_UPDATE_INTERVAL = 100_000_000;
    private static final int REFINE_DELAY = 150;
    /** The number of milliseconds per frame to aim for while moving, and the anti-aliasing afterwards, per quality. */
    private static final int[] TARGET_FRAME_TIMES = {12, 16, 25}, REFINE_SAMPLES = {1, 2, 3};
    /** How long to wait for a pause while painting, and how often to show the terrain in the meantime, in milliseconds. */
    private static final int EDIT_PAUSE = 250, EDIT_UPDATE_INTERVAL = 1000, MIN_EDIT_UPDATE_INTERVAL = 80;
    private static final int MAX_FAST_EDITS = 100;
    private static final MemoryPoolMXBean OLD_GENERATION = ManagementFactory.getMemoryPoolMXBeans().stream()
            .filter(pool -> (pool.getType() == MemoryType.HEAP) && pool.getName().contains("Old Gen")).findFirst().orElse(null);
    private static final int LOADER_THREADS = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
    /** In blocks. */
    private static final int MIN_CAVE_HEIGHT = 3, OTHER_CAVE_DISTANCE = 40;
    private static final List<Integer> MOVEMENT_KEYS = Arrays.asList(VK_W, VK_A, VK_S, VK_D, VK_Q, VK_E, VK_SPACE, VK_UP, VK_DOWN, VK_LEFT, VK_RIGHT);
    private static final Logger logger = LoggerFactory.getLogger(PerspectiveView.class);
    private static final long serialVersionUID = 1L;

    /** A location that also knows how high it is. */
    private static final class Location extends Point {
        Location(int x, int y, int height) {
            super(x, y);
            this.height = height;
        }

        // Only the column matters for equality, because tools that don't look at the height should not be bothered

        final int height;

        private static final long serialVersionUID = 1L;
    }

    /** The connection to the tools in the main window. */
    interface Tools {
        /** Get the selected tool, or {@code null} if there is none, or if it is not for this dimension. */
        Operation getTool();

        /** Make the brush smaller or larger. */
        void changeRadius(int steps, boolean byOne);

        /** Another tool has been selected. */
        void toolChanged();
    }

    private static final class Edit {
        Edit(long now) {
            updated = now;
        }

        long last, updated;
        /** Whether the tile itself has been changed, as opposed to only the ones around it. */
        boolean itself;
    }

    private final class MouseHandler extends MouseAdapter {
        @Override
        public void mousePressed(MouseEvent e) {
            requestFocusInWindow();
            if (start != null) {
                // Another button while already looking around
                return;
            }
            if (tools != null) {
                setMouse(e.getPoint());
                if (! SwingUtilities.isMiddleMouseButton(e)) {
                    startTool(e);
                    return;
                }
            }
            previousX = e.getX();
            previousY = e.getY();
            pivot = isLookButton(e) ? getPivot(getWidth() / 2, getHeight() / 2) : getPivot(e.getX(), flip(e.getY()));
            orbit = orbiting;
        }

        @Override
        public void mouseReleased(MouseEvent e) {
            if ((activeTool != null) && (e.getButton() == toolButton)) {
                stopTool();
                if (! contains(e.getPoint())) {
                    setMouse(null);
                }
            }
            if (isLookButton(e)) {
                stop();
            }
        }

        @Override
        public void mouseMoved(MouseEvent e) {
            if (tools != null) {
                setMouse(e.getPoint());
            }
        }

        @Override
        public void mouseExited(MouseEvent e) {
            // While using a tool this may only be temporary
            if ((tools != null) && (activeTool == null)) {
                setMouse(null);
            }
        }

        /** Whether the camera is being turned by dragging the mouse. */
        boolean isLooking() {
            return start != null;
        }

        private boolean isLookButton(MouseEvent e) {
            return (tools != null) ? SwingUtilities.isMiddleMouseButton(e) : SwingUtilities.isLeftMouseButton(e);
        }

        @Override
        public void mouseDragged(MouseEvent e) {
            if ((tools != null) && (start == null)) {
                setMouse(e.getPoint());
            }
            if ((pivot == null) || ((tools != null) && (! SwingUtilities.isMiddleMouseButton(e)))) {
                return;
            }
            final boolean rotate = isLookButton(e);
            if (rotate && (start == null) && isShowing() && (getGraphicsConfiguration() != null)) {
                start = new Point(previousX, previousY);
                SwingUtilities.convertPointToScreen(start, PerspectiveView.this);
                canMovePointer = true;
                failures = 0;
                setCursor(getHiddenCursor());
            }
            if ((moved != null) && (moved.distanceSq(e.getPoint()) < e.getPoint().distanceSq(previousX, previousY))) {
                // This is the pointer having been put back, not the user moving the mouse
                previousX = moved.x;
                previousY = moved.y;
                moved = null;
            }
            final int dx = e.getX() - previousX, dy = (e.getY() - previousY) * (upsideDown ? -1 : 1);
            previousX = e.getX();
            previousY = e.getY();
            synchronized (cameraLock) {
                drag(rotate, dx, dy);
            }
            if ((start != null) && canMovePointer && (moved == null)) {
                keepPointerInside();
            }
        }

        /**
         * Show the mouse pointer again, where it was when the user started looking around.
         */
        void stop() {
            pivot = null;
            moved = null;
            if (start != null) {
                if (canMovePointer) {
                    movePointer(start);
                }
                start = null;
                setCursor(getNormalCursor());
                requestRender();
            }
        }

        /**
         * Put the hidden mouse pointer back in the middle if it has moved far from it, so that it never reaches the edge
         * of the screen, where it would stop.
         */
        private void keepPointerInside() {
            final Rectangle visible = new Rectangle(getLocationOnScreen(), getSize()).intersection(getGraphicsConfiguration().getBounds());
            final Point middle = new Point((int) visible.getCenterX(), (int) visible.getCenterY());
            final Point pointer = new Point(previousX, previousY);
            SwingUtilities.convertPointToScreen(pointer, PerspectiveView.this);
            final int margin = Math.min(visible.width, visible.height) / 4;
            if ((margin < MIN_POINTER_MARGIN) || (pointer.distance(middle) <= margin)) {
                return;
            }
            // Where it ends up can be a little different if the display is scaled. It may also not be possible at all
            final Point result = movePointer(middle);
            if ((result != null) && (result.distance(middle) <= margin / 2.0)) {
                SwingUtilities.convertPointFromScreen(result, PerspectiveView.this);
                moved = result;
                failures = 0;
            } else if (++failures >= MAX_FAILURES) {
                // Not just the user moving the mouse at the same moment
                logger.warn("The mouse pointer cannot be kept inside the 3D view; it is at {} instead of {}", result, middle);
                canMovePointer = false;
                setCursor(getNormalCursor());
            }
        }

        /**
         * Move the mouse pointer to a location on the screen.
         *
         * @return Where it is now, or {@code null} if it could not be moved.
         */
        private Point movePointer(Point location) {
            try {
                if (robot == null) {
                    robot = new Robot();
                }
                robot.mouseMove(location.x, location.y);
                final PointerInfo pointerInfo = MouseInfo.getPointerInfo();
                return (pointerInfo != null) ? pointerInfo.getLocation() : null;
            } catch (AWTException | SecurityException e) {
                logger.warn("Could not move the mouse pointer", e);
                return null;
            }
        }

        private Cursor getHiddenCursor() {
            if (hiddenCursor == null) {
                hiddenCursor = getToolkit().createCustomCursor(new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB), new Point(0, 0), "hidden");
            }
            return hiddenCursor;
        }

        private void drag(boolean rotate, int dx, int dy) {
            if (rotate && orbit) {
                orbit(pivot, dx * ROTATE_SPEED, -dy * ROTATE_SPEED);
            } else if (rotate) {
                // Look around, like in the game
                setCamera(camera.x, camera.y, camera.z, camera.yaw + dx * LOOK_SPEED, camera.pitch - dy * LOOK_SPEED);
            } else {
                // Move horizontally, such that the terrain follows the mouse
                final double blocksPerPixel = pivot[3] * 2.0 * Math.tan(PerspectiveRenderer.FIELD_OF_VIEW / 2) / Math.max(getHeight(), 1);
                final double right = -dx * blocksPerPixel, forward = dy * blocksPerPixel / Math.max(Math.abs(Math.sin(camera.pitch)), 0.35);
                setCamera(camera.x + camera.rightX * right + Math.sin(camera.yaw) * forward,
                        camera.y + camera.rightY * right - Math.cos(camera.yaw) * forward,
                        camera.z, camera.yaw, camera.pitch);
            }
        }

        @Override
        public void mouseWheelMoved(MouseWheelEvent e) {
            if ((tools != null) && (e.isControlDown() || e.isMetaDown())) {
                if ((e.getWheelRotation() != 0) && (tool instanceof EditBuilds)) {
                    ((EditBuilds) tool).changeHeight(-e.getWheelRotation());
                } else if (e.getWheelRotation() != 0) {
                    tools.changeRadius(e.getWheelRotation(), e.isShiftDown());
                    updateTool();
                }
                return;
            }
            synchronized (cameraLock) {
                zoom(e.getX(), flip(e.getY()), -e.getPreciseWheelRotation());
            }
        }

        private int flip(int y) {
            return upsideDown ? getHeight() - 1 - y : y;
        }

        private int previousX, previousY;
        private double[] pivot;
        private boolean orbit, canMovePointer;
        /** Where on the screen the user started looking around, if they are. */
        private volatile Point start;
        /** Where the pointer has been put, until the event for that has arrived. */
        private Point moved;
        private Robot robot;
        private Cursor hiddenCursor;

        private int failures;

        private static final int MIN_POINTER_MARGIN = 20, MAX_FAILURES = 5;
        /** In radians per pixel. */
        private static final double ROTATE_SPEED = 0.006, LOOK_SPEED = 0.003;
    }
}
