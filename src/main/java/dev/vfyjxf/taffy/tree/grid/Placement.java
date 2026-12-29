package dev.vfyjxf.taffy.tree.grid;

/** Where an item asks to go along one axis, with every name resolved: each end is a line, a span or {@code auto}. */
final class Placement {

    private static final int AUTO = 0, LINE = 1, SPAN = 2;

    private int startKind = AUTO;
    private int endKind = AUTO;
    int start;
    int end;
    /** CrystalGUI: a place between two lines. */
    static Placement lines(int start, int end) {
        Placement placement = new Placement();
        placement.startLine(start);
        placement.endLine(end);
        return placement;
    }

    void startLine(int line) {
        startKind = LINE;
        start = line;
    }

    void endLine(int line) {
        endKind = LINE;
        end = line;
    }

    void startSpan(int span) {
        startKind = SPAN;
        start = clampSpan(span);
    }

    void endSpan(int span) {
        endKind = SPAN;
        end = clampSpan(span);
    }

    private static int clampSpan(int span) {
        return Math.max(1, Math.min(TrackCounts.MAX_TRACKS, span));
    }

    boolean startsAtLine() {
        return startKind == LINE;
    }

    boolean endsAtLine() {
        return endKind == LINE;
    }

    /** Whether it names a line, so nothing has to look for a place. */
    boolean isDefinite() {
        return startsAtLine() || endsAtLine();
    }

    /** Whether it says how many tracks to cover. */
    boolean hasSpan() {
        return startKind == SPAN || endKind == SPAN || startsAtLine() && endsAtLine();
    }

    int span() {
        return startKind == SPAN ? start : endKind == SPAN ? end : 1;
    }

    /** The line an absolutely positioned child's area starts at, or {@link CellOccupancy#FREE} for the padding's edge. */
    int absoluteStart() {
        return startsAtLine() || endsAtLine() && startKind == SPAN ? firstLine() : CellOccupancy.FREE;
    }

    /** Where its area ends. @see #absoluteStart */
    int absoluteEnd() {
        return endsAtLine() || startsAtLine() && endKind == SPAN ? lastLine() : CellOccupancy.FREE;
    }

    /** Keeps it on a subgrid's {@code tracks}, which has no implicit ones: outside them it goes on the nearest. */
    void clampTo(int tracks) {
        if (isDefinite()) {
            int first = Math.max(0, Math.min(tracks - 1, firstLine())), last = Math.max(1, Math.min(tracks, lastLine()));
            startLine(first);
            endLine(Math.max(first + 1, last));
        } else {
            startSpan(Math.min(span(), tracks));
        }
    }

    int firstLine() {
        if (startsAtLine()) return endsAtLine() ? Math.min(start, end) : start;
        return end - span();
    }

    int lastLine() {
        if (startsAtLine() && endsAtLine()) return start == end ? start + 1 : Math.max(start, end);
        return startsAtLine() ? start + span() : end;
    }
}
