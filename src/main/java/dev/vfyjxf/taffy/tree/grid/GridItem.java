package dev.vfyjxf.taffy.tree.grid;

import dev.vfyjxf.taffy.geometry.AbsoluteAxis;
import dev.vfyjxf.taffy.geometry.FloatRect;
import dev.vfyjxf.taffy.geometry.FloatSize;
import dev.vfyjxf.taffy.geometry.TaffyLine;
import dev.vfyjxf.taffy.geometry.TaffyRect;
import dev.vfyjxf.taffy.geometry.TaffySize;
import dev.vfyjxf.taffy.style.AlignItems;
import dev.vfyjxf.taffy.style.AvailableSpace;
import dev.vfyjxf.taffy.style.BoxSizing;
import dev.vfyjxf.taffy.style.LengthPercentageAuto;
import dev.vfyjxf.taffy.style.Overflow;
import dev.vfyjxf.taffy.style.TaffyDimension;
import dev.vfyjxf.taffy.style.TaffyStyle;
import dev.vfyjxf.taffy.tree.LayoutComputer;
import dev.vfyjxf.taffy.tree.NodeId;
import dev.vfyjxf.taffy.tree.SizingMode;
import dev.vfyjxf.taffy.util.Resolve;
import dev.vfyjxf.taffy.util.TaffyMath;

import static dev.vfyjxf.taffy.geometry.AbsoluteAxis.HORIZONTAL;
import static java.lang.Float.NaN;

/**
 * A grid item: its cells, and how much room it asks of the tracks it covers.
 *
 * <p>Ported from Taffy's {@code compute/grid/types/grid_item.rs}, MIT. {@code NaN} stands for a size that isn't
 * known.</p>
 */
final class GridItem {

    private static final TaffyLine<Boolean> NO_COLLAPSE = new TaffyLine<>(false, false);

    final NodeId node;
    final TaffyStyle style;
    /** Its position among the container's children. */
    final int order;
    private final GridSpan columns = new GridSpan();
    private final GridSpan rows = new GridSpan();
    Placement wantedColumns;
    Placement wantedRows;

    final AlignItems alignSelf;
    final AlignItems justifySelf;
    /** Whether that was {@code last baseline}, which a vertical box falls back to its own block end for. */
    boolean justifyLast;
    /** Whether {@code safe} was written before each: too big for its area, the item goes to the start. */
    final boolean alignSafe, justifySafe;
    private final float aspectRatio;

    /** For a subgrid: its own items, while the grid that owns its tracks sizes them. */
    Grid grid;

    float baselineShim;
    /** The same along the columns, and the side it is on. */
    float columnShim;
    boolean columnShimRight;

    private FloatSize areaSize;
    private FloatSize knownFor;
    private FloatSize known;
    private final FloatSize minContent = FloatSize.none();
    private final FloatSize maxContent = FloatSize.none();
    private final FloatSize minimum = FloatSize.none();

    /** Set by the final layout: the baseline's place in the container. */
    float containerBaseline = NaN;
    /** The same for the last baseline. */
    float containerLastBaseline = NaN;

    GridItem(NodeId node, TaffyStyle style, int order, AlignItems parentAlign, AlignItems parentJustify, boolean opposite) {
        this.node = node;
        this.style = style;
        this.order = order;
        AlignItems align = or(style.getAlignSelf(), parentAlign), justify = or(style.justifySelf, parentJustify);
        this.alignSafe = align.isSafe();
        this.justifySafe = justify.isSafe();
        this.alignSelf = align.resolved(false);
        // Along the inline axis there's no baseline to share, so a last one is the end
        AlignItems inline = justify.resolved(opposite);
        this.justifyLast = inline == AlignItems.LAST_BASELINE;
        this.justifySelf = justifyLast ? AlignItems.END : inline;
        this.aspectRatio = style.getAspectRatio();
    }

    static AlignItems or(AlignItems self, AlignItems parent) {
        if (self != null && self != AlignItems.AUTO) return self;
        return parent == null ? AlignItems.AUTO : parent;
    }

    // CrystalGUI: the length a lane item is stretched to along its stacking axis, or NaN
    float laneRoom = Float.NaN;
    // CrystalGUI: the container's content size along the stacking axis, set on the copies that size a lane's tracks
    float laneBasis = Float.NaN;

    GridSpan columns() {
        return columns;
    }

    GridSpan rows() {
        return rows;
    }

    void wanted(AbsoluteAxis axis, Placement wanted) {
        if (axis == HORIZONTAL) wantedColumns = wanted;
        else wantedRows = wanted;
    }

    GridSpan span(AbsoluteAxis axis) {
        return axis == HORIZONTAL ? columns : rows;
    }

    Placement wanted(AbsoluteAxis axis) {
        return axis == HORIZONTAL ? wantedColumns : wantedRows;
    }

    boolean isSubgrid() {
        return columns.subgrid || rows.subgrid;
    }

    boolean isScrollContainer(AbsoluteAxis axis) {
        return (axis == HORIZONTAL ? style.getOverflow().x : style.getOverflow().y).isScrollContainer();
    }

    private TaffyDimension sizeStyle(AbsoluteAxis axis) {
        return axis == HORIZONTAL ? style.getSize().width : style.getSize().height;
    }

    static boolean isKeyword(TaffyDimension size) {
        return size.isMinContent() || size.isMaxContent() || size.isFitContent() || size.isStretch();
    }

    /** A width or height that is a percentage of rows it helps to size can't also line up on their baseline. */
    boolean alignsBaseline() {
        TaffyRect<LengthPercentageAuto> margin = style.getMargin();
        TaffyDimension height = style.getSize().height;
        return (alignSelf == AlignItems.BASELINE || alignSelf == AlignItems.LAST_BASELINE) && !rows.subgrid && !margin.top.isAuto() && !margin.bottom.isAuto()
            && !((height.isPercent() || height.isCalc()) && (rows.crossesIntrinsic || rows.crossesFlexible));
    }

    void forget(AbsoluteAxis axis) {
        areaSize = null;
        minContent.set(axis, NaN);
        maxContent.set(axis, NaN);
        minimum.set(axis, NaN);
    }

    void forgetArea() {
        areaSize = null;
    }

    void setBaselineShim(float shim) {
        baselineShim = shim;
        knownFor = null;
    }

    // Sizes

    /** The area while {@code axis} is being sized: only fixed tracks count along it. */
    private FloatSize areaSize(AbsoluteAxis axis) {
        if (areaSize != null) return areaSize;
        FloatSize size = FloatSize.none();
        GridSpan along = span(axis), across = span(axis.other());
        float sum = 0f;
        for (int i = along.from + 1; i < along.to; i++) {
            GridTrack track = along.list.tracks[i];
            float min = track.minValue(along.list.innerSize), max = track.maxValue(along.list.innerSize);
            sum += min == max ? track.baseSize : NaN;
        }
        size.set(axis, sum);
        sum = 0f;
        for (int i = across.from + 1; i < across.to; i++) {
            GridTrack track = across.list.tracks[i];
            sum += across.list.estimate(track) + track.alignmentAdjustment;
        }
        size.set(axis.other(), Float.isNaN(laneBasis) ? sum : laneBasis);
        return areaSize = size;
    }

    /** Its margins, what a subgrid adds at its edges, and its baseline's shim. */
    FloatSize margins(float areaWidth) {
        TaffyRect<LengthPercentageAuto> margin = style.getMargin();
        return new FloatSize(
            Resolve.resolveLpaOrZero(margin.left, 0f) + Resolve.resolveLpaOrZero(margin.right, 0f)
                + columns.extraStart + columns.extraEnd + columnShim,
            Resolve.resolveLpaOrZero(margin.top, areaWidth) + Resolve.resolveLpaOrZero(margin.bottom, areaWidth)
                + rows.extraStart + rows.extraEnd + baselineShim);
    }

    private FloatSize paddingAndBorder(float areaWidth) {
        return Resolve.resolveRectOrZero(style.getPadding(), areaWidth)
            .add(Resolve.resolveRectOrZero(style.getBorder(), areaWidth)).sumAxes();
    }

    private FloatSize boxSizingAdjustment(FloatSize paddingAndBorder) {
        return style.getBoxSizing() == BoxSizing.CONTENT_BOX ? paddingAndBorder : FloatSize.zero();
    }

    private boolean stretches(AlignItems alignment) {
        return alignment == AlignItems.STRETCH || alignment == AlignItems.AUTO && !style.getItemIsReplaced();
    }

    /** Its size where the style, the area or its ratio says it. */
    FloatSize known(FloatSize area) {
        if (knownFor != null && knownFor.equals(area)) return known;
        FloatSize margins = margins(area.width);
        FloatSize edges = paddingAndBorder(area.width);
        FloatSize adjustment = boxSizingAdjustment(edges);
        TaffyRect<LengthPercentageAuto> margin = style.getMargin();

        FloatSize size = Resolve.maybeAddSize(Resolve.maybeApplyAspectRatio(
            Resolve.maybeResolveSize(style.getSize(), area), aspectRatio), adjustment);
        FloatSize min = Resolve.maybeAddSize(Resolve.maybeApplyAspectRatio(
            Resolve.maybeResolveSize(style.getMinSize(), area), aspectRatio), adjustment);
        min = new FloatSize(Float.isNaN(min.width) ? edges.width : Math.max(min.width, edges.width),
            Float.isNaN(min.height) ? edges.height : Math.max(min.height, edges.height));
        FloatSize max = Resolve.maybeAddSize(Resolve.maybeApplyAspectRatio(
            Resolve.maybeResolveSize(style.getMaxSize(), area), aspectRatio), adjustment);

        float roomWidth = room(area.width, margins.width), roomHeight = room(area.height, margins.height);
        float width = size.width, height = size.height;
        if (Float.isNaN(width)) {
            TaffyDimension wanted = style.getSize().width;
            if (isKeyword(wanted)) width = wanted.isStretch() ? roomWidth : NaN;
            else if (!margin.left.isAuto() && !margin.right.isAuto() && stretches(justifySelf)) width = roomWidth;
        }
        FloatSize both = Resolve.maybeApplyAspectRatio(new FloatSize(width, height), aspectRatio);
        width = both.width;
        height = both.height;
        if (Float.isNaN(height)) {
            TaffyDimension wanted = style.getSize().height;
            if (isKeyword(wanted)) height = wanted.isStretch() ? roomHeight : NaN;
            else if (!margin.top.isAuto() && !margin.bottom.isAuto() && stretches(alignSelf)) height = roomHeight;
        }
        both = Resolve.maybeClampSize(Resolve.maybeApplyAspectRatio(new FloatSize(width, height), aspectRatio), min, max);
        // a subgrid fills its area along the tracks it shares, whatever its own size says
        if (columns.subgrid) both.width = roomWidth;
        if (rows.subgrid) both.height = roomHeight;
        knownFor = area;
        return known = both;
    }

    static float room(float area, float margins) {
        return Float.isNaN(area) ? NaN : Math.max(area - margins, 0f);
    }

    private float content(LayoutComputer layout, AbsoluteAxis axis, FloatSize area, FloatSize space, AvailableSpace unknown) {
        FloatSize known = known(area);
        float size = known.get(axis);
        if (!Float.isNaN(size)) return size;
        AvailableSpace width = unknown, height = unknown;
        FloatRect margin = Resolve.resolveRectLpaOrZero(style.getMargin(), area.width);
        if (!Float.isNaN(space.width)) {
            width = AvailableSpace.definite(Math.max(0f, space.width - margin.horizontalAxisSum()
                - columns.extraStart - columns.extraEnd - columnShim));
        }
        if (!Float.isNaN(space.height)) {
            height = AvailableSpace.definite(Math.max(0f, space.height - margin.verticalAxisSum()
                - rows.extraStart - rows.extraEnd - baselineShim));
        }
        FloatSize margins = margins(area.width);
        width = keywordSpace(style.getSize().width, width, room(area.width, margins.width));
        height = keywordSpace(style.getSize().height, height, room(area.height, margins.height));
        return layout.measureChildSize(node, known, area, new TaffySize<>(width, height), SizingMode.INHERENT_SIZE,
            NO_COLLAPSE).get(axis);
    }

    /** The space to measure in for {@code min-content}, {@code max-content} and {@code fit-content}. */
    static AvailableSpace keywordSpace(TaffyDimension size, AvailableSpace otherwise, float room) {
        if (size.isMinContent()) return AvailableSpace.minContent();
        if (size.isMaxContent()) return AvailableSpace.maxContent();
        if (size.isFitContent() && !Float.isNaN(room)) return AvailableSpace.definite(room);
        return otherwise;
    }

    // Contributions: how much room it asks for, margins included

    private static FloatSize without(FloatSize area, AbsoluteAxis axis) {
        FloatSize space = area.copy();
        space.set(axis, NaN);
        return space;
    }

    /** Its width in an area that is that wide, wherever the width comes from. */
    float width(LayoutComputer layout, FloatSize area) {
        return content(layout, HORIZONTAL, area, area, AvailableSpace.maxContent());
    }

    float minContentContribution(LayoutComputer layout, AbsoluteAxis axis) {
        FloatSize area = areaSize(axis), space = without(area, axis);
        return minContent(layout, axis, area, space) + margins(space.width).get(axis);
    }

    private float minContent(LayoutComputer layout, AbsoluteAxis axis, FloatSize area, FloatSize space) {
        float size = minContent.get(axis);
        if (Float.isNaN(size)) {
            size = content(layout, axis, area, space, AvailableSpace.minContent());
            minContent.set(axis, size);
        }
        return size;
    }

    float maxContentContribution(LayoutComputer layout, AbsoluteAxis axis) {
        FloatSize area = areaSize(axis), space = without(area, axis);
        return maxContent(layout, axis, area, space) + margins(space.width).get(axis);
    }

    private float maxContent(LayoutComputer layout, AbsoluteAxis axis, FloatSize area, FloatSize space) {
        float size = maxContent.get(axis);
        if (Float.isNaN(size)) {
            size = content(layout, axis, area, space, AvailableSpace.maxContent());
            maxContent.set(axis, size);
        }
        return size;
    }

    /** The least its tracks may be: its {@code min-width}, or its content where that is {@code auto}. */
    float minimumContribution(LayoutComputer layout, AbsoluteAxis axis) {
        FloatSize area = areaSize(axis), space = without(area, axis);
        float size = minimum.get(axis);
        if (Float.isNaN(size)) {
            size = minimumSize(layout, axis, area);
            minimum.set(axis, size);
        }
        return size + margins(space.width).get(axis);
    }

    private float minimumSize(LayoutComputer layout, AbsoluteAxis axis, FloatSize area) {
        FloatSize edges = paddingAndBorder(area.width);
        FloatSize adjustment = boxSizingAdjustment(edges);
        float size = Resolve.maybeAddSize(Resolve.maybeApplyAspectRatio(
            Resolve.maybeResolveSize(style.getSize(), area), aspectRatio), adjustment).get(axis);
        TaffyDimension maxStyle = axis == HORIZONTAL ? style.getMaxSize().width : style.getMaxSize().height;
        if (!Float.isNaN(size)) {
            TaffyDimension minStyle = axis == HORIZONTAL ? style.getMinSize().width : style.getMinSize().height;
            float basis = area.get(axis), maxBasis = style.getItemIsReplaced() && Float.isNaN(basis) ? 0f : basis;
            return TaffyMath.maybeClamp(size, minStyle.maybeResolve(basis) + adjustment.get(axis),
                maxStyle.maybeResolve(maxBasis) + adjustment.get(axis));
        }
        TaffyDimension wanted = sizeStyle(axis);
        if (isKeyword(wanted) && !wanted.isStretch()) return minContent(layout, axis, area, area);
        FloatSize basis = new FloatSize(TaffyMath.isNaN(area.width) ? 0f : area.width,
            TaffyMath.isNaN(area.height) ? 0f : area.height);
        float min = Resolve.maybeAddSize(Resolve.maybeApplyAspectRatio(
            Resolve.maybeResolveSize(style.getMinSize(), basis), aspectRatio), adjustment).get(axis);
        // CrystalGUI: a written `auto` stays auto, though the ratio gives it a length from the other axis's minimum
        TaffyDimension ownMin = axis == HORIZONTAL ? style.getMinSize().width : style.getMinSize().height;
        boolean auto = ownMin.isAuto() || (axis == HORIZONTAL ? style.minWidthUnset : style.minHeightUnset);
        if (!Float.isNaN(min) && !auto) return min;
        if (isScrollContainer(axis)) return 0f;

        // the automatic minimum: the content, up to what the tracks can ever be
        GridSpan span = span(axis);
        boolean anyAuto = false, anyFlexible = false;
        float limit = 0f;
        for (int i = span.from + 1; i < span.to; i++) {
            GridTrack track = span.list.tracks[i];
            anyAuto |= track.minBehavesAsAuto(span.list.innerSize);
            anyFlexible |= track.isFlexible();
            limit += track.maxValue(span.list.innerSize);
        }
        if (!anyAuto || anyFlexible && span.to - span.from > 2) return 0f;
        float content = minContent(layout, axis, area, area);
        if (style.getItemIsReplaced()) {
            content = TaffyMath.maybeMin(TaffyMath.maybeMin(content, wanted.maybeResolve(0f)), maxStyle.maybeResolve(0f));
        }
        return Float.isNaN(limit) ? content
            : Math.min(content, Math.max(limit - margins(area.width).get(axis), edges.get(axis)));
    }

    /** Whether a size its tracks were given for came out different now that the other axis is sized. */
    boolean remeasure(LayoutComputer layout, AbsoluteAxis axis) {
        if (span(axis).subgrid) {
            areaSize = null;
            return false;
        }
        float least = minContent.get(axis), most = maxContent.get(axis), minimum = this.minimum.get(axis);
        forget(axis);
        FloatSize area = areaSize(axis);
        // one is enough: a width that follows the height changes them all
        if (!Float.isNaN(least)) return minContent(layout, axis, area, without(area, axis)) != least;
        if (!Float.isNaN(most)) return maxContent(layout, axis, area, without(area, axis)) != most;
        if (Float.isNaN(minimum)) return false;
        float now = minimumSize(layout, axis, area);
        this.minimum.set(axis, now);
        return now != minimum;
    }

    /** The sum of its tracks' maximums, {@code fit-content()}'s argument included, or NaN when one has none. */
    float trackLimit(AbsoluteAxis axis) {
        GridSpan span = span(axis);
        float limit = 0f;
        for (int i = span.from + 1; i < span.to; i++) limit += span.list.tracks[i].maxLimit(span.list.innerSize);
        return limit;
    }
}
