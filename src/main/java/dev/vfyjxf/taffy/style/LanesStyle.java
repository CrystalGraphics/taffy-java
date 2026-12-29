package dev.vfyjxf.taffy.style;

/**
 * CrystalGUI: what makes a grid a grid-lanes (masonry) container: one axis has tracks, and items stack along the
 * other, each in the lane that's filled least.
 *
 * <pre>{@code
 * style.display = TaffyDisplay.GRID;
 * style.lanes = new LanesStyle(true, false, false, false, 16f, 0f); // columns, ties within 16px
 * }</pre>
 *
 * @param columns          the lanes are columns, so items stack downwards
 * @param trackReverse     the lanes are filled from the last one
 * @param fillReverse      items stack from the far end
 * @param dense            an item goes back into an earlier opening it fits
 * @param tolerance        lanes no more than this much longer than the shortest tie with it, in pixels
 * @param tolerancePercent the same as a fraction of the grid axis' size, used where it isn't NaN
 */
public record LanesStyle(boolean columns, boolean trackReverse, boolean fillReverse, boolean dense, float tolerance,
                         float tolerancePercent) {
}
