package org.pepsoft.worldpainter.selection;

import org.pepsoft.util.ObservableBoolean;
import org.pepsoft.worldpainter.Dimension;
import org.pepsoft.worldpainter.WorldPainterView;
import org.pepsoft.worldpainter.brushes.Brush;
import org.pepsoft.worldpainter.brushes.BrushShape;
import org.pepsoft.worldpainter.brushes.RotatedBrush;
import org.pepsoft.worldpainter.operations.AbstractBrushOperation;
import org.pepsoft.worldpainter.operations.Symmetry;
import org.pepsoft.worldpainter.operations.StandardOptionsPanel;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.geom.Arc2D;
import java.awt.geom.Path2D;

/**
 * Created by Pepijn Schmitz on 03-11-16.
 */
public class EditSelectionOperation extends AbstractBrushOperation {
    public EditSelectionOperation(WorldPainterView view, ObservableBoolean selectionState) {
        super("Edit Selection", "Expand or shrink the selection", view, "operation.selection.edit", "edit_selection");
        this.selectionState = selectionState;
    }

    @Override
    public JPanel getOptionsPanel() {
        return OPTIONS_PANEL;
    }

    @Override
    public boolean isSymmetrySupported() {
        return true;
    }

    @Override
    protected void tick(int centreX, int centreY, boolean inverse, boolean first, float dynamicLevel) {
        final Dimension dimension = getDimension();
        if (dimension == null) {
            // Probably some kind of race condition
            return;
        }

        // Create a geometric shape corresponding to the brush size, shape and
        // rotation
        Shape shape;
        final Brush brush = getOriginalBrush();
        // Create it where the user clicked, and then mirror or turn it if the user wants symmetry
        final Symmetry.Turn turn = getTurn(), turnBack = turn.invert();
        final int brushX = turnBack.getX(centreX, centreY), brushY = turnBack.getY(centreX, centreY);
        final int brushRadius = brush.getRadius();
        switch (brush.getBrushShape()) {
            case BITMAP:
            case SQUARE:
                shape = new Rectangle(brushX - brushRadius, brushY - brushRadius, brushRadius * 2 + 1, brushRadius * 2 + 1);
                if (brush instanceof RotatedBrush) {
                    int rotation = ((RotatedBrush) brush).getDegrees();
                    if (rotation != 0) {
                        shape = new Path2D.Float(shape, AffineTransform.getRotateInstance(rotation / DEGREES_TO_RADIANS, brushX, brushY));
                    }
                }
                break;
            case CIRCLE:
                shape = new Arc2D.Float(brushX - brushRadius, brushY - brushRadius, brushRadius * 2 + 1, brushRadius * 2 + 1, 0.0f, 360.0f, Arc2D.CHORD);
                break;
            default:
                throw new InternalError();
        }
        if (Symmetry.getInstance().isEnabled()) {
            // Blocks are selected if their corner is in the shape. Move it a little, so that no corners are exactly on the
            // edge. Otherwise it would depend on the side whether those are included. A circle has to be exactly around the
            // middle one
            final AffineTransform transform = new AffineTransform(turn.xx, turn.yx, turn.xy, turn.yy, turn.dx, turn.dy);
            final double offset = (brush.getBrushShape() == BrushShape.CIRCLE) ? -0.5 : -0.01;
            transform.translate(offset, offset);
            shape = transform.createTransformedShape(shape);
        }

        dimension.setEventsInhibited(true);
        try {
            SelectionHelper selectionHelper = new SelectionHelper(dimension);
            if (inverse) {
                selectionHelper.removeFromSelection(shape);
            } else {
                selectionHelper.addToSelection(shape);
                // TODO: make this work correctly with undo/redo, and make "inside selection" ineffective when there is no selection, to avoid confusion
//                selectionState.setValue(true);
            }
        } finally {
            dimension.setEventsInhibited(false);
        }
    }

    private final ObservableBoolean selectionState;

    private static final JPanel OPTIONS_PANEL = new StandardOptionsPanel("Edit Selection", "<ul><li>Left-click to add to the selection<li>Right-click to remove from the selection</ul>");
    private static final double DEGREES_TO_RADIANS = 360 / (Math.PI * 2);
}