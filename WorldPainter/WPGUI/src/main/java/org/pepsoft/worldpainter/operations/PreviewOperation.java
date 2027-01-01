package org.pepsoft.worldpainter.operations;

import java.awt.*;
import java.util.function.Consumer;

/**
 * An operation that shows what it will change before the user clicks. The methods should be invoked on the event thread.
 */
public interface PreviewOperation extends Operation {
    /**
     * Tell the operation that the mouse is over a location in another view than the one it is configured with.
     *
     * @param location The location in world coordinates, or {@code null} if the mouse has left the view.
     */
    void hover(Point location);

    /**
     * Tell the operation that the mouse is over a location in a view in which things can be seen that are above each
     * other.
     *
     * @param location The location in world coordinates, or {@code null} if the mouse has left the view.
     * @param height   The height of what the mouse is over, or {@code null} if that is not known.
     */
    default void hover(Point location, Integer height) {
        hover(location);
    }

    /**
     * Add something that should be told about the area that will be changed.
     *
     * @param listener Will be invoked with {@code null} if there is no such area.
     */
    void addPreviewListener(Consumer<Highlight> listener);

    void removePreviewListener(Consumer<Highlight> listener);
}
