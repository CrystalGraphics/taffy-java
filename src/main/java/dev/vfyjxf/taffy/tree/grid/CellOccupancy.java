package dev.vfyjxf.taffy.tree.grid;

import dev.vfyjxf.taffy.geometry.AbsoluteAxis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static dev.vfyjxf.taffy.geometry.AbsoluteAxis.HORIZONTAL;

/**
 * Which cells have an item in them, kept as ranges along each track so a span of thousands costs one entry.
 *
 * <p>Ported from Taffy's {@code compute/grid/types/cell_occupancy.rs}, MIT.</p>
 */
final class CellOccupancy {

    static final int FREE = Integer.MIN_VALUE;

    final TrackCounts columns;
    final TrackCounts rows;
    private final List<Taken> columnTaken = new ArrayList<>();
    private final List<Taken> rowTaken = new ArrayList<>();

    /** The taken ranges of one track, in order, never touching. */
    private static final class Taken {
        int[] ranges = new int[4];
        int size;
        /** The line after the last item placed here automatically, for sparse packing; {@link #FREE} for none. */
        int cursor = FREE;

        void add(int start, int end) {
            int i = 0;
            while (i < size && ranges[i + 1] < start) i += 2;
            int j = i;
            while (j < size && ranges[j] <= end) {
                start = Math.min(start, ranges[j]);
                end = Math.max(end, ranges[j + 1]);
                j += 2;
            }
            int grown = size - (j - i) + 2;
            if (grown > ranges.length) ranges = Arrays.copyOf(ranges, Math.max(grown, ranges.length * 2));
            System.arraycopy(ranges, j, ranges, i + 2, size - j);
            ranges[i] = start;
            ranges[i + 1] = end;
            size = grown;
        }

        /** The end of the last range that overlaps, or {@link #FREE}. */
        int blockedUntil(int start, int end) {
            for (int i = size - 2; i >= 0 && ranges[i + 1] > start; i -= 2) {
                if (ranges[i] < end) return ranges[i + 1];
            }
            return FREE;
        }
    }

    CellOccupancy(TrackCounts columns, TrackCounts rows) {
        this.columns = columns;
        this.rows = rows;
        for (int i = columns.all(); i > 0; i--) columnTaken.add(null);
        for (int i = rows.all(); i > 0; i--) rowTaken.add(null);
    }

    TrackCounts counts(AbsoluteAxis axis) {
        return axis == HORIZONTAL ? columns : rows;
    }

    private List<Taken> taken(AbsoluteAxis axis) {
        return axis == HORIZONTAL ? columnTaken : rowTaken;
    }

    private Taken at(AbsoluteAxis axis, int track) {
        List<Taken> all = taken(axis);
        Taken found = all.get(track);
        if (found == null) all.set(track, found = new Taken());
        return found;
    }

    private void grow(AbsoluteAxis axis, int start, int end) {
        TrackCounts counts = counts(axis);
        int before = counts.firstLine() - start, after = end - counts.lastLine();
        if (before > 0) {
            taken(axis).addAll(0, Arrays.asList(new Taken[before]));
            counts.before += before;
        }
        if (after > 0) {
            taken(axis).addAll(Arrays.asList(new Taken[after]));
            counts.after += after;
        }
    }

    /** Takes the cells, growing the implicit grid to hold them. {@code auto} moves the packing cursor past them. */
    void take(AbsoluteAxis primary, int primaryStart, int primaryEnd, int secondaryStart, int secondaryEnd, boolean auto) {
        AbsoluteAxis secondary = primary.other();
        grow(primary, primaryStart, primaryEnd);
        grow(secondary, secondaryStart, secondaryEnd);
        for (int line = primaryStart; line < primaryEnd; line++) {
            at(primary, line + counts(primary).before).add(secondaryStart, secondaryEnd);
        }
        for (int line = secondaryStart; line < secondaryEnd; line++) {
            at(secondary, line + counts(secondary).before).add(primaryStart, primaryEnd);
        }
        if (auto) {
            Taken track = at(secondary, secondaryStart + counts(secondary).before);
            track.cursor = Math.max(track.cursor, primaryEnd);
        }
    }

    /** The next line along {@code primary} worth trying when the area is taken, or {@link #FREE} when it isn't. */
    int blockedUntil(AbsoluteAxis primary, int primaryStart, int primaryEnd, int secondaryStart, int secondaryEnd) {
        List<Taken> tracks = taken(primary.other());
        int before = counts(primary.other()).before, until = FREE;
        for (int i = Math.max(secondaryStart + before, 0); i < Math.min(secondaryEnd + before, tracks.size()); i++) {
            Taken track = tracks.get(i);
            if (track != null) until = Math.max(until, track.blockedUntil(primaryStart, primaryEnd));
        }
        return until;
    }

    /** The line after the last of these tracks with anything in it, or {@link #FREE}. */
    int occupiedUntil(AbsoluteAxis axis, int start, int end) {
        int before = counts(axis).before;
        for (int i = Math.min(end + before, taken(axis).size()) - 1; i >= Math.max(start + before, 0); i--) {
            if (occupied(axis, i)) return i - before + 1;
        }
        return FREE;
    }

    boolean occupied(AbsoluteAxis axis, int track) {
        List<Taken> tracks = taken(axis);
        return track < tracks.size() && tracks.get(track) != null && tracks.get(track).size > 0;
    }

    /** Where sparse packing goes on from in the track at {@code line} of {@code secondary}, or {@link #FREE}. */
    int cursor(AbsoluteAxis secondary, int line) {
        int track = line + counts(secondary).before;
        List<Taken> tracks = taken(secondary);
        return track < 0 || track >= tracks.size() || tracks.get(track) == null ? FREE : tracks.get(track).cursor;
    }
}
