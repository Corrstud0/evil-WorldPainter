package org.pepsoft.worldpainter;

import org.pepsoft.util.AttributeKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

/**
 * The {@link EditorView views} of a world, of which one is visible. There is always at least one.
 */
final class EditorViews {
    /**
     * Restore the views that were stored in a world, or start with one if there are none.
     *
     * @param world The world, or {@code null} if there is no world.
     */
    void load(World2 world) {
        views.clear();
        active = null;
        final HashMap<String, Object> stored = (world != null) ? world.getAttribute(ATTRIBUTE_VIEWS).orElse(null) : null;
        if (stored != null) {
            try {
                for (Map<String, Object> properties: (List<Map<String, Object>>) stored.get("views")) {
                    final EditorView view = new EditorView(properties);
                    if (view.name == null) {
                        view.name = createName();
                    }
                    views.add(view);
                }
                active = views.get((Integer) stored.get("active"));
            } catch (RuntimeException e) {
                logger.error("Could not restore the views of the world", e);
                views.clear();
            }
        }
        if (views.isEmpty()) {
            views.add(new EditorView(DEFAULT_NAME));
        }
        if (active == null) {
            active = views.get(0);
        }
        changed();
    }

    /**
     * Store the views in a world, unless there is nothing to remember.
     */
    void store(World2 world) {
        HashMap<String, Object> properties = null;
        if (isCustomised()) {
            final ArrayList<HashMap<String, Object>> list = new ArrayList<>();
            views.forEach(view -> list.add(view.getProperties()));
            properties = new HashMap<>();
            properties.put("views", list);
            properties.put("active", views.indexOf(active));
        }
        // Don't mark the world as changed for nothing
        if (! Objects.equals(properties, world.getAttribute(ATTRIBUTE_VIEWS).orElse(null))) {
            world.setAttribute(ATTRIBUTE_VIEWS, properties);
        }
    }

    /**
     * Indicates whether the user has done anything with the views.
     */
    boolean isCustomised() {
        return (views.size() > 1) || (! views.get(0).name.equals(DEFAULT_NAME));
    }

    List<EditorView> getViews() {
        return Collections.unmodifiableList(views);
    }

    EditorView getActive() {
        return active;
    }

    void setActive(EditorView view) {
        active = view;
        changed();
    }

    /**
     * Add a view that looks at the same thing as another one, next to it.
     */
    EditorView add(EditorView original) {
        final EditorView view = new EditorView(createName(), original);
        views.add(views.indexOf(original) + 1, view);
        changed();
        return view;
    }

    void remove(EditorView view) {
        views.remove(view);
        changed();
    }

    void rename(EditorView view, String name) {
        view.name = name;
        changed();
    }

    void move(EditorView view, int distance) {
        final int index = views.indexOf(view);
        Collections.swap(views, index, index + distance);
        changed();
    }

    /**
     * Keep looking at the same things after the map has been shifted, rotated or scaled.
     */
    void transform(Set<Dimension.Anchor> anchors, CoordinateTransform transform) {
        for (EditorView view: views) {
            if (anchors.contains(view.anchor)) {
                view.mapPosition = transform.transform(view.mapPosition);
                if (view.threeDeeState != null) {
                    view.threeDeeState = view.threeDeeState.transform(transform);
                }
            }
        }
    }

    void addListener(Runnable listener) {
        listeners.add(listener);
    }

    void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private String createName() {
        for (int i = 2; ; i++) {
            final String name = "View " + i;
            if (views.stream().noneMatch(view -> name.equalsIgnoreCase(view.name))) {
                return name;
            }
        }
    }

    private void changed() {
        new ArrayList<>(listeners).forEach(Runnable::run);
    }

    private final List<EditorView> views = new ArrayList<>(Collections.singletonList(new EditorView(DEFAULT_NAME)));
    private EditorView active = views.get(0);
    private final List<Runnable> listeners = new ArrayList<>();

    private static final String DEFAULT_NAME = "Main";
    private static final AttributeKey<HashMap<String, Object>> ATTRIBUTE_VIEWS = new AttributeKey<>("org.pepsoft.worldpainter.views");
    private static final Logger logger = LoggerFactory.getLogger(EditorViews.class);
}
