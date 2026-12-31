package org.pepsoft.worldpainter.threedeeview;

import org.pepsoft.minecraft.Material;
import org.pepsoft.worldpainter.ColourScheme;
import org.pepsoft.worldpainter.Configuration;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * The colours of blocks, of which the ones that look different because of a mod or a resource pack are derived from their
 * textures. Thread safe.
 */
final class TextureColourScheme implements ColourScheme {
    private TextureColourScheme(ColourScheme colourScheme) {
        this.colourScheme = colourScheme;
    }

    /**
     * Get the colours to use in the 3D view.
     *
     * @param colourScheme The normal colours.
     */
    static ColourScheme create(ColourScheme colourScheme) {
        // Don't load them here, because that may take a while
        final Configuration config = Configuration.getInstance();
        return ((config != null) && (! config.getThreeDeeResources().isEmpty())) ? new TextureColourScheme(colourScheme) : colourScheme;
    }

    @Override
    public int getColour(Material material) {
        final Integer colour = colours.get(material);
        return (colour != null) ? colour : determineColour(material);
    }

    private synchronized int determineColour(Material material) {
        final int customColour = BlockTextures.getCustomColour(material), colour = (customColour != -1) ? customColour : colourScheme.getColour(material);
        // This is used very often, so avoid having to wait for other threads, by not changing the existing map
        final Map<Material, Integer> newColours = new IdentityHashMap<>(colours);
        newColours.put(material, colour);
        colours = newColours;
        return colour;
    }

    private final ColourScheme colourScheme;
    private volatile Map<Material, Integer> colours = new IdentityHashMap<>();
}
