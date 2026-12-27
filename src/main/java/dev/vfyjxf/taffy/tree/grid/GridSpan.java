package dev.vfyjxf.taffy.tree.grid;

/**
 * What an item covers along one axis: its lines, and the tracks between them.
 *
 * <p>An item of a subgrid covers tracks of the grid that owns them, and what the subgrid has at that edge counts as
 * more of the item's margin.</p>
 */
final class GridSpan {

    /** Lines, from zero at the explicit grid's first. */
    int start;
    int end;

    TrackList list;
    /** Its two lines in {@link TrackList#tracks}. The tracks it covers are the ones strictly between. */
    int from;
    int to;

    boolean crossesFlexible;
    boolean crossesIntrinsic;

    /** Whether the item is a subgrid along this axis. */
    boolean subgrid;

    /** The subgrid's own margin, border and padding at the item's edge, or half its gap's difference from its parent's. */
    float extraStart;
    float extraEnd;
    /** Whether {@link #extraStart} is at the end of the shared tracks, as in a subgrid running the other way. */
    boolean flipped;

    int size() {
        return Math.max(end - start, 0);
    }

    void place(int start, int end) {
        this.start = start;
        this.end = end;
    }

    void readTracks() {
        crossesFlexible = false;
        crossesIntrinsic = false;
        for (int i = from + 1; i < to; i++) {
            crossesFlexible |= list.tracks[i].isFlexible();
            crossesIntrinsic |= list.tracks[i].isIntrinsic();
        }
    }

    /** The area's size with the tracks as they are. */
    float sizedLength() {
        float sum = 0f;
        for (int i = from + 1; i < to; i++) sum += list.tracks[i].baseSize;
        return sum;
    }
}
