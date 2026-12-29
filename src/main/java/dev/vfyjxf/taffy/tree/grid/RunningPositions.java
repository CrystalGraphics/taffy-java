package dev.vfyjxf.taffy.tree.grid;

import java.util.ArrayList;
import java.util.List;

/**
 * CrystalGUI: how full each lane of a grid-lanes container is, and the openings left in them. Ported from Chromium's
 * {@code grid_lanes_running_positions.cc}.
 *
 * <pre>{@code
 * int lane = positions.choose(span, pinned);              // pinned is -1 for an item no line names
 * float at = positions.add(lane, span, height + gap);     // where it starts
 * }</pre>
 */
final class RunningPositions {

    private final float[] fill;
    /** The length of each lane's track: none for a collapsed one. */
    private final float[] size;
    private final float tolerance;
    private final boolean reverse;
    /** Openings above placed items, kept only when packing densely: {@code {start, end}}. */
    private final List<List<float[]>> openings;
    private int cursor;

    RunningPositions(float[] size, boolean[] collapsed, float tolerance, boolean reverse, boolean dense) {
        this.size = size;
        this.tolerance = tolerance;
        this.reverse = reverse;
        fill = new float[size.length];
        for (int i = 0; i < size.length; i++) {
            if (collapsed[i]) size[i] = -1f;
        }
        cursor = reverse ? size.length : 0;
        openings = dense ? new ArrayList<>(size.length) : null;
        for (int i = 0; dense && i < size.length; i++) openings.add(new ArrayList<>(2));
    }

    /**
     * The first lane of the run of {@code span} an item goes to: the first from the cursor among those no more than the
     * tolerance longer than the shortest.
     */
    int choose(int span) {
        int runs = fill.length - span + 1;
        float shortest = Float.MAX_VALUE;
        for (int lane = 0; lane < runs; lane++) {
            if (usable(lane, span)) shortest = Math.min(shortest, max(lane, span));
        }
        for (int step = 0; step < runs; step++) {
            int lane = reverse ? Math.floorMod(Math.min(cursor - span, runs - 1) - step, runs)
                    : Math.floorMod((cursor >= runs ? 0 : cursor) + step, runs);
            if (usable(lane, span) && max(lane, span) <= shortest + tolerance) return lane;
        }
        return 0;
    }

    /** Whether no lane of the run is collapsed. */
    private boolean usable(int lane, int span) {
        for (int i = lane; i < lane + span; i++) {
            if (size[i] < 0f) return false;
        }
        return true;
    }

    private float max(int lane, int span) {
        float most = 0f;
        for (int i = lane; i < lane + span; i++) most = Math.max(most, fill[i]);
        return most;
    }

    /**
     * Moves an item that {@code length} long into an earlier opening, if it packs densely and one fits: among runs as
     * wide as its own.
     *
     * @return {@code {lane, position}}, or null to place it as usual
     */
    float[] opening(int lane, int span, float length, boolean pinned) {
        if (openings == null) return null;
        float width = width(lane, span), best = max(lane, span);
        float[] found = null;
        for (int at = 0; at + span <= fill.length; at++) {
            if (pinned && at != lane || !usable(at, span) || Math.abs(width(at, span) - width) > 0.01f) continue;
            float start = fits(at, span, 0, 0f, Float.MAX_VALUE, length);
            if (start < best - tolerance) {
                best = start;
                found = new float[] {at, start};
            }
        }
        if (found != null) take((int) found[0], span, found[1], length);
        return found;
    }

    /** The first place openings of all the run's lanes overlap by {@code length}, or infinity. */
    private float fits(int lane, int span, int index, float from, float to, float length) {
        if (index == span) return from;
        for (float[] opening : openings.get(lane + index)) {
            float start = Math.max(from, opening[0]), end = Math.min(to, opening[1]);
            if (end - start < length - 0.01f) continue;
            float found = fits(lane, span, index + 1, start, end, length);
            if (found != Float.POSITIVE_INFINITY) return found;
        }
        return Float.POSITIVE_INFINITY;
    }

    private void take(int lane, int span, float start, float length) {
        for (int i = lane; i < lane + span; i++) {
            List<float[]> list = openings.get(i);
            for (int o = 0; o < list.size(); o++) {
                float[] opening = list.get(o);
                if (opening[0] > start + 0.01f || opening[1] < start + length - 0.01f) continue;
                list.remove(o);
                if (opening[1] - (start + length) > 0.01f) list.add(o, new float[] {start + length, opening[1]});
                if (start - opening[0] > 0.01f) list.add(o, new float[] {opening[0], start});
                break;
            }
        }
    }

    private float width(int lane, int span) {
        float width = 0f;
        for (int i = lane; i < lane + span; i++) width += size[i];
        return width;
    }

    /** Puts an item that {@code length} long at the end of the run, and returns where it starts. */
    float add(int lane, int span, float length, boolean pinned) {
        float at = max(lane, span);
        for (int i = lane; i < lane + span; i++) {
            if (openings != null && at - fill[i] > 0.01f) openings.get(i).add(new float[] {fill[i], at});
            fill[i] = at + length;
        }
        if (!pinned) cursor = reverse ? lane : lane + span;
        return at;
    }

    /** How long the longest lane is. */
    float longest() {
        return max(0, fill.length);
    }
}
