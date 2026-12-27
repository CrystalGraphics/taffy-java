package dev.vfyjxf.taffy.tree.grid;

import dev.vfyjxf.taffy.geometry.AbsoluteAxis;
import dev.vfyjxf.taffy.geometry.TaffyLine;
import dev.vfyjxf.taffy.style.GridPlacement;
import dev.vfyjxf.taffy.style.GridRepetition;
import dev.vfyjxf.taffy.style.GridTemplateArea;
import dev.vfyjxf.taffy.style.GridTemplateComponent;
import dev.vfyjxf.taffy.style.SubgridLineNames;
import dev.vfyjxf.taffy.style.TaffyStyle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * A grid's named lines and areas, and what a placement by name comes to.
 *
 * <p>Ported from Taffy's {@code compute/grid/types/named.rs}, MIT. A subgrid's inherited names are CrystalGUI's.</p>
 */
final class GridNames {

    private final Axis columns = new Axis();
    private final Axis rows = new Axis();

    /** The lines of one axis, from zero at the explicit grid's first. */
    private static final class Axis {
        final Map<String, TreeSet<Integer>> lines = new HashMap<>();
        /** Each area's first and last line, {@code grid-template-areas}' and the parent's; no lines named like one. */
        final Map<String, List<Integer>> areas = new HashMap<>();
        int explicit;
        int areaTracks;

        void name(String name, int line) {
            lines.computeIfAbsent(name, n -> new TreeSet<>()).add(line);
        }

        void area(String name, int start, int end) {
            areas.put(name, List.of(start, end));
            name(name + "-start", start);
            name(name + "-end", end);
        }
    }

    /**
     * @param columnTracks  {@code grid-template-columns}
     * @param columnRepeats how often {@code repeat(auto-fill)} repeats
     * @param inColumns     what a subgrid takes from its parent, or null
     */
    GridNames(TaffyStyle style, List<GridTemplateComponent> columnTracks, int columnRepeats,
              List<GridTemplateComponent> rowTracks, int rowRepeats, SubgridAxis inColumns, SubgridAxis inRows) {
        int lastColumn = inColumns == null ? Integer.MAX_VALUE : inColumns.span, lastRow = inRows == null ? Integer.MAX_VALUE : inRows.span;
        columns.areaTracks = style.gridTemplateAreaColumns;
        rows.areaTracks = style.gridTemplateAreaRows;
        for (GridTemplateArea area : style.gridTemplateAreas) {
            columns.area(area.getName(), Math.min(area.getColumnStart() - 1, lastColumn), Math.min(area.getColumnEnd() - 1, lastColumn));
            rows.area(area.getName(), Math.min(area.getRowStart() - 1, lastRow), Math.min(area.getRowEnd() - 1, lastRow));
            columns.areaTracks = Math.max(columns.areaTracks, area.getColumnEnd() - 1);
            rows.areaTracks = Math.max(rows.areaTracks, area.getRowEnd() - 1);
        }
        if (inColumns != null) inherit(columns, inColumns, style.gridTemplateColumnsSubgrid);
        else template(columns, style.gridTemplateColumnNames, columnTracks, columnRepeats);
        if (inRows != null) inherit(rows, inRows, style.gridTemplateRowsSubgrid);
        else template(rows, style.gridTemplateRowNames, rowTracks, rowRepeats);
    }

    private static void template(Axis axis, List<List<String>> names, List<GridTemplateComponent> tracks, int autoRepeats) {
        int line = 0;
        for (int i = 0; ; i++) {
            if (i < names.size()) {
                for (String name : names.get(i)) axis.name(name, line);
            }
            if (i >= tracks.size() || line > TrackCounts.MAX_TRACKS) return;
            GridTemplateComponent track = tracks.get(i);
            if (track.isSingle()) {
                line++;
                continue;
            }
            GridRepetition repeat = track.getRepeat();
            int times = repeat.isAutoRepetition() ? autoRepeats : repeat.getCount();
            for (int t = 0; t < times && line <= TrackCounts.MAX_TRACKS; t++) {
                for (int l = 0; l < repeat.getLineNames().size(); l++) {
                    for (String name : repeat.getLineNames().get(l)) axis.name(name, line + l);
                }
                line += repeat.getTrackCount();
            }
        }
    }

    private static void inherit(Axis axis, SubgridAxis from, SubgridLineNames own) {
        from.names.forEach((name, lines) -> lines.forEach(line -> axis.name(name, line)));
        from.areas.forEach((name, lines) -> {
            axis.areas.putIfAbsent(name, lines);
            axis.name(name + "-start", lines.get(0));
            axis.name(name + "-end", lines.get(1));
        });
        List<List<String>> names = own.lines(from.span);
        for (int line = 0; line < names.size(); line++) {
            for (String name : names.get(line)) axis.name(name, line);
        }
    }

    private Axis axis(AbsoluteAxis axis) {
        return axis == AbsoluteAxis.HORIZONTAL ? columns : rows;
    }

    int areaTracks(AbsoluteAxis axis) {
        return axis(axis).areaTracks;
    }

    void setExplicit(AbsoluteAxis axis, int tracks) {
        axis(axis).explicit = tracks;
    }

    /**
     * What a subgrid on {@code span} tracks from line {@code start} inherits.
     *
     * @param opposite whether its direction is the other one, so its first line is the parent's last
     */
    SubgridAxis inherited(AbsoluteAxis of, int start, int span, float gap, boolean opposite) {
        Axis axis = axis(of);
        Map<String, List<Integer>> names = new HashMap<>();
        axis.lines.forEach((name, lines) -> {
            if (areaEdge(axis, name) && lines.size() == 1) return;
            List<Integer> inside = new ArrayList<>();
            for (int line : lines) {
                int local = line - start;
                if (local >= 0 && local <= span) inside.add(opposite ? span - local : local);
            }
            if (!inside.isEmpty()) names.put(name, inside);
        });
        Map<String, List<Integer>> areas = new HashMap<>();
        axis.areas.forEach((name, lines) -> {
            int first = Math.max(lines.get(0) - start, 0), last = Math.min(lines.get(1) - start, span);
            if (first < last) areas.put(name, opposite ? List.of(span - last, span - first) : List.of(first, last));
        });
        return new SubgridAxis(span, names, areas, gap, null, null);
    }

    /** Whether {@code name} is an area's own edge, which a subgrid takes from the area, cut to its lines. */
    private static boolean areaEdge(Axis axis, String name) {
        return name.endsWith("-start") && axis.areas.containsKey(name.substring(0, name.length() - 6))
            || name.endsWith("-end") && axis.areas.containsKey(name.substring(0, name.length() - 4));
    }

    /** {@code placement} with its names replaced by lines. */
    Placement resolve(AbsoluteAxis of, TaffyLine<GridPlacement> placement) {
        Axis axis = axis(of);
        Placement out = new Placement();
        GridPlacement start = placement.start, end = placement.end;
        if (start.isNamedLine()) out.startLine(named(axis, start, true));
        else if (start.isLine() && start.getValue() != 0) out.startLine(numbered(axis, start.getValue()));
        else if (start.isSpan()) out.startSpan(start.getValue());
        if (end.isNamedLine()) out.endLine(named(axis, end, false));
        else if (end.isLine() && end.getValue() != 0) out.endLine(numbered(axis, end.getValue()));
        else if (end.isSpan()) out.endSpan(end.getValue());

        if (end.isNamedSpan()) {
            if (out.startsAtLine()) out.endLine(forwards(axis, lines(axis, end.getLineName()), out.start + 1, end.getValue()));
            else out.endSpan(1);
        }
        if (start.isNamedSpan()) {
            if (out.endsAtLine()) out.startLine(backwards(axis, lines(axis, start.getLineName()), out.end - 1, start.getValue()));
            else out.startSpan(1);
        }
        return out;
    }

    private static int numbered(Axis axis, int number) {
        return TrackCounts.clamp(number > 0 ? number - 1 : number + axis.explicit + 1);
    }

    private static int named(Axis axis, GridPlacement placement, boolean start) {
        String name = placement.getLineName();
        int n = placement.getNthIndex();
        if (n == 0) {
            TreeSet<Integer> edge = axis.lines.get(name + (start ? "-start" : "-end"));
            if (edge != null) return edge.first();
        }
        List<Integer> lines = lines(axis, name);
        return n >= 0 ? forwards(axis, lines, 0, Math.max(n, 1)) : backwards(axis, lines, axis.explicit, -n);
    }

    private static List<Integer> lines(Axis axis, String name) {
        TreeSet<Integer> lines = axis.lines.get(name);
        return lines == null ? List.of() : new ArrayList<>(lines);
    }

    /** The {@code n}th of {@code lines} from {@code first} on. Every implicit line after the grid counts as named. */
    private static int forwards(Axis axis, List<Integer> lines, int first, int n) {
        first = Math.max(first, 0);
        int seen = 0;
        for (int line : lines) {
            if (line >= first && ++seen == n) return line;
        }
        return TrackCounts.clamp(Math.max(first, axis.explicit + 1) + n - seen - 1);
    }

    /** The {@code n}th of {@code lines} back from {@code last}. Every implicit line before the grid counts as named. */
    private static int backwards(Axis axis, List<Integer> lines, int last, int n) {
        last = Math.min(last, axis.explicit);
        int seen = 0;
        for (int i = lines.size() - 1; i >= 0; i--) {
            if (lines.get(i) <= last && ++seen == n) return lines.get(i);
        }
        return TrackCounts.clamp(Math.min(last, -1) - (n - seen) + 1);
    }
}
