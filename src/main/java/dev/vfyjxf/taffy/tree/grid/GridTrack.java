package dev.vfyjxf.taffy.tree.grid;

import dev.vfyjxf.taffy.style.LengthPercentage;
import dev.vfyjxf.taffy.style.TrackSizingFunction;

import static java.lang.Float.NaN;
import static java.lang.Float.POSITIVE_INFINITY;

/**
 * One track, or the gutter beside it: a gutter is a track of a fixed size, so sizing and spanning treat them alike.
 *
 * <p>Ported from Taffy's {@code compute/grid/types/grid_track.rs}, MIT.</p>
 */
final class GridTrack {

    enum Kind {FIXED, AUTO, MIN_CONTENT, MAX_CONTENT, FIT_CONTENT, FLEX}

    final boolean gutter;
    /** An empty {@code auto-fit} track, or the gutters at the grid's two ends. */
    boolean collapsed;

    Kind min;
    Kind max;
    private LengthPercentage minLength;
    private LengthPercentage maxLength;
    private float flex;

    /** Where it starts, from the first track's start and in the direction the axis runs. */
    float position;
    /** What {@code justify-content} or {@code align-content} puts between it and the track before. */
    float spacing;
    float baseSize;
    float growthLimit;
    boolean infinitelyGrowable;
    /** What {@code align-content} adds to a gutter, for sizing the other axis. */
    float alignmentAdjustment;

    float itemIncurredIncrease;
    float baseSizePlannedIncrease;
    float growthLimitPlannedIncrease;
    float fitContentLimit = POSITIVE_INFINITY;

    private GridTrack(boolean gutter) {
        this.gutter = gutter;
    }

    static GridTrack gutter(LengthPercentage size) {
        GridTrack track = new GridTrack(true);
        track.min = track.max = Kind.FIXED;
        track.minLength = track.maxLength = size;
        return track;
    }

    /** A track or gutter whose place the parent of a subgrid has already worked out. */
    static GridTrack placed(boolean gutter, float position, float size) {
        GridTrack track = new GridTrack(gutter);
        track.min = track.max = Kind.FIXED;
        track.minLength = track.maxLength = LengthPercentage.length(size);
        track.position = position;
        track.baseSize = size;
        return track;
    }

    static GridTrack of(TrackSizingFunction function) {
        GridTrack track = new GridTrack(false);
        TrackSizingFunction min = function, max = function;
        if (function.isMinmax()) {
            min = function.getMinFunc();
            max = function.getMaxFunc();
        }
        track.min = switch (min.getType()) {
            case FIXED -> Kind.FIXED;
            case MIN_CONTENT -> Kind.MIN_CONTENT;
            case MAX_CONTENT -> Kind.MAX_CONTENT;
            default -> Kind.AUTO;
        };
        if (track.min == Kind.FIXED) track.minLength = min.getLengthValue();
        track.max = switch (max.getType()) {
            case FIXED -> Kind.FIXED;
            case MIN_CONTENT -> Kind.MIN_CONTENT;
            case MAX_CONTENT -> Kind.MAX_CONTENT;
            case FIT_CONTENT -> Kind.FIT_CONTENT;
            case FLEX -> Kind.FLEX;
            default -> Kind.AUTO;
        };
        if (track.max == Kind.FIXED) track.maxLength = max.getLengthValue();
        else if (track.max == Kind.FIT_CONTENT) track.maxLength = max.getFitContentArgument();
        else if (track.max == Kind.FLEX) track.flex = max.getFlexValue();
        return track;
    }

    void collapse() {
        collapsed = true;
        min = max = Kind.FIXED;
        minLength = maxLength = LengthPercentage.ZERO;
        fitContentLimit = POSITIVE_INFINITY;
    }

    boolean isFlexible() {
        return max == Kind.FLEX;
    }

    float flexFactor() {
        return isFlexible() ? flex : 0f;
    }

    private static boolean relative(LengthPercentage length) {
        return length != null && !length.isLength();
    }

    private boolean minUsesPercentage() {
        return min == Kind.FIXED && relative(minLength);
    }

    /** Whether the maximum is a percentage, which behaves as {@code auto} while the container has no size. */
    boolean maxUsesPercentage() {
        return (max == Kind.FIXED || max == Kind.FIT_CONTENT) && relative(maxLength);
    }

    boolean usesPercentage() {
        return minUsesPercentage() || maxUsesPercentage();
    }

    boolean hasIntrinsicMax() {
        return max != Kind.FIXED && max != Kind.FLEX;
    }

    boolean isIntrinsic() {
        return min != Kind.FIXED || hasIntrinsicMax();
    }

    /** Whether the maximum grows to its items' max-content size: {@code auto}, {@code max-content} and {@code fit-content()}. */
    boolean maxIsMaxContentAlike() {
        return max == Kind.AUTO || max == Kind.MAX_CONTENT || max == Kind.FIT_CONTENT;
    }

    boolean minBehavesAsAuto(float basis) {
        return min == Kind.AUTO || Float.isNaN(basis) && minUsesPercentage();
    }

    /** The minimum in pixels, or NaN when it depends on the items. */
    float minValue(float basis) {
        return min == Kind.FIXED ? resolve(minLength, basis) : NaN;
    }

    /** The maximum in pixels, or NaN when it depends on the items. */
    float maxValue(float basis) {
        return max == Kind.FIXED ? resolve(maxLength, basis) : NaN;
    }

    /** {@link #maxValue}, and a {@code fit-content()}'s argument. */
    float maxLimit(float basis) {
        return max == Kind.FIXED || max == Kind.FIT_CONTENT ? resolve(maxLength, basis) : NaN;
    }

    void resolveFitContentLimit(float basis) {
        float limit = max == Kind.FIT_CONTENT ? resolve(maxLength, basis) : NaN;
        fitContentLimit = Float.isNaN(limit) ? POSITIVE_INFINITY : limit;
    }

    float fitContentLimitedGrowthLimit() {
        return Math.min(growthLimit, fitContentLimit);
    }

    static float resolve(LengthPercentage length, float basis) {
        return length.isLength() ? length.getValue() : Float.isNaN(basis) ? NaN : length.maybeResolve(basis);
    }
}
