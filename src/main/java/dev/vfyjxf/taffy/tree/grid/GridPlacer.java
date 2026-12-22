package dev.vfyjxf.taffy.tree.grid;

import dev.vfyjxf.taffy.geometry.AbsoluteAxis;
import dev.vfyjxf.taffy.style.GridAutoFlow;

import java.util.List;
import java.util.Set;

import static dev.vfyjxf.taffy.tree.grid.CellOccupancy.FREE;

/**
 * Finds each item its cells: the ones placed on both axes first, then the ones locked to a row, then the rest in order.
 *
 * <p>Ported from Taffy's {@code compute/grid/placement.rs} and {@code implicit_grid.rs}, MIT.</p>
 */
final class GridPlacer {

    private final List<GridItem> items;
    private CellOccupancy cells;
    /** The axis {@code grid-auto-flow} fills first. */
    private final AbsoluteAxis primary;
    private final AbsoluteAxis secondary;
    private final boolean dense;

    private GridPlacer(List<GridItem> items, CellOccupancy cells, GridAutoFlow flow) {
        this.items = items;
        this.cells = cells;
        this.primary = flow.isRow() ? AbsoluteAxis.HORIZONTAL : AbsoluteAxis.VERTICAL;
        this.secondary = primary.other();
        this.dense = flow.isDense();
    }

    /**
     * Places {@code items}, whose {@link GridItem#wanted} is set, and returns the cells, whose counts are the grid's.
     *
     * @param shared the axes whose tracks are the parent grid's, which get no implicit ones
     */
    static CellOccupancy place(List<GridItem> items, int explicitColumns, int explicitRows, GridAutoFlow flow,
                               Set<AbsoluteAxis> shared) {
        GridPlacer placer = new GridPlacer(items, cells(items, explicitColumns, explicitRows), flow);
        placer.placeLocked();
        if (!shared.isEmpty()) placer.keepInside(shared);
        placer.placeRest();
        return placer.cells;
    }

    private static CellOccupancy cells(List<GridItem> items, int explicitColumns, int explicitRows) {
        return new CellOccupancy(estimate(items, AbsoluteAxis.HORIZONTAL, explicitColumns),
            estimate(items, AbsoluteAxis.VERTICAL, explicitRows));
    }

    /** Moves what is outside a subgrid onto its nearest track, as Chromium does: after the locked items have found cells. */
    private void keepInside(Set<AbsoluteAxis> shared) {
        for (AbsoluteAxis axis : shared) {
            int tracks = cells.counts(axis).explicit;
            for (GridItem item : items) item.wanted(axis).clampTo(tracks);
        }
        int columns = cells.columns.explicit, rows = cells.rows.explicit;
        cells = cells(items, columns, rows);
        for (GridItem item : items) {
            if (!item.wanted(secondary).isDefinite()) continue;
            for (AbsoluteAxis axis : shared) {
                GridSpan at = item.span(axis);
                int tracks = cells.counts(axis).explicit, start = Math.max(0, Math.min(tracks - 1, at.start));
                at.place(start, Math.max(start + 1, Math.min(tracks, at.end)));
            }
            GridSpan p = item.span(primary), s = item.span(secondary);
            cells.take(primary, p.start, p.end, s.start, s.end, false);
        }
    }

    private static TrackCounts estimate(List<GridItem> items, AbsoluteAxis axis, int explicit) {
        int first = 0, last = 0, span = 0;
        for (GridItem item : items) {
            Placement wanted = item.wanted(axis);
            if (wanted.isDefinite()) {
                first = Math.min(first, wanted.firstLine());
                last = Math.max(last, wanted.lastLine());
            } else {
                span = Math.max(span, wanted.span());
            }
        }
        int before = -Math.max(first, -TrackCounts.MAX_TRACKS);
        int after = Math.max(0, Math.min(last, TrackCounts.MAX_TRACKS) - explicit);
        return new TrackCounts(before, explicit, Math.max(after, span - explicit - before));
    }

    /** Items with a line on both axes, then the ones locked to a track of the second. */
    private void placeLocked() {
        for (GridItem item : items) {
            Placement p = item.wanted(primary), s = item.wanted(secondary);
            if (p.isDefinite() && s.isDefinite()) {
                record(item, p.firstLine(), p.lastLine(), s.firstLine(), s.lastLine(), false);
            }
        }
        for (GridItem item : items) {
            if (item.wanted(secondary).isDefinite() && !item.wanted(primary).isDefinite()) placeInTrack(item);
        }
    }

    private void placeRest() {
        int primaryAt = cells.counts(primary).firstLine(), secondaryAt = cells.counts(secondary).firstLine();
        int primaryStart = primaryAt, secondaryStart = secondaryAt;
        for (GridItem item : items) {
            if (item.wanted(secondary).isDefinite()) continue;
            placeAnywhere(item, primaryAt, secondaryAt);
            if (!dense) {
                primaryAt = item.span(primary).end;
                secondaryAt = item.span(secondary).start;
            } else {
                primaryAt = primaryStart;
                secondaryAt = secondaryStart;
            }
        }
    }

    private void placeInTrack(GridItem item) {
        Placement locked = item.wanted(secondary);
        int start = locked.firstLine(), end = locked.lastLine(), span = item.wanted(primary).span();
        int at = dense ? FREE : cells.cursor(secondary, start);
        if (at == FREE) at = cells.counts(primary).firstLine();
        for (int next; (next = cells.blockedUntil(primary, at, at + span, start, end)) != FREE; ) at = next;
        record(item, at, at + span, start, end, true);
    }

    private void placeAnywhere(GridItem item, int primaryAt, int secondaryAt) {
        Placement wanted = item.wanted(primary);
        int across = item.wanted(secondary).span();
        if (wanted.isDefinite()) {
            int start = wanted.firstLine(), end = wanted.lastLine();
            int at = dense ? cells.counts(secondary).firstLine() : start < primaryAt ? secondaryAt + 1 : secondaryAt;
            for (int next; (next = cells.blockedUntil(secondary, at, at + across, start, end)) != FREE; ) at = next;
            record(item, start, end, at, at + across, true);
            return;
        }
        int span = wanted.span(), first = cells.counts(primary).firstLine(), last = cells.counts(primary).lastLine();
        boolean spansAll = span >= cells.counts(primary).all();
        while (true) {
            if (primaryAt + span > last) {
                if (primaryAt == first) break;
                secondaryAt++;
                primaryAt = first;
                continue;
            }
            int next = spansAll ? cells.occupiedUntil(secondary, secondaryAt, secondaryAt + across)
                : cells.blockedUntil(primary, primaryAt, primaryAt + span, secondaryAt, secondaryAt + across);
            if (next == FREE) break;
            if (spansAll) {
                secondaryAt = next;
                primaryAt = first;
            } else {
                primaryAt = next;
            }
        }
        record(item, primaryAt, primaryAt + span, secondaryAt, secondaryAt + across, true);
    }

    private void record(GridItem item, int primaryStart, int primaryEnd, int secondaryStart, int secondaryEnd, boolean auto) {
        int max = TrackCounts.MAX_TRACKS;
        primaryStart = Math.max(-max, Math.min(max - 1, primaryStart));
        primaryEnd = Math.max(primaryStart + 1, Math.min(max, primaryEnd));
        secondaryStart = Math.max(-max, Math.min(max - 1, secondaryStart));
        secondaryEnd = Math.max(secondaryStart + 1, Math.min(max, secondaryEnd));
        cells.take(primary, primaryStart, primaryEnd, secondaryStart, secondaryEnd, auto);
        item.span(primary).place(primaryStart, primaryEnd);
        item.span(secondary).place(secondaryStart, secondaryEnd);
    }
}
