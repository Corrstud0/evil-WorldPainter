package org.pepsoft.worldpainter;

import org.pepsoft.worldpainter.Dimension.Anchor;
import org.pepsoft.worldpainter.threedeeview.ThreeDeePanel;
import org.pepsoft.worldpainter.threedeeview.ThreeDeePanel.Placement;

import java.awt.*;
import java.util.HashMap;
import java.util.Map;

/**
 * What the user is looking at in one of the tabs above the map: a place on the map, and where the 3D view is and what it looks
 * at.
 */
final class EditorView {
    EditorView(String name) {
        this.name = name;
    }

    /**
     * Create a view that looks at the same thing as another one.
     */
    EditorView(String name, EditorView view) {
        this(name);
        anchor = view.anchor;
        mapPosition = view.mapPosition;
        mapZoom = view.mapZoom;
        placement = view.placement;
        threeDeeState = view.threeDeeState;
    }

    /**
     * Restore a view that was stored in a world.
     */
    EditorView(Map<String, Object> properties) {
        this(cleanName((String) properties.get("name")));
        if (properties.containsKey("dimension")) {
            anchor = Anchor.fromString((String) properties.get("dimension"));
            mapPosition = new Point((Integer) properties.get("mapX"), (Integer) properties.get("mapY"));
            mapZoom = Math.max(MIN_ZOOM, Math.min((Integer) properties.get("mapZoom"), MAX_ZOOM));
        }
        if (properties.containsKey("placement")) {
            placement = Placement.valueOf((String) properties.get("placement"));
            if (properties.containsKey("threeDee")) {
                threeDeeState = new ThreeDeePanel.ViewState((Map<String, Object>) properties.get("threeDee"));
            }
        }
    }

    /**
     * Get the view in a form that can be stored in a world, without using any classes that other versions don't have.
     */
    HashMap<String, Object> getProperties() {
        final HashMap<String, Object> properties = new HashMap<>();
        properties.put("name", name);
        if ((anchor != null) && (mapPosition != null)) {
            properties.put("dimension", anchor.toString());
            properties.put("mapX", mapPosition.x);
            properties.put("mapY", mapPosition.y);
            properties.put("mapZoom", mapZoom);
        }
        if (placement != null) {
            properties.put("placement", placement.name());
            if (threeDeeState != null) {
                properties.put("threeDee", threeDeeState.getProperties());
            }
        }
        return properties;
    }

    /**
     * Get a name that fits on a tab, or {@code null} if there is nothing left of it.
     */
    static String cleanName(String name) {
        if (name == null) {
            return null;
        }
        name = name.replaceAll("\\p{Cntrl}+", " ").trim();
        if (name.length() > MAX_NAME_LENGTH) {
            name = name.substring(0, MAX_NAME_LENGTH).trim();
        }
        return name.isEmpty() ? null : name;
    }

    String name;
    /** The dimension that is being looked at, or {@code null} if it is not known yet. */
    Anchor anchor;
    Point mapPosition;
    int mapZoom;
    /** Where the 3D view is, or {@code null} if it is closed. */
    Placement placement;
    /** What the 3D view is looking at, or {@code null} for the same place as the map. */
    ThreeDeePanel.ViewState threeDeeState;

    private static final int MAX_NAME_LENGTH = 40, MIN_ZOOM = -10, MAX_ZOOM = 10;
}
