package org.pepsoft.worldpainter.axiom;

import com.formdev.flatlaf.FlatLaf;
import org.pepsoft.util.IconUtils;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.Arc2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.StringTokenizer;

import static java.awt.RenderingHints.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.pepsoft.util.GUIUtils.getUIScale;

/**
 * An icon made of lines, which is sharp at any size. The drawings are in {@code icons.txt}, and are used instead of the
 * images with the same name by the Axiom look and feel.
 */
public final class LineIcon implements Icon, FlatLaf.DisabledIconProvider {
    private LineIcon(List<Part> parts, float opacity, Color foreground) {
        this.parts = parts;
        this.foreground = foreground;
        this.opacity = opacity;
        size = Math.round(GRID_SIZE * getUIScale());
    }

    /**
     * Get the icon with a specific name, or the image with that name if there is no drawing of it, or a different look and
     * feel is being used.
     */
    public static Icon load(String name) {
        final Icon icon = find(name);
        if (icon != null) {
            return icon;
        }
        final String imageName = "org/pepsoft/worldpainter/icons/" + name + ".png";
        if ((LineIcon.class.getClassLoader().getResource(imageName) == null) && Drawings.ALL.containsKey(name)) {
            // Newer than the images
            final Color foreground = UIManager.getColor("Button.foreground");
            return new LineIcon(Drawings.ALL.get(name), 1.0f, (foreground != null) ? foreground : Color.BLACK);
        }
        return IconUtils.loadScaledIcon(imageName);
    }

    /**
     * Get the icon with a specific name, or {@code null} if there is no drawing of it, or a different look and feel is being
     * used.
     */
    public static Icon find(String name) {
        final List<Part> parts = AxiomLaf.isActive() ? Drawings.ALL.get(name) : null;
        return (parts != null) ? new LineIcon(parts, 1.0f, Color.WHITE) : null;
    }

    public static BufferedImage toImage(Icon icon) {
        final BufferedImage image = new BufferedImage(icon.getIconWidth(), icon.getIconHeight(), BufferedImage.TYPE_INT_ARGB);
        final Graphics2D g2 = image.createGraphics();
        try {
            icon.paintIcon(null, g2, 0, 0);
        } finally {
            g2.dispose();
        }
        return image;
    }

    // Icon

    @Override
    public void paintIcon(Component c, Graphics g, int x, int y) {
        final Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(KEY_ANTIALIASING, VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(KEY_STROKE_CONTROL, VALUE_STROKE_PURE);
            g2.translate(x, y);
            g2.scale((double) size / GRID_SIZE, (double) size / GRID_SIZE);
            g2.setStroke(STROKE);
            if (opacity < 1.0f) {
                g2.setComposite(AlphaComposite.SrcOver.derive(opacity));
            }
            for (Part part: parts) {
                g2.setColor((part.colour != null) ? part.colour : foreground);
                if (part.filled) {
                    g2.fill(part.path);
                } else {
                    g2.draw(part.path);
                }
            }
        } finally {
            g2.dispose();
        }
    }

    @Override
    public int getIconWidth() {
        return size;
    }

    @Override
    public int getIconHeight() {
        return size;
    }

    // DisabledIconProvider

    @Override
    public Icon getDisabledIcon() {
        return new LineIcon(parts, 0.35f, foreground);
    }

    /**
     * Read a drawing. It consists of parts separated by {@code |}, each of which may start with {@code fill} and/or a colour.
     * The rest is like the path of an SVG image, with absolute coordinates and spaces everywhere: M, L, H, V, Q, C and Z, and
     * also O (circle: centre and radius) and A (arc: centre, radius, start and extent in degrees).
     */
    private static List<Part> parse(String drawing) {
        final List<Part> parts = new ArrayList<>();
        for (String description: drawing.split("\\|")) {
            final StringTokenizer tokens = new StringTokenizer(description);
            final Path2D path = new Path2D.Double();
            Color colour = null;
            boolean filled = false;
            while (tokens.hasMoreTokens()) {
                final String token = tokens.nextToken();
                switch (token) {
                    case "fill":
                        filled = true;
                        break;
                    case "M":
                        path.moveTo(next(tokens), next(tokens));
                        break;
                    case "L":
                        path.lineTo(next(tokens), next(tokens));
                        break;
                    case "H":
                        path.lineTo(next(tokens), path.getCurrentPoint().getY());
                        break;
                    case "V":
                        path.lineTo(path.getCurrentPoint().getX(), next(tokens));
                        break;
                    case "Q":
                        path.quadTo(next(tokens), next(tokens), next(tokens), next(tokens));
                        break;
                    case "C":
                        path.curveTo(next(tokens), next(tokens), next(tokens), next(tokens), next(tokens), next(tokens));
                        break;
                    case "Z":
                        path.closePath();
                        break;
                    case "O":
                    case "A":
                        final double x = next(tokens), y = next(tokens), radius = next(tokens);
                        final boolean circle = token.equals("O");
                        final double start = circle ? 0.0 : next(tokens), extent = circle ? 360.0 : next(tokens);
                        path.append(new Arc2D.Double(x - radius, y - radius, radius * 2, radius * 2, start, extent, circle ? Arc2D.CHORD : Arc2D.OPEN), false);
                        break;
                    default:
                        colour = Color.decode(token);
                }
            }
            parts.add(new Part(path, colour, filled));
        }
        return parts;
    }

    private static double next(StringTokenizer tokens) {
        return Double.parseDouble(tokens.nextToken());
    }

    private final List<Part> parts;
    private final float opacity;
    private final Color foreground;
    private final int size;

    private static final int GRID_SIZE = 16;
    private static final Stroke STROKE = new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);

    private static final class Part {
        Part(Path2D path, Color colour, boolean filled) {
            this.path = path;
            this.colour = colour;
            this.filled = filled;
        }

        final Path2D path;
        /** {@code null} for the foreground colour. */
        final Color colour;
        final boolean filled;
    }

    private static final class Drawings {
        static final Map<String, List<Part>> ALL = new HashMap<>();

        static {
            try (InputStream in = LineIcon.class.getResourceAsStream("icons.txt"); BufferedReader reader = new BufferedReader(new InputStreamReader(in, UTF_8))) {
                for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                    final int separator = line.indexOf('=');
                    if ((separator > 0) && (! line.startsWith("#"))) {
                        ALL.put(line.substring(0, separator).trim(), parse(line.substring(separator + 1)));
                    }
                }
            } catch (IOException e) {
                throw new RuntimeException("I/O error while loading icons", e);
            }
        }
    }
}
