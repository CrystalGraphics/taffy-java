package dev.vfyjxf.taffy.tree.grid;

/**
 * An axis' tracks: the implicit ones before the explicit grid, the explicit ones, and the implicit ones after.
 *
 * <p>Lines inside this package count from zero at the explicit grid's first line, so the implicit ones before it are
 * negative.</p>
 *
 * <p>Ported from Taffy's {@code compute/grid/types/grid_track_counts.rs}, MIT.</p>
 */
final class TrackCounts {

    /** The most tracks an axis can have. Lines further out are treated as this one, as browsers do. */
    static final int MAX_TRACKS = 10_000;

    int before;
    int explicit;
    int after;

    TrackCounts(int before, int explicit, int after) {
        this.before = before;
        this.explicit = explicit;
        this.after = after;
    }

    int all() {
        return before + explicit + after;
    }

    int firstLine() {
        return -before;
    }

    int lastLine() {
        return explicit + after;
    }

    /** Where {@code line} is in {@link TrackList#tracks}, which alternates gutters and tracks; -1 outside the grid. */
    int indexOf(int line) {
        return line < firstLine() || line > lastLine() ? -1 : 2 * (line + before);
    }

    static int clamp(int line) {
        return Math.max(-MAX_TRACKS, Math.min(MAX_TRACKS, line));
    }
}
