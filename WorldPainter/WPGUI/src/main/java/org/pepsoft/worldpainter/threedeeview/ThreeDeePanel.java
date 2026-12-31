/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */
package org.pepsoft.worldpainter.threedeeview;

import org.pepsoft.minecraft.Direction;
import org.pepsoft.util.ProgressReceiver;
import org.pepsoft.util.ProgressReceiver.OperationCancelled;
import org.pepsoft.util.swing.ProgressDialog;
import org.pepsoft.util.swing.ProgressTask;
import org.pepsoft.worldpainter.axiom.LineIcon;
import org.pepsoft.worldpainter.App;
import org.pepsoft.worldpainter.ColourScheme;
import org.pepsoft.worldpainter.Configuration;
import org.pepsoft.worldpainter.CoordinateTransform;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.Tile;
import org.pepsoft.worldpainter.World2;
import org.pepsoft.worldpainter.biomeschemes.CustomBiomeManager;
import org.pepsoft.worldpainter.layers.Layer;
import org.pepsoft.worldpainter.operations.Operation;
import org.pepsoft.worldpainter.sync.CameraSender;
import org.pepsoft.worldpainter.sync.ExistingMap;
import org.pepsoft.worldpainter.sync.ServerView;
import org.pepsoft.worldpainter.threedeeview.Tile3DRenderer.LayerVisibilityMode;
import org.pepsoft.worldpainter.util.BetterAction;
import org.pepsoft.worldpainter.util.ImageUtils;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.pepsoft.util.swing.MessageUtils.beepAndShowError;
import static org.pepsoft.worldpainter.App.INT_NUMBER_FORMAT;
import static org.pepsoft.worldpainter.Constants.DIM_NORMAL;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE;
import static org.pepsoft.worldpainter.Dimension.Anchor.NORMAL_DETAIL;
import static org.pepsoft.worldpainter.threedeeview.Tile3DRenderer.LayerVisibilityMode.*;
import static org.pepsoft.worldpainter.threedeeview.ThreeDeePanel.Placement.BESIDE_MAP;
import static org.pepsoft.worldpainter.threedeeview.ThreeDeePanel.Placement.WINDOW;

/**
 * The 3D view with its tool bar, which can be shown inside the main window or in a {@link ThreeDeeFrame window} of its own.
 *
 * @author pepijn
 */
public class ThreeDeePanel extends JPanel {
    public ThreeDeePanel(Dimension dimension, ColourScheme colourScheme, CustomBiomeManager customBiomeManager, Point initialCoords, Host host) {
        super(new BorderLayout());
        this.host = host;
        this.colourScheme = colourScheme;
        this.customBiomeManager = customBiomeManager;
        this.coords = initialCoords;
        
        scrollPane = new JScrollPane();
        
        MouseAdapter mouseAdapter = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                previousX = e.getX();
                previousY = e.getY();
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                int dx = e.getX() - previousX;
                int dy = e.getY() - previousY;
                previousX = e.getX();
                previousY = e.getY();
                JScrollBar scrollBar = scrollPane.getHorizontalScrollBar();
                scrollBar.setValue(scrollBar.getValue() - dx);
                scrollBar = scrollPane.getVerticalScrollBar();
                scrollBar.setValue(scrollBar.getValue() - dy);
            }

            @Override public void mouseClicked(MouseEvent e) {}
            @Override public void mouseReleased(MouseEvent e) {}
            @Override public void mouseEntered(MouseEvent e) {}
            @Override public void mouseExited(MouseEvent e) {}
            @Override public void mouseMoved(MouseEvent e) {}
            
            private int previousX, previousY;
        };
        scrollPane.addMouseListener(mouseAdapter);
        scrollPane.addMouseMotionListener(mouseAdapter);
        scrollPane.addMouseWheelListener(new MouseWheelListener() {
            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                if (e.getWheelRotation() < 0) {
                    if (zoom < MAX_ZOOM) {
                        ZOOM_IN_ACTION.actionPerformed(new ActionEvent(e.getSource(), ActionEvent.ACTION_PERFORMED, null, e.getWhen(), e.getModifiers()));
                    }
                } else {
                    if (zoom > MIN_ZOOM) {
                        ZOOM_OUT_ACTION.actionPerformed(new ActionEvent(e.getSource(), ActionEvent.ACTION_PERFORMED, null, e.getWhen(), e.getModifiers()));
                    }
                }
            }
        });
        
        // The perspective view or the isometric view, depending on the mode
        glassPane = new GlassPane();
        final JRootPane viewRootPane = new JRootPane();
        viewRootPane.setContentPane(viewContainer);
        viewRootPane.setGlassPane(glassPane);
        add(viewRootPane, BorderLayout.CENTER);

        helpLabel.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
        // It may not fit, but that should not keep the view from becoming small
        helpLabel.setMinimumSize(new java.awt.Dimension(0, 0));
        add(helpLabel, BorderLayout.SOUTH);

        isometricButton.setToolTipText("Switch between the perspective view and an isometric view of the whole map");
        isometricButton.addActionListener(e -> setIsometric(isometricButton.isSelected()));
        
        alwaysOnTopButton.setToolTipText("Set the 3D view window to be always on top");
        alwaysOnTopButton.addActionListener(e -> {
            final Window window = getWindow();
            if (window != null) {
                window.setAlwaysOnTop(alwaysOnTopButton.isSelected());
            }
        });
        toolsButton.addActionListener(e -> {
            toolsChanged();
            if (perspectiveView != null) {
                perspectiveView.requestFocusInWindow();
            }
        });
        optionsButton.setToolTipText("Change the view distance, quality and appearance of the 3D view");
        optionsButton.addActionListener(e -> createOptionsMenu().show(optionsButton, 0, optionsButton.getHeight()));
        fullScreenButton.setFocusable(false);
        fullScreenButton.addActionListener(e -> host.toggleFullScreen());
        setFullScreen(false);
        dockButton.setFocusable(false);
        dockButton.addActionListener(e -> host.setPlacement((placement == WINDOW) ? BESIDE_MAP : WINDOW));
        closeButton.setFocusable(false);
        closeButton.setToolTipText("Close the 3D view");
        closeButton.addActionListener(e -> host.setPlacement(null));

        toolBar.setFloatable(false);
        placementToolBar.setFloatable(false);
        for (LayerVisibilityMode mode: LayerVisibilityMode.values()) {
            final JRadioButton button = new JRadioButton(getLayerVisibilityAction(mode));
            layerVisibilityButtonGroup.add(button);
        }
        final JPanel toolBars = new JPanel(new BorderLayout());
        toolBars.add(toolBar, BorderLayout.CENTER);
        toolBars.add(placementToolBar, BorderLayout.EAST);
        // The tool bar may not fit
        toolBar.setMinimumSize(new java.awt.Dimension(0, 0));
        add(toolBars, BorderLayout.NORTH);

        ActionMap actionMap = getActionMap();
        actionMap.put("rotateLeft", ROTATE_LEFT_ACTION);
        actionMap.put("rotateRight", ROTATE_RIGHT_ACTION);
        actionMap.put("zoomIn", ZOOM_IN_ACTION);
        actionMap.put("resetZoom", RESET_ZOOM_ACTION);
        actionMap.put("zoomOut", ZOOM_OUT_ACTION);
        actionMap.put("useTools", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                toolsButton.doClick(0);
            }
        });
        actionMap.put("goToCave", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                goToCave();
            }
        });
        actionMap.put("chat", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (isChatAvailable()) {
                    perspectiveView.openChat();
                }
            }
        });
        actionMap.put("fullScreen", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (placement == WINDOW) {
                    host.toggleFullScreen();
                }
            }
        });
        actionMap.put("nextView", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                host.switchView(1);
            }
        });
        actionMap.put("previousView", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                host.switchView(-1);
            }
        });
        actionMap.put("undo", createToolsAction(App.getInstance()::getUndoAction));
        actionMap.put("redo", createToolsAction(App.getInstance()::getRedoAction));

        InputMap inputMap = getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
        inputMap.put(KeyStroke.getKeyStroke('l'), "rotateLeft");
        inputMap.put(KeyStroke.getKeyStroke('r'), "rotateRight");
        inputMap.put(KeyStroke.getKeyStroke('-'), "zoomOut");
        inputMap.put(KeyStroke.getKeyStroke('0'), "resetZoom");
        inputMap.put(KeyStroke.getKeyStroke('+'), "zoomIn");
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_T, 0), "useTools");
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_C, 0), "goToCave");
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "chat");
        // Also when for example the tools next to the view have the focus
        getInputMap(WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(KeyEvent.VK_F11, 0), "fullScreen");
        final int commandMask = Toolkit.getDefaultToolkit().getMenuShortcutKeyMask();
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_DOWN, commandMask), "nextView");
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_UP, commandMask), "previousView");
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_Z, commandMask), "undo");
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_Y, commandMask), "redo");
        inputMap.put(KeyStroke.getKeyStroke(KeyEvent.VK_Z, commandMask | InputEvent.SHIFT_DOWN_MASK), "redo");
        
        setPlacement(WINDOW);
        setDimension(dimension);
        
        cameraSender.setEnabled(Configuration.getInstance().isThreeDeeCameraShared());
        serverView.start();
    }

    /**
     * Stop showing things from and on the server, because the view is closed.
     */
    public void dispose() {
        cameraSender.setEnabled(false);
        serverView.stop();
    }

    /**
     * Prepare the view for being shown somewhere else. It is up to the invoker to put it there.
     */
    public final void setPlacement(Placement placement) {
        this.placement = placement;
        final boolean window = placement == WINDOW;
        toolBar.removeAll();
        if (window) {
            toolBar.add(alwaysOnTopButton);
        } else {
            alwaysOnTopButton.setSelected(false);
        }
        toolBar.add(isometricButton);
        toolBar.add(toolsButton);
        toolBar.add(optionsButton);
        toolBar.addSeparator();
        toolBar.add(ROTATE_LEFT_ACTION);
        toolBar.add(ROTATE_RIGHT_ACTION);
        toolBar.addSeparator();
        if (window) {
            // There is less room in the main window, and the mouse wheel does the same
            toolBar.add(ZOOM_OUT_ACTION);
            toolBar.add(RESET_ZOOM_ACTION);
            toolBar.add(ZOOM_IN_ACTION);
            toolBar.addSeparator();
        }
        toolBar.add(EXPORT_IMAGE_ACTION);
        toolBar.addSeparator();
        toolBar.add(MOVE_TO_SPAWN_ACTION);
        toolBar.add(MOVE_TO_ORIGIN_ACTION);
        if (window) {
            toolBar.addSeparator();
            toolBar.add(new JLabel("Visible layers:"));
            for (AbstractButton button: Collections.list(layerVisibilityButtonGroup.getElements())) {
                toolBar.add(button);
            }
        }
        placementToolBar.removeAll();
        if (window) {
            placementToolBar.add(fullScreenButton);
        }
        placementToolBar.add(dockButton);
        dockButton.setIcon(window ? ICON_DOCK : ICON_UNDOCK);
        dockButton.setToolTipText(window ? "Show the 3D view inside the main window, next to the map" : "Show the 3D view in its own window");
        if (! window) {
            placementToolBar.add(closeButton);
        }
        toolsButton.setToolTipText(window ? "Use the tools here, with the left and right mouse buttons, and show them on the left (T)"
                : "Use the selected tool here, with the left and right mouse buttons (T)");
        revalidate();
        repaint();
    }

    /**
     * Tell the view whether the window that it is in fills the screen.
     */
    public final void setFullScreen(boolean fullScreen) {
        fullScreenButton.setIcon(fullScreen ? ICON_EXIT_FULL_SCREEN : ICON_FULL_SCREEN);
        fullScreenButton.setToolTipText(fullScreen ? "Show the title bar again (F11)" : "Fill the whole screen, without a title bar (F11)");
    }

    /**
     * Set whether the view is being moved to another window, so that it doesn't have to load everything again.
     */
    public void setMoving(boolean moving) {
        if (perspectiveView != null) {
            perspectiveView.setMoving(moving);
        }
    }

    public boolean isAlwaysOnTop() {
        return alwaysOnTopButton.isSelected();
    }

    public Placement getPlacement() {
        return placement;
    }

    /**
     * Look at the initial location again, now that the size of the view is known.
     */
    public void opened() {
        if (isometric || (! cameraRestored)) {
            moveTo(coords);
        }
    }

    /**
     * Get what the view is looking at, so that it can be {@link #setViewState(ViewState) restored} later.
     */
    public ViewState getViewState() {
        updateCoords();
        return new ViewState(isometric, rotation, zoom, coords, (perspectiveView != null) ? perspectiveView.getCameraPosition() : null);
    }

    /**
     * Look at what the view was looking at before.
     */
    public void setViewState(ViewState state) {
        coords = state.coords;
        if ((state.isometric != isometric) || (isometric && ((state.rotation != rotation) || (state.zoom != zoom)))) {
            isometric = state.isometric;
            isometricButton.setSelected(isometric);
            rotation = state.rotation;
            zoom = state.zoom;
            createView();
        }
        if ((perspectiveView != null) && (state.camera != null)) {
            perspectiveView.setCameraPosition(state.camera);
            cameraRestored = true;
        } else {
            moveTo(coords);
            // The size of the isometric view may not be known yet
            SwingUtilities.invokeLater(() -> moveTo(coords));
        }
    }

    /**
     * Temporarily stop taking part in what happens on the server, because the view is not visible.
     */
    public void setSuspended(boolean suspended) {
        this.suspended = suspended;
    }

    public void focusView() {
        final Component component = (perspectiveView != null) ? perspectiveView : scrollPane;
        component.requestFocusInWindow();
    }

    public boolean isUsingTools() {
        return toolsButton.isSelected() && toolsButton.isEnabled();
    }

    /**
     * Use the tool that is selected in the main window here, if possible.
     */
    public void useTools() {
        if (toolsButton.isEnabled() && (! toolsButton.isSelected())) {
            toolsButton.setSelected(true);
            toolsChanged();
        }
    }

    private void toolsChanged() {
        updateTools();
        updateHelp();
        host.toolsChanged();
    }

    private Window getWindow() {
        return SwingUtilities.getWindowAncestor(this);
    }

    // JComponent

    @Override
    public void addNotify() {
        super.addNotify();
        // The view has forgotten about these if it was somewhere else before
        updateTools();
        if (perspectiveView != null) {
            perspectiveView.updateServerView();
        }
    }

    @Override
    protected boolean processKeyBinding(KeyStroke keyStroke, KeyEvent event, int condition, boolean pressed) {
        if (super.processKeyBinding(keyStroke, event, condition, pressed)) {
            return true;
        }
        // These do something here when they are typed, and should not also do something in the main window when they are pressed
        return (condition == WHEN_ANCESTOR_OF_FOCUSED_COMPONENT) && (event.getID() == KeyEvent.KEY_PRESSED)
                && (getInputMap(condition).get(KeyStroke.getKeyStroke(event.getKeyChar())) != null)
                && ((event.getModifiersEx() & (InputEvent.CTRL_DOWN_MASK | InputEvent.ALT_DOWN_MASK | InputEvent.META_DOWN_MASK)) == 0);
    }

    public final Dimension getDimension() {
        return dimension;
    }

    public final void setDimension(Dimension dimension) {
        this.dimension = dimension;
        if (dimension != null) {
            createView();
            MOVE_TO_SPAWN_ACTION.setEnabled(dimension.getAnchor().equals((dimension.getWorld().getSpawnPointDimension() == null) ? NORMAL_DETAIL : dimension.getWorld().getSpawnPointDimension()));
        }
    }

    private void updateTools() {
        if (perspectiveView == null) {
            return;
        }
        final Dimension dimension = this.dimension;
        perspectiveView.setTools(toolsButton.isSelected() ? new PerspectiveView.Tools() {
            @Override
            public Operation getTool() {
                final App app = App.getInstance();
                return (app.getDimension() == dimension) ? app.getMouseOperation() : null;
            }

            @Override
            public void changeRadius(int steps, boolean byOne) {
                // The same direction as on the map
                final App app = App.getInstance();
                if (steps < 0) {
                    if (byOne) {
                        app.decreaseRadiusByOne();
                    } else {
                        app.decreaseRadius(-steps);
                    }
                } else if (byOne) {
                    app.increaseRadiusByOne();
                } else {
                    app.increaseRadius(steps);
                }
            }
        } : null);
    }

    /** Create an action that does the same as one from the main window, while the tools are used here. */
    private Action createToolsAction(Supplier<Action> action) {
        return new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if ((isUsingTools() || (placement != WINDOW)) && action.get().isEnabled()) {
                    action.get().actionPerformed(e);
                }
            }
        };
    }

    /** Let the user choose the mods and resource packs, and show everything again with those. */
    private void chooseResources() {
        final Configuration config = Configuration.getInstance();
        final ResourcesDialog dialog = new ResourcesDialog(getWindow(), config.getThreeDeeResources());
        dialog.setVisible(true);
        // If a file has been replaced it has to be loaded again even after cancelling
        if (((! dialog.isCancelled()) && (! dialog.getResources().equals(config.getThreeDeeResources()))) || dialog.isContentsChanged()) {
            if (! dialog.isCancelled()) {
                config.setThreeDeeResources(dialog.getResources());
            }
            BlockTextures.reload();
            final ViewState state = getViewState();
            createView();
            setViewState(state);
        }
    }

    private JPopupMenu createOptionsMenu() {
        final Configuration config = Configuration.getInstance();
        final JPopupMenu menu = new JPopupMenu();
        final JCheckBoxMenuItem texturesItem = new JCheckBoxMenuItem("Block textures", config.isThreeDeeTextures() && BlockTextures.isAvailable());
        texturesItem.setEnabled(BlockTextures.isAvailable());
        texturesItem.setToolTipText(BlockTextures.isAvailable() ? "Show the textures from your Minecraft installation" : "Not available because no Minecraft installation was found");
        texturesItem.addActionListener(e -> {
            config.setThreeDeeTextures(texturesItem.isSelected());
            perspectiveView.loadSettings();
        });
        menu.add(texturesItem);
        final JMenuItem resourcesItem = new JMenuItem("Mods and resource packs...");
        resourcesItem.setEnabled(BlockTextures.isAvailable());
        resourcesItem.setToolTipText(BlockTextures.isAvailable() ? "Show blocks from mods, and the textures of resource packs" : "Not available because no Minecraft installation was found");
        resourcesItem.addActionListener(e -> chooseResources());
        menu.add(resourcesItem);
        final JCheckBoxMenuItem shadowsItem = new JCheckBoxMenuItem("Sun shadows", config.isThreeDeeShadows());
        shadowsItem.addActionListener(e -> {
            config.setThreeDeeShadows(shadowsItem.isSelected());
            perspectiveView.loadSettings();
        });
        menu.add(shadowsItem);
        final JCheckBoxMenuItem blockNameItem = new JCheckBoxMenuItem("Name of the block", config.isThreeDeeBlockName());
        blockNameItem.setToolTipText("Show at the top what the block in the middle of the view is, or the one under the mouse while using tools");
        blockNameItem.addActionListener(e -> {
            config.setThreeDeeBlockName(blockNameItem.isSelected());
            perspectiveView.loadSettings();
        });
        menu.add(blockNameItem);
        final JCheckBoxMenuItem blockLocationItem = new JCheckBoxMenuItem("Coordinates of the block", config.isThreeDeeBlockLocation());
        blockLocationItem.setEnabled(config.isThreeDeeBlockName());
        blockLocationItem.setToolTipText("Show the coordinates below the name of the block");
        blockLocationItem.addActionListener(e -> {
            config.setThreeDeeBlockLocation(blockLocationItem.isSelected());
            perspectiveView.loadSettings();
        });
        menu.add(blockLocationItem);
        final JCheckBoxMenuItem graphicsCardItem = new JCheckBoxMenuItem("Use the graphics card", config.isThreeDeeGraphicsCard());
        final String problem = GpuRenderer.getProblem(), device = GpuRenderer.getDevice();
        if (problem != null) {
            graphicsCardItem.setText("Use the graphics card (not working)");
            // Compilers can produce lots of messages
            graphicsCardItem.setToolTipText(problem.lines().findFirst().orElse("") + ". Turn this off and on to try again.");
        } else {
            if (device != null) {
                graphicsCardItem.setText("Use the graphics card (" + device + ")");
            }
            graphicsCardItem.setToolTipText("This is faster than using the processor. Turn it off if the 3D view doesn't look right.");
        }
        graphicsCardItem.addActionListener(e -> {
            config.setThreeDeeGraphicsCard(graphicsCardItem.isSelected());
            if (graphicsCardItem.isSelected()) {
                GpuRenderer.retry();
            }
            perspectiveView.loadSettings();
        });
        menu.add(graphicsCardItem);
        final JCheckBoxMenuItem orbitItem = new JCheckBoxMenuItem("Left mouse button orbits", config.isThreeDeeOrbiting());
        orbitItem.setToolTipText("On: dragging turns the camera around the point in the middle of the view. Off: dragging turns the camera itself, to look around");
        orbitItem.addActionListener(e -> {
            config.setThreeDeeOrbiting(orbitItem.isSelected());
            perspectiveView.loadSettings();
            updateHelp();
        });
        menu.add(orbitItem);
        final JCheckBoxMenuItem cavePreviewItem = new JCheckBoxMenuItem("Preview caves", config.isThreeDeeCavePreview());
        cavePreviewItem.setToolTipText("Show the caves that WorldPainter will make when you export or merge, from the Caves, Caverns, Chasms and Custom Cave/Tunnel layers. Loading takes longer");
        cavePreviewItem.addActionListener(e -> {
            config.setThreeDeeCavePreview(cavePreviewItem.isSelected());
            perspectiveView.refresh();
        });
        menu.add(cavePreviewItem);
        final JMenuItem caveItem = new JMenuItem("Go to the nearest cave (C)");
        caveItem.setToolTipText("Move the camera into the nearest cave that is shown. Use it again to go to another one");
        caveItem.addActionListener(e -> goToCave());
        menu.add(caveItem);
        final boolean cameraSupported = (dimension != null) && dimension.getAnchor().equals(NORMAL_DETAIL) && CameraSender.isSupported(dimension.getWorld());
        final JCheckBoxMenuItem cameraItem = new JCheckBoxMenuItem("Show my camera on the server" + ((config.isThreeDeeCameraShared() && cameraSupported && (cameraProblem != null)) ? " (not working)" : ""), config.isThreeDeeCameraShared());
        // It can always be turned off
        cameraItem.setEnabled(cameraSupported || config.isThreeDeeCameraShared());
        cameraItem.setToolTipText(! cameraSupported ? "Only for the surface of a world that was pulled from the server, or sent to it"
                : ((config.isThreeDeeCameraShared() && (cameraProblem != null)) ? cameraProblem.replace('\n', ' ') : "Players on the server see a camera where you are in the 3D view, can go to it with /wpcamera and look through it with /wpspectate"));
        cameraItem.addActionListener(e -> {
            config.setThreeDeeCameraShared(cameraItem.isSelected());
            cameraProblem = null;
            cameraTurnedOn = cameraItem.isSelected();
            cameraSender.setEnabled(cameraItem.isSelected());
        });
        menu.add(cameraItem);
        final String serverProblem = cameraSupported ? serverView.getProblem() : null;
        final JCheckBoxMenuItem playersItem = new JCheckBoxMenuItem("Players and other cameras on the server" + ((config.isThreeDeePlayers() && (serverProblem != null)) ? " (not working)" : ""), config.isThreeDeePlayers());
        playersItem.setEnabled(cameraSupported);
        playersItem.setToolTipText(! cameraSupported ? "Only for the surface of a world that was pulled from the server, or sent to it"
                : ((serverProblem != null) ? serverProblem.replace('\n', ' ') : "Show where the players are in this world on the server, and the cameras of others who use WorldPainter"));
        playersItem.addActionListener(e -> {
            config.setThreeDeePlayers(playersItem.isSelected());
            serverView.update();
        });
        menu.add(playersItem);
        final JCheckBoxMenuItem chatItem = new JCheckBoxMenuItem("Chat of the server" + ((config.isThreeDeeChat() && (serverProblem != null)) ? " (not working)" : ""), config.isThreeDeeChat());
        chatItem.setEnabled(cameraSupported);
        chatItem.setToolTipText(! cameraSupported ? "Only for the surface of a world that was pulled from the server, or sent to it"
                : ((serverProblem != null) ? serverProblem.replace('\n', ' ') : "Show what is said on the server. Press Enter in the 3D view to say something"));
        chatItem.addActionListener(e -> {
            config.setThreeDeeChat(chatItem.isSelected());
            serverView.update();
            updateHelp();
            perspectiveView.repaint();
        });
        menu.add(chatItem);
        final String cameraName = config.getThreeDeeCameraName();
        final JMenuItem cameraNameItem = new JMenuItem((cameraName != null) ? ("My name on the server: " + cameraName + "...") : "My name on the server...");
        cameraNameItem.setToolTipText("Shown above your camera and with what you say. Players can use this name with /wpcamera and /wpspectate");
        cameraNameItem.addActionListener(e -> {
            final String name = (String) JOptionPane.showInputDialog(this, "The name that players on the server see above your camera,\nand in front of what you say in the chat.\nLetters, digits, spaces and _ . - (at most " + CameraSender.MAX_NAME_LENGTH + "). Leave it empty for no name.\nThis needs version 1.6.0 or later of the WorldPainterSync plugin.", "My Name on the Server", JOptionPane.PLAIN_MESSAGE, null, null, (cameraName != null) ? cameraName : "");
            if (name != null) {
                final String cleanName = CameraSender.cleanName(name);
                config.setThreeDeeCameraName(cleanName.isEmpty() ? null : cleanName);
            }
        });
        menu.add(cameraNameItem);
        if ((dimension != null) && (ExistingMap.get(dimension.getWorld()) != null)) {
            menu.addSeparator();
            addExistingMapItem(menu, "Trees and plants on the server", "Show the trees and plants that were on the server when this world was pulled", config.isThreeDeeExistingPlants(), config::setThreeDeeExistingPlants);
            addExistingMapItem(menu, "Buildings on the server", "Show the buildings that were on the server when this world was pulled", config.isThreeDeeExistingBuildings(), config::setThreeDeeExistingBuildings);
            addExistingMapItem(menu, "Caves and overhangs on the server", ExistingMap.get(dimension.getWorld()).hasCaves()
                    ? "Show the caves and overhangs that were on the server when this world was pulled. You can fly into them"
                    : "This world was pulled by an older version of WorldPainter, without the caves. Pull it again to see them", config.isThreeDeeExistingCaveShapes(), config::setThreeDeeExistingCaveShapes);
            addExistingMapItem(menu, "Orange markers above caves", "Colour the ground orange where there is a cave or another open space close below it on the server", config.isThreeDeeExistingCaves(), config::setThreeDeeExistingCaves);
        }
        menu.addSeparator();
        final JMenu distanceMenu = new JMenu("View distance");
        for (int distance: VIEW_DISTANCES) {
            final JMenuItem item = new JRadioButtonMenuItem(INT_NUMBER_FORMAT.format(distance) + " blocks", distance == config.getThreeDeeViewDistance());
            item.addActionListener(e -> {
                config.setThreeDeeViewDistance(distance);
                final PerspectiveView previousView = perspectiveView;
                createView();
                perspectiveView.copyCamera(previousView);
            });
            if (distance > PerspectiveView.getMaxViewDistance()) {
                item.setEnabled(false);
                item.setToolTipText("There is not enough memory available for this distance");
            }
            distanceMenu.add(item);
        }
        distanceMenu.addSeparator();
        final JMenuItem objectsItem = new JMenuItem("Trees and other objects: up to " + INT_NUMBER_FORMAT.format(perspectiveView.getObjectDistance()) + " blocks");
        objectsItem.setToolTipText("Further away only the ground and the outlines of the buildings on the server are shown, to save memory");
        objectsItem.setEnabled(false);
        distanceMenu.add(objectsItem);
        menu.add(distanceMenu);
        final JMenu qualityMenu = new JMenu("Quality");
        for (int i = 0; i < QUALITIES.length; i++) {
            final int quality = i;
            final JMenuItem item = new JRadioButtonMenuItem(QUALITIES[i], i == config.getThreeDeeQuality());
            item.addActionListener(e -> {
                config.setThreeDeeQuality(quality);
                perspectiveView.loadSettings();
            });
            qualityMenu.add(item);
        }
        menu.add(qualityMenu);
        if (placement != WINDOW) {
            // These are on the tool bar otherwise
            final JMenu layersMenu = new JMenu("Visible layers");
            for (LayerVisibilityMode mode: LayerVisibilityMode.values()) {
                final JMenuItem item = new JRadioButtonMenuItem(getLayerVisibilityAction(mode));
                item.setSelected(mode == layerVisibility);
                layersMenu.add(item);
            }
            menu.add(layersMenu);
        } else {
            final JCheckBoxMenuItem toolPanelItem = new JCheckBoxMenuItem("Show the tools on the left", host.isToolPanelEnabled());
            toolPanelItem.setToolTipText("Show the tools, brushes and settings of the main window here while the tools are used");
            toolPanelItem.addActionListener(e -> host.setToolPanelEnabled(toolPanelItem.isSelected()));
            menu.add(toolPanelItem);
        }
        return menu;
    }

    private void addExistingMapItem(JPopupMenu menu, String name, String toolTip, boolean selected, Consumer<Boolean> setter) {
        final JCheckBoxMenuItem item = new JCheckBoxMenuItem(name, selected);
        item.setToolTipText(toolTip);
        item.addActionListener(e -> {
            setter.accept(item.isSelected());
            perspectiveView.refresh();
        });
        menu.add(item);
    }

    /**
     * Create the view for the current mode and dimension, replacing the existing one, if any.
     */
    private void createView() {
        viewContainer.removeAll();
        threeDeeView = null;
        perspectiveView = null;
        if (isometric) {
            threeDeeView = new ThreeDeeView(dimension, colourScheme, customBiomeManager, rotation, zoom);
            threeDeeView.setLayerVisibility(layerVisibility);
            threeDeeView.setHiddenLayers(hiddenLayers);
            scrollPane.setViewportView(threeDeeView);
            viewContainer.add(scrollPane, BorderLayout.CENTER);
            glassPane.setRotation(DIRECTIONS[rotation], dimension.getAnchor().invert);
        } else {
            scrollPane.setViewportView(null);
            perspectiveView = new PerspectiveView(dimension, colourScheme, customBiomeManager, layerVisibility, hiddenLayers);
            if (coords != null) {
                perspectiveView.moveTo(coords.x, coords.y);
            }
            perspectiveView.setServerView(serverView);
            viewContainer.add(perspectiveView, BorderLayout.CENTER);
            updateTools();
        }
        glassPane.setVisible(isometric);
        optionsButton.setEnabled(! isometric);
        if (toolsButton.isEnabled() == isometric) {
            toolsButton.setEnabled(! isometric);
            host.toolsChanged();
        }
        updateHelp();
        ZOOM_IN_ACTION.setEnabled((! isometric) || (zoom < MAX_ZOOM));
        ZOOM_OUT_ACTION.setEnabled((! isometric) || (zoom > MIN_ZOOM));
        RESET_ZOOM_ACTION.setEnabled((! isometric) || (zoom != 1));
        viewContainer.revalidate();
        viewContainer.repaint();
        if (perspectiveView != null) {
            perspectiveView.requestFocusInWindow();
        }
    }

    private void cameraStatusChanged(String problem) {
        cameraProblem = problem;
        if (cameraTurnedOn) {
            cameraTurnedOn = false;
            if (problem != null) {
                beepAndShowError(this, "Your camera could not be shown on the server.\n\n" + problem + "\n\nWorldPainter will keep trying while the option is on.", "Camera");
            }
        }
    }

    private boolean isChatAvailable() {
        return (perspectiveView != null) && Configuration.getInstance().isThreeDeeChat() && CameraSender.isSupported(perspectiveView.getServerWorld());
    }

    private void goToCave() {
        if ((perspectiveView != null) && (! perspectiveView.goToCave())) {
            Toolkit.getDefaultToolkit().beep();
        }
    }

    private void updateHelp() {
        final String chatHelp = isChatAvailable() ? "   |   Enter - Chat" : "";
        if ((! isometric) && toolsButton.isSelected()) {
            helpLabel.setText("LMB - Use tool   |   RMB - Opposite   |   MMB - Look   |   T - Tools off   |   Ctrl+Wheel - Brush size, or height of a build   |   Wheel - Zoom   |   WASD - Fly   |   Q/E - Down/Up   |   Shift - Faster" + chatHelp);
            helpLabel.setToolTipText(helpLabel.getText());
            return;
        }
        helpLabel.setText(isometric ? "Drag - Move   |   Wheel - Zoom" : ((Configuration.getInstance().isThreeDeeOrbiting() ? "LMB - Orbit" : "LMB - Look") + "   |   RMB - Move   |   Wheel - Zoom   |   WASD - Fly   |   Q/E - Down/Up   |   Shift - Faster   |   T - Use tools" + chatHelp));
        // It may not fit
        helpLabel.setToolTipText(helpLabel.getText());
    }

    private void setIsometric(boolean isometric) {
        if (isometric == this.isometric) {
            return;
        }
        // Keep looking at the same location
        updateCoords();
        this.isometric = isometric;
        if (dimension != null) {
            createView();
            SwingUtilities.invokeLater(() -> moveTo(coords));
        }
    }

    private void updateCoords() {
        if (perspectiveView != null) {
            coords = perspectiveView.getFocusPoint();
        } else if ((threeDeeView != null) && (threeDeeView.getCentreMostTile() != null)) {
            final Tile tile = threeDeeView.getCentreMostTile();
            coords = new Point(tile.getX() * TILE_SIZE + TILE_SIZE / 2, tile.getY() * TILE_SIZE + TILE_SIZE / 2);
        }
    }

    public void setHiddenLayers(Set<Layer> hiddenLayers) {
        this.hiddenLayers = hiddenLayers;
        if (threeDeeView != null) {
            threeDeeView.setHiddenLayers(hiddenLayers);
        }
        if (perspectiveView != null) {
            perspectiveView.setHiddenLayers(hiddenLayers);
        }
    }

    public void resetAlwaysOnTop() {
        if ((placement == WINDOW) && alwaysOnTopButton.isSelected()) {
            alwaysOnTopButton.doClick(0);
        }
    }

    public void moveTo(Point coords) {
        this.coords = coords;
        if (threeDeeView != null) {
            threeDeeView.moveTo(coords.x, coords.y);
        } else if (perspectiveView != null) {
            perspectiveView.moveTo(coords.x, coords.y);
        }
    }

    public void refresh(boolean clear) {
        if (threeDeeView != null) {
            threeDeeView.refresh(clear);
        }
        if (perspectiveView != null) {
            perspectiveView.refresh();
        }
    }

    /**
     * Show what has changed on some tiles.
     */
    public void refresh(Set<Point> tiles) {
        if (threeDeeView != null) {
            threeDeeView.refresh(false);
        }
        if (perspectiveView != null) {
            perspectiveView.refresh(tiles);
        }
    }

    private boolean imageFitsInJavaArray(Rectangle imageBounds) {
        final long area = (long) imageBounds.width * imageBounds.height;
        return (area >= 0L) && (area <= Integer.MAX_VALUE);
    }

    private void setLayerVisibility(LayerVisibilityMode layerVisibility) {
        this.layerVisibility = layerVisibility;
        if (threeDeeView != null) {
            threeDeeView.setLayerVisibility(layerVisibility);
        }
        if (perspectiveView != null) {
            perspectiveView.setLayerVisibility(layerVisibility);
        }
    }

    private Action getLayerVisibilityAction(LayerVisibilityMode mode) {
        switch (mode) {
            case NONE:
                return NO_LAYERS_ACTION;
            case SYNC:
                return SYNC_LAYERS_ACTION;
            case SURFACE:
                return SURFACE_LAYERS_ACTION;
            default:
                throw new IllegalArgumentException(mode.toString());
        }
    }

    private final Action ROTATE_LEFT_ACTION = new BetterAction("rotate3DViewLeft", "Rotate left", ICON_ROTATE_LEFT) {
        {
            setShortDescription("Rotate the view anticlockwise (l)");
        }
        
        @Override
        public void performAction(ActionEvent e) {
            if (perspectiveView != null) {
                perspectiveView.rotate(-Math.PI / 4);
                return;
            }
            rotation--;
            if (rotation < 0) {
                rotation = 3;
            }
            final Tile centreMostTile = threeDeeView.getCentreMostTile();
            if (centreMostTile != null) {
                threeDeeView = new ThreeDeeView(dimension, colourScheme, customBiomeManager, rotation, zoom);
                threeDeeView.setLayerVisibility(layerVisibility);
                threeDeeView.setHiddenLayers(hiddenLayers);
                scrollPane.setViewportView(threeDeeView);
//                scrollPane.getViewport().setViewPosition(new Point((threeDeeView.getWidth() - scrollPane.getWidth()) / 2, (threeDeeView.getHeight() - scrollPane.getHeight()) / 2));
                threeDeeView.moveToTile(centreMostTile);
                glassPane.setRotation(DIRECTIONS[rotation], dimension.getAnchor().invert);
            }
        }
        
        private static final long serialVersionUID = 1L;
    };
    
    private final Action ROTATE_RIGHT_ACTION = new BetterAction("rotate3DViewRight", "Rotate right", ICON_ROTATE_RIGHT) {
        {
            setShortDescription("Rotate the view clockwise (r)");
        }
        
        @Override
        public void performAction(ActionEvent e) {
            if (perspectiveView != null) {
                perspectiveView.rotate(Math.PI / 4);
                return;
            }
            rotation++;
            if (rotation > 3) {
                rotation = 0;
            }
            final Tile centreMostTile = threeDeeView.getCentreMostTile();
            if (centreMostTile != null) {
                threeDeeView = new ThreeDeeView(dimension, colourScheme, customBiomeManager, rotation, zoom);
                threeDeeView.setLayerVisibility(layerVisibility);
                threeDeeView.setHiddenLayers(hiddenLayers);
                scrollPane.setViewportView(threeDeeView);
//                scrollPane.getViewport().setViewPosition(new Point((threeDeeView.getWidth() - scrollPane.getWidth()) / 2, (threeDeeView.getHeight() - scrollPane.getHeight()) / 2));
                threeDeeView.moveToTile(centreMostTile);
                glassPane.setRotation(DIRECTIONS[rotation], dimension.getAnchor().invert);
            }
        }
        
        private static final long serialVersionUID = 1L;
    };

    private final Action EXPORT_IMAGE_ACTION = new BetterAction("export3DViewImage", "Export image", ICON_EXPORT_IMAGE) {
        {
            setShortDescription("Export to an image file");
        }
        
        @Override
        public void performAction(ActionEvent e) {
            final Rectangle imageBounds = (threeDeeView != null) ? threeDeeView.getImageBounds() : null;
            if ((imageBounds != null) && (! imageFitsInJavaArray(imageBounds))) {
                beepAndShowError(getWindow(), "The 3D image is too large to export to an image.\nThe area (width x height) may not be more than " + INT_NUMBER_FORMAT.format(Integer.MAX_VALUE), "3D Image Too Large");
                return;
            }
            final String defaultname = dimension.getWorld().getName().replaceAll("\\s", "").toLowerCase() + ((dimension.getAnchor().dim == DIM_NORMAL) ? "" : ("_" + dimension.getName().toLowerCase())) + "_3d.png";
            File selectedFile = ImageUtils.selectImageForSave(getWindow(), "image file", new File(defaultname));
            if (selectedFile != null) {
                final String type;
                int p = selectedFile.getName().lastIndexOf('.');
                if (p != -1) {
                    type = selectedFile.getName().substring(p + 1).toUpperCase();
                } else {
                    type = "PNG";
                    selectedFile = new File(selectedFile.getParentFile(), selectedFile.getName() + ".png");
                }
                if (selectedFile.exists()) {
                    if (JOptionPane.showConfirmDialog(getWindow(), "The file already exists!\nDo you want to overwrite it?", "Overwrite File?", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
                        return;
                    }
                }
                final File file = selectedFile;
                Boolean result = ProgressDialog.executeTask(getWindow(), new ProgressTask<Boolean>() {
                        @Override
                        public String getName() {
                            return "Exporting image...";
                        }

                        @Override
                        public Boolean execute(ProgressReceiver progressReceiver) throws OperationCancelled {
                            try {
                                final BufferedImage image;
                                if (imageBounds != null) {
                                    image = threeDeeView.getImage(imageBounds, progressReceiver);
                                } else {
                                    // Export what is currently in view, at double the resolution
                                    image = perspectiveView.renderImage(perspectiveView.getWidth() * 2, perspectiveView.getHeight() * 2);
                                }
                                return ImageIO.write(image, type, file);
                            } catch (IOException e) {
                                throw new RuntimeException("I/O error while exporting image", e);
                            }
                        }
                    });
                if ((result != null) && result.equals(Boolean.FALSE)) {
                    JOptionPane.showMessageDialog(getWindow(), "Format " + type + " not supported!");
                }
            }
        }
        
        private static final long serialVersionUID = 1L;
    };
    
    private final Action MOVE_TO_SPAWN_ACTION = new BetterAction("move3DViewToSpawn", "Move to spawn", ICON_MOVE_TO_SPAWN) {
        {
            setShortDescription("Move the view to the spawn location");
        }
        
        @Override
        public void performAction(ActionEvent e) {
            if (dimension.getAnchor().dim == DIM_NORMAL) {
                Point spawn = dimension.getWorld().getSpawnPoint();
                moveTo(spawn);
            }
        }
        
        private static final long serialVersionUID = 1L;
    };
    
    private final Action MOVE_TO_ORIGIN_ACTION = new BetterAction("move3DViewToOrigin", "Move to origin", ICON_MOVE_TO_ORIGIN) {
        {
            setShortDescription("Move the view to the origin (coordinates 0,0)");
        }
        
        @Override
        public void performAction(ActionEvent e) {
            moveTo(new Point(0, 0));
        }
        
        private static final long serialVersionUID = 1L;
    };
    
    private final Action ZOOM_IN_ACTION = new BetterAction("zoom3DViewIn", "Zoom in", ICON_ZOOM_IN) {
        {
            setShortDescription("Zoom in");
        }
        
        @Override
        public void performAction(ActionEvent e) {
            if (perspectiveView != null) {
                perspectiveView.zoom(2);
                return;
            }
            final Rectangle visibleRect = threeDeeView.getVisibleRect();
            zoom++;
            threeDeeView.setZoom(zoom);
            visibleRect.x *= 2;
            visibleRect.y *= 2;
            visibleRect.x += visibleRect.width / 2;
            visibleRect.y += visibleRect.height / 2;
            SwingUtilities.invokeLater(new Runnable() {
                @Override
                public void run() {
                    threeDeeView.scrollRectToVisible(visibleRect);
                }
            });
            if (zoom >= MAX_ZOOM) {
                setEnabled(false);
            }
            ZOOM_OUT_ACTION.setEnabled(true);
            RESET_ZOOM_ACTION.setEnabled(zoom != 1);
        }
        
        private static final long serialVersionUID = 1L;
    };
    
    private final Action RESET_ZOOM_ACTION = new BetterAction("reset3DViewZoom", "Reset zoom", ICON_RESET_ZOOM) {
        {
            setShortDescription("Reset the zoom level and angle");
            setEnabled(false);
        }
        
        @Override
        public void performAction(ActionEvent e) {
            if (perspectiveView != null) {
                perspectiveView.reset();
                return;
            }
            final Rectangle visibleRect = threeDeeView.getVisibleRect();
            if (zoom < 1) {
                while (zoom < 1) {
                    zoom++;
                    visibleRect.x *= 2;
                    visibleRect.y *= 2;
                    visibleRect.x += visibleRect.width / 2;
                    visibleRect.y += visibleRect.height / 2;
                }
                threeDeeView.setZoom(zoom);
                SwingUtilities.invokeLater(new Runnable() {
                    @Override
                    public void run() {
                        threeDeeView.scrollRectToVisible(visibleRect);
                    }
                });
            } else if (zoom > 1) {
                while (zoom > 1) {
                    zoom--;
                    visibleRect.x /= 2;
                    visibleRect.y /= 2;
                    visibleRect.x -= visibleRect.width / 4;
                    visibleRect.y -= visibleRect.height / 4;
                }
                threeDeeView.setZoom(zoom);
                SwingUtilities.invokeLater(new Runnable() {
                    @Override
                    public void run() {
                        threeDeeView.scrollRectToVisible(visibleRect);
                    }
                });
            }
            ZOOM_IN_ACTION.setEnabled(true);
            ZOOM_OUT_ACTION.setEnabled(true);
            setEnabled(false);
        }
        
        private static final long serialVersionUID = 1L;
    };
    
    private final Action ZOOM_OUT_ACTION = new BetterAction("zoom3DViewOut", "Zoom out", ICON_ZOOM_OUT) {
        {
            setShortDescription("Zoom out");
        }
        
        @Override
        public void performAction(ActionEvent e) {
            if (perspectiveView != null) {
                perspectiveView.zoom(-2);
                return;
            }
            final Rectangle visibleRect = threeDeeView.getVisibleRect();
            zoom--;
            threeDeeView.setZoom(zoom);
            visibleRect.x /= 2;
            visibleRect.y /= 2;
            visibleRect.x -= visibleRect.width / 4;
            visibleRect.y -= visibleRect.height / 4;
            SwingUtilities.invokeLater(new Runnable() {
                @Override
                public void run() {
                    threeDeeView.scrollRectToVisible(visibleRect);
                }
            });
            if (zoom <= MIN_ZOOM) {
                setEnabled(false);
            }
            ZOOM_IN_ACTION.setEnabled(true);
            RESET_ZOOM_ACTION.setEnabled(zoom != 1);
        }
        
        private static final long serialVersionUID = 1L;
    };

    private final Action NO_LAYERS_ACTION = new BetterAction("layerVisibilityNone", "None") {
        {
            setShortDescription("Show no layers");
        }

        @Override
        protected void performAction(ActionEvent e) {
            setLayerVisibility(NONE);
        }
    };

    private final Action SYNC_LAYERS_ACTION = new BetterAction("layerVisibilitySync", "Sync") {
        {
            setShortDescription("Synchronise layer visibility with editor");
        }

        @Override
        protected void performAction(ActionEvent e) {
            setLayerVisibility(SYNC);
        }
    };

    private final Action SURFACE_LAYERS_ACTION = new BetterAction("layerVisibilitySurface", "Surface") {
        {
            setShortDescription("Show all above-ground layers");
            setSelected(true);
        }

        @Override
        protected void performAction(ActionEvent e) {
            setLayerVisibility(SURFACE);
        }
    };

    private final JScrollPane scrollPane;
    private final GlassPane glassPane;
    private final CustomBiomeManager customBiomeManager;
    private final ButtonGroup layerVisibilityButtonGroup = new ButtonGroup();
    private final Host host;
    private Placement placement;
    private final JToolBar toolBar = new JToolBar(), placementToolBar = new JToolBar();
    private final JButton fullScreenButton = new JButton(), dockButton = new JButton(), closeButton = new JButton(ICON_CLOSE);
    private final JToggleButton alwaysOnTopButton = new JToggleButton(ICON_ALWAYS_ON_TOP);
    private Dimension dimension;
    private final JToggleButton isometricButton = new JToggleButton("Isometric");
    private final JToggleButton toolsButton = new JToggleButton("Use tools");
    private final JButton optionsButton = new JButton("Options");
    private final JPanel viewContainer = new JPanel(new BorderLayout());
    private final JLabel helpLabel = new JLabel(" ");
    /** The isometric view, or {@code null} if the perspective view is active. */
    private ThreeDeeView threeDeeView;
    /** The perspective view, or {@code null} if the isometric view is active. */
    private volatile PerspectiveView perspectiveView;
    /** Whether the view is hidden because it is closed in the current tab. */
    private volatile boolean suspended;
    private final CameraSender cameraSender = new CameraSender(() -> {
        final PerspectiveView view = perspectiveView;
        return ((view != null) && (! suspended)) ? view.getServerCamera() : null;
    }, this::cameraStatusChanged);
    private final ServerView serverView = new ServerView(new ServerView.Host() {
        @Override
        public World2 getWorld() {
            final PerspectiveView view = perspectiveView;
            return (view != null) ? view.getServerWorld() : null;
        }

        @Override
        public String getCameraId() {
            return cameraSender.getId();
        }

        @Override
        public boolean isVisible() {
            final Window window = getWindow();
            return isShowing() && ((! (window instanceof Frame)) || ((((Frame) window).getExtendedState() & Frame.ICONIFIED) == 0));
        }

        @Override
        public void updated() {
            SwingUtilities.invokeLater(() -> {
                if (perspectiveView != null) {
                    perspectiveView.updateServerView();
                }
            });
        }
    });
    /** Why the camera is not shown on the server, if it should be. */
    private String cameraProblem;
    /** Whether the user has just turned it on, and should be told whether that worked. */
    private boolean cameraTurnedOn;
    /** Whether the camera is where it was before, instead of at the initial location. */
    private boolean cameraRestored;
    private boolean isometric;
    private ColourScheme colourScheme;
    private int rotation = 3, zoom = 1;
    private Point coords;
    private LayerVisibilityMode layerVisibility = SURFACE;
    private Set<Layer> hiddenLayers;
    
    private static final Direction[] DIRECTIONS = {Direction.EAST, Direction.SOUTH, Direction.WEST, Direction.NORTH};
    
    private static final Icon ICON_ROTATE_LEFT    = LineIcon.load("arrow_rotate_anticlockwise");
    private static final Icon ICON_ROTATE_RIGHT   = LineIcon.load("arrow_rotate_clockwise");
    private static final Icon ICON_EXPORT_IMAGE   = LineIcon.load("picture_save");
    private static final Icon ICON_MOVE_TO_SPAWN  = LineIcon.load("spawn_red");
    private static final Icon ICON_MOVE_TO_ORIGIN = LineIcon.load("arrow_in");
    private static final Icon ICON_ALWAYS_ON_TOP  = LineIcon.load("lock");
    private static final Icon ICON_ZOOM_IN        = LineIcon.load("magnifier_zoom_in");
    private static final Icon ICON_RESET_ZOOM     = LineIcon.load("magnifier");
    private static final Icon ICON_ZOOM_OUT       = LineIcon.load("magnifier_zoom_out");
    
    private static final Icon ICON_DOCK           = LineIcon.load("dock");
    private static final Icon ICON_UNDOCK         = LineIcon.load("undock");
    private static final Icon ICON_FULL_SCREEN    = LineIcon.load("fullscreen");
    private static final Icon ICON_EXIT_FULL_SCREEN = LineIcon.load("fullscreen_exit");
    private static final Icon ICON_CLOSE          = LineIcon.load("close");
    
    private static final int[] VIEW_DISTANCES = {500, 1000, 2000, 3000, 4000, 6000, 8000, 12000, 16000};
    private static final String[] QUALITIES = {"Low (fastest)", "Normal", "High (slowest)"};
    private static final int MIN_ZOOM = -2;
    private static final int MAX_ZOOM = 4;
    
    private static final long serialVersionUID = 1L;

    /** Where the 3D view is shown. */
    public enum Placement {WINDOW, BESIDE_MAP, INSTEAD_OF_MAP}

    /** The main window. */
    public interface Host {
        /**
         * Show the view somewhere else.
         *
         * @param placement Where to show it, or {@code null} to close it.
         */
        void setPlacement(Placement placement);

        /** Make the window of the view fill the whole screen, or put it back to how it was. */
        void toggleFullScreen();

        /** The user has started or stopped using the tools in the 3D view. */
        void toolsChanged();

        boolean isToolPanelEnabled();
        void setToolPanelEnabled(boolean toolPanelEnabled);

        /** Go to the next (1) or previous (-1) tab. */
        void switchView(int distance);
    }

    /** What the view is looking at. */
    public static final class ViewState {
        ViewState(boolean isometric, int rotation, int zoom, Point coords, double[] camera) {
            this.isometric = isometric;
            this.rotation = rotation;
            this.zoom = zoom;
            this.coords = coords;
            this.camera = camera;
        }

        /**
         * Create it from the result of {@link #getProperties()}.
         */
        public ViewState(Map<String, Object> properties) {
            isometric = (Boolean) properties.get("isometric");
            rotation = (Integer) properties.get("rotation") & 0x3;
            zoom = Math.max(MIN_ZOOM, Math.min((Integer) properties.get("zoom"), MAX_ZOOM));
            coords = new Point((Integer) properties.get("x"), (Integer) properties.get("y"));
            if (properties.containsKey(CAMERA_KEYS[0])) {
                camera = new double[CAMERA_KEYS.length];
                for (int i = 0; i < camera.length; i++) {
                    camera[i] = (Double) properties.get(CAMERA_KEYS[i]);
                    if (! Double.isFinite(camera[i])) {
                        throw new IllegalArgumentException(CAMERA_KEYS[i]);
                    }
                }
            } else {
                camera = null;
            }
        }

        /**
         * Get what to look at to see the same things after the map has been shifted, rotated or scaled.
         */
        public ViewState transform(CoordinateTransform transform) {
            double[] newCamera = null;
            if (camera != null) {
                final int x = (int) Math.floor(camera[0]), y = (int) Math.floor(camera[1]);
                final Point position = transform.transform(new Point(x, y));
                // A location far away in the direction in which it is looking
                final Point target = transform.transform(new Point(x + (int) Math.round(Math.sin(camera[3]) * 100000), y - (int) Math.round(Math.cos(camera[3]) * 100000)));
                newCamera = new double[] {position.x + 0.5, position.y + 0.5, camera[2], Math.atan2(target.x - position.x, position.y - target.y), camera[4]};
            }
            return new ViewState(isometric, rotation, zoom, transform.transform(coords), newCamera);
        }

        public HashMap<String, Object> getProperties() {
            final HashMap<String, Object> properties = new HashMap<>();
            properties.put("isometric", isometric);
            properties.put("rotation", rotation);
            properties.put("zoom", zoom);
            properties.put("x", coords.x);
            properties.put("y", coords.y);
            if (camera != null) {
                for (int i = 0; i < camera.length; i++) {
                    properties.put(CAMERA_KEYS[i], camera[i]);
                }
            }
            return properties;
        }

        final boolean isometric;
        final int rotation, zoom;
        final Point coords;
        final double[] camera;

        private static final String[] CAMERA_KEYS = {"cameraX", "cameraY", "cameraZ", "cameraYaw", "cameraPitch"};
    }
}
