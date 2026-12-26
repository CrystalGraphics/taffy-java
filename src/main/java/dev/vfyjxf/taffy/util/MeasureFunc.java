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
}
