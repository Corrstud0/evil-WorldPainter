package org.pepsoft.worldpainter;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;

/**
 * Shows from above what a noise preset looks like on flat ground.
 */
public final class NoisePreview extends JComponent {
    /**
     * @param rows The height in blocks.
     */
    public NoisePreview(int columns, int rows) {
        final java.awt.Dimension size = new java.awt.Dimension(SettingsForm.scale(columns * BLOCK_SIZE), SettingsForm.scale(rows * BLOCK_SIZE));
        setPreferredSize(size);
        setMinimumSize(new java.awt.Dimension(1, size.height));
    }

    /**
     * @param preset The preset to show, or {@code null} for none.
     */
    public void setPreset(NoisePreset preset) {
        material = (preset != null) ? preset.toMaterial() : null;
        image = null;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        final int blockSize = Math.max(1, SettingsForm.scale(BLOCK_SIZE)), columns = (getWidth() + blockSize - 1) / blockSize, rows = (getHeight() + blockSize - 1) / blockSize;
        if ((material == null) || (columns <= 0) || (rows <= 0)) {
            return;
        }
        if ((image == null) || (image.getWidth() != columns) || (image.getHeight() != rows)) {
            image = new BufferedImage(columns, rows, BufferedImage.TYPE_INT_RGB);
            final ColourScheme colourScheme = App.getInstance().getColourScheme();
            for (int y = 0; y < rows; y++) {
                for (int x = 0; x < columns; x++) {
                    image.setRGB(x, y, colourScheme.getColour(material.getMaterial(0L, x, y, 0)));
                }
            }
        }
        g.drawImage(image, 0, 0, columns * blockSize, rows * blockSize, null);
    }

    private MixedMaterial material;
    private BufferedImage image;

    private static final int BLOCK_SIZE = 3;
    private static final long serialVersionUID = 1L;
}
