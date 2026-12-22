package dev.vfyjxf.taffy.tree.grid;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What a subgrid takes from its parent along one axis: the lines' names, and the tracks once the parent has sized them.
 * In the subgrid's own direction, from its own first line.
 */
final class SubgridAxis {

    final int span;
    /** The parent's names on the subgrid's lines, each with its lines from zero. */
    final Map<String, List<Integer>> names;
    /** The parent's areas that reach into the subgrid, each as its two lines from zero, cut to the subgrid's. */
    final Map<String, List<Integer>> areas;
    /** The parent's gap, which is the subgrid's too when its own is {@code normal}. */
    final float gap;

    /** Each track's edges, from the first track's start; null until the parent's tracks have sizes. */
    final float[] starts;
    final float[] ends;

    SubgridAxis(int span, Map<String, List<Integer>> names, Map<String, List<Integer>> areas, float gap,
                float[] starts, float[] ends) {
        this.span = span;
        this.names = names;
        this.areas = areas;
        this.gap = gap;
        this.starts = starts;
        this.ends = ends;
    }

    SubgridAxis sized(float[] starts, float[] ends) {
        return new SubgridAxis(span, names, areas, gap, starts, ends);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof SubgridAxis other && span == other.span && gap == other.gap
            && Arrays.equals(starts, other.starts) && Arrays.equals(ends, other.ends)
            && names.equals(other.names) && areas.equals(other.areas);
    }

    @Override
    public int hashCode() {
        return Objects.hash(span, names, areas, gap, Arrays.hashCode(starts), Arrays.hashCode(ends));
    }
}
