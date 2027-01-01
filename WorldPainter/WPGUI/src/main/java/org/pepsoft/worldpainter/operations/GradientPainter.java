package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.*;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.layers.ReadOnly;
import org.pepsoft.worldpainter.operations.Gradient.Shape;
import org.pepsoft.worldpainter.operations.Gradient.Transition;
import org.pepsoft.worldpainter.operations.PointsOperation.Node;
import org.pepsoft.worldpainter.themes.TerrainListCellRenderer;

import javax.swing.*;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.beans.PropertyChangeListener;
import java.beans.PropertyVetoException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.prefs.Preferences;
import java.util.stream.Collectors;

import static org.pepsoft.util.GUIUtils.getUIScale;
import static org.pepsoft.worldpainter.App.INT_NUMBER_FORMAT;
import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;

/**
 * Paints the ground with a gradient from one terrain to another. The user clicks where it starts, and then drags from
 * where it ends to paint it.
 */
public class GradientPainter extends AbstractBrushOperation implements PreviewOperation {
    public GradientPainter(WorldPainter view) {
        super("Gradient Painter", "Paint the ground with a gradient from one block to another", view, 100, "operation.gradientPainter");
        mapView = view;
        loadSettings();
        shapeComboBox.addActionListener(event -> settingsChanged());
        transitionComboBox.addActionListener(event -> settingsChanged());
        pointsComboBox.addActionListener(event -> settingsChanged());
        onlyBetweenCheckBox.addActionListener(event -> settingsChanged());
        addButton.addActionListener(event -> {
            // Most likely the user wants something else, but this way it is clear where it is
            terrains.add(terrains.get(terrains.size() - 1));
            terrainsChanged();
        });
        reverseButton.addActionListener(event -> {
            Collections.reverse(terrains);
            terrainsChanged();
        });
        terrainsChanged();
    }

    @Override
    public JPanel getOptionsPanel() {
        return optionsPanel;
    }

    @Override
    public boolean isSymmetrySupported() {
        return true;
    }

    @Override
    protected void activate() throws PropertyVetoException {
        super.activate();
        getView().addMouseListener(mouseListener);
        getView().addMouseMotionListener(mouseListener);
        getView().addPropertyChangeListener("dimension", dimensionListener);
        checkTerrains();
        clearPoints();
    }

    @Override
    protected void deactivate() {
        getView().removePropertyChangeListener("dimension", dimensionListener);
        getView().removeMouseMotionListener(mouseListener);
        getView().removeMouseListener(mouseListener);
        location = null;
        clearPoints();
        super.deactivate();
    }

    @Override
    protected void tick(int centreX, int centreY, boolean inverse, boolean first, float dynamicLevel) {
        final Dimension dimension = getDimension();
        if (dimension == null) {
            // Probably some kind of race condition
            return;
        }
        if (first) {
            gradient = null;
            changed = locked = false;
            if (inverse) {
                clearPoints();
            } else {
                gradient = startStroke(dimension, centreX, centreY);
            }
        }
        if (gradient == null) {
            return;
        }
        final int radius = getEffectiveRadius();
        final Symmetry symmetry = Symmetry.getInstance();
        if (getCopyIndex() == 0) {
            originalX = centreX;
            originalY = centreY;
            turnsBack = symmetry.getTurns().stream().map(Symmetry.Turn::invert).collect(Collectors.toList());
        }
        final long edgeSeed = dimension.getSeed() + 1;
        dimension.setEventsInhibited(true);
        try {
            for (int x = centreX - radius; x <= centreX + radius; x++) {
                for (int y = centreY - radius; y <= centreY + radius; y++) {
                    // Paint the whole brush, except for a narrow soft edge
                    final float strength = dynamicLevel * getFullStrength(centreX, centreY, x, y) * 6;
                    if ((strength <= 0.0f) || (! dimension.isTilePresent(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS))) {
                        continue;
                    }
                    final Symmetry.Turn turnToSource = symmetry.getTurnToSource(x, y);
                    final int sourceX = turnToSource.getX(x, y), sourceY = turnToSource.getY(x, y);
                    if ((strength < 1.0f) && (Gradient.getRandom(edgeSeed, sourceX, sourceY) >= strength)) {
                        continue;
                    }
                    final Symmetry.Turn original = getTurnToOriginal(x, y);
                    final Terrain terrain = gradient.getTerrain(original.getX(x, y), original.getY(x, y), dimension.getHeightAt(x, y), sourceX, sourceY);
                    if ((terrain == null) || (dimension.getTerrainAt(x, y) == terrain)) {
                        continue;
                    } else if (dimension.getBitLayerValueAt(ReadOnly.INSTANCE, x, y)) {
                        locked = true;
                        continue;
                    }
                    dimension.setTerrainAt(x, y, terrain);
                    changed = true;
                }
            }
        } finally {
            dimension.setEventsInhibited(false);
        }
        if (locked) {
            statusText.setText(changed ? "Locked chunks are skipped." : "Everything here is locked. Remove the Read Only layer to change it.");
        }
    }

    /**
     * The gradient is where the user made it. Get the turn from a location on any side to the location there. If the
     * brushes on several sides reach it, use the nearest one, so that all sides stay the same.
     */
    private Symmetry.Turn getTurnToOriginal(int x, int y) {
        Symmetry.Turn result = turnsBack.get(0);
        if (turnsBack.size() == 1) {
            return result;
        }
        long distance = Long.MAX_VALUE;
        for (int i = 0; i < turnsBack.size(); i++) {
            final Symmetry.Turn turn = turnsBack.get(i);
            final int turnedX = turn.getX(x, y), turnedY = turn.getY(x, y), resultX = result.getX(x, y), resultY = result.getY(x, y);
            final long dx = turnedX - originalX, dy = turnedY - originalY, turnDistance = dx * dx + dy * dy;
            // If there is more than one at the same distance, always use the same location
            if ((turnDistance < distance) || ((turnDistance == distance) && ((turnedX < resultX) || ((turnedX == resultX) && (turnedY < resultY))))) {
                result = turn;
                distance = turnDistance;
            }
        }
        return result;
    }

    /**
     * Determine what to do now that the user has pressed the mouse button.
     *
     * @return What to paint until the button is released, or {@code null} if this only chose a point.
     */
    private Gradient startStroke(Dimension dimension, int x, int y) {
        if (pointsDimension.get() != dimension) {
            start = end = null;
            pointsDimension = new WeakReference<>(dimension);
        }
        checkTerrains();
        final boolean present = dimension.isTilePresent(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS);
        if (start == null) {
            if (present) {
                start = new Node(x, y, dimension.getHeightAt(x, y));
                pointsChanged();
            } else {
                Toolkit.getDefaultToolkit().beep();
            }
            return null;
        }
        final boolean newEnd = end == null;
        if (newEnd) {
            if (! present) {
                Toolkit.getDefaultToolkit().beep();
                return null;
            }
            end = new Node(x, y, dimension.getHeightAt(x, y));
        }
        final Gradient gradient = createGradient(dimension.getSeed());
        if (gradient.isEmpty()) {
            if (newEnd) {
                final boolean samePlace = start.isAt(x, y);
                end = null;
                pointsChanged();
                if (! samePlace) {
                    statusText.setText("This is as high as the start. Click somewhere higher or lower.");
                }
            } else {
                statusText.setText("Both points are equally high. Right-click to choose others.");
            }
            return null;
        }
        pointsChanged();
        return gradient;
    }

    private Gradient createGradient(long seed) {
        return new Gradient(terrains, getShape(), (Transition) transitionComboBox.getSelectedItem(), onlyBetweenCheckBox.isSelected(), seed,
                start.x, start.y, start.height, end.x, end.y, end.height);
    }

    @Override
    protected void finished() {
        if (gradient != null) {
            gradient = null;
            final Keep keep = (Keep) pointsComboBox.getSelectedItem();
            if (keep != Keep.BOTH) {
                end = null;
                if (keep == Keep.NONE) {
                    start = null;
                }
                final String message = locked ? statusText.getText() : null;
                pointsChanged();
                if (message != null) {
                    statusText.setText(message);
                }
            }
        }
        super.finished();
    }

    private Shape getShape() {
        return (Shape) shapeComboBox.getSelectedItem();
    }

    private void clearPoints() {
        start = end = null;
        gradient = null;
        pointsChanged();
    }

    /** Show the points, and say what to do next. */
    private void pointsChanged() {
        if (start == null) {
            statusText.setText("Click where the gradient should start.");
        } else if (end == null) {
            statusText.setText("It starts at " + describe(start) + ". Now drag from where it should end to paint it.");
        } else {
            statusText.setText("From " + describe(start) + " to " + describe(end) + ". Drag to paint it, or right-click to choose other points.");
        }
        updatePreview();
    }

    private String describe(Node node) {
        return (getShape() == Shape.HEIGHT) ? ("height " + Math.round(node.height)) : (INT_NUMBER_FORMAT.format(node.x) + ", " + INT_NUMBER_FORMAT.format(node.y));
    }

    // PreviewOperation

    @Override
    public void hover(Point location) {
        if (isActive() && (! java.util.Objects.equals(location, this.location))) {
            this.location = location;
            if (start != null) {
                updatePreview();
            }
        }
    }

    @Override
    public void addPreviewListener(Consumer<Highlight> previewListener) {
        previewListeners.add(previewListener);
        updatePreview();
    }

    @Override
    public void removePreviewListener(Consumer<Highlight> previewListener) {
        previewListeners.remove(previewListener);
    }

    /** Show a line between the points, or from the first one to the mouse if there is no second one yet. */
    private void updatePreview() {
        if ((start == null) || (pointsDimension.get() != getDimension())) {
            mapView.setHighlight(null);
            previewListeners.forEach(listener -> listener.accept(null));
            return;
        }
        final Node from = start, to = (end != null) ? end : ((location != null) ? new Node(location.x, location.y, 0.0f) : start);
        final boolean circle = (getShape() == Shape.CIRCLE) && (! to.isAt(from.x, from.y));
        final List<Node> nodes = Arrays.asList(from, to);
        mapView.setHighlight(g2 -> {
            for (Symmetry.Turn turn: Symmetry.getInstance().getTurns()) {
                final Graphics2D g = (Graphics2D) g2.create();
                try {
                    g.transform(turn.toTransform());
                    if (circle) {
                        paintCircle(g, from, Math.sqrt(from.getSquareDistance(to.x, to.y)));
                    }
                    PointsOperation.paintNodes(g, nodes, true, false);
                } finally {
                    g.dispose();
                }
            }
        });
        if (! previewListeners.isEmpty()) {
            final Highlight highlight = Highlight.of((location != null) ? getOriginalBrush() : null, (location != null) ? location : new Point(to.x, to.y), new Point(from.x, from.y), new Point(to.x, to.y), circle);
            previewListeners.forEach(listener -> listener.accept(highlight));
        }
    }

    private static void paintCircle(Graphics2D g, Node centre, double radius) {
        final double pixel = PointsOperation.getPixelSize(g);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        for (int pass = 0; pass < 2; pass++) {
            g.setColor((pass == 0) ? Color.BLACK : Color.WHITE);
            g.setStroke(new BasicStroke((float) (((pass == 0) ? 4 : 2) * pixel)));
            g.draw(new Ellipse2D.Double(centre.x + 0.5 - radius, centre.y + 0.5 - radius, radius * 2, radius * 2));
        }
    }

    // Settings

    private void loadSettings() {
        shapeComboBox.setSelectedItem(getPreference("Shape", Shape.LINE));
        transitionComboBox.setSelectedItem(getPreference("Transition", Transition.EVEN));
        pointsComboBox.setSelectedItem(getPreference("Points", Keep.BOTH));
        onlyBetweenCheckBox.setSelected(preferences.getBoolean(PREFERENCE_PREFIX + "OnlyBetween", false));
        for (String name: preferences.get(PREFERENCE_PREFIX + "Terrains", "").split(",")) {
            try {
                terrains.add(Terrain.valueOf(name));
            } catch (IllegalArgumentException e) {
                // Nothing has been saved yet, or this is from another version
            }
        }
        if ((terrains.size() < 2) || (terrains.size() > MAX_TERRAINS)) {
            terrains.clear();
            terrains.addAll(DEFAULT_TERRAINS);
        }
    }

    private static <T extends Enum<T>> T getPreference(String name, T defaultValue) {
        try {
            return Enum.valueOf(defaultValue.getDeclaringClass(), preferences.get(PREFERENCE_PREFIX + name, defaultValue.name()));
        } catch (IllegalArgumentException e) {
            return defaultValue;
        }
    }

    private void settingsChanged() {
        preferences.put(PREFERENCE_PREFIX + "Shape", getShape().name());
        preferences.put(PREFERENCE_PREFIX + "Transition", ((Transition) transitionComboBox.getSelectedItem()).name());
        preferences.put(PREFERENCE_PREFIX + "Points", ((Keep) pointsComboBox.getSelectedItem()).name());
        preferences.putBoolean(PREFERENCE_PREFIX + "OnlyBetween", onlyBetweenCheckBox.isSelected());
        preferences.put(PREFERENCE_PREFIX + "Terrains", terrains.stream().map(Terrain::name).collect(Collectors.joining(",")));
        preview.changed();
        pointsChanged();
    }

    /** Remove custom terrains that don't exist (any more), for instance because there is another world now. */
    private void checkTerrains() {
        if (terrains.removeIf(terrain -> ! terrain.isConfigured())) {
            while (terrains.size() < 2) {
                terrains.add(DEFAULT_TERRAINS.get(terrains.size()));
            }
            terrainsChanged();
        }
    }

    /** Show a list for every terrain of the gradient. */
    private void terrainsChanged() {
        terrainsPanel.removeAll();
        for (int i = 0; i < terrains.size(); i++) {
            final int index = i;
            final JComboBox<Terrain> comboBox = new JComboBox<>();
            comboBox.setRenderer(new TerrainListCellRenderer(mapView.getColourScheme()));
            comboBox.setToolTipText((i == 0) ? "The block at the start" : ((i == terrains.size() - 1) ? "The block at the end" : "A block in between"));
            fillList(comboBox, terrains.get(i));
            comboBox.addPopupMenuListener(new PopupMenuListener() {
                @Override
                public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
                    // There can be new custom terrains
                    fillList(comboBox, terrains.get(index));
                }

                @Override public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {}
                @Override public void popupMenuCanceled(PopupMenuEvent e) {}
            });
            comboBox.addActionListener(event -> {
                final Terrain terrain = (Terrain) comboBox.getSelectedItem();
                if ((terrain != null) && (terrain != terrains.get(index))) {
                    terrains.set(index, terrain);
                    settingsChanged();
                }
            });
            // Long names should not make the panel wider
            comboBox.setPreferredSize(new java.awt.Dimension(1, comboBox.getPreferredSize().height));
            final JButton removeButton = new JButton("\u00d7");
            removeButton.setMargin(new Insets(0, 4, 0, 4));
            removeButton.setToolTipText("Remove this block from the gradient");
            removeButton.setEnabled(terrains.size() > 2);
            removeButton.addActionListener(event -> {
                terrains.remove(index);
                terrainsChanged();
            });
            final JPanel row = new JPanel(new BorderLayout(4, 0));
            row.setOpaque(false);
            row.add(comboBox, BorderLayout.CENTER);
            row.add(removeButton, BorderLayout.LINE_END);
            terrainsPanel.add(row);
        }
        addButton.setEnabled(terrains.size() < MAX_TERRAINS);
        terrainsPanel.revalidate();
        terrainsPanel.repaint();
        settingsChanged();
    }

    private static void fillList(JComboBox<Terrain> comboBox, Terrain selected) {
        final DefaultComboBoxModel<Terrain> model = new DefaultComboBoxModel<>(Terrain.getConfiguredValues());
        model.setSelectedItem(selected);
        comboBox.setModel(model);
    }

    private final WorldPainter mapView;
    private final List<Terrain> terrains = new ArrayList<>();
    private final JPanel terrainsPanel = new JPanel(new GridLayout(0, 1, 0, 4));
    private final JButton addButton = new JButton("Add Block"), reverseButton = new JButton("Reverse");
    private final Preview preview = new Preview();
    private final JComboBox<Shape> shapeComboBox = new JComboBox<>(Shape.values());
    private final JComboBox<Transition> transitionComboBox = new JComboBox<>(Transition.values());
    private final JComboBox<Keep> pointsComboBox = new JComboBox<>(Keep.values());
    private final JCheckBox onlyBetweenCheckBox = new JCheckBox("Only between the points");
    private final StatusText statusText = new StatusText(4);
    private final JPanel optionsPanel = new StandardOptionsPanel("Gradient Painter", "<ul><li>Click where it should start<li>Drag from where it should end to paint it<li>Right-click to choose other points</ul>") {
        @Override
        protected void addAdditionalComponents(GridBagConstraints constraints) {
            terrainsPanel.setOpaque(false);
            add(terrainsPanel, constraints);
            addButton.setToolTipText("Add another block at the end of the gradient");
            reverseButton.setToolTipText("Turn the order of the blocks around");
            final JPanel buttons = new JPanel(new GridLayout(0, 2, 4, 4));
            buttons.setOpaque(false);
            buttons.add(addButton);
            buttons.add(reverseButton);
            add(buttons, constraints);
            add(preview, constraints);
            shapeComboBox.setToolTipText("<html>Straight: from the first point to the second<br>Circle: around the first point, as far as the second<br>By height: from the height of the first point to that of the second</html>");
            transitionComboBox.setToolTipText("<html>Sharp bands: every block has its own part<br>Even mix: the blocks change gradually<br>Smooth mix: as even, but faster in the middle</html>");
            pointsComboBox.setToolTipText("Which points stay when you let go of the mouse button");
            onlyBetweenCheckBox.setToolTipText("Don't paint before the start or past the end. Otherwise the first and last block continue there");
            for (JComboBox<?> comboBox: new JComboBox<?>[] {shapeComboBox, transitionComboBox, pointsComboBox}) {
                comboBox.setPreferredSize(new java.awt.Dimension(1, comboBox.getPreferredSize().height));
                add(comboBox, constraints);
            }
            add(onlyBetweenCheckBox, constraints);
            add(statusText, constraints);
        }
    };
    private final List<Consumer<Highlight>> previewListeners = new ArrayList<>();
    /** Where the gradient starts and ends, or {@code null} if that has not been chosen yet. */
    private Node start, end;
    /** Weak, because this should not keep a world in memory that has been closed. */
    private WeakReference<Dimension> pointsDimension = new WeakReference<>(null);
    /** The location of the mouse, or {@code null} if it isn't over the ground. */
    private Point location;
    /** What is being painted, for as long as the mouse button is held down. */
    private Gradient gradient;
    /** The location of the brush where the user is painting, and how to get there from every side. */
    private int originalX, originalY;
    private List<Symmetry.Turn> turnsBack;
    /** Whether anything was changed, or skipped because it is locked, since the mouse button was pressed. */
    private boolean changed, locked;
    private final MouseAdapter mouseListener = new MouseAdapter() {
        @Override
        public void mouseMoved(MouseEvent e) {
            hover(getView().viewToWorld(e.getX(), e.getY()));
        }

        @Override
        public void mouseDragged(MouseEvent e) {
            mouseMoved(e);
        }

        @Override
        public void mouseExited(MouseEvent e) {
            hover(null);
        }
    };
    private final PropertyChangeListener dimensionListener = event -> {
        if (getDimension() != null) {
            checkTerrains();
        }
        clearPoints();
    };

    private static final int MAX_TERRAINS = 10;
    private static final List<Terrain> DEFAULT_TERRAINS = Arrays.asList(Terrain.BARE_GRASS, Terrain.PERMADIRT, Terrain.STONE);
    private static final Preferences preferences = Preferences.userNodeForPackage(App.class);
    private static final String PREFERENCE_PREFIX = "gradientPainter";

    /** What to keep of a gradient after painting it. */
    private enum Keep {
        BOTH("Keep both points"), START("Keep only the start"), NONE("New points every time");

        Keep(String name) {
            this.name = name;
        }

        @Override
        public String toString() {
            return name;
        }

        private final String name;
    }

    /** Shows what the gradient looks like from above, from left to right. */
    private final class Preview extends JComponent {
        Preview() {
            final int height = Math.round(ROWS * BLOCK_SIZE * getUIScale());
            setPreferredSize(new java.awt.Dimension(1, height));
            setMinimumSize(new java.awt.Dimension(1, height));
        }

        void changed() {
            image = null;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            final int blockSize = Math.max(1, Math.round(BLOCK_SIZE * getUIScale())), columns = (getWidth() + blockSize - 1) / blockSize;
            if (columns < 2) {
                return;
            }
            if ((image == null) || (image.getWidth() != columns)) {
                image = new BufferedImage(columns, ROWS, BufferedImage.TYPE_INT_RGB);
                final Gradient gradient = new Gradient(terrains, Shape.LINE, (Transition) transitionComboBox.getSelectedItem(), false, 0L, 0, 0, 0.0f, columns - 1, 0, 0.0f);
                final ColourScheme colourScheme = mapView.getColourScheme();
                for (int x = 0; x < columns; x++) {
                    for (int y = 0; y < ROWS; y++) {
                        image.setRGB(x, y, gradient.getTerrain(x, y, 0.0f, x, y).getColour(0L, x, y, 64, 64, DefaultPlugin.JAVA_ANVIL_1_18, colourScheme));
                    }
                }
            }
            g.drawImage(image, 0, 0, columns * blockSize, getHeight(), null);
        }

        private BufferedImage image;

        private static final int BLOCK_SIZE = 3, ROWS = 10;
        private static final long serialVersionUID = 1L;
    }
}
