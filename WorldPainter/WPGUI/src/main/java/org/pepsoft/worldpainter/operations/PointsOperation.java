package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.WorldPainter;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.beans.PropertyVetoException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.pepsoft.worldpainter.Constants.TILE_SIZE_BITS;

/**
 * A tool for which the user clicks a number of points on the map.
 */
abstract class PointsOperation extends AreaOperation {
    PointsOperation(String name, String description, WorldPainter view, String statisticsKey, String iconName, String hint) {
        super(name, description, view, statisticsKey, iconName, hint);
    }

    /**
     * Get what to show for a number of points. Will be invoked on another thread.
     *
     * @param nodes The points. There is at least one.
     * @param fixed The number of points that have been chosen. If there is one more, that is the location of the mouse.
     */
    abstract ConnectedArea createArea(Dimension dimension, List<Node> nodes, int fixed, BooleanSupplier cancelled);

    /**
     * The user has clicked the last point again.
     */
    abstract void finish();

    /** Get a copy of the points that have been chosen on a map. */
    final List<Node> getNodes(Dimension dimension) {
        return ((dimension != null) && (nodesDimension.get() == dimension)) ? new ArrayList<>(nodes) : new ArrayList<>();
    }

    final void clearNodes() {
        nodes.clear();
        pointsChanged();
    }

    final void removeLastNode() {
        if (! nodes.isEmpty()) {
            nodes.remove(nodes.size() - 1);
            pointsChanged();
        }
    }

    /** Invoked when a point has been added, moved or removed. */
    void pointsChanged() {
        updateSoon();
        if (nodes.isEmpty()) {
            setStatus(null);
        }
    }

    @Override
    boolean isDifferentPerColumn() {
        return true;
    }

    @Override
    boolean isShownWithoutMouse() {
        return ! getNodes(getDimension()).isEmpty();
    }

    @Override
    Finder createFinder() {
        final List<Node> nodes = getNodes(getDimension());
        return new Finder() {
            @Override
            public ConnectedArea find(Dimension dimension, int x, int y, BooleanSupplier cancelled) {
                if (! dimension.isTilePresent(x >> TILE_SIZE_BITS, y >> TILE_SIZE_BITS)) {
                    return findWithoutMouse(dimension, cancelled);
                }
                final List<Node> allNodes = new ArrayList<>(nodes);
                final Node node = new Node(x, y, dimension.getHeightAt(x, y));
                if (nodes.isEmpty() || (! nodes.get(nodes.size() - 1).isAt(x, y))) {
                    allNodes.add(node);
                }
                return createArea(dimension, allNodes, nodes.size(), cancelled);
            }

            @Override
            public ConnectedArea findWithoutMouse(Dimension dimension, BooleanSupplier cancelled) {
                return nodes.isEmpty() ? null : createArea(dimension, nodes, nodes.size(), cancelled);
            }
        };
    }

    @Override
    protected void activate() throws PropertyVetoException {
        super.activate();
        if (getNodes(getDimension()).isEmpty()) {
            nodes.clear();
        }
        // Show the points that are still there from last time
        pointsChanged();
    }

    @Override
    protected void tick(int centreX, int centreY, boolean inverse, boolean first, float dynamicLevel) {
        final Dimension dimension = getDimension();
        if (dimension == null) {
            return;
        } else if (nodesDimension.get() != dimension) {
            nodes.clear();
            nodesDimension = new WeakReference<>(dimension);
        }
        if (inverse) {
            removeLastNode();
        } else if (! dimension.isTilePresent(centreX >> TILE_SIZE_BITS, centreY >> TILE_SIZE_BITS)) {
            Toolkit.getDefaultToolkit().beep();
        } else if (isCtrlDown() && (! nodes.isEmpty())) {
            int nearest = 0;
            for (int i = 1; i < nodes.size(); i++) {
                if (nodes.get(i).getSquareDistance(centreX, centreY) < nodes.get(nearest).getSquareDistance(centreX, centreY)) {
                    nearest = i;
                }
            }
            nodes.set(nearest, new Node(centreX, centreY, dimension.getHeightAt(centreX, centreY)));
            pointsChanged();
        } else if ((! nodes.isEmpty()) && nodes.get(nodes.size() - 1).isAt(centreX, centreY)) {
            if (nodes.size() > 1) {
                finish();
            }
        } else {
            nodes.add(new Node(centreX, centreY, dimension.getHeightAt(centreX, centreY)));
            pointsChanged();
        }
    }

    static JPanel createSetting(String name, JComponent component) {
        final JPanel panel = new JPanel(new BorderLayout(4, 0));
        panel.setOpaque(false);
        final JLabel label = new JLabel(name);
        label.setLabelFor(component);
        panel.add(label, BorderLayout.CENTER);
        panel.add(component, BorderLayout.LINE_END);
        return panel;
    }

    /** Paint the points on the map, and optionally straight lines between them. Always at the same size on the screen. */
    static void paintNodes(Graphics2D g2, List<Node> nodes, boolean lines, boolean closed) {
        final Graphics2D g = (Graphics2D) g2.create();
        try {
            final double pixel = getPixelSize(g);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            for (int pass = 0; pass < 2; pass++) {
                g.setColor((pass == 0) ? Color.BLACK : Color.WHITE);
                g.setStroke(new BasicStroke((float) (((pass == 0) ? 4 : 2) * pixel), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                for (int i = 0; lines && (i < nodes.size() - (closed ? 0 : 1)); i++) {
                    final Node from = nodes.get(i), to = nodes.get((i + 1) % nodes.size());
                    g.draw(new Line2D.Double(from.x + 0.5, from.y + 0.5, to.x + 0.5, to.y + 0.5));
                }
                final double size = ((pass == 0) ? 5 : 4) * pixel;
                for (Node node: nodes) {
                    g.fill(new Ellipse2D.Double(node.x + 0.5 - size, node.y + 0.5 - size, size * 2, size * 2));
                }
            }
        } finally {
            g.dispose();
        }
    }

    /** Get the size of a pixel on the screen in blocks. */
    static double getPixelSize(Graphics2D g2) {
        return 1.0 / Math.sqrt(Math.abs(g2.getTransform().getDeterminant()));
    }

    private final List<Node> nodes = new ArrayList<>();
    /** Weak, because this should not keep a world in memory that has been closed. */
    private WeakReference<Dimension> nodesDimension = new WeakReference<>(null);

    static final class Node {
        Node(int x, int y, float height) {
            this.x = x;
            this.y = y;
            this.height = height;
        }

        boolean isAt(int x, int y) {
            return (this.x == x) && (this.y == y);
        }

        double getSquareDistance(int x, int y) {
            final double dx = this.x - x, dy = this.y - y;
            return dx * dx + dy * dy;
        }

        final int x, y;
        /** The height of the ground when the point was chosen. */
        final float height;
    }
}
