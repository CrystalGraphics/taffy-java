package dev.vfyjxf.taffy.tree.grid;

import dev.vfyjxf.taffy.geometry.AbsoluteAxis;
import dev.vfyjxf.taffy.style.AlignContent;
import dev.vfyjxf.taffy.style.AvailableSpace;
import dev.vfyjxf.taffy.tree.LayoutComputer;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import static dev.vfyjxf.taffy.tree.grid.GridTrack.Kind;
import static java.lang.Float.POSITIVE_INFINITY;

/**
 * The track sizing algorithm, CSS Grid 1 § 12, for one axis.
 *
 * <p>Ported from Taffy's {@code compute/grid/track_sizing.rs}, MIT.</p>
 */
final class TrackSizing {

    private interface Measure {
        float of(GridTrack track);
    }

    private static final Measure ONE = track -> 1f;
    private static final Measure FLEX_FACTOR = GridTrack::flexFactor;
    private static final Measure BASE_SIZE = track -> track.baseSize;
    private static final Measure GROWTH_LIMIT = track -> track.growthLimit;
    private static final Measure GROWTH_LIMIT_OR_BASE = track ->
        track.growthLimit == POSITIVE_INFINITY ? track.baseSize : track.growthLimit;
    private static final Measure FIT_CONTENT_LIMIT = track -> track.fitContentLimit;
    private static final Measure LIMITED_GROWTH = GridTrack::fitContentLimitedGrowthLimit;
    private static final Measure NO_LIMIT = track -> POSITIVE_INFINITY;
    private static final Predicate<GridTrack> ANY = track -> true;
    private static final Predicate<GridTrack> INTRINSIC_MAX = GridTrack::hasIntrinsicMax;
    private static final Predicate<GridTrack> MAX_OR_FIT_MAX = track ->
        track.max == Kind.MAX_CONTENT || track.max == Kind.FIT_CONTENT;
    private static final Predicate<GridTrack> CONTENT_MIN = track ->
        track.min == Kind.MIN_CONTENT || track.min == Kind.MAX_CONTENT;
    private static final Predicate<GridTrack> MAX_CONTENT_MIN = track -> track.min == Kind.MAX_CONTENT;
    private static final Predicate<GridTrack> AUTO_MIN = track -> track.min == Kind.AUTO && track.max != Kind.MIN_CONTENT;
    private static final Predicate<GridTrack> AUTO_OR_MAX_CONTENT_MIN = AUTO_MIN.or(MAX_CONTENT_MIN);

    private final LayoutComputer layout;
    private final AbsoluteAxis axis;
    private final TrackList list;
    private final GridTrack[] tracks;
    private final List<GridItem> items;
    private final AvailableSpace available;
    /** The container's inner size, or NaN. */
    private final float inner;

    private final Predicate<GridTrack> intrinsicMin;
    private final Predicate<GridTrack> indefiniteMax;
    private final Predicate<GridTrack> maxContentMax;

    private TrackSizing(LayoutComputer layout, AbsoluteAxis axis, TrackList list, List<GridItem> items,
                        AvailableSpace available) {
        this.layout = layout;
        this.axis = axis;
        this.list = list;
        this.tracks = list.tracks;
        this.items = items;
        this.available = available;
        this.inner = list.innerSize;
        this.intrinsicMin = track -> Float.isNaN(track.minValue(inner));
        this.indefiniteMax = track -> Float.isNaN(track.maxValue(inner));
        this.maxContentMax = track -> track.maxIsMaxContentAlike() || Float.isNaN(inner) && track.maxUsesPercentage();
    }

    /**
     * Sizes {@code list}'s tracks for {@code items}, some of which can be a subgrid's.
     *
     * @param min       the container's inner minimum along the axis, or NaN
     * @param alignment {@code justify-content} or {@code align-content} along the axis, {@code normal} as {@code stretch}
     * @param across    the other axis' tracks, whose gutters its own alignment can widen
     * @param edges     what the subgrids have at each track, which it holds even where they have no item; or null
     */
    static void run(LayoutComputer layout, AbsoluteAxis axis, TrackList list, List<GridItem> items, float min, float max,
                    AvailableSpace available, AlignContent alignment, TrackList across, AlignContent acrossAlignment,
                    float[] edges) {
        new TrackSizing(layout, axis, list, items, available).run(min, max, alignment, across, acrossAlignment, edges);
        list.sized = true;
        list.position(0f);
    }

    private void run(float min, float max, AlignContent alignment, TrackList across, AlignContent acrossAlignment, float[] edges) {
        boolean allFixed = true;
        for (GridTrack track : tracks) {
            float base = track.minValue(inner), limit = track.maxValue(inner);
            // a percentage gap has nothing to be of yet
            if (track.gutter && Float.isNaN(base)) base = limit = 0f;
            allFixed &= !Float.isNaN(base) && !(limit > base) && !Float.isNaN(limit);
            track.baseSize = Float.isNaN(base) ? 0f : base;
            track.growthLimit = Float.isNaN(limit) ? POSITIVE_INFINITY : Math.max(limit, track.baseSize);
            track.infinitelyGrowable = false;
            track.resolveFitContentLimit(inner);
        }
        if (edges != null) {
            for (int i = 0; i < tracks.length; i++) {
                if (!intrinsicMin.test(tracks[i])) continue;
                tracks[i].baseSize = Math.max(tracks[i].baseSize, edges[i]);
                tracks[i].growthLimit = Math.max(tracks[i].growthLimit, tracks[i].baseSize);
            }
        }
        if (allFixed) return;

        widenGutters(across, acrossAlignment);
        resolveIntrinsicSizes();
        maximise();
        AvailableSpace expansion = !Float.isNaN(inner) ? AvailableSpace.definite(inner)
            : available.isMinContent() && axis == AbsoluteAxis.HORIZONTAL ? available : AvailableSpace.maxContent();
        expandFlexible(min, max, expansion);
        if (alignment == AlignContent.STRETCH) stretchAuto(min);
    }

    /** What {@code space-between} and the like will add between the other axis' tracks, as far as it is known. */
    private static void widenGutters(TrackList across, AlignContent alignment) {
        int inside = switch (alignment) {
            case SPACE_BETWEEN, SPACE_EVENLY -> 1;
            case SPACE_AROUND -> 2;
            default -> 0;
        };
        int ends = alignment == AlignContent.SPACE_BETWEEN ? 0 : 1;
        float added = 0f;
        if (inside > 0 && across.tracks.length > 1 && !Float.isNaN(across.innerSize)) {
            float used = 0f;
            for (GridTrack track : across.tracks) used += across.estimate(track);
            float free = Float.isNaN(used) ? 0f : Math.max(0f, across.innerSize - used);
            int weight = (across.tracks.length - 3) / 2 * inside + 2 * ends;
            added = weight == 0 ? 0f : free / weight * inside;
        }
        for (int i = 2; i < across.tracks.length - 1; i += 2) across.tracks[i].alignmentAdjustment = added;
    }

    // 12.5 Intrinsic sizes

    private void resolveIntrinsicSizes() {
        List<GridItem> sorted = new ArrayList<>(items.size()), flexible = new ArrayList<>();
        for (GridItem item : items) (item.span(axis).crossesFlexible ? flexible : sorted).add(item);
        sorted.sort((a, b) -> Integer.compare(a.span(axis).size(), b.span(axis).size()));

        for (int from = 0; from < sorted.size(); ) {
            int span = sorted.get(from).span(axis).size(), to = from;
            while (to < sorted.size() && sorted.get(to).span(axis).size() == span) to++;
            List<GridItem> batch = sorted.subList(from, to);
            if (span == 1) sizeSingles(batch);
            else sizeSpanning(batch, false);
            from = to;
        }
        if (!flexible.isEmpty()) sizeSpanning(flexible, true);
        for (GridTrack track : tracks) {
            if (track.growthLimit == POSITIVE_INFINITY) track.growthLimit = track.baseSize;
        }
    }

    private boolean sizesToContent(GridItem item) {
        return !available.isDefinite() && !item.isScrollContainer(axis);
    }

    private void sizeSingles(List<GridItem> batch) {
        for (GridItem item : batch) {
            GridTrack track = tracks[item.span(axis).from + 1];
            float base = track.baseSize;
            if (track.min == Kind.MIN_CONTENT) {
                base = Math.max(base, item.minContentContribution(layout, axis));
            } else if (track.min == Kind.MAX_CONTENT) {
                base = Math.max(base, item.maxContentContribution(layout, axis));
            } else if (track.minBehavesAsAuto(inner)) {
                float space = item.minimumContribution(layout, axis);
                if (sizesToContent(item)) {
                    float limit = track.maxLimit(inner), content = item.minContentContribution(layout, axis);
                    space = Math.max(space, Float.isNaN(limit) ? content : Math.min(content, limit));
                }
                base = Math.max(base, space);
            }
            track.baseSize = base;

            float grow = 0f;
            if (track.max == Kind.FIT_CONTENT) {
                grow = Math.min(item.maxContentContribution(layout, axis), track.fitContentLimit);
                if (!item.isScrollContainer(axis)) grow = Math.max(grow, item.minContentContribution(layout, axis));
            } else if (maxContentMax.test(track)) {
                grow = item.maxContentContribution(layout, axis);
            } else if (track.hasIntrinsicMax()) {
                grow = item.minContentContribution(layout, axis);
            }
            track.growthLimitPlannedIncrease = Math.max(track.growthLimitPlannedIncrease, grow);
        }
        for (GridTrack track : tracks) {
            float grow = track.growthLimitPlannedIncrease;
            if (grow > 0f) {
                track.growthLimit = track.growthLimit == POSITIVE_INFINITY ? grow : Math.max(track.growthLimit, grow);
            }
            track.infinitelyGrowable = false;
            track.growthLimitPlannedIncrease = 0f;
            track.growthLimit = Math.max(track.growthLimit, track.baseSize);
        }
    }

    private boolean spans(GridItem item, Predicate<GridTrack> matching) {
        GridSpan span = item.span(axis);
        for (int i = span.from + 1; i < span.to; i++) {
            if (matching.test(tracks[i])) return true;
        }
        return false;
    }

    /** {@code space} less what a flex factor sum below one leaves unasked for. */
    private float scaledToFlex(GridItem item, float space) {
        GridSpan span = item.span(axis);
        float fixed = 0f, factors = 0f;
        for (int i = span.from + 1; i < span.to; i++) {
            if (tracks[i].isFlexible()) factors += tracks[i].flexFactor();
            else fixed += tracks[i].baseSize;
        }
        return fixed + Math.max(space - fixed, 0f) * Math.min(factors, 1f);
    }

    private void sizeSpanning(List<GridItem> batch, boolean flex) {
        for (GridItem item : batch) {
            if (!item.span(axis).crossesIntrinsic && !flex) continue;
            if (!spans(item, intrinsicMin)) continue;
            float space = item.minimumContribution(layout, axis);
            if (sizesToContent(item)) {
                float content = item.minContentContribution(layout, axis);
                float limited = Math.max(space, limited(content, item.trackLimit(axis)));
                space = flex ? Math.max(space, scaledToFlex(item, limited)) : limited;
            }
            growBases(item, space, flex, intrinsicMin,
                item.isScrollContainer(axis) ? LIMITED_GROWTH : GROWTH_LIMIT, INTRINSIC_MAX);
        }
        flushBases();

        for (GridItem item : batch) {
            if (!spans(item, CONTENT_MIN)) continue;
            growBases(item, item.minContentContribution(layout, axis), flex, CONTENT_MIN,
                item.isScrollContainer(axis) ? LIMITED_GROWTH : GROWTH_LIMIT, INTRINSIC_MAX);
        }
        flushBases();

        if (available.isMaxContent()) {
            for (GridItem item : batch) {
                if (!spans(item, AUTO_OR_MAX_CONTENT_MIN)) continue;
                float space = limited(item.maxContentContribution(layout, axis), item.trackLimit(axis));
                if (flex) space = scaledToFlex(item, space);
                if (spans(item, MAX_CONTENT_MIN)) growBases(item, space, flex, MAX_CONTENT_MIN, NO_LIMIT, MAX_OR_FIT_MAX);
                else growBases(item, space, flex, AUTO_MIN, LIMITED_GROWTH, MAX_OR_FIT_MAX);
            }
            flushBases();
        }

        for (GridItem item : batch) {
            if (!spans(item, MAX_CONTENT_MIN)) continue;
            growBases(item, item.maxContentContribution(layout, axis), flex, MAX_CONTENT_MIN, GROWTH_LIMIT, MAX_OR_FIT_MAX);
        }
        flushBases();
        for (GridTrack track : tracks) track.growthLimit = Math.max(track.growthLimit, track.baseSize);
        if (flex) return;

        for (GridItem item : batch) {
            if (spans(item, indefiniteMax)) growLimits(item, item.minContentContribution(layout, axis), indefiniteMax);
        }
        flushLimits(true);
        for (GridItem item : batch) {
            if (spans(item, maxContentMax)) growLimits(item, item.maxContentContribution(layout, axis), maxContentMax);
        }
        flushLimits(false);
    }

    private static float limited(float size, float limit) {
        return Float.isNaN(limit) ? size : Math.min(size, limit);
    }

    private void flushBases() {
        for (GridTrack track : tracks) {
            track.baseSize += track.baseSizePlannedIncrease;
            track.baseSizePlannedIncrease = 0f;
        }
    }

    private void flushLimits(boolean infinitelyGrowable) {
        for (GridTrack track : tracks) {
            float grow = track.growthLimitPlannedIncrease;
            if (grow > 0f) track.growthLimit = GROWTH_LIMIT_OR_BASE.of(track) + grow;
            track.infinitelyGrowable = grow > 0f && infinitelyGrowable;
            track.growthLimitPlannedIncrease = 0f;
        }
    }

    // 12.5.1 Distributing extra space across spanned tracks

    /** @param beyond the tracks that go on growing past their limits when the space isn't used up; all of them if none match */
    private void growBases(GridItem item, float space, boolean flex, Predicate<GridTrack> affected, Measure limit,
                           Predicate<GridTrack> beyond) {
        if (space <= 0f) return;
        int from = item.span(axis).from + 1, to = item.span(axis).to;
        Measure share = ONE;
        if (flex) {
            affected = affected.and(GridTrack::isFlexible);
            float factors = 0f;
            for (int i = from; i < to; i++) {
                if (affected.test(tracks[i])) factors += tracks[i].flexFactor();
            }
            if (factors > 0f) share = FLEX_FACTOR;
        }
        float used = 0f;
        boolean any = false, anyBeyond = false;
        for (int i = from; i < to; i++) {
            used += tracks[i].baseSize;
            if (!affected.test(tracks[i])) continue;
            any = true;
            anyBeyond |= beyond.test(tracks[i]);
        }
        if (!any) return;
        float left = distribute(Math.max(0f, space - used), from, to, affected, share, BASE_SIZE, limit);
        if (left > 0.000001f) {
            distribute(left, from, to, anyBeyond ? affected.and(beyond) : affected, share, BASE_SIZE, FIT_CONTENT_LIMIT);
        }
        for (int i = from; i < to; i++) {
            GridTrack track = tracks[i];
            track.baseSizePlannedIncrease = Math.max(track.baseSizePlannedIncrease, track.itemIncurredIncrease);
            track.itemIncurredIncrease = 0f;
        }
    }

    private void growLimits(GridItem item, float space, Predicate<GridTrack> affected) {
        if (space <= 0f) return;
        int from = item.span(axis).from + 1, to = item.span(axis).to;
        float used = 0f;
        for (int i = from; i < to; i++) used += GROWTH_LIMIT_OR_BASE.of(tracks[i]);
        float left = distribute(Math.max(0f, space - used), from, to,
            track -> affected.test(track) && (track.infinitelyGrowable || track.growthLimit == POSITIVE_INFINITY),
            ONE, GROWTH_LIMIT_OR_BASE, FIT_CONTENT_LIMIT);
        if (left > 0f) distribute(left, from, to, affected, ONE, GROWTH_LIMIT_OR_BASE, FIT_CONTENT_LIMIT);
        for (int i = from; i < to; i++) {
            GridTrack track = tracks[i];
            track.growthLimitPlannedIncrease = Math.max(track.growthLimitPlannedIncrease, track.itemIncurredIncrease);
            track.itemIncurredIncrease = 0f;
        }
    }

    /** Shares {@code space} out as increases until every track is at its limit; returns what is left. */
    private float distribute(float space, int from, int to, Predicate<GridTrack> affected, Measure share, Measure size,
                             Measure limit) {
        float threshold = 0.01f;
        for (int round = to - from; round >= 0 && space > threshold; round--) {
            float shares = 0f, least = POSITIVE_INFINITY;
            for (int i = from; i < to; i++) {
                GridTrack track = tracks[i];
                float room = limit.of(track) - size.of(track) - track.itemIncurredIncrease;
                if (!(room > 0f) || !affected.test(track)) continue;
                shares += share.of(track);
                least = Math.min(least, room / share.of(track));
            }
            if (shares == 0f) break;
            float each = Math.min(least, space / shares);
            for (int i = from; i < to; i++) {
                GridTrack track = tracks[i];
                if (!affected.test(track)) continue;
                float increase = each * share.of(track);
                if (increase > 0f && size.of(track) + track.itemIncurredIncrease + increase <= limit.of(track) + threshold) {
                    track.itemIncurredIncrease += increase;
                    space -= increase;
                }
            }
        }
        return space;
    }

    // 12.6 to 12.8

    private void maximise() {
        if (available.isMinContent()) return;
        if (available.isMaxContent()) {
            for (GridTrack track : tracks) track.baseSize = track.growthLimit;
            return;
        }
        float free = available.getValue() - list.total();
        if (free <= 0f) return;
        distribute(free, 0, tracks.length, ANY, ONE, BASE_SIZE, LIMITED_GROWTH);
        for (GridTrack track : tracks) {
            track.baseSize += track.itemIncurredIncrease;
            track.itemIncurredIncrease = 0f;
        }
    }

    private void expandFlexible(float min, float max, AvailableSpace space) {
        boolean any = false;
        for (GridTrack track : tracks) any |= track.isFlexible();
        if (!any || space.isMinContent()) return;
        float fr = 0f;
        if (space.isDefinite()) {
            if (space.getValue() - list.total() > 0f) fr = fraction(0, tracks.length, space.getValue());
        } else {
            for (GridTrack track : tracks) {
                if (track.isFlexible()) fr = Math.max(fr, track.baseSize / Math.max(track.flexFactor(), 1f));
            }
            for (GridItem item : items) {
                GridSpan span = item.span(axis);
                if (!span.crossesFlexible) continue;
                fr = Math.max(fr, fraction(span.from + 1, span.to, item.maxContentContribution(layout, axis)));
            }
            float total = 0f;
            for (GridTrack track : tracks) total += Math.max(track.baseSize, track.flexFactor() * fr);
            if (total < min) fr = fraction(0, tracks.length, min);
            else if (total > max) fr = fraction(0, tracks.length, max);
        }
        for (GridTrack track : tracks) {
            if (track.isFlexible()) track.baseSize = Math.max(track.baseSize, track.flexFactor() * fr);
        }
    }

    /** What {@code 1fr} is for these tracks to fill {@code space}. */
    private float fraction(int from, int to, float space) {
        if (space == 0f) return 0f;
        float fr = POSITIVE_INFINITY;
        for (int round = to - from; round >= 0; round--) {
            float used = 0f, factors = 0f;
            for (int i = from; i < to; i++) {
                GridTrack track = tracks[i];
                if (track.isFlexible() && track.flexFactor() * fr >= track.baseSize) factors += track.flexFactor();
                else used += track.baseSize;
            }
            float previous = fr;
            fr = (space - used) / Math.max(factors, 1f);
            boolean valid = true;
            for (int i = from; i < to && valid; i++) {
                GridTrack track = tracks[i];
                valid = !track.isFlexible() || track.flexFactor() * fr >= track.baseSize
                    || track.flexFactor() * previous < track.baseSize;
            }
            if (valid) break;
        }
        return fr;
    }

    private void stretchAuto(float min) {
        int autos = 0;
        for (GridTrack track : tracks) {
            if (track.max == Kind.AUTO) autos++;
        }
        float free = (Float.isNaN(inner) ? min : inner) - list.total();
        if (autos == 0 || !(free > 0f)) return;
        for (GridTrack track : tracks) {
            if (track.max == Kind.AUTO) track.baseSize += free / autos;
        }
    }
}
