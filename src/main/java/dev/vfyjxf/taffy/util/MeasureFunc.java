package dev.vfyjxf.taffy.util;

import dev.vfyjxf.taffy.geometry.FloatSize;
import dev.vfyjxf.taffy.geometry.TaffySize;
import dev.vfyjxf.taffy.style.AvailableSpace;

/**
 * Functional interface for measuring leaf nodes (e.g., text content).
 */
@FunctionalInterface
public interface MeasureFunc {

    /**
     * Measures the intrinsic size of a node.
     *
     * @param knownDimensions  Known dimensions constraint (may have null values)
     * @param availableSpace   Available space constraint
     * @return The measured size of the node
     */
    FloatSize measure(
        FloatSize knownDimensions,
        TaffySize<AvailableSpace> availableSpace
    );

    /**
     * CrystalGUI: the first baseline of this content laid out {@code contentWidth} wide, down from its top; NaN for none,
     * and then {@code align-items: baseline} uses the box's bottom.
     */
    default float firstBaseline(float contentWidth) {
        return Float.NaN;
    }

    /** CrystalGUI: the last line's baseline, measured as {@link #firstBaseline} is. */
    default float lastBaseline(float contentWidth) {
        return firstBaseline(contentWidth);
    }

    /**
     * CrystalGUI: whether the node keeps its measured size with children in it, as CSS's replaced elements do. Its
     * children are laid out in that size and never change it.
     */
    default boolean replaced() {
        return false;
    }

    /**
     * CrystalGUI: whether it is a picture that a percentage width or max-width lets shrink to nothing: CSS's
     * "compressible" replaced elements.
     */
    default boolean compressible() {
        return false;
    }

    /**
     * CrystalGUI: whether this content flows round the floats of its block formatting context, as CSS's line boxes do,
     * rather than standing beside them as a box of its own.
     */
    default boolean flowsRoundFloats() {
        return false;
    }

    /**
     * CrystalGUI: the floats beside the node, given before it is measured where it {@link #flowsRoundFloats}: four
     * numbers for each band, its top, bottom, and how far in it is taken from the left and from the right, all from the
     * node's border box. Empty where there are none.
     */
    default void floats(float[] bands) {
    }

    /** CrystalGUI: whether there are floats in this content, which {@link #placedFloats} then has. */
    default boolean holdsFloats() {
        return false;
    }

    /**
     * CrystalGUI: the floats that were placed when this was last measured after {@link #floats}, whose height then doesn't
     * hold them: they are the formatting context's. Five numbers for each: its margin box's left, top, width and height,
     * from the node's border box, and 1 for one on the right.
     */
    default float[] placedFloats() {
        return new float[0];
    }
}
