package dev.vfyjxf.taffy.tree.grid;

import dev.vfyjxf.taffy.geometry.AbsoluteAxis;
import dev.vfyjxf.taffy.style.GridRepetition;
import dev.vfyjxf.taffy.style.GridTemplateComponent;
import dev.vfyjxf.taffy.style.LengthPercentage;
import dev.vfyjxf.taffy.style.TaffyStyle;
import dev.vfyjxf.taffy.style.TrackSizingFunction;

import java.util.ArrayList;
import java.util.List;

import static dev.vfyjxf.taffy.geometry.AbsoluteAxis.HORIZONTAL;

/**
 * {@code grid-template-columns} or {@code grid-template-rows}: how many tracks it makes, and the tracks themselves.
 *
 * <p>Ported from Taffy's {@code compute/grid/explicit_grid.rs}, MIT.</p>
 */
final class TemplateTracks {

    final List<GridTemplateComponent> components;
    private final List<TrackSizingFunction> implicit;
    final LengthPercentage gap;

    /** How often {@code repeat(auto-fill)} repeats. */
    int repeats;
    /** How many tracks it makes. */
    int count;

    /** CrystalGUI: an axis with no tracks of its own, which a grid-lanes container's stacking axis is. */
    TemplateTracks(TaffyStyle style) {
        components = List.of();
        implicit = List.of();
        gap = LengthPercentage.ZERO;
    }

    /**
     * CrystalGUI: what each track of a lane's {@code repeat(auto-fill)} came to, where their own sizes are their
     * contents'. Null until measured, when it repeats {@link #probes} times instead.
     */
    float[] measured;
    int probes;

    /** CrystalGUI: the auto repetition whose track sizes are their contents', which lanes measure first, or null. */
    GridRepetition intrinsic() {
        for (GridTemplateComponent component : components) {
            if (component.isSingle() || !component.getRepeat().isAutoRepetition()) continue;
            GridRepetition repeat = component.getRepeat();
            return repeat.hasFixedComponent() ? null : repeat;
        }
        return null;
    }

    /** CrystalGUI: the {@code repeat(auto-fit)} tracks as {@code {first, count}}, or null. */
    int[] autoFit() {
        int before = 0;
        for (GridTemplateComponent component : components) {
            if (component.isSingle()) {
                before++;
                continue;
            }
            GridRepetition repeat = component.getRepeat();
            if (repeat.getType() == GridRepetition.RepetitionType.AUTO_FIT) return new int[] {before, repeats * repeat.getTrackCount()};
            before += repeat.getCount() * repeat.getTrackCount();
        }
        return null;
    }

    TemplateTracks(TaffyStyle style, AbsoluteAxis axis) {
        boolean columns = axis == HORIZONTAL;
        List<GridTemplateComponent> repeating = columns ? style.gridTemplateColumnsWithRepeat : style.gridTemplateRowsWithRepeat;
        List<TrackSizingFunction> flat = columns ? style.gridTemplateColumns : style.gridTemplateRows;
        if (repeating != null && !repeating.isEmpty() || flat == null || flat.isEmpty()) {
            components = repeating == null ? List.of() : repeating;
        } else {
            components = new ArrayList<>(flat.size());
            for (TrackSizingFunction track : flat) components.add(GridTemplateComponent.single(track));
        }
        implicit = columns ? style.gridAutoColumns : style.gridAutoRows;
        gap = columns ? style.getGap().width : style.getGap().height;
    }

    /**
     * Works out {@link #repeats} and {@link #count}.
     *
     * @param size   the container's inner size, or NaN for one repetition
     * @param filled whether that size is a size or a maximum, so repeating stops before it and not after
     */
    void resolve(float size, boolean filled) {
        int fixed = 0, before = 0;
        GridRepetition auto = null;
        boolean allFixed = true;
        for (GridTemplateComponent component : components) {
            if (component.isSingle()) {
                fixed++;
                allFixed &= component.getSingle().hasFixedComponent();
                continue;
            }
            GridRepetition repeat = component.getRepeat();
            if (repeat.getTrackCount() == 0) return;
            allFixed &= repeat.hasFixedComponent();
            if (!repeat.isAutoRepetition()) {
                fixed = (int) Math.min(TrackCounts.MAX_TRACKS, fixed + (long) repeat.getCount() * repeat.getTrackCount());
            } else if (auto == null) {
                auto = repeat;
                before = fixed;
            } else {
                return;
            }
        }
        if (auto == null) {
            count = fixed;
            return;
        }
        boolean probing = !allFixed && measured == null;
        if (probing && probes == 0) return;
        int tracks = auto.getTrackCount(), room = TrackCounts.MAX_TRACKS - before;
        int fit = probing ? probes : fitting(auto, fixed, size, filled);
        repeats = room <= 0 ? 0 : Math.max(1, Math.min(fit, (room + tracks - 1) / tracks));
        count = Math.min(TrackCounts.MAX_TRACKS, fixed + tracks * repeats);
    }

    private int fitting(GridRepetition auto, int fixed, float size, boolean filled) {
        if (Float.isNaN(size)) return 1;
        float used = 0f;
        for (GridTemplateComponent component : components) {
            if (component.isSingle()) used += component.getSingle().getDefiniteValue(size);
            else if (!component.isAutoRepetition()) used += component.getRepeat().getCount() * sum(component.getRepeat(), size);
        }
        float gutter = Math.max(0f, GridTrack.resolve(gap, size)), each = measured == null ? sum(auto, size) : 0f;
        if (measured != null) {
            for (float track : measured) each += track;
        }
        used += each + (fixed + auto.getTrackCount() - 1) * gutter;
        if (used > size) return 1;
        float more = (size - used) / (each + auto.getTrackCount() * gutter);
        if (each + gutter <= 0f) return 1;
        return (int) Math.min(TrackCounts.MAX_TRACKS, (filled ? Math.floor(more) : Math.ceil(more)) + 1);
    }

    private static float sum(GridRepetition repeat, float size) {
        float sum = 0f;
        for (TrackSizingFunction track : repeat.getTracks()) sum += track.getDefiniteValue(size);
        return sum;
    }

    /** Every track of {@code counts}, implicit ones included, with a gutter before, between and after. */
    TrackList build(TrackCounts counts, CellOccupancy cells, AbsoluteAxis axis) {
        GridTrack[] tracks = new GridTrack[counts.all() * 2 + 1];
        tracks[0] = GridTrack.gutter(gap);
        int at = 0;
        for (int i = 0; i < counts.before; i++) {
            put(tracks, at++, implicit(Math.floorMod(i - counts.before, Math.max(implicit.size(), 1))));
        }
        int explicitEnd = counts.before + counts.explicit;
        for (GridTemplateComponent component : components) {
            if (count == 0) break;
            if (component.isSingle()) {
                if (at < explicitEnd) put(tracks, at++, component.getSingle());
                continue;
            }
            GridRepetition repeat = component.getRepeat();
            boolean fit = repeat.getType() == GridRepetition.RepetitionType.AUTO_FIT;
            int size = repeat.getTrackCount();
            long times = (long) size * (repeat.isAutoRepetition() ? repeats : repeat.getCount());
            for (int i = 0; i < times && at < explicitEnd; i++, at++) {
                put(tracks, at, repeat.getTracks().get(i % size));
                if (fit && !cells.occupied(axis, at)) {
                    tracks[at * 2 + 1].collapse();
                    tracks[at * 2 + 2].collapse();
                }
            }
            if (fit && at == counts.all()) {
                for (int i = at * 2; i >= 0 && (tracks[i].gutter || tracks[i].collapsed); i--) tracks[i].collapse();
            }
        }
        for (int i = 0; at < counts.all(); i++) put(tracks, at++, implicit(i % Math.max(implicit.size(), 1)));
        tracks[0].collapse();
        tracks[tracks.length - 1].collapse();
        return new TrackList(tracks);
    }

    private TrackSizingFunction implicit(int i) {
        return implicit.isEmpty() ? TrackSizingFunction.AUTO : implicit.get(i);
    }

    private void put(GridTrack[] tracks, int at, TrackSizingFunction function) {
        tracks[at * 2 + 1] = GridTrack.of(function);
        tracks[at * 2 + 2] = GridTrack.gutter(gap);
    }
}
