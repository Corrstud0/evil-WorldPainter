package org.pepsoft.worldpainter.operations;

import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.WorldPainter;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.Ellipse2D;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.pepsoft.worldpainter.App.INT_NUMBER_FORMAT;

/**
 * Measures distances and differences in height between points. Does not change anything.
 */
public class Ruler extends PointsOperation {
    public Ruler(WorldPainter view) {
        super("Ruler", "Measure distances and heights", view, "operation.ruler", "ruler", "Click where to start measuring.");
        circleCheckBox.addActionListener(event -> updateSoon());
    }

    @Override
    public JPanel getOptionsPanel() {
        return optionsPanel;
    }

    @Override
    void finish() {
        // There is nothing to do
    }

    @Override
    ConnectedArea createArea(Dimension dimension, List<Node> nodes, int fixed, BooleanSupplier cancelled) {
        return new Measurement(nodes, circleCheckBox.isSelected() && (nodes.size() > 1));
    }

    @Override
    String describe(ConnectedArea area) {
        return ((Measurement) area).describe();
    }

    @Override
    String getReason(Dimension dimension, int x, int y) {
        return null;
    }

    private final JCheckBox circleCheckBox = new JCheckBox("Circle");
    private final JPanel optionsPanel = new StandardOptionsPanel("Ruler", "<ul><li>Click two or more points\n" +
            "<li>Right-click to remove the last one\n" +
            "<li>Ctrl+click to move the nearest one</ul>") {
        @Override
        protected void addAdditionalComponents(GridBagConstraints constraints) {
            circleCheckBox.setToolTipText("Show a circle around the first point, through the last one");
            statusText.setRows(9);
            add(statusText, constraints);
            add(circleCheckBox, constraints);
            final JButton clearButton = new JButton("Clear");
            clearButton.addActionListener(event -> clearNodes());
            add(clearButton, constraints);
        }
    };

    static final class Measurement extends ConnectedArea {
        Measurement(List<Node> nodes, boolean circle) {
            this.nodes = nodes;
            this.circle = circle;
            for (int i = 0; i < nodes.size(); i++) {
                final Node node = nodes.get(i);
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = -1; dy <= 1; dy++) {
                        addOnce(node.x + dx, node.y + dy);
                    }
                }
                if (i > 0) {
                    final Node previous = nodes.get(i - 1);
                    final int steps = Math.max(Math.abs(node.x - previous.x), Math.abs(node.y - previous.y));
                    for (int step = 1; step < steps; step++) {
                        addOnce((int) Math.round(previous.x + (node.x - previous.x) * (double) step / steps), (int) Math.round(previous.y + (node.y - previous.y) * (double) step / steps));
                    }
                }
            }
            if (circle) {
                final Node centre = nodes.get(0);
                final double radius = getRadius();
                final int steps = (int) Math.ceil(radius * 8);
                for (int step = 0; step < steps; step++) {
                    final double angle = step * 2 * Math.PI / steps;
                    addOnce((int) Math.round(centre.x + Math.cos(angle) * radius), (int) Math.round(centre.y + Math.sin(angle) * radius));
                }
            }
        }

        private void addOnce(int x, int y) {
            if (! contains(x, y)) {
                add(x, y);
            }
        }

        private double getRadius() {
            return Math.sqrt(nodes.get(0).getSquareDistance(nodes.get(nodes.size() - 1).x, nodes.get(nodes.size() - 1).y));
        }

        String describe() {
            final Node first = nodes.get(0), last = nodes.get(nodes.size() - 1);
            if (nodes.size() == 1) {
                return "At " + first.x + ", " + first.y + ", height " + Math.round(first.height) + ".";
            }
            double length = 0.0, horizontal = 0.0;
            long blocks = 0;
            int lowestX = first.x, highestX = first.x, lowestY = first.y, highestY = first.y, lowest = Math.round(first.height), highest = lowest;
            for (int i = 1; i < nodes.size(); i++) {
                final Node node = nodes.get(i), previous = nodes.get(i - 1);
                final double distance = Math.sqrt(previous.getSquareDistance(node.x, node.y));
                final int climb = Math.round(node.height) - Math.round(previous.height);
                horizontal += distance;
                length += Math.sqrt(distance * distance + (double) climb * climb);
                blocks += Math.abs(node.x - previous.x) + Math.abs(node.y - previous.y) + Math.abs(climb);
                lowestX = Math.min(lowestX, node.x);
                highestX = Math.max(highestX, node.x);
                lowestY = Math.min(lowestY, node.y);
                highestY = Math.max(highestY, node.y);
                lowest = Math.min(lowest, Math.round(node.height));
                highest = Math.max(highest, Math.round(node.height));
            }
            final int difference = Math.round(last.height) - Math.round(first.height);
            final StringBuilder sb = new StringBuilder();
            sb.append("Length: ").append(format(length));
            sb.append("\nLevel distance: ").append(format(horizontal));
            sb.append("\nBlock by block: ").append(INT_NUMBER_FORMAT.format(blocks));
            sb.append("\nHeight: ").append(Math.round(first.height)).append(" to ").append(Math.round(last.height)).append(" (").append((difference > 0) ? "+" : "").append(difference).append(')');
            if (nodes.size() == 2) {
                sb.append("\nSlope: ").append(Math.round(Math.toDegrees(Math.atan2(Math.abs(difference), horizontal)))).append('\u00b0');
                final double direction = (Math.toDegrees(Math.atan2(last.x - first.x, first.y - last.y)) + 360) % 360;
                sb.append("\nDirection: ").append(DIRECTIONS[(int) Math.round(direction / 45) % 8]).append(" (").append(Math.round(direction) % 360).append("\u00b0)");
            }
            sb.append("\nSize: ").append(INT_NUMBER_FORMAT.format(highestX - lowestX + 1)).append(" \u00d7 ").append(INT_NUMBER_FORMAT.format(highestY - lowestY + 1)).append(", ").append(INT_NUMBER_FORMAT.format(highest - lowest + 1)).append(" high");
            if (circle) {
                sb.append("\nCircle: radius ").append(format(getRadius()));
            }
            return sb.toString();
        }

        private static String format(double distance) {
            return String.format("%,.1f", distance);
        }

        @Override
        void paint(Graphics2D g2) {
            paintNodes(g2, nodes, true, false);
            final Graphics2D g = (Graphics2D) g2.create();
            try {
                final double pixel = getPixelSize(g);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                if (circle) {
                    final double radius = getRadius();
                    for (int pass = 0; pass < 2; pass++) {
                        g.setColor((pass == 0) ? Color.BLACK : Color.WHITE);
                        g.setStroke(new BasicStroke((float) (((pass == 0) ? 4 : 2) * pixel)));
                        g.draw(new Ellipse2D.Double(nodes.get(0).x + 0.5 - radius, nodes.get(0).y + 0.5 - radius, radius * 2, radius * 2));
                    }
                }
                final Font font = UIManager.getFont("Label.font");
                for (int i = 1; i < nodes.size(); i++) {
                    final Node from = nodes.get(i - 1), to = nodes.get(i);
                    final int climb = Math.round(to.height) - Math.round(from.height);
                    final double distance = Math.sqrt(from.getSquareDistance(to.x, to.y) + (double) climb * climb);
                    final String text = String.format("%,d", Math.round(distance));
                    // Paint it in pixels, because fonts don't work well at other scales
                    final Graphics2D textGraphics = (Graphics2D) g.create();
                    try {
                        textGraphics.translate((from.x + to.x + 1) / 2.0, (from.y + to.y + 1) / 2.0);
                        textGraphics.scale(pixel, pixel);
                        textGraphics.setFont(font);
                        final FontMetrics metrics = textGraphics.getFontMetrics();
                        final int width = metrics.stringWidth(text) + metrics.getHeight() / 2, height = metrics.getHeight();
                        textGraphics.setColor(LABEL_BACKGROUND);
                        textGraphics.fillRect(-width / 2, -height / 2, width, height);
                        textGraphics.setColor(Color.WHITE);
                        textGraphics.drawString(text, -metrics.stringWidth(text) / 2, -height / 2 + metrics.getAscent());
                    } finally {
                        textGraphics.dispose();
                    }
                }
            } finally {
                g.dispose();
            }
        }

        private final List<Node> nodes;
        private final boolean circle;

        private static final String[] DIRECTIONS = {"north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest"};
        private static final Color LABEL_BACKGROUND = new Color(0xc0101010, true);
    }
}
