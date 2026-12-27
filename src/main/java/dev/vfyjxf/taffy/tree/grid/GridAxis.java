package dev.vfyjxf.taffy.tree.grid;

import dev.vfyjxf.taffy.geometry.AbsoluteAxis;

/**
 * One axis of a grid: its own tracks, or for a subgrid the ones it shares.
 *
 * <p>A subgrid's tracks are shared in one of two ways. While its parent sizes them, the subgrid's items point at the
 * parent's list ({@link #owner} is set). In the subgrid's own layout they have sizes already, copied into a list of its
 * own ({@link #placed}).</p>
 */
final class GridAxis {

    final AbsoluteAxis axis;
    final TemplateTracks template;
    TrackCounts counts;
    TrackList list;

    /** What a subgrid takes from its parent; null along an axis with its own tracks. */
    SubgridAxis inherited;
    /** The tracks' places came with {@link #inherited}. */
    boolean placed;

    /** The parent grid's axis and the subgrid's place on it, while the parent sizes the tracks. */
    GridAxis owner;
    GridItem self;
    /** Whether the subgrid runs the other way from its parent. */
    boolean opposite;

    /** The subgrid's own margin, border, padding and scrollbar at its first and last line. */
    float edgeStart;
    float edgeEnd;

    private int zeroIndex;
    private int step = 2;

    /** Whether {@code column-gap} or {@code row-gap} is {@code normal}. */
    boolean gapNormal;

    GridAxis(AbsoluteAxis axis, TemplateTracks template) {
        this.axis = axis;
        this.template = template;
    }

    boolean ownsTracks() {
        return owner == null && !placed;
    }

    void share() {
        list = owner.list;
        GridSpan span = self.span(axis);
        int start = owner.index(span.start), end = owner.index(span.end);
        zeroIndex = opposite ? end : start;
        step = opposite ? -owner.step : owner.step;
    }

    void own(TrackList list) {
        this.list = list;
        zeroIndex = 2 * counts.before;
    }

    /** Where {@code line} is in {@link TrackList#tracks}. */
    int index(int line) {
        return zeroIndex + step * line;
    }

    void cover(GridItem item) {
        GridSpan span = item.span(axis);
        span.list = list;
        int a = index(span.start), b = index(span.end);
        span.from = Math.min(a, b);
        span.to = Math.max(a, b);
    }

    /** The space between its tracks: a subgrid's {@code normal} gap is its parent's. */
    float gap() {
        return gap(true);
    }

    /** @param sized whether to use the tracks' sizes for a percentage, which come out as nothing while they are being found */
    private float gap(boolean sized) {
        if (inherited != null && gapNormal) return owner != null ? owner.gap(sized) : inherited.gap;
        float gap = GridTrack.resolve(template.gap, sized || inherited == null ? inner() : Float.NaN);
        return Float.isNaN(gap) ? 0f : gap;
    }

    /** What a percentage gap is of: a subgrid's own inner size, which its parent has to size the tracks to know. */
    private float inner() {
        if (inherited == null) return list.innerSize;
        if (owner == null) return inherited.ends == null ? Float.NaN : inherited.ends[inherited.span - 1] - edgeStart - edgeEnd;
        if (!list.sized) return Float.NaN;
        GridSpan span = self.span(axis);
        GridTrack last = list.tracks[span.to - 1];
        return last.position + last.baseSize - list.tracks[span.from + 1].position - firstEdge() - lastEdge();
    }

    /** How much wider its gutters are than the tracks' owner's. */
    private float gapDifference(boolean sized) {
        if (owner == null) return 0f;
        GridAxis root = owner;
        while (root.owner != null) root = root.owner;
        return gap(sized) - root.gap();
    }

    private float firstEdge() {
        GridSpan own = self.span(axis);
        return edgeStart + (opposite ? own.extraEnd : own.extraStart);
    }

    private float lastEdge() {
        GridSpan own = self.span(axis);
        return edgeEnd + (opposite ? own.extraStart : own.extraEnd);
    }

    /** Asks the shared tracks at this subgrid's two ends for room for its own edges, which hold without any item there. */
    void addEdges(float[] tracks) {
        int first = index(0) + step / 2, last = index(counts.explicit) - step / 2;
        if (first == last) {
            tracks[first] = Math.max(tracks[first], firstEdge() + lastEdge());
            return;
        }
        tracks[first] = Math.max(tracks[first], firstEdge());
        tracks[last] = Math.max(tracks[last], lastEdge());
    }

    /** Gives an item of this subgrid what counts as its margin on the shared tracks. */
    void addEdges(GridItem item) {
        GridSpan span = item.span(axis);
        float half = gapDifference(false) / 2f;
        span.flipped = step < 0;
        span.extraStart = span.start == 0 ? firstEdge() : half;
        span.extraEnd = span.end == counts.explicit ? lastEdge() : half;
    }

    /** What {@code item}, a subgrid along this axis, takes from it. */
    SubgridAxis hand(GridNames names, GridItem item, boolean opposite) {
        GridSpan span = item.span(axis);
        SubgridAxis handed = names.inherited(axis, span.start, span.size(), gap(), opposite);
        if (!list.sized) return handed;
        int size = span.size();
        float[] starts = new float[size], ends = new float[size];
        boolean backwards = step < 0 != opposite;
        float first = opposite ? span.extraEnd : span.extraStart, last = opposite ? span.extraStart : span.extraEnd;
        float begin = list.tracks[span.from + 1].position;
        GridTrack lastTrack = list.tracks[span.to - 1];
        float length = lastTrack.position + lastTrack.baseSize - begin;
        float half = gapDifference(true) / 2f;
        for (int i = 0; i < size; i++) {
            GridTrack track = list.tracks[backwards ? span.to - 1 - 2 * i : span.from + 1 + 2 * i];
            float start = track.position - begin, end = start + track.baseSize;
            if (backwards) {
                float mirrored = length - end;
                end = length - start;
                start = mirrored;
            }
            starts[i] = i == 0 ? 0f : start + half - first;
            ends[i] = i == size - 1 ? Math.max(0f, length - first - last) : end - half - first;
        }
        return handed.sized(starts, ends);
    }

    /** The list for tracks whose places {@link #inherited} has: from the subgrid's area, inside its own edges. */
    void place() {
        int size = inherited.span;
        GridTrack[] tracks = new GridTrack[2 * size + 1];
        float at = edgeStart, gap = gapNormal ? Float.NaN : gap();
        tracks[0] = GridTrack.placed(true, at, 0f);
        for (int i = 0; i < size; i++) {
            float end = inherited.ends[i] - edgeEnd, next = end;
            if (i < size - 1) {
                end = inherited.ends[i];
                next = inherited.starts[i + 1];
                if (!Float.isNaN(gap)) {
                    float middle = (end + next) / 2f;
                    end = middle - gap / 2f;
                    next = middle + gap / 2f;
                }
            }
            tracks[2 * i + 1] = GridTrack.placed(false, at, end - at);
            tracks[2 * i + 2] = GridTrack.placed(true, end, next - end);
            at = next;
        }
        TrackList placedList = new TrackList(tracks);
        placedList.innerSize = list == null ? Float.NaN : list.innerSize;
        placedList.sized = true;
        own(placedList);
    }
}
