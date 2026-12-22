package dev.vfyjxf.taffy.tree.grid;

/** A grid's tracks along one axis, with the gutters between and around them. */
final class TrackList {

    /** Gutter, track, gutter, track, ..., gutter. */
    final GridTrack[] tracks;

    /** The container's inner size along this axis, or NaN: what the tracks' percentages are of. */
    float innerSize = Float.NaN;

    /** Whether the tracks have been sized. Until then an item knows only the fixed ones it spans. */
    boolean sized;

    /** Where position zero is in the container's border box, and which way positions go from there. */
    private float zero;
    private int sign = 1;

    TrackList(GridTrack[] tracks) {
        this.tracks = tracks;
    }

    /** Lines the tracks up from zero, with {@code between} more in each gutter for {@code space-between} and the like. */
    void position(float between) {
        float at = 0f;
        boolean seen = false;
        for (GridTrack track : tracks) {
            boolean counts = !track.gutter && !track.collapsed;
            track.spacing = counts && seen ? between : 0f;
            seen |= counts;
            at += track.spacing;
            track.position = at;
            at += track.baseSize;
        }
    }

    /**
     * How far {@code span} reaches. Added up from its own tracks rather than taken from two positions, so that a row that
     * only moved keeps its size to the last bit, and its items their cached layouts.
     */
    float extent(GridSpan span) {
        float sum = 0f;
        for (int i = span.from + 1; i < span.to; i++) sum += tracks[i].baseSize + (i > span.from + 1 ? tracks[i].spacing : 0f);
        // a subgrid's wide gap can leave less than nothing of a track
        return Math.max(0f, sum);
    }

    void origin(float zero, boolean rightToLeft) {
        this.zero = zero;
        this.sign = rightToLeft ? -1 : 1;
    }

    /** {@code position} in the container's border box, from its left or top. */
    float physical(float position) {
        return zero + sign * position;
    }

    float total() {
        float sum = 0f;
        for (GridTrack track : tracks) sum += track.baseSize;
        return sum;
    }

    boolean usesPercentage() {
        for (GridTrack track : tracks) {
            if (track.usesPercentage()) return true;
        }
        return false;
    }

    /** {@code track}'s size as far as it is known, or NaN. */
    float estimate(GridTrack track) {
        return sized ? track.baseSize : track.maxValue(innerSize);
    }
}
