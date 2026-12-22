package dev.vfyjxf.taffy.tree.grid;

import java.util.Map;
import java.util.Objects;

/**
 * What a grid hands an item that is a subgrid of it. The tree keeps it beside the item's cached sizes, which are only
 * right for the same tracks.
 */
public final class SubgridTracks {

    /** Null along an axis the subgrid has its own tracks on. */
    final SubgridAxis columns;
    final SubgridAxis rows;

    /** How far down to move an item for its row's baseline, by node id: the rows are shared, so the parent knows. */
    final Map<Long, Float> baselineShims;

    SubgridTracks(SubgridAxis columns, SubgridAxis rows, Map<Long, Float> baselineShims) {
        this.columns = columns;
        this.rows = rows;
        this.baselineShims = baselineShims;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof SubgridTracks other && Objects.equals(columns, other.columns)
            && Objects.equals(rows, other.rows) && baselineShims.equals(other.baselineShims);
    }

    @Override
    public int hashCode() {
        return Objects.hash(columns, rows, baselineShims);
    }
}
