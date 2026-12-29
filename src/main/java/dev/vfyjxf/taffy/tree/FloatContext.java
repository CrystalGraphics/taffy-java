package dev.vfyjxf.taffy.tree;

import dev.vfyjxf.taffy.geometry.FloatPoint;
import dev.vfyjxf.taffy.style.AvailableSpace;
import dev.vfyjxf.taffy.style.TaffyClear;
import dev.vfyjxf.taffy.style.TaffyFloat;

import java.util.ArrayList;
import java.util.List;

/**
 * Where the floats of one block formatting context go, ported from Taffy's {@code compute/float.rs} (MIT). Its rules are
 * CSS 2.2 section 9.5.1. Every position is relative to the context root's border box.
 *
 * <pre>{@code
 * FloatContext floats = new FloatContext();
 * floats.setWidth(200f);
 * FloatPoint at = floats.place(50f, 40f, 0f, 0f, 0f, TaffyFloat.LEFT, TaffyClear.NONE);   // margin box size in, its corner out
 * FloatContext.Slot beside = floats.findSlot(0f, 10f, 0f, 0f, 0f, 0f, false, TaffyClear.NONE, -1);
 * }</pre>
 */
final class FloatContext {

    /** Absorbs rounding, so widths that add to exactly the container's still fit. */
    static final float FIT_TOLERANCE = 0.001f;

    private static final float NO_FLOAT = Float.NEGATIVE_INFINITY;

    /** A band of the context between two heights, and how far floats reach in from each side of it. */
    private static final class Segment {
        float top, bottom, left, right;

        Segment(float top, float bottom, float left, float right) {
            this.top = top;
            this.bottom = bottom;
            this.left = left;
            this.right = right;
        }
    }

    /**
     * Room beside the floats for a box that must not overlap them.
     *
     * @param segment      the band it starts in, to pass back as {@code after} for the next one down; -1 below all floats
     * @param borderWidth  what the box's border box has to fit in
     * @param stretchWidth what an auto width resolves to
     * @param height       how far down from {@code y} those widths hold
     */
    record Slot(int segment, float x, float y, float borderWidth, float stretchWidth, float height) {}

    private float width;
    private boolean hasFloats;

    boolean hasFloats() {
        return hasFloats;
    }
    private final List<Segment> segments = new ArrayList<>();
    // The first and past-the-last band of the latest float, left then right
    private final int[] lastStart = new int[2], lastEnd = new int[2];
    private final float[] clearBottom = {NO_FLOAT, NO_FLOAT};
    private float ceiling = NO_FLOAT;

    void setWidth(float width) {
        this.width = width;
    }

    float width() {
        return width;
    }

    /**
     * The bands below {@code y} that floats take room from, for a box that reaches {@code left} and {@code right} in
     * from the context's edges: {top, bottom, left, right} each, from {@code y} and the box's own edges.
     */
    float[] bands(float y, float left, float right) {
        float[] out = new float[segments.size() * 4];
        int n = 0;
        for (Segment segment : segments) {
            float fromLeft = Math.max(0f, segment.left - left), fromRight = Math.max(0f, segment.right - right);
            if (segment.bottom <= y || fromLeft == 0f && fromRight == 0f) continue;
            out[n++] = Math.max(0f, segment.top - y);
            out[n++] = segment.bottom - y;
            out[n++] = fromLeft;
            out[n++] = fromRight;
        }
        return n == out.length ? out : java.util.Arrays.copyOf(out, n);
    }

    /** Whether a float reaches below {@code y}. */
    boolean hasActiveFloats(float y) {
        return hasFloats && !segments.isEmpty() && segments.get(segments.size() - 1).bottom > y;
    }

    /** The bottom of the floats {@code clear} names, or negative infinity. */
    float clearedThreshold(TaffyClear clear) {
        return switch (clear) {
            case LEFT -> clearBottom[0];
            case RIGHT -> clearBottom[1];
            case BOTH -> Math.max(clearBottom[0], clearBottom[1]);
            default -> NO_FLOAT;
        };
    }

    /**
     * Places a float's margin box as high as it can go, then as far to its side.
     *
     * @param minY             its containing block doesn't let it go higher
     * @param insetLeft        the containing block's content edge, in from the context's left
     * @param insetRight       the same from the right
     * @return the margin box's top left corner
     */
    FloatPoint place(float boxWidth, float boxHeight, float minY, float insetLeft, float insetRight, TaffyFloat side,
                     TaffyClear clear) {
        hasFloats = true;
        int s = side == TaffyFloat.LEFT ? 0 : 1;
        float containing = s == 0 ? insetLeft : insetRight;
        minY = Math.max(minY, Math.max(ceiling, clearedThreshold(clear)));

        // Never above an earlier float, and below those it clears
        int floor = Math.max(lastStart[0], lastStart[1]);
        floor = switch (clear) {
            case LEFT -> Math.max(floor, lastEnd[0]);
            case RIGHT -> Math.max(floor, lastEnd[1]);
            case BOTH -> Math.max(lastEnd[0], lastEnd[1]);
            default -> floor;
        };

        int start = firstBelow(floor, minY);
        float y = minY;
        int end = start;
        int foundStart = -1, foundEnd = -1;
        float inset = containing;
        search:
        while (start < segments.size()) {
            Segment first = segments.get(start);
            if (!fits(boxWidth, s, first.left, first.right, insetLeft, insetRight)) {
                start++;
                end = Math.max(end, start);
                continue;
            }
            y = Math.max(y, first.top);
            double room = first.bottom - y;
            float left = first.left, right = first.right;
            while (true) {
                if (end >= segments.size()) {
                    foundStart = start;
                    inset = s == 0 ? Math.max(left, insetLeft) : Math.max(right, insetRight);
                    break search;
                }
                Segment at = segments.get(end);
                left = Math.max(left, at.left);
                right = Math.max(right, at.right);
                if (!fits(boxWidth, s, left, right, insetLeft, insetRight)) {
                    start++;
                    end = Math.max(end, start);
                    continue search;
                }
                if (end != start) room += at.bottom - at.top;
                if (room < boxHeight) {
                    end++;
                    continue;
                }
                foundStart = start;
                foundEnd = end;
                inset = s == 0 ? Math.max(left, insetLeft) : Math.max(right, insetRight);
                break search;
            }
        }

        if (foundStart < 0) {
            // Below every band: a new one, with an empty one above it up to here
            float above = segments.isEmpty() ? Float.NEGATIVE_INFINITY : segments.get(segments.size() - 1).bottom;
            if (y > above) segments.add(new Segment(above, y, NO_FLOAT, NO_FLOAT));
            y = Math.max(above, y);
            Segment made = new Segment(y, y + boxHeight, NO_FLOAT, NO_FLOAT);
            // A box with no width narrows nothing, but still counts for clear and for later floats
            if (boxWidth > 0f) widen(made, s, containing + boxWidth);
            segments.add(made);
            placed(s, segments.size() - 1, segments.size());
            return corner(s, containing, boxWidth, boxHeight, y);
        }

        start = foundStart;
        end = foundEnd;
        if (y != segments.get(start).top) {
            split(start, y);
            start++;
            if (end >= 0) end++;
        }
        // A float with no height gets a band of none, so what crosses its position still avoids it
        if (boxHeight == 0f) {
            Segment at = segments.get(start);
            segments.add(start, new Segment(y, y, at.left, at.right));
            end = start;
        }

        float bottom = y + boxHeight;
        int last;
        if (end < 0) {
            float below = segments.get(segments.size() - 1).bottom;
            if (bottom > below) segments.add(new Segment(below, bottom, NO_FLOAT, NO_FLOAT));
            last = segments.size() - 1;
        } else {
            // Rounding can put the bottom at or before the end band's top
            while (end > start && bottom <= segments.get(end).top) end--;
            if (segments.get(end).top < bottom && bottom < segments.get(end).bottom) split(end, bottom);
            last = end;
        }
        if (boxWidth > 0f) {
            for (int i = start; i <= last; i++) widen(segments.get(i), s, inset + boxWidth);
        }
        placed(s, start, last + 1);
        return corner(s, inset, boxWidth, boxHeight, y);
    }

    private FloatPoint corner(int side, float inset, float boxWidth, float boxHeight, float y) {
        clearBottom[side] = Math.max(clearBottom[side], y + boxHeight);
        ceiling = Math.max(ceiling, y);
        return new FloatPoint(side == 0 ? inset : width - inset - boxWidth, y);
    }

    private static void widen(Segment segment, int side, float to) {
        if (side == 0) segment.left = to;
        else segment.right = to;
    }

    private void placed(int side, int start, int end) {
        lastStart[side] = Math.max(lastStart[side], start);
        lastEnd[side] = Math.max(lastEnd[side], end);
    }

    private void split(int index, float at) {
        Segment old = segments.get(index);
        segments.add(index + 1, new Segment(at, old.bottom, old.left, old.right));
        old.bottom = at;
    }

    /** The first band from {@code from} on that reaches below {@code y}, or the number of bands. */
    private int firstBelow(int from, float y) {
        for (int i = from; i < segments.size(); i++) {
            if (segments.get(i).bottom > y) return i;
        }
        return segments.size();
    }

    /**
     * CSS 2.2 rules 3 and 7: beside floats a float overlaps none on the far side, and sticks out of its containing block
     * only when nothing of its own side holds it in.
     */
    private boolean fits(float boxWidth, int side, float left, float right, float insetLeft, float insetRight) {
        float lead = side == 0 ? left : right, trail = side == 0 ? right : left;
        float containingLead = side == 0 ? insetLeft : insetRight, containingTrail = side == 0 ? insetRight : insetLeft;
        float x = Math.max(lead, containingLead);
        return (trail == NO_FLOAT || x + boxWidth <= width - trail + FIT_TOLERANCE)
                && (lead == NO_FLOAT || x + boxWidth <= width - containingTrail + FIT_TOLERANCE);
    }

    /**
     * The next room for a box that establishes its own formatting context, at or below {@code minY}. Its margins are
     * measured from the containing block's edges and may lie under a float.
     *
     * @param minHeight a lower bound on the box's height: it must fit beside every float that far down
     * @param after     the {@link Slot#segment} already tried, or -1
     */
    Slot findSlot(float minY, float minHeight, float insetLeft, float insetRight, float marginLeft, float marginRight,
                  boolean rtl, TaffyClear clear, int after) {
        float left = insetLeft + marginLeft, right = insetRight + marginRight;
        float open = width - left - right;
        if (!hasActiveFloats(minY)) return new Slot(-1, left, minY, open, open, Float.POSITIVE_INFINITY);
        minY = Math.max(minY, clearedThreshold(clear));
        int from = Math.max(after + 1, switch (clear) {
            case LEFT -> lastEnd[0];
            case RIGHT -> lastEnd[1];
            case BOTH -> Math.max(lastEnd[0], lastEnd[1]);
            default -> 0;
        });
        int start = firstBelow(from, minY);
        if (start >= segments.size()) {
            float y = segments.isEmpty() ? minY : Math.max(segments.get(segments.size() - 1).bottom, minY);
            return new Slot(-1, left, y, open, open, Float.POSITIVE_INFINITY);
        }
        Segment segment = segments.get(start);
        float y = Math.max(segment.top, minY);
        float floatLeft = segment.left, floatRight = segment.right;
        int next = start + 1;
        for (; next < segments.size() && segments.get(next).top < y + minHeight; next++) {
            floatLeft = Math.max(floatLeft, segments.get(next).left);
            floatRight = Math.max(floatRight, segments.get(next).right);
        }
        float holds = Float.POSITIVE_INFINITY;
        for (; next < segments.size(); next++) {
            if (segments.get(next).left > floatLeft || segments.get(next).right > floatRight) {
                holds = segments.get(next).top - y;
                break;
            }
        }

        // Lead is the side the text starts at; trail the other
        float floatLead = rtl ? floatRight : floatLeft, floatTrail = rtl ? floatLeft : floatRight;
        float containingLead = rtl ? insetRight : insetLeft, containingTrail = rtl ? insetLeft : insetRight;
        float marginLead = rtl ? right : left, marginTrail = rtl ? left : right;
        boolean hasLead = floatLead != NO_FLOAT, hasTrail = floatTrail != NO_FLOAT;
        float fitLead = hasLead ? Math.max(floatLead, marginLead) : hasTrail ? Math.max(marginLead, containingLead) : marginLead;
        // A positive trailing margin may overflow the containing block, and a negative one widens the box's room
        float fitTrail = hasTrail ? Math.max(floatTrail, containingTrail) : hasLead ? containingTrail
                : Math.min(marginTrail, containingTrail);
        float stretchTrail = hasTrail ? Math.max(floatTrail, marginTrail) : hasLead ? Math.max(marginTrail, containingTrail)
                : marginTrail;
        float borderWidth = width - fitLead - fitTrail, stretchWidth = width - fitLead - stretchTrail;
        return new Slot(start, rtl ? fitTrail : fitLead, y, borderWidth, stretchWidth, holds);
    }

    /** What floats add to the width of a container that is as wide as its content. */
    static final class IntrinsicWidth {
        private final AvailableSpace available;
        private float left, right, total, widest;

        IntrinsicWidth(AvailableSpace available) {
            this.available = available;
        }

        void add(float width, TaffyFloat side, TaffyClear clear) {
            if (available.isMinContent()) {
                total = Math.max(total, width);
            } else {
                // A float that clears a side goes below it, so their widths don't add up
                if (clear == TaffyClear.LEFT || clear == TaffyClear.BOTH) left = 0f;
                if (clear == TaffyClear.RIGHT || clear == TaffyClear.BOTH) right = 0f;
                if (side == TaffyFloat.LEFT) left += width;
                else right += width;
                total = Math.max(total, left + right);
            }
            widest = Math.max(widest, width);
        }

        /**
         * What a box that isn't a float adds, {@code width} with its margins: a formatting context of its own sits
         * beside the floats before it, as in Chromium's {@code ComputeMinMaxSizes}. Ends their line.
         */
        float inFlow(float width, boolean ownContext, float marginLeft, float marginRight, TaffyClear clear) {
            if (clear == TaffyClear.LEFT || clear == TaffyClear.BOTH) left = 0f;
            if (clear == TaffyClear.RIGHT || clear == TaffyClear.BOTH) right = 0f;
            float beside = width;
            if (ownContext && !available.isMinContent()) {
                beside += (marginLeft > 0f ? Math.max(0f, left - marginLeft) : left)
                    + (marginRight > 0f ? Math.max(0f, right - marginRight) : right);
                if (available.isDefinite()) beside = Math.max(Math.min(beside, available.getValue()), width);
            }
            left = right = 0f;
            return beside;
        }

        float result() {
            return available.isDefinite() ? Math.max(Math.min(total, available.getValue()), widest) : total;
        }
    }
}
