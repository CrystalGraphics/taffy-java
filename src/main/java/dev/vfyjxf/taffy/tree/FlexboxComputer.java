package dev.vfyjxf.taffy.tree;

import dev.vfyjxf.taffy.geometry.FloatPoint;
import dev.vfyjxf.taffy.geometry.FloatRect;
import dev.vfyjxf.taffy.geometry.FloatSize;
import dev.vfyjxf.taffy.geometry.TaffyLine;
import dev.vfyjxf.taffy.geometry.TaffyPoint;
import dev.vfyjxf.taffy.geometry.TaffyRect;
import dev.vfyjxf.taffy.geometry.TaffySize;
import dev.vfyjxf.taffy.style.AlignContent;
import dev.vfyjxf.taffy.style.AlignItems;
import dev.vfyjxf.taffy.style.AvailableSpace;
import dev.vfyjxf.taffy.style.BoxGenerationMode;
import dev.vfyjxf.taffy.style.BoxSizing;
import dev.vfyjxf.taffy.style.FlexDirection;
import dev.vfyjxf.taffy.style.FlexWrap;
import dev.vfyjxf.taffy.style.LengthPercentage;
import dev.vfyjxf.taffy.style.LengthPercentageAuto;
import dev.vfyjxf.taffy.style.Overflow;
import dev.vfyjxf.taffy.style.TaffyDimension;
import dev.vfyjxf.taffy.style.TaffyDirection;
import dev.vfyjxf.taffy.style.TaffyPosition;
import dev.vfyjxf.taffy.style.TableStyle;
import dev.vfyjxf.taffy.style.TaffyStyle;
import dev.vfyjxf.taffy.util.ContentSizeUtil;
import dev.vfyjxf.taffy.util.MeasureFunc;
import dev.vfyjxf.taffy.util.Resolve;

import java.util.ArrayList;
import java.util.List;

import static java.lang.Float.NaN;
import static java.lang.Float.isNaN;

/**
 * Lays out one {@code display: flex} node. A new instance per call.
 *
 * <p>A port of Rust Taffy's {@code src/compute/flexbox.rs} and, for absolutely positioned children,
 * {@code src/compute/oof.rs} (commit {@code 6552ae5054ca75803adb724dccb2df611c01de94}, MIT, Copyright (c) 2018 Visly Inc.,
 * Copyright (c) 2026 Taffy Authors). {@code NaN} is Rust's {@code None}. "Start" and "end" of an axis are its left or
 * top and its right or bottom, whatever the direction.
 */
public class FlexboxComputer {

    private final LayoutComputer layoutComputer;
    private final TaffyTree tree;

    // The container, resolved once
    private FlexDirection dir;
    private boolean isRow;
    /** CrystalGUI: {@link TaffyStyle#webLayout}. */
    private boolean web;
    private boolean isReverse;
    private boolean isWrap;
    private boolean isWrapReverse;
    private boolean rtl;
    private float minMain, minCross, maxMain, maxCross;
    private FloatRect border;
    // Padding, border and scrollbar gutter; and border and gutter alone, around the containing block of absolute children
    private float insetLeft, insetRight, insetTop, insetBottom;
    private float paddingBoxLeft, paddingBoxRight, paddingBoxTop, paddingBoxBottom;
    private float gutterMain;
    private float gapMain, gapCross;
    private AlignItems alignItems;
    private AlignContent alignContent;
    private AlignContent justifyContent;
    private float lastBaselineOfContainer;
    private boolean alignContentSafe, justifySafe;
    private float nodeOuterMain, nodeOuterCross, nodeInnerMain, nodeInnerCross;
    private boolean mainIsDefinite, crossIsDefinite;
    private boolean isBalance;
    private int lineCount;
    private boolean hasDefiniteMain, hasDefiniteCross;
    private float containerMain, containerCross, innerMain, innerCross;

    public FlexboxComputer(LayoutComputer layoutComputer) {
        this.layoutComputer = layoutComputer;
        this.tree = layoutComputer.getTree();
    }

    private static final class FlexItem {
        NodeId node;
        int order;
        TaffyStyle style;

        float sizeMain, sizeCross;
        float minMain, minCross, maxMain, maxCross;
        float aspectRatio;
        AlignItems alignSelf;
        boolean alignSafe;
        TaffyPoint<Overflow> overflow;
        boolean centralBaseline;
        /** CrystalGUI: the side a vertical item of a column shares its baseline from: -1 left, 1 right, 0 none. */
        int columnSide;
        float shrink, grow;
        boolean basisIsDefinite;
        float resolvedMinMain;

        float insetMain, insetCross;
        FloatSize insetBasis = FloatSize.NONE;
        float marginMainStart, marginMainEnd, marginCrossStart, marginCrossEnd;
        boolean autoMainStart, autoMainEnd, autoCrossStart, autoCrossEnd;
        FloatRect padding, border;
        float pbMain, pbCross;

        float basis, innerBasis, violation;
        boolean frozen;
        float contentFlexFraction;

        float hypotheticalInnerMain, hypotheticalOuterMain, hypotheticalInnerCross, hypotheticalOuterCross;
        float targetMain, targetCross, outerTargetMain, outerTargetCross;
        float baseline;
        // CrystalGUI: in performFinalLayout the last baseline's place; before it, how far that is above the margin box's end
        float last;
        float offsetMain, offsetCross;

        float marginMain() {
            return marginMainStart + marginMainEnd;
        }

        float marginCross() {
            return marginCrossStart + marginCrossEnd;
        }
    }

    private static final class FlexLine {
        final List<FlexItem> items;
        float crossSize, offsetCross;

        FlexLine(List<FlexItem> items) {
            this.items = items;
        }
    }

    // ---------------------------------------------------------------- entry

    public LayoutOutput compute(NodeId node, LayoutInput inputs, TaffyStyle style) {
        FloatSize known = inputs.knownDimensions();
        FloatSize parent = inputs.parentSize();

        float aspectRatio = style.getAspectRatio();
        FloatRect padding = Resolve.resolveRectOrZero(style.getPadding(), parent.width);
        border = Resolve.resolveRectOrZero(style.getBorder(), parent.width);
        float pbWidth = padding.left + padding.right + border.left + border.right;
        float pbHeight = padding.top + padding.bottom + border.top + border.bottom;
        boolean contentBox = style.getBoxSizing() == BoxSizing.CONTENT_BOX;
        FloatSize adjustment = contentBox ? new FloatSize(pbWidth, pbHeight) : FloatSize.ZERO;

        FloatSize min = borderBox(Resolve.maybeResolveSize(style.getMinSize(), parent), aspectRatio, adjustment);
        FloatSize max = borderBox(Resolve.maybeResolveSize(style.getMaxSize(), parent), aspectRatio, adjustment);
        // CrystalGUI: a measurement of the content is not held to this box's own limits; whoever asked applies them.
        // A wrapping box still needs its limit to know where its lines break
        if (inputs.sizingMode() == SizingMode.CONTENT_SIZE && inputs.runMode() == RunMode.COMPUTE_SIZE
                && !style.getFlexWrap().isMultiLine()) {
            min = max = new FloatSize(NaN, NaN);
        }
        float styleWidth = NaN, styleHeight = NaN;
        if (inputs.sizingMode() == SizingMode.INHERENT_SIZE) {
            FloatSize sized = borderBox(Resolve.maybeResolveSize(style.getSize(), parent), aspectRatio, adjustment);
            styleWidth = clamp(sized.width, min.width, max.width);
            styleHeight = clamp(sized.height, min.height, max.height);
        }

        // CrystalGUI: a wrapping column asked how wide its content is still wraps at its own height, as in Chrome
        if (inputs.sizingMode() == SizingMode.CONTENT_SIZE && style.getFlexWrap().isMultiLine() && !style.getFlexDirection().isRow()) {
            FloatSize sized = borderBox(Resolve.maybeResolveSize(style.getSize(), parent), aspectRatio, adjustment);
            styleHeight = clamp(sized.height, min.height, max.height);
        }

        // A max at or below the min decides the size; padding and border are its floor
        // CrystalGUI: the floor holds for a size the parent hands down too, so width: 0 keeps its border
        float width = atLeast(or(known.width, or(max.width <= min.width ? min.width : NaN, styleWidth)), pbWidth);
        float height = atLeast(or(known.height, or(max.height <= min.height ? min.height : NaN, styleHeight)), pbHeight);

        if (inputs.runMode() == RunMode.COMPUTE_SIZE && !isNaN(width) && !isNaN(height)) {
            return LayoutOutput.fromOuterSize(new FloatSize(width, height));
        }

        // CrystalGUI: today's layout resolves percentages against any height it was handed
        boolean heightIsDefinite = !style.webLayout || inputs.heightIsDefinite() || isNaN(known.height);
        computeConstants(node, style, width, height, heightIsDefinite, min, max, padding);
        LayoutOutput output = computeFlex(node, inputs, width, height);
        // CrystalGUI: a column as wide as its content read a percentage padding or margin as 0 while sizing it, and
        // Chrome resolves it against that width once it has it
        // A table cell's columns read them as 0
        boolean cell = style.table != null && style.table.part() == TableStyle.Part.CELL;
        if (web && !isRow && isNaN(width) && !cell && percentEdges(node)) {
            width = output.size().width;
            computeConstants(node, style, width, height, heightIsDefinite, min, max, padding);
            output = computeFlex(node, inputs, width, height);
        }
        return output;
    }

    private boolean percentEdges(NodeId node) {
        for (NodeId child : tree.getChildren(node)) {
            if (percentEdges(tree.getStyle(child))) return true;
        }
        return false;
    }

    private void computeConstants(NodeId node, TaffyStyle style, float width, float height, boolean heightIsDefinite,
                                  FloatSize min, FloatSize max, FloatRect padding) {
        web = style.webLayout;
        dir = style.getFlexDirection();
        isRow = dir.isRow();
        isReverse = dir.isReverse();
        isWrap = style.getFlexWrap().isMultiLine();
        isWrapReverse = style.getFlexWrap().isReverse();
        isBalance = style.getFlexWrap().isBalance();
        lineCount = isBalance ? Math.max(1, style.getFlexLineCount()) : 1;
        rtl = layoutComputer.resolveDirection(node) == TaffyDirection.RTL;

        // normal behaves as stretch, except for justify-content where stretch is flex-start
        alignItems = or(style.getAlignItems(), AlignItems.STRETCH);
        AlignContent content = or(style.getAlignContent(), AlignContent.STRETCH);
        AlignContent justify = or(style.justifyContent, AlignContent.FLEX_START).physical(isRow, rtl);
        alignContentSafe = content.isSafe();
        justifySafe = justify.isSafe();
        alignContent = content.keyword();
        justifyContent = justify.keyword();

        TaffyPoint<Overflow> overflow = style.getOverflow();
        float gutterWidth = overflow.y == Overflow.SCROLL ? style.getScrollbarWidth() : 0f;
        float gutterHeight = overflow.x == Overflow.SCROLL ? style.getScrollbarWidth() : 0f;
        paddingBoxLeft = border.left + (rtl ? gutterWidth : 0f);
        paddingBoxRight = border.right + (rtl ? 0f : gutterWidth);
        paddingBoxTop = border.top + (style.scrollbarAtTop ? gutterHeight : 0f);
        paddingBoxBottom = border.bottom + (style.scrollbarAtTop ? 0f : gutterHeight);
        insetLeft = paddingBoxLeft + padding.left;
        insetRight = paddingBoxRight + padding.right;
        insetTop = paddingBoxTop + padding.top;
        insetBottom = paddingBoxBottom + padding.bottom;
        gutterMain = isRow ? gutterWidth : gutterHeight;

        minMain = isRow ? min.width : min.height;
        minCross = isRow ? min.height : min.width;
        maxMain = isRow ? max.width : max.height;
        maxCross = isRow ? max.height : max.width;

        nodeOuterMain = isRow ? width : height;
        nodeOuterCross = isRow ? height : width;
        nodeInnerMain = sub(nodeOuterMain, insetMain());
        nodeInnerCross = sub(nodeOuterCross, insetCross());
        mainIsDefinite = isRow || heightIsDefinite;
        crossIsDefinite = !isRow || heightIsDefinite;
        hasDefiniteMain = mainIsDefinite && !isNaN(nodeOuterMain);
        hasDefiniteCross = crossIsDefinite && !isNaN(nodeOuterCross);

        float innerWidth = or(isRow ? nodeInnerMain : nodeInnerCross, 0f);
        // CrystalGUI: nor from a height that comes from the content, which Chrome reads as 0
        float innerHeight = heightIsDefinite ? or(isRow ? nodeInnerCross : nodeInnerMain, 0f) : 0f;
        float columnGap = style.getGap().width.resolveOrZero(innerWidth);
        float rowGap = style.getGap().height.resolveOrZero(innerHeight);
        gapMain = isRow ? columnGap : rowGap;
        gapCross = isRow ? rowGap : columnGap;

        containerMain = or(nodeOuterMain, 0f);
        containerCross = 0f;
        innerMain = or(nodeInnerMain, 0f);
        innerCross = 0f;
    }

    private LayoutOutput computeFlex(NodeId node, LayoutInput inputs, float knownWidth, float knownHeight) {
        List<FlexItem> items = generateItems(node);

        AvailableSpace availableWidth = innerAvailable(knownWidth, inputs.availableSpace().width, insetLeft + insetRight);
        AvailableSpace availableHeight = innerAvailable(knownHeight, inputs.availableSpace().height, insetTop + insetBottom);
        AvailableSpace availableMain = isRow ? availableWidth : availableHeight;
        AvailableSpace availableCross = isRow ? availableHeight : availableWidth;

        determineFlexBaseSizes(items, availableMain, availableCross);
        List<FlexLine> lines = collectLines(items, availableMain);

        if (isNaN(nodeOuterMain)) {
            determineContainerMainSize(lines, availableMain, availableCross);
            nodeInnerMain = innerMain;
            nodeOuterMain = containerMain;
            LengthPercentage gap = isRow ? tree.getStyle(node).getGap().width : tree.getStyle(node).getGap().height;
            gapMain = gap.resolveOrZero(innerMain);
            // CrystalGUI: a row that took more than the room offered breaks its lines at the width it took
            if (web && isRow && isWrap && !isBalance && availableMain.isDefinite() && innerMain > availableMain.getValue()) {
                lines = collectLines(items, AvailableSpace.definite(innerMain));
            }
            // CrystalGUI: a percentage padding or margin read as 0 while the content sized a row, and Chrome resolves
            // it against that width once it has it
            if (web && isRow && percentEdges(items)) {
                items = generateItems(node);
                determineFlexBaseSizes(items, availableMain, availableCross);
                lines = collectLines(items, availableMain);
            }
        }

        for (FlexLine line : lines) {
            resolveFlexibleLengths(line);
        }
        for (FlexLine line : lines) {
            determineHypotheticalCrossSizes(line, availableCross);
        }
        calculateBaselines(lines, availableMain, availableCross, knownWidth, knownHeight);
        calculateLineCrossSizes(lines);
        stretchLines(lines);
        determineUsedCrossSizes(lines);
        distributeFreeSpace(lines);
        resolveCrossAlignment(lines);
        float totalLineCross = determineContainerCrossSize(lines);

        FloatSize containerSize = size(containerMain, containerCross);
        // CrystalGUI: today's layout gives a container of only out-of-flow children its padding and border, unless both
        // its sizes are known
        if (!web && items.isEmpty() && (isNaN(knownWidth) || isNaN(knownHeight))) {
            containerSize = new FloatSize(insetLeft + insetRight, insetTop + insetBottom);
        }
        if (inputs.runMode() == RunMode.COMPUTE_SIZE) {
            return LayoutOutput.fromOuterSize(containerSize);
        }

        alignLines(lines, totalLineCross);
        float baseline = performFinalLayout(lines, containerSize);
        layoutAbsoluteChildren(node, containerSize);
        layoutHiddenChildren(node);

        return new LayoutOutput(containerSize, contentSize(node), new FloatPoint(NaN, baseline), CollapsibleMarginSet.ZERO,
            CollapsibleMarginSet.ZERO, false, new FloatPoint(NaN, lastBaselineOfContainer));
    }

    // ---------------------------------------------------------------- items

    private List<FlexItem> generateItems(NodeId node) {
        // Percentages of a size that came from the container's own content don't resolve
        float percentMain = mainIsDefinite ? nodeInnerMain : NaN;
        float percentCross = crossIsDefinite ? nodeInnerCross : NaN;
        FloatSize percentSize = size(percentMain, percentCross);
        float innerWidth = isRow ? nodeInnerMain : nodeInnerCross;
        float innerHeight = isRow ? nodeInnerCross : nodeInnerMain;

        List<NodeId> children = tree.getChildren(node);
        List<FlexItem> items = new ArrayList<>(children.size());
        for (int order = 0; order < children.size(); order++) {
            NodeId child = children.get(order);
            TaffyStyle style = tree.getStyle(child);
            if (style.getPosition() == TaffyPosition.ABSOLUTE || style.getBoxGenerationMode() == BoxGenerationMode.NONE) {
                continue;
            }
            FlexItem item = new FlexItem();
            item.node = child;
            item.order = order;
            item.style = style;
            item.aspectRatio = style.getAspectRatio();
            item.padding = Resolve.resolveRectOrZero(style.getPadding(), innerWidth);
            item.border = Resolve.resolveRectOrZero(style.getBorder(), innerWidth);
            float pbWidth = item.padding.left + item.padding.right + item.border.left + item.border.right;
            float pbHeight = item.padding.top + item.padding.bottom + item.border.top + item.border.bottom;
            item.pbMain = isRow ? pbWidth : pbHeight;
            item.pbCross = isRow ? pbHeight : pbWidth;
            FloatSize adjustment = style.getBoxSizing() == BoxSizing.CONTENT_BOX
                ? new FloatSize(pbWidth, pbHeight) : FloatSize.ZERO;

            FloatSize sized = borderBox(Resolve.maybeResolveSize(style.getSize(), percentSize), item.aspectRatio, adjustment);
            FloatSize min = add(Resolve.maybeResolveSize(style.getMinSize(), percentSize), adjustment);
            FloatSize max = add(Resolve.maybeResolveSize(style.getMaxSize(), percentSize), adjustment);
            // CrystalGUI: a table is never smaller than what is in it, and its captions add to its height, which is its
            // grid's alone. Chrome's item is the size the table comes to
            if (web && style.table != null && style.table.part() == TableStyle.Part.TABLE
                    && (!isNaN(sized.width) || !isNaN(sized.height) || !isNaN(max.width))) {
                // Not through the cache, which would answer with a content measure's size
                FloatSize used = new TableComputer(layoutComputer).compute(child, new LayoutInput(
                        RunMode.COMPUTE_SIZE, SizingMode.INHERENT_SIZE, RequestedAxis.BOTH, size(NaN, NaN), percentSize,
                        size(AvailableSpace.maxContent(), AvailableSpace.maxContent()), TaffyLine.FALSE, false),
                        style).size();
                sized = new FloatSize(isNaN(sized.width) ? NaN : used.width, isNaN(sized.height) ? NaN : used.height);
                if (used.width > max.width) max = new FloatSize(used.width, max.height);
            }
            // A keyword bound has no length to resolve against: it's measured
            min = layoutComputer.resolveContentWidth(child, style.getMinSize().width, min, percentSize, innerWidth);
            max = layoutComputer.resolveContentWidth(child, style.getMaxSize().width, max, percentSize, innerWidth);
            item.sizeMain = isRow ? sized.width : sized.height;
            item.sizeCross = isRow ? sized.height : sized.width;
            item.minMain = isRow ? min.width : min.height;
            item.minCross = isRow ? min.height : min.width;
            item.maxMain = isRow ? max.width : max.height;
            item.maxCross = isRow ? max.height : max.width;

            TaffyRect<LengthPercentageAuto> margin = style.getMargin();
            LengthPercentageAuto mainStart = isRow ? margin.left : margin.top;
            LengthPercentageAuto mainEnd = isRow ? margin.right : margin.bottom;
            LengthPercentageAuto crossStart = isRow ? margin.top : margin.left;
            LengthPercentageAuto crossEnd = isRow ? margin.bottom : margin.right;
            item.autoMainStart = mainStart.isAuto();
            item.autoMainEnd = mainEnd.isAuto();
            item.autoCrossStart = crossStart.isAuto();
            item.autoCrossEnd = crossEnd.isAuto();
            item.marginMainStart = mainStart.resolveOrZero(innerWidth);
            item.marginMainEnd = mainEnd.resolveOrZero(innerWidth);
            item.marginCrossStart = crossStart.resolveOrZero(innerWidth);
            item.marginCrossEnd = crossEnd.resolveOrZero(innerWidth);

            // CrystalGUI: a column item's width keyword is its width before its height is measured, since only an
            // auto width is stretched. Rust stretches it while measuring, and reads the wrong number of lines.
            if (!isRow) {
                item.sizeCross = layoutComputer.resolveContentWidth(child, style.getSize().width, sized, percentSize,
                    sub(innerWidth, item.marginCrossStart + item.marginCrossEnd)).width;
            }

            if (style.getPosition() == TaffyPosition.RELATIVE) {
                relativeInset(item, style.getInset(), percentSize.width, percentSize.height);
                item.insetBasis = percentSize;
            }
            AlignItems align = or(style.getAlignSelf(), alignItems);
            item.alignSafe = align.isSafe();
            item.alignSelf = align.resolved(opposes(child, !isRow));
            item.overflow = style.getOverflow();
            item.centralBaseline = style.centralBaseline;
            item.grow = style.getFlexGrow();
            item.shrink = style.getFlexShrink();
            items.add(item);
        }
        return items;
    }

    /** A {@code position: relative} inset as an offset along each axis. */
    private void relativeInset(FlexItem item, TaffyRect<LengthPercentageAuto> inset, float width, float height) {
        float left = inset.left.maybeResolve(width);
        float right = inset.right.maybeResolve(width);
        float top = inset.top.maybeResolve(height);
        float bottom = inset.bottom.maybeResolve(height);
        float mainStart = isRow ? left : top, mainEnd = isRow ? right : bottom;
        float crossStart = isRow ? top : left, crossEnd = isRow ? bottom : right;
        item.insetMain = isRow && rtl
            ? or(mainEnd, or(-mainStart, 0f))
            : or(mainStart, or(-mainEnd, 0f));
        item.insetCross = !isRow && rtl
            ? or(-crossEnd, or(crossStart, 0f))
            : or(crossStart, or(-crossEnd, 0f));
    }

    /** An absolutely positioned box has no row to share a baseline with: its last baseline is the end. */
    private static AlignItems outOfFlow(AlignItems align) {
        return align == AlignItems.LAST_BASELINE ? AlignItems.END : align;
    }

    /** Whether an item's own start is the container's end, which is only ever along the inline axis. */
    private boolean opposes(NodeId child, boolean inlineAxis) {
        return inlineAxis && (layoutComputer.resolveDirection(child) == TaffyDirection.RTL) != rtl;
    }

    private static boolean isStretched(FlexItem item, TaffyDimension crossStyle) {
        return !item.autoCrossStart && !item.autoCrossEnd
            && (crossStyle.isStretch() || (item.alignSelf == AlignItems.STRETCH && crossStyle.isAuto()));
    }

    private TaffyDimension mainStyle(FlexItem item) {
        return isRow ? item.style.getSize().width : item.style.getSize().height;
    }

    private TaffyDimension crossStyle(FlexItem item) {
        return isRow ? item.style.getSize().height : item.style.getSize().width;
    }

    private boolean inBaselineAlignment(FlexItem item) {
        return item.alignSelf == AlignItems.BASELINE && !item.autoCrossStart && !item.autoCrossEnd;
    }

    private boolean inLastBaselineAlignment(FlexItem item) {
        return item.alignSelf == AlignItems.LAST_BASELINE && !item.autoCrossStart && !item.autoCrossEnd;
    }

    /** An item's height is definite when it was set, stretched to, or flexed from something definite. */
    private boolean itemHeightIsDefinite(FlexItem item) {
        return isRow
            ? isStretched(item, crossStyle(item)) || !isNaN(item.sizeCross)
            : hasDefiniteMain || item.basisIsDefinite;
    }

    // ---------------------------------------------------------------- flex base sizes

    private void determineFlexBaseSizes(List<FlexItem> items, AvailableSpace availableMain, AvailableSpace availableCross) {
        for (FlexItem item : items) {
            // CrystalGUI: a percentage padding or margin in a row is of the container's width, and counts in the base
            FloatSize childParent = size(web && isRow && percentEdges(item.style) ? nodeInnerMain : NaN, nodeInnerCross);
            float ratio = item.aspectRatio;
            float minCrossSide = item.minCross, maxCrossSide = item.maxCross;
            float minMainSide = item.minMain, maxMainSide = item.maxMain;
            if (!isNaN(ratio)) {
                minCrossSide = or(minCrossSide, transfer(item, item.minMain, false));
                maxCrossSide = or(maxCrossSide, transfer(item, item.maxMain, false));
                minMainSide = or(minMainSide, transfer(item, item.minCross, true));
                maxMainSide = or(maxMainSide, transfer(item, item.maxCross, true));
            }

            AvailableSpace itemCrossSpace;
            if (availableCross.isDefinite()) {
                float space = Math.max(0f, perLine(or(nodeInnerCross, availableCross.getValue())) - item.marginCross());
                itemCrossSpace = AvailableSpace.definite(clamp(space, minCrossSide, maxCrossSide));
            } else if (availableCross.isMinContent()) {
                itemCrossSpace = isNaN(minCrossSide) ? availableCross : AvailableSpace.definite(minCrossSide);
            } else {
                itemCrossSpace = isNaN(maxCrossSide) ? availableCross : AvailableSpace.definite(maxCrossSide);
            }

            boolean crossSizeIsDefinite = !isNaN(item.sizeCross);
            float knownCross = clamp(item.sizeCross, minCrossSide, maxCrossSide);
            if (item.alignSelf == AlignItems.STRETCH && !item.autoCrossStart && !item.autoCrossEnd && isNaN(knownCross)) {
                knownCross = itemCrossSpace.isDefinite() ? itemCrossSpace.getValue() : NaN;
                crossSizeIsDefinite = !isWrap && hasDefiniteCross && !isNaN(nodeInnerCross);
            }
            // CrystalGUI: a stretch that isn't definite doesn't size a picture along the other axis, as in Chrome
            FloatSize knownSize = size(NaN, knownCross);
            // CrystalGUI: a stretch that isn't definite sizes a picture's minimum but not its base, as in Chrome. Only in a
            // row: text reads no height, where a column's width is what it wraps at
            boolean natural = web && isRow && !crossSizeIsDefinite && isNaN(item.sizeCross)
                    && tree.getMeasureFunc(item.node) != null && tree.childCount(item.node) == 0;

            // CrystalGUI: nor does one go through a column item's ratio where the container has no width of its own yet
            natural |= web && !isRow && !isNaN(item.aspectRatio) && isNaN(item.sizeCross) && isNaN(nodeInnerCross);

            FloatSize basisSize = natural ? size(NaN, NaN) : knownSize;
            float basisCross = natural ? NaN : knownCross;
            // CrystalGUI: a cross min or max that changes a picture's natural size carries through its ratio into the base
            if (web && isNaN(basisCross) && (!isNaN(minCrossSide) || !isNaN(maxCrossSide))
                    && tree.getMeasureFunc(item.node) != null && tree.childCount(item.node) == 0) {
                FloatSize own = layoutComputer.measureChildSize(item.node, size(NaN, NaN), childParent,
                        size(AvailableSpace.maxContent(), AvailableSpace.maxContent()), SizingMode.CONTENT_SIZE, TaffyLine.FALSE);
                float side = isRow ? own.height : own.width, held = clamp(side, minCrossSide, maxCrossSide);
                if (held != side) {
                    basisCross = held;
                    basisSize = size(NaN, held);
                    knownSize = basisSize;
                }
            }

            item.basis = flexBasis(item, basisSize, basisCross, crossSizeIsDefinite, childParent, availableMain, itemCrossSpace);
            item.basis = Math.max(item.basis, item.pbMain);
            item.innerBasis = item.basis - item.pbMain;

            float styleMin = item.minMain;
            // CrystalGUI: a min size written as a content keyword is that content, whatever the size and max say
            TaffyDimension minStyle = isRow ? item.style.getMinSize().width : item.style.getMinSize().height;
            if (minStyle != null && (minStyle.isMinContent() || minStyle.isMaxContent()
                    || web && !isRow && minStyle.isFitContent())) {
                AvailableSpace keyword = isRow && minStyle.isMinContent() ? AvailableSpace.minContent() : AvailableSpace.maxContent();
                styleMin = atLeast(measureMain(item, knownSize, childParent, size(keyword, itemCrossSpace)), item.pbMain);
            }
            if (isNaN(styleMin) && (isRow ? item.overflow.x : item.overflow.y).isScrollContainer()) styleMin = 0f;
            // CrystalGUI: a percentage minimum with nothing to be a share of is 0, not the automatic one, as in Chrome
            if (web && isNaN(styleMin) && minStyle != null && minStyle.isPercent()) styleMin = item.pbMain;
            if (isNaN(styleMin)) {
                // CrystalGUI: a picture's own minimum is its whole size, which only its contribution compresses
                MeasureFunc own = tree.getMeasureFunc(item.node);
                boolean compresses = web && own != null && own.compressible()
                    && (item.style.getSize().width.isPercent() || item.style.getMaxSize().width.isPercent());
                AvailableSpace least = compresses && !availableMain.isMinContent()
                    ? AvailableSpace.maxContent() : AvailableSpace.minContent();
                float minContent = measureMain(item, knownSize, childParent, size(least, itemCrossSpace));
                styleMin = atLeast(atMost(atMost(minContent, item.sizeMain), maxMainSide), item.pbMain);
            }
            // CrystalGUI: a table is never narrower than what is in it, whatever its min says
            if (isRow && item.style.table != null) {
                styleMin = atLeast(styleMin, measureMain(item, knownSize, childParent, size(AvailableSpace.minContent(), itemCrossSpace)));
            }
            item.resolvedMinMain = styleMin;

            // A column item capped at a content keyword is measured: the keyword has no length to resolve, and a
            // height's min-content is its max-content
            TaffyDimension maxStyle = isRow ? null : item.style.getMaxSize().height;
            if (maxStyle != null && (maxStyle.isMaxContent() || maxStyle.isMinContent())) {
                item.maxMain = measureMain(item, knownSize, childParent, size(AvailableSpace.maxContent(), itemCrossSpace));
                maxMainSide = item.maxMain;
            }

            float hypotheticalMin = atLeast(atLeast(item.resolvedMinMain, minMainSide), item.pbMain);
            item.hypotheticalInnerMain = clamp(item.basis, hypotheticalMin, maxMainSide);
            item.hypotheticalOuterMain = item.hypotheticalInnerMain + item.marginMain();
        }
    }

    private float flexBasis(FlexItem item, FloatSize knownSize, float knownCross, boolean crossSizeIsDefinite,
                            FloatSize childParent, AvailableSpace availableMain, AvailableSpace itemCrossSpace) {
        TaffyDimension basisStyle = item.style.getFlexBasis();
        float percentMain = mainIsDefinite ? nodeInnerMain : NaN;
        float stretch = atLeast(sub(percentMain, item.marginMain()), 0f);
        AvailableSpace keywordSpace = null;

        if (!basisStyle.isContent()) {
            if (isKeyword(basisStyle)) {
                if (basisStyle.isStretch() && !isNaN(stretch)) {
                    item.basisIsDefinite = true;
                    return stretch;
                }
                keywordSpace = keywordSpace(basisStyle, stretch);
            } else {
                float basis = basisStyle.maybeResolve(percentMain);
                if (!isNaN(basis) && item.style.getBoxSizing() == BoxSizing.CONTENT_BOX) basis += item.pbMain;
                if (isNaN(basis) && basisStyle.isAuto()) basis = item.sizeMain;
                if (!isNaN(basis)) {
                    item.basisIsDefinite = true;
                    return basis;
                }
                if (basisStyle.isAuto()) {
                    TaffyDimension mainStyle = mainStyle(item);
                    if (mainStyle.isStretch() && !isNaN(stretch)) {
                        item.basisIsDefinite = true;
                        return stretch;
                    }
                    keywordSpace = keywordSpace(mainStyle, stretch);
                }
            }
        }

        if (crossSizeIsDefinite && !isNaN(item.aspectRatio) && !isNaN(knownCross)) {
            item.basisIsDefinite = true;
            return transfer(item, knownCross, true);
        }

        AvailableSpace mainSpace = keywordSpace != null ? keywordSpace
            : availableMain.isMinContent() ? AvailableSpace.minContent() : AvailableSpace.maxContent();
        // CrystalGUI: a column item with a ratio and no width yet is its content's width through the ratio, as in Chrome
        if (!isRow && !isNaN(item.aspectRatio) && isNaN(knownCross)) {
            float width = layoutComputer.measureChildSize(item.node, knownSize, childParent, size(mainSpace, itemCrossSpace),
                SizingMode.CONTENT_SIZE, TaffyLine.FALSE).width;
            return transfer(item, width, true);
        }
        return measureMain(item, knownSize, childParent, size(mainSpace, itemCrossSpace));
    }

    private float measureMain(FlexItem item, FloatSize known, FloatSize parent, TaffySize<AvailableSpace> space) {
        FloatSize measured = layoutComputer.measureChildSize(item.node, known, parent, space, SizingMode.CONTENT_SIZE,
            TaffyLine.FALSE);
        return isRow ? measured.width : measured.height;
    }

    // ---------------------------------------------------------------- lines and the main axis

    private List<FlexLine> collectLines(List<FlexItem> items, AvailableSpace availableMain) {
        List<FlexLine> lines = new ArrayList<>(1);
        // CrystalGUI: a column's min-content height is its max-content height, as in Chrome
        if (!isRow && availableMain.isMinContent()) availableMain = AvailableSpace.maxContent();
        // CrystalGUI: a max size still wraps a column whose own height is indefinite, as Chrome does
        if (!isWrap || (!isBalance && !mainIsDefinite && isNaN(maxMain))) {
            lines.add(new FlexLine(items));
            return lines;
        }

        AvailableSpace limit = availableMain;
        if (!mainIsDefinite && isNaN(maxMain)) {
            limit = AvailableSpace.maxContent();
        } else if (!isNaN(maxMain)) {
            float available = availableMain.isDefinite() ? availableMain.getValue() : maxMain;
            if (!hasDefiniteMain) available = Math.min(available, maxMain);
            limit = AvailableSpace.definite(atLeast(available, minMain));
        } else if (!isRow && !hasDefiniteMain && availableMain.isDefinite()) {
            // A column's own height comes from its content, so an ancestor's room doesn't wrap it
            limit = AvailableSpace.maxContent();
        }

        if (limit.isMinContent()) {
            for (int i = 0; i < items.size(); i++) {
                lines.add(new FlexLine(items.subList(i, i + 1)));
            }
        } else if (isBalance && !items.isEmpty()) {
            float[] sizes = new float[items.size()];
            for (int i = 0; i < sizes.length; i++) sizes[i] = items.get(i).hypotheticalOuterMain;
            float most = limit.isDefinite() ? limit.getValue() : Float.POSITIVE_INFINITY;
            int start = 0;
            for (int count : FlexBalancer.lineCounts(sizes, most, gapMain, lineCount)) {
                lines.add(new FlexLine(items.subList(start, start + count)));
                start += count;
            }
        } else if (limit.isMaxContent()) {
            lines.add(new FlexLine(items));
        } else {
            int start = 0;
            while (start < items.size()) {
                float length = 0f;
                int end = start;
                while (end < items.size()) {
                    length += items.get(end).hypotheticalOuterMain + (end == start ? 0f : gapMain);
                    if (length > limit.getValue() && end != start) break;
                    end++;
                }
                lines.add(new FlexLine(items.subList(start, end)));
                start = end;
            }
        }
        return lines;
    }

    private void determineContainerMainSize(List<FlexLine> lines, AvailableSpace availableMain, AvailableSpace availableCross) {
        float inset = insetMain();
        float outer = nodeOuterMain;
        if (isNaN(outer)) {
            if (isBalance && availableMain.isDefinite()) {
                outer = balancedMainSize(lines, availableMain.getValue());
            } else if (isRow && availableMain.isDefinite() && lines.size() == 1) {
                // CrystalGUI: Rust adds up the flex bases here, which reads a basis of 0 as no width and ignores
                // max-width. Chrome takes the max-content width, held to the space but not below min-content.
                outer = intrinsicMainSize(lines, AvailableSpace.maxContent(), availableCross) + inset;
                if (outer > availableMain.getValue()) {
                    float least = intrinsicMainSize(lines, AvailableSpace.minContent(), availableCross) + inset;
                    outer = Math.max(availableMain.getValue(), least);
                }
            } else if (web && isRow && isWrap && !isBalance && availableMain.isDefinite()) {
                // CrystalGUI: a row that wraps takes the room it has, and never less than its widest item: that item's
                // own width, or its min-content one. Chrome reads no flex basis for this
                float widest = 0f;
                for (FlexLine line : lines) {
                    for (FlexItem item : line.items) {
                        float own = !isNaN(item.sizeMain) ? item.sizeMain : measureMain(item, size(NaN, NaN),
                                size(NaN, nodeInnerCross), size(AvailableSpace.minContent(), availableCross));
                        widest = Math.max(widest,
                                atLeast(clamp(own, item.minMain, item.maxMain), item.pbMain) + item.marginMain());
                    }
                }
                outer = Math.max(availableMain.getValue(), widest + inset);
            // CrystalGUI: today's layout adds the bases up for any min-content size. Chrome does for a column's max-content
            // size too, but then a window sized by its content collapses where `height: 0; flex-grow: 1` fills it
            } else if (availableMain.isDefinite() || (availableMain.isMinContent() && (isWrap || !web))) {
                float longest = 0f;
                for (FlexLine line : lines) {
                    float total = gaps(gapMain, line.items.size());
                    // CrystalGUI: held to its maximum too, as in Chrome: a list with a max-height counts as that tall
                    for (FlexItem item : line.items) {
                        // CrystalGUI: a web column's items count at their hypothetical sizes, automatic minimum and all
                        float least = web && !isRow ? item.resolvedMinMain : item.minMain;
                        total += Math.max(clamp(item.basis, least, item.maxMain), item.pbMain) + item.marginMain();
                    }
                    longest = Math.max(longest, total);
                }
                outer = longest + inset;
                if (availableMain.isDefinite() && lines.size() > 1) outer = Math.max(outer, availableMain.getValue());
            } else {
                outer = intrinsicMainSize(lines, availableMain, availableCross) + inset;
            }
        }
        containerMain = Math.max(clamp(outer, minMain, maxMain), inset - gutterMain);
        innerMain = Math.max(containerMain - inset, 0f);
    }

    private static boolean percentEdges(List<FlexItem> items) {
        for (FlexItem item : items) {
            if (percentEdges(item.style)) return true;
        }
        return false;
    }

    private static boolean percentEdges(TaffyStyle style) {
        TaffyRect<LengthPercentage> padding = style.getPadding();
        TaffyRect<LengthPercentageAuto> margin = style.getMargin();
        return padding.left.isPercent() || padding.right.isPercent() || padding.top.isPercent() || padding.bottom.isPercent()
                || margin.left.isPercent() || margin.right.isPercent() || margin.top.isPercent() || margin.bottom.isPercent();
    }

    private float basisLength(FlexItem item) {
        // CrystalGUI: the margin goes on after the floor, so a negative one still counts
        return Math.max(atLeast(item.basis, item.minMain), item.pbMain) + item.marginMain();
    }

    /**
     * A balanced container's size in {@code available}: its longest line, or the longest it would have balanced with no
     * limit where that's more and there's room.
     */
    private float balancedMainSize(List<FlexLine> lines, float available) {
        float longest = 0f;
        int count = 0;
        for (FlexLine line : lines) {
            float total = gaps(gapMain, line.items.size());
            for (FlexItem item : line.items) total += basisLength(item);
            longest = Math.max(longest, total);
            count += line.items.size();
        }
        float size = longest + insetMain();
        if (count == 0) return size;

        float[] lengths = new float[count];
        int at = 0;
        for (FlexLine line : lines) {
            for (FlexItem item : line.items) lengths[at++] = basisLength(item);
        }
        float widest = 0f;
        int start = 0;
        for (int items : FlexBalancer.lineCounts(lengths, Float.POSITIVE_INFINITY, gapMain, lineCount)) {
            float total = gaps(gapMain, items);
            for (int i = 0; i < items; i++) total += lengths[start + i];
            widest = Math.max(widest, total);
            start += items;
        }
        return Math.max(size, Math.min(widest + insetMain(), available));
    }

    /** CSS Flexbox 9.9.1: the min-content or max-content main size of the lines. */
    private float intrinsicMainSize(List<FlexLine> lines, AvailableSpace availableMain, AvailableSpace availableCross) {
        float mainSize = 0f;
        FloatSize innerSize = size(nodeInnerMain, nodeInnerCross);
        for (FlexLine line : lines) {
            float sum = gaps(gapMain, line.items.size());
            float largest = 0f;
            for (FlexItem item : line.items) {
                float clampingBasis = isRow ? atLeast(item.basis, item.sizeMain) : item.basis;
                // CrystalGUI: at min-content, a basis that was itself measured doesn't hold the item, as in Chrome
                boolean held = item.shrink == 0f && (item.basisIsDefinite || !availableMain.isMinContent());
                float basisMin = held ? clampingBasis : NaN;
                float basisMax = item.grow == 0f ? clampingBasis : NaN;
                float min = Math.max(or(atLeast(item.minMain, basisMin), or(basisMin, item.resolvedMinMain)), item.resolvedMinMain);
                float max = or(atMost(item.maxMain, basisMax), or(basisMax, Float.POSITIVE_INFINITY));
                float preferred = item.sizeMain;

                float contribution;
                if (!isNaN(preferred) && (max <= min || max <= preferred)) {
                    contribution = Math.max(Math.min(preferred, max), min) + item.marginMain();
                } else if (max <= min) {
                    contribution = min + item.marginMain();
                } else if (item.overflow.x.isScrollContainer() || item.overflow.y.isScrollContainer()) {
                    contribution = item.basis + item.marginMain();
                } else if (!isNaN(preferred)) {
                    float inner = Math.max(preferred, item.pbMain);
                    if (!isRow) inner = Math.max(inner, item.basis);
                    // CrystalGUI: an own width is floored and capped by the basis too, as a measured one is below
                    contribution = web && isRow ? clamp(inner, min, max) + item.marginMain()
                            : clamp(inner + item.marginMain(), item.minMain, item.maxMain);
                } else {
                    // CrystalGUI: held to the basis it can't shrink below or grow past, as Chrome holds it
                    contribution = measuredContribution(item, availableMain, availableCross, innerSize) - item.marginMain();
                    contribution = clamp(contribution, min, max) + item.marginMain();
                }

                float diff = contribution - item.marginMain() - item.basis;
                if (diff > 0f) {
                    item.contentFlexFraction = diff / Math.max(1f, item.grow);
                } else if (diff < 0f) {
                    item.contentFlexFraction = diff / (Math.max(1f, item.shrink) * item.innerBasis);
                } else {
                    item.contentFlexFraction = 0f;
                }

                float fraction = item.contentFlexFraction;
                float flexed = 0f;
                if (fraction > 0f) {
                    flexed = item.grow == 0f ? 0f : Math.max(1f, item.grow) * fraction;
                } else if (fraction < 0f) {
                    float scaled = Math.max(1f, item.shrink) * item.innerBasis;
                    flexed = scaled == 0f ? 0f : scaled * fraction;
                }
                sum += clamp(item.basis + flexed, item.resolvedMinMain, item.maxMain) + item.marginMain();
                // A wrapping row is never narrower than one of its items, as in Chrome
                if (isWrap && isRow) {
                    float unclamped = fraction > 0f ? Math.max(1f, item.grow) * fraction : flexed;
                    largest = Math.max(largest, item.basis + unclamped + item.marginMain());
                }
            }
            mainSize = Math.max(mainSize, Math.max(largest, sum));
        }
        return mainSize;
    }

    /** The cross space each line has to size in: {@code flex-line-count} divides what the container has. */
    private float perLine(float space) {
        return lineCount > 1 ? (space - gaps(gapCross, lineCount)) / lineCount : space;
    }

    private float measuredContribution(FlexItem item, AvailableSpace availableMain, AvailableSpace availableCross,
                                       FloatSize innerSize) {
        AvailableSpace crossSpace = availableCross;
        if (crossSpace.isDefinite()) {
            float space = Math.max(0f, perLine(or(nodeInnerCross, crossSpace.getValue())) - item.marginCross());
            crossSpace = AvailableSpace.definite(clamp(space, item.minCross, item.maxCross));
        }
        float minCrossSide = item.minCross, maxCrossSide = item.maxCross;
        if (!isNaN(item.aspectRatio)) {
            minCrossSide = or(minCrossSide, transfer(item, item.minMain, false));
            maxCrossSide = or(maxCrossSide, transfer(item, item.maxMain, false));
        }
        float knownCross = clamp(item.sizeCross, minCrossSide, maxCrossSide);
        if (item.alignSelf == AlignItems.STRETCH && isNaN(knownCross) && crossSpace.isDefinite()) {
            knownCross = crossSpace.getValue();
        }
        float measured = measureMain(item, size(NaN, knownCross), innerSize, size(availableMain, crossSpace));
        if (!isNaN(item.aspectRatio) && !isNaN(knownCross)) {
            measured = Math.max(measured, transfer(item, knownCross, true));
        }
        float inner = isRow ? measured : Math.max(measured, item.basis);
        return clamp(inner + item.marginMain(), item.minMain, item.maxMain);
    }

    private void resolveFlexibleLengths(FlexLine line) {
        float totalGap = gaps(gapMain, line.items.size());
        float used = totalGap;
        for (FlexItem item : line.items) {
            used += item.hypotheticalOuterMain;
        }
        boolean growing = used < or(nodeInnerMain, 0f);
        boolean shrinking = used > or(nodeInnerMain, 0f);
        boolean exact = !growing && !shrinking;

        for (FlexItem item : line.items) {
            float target = item.hypotheticalInnerMain;
            item.targetMain = target;
            item.frozen = exact || (item.grow == 0f && item.shrink == 0f)
                || (growing && item.basis > item.hypotheticalInnerMain)
                || (shrinking && item.basis < item.hypotheticalInnerMain);
            if (item.frozen) item.outerTargetMain = target + item.marginMain();
        }
        if (exact) return;

        float initialFree = or(sub(nodeInnerMain, totalGap + spaceUsed(line)), 0f);
        while (true) {
            boolean allFrozen = true;
            float sumGrow = 0f, sumShrink = 0f;
            for (FlexItem item : line.items) {
                if (item.frozen) continue;
                allFrozen = false;
                sumGrow += item.grow;
                sumShrink += item.shrink;
            }
            if (allFrozen) return;

            float usedNow = totalGap + spaceUsed(line);
            float free;
            if (growing && sumGrow < 1f) {
                free = atMost(initialFree * sumGrow, sub(nodeInnerMain, usedNow));
            } else if (shrinking && sumShrink < 1f) {
                free = atLeast(initialFree * sumShrink, sub(nodeInnerMain, usedNow));
            } else {
                free = or(sub(nodeInnerMain, usedNow), used - usedNow);
            }

            if (Float.isFinite(free) && free != 0f) {
                if (growing && sumGrow > 0f) {
                    for (FlexItem item : line.items) {
                        if (!item.frozen) item.targetMain = item.basis + free * (item.grow / sumGrow);
                    }
                } else if (shrinking && sumShrink > 0f) {
                    float sumScaled = 0f;
                    for (FlexItem item : line.items) {
                        if (!item.frozen) sumScaled += item.innerBasis * item.shrink;
                    }
                    if (sumScaled > 0f) {
                        for (FlexItem item : line.items) {
                            if (!item.frozen) item.targetMain = item.basis + free * (item.innerBasis * item.shrink / sumScaled);
                        }
                    }
                }
            }

            float totalViolation = 0f;
            for (FlexItem item : line.items) {
                if (item.frozen) continue;
                float clamped = Math.max(0f, clamp(item.targetMain, item.resolvedMinMain, item.maxMain));
                item.violation = clamped - item.targetMain;
                item.targetMain = clamped;
                item.outerTargetMain = clamped + item.marginMain();
                totalViolation += item.violation;
            }
            for (FlexItem item : line.items) {
                if (item.frozen) continue;
                item.frozen = totalViolation > 0f ? item.violation > 0f
                    : totalViolation >= 0f || item.violation < 0f;
            }
        }
    }

    private static float spaceUsed(FlexLine line) {
        float used = 0f;
        for (FlexItem item : line.items) {
            used += item.frozen ? item.outerTargetMain : item.basis + item.marginMain();
        }
        return used;
    }

    // ---------------------------------------------------------------- the cross axis

    private void determineHypotheticalCrossSizes(FlexLine line, AvailableSpace availableCross) {
        boolean lineCrossIsKnown = !isWrap && !isNaN(nodeOuterCross);
        for (FlexItem item : line.items) {
            TaffyDimension crossStyle = crossStyle(item);
            if (lineCrossIsKnown && isStretched(item, crossStyle) && !inBaselineAlignment(item)) continue;

            float minSide = item.minCross, maxSide = item.maxCross;
            if (!isNaN(item.aspectRatio)) {
                minSide = or(minSide, transfer(item, item.minMain, false));
                maxSide = or(maxSide, transfer(item, item.maxMain, false));
            }
            float cross = atLeast(clamp(item.sizeCross, minSide, maxSide), item.pbCross);

            AvailableSpace crossSpace = availableCross;
            if (crossSpace.isDefinite()) {
                float space = Math.max(0f, perLine(crossSpace.getValue()) - item.marginCross());
                crossSpace = AvailableSpace.definite(Math.max(clamp(space, minSide, maxSide), item.pbCross));
            }
            if (isKeyword(crossStyle)) {
                float stretch = atLeast(sub(perLine(nodeInnerCross), item.marginCross()), 0f);
                if (crossStyle.isStretch()) {
                    if (!isNaN(stretch)) cross = atLeast(clamp(stretch, item.minCross, item.maxCross), item.pbCross);
                } else {
                    AvailableSpace keyword = keywordSpace(crossStyle, stretch);
                    if (keyword != null) crossSpace = keyword;
                }
            }

            if (isNaN(cross)) {
                AvailableSpace mainSpace = AvailableSpace.definite(Math.max(0f, containerMain - item.marginMain()));
                LayoutOutput output = layoutComputer.computeChildLayout(item.node, new LayoutInput(
                    RunMode.COMPUTE_SIZE, SizingMode.CONTENT_SIZE,
                    isRow ? RequestedAxis.VERTICAL : RequestedAxis.HORIZONTAL,
                    size(item.targetMain, NaN), size(nodeInnerMain, nodeInnerCross), size(mainSpace, crossSpace),
                    TaffyLine.FALSE, itemHeightIsDefinite(item)));
                float measured = isRow ? output.size().height : output.size().width;
                cross = Math.max(clamp(measured, minSide, maxSide), item.pbCross);
            }
            item.hypotheticalInnerCross = cross;
            item.hypotheticalOuterCross = cross + item.marginCross();
        }
    }

    private void calculateBaselines(List<FlexLine> lines, AvailableSpace availableMain, AvailableSpace availableCross,
                                    float knownWidth, float knownHeight) {
        if (!isRow) {
            // CrystalGUI: a column item's baseline is its own left border edge, so the group lines those up, as Chrome
            if (!web) return;
            for (FlexLine line : lines) {
                for (FlexItem item : line.items) {
                    boolean last = inLastBaselineAlignment(item);
                    if (!last && !inBaselineAlignment(item)) continue;
                    // A vertical item's baselines run along this axis, one set from where its lines start and the other
                    // from where they end
                    Boolean startsRight = item.style.blockStartsRight;
                    if (startsRight == null) {
                        if (!last) item.baseline = item.marginCrossStart;
                        continue;
                    }
                    item.columnSide = startsRight != last ? 1 : -1;
                    float own = last ? item.style.lastBlockBaseline : item.style.blockBaseline;
                    if (isNaN(own)) own = (item.hypotheticalOuterCross - item.marginCross()) / 2f;
                    item.baseline = own + (item.columnSide > 0 ? item.marginCrossEnd : item.marginCrossStart);
                }
            }
            return;
        }
        for (FlexLine line : lines) {
            int participants = 0;
            for (FlexItem item : line.items) {
                if (inBaselineAlignment(item) || inLastBaselineAlignment(item)) participants++;
            }
            if (participants <= 1) continue;
            for (FlexItem item : line.items) {
                if (!inBaselineAlignment(item) && !inLastBaselineAlignment(item)) continue;
                AvailableSpace heightSpace = isNaN(knownHeight) ? availableCross : AvailableSpace.definite(knownHeight);
                TaffySize<AvailableSpace> space = new TaffySize<>(
                    AvailableSpace.definite(Math.max(0f, containerMain - item.marginMain())),
                    heightSpace.isDefinite()
                        ? AvailableSpace.definite(Math.max(0f, heightSpace.getValue() - item.marginCross()))
                        : heightSpace);
                LayoutOutput output = layoutComputer.computeChildLayout(item.node, new LayoutInput(
                    RunMode.PERFORM_LAYOUT, SizingMode.CONTENT_SIZE, RequestedAxis.BOTH,
                    size(item.targetMain, item.hypotheticalInnerCross), size(nodeInnerMain, nodeInnerCross), space,
                    TaffyLine.FALSE, itemHeightIsDefinite(item)));
                if (inBaselineAlignment(item)) {
                    item.baseline = firstBaseline(output, item) + item.marginCrossStart;
                } else {
                    item.last = output.size().height - lastBaseline(output, item) + item.marginCrossEnd;
                }
            }
        }
    }

    /** An item's first baseline, its bottom where it has none. A scroll container's stays inside its box. */
    private static float firstBaseline(LayoutOutput output, FlexItem item) {
        return baselineIn(output.firstBaselines(), output.size().height, item);
    }

    private static float lastBaseline(LayoutOutput output, FlexItem item) {
        return baselineIn(output.lastBaselines(), output.size().height, item);
    }

    private static float baselineIn(FloatPoint baselines, float height, FlexItem item) {
        TaffyPoint<Overflow> overflow = item.overflow;
        float baseline = or(baselines != null ? baselines.y : NaN, item.centralBaseline ? height / 2f : height);
        return overflow.y.isScrollContainer() ? Math.max(0f, Math.min(baseline, height)) : baseline;
    }

    private void calculateLineCrossSizes(List<FlexLine> lines) {
        if (!isWrap && !isNaN(nodeOuterCross)) {
            float cross = sub(nodeOuterCross, insetCross());
            lines.get(0).crossSize = or(atLeast(cross, 0f), 0f);
            return;
        }
        for (FlexLine line : lines) {
            float maxBaseline = 0f, maxRight = 0f;
            for (FlexItem item : line.items) {
                if (item.columnSide > 0) maxRight = Math.max(maxRight, item.baseline);
                else maxBaseline = Math.max(maxBaseline, item.baseline);
            }
            float cross = 0f;
            float maxLast = 0f;
            for (FlexItem item : line.items) {
                if (inLastBaselineAlignment(item)) maxLast = Math.max(maxLast, item.last);
            }
            for (FlexItem item : line.items) {
                cross = Math.max(cross, item.columnSide != 0
                    ? (item.columnSide > 0 ? maxRight : maxBaseline) - item.baseline + item.hypotheticalOuterCross
                    : inBaselineAlignment(item)
                    ? maxBaseline - item.baseline + item.hypotheticalOuterCross
                    : inLastBaselineAlignment(item)
                    ? maxLast - item.last + item.hypotheticalOuterCross
                    : item.hypotheticalOuterCross);
            }
            line.crossSize = cross;
        }
        if (!isWrap) {
            FlexLine line = lines.get(0);
            line.crossSize = clamp(line.crossSize, sub(minCross, insetCross()), sub(maxCross, insetCross()));
        }
    }

    /** {@code align-content: stretch}. */
    private void stretchLines(List<FlexLine> lines) {
        if (alignContent != AlignContent.STRETCH) return;
        float minInner = clamp(or(nodeOuterCross, minCross), minCross, maxCross);
        minInner = or(atLeast(sub(minInner, insetCross()), 0f), 0f);
        float total = gaps(gapCross, lines.size());
        for (FlexLine line : lines) {
            total += line.crossSize;
        }
        if (total < minInner) {
            float addition = (minInner - total) / lines.size();
            for (FlexLine line : lines) {
                line.crossSize += addition;
            }
        }
    }

    private void determineUsedCrossSizes(List<FlexLine> lines) {
        for (FlexLine line : lines) {
            for (FlexItem item : line.items) {
                if (isStretched(item, crossStyle(item))) {
                    // A max set on this axis alone: one carried over by aspect-ratio doesn't hold a stretched item
                    TaffyDimension maxStyle = isRow ? item.style.getMaxSize().height : item.style.getMaxSize().width;
                    float max = maxStyle.maybeResolve(nodeInnerCross);
                    if (!isNaN(max) && item.style.getBoxSizing() == BoxSizing.CONTENT_BOX) max += item.pbCross;
                    item.targetCross = clamp(Math.max(0f, line.crossSize - item.marginCross()),
                        item.minCross, isKeyword(maxStyle) ? item.maxCross : max);
                } else if (!isRow && !isWrap && isNaN(nodeInnerCross) && item.style.getSize().width.isPercent()) {
                    // CrystalGUI: a percentage of a width the content decides resolves against that width, as in Chrome
                    float width = item.style.getSize().width.maybeResolve(line.crossSize);
                    if (item.style.getBoxSizing() == BoxSizing.CONTENT_BOX) width += item.pbCross;
                    item.targetCross = clamp(width, item.minCross, item.maxCross);
                } else {
                    item.targetCross = item.hypotheticalInnerCross;
                }
                item.outerTargetCross = item.targetCross + item.marginCross();
            }
        }
    }

    /** Auto margins, then {@code justify-content}. */
    private void distributeFreeSpace(List<FlexLine> lines) {
        for (FlexLine line : lines) {
            int count = line.items.size();
            float free = innerMain - gaps(gapMain, count);
            int autoMargins = 0;
            for (FlexItem item : line.items) {
                free -= item.outerTargetMain;
                if (item.autoMainStart) autoMargins++;
                if (item.autoMainEnd) autoMargins++;
            }
            if (free > 0f && autoMargins > 0) {
                float margin = free / autoMargins;
                for (FlexItem item : line.items) {
                    if (item.autoMainStart) item.marginMainStart = margin;
                    if (item.autoMainEnd) item.marginMainEnd = margin;
                }
                free = 0f;
            }
            AlignContent mode = fallback(free, count, justifyContent, justifySafe);
            for (int i = 0; i < count; i++) {
                FlexItem item = line.items.get(isReverse ? count - 1 - i : i);
                item.offsetMain = alignmentOffset(free, count, gapMain, mode, isReverse, i == 0);
            }
        }
    }

    /** Auto margins across the line, and {@code align-self} for the items without them. */
    private void resolveCrossAlignment(List<FlexLine> lines) {
        for (FlexLine line : lines) {
            float maxBaseline = 0f, maxBelowBaseline = 0f, maxLast = 0f, maxRight = 0f;
            for (FlexItem item : line.items) {
                if (inLastBaselineAlignment(item)) maxLast = Math.max(maxLast, item.last);
                if (item.columnSide > 0) {
                    maxRight = Math.max(maxRight, item.baseline);
                    continue;
                }
                maxBaseline = Math.max(maxBaseline, item.baseline);
                if (inBaselineAlignment(item)) {
                    maxBelowBaseline = Math.max(maxBelowBaseline, item.outerTargetCross - item.baseline);
                }
            }
            for (FlexItem item : line.items) {
                float free = line.crossSize - item.outerTargetCross;
                if (free < 0f && (item.autoCrossStart || item.autoCrossEnd)) {
                    // CrystalGUI: too big for its line, it starts at the start side, whichever margin is auto, and the
                    // far side takes the overflow. A right-to-left column starts on the right
                    if (!isRow && rtl) item.marginCrossStart += free;
                    else if (!item.autoCrossStart) item.marginCrossEnd = free;
                } else if (item.autoCrossStart && item.autoCrossEnd) {
                    item.marginCrossStart = free / 2f;
                    item.marginCrossEnd = free / 2f;
                } else if (item.autoCrossStart) {
                    item.marginCrossStart = free;
                } else if (item.autoCrossEnd) {
                    item.marginCrossEnd = free;
                } else if (item.columnSide != 0) {
                    item.offsetCross = item.columnSide > 0 ? free - (maxRight - item.baseline) : maxBaseline - item.baseline;
                } else {
                    item.offsetCross = crossOffset(item, free, maxBaseline, maxBelowBaseline, maxLast);
                }
            }
        }
    }

    private float crossOffset(FlexItem item, float free, float maxBaseline, float maxBelowBaseline, float maxLast) {
        boolean reversed = !isRow && rtl;
        // CrystalGUI: a safe alignment that would overflow is the start
        return switch (item.alignSafe && free < 0f ? AlignItems.START : item.alignSelf) {
            case START -> reversed ? free : 0f;
            case END -> reversed ? 0f : free;
            case FLEX_END -> isWrapReverse ^ reversed ? 0f : free;
            case CENTER -> free / 2f;
            // wrap-reverse puts the group of baselines against the line's far edge, and so does a right-to-left column,
            // whose start that is
            case BASELINE -> isWrapReverse ^ (reversed && !isWrap)
                    ? free + item.outerTargetCross - maxBelowBaseline - item.baseline
                    : maxBaseline - item.baseline;
            // the line's far edge, less what the deepest of the group needs under its baseline
            case LAST_BASELINE -> !isRow ? (reversed ? 0f : free) : free - (maxLast - item.last);
            default -> isWrapReverse ^ reversed ? free : 0f;
        };
    }

    private float determineContainerCrossSize(List<FlexLine> lines) {
        float total = 0f;
        for (FlexLine line : lines) {
            total += line.crossSize;
        }
        float inset = insetCross();
        float gutterCross = gutterCross();
        // CrystalGUI: a size that was given stands. Clamping it again lets a max carried over by aspect-ratio
        // cut down a stretched item
        float outer = isNaN(nodeOuterCross) ? clamp(total + gaps(gapCross, lines.size()) + inset, minCross, maxCross) : nodeOuterCross;
        containerCross = Math.max(outer, inset - gutterCross);
        innerCross = Math.max(containerCross - inset, 0f);
        return total;
    }

    private void alignLines(List<FlexLine> lines, float totalLineCross) {
        int count = lines.size();
        float free = innerCross - totalLineCross - gaps(gapCross, count);
        AlignContent mode = fallback(free, count, alignContent, alignContentSafe);
        for (int i = 0; i < count; i++) {
            FlexLine line = lines.get(isWrapReverse ? count - 1 - i : i);
            line.offsetCross = alignmentOffset(free, count, gapCross, mode, isWrapReverse, i == 0);
        }
    }

    // ---------------------------------------------------------------- final layout

    /** Lays each item out where it goes, and returns the container's first baseline, NaN with no items. */
    private float performFinalLayout(List<FlexLine> lines, FloatSize containerSize) {
        boolean rtlRow = isRow && rtl;
        boolean rtlColumn = !isRow && rtl;
        float crossCursor = rtlColumn ? containerSize.width - insetRight : (isRow ? insetTop : insetLeft);
        FloatSize innerSize = size(nodeInnerMain, nodeInnerCross);

        for (int l = 0; l < lines.size(); l++) {
            FlexLine line = lines.get(isWrapReverse ? lines.size() - 1 - l : l);
            float mainCursor = rtlRow ? containerSize.width - insetRight : (isRow ? insetLeft : insetTop);
            if (rtlColumn) crossCursor -= line.offsetCross + line.crossSize;
            float lineOffset = rtlColumn ? 0f : line.offsetCross;

            int count = line.items.size();
            for (int i = 0; i < count; i++) {
                FlexItem item = line.items.get(isReverse ? count - 1 - i : i);
                TaffySize<AvailableSpace> space = size(
                    AvailableSpace.definite(Math.max(0f, containerMain - item.marginMain())),
                    AvailableSpace.definite(Math.max(0f, containerCross - item.marginCross())));
                LayoutOutput output = layoutComputer.computeChildLayout(item.node, new LayoutInput(
                    RunMode.PERFORM_LAYOUT, SizingMode.CONTENT_SIZE, RequestedAxis.BOTH,
                    size(item.targetMain, item.targetCross), innerSize, space, TaffyLine.FALSE, itemHeightIsDefinite(item)));
                FloatSize actual = output.size();
                float actualMain = isRow ? actual.width : actual.height;

                float main = rtlRow
                    ? mainCursor - item.offsetMain - item.marginMainEnd - item.insetMain - actualMain
                    : mainCursor + item.offsetMain + item.marginMainStart + item.insetMain;
                float cross = crossCursor + item.offsetCross + lineOffset + item.marginCrossStart + item.insetCross;

                float baselineFrom = isRow
                    ? crossCursor + item.offsetCross + lineOffset + item.marginCrossStart
                    : mainCursor + item.offsetMain + item.marginMainStart;
                item.baseline = baselineFrom + firstBaseline(output, item);
                item.last = baselineFrom + lastBaseline(output, item);

                float scrollbar = item.style.getScrollbarWidth();
                FloatRect margin = isRow
                    ? new FloatRect(item.marginMainStart, item.marginMainEnd, item.marginCrossStart, item.marginCrossEnd)
                    : new FloatRect(item.marginCrossStart, item.marginCrossEnd, item.marginMainStart, item.marginMainEnd);
                tree.setInsetBasis(item.node, item.insetBasis);
                tree.setUnroundedLayout(item.node, new Layout(
                    item.order,
                    isRow ? new FloatPoint(main, cross) : new FloatPoint(cross, main),
                    actual,
                    output.contentSize() != null ? output.contentSize() : actual,
                    new FloatSize(item.overflow.y == Overflow.SCROLL ? scrollbar : 0f,
                        item.overflow.x == Overflow.SCROLL ? scrollbar : 0f),
                    item.border,
                    item.padding,
                    margin));

                float advance = item.offsetMain + item.marginMain() + actualMain;
                mainCursor += rtlRow ? -advance : advance;
            }
            if (!rtlColumn) crossCursor += line.offsetCross + line.crossSize;
        }

        lastBaselineOfContainer = lastOf(lines);
        if (lines.isEmpty()) return NaN;
        FlexLine first = lines.get(isWrapReverse ? lines.size() - 1 : 0);
        if (first.items.isEmpty()) return NaN;
        if (!isRow) return first.items.get(isReverse ? first.items.size() - 1 : 0).baseline;
        for (FlexItem item : first.items) {
            if (inBaselineAlignment(item)) return item.baseline;
        }
        // CrystalGUI: a line with only a last-baseline group takes its baseline from that, as Chrome
        for (FlexItem item : first.items) {
            if (web && inLastBaselineAlignment(item)) return item.baseline;
        }
        // CrystalGUI: Chrome takes the item at the line's visual start, which in row-reverse is its last
        return first.items.get(web && isReverse ? first.items.size() - 1 : 0).baseline;
    }

    /** The last line's: an item sharing its last baseline there, or else the line's last item. */
    private float lastOf(List<FlexLine> lines) {
        if (lines.isEmpty()) return NaN;
        List<FlexItem> items = lines.get(isWrapReverse ? 0 : lines.size() - 1).items;
        if (items.isEmpty()) return NaN;
        if (!isRow) return items.get(isReverse ? 0 : items.size() - 1).last;
        for (FlexItem item : items) {
            if (inLastBaselineAlignment(item)) return item.last;
        }
        // CrystalGUI: and the last baseline from a first-baseline group where there is no other
        for (FlexItem item : items) {
            if (web && inBaselineAlignment(item)) return item.last;
        }
        return items.get(web && isReverse ? 0 : items.size() - 1).last;
    }

    private void layoutHiddenChildren(NodeId node) {
        List<NodeId> children = tree.getChildren(node);
        for (int order = 0; order < children.size(); order++) {
            NodeId child = children.get(order);
            if (tree.getStyle(child).getBoxGenerationMode() != BoxGenerationMode.NONE) continue;
            tree.setUnroundedLayout(child, Layout.withOrder(order));
            layoutComputer.performChildLayout(child, FloatSize.none(), FloatSize.none(), TaffySize.maxContent(),
                SizingMode.CONTENT_SIZE, TaffyLine.FALSE);
        }
    }

    private FloatSize contentSize(NodeId node) {
        FloatSize content = FloatSize.zero();
        for (NodeId child : tree.getChildren(node)) {
            TaffyStyle style = tree.getStyle(child);
            if (style.getBoxGenerationMode() == BoxGenerationMode.NONE) continue;
            Layout layout = tree.getUnroundedLayout(child);
            if (layout == null) continue;
            FloatSize inside = layout.contentSize() != null ? layout.contentSize() : layout.size();
            content = ContentSizeUtil.max(content, ContentSizeUtil.computeContentSizeContribution(
                layout.location(), layout.size(), inside, style.getOverflow()));
        }
        return content;
    }

    // ---------------------------------------------------------------- absolute children

    /** Where a child with no insets on an axis would go: an edge of the content box, or its middle. */
    private enum Edge { START, END, CENTER }

    /** One axis of CSS's absolute positioning, within the containing block (our padding box). */
    private static final class Axis {
        float block;                  // the containing block's size
        float insetStart, insetEnd;   // NaN for auto
        float marginStart, marginEnd; // NaN for auto
        float areaStart, areaEnd;     // the static position's rectangle
        Edge staticEdge, safeEdge;   // where a safe static position that overflows goes; null if not safe
        AlignItems alignment;         // null for normal
        boolean inline, reversed, scrolls, safe;
        float imcbStart, imcbEnd;

        /** The inset-modified containing block. */
        void resolveImcb() {
            boolean weakerIsStart = false;
            if (!isNaN(insetStart) && !isNaN(insetEnd)) {
                imcbStart = insetStart;
                imcbEnd = block - insetEnd;
                weakerIsStart = reversed;
            } else if (!isNaN(insetStart)) {
                imcbStart = insetStart;
                imcbEnd = block;
            } else if (!isNaN(insetEnd)) {
                imcbStart = 0f;
                imcbEnd = block - insetEnd;
                weakerIsStart = true;
            } else {
                if (staticEdge == Edge.START) {
                    imcbStart = areaStart;
                    imcbEnd = block;
                } else if (staticEdge == Edge.END) {
                    imcbStart = 0f;
                    imcbEnd = areaEnd;
                } else {
                    float center = (areaStart + areaEnd) / 2f;
                    if (Math.abs(center) <= Math.abs(block - center)) {
                        imcbStart = 0f;
                        imcbEnd = 2f * center;
                    } else {
                        imcbStart = block - 2f * (block - center);
                        imcbEnd = block;
                    }
                }
                weakerIsStart = reversed;
            }
            if (imcbEnd < imcbStart) {
                if (weakerIsStart) imcbStart = imcbEnd;
                else imcbEnd = imcbStart;
            }
        }

        float stretchFit() {
            return Math.max(0f, imcbEnd - imcbStart - or(marginStart, 0f) - or(marginEnd, 0f));
        }

        boolean stretches(boolean replaced) {
            return !isNaN(insetStart) && !isNaN(insetEnd)
                && (alignment == AlignItems.STRETCH || (alignment == null && !replaced));
        }

        /** The used start and end margins of a box of this size, into {@code out}. */
        void margins(float size, float[] out) {
            out[0] = or(marginStart, 0f);
            out[1] = or(marginEnd, 0f);
            if (isNaN(insetStart) || isNaN(insetEnd)) return;
            float free = imcbEnd - imcbStart - size;
            if (isNaN(marginStart) && isNaN(marginEnd)) {
                if (free < 0f && inline) {
                    out[0] = reversed ? free : 0f;
                    out[1] = reversed ? 0f : free;
                } else {
                    out[0] = free / 2f;
                    out[1] = free / 2f;
                }
            } else if (isNaN(marginStart)) {
                out[0] = free - marginEnd;
            } else if (isNaN(marginEnd)) {
                out[1] = free - marginStart;
            }
        }

        /** Where the border box starts. */
        float position(float size, float[] margin) {
            if (isNaN(insetStart) && isNaN(insetEnd)) {
                float box = size + margin[0] + margin[1];
                Edge to = safeEdge != null && box > areaEnd - areaStart ? safeEdge : staticEdge;
                return align(areaStart, areaEnd, box, to) + margin[0];
            }
            if (isNaN(insetEnd)) return imcbStart + margin[0];
            if (isNaN(insetStart)) return imcbEnd - size - margin[1];
            if (isNaN(marginStart) || isNaN(marginEnd)) return imcbStart + margin[0];

            float marginBox = size + margin[0] + margin[1];
            Edge edge = edge();
            if (safe && marginBox > imcbEnd - imcbStart) edge = reversed ? Edge.END : Edge.START;
            if (marginBox <= imcbEnd - imcbStart || alignment == null || safe) {
                return align(imcbStart, imcbEnd, marginBox, edge) + margin[0];
            }
            // Too big: kept within the containing block where it can be
            float limitStart = Math.min(imcbStart, 0f);
            float limitEnd = Math.max(imcbEnd, block);
            if (scrolls) {
                if (reversed) limitStart = Float.NEGATIVE_INFINITY;
                else limitEnd = Float.POSITIVE_INFINITY;
            }
            float start;
            if (marginBox <= limitEnd - limitStart) {
                start = Math.max(Math.min(align(imcbStart, imcbEnd, marginBox, edge), limitEnd - marginBox), limitStart);
            } else {
                start = align(limitStart, limitEnd, marginBox, reversed ? Edge.END : Edge.START);
            }
            return start + margin[0];
        }

        private Edge edge() {
            if (alignment == AlignItems.CENTER) return Edge.CENTER;
            boolean atEnd = alignment == AlignItems.END || alignment == AlignItems.FLEX_END;
            return atEnd != reversed ? Edge.END : Edge.START;
        }

        private static float align(float start, float end, float size, Edge edge) {
            return switch (edge) {
                case START -> start;
                case END -> end - size;
                case CENTER -> (start + end - size) / 2f;
            };
        }
    }

    private void layoutAbsoluteChildren(NodeId node, FloatSize containerSize) {
        List<NodeId> children = tree.getChildren(node);
        for (int order = 0; order < children.size(); order++) {
            NodeId child = children.get(order);
            TaffyStyle style = tree.getStyle(child);
            if (style.getPosition() != TaffyPosition.ABSOLUTE || style.getBoxGenerationMode() == BoxGenerationMode.NONE) {
                continue;
            }
            layoutAbsoluteChild(node, child, order, style, containerSize);
        }
    }

    private void layoutAbsoluteChild(NodeId node, NodeId child, int order, TaffyStyle style, FloatSize containerSize) {
        float areaWidth = containerSize.width - paddingBoxLeft - paddingBoxRight;
        float areaHeight = containerSize.height - paddingBoxTop - paddingBoxBottom;
        FloatSize area = new FloatSize(areaWidth, areaHeight);

        float aspectRatio = style.getAspectRatio();
        FloatRect padding = Resolve.resolveRectOrZero(style.getPadding(), areaWidth);
        FloatRect itemBorder = Resolve.resolveRectOrZero(style.getBorder(), areaWidth);
        float pbWidth = padding.left + padding.right + itemBorder.left + itemBorder.right;
        float pbHeight = padding.top + padding.bottom + itemBorder.top + itemBorder.bottom;
        FloatSize adjustment = style.getBoxSizing() == BoxSizing.CONTENT_BOX
            ? new FloatSize(pbWidth, pbHeight) : FloatSize.ZERO;

        FloatSize sizeStyle = borderBox(Resolve.maybeResolveSize(style.getSize(), area), aspectRatio, adjustment);
        FloatSize min = borderBox(Resolve.maybeResolveSize(style.getMinSize(), area), aspectRatio, adjustment);
        FloatSize max = borderBox(Resolve.maybeResolveSize(style.getMaxSize(), area), aspectRatio, adjustment);
        float minWidth = Math.max(or(min.width, pbWidth), pbWidth);
        float minHeight = Math.max(or(min.height, pbHeight), pbHeight);
        float width = clamp(sizeStyle.width, minWidth, max.width);
        float height = clamp(sizeStyle.height, minHeight, max.height);

        Axis x = new Axis();
        Axis y = new Axis();
        x.block = areaWidth;
        y.block = areaHeight;
        TaffyRect<LengthPercentageAuto> inset = style.getInset();
        x.insetStart = inset.left.maybeResolve(areaWidth);
        x.insetEnd = inset.right.maybeResolve(areaWidth);
        y.insetStart = inset.top.maybeResolve(areaHeight);
        y.insetEnd = inset.bottom.maybeResolve(areaHeight);
        TaffyRect<LengthPercentageAuto> margin = style.getMargin();
        x.marginStart = margin.left.maybeResolve(areaWidth);
        x.marginEnd = margin.right.maybeResolve(areaWidth);
        y.marginStart = margin.top.maybeResolve(areaWidth);
        y.marginEnd = margin.bottom.maybeResolve(areaWidth);
        x.areaStart = insetLeft - paddingBoxLeft;
        x.areaEnd = containerSize.width - insetRight - paddingBoxLeft;
        y.areaStart = insetTop - paddingBoxTop;
        y.areaEnd = containerSize.height - insetBottom - paddingBoxTop;
        AlignItems justifySelf = or(style.justifySelf, null);
        AlignItems alignSelf = or(style.getAlignSelf(), null);
        x.safe = justifySelf != null && justifySelf.isSafe();
        y.safe = alignSelf != null && alignSelf.isSafe();
        x.alignment = justifySelf == null ? null : outOfFlow(justifySelf.resolved(opposes(child, true)));
        y.alignment = alignSelf == null ? null : outOfFlow(alignSelf.resolved(false));
        x.inline = true;
        x.reversed = rtl;
        TaffyPoint<Overflow> containerOverflow = tree.getStyle(node).getOverflow();
        x.scrolls = containerOverflow.x.isScrollContainer();
        y.scrolls = containerOverflow.y.isScrollContainer();
        (isRow ? x : y).staticEdge = mainStaticEdge();
        AlignItems staticAlign = or(style.getAlignSelf(), alignItems);
        Axis cross = isRow ? y : x;
        cross.staticEdge = crossStaticEdge(outOfFlow(staticAlign.resolved(opposes(child, !isRow))));
        if (staticAlign.isSafe()) cross.safeEdge = crossStaticEdge(AlignItems.START);
        x.resolveImcb();
        y.resolveImcb();

        // Width and height keywords
        TaffyDimension widthStyle = style.getSize().width;
        TaffyDimension heightStyle = style.getSize().height;
        float fillWidth = Math.max(0f, areaWidth - or(x.insetStart, 0f) - or(x.insetEnd, 0f)
            - or(x.marginStart, 0f) - or(x.marginEnd, 0f));
        float fillHeight = Math.max(0f, areaHeight - or(y.insetStart, 0f) - or(y.insetEnd, 0f)
            - or(y.marginStart, 0f) - or(y.marginEnd, 0f));
        boolean heightIsMeasured = false;
        if (isKeyword(widthStyle) || isKeyword(heightStyle)) {
            if (isNaN(width) && isKeyword(widthStyle)) {
                width = widthStyle.isStretch() ? fillWidth
                    : measure(child, width, height, area, keywordSpace(widthStyle, fillWidth),
                        AvailableSpace.definite(fillHeight)).width;
            }
            if (isNaN(height) && isKeyword(heightStyle)) {
                heightIsMeasured = !heightStyle.isStretch();
                height = heightStyle.isStretch() ? fillHeight
                    : measure(child, width, height, area, AvailableSpace.definite(or(width, fillWidth)),
                        keywordSpace(heightStyle, fillHeight)).height;
            }
            width = clamp(or(width, height * aspectRatio), minWidth, max.width);
            height = clamp(or(height, width / aspectRatio), minHeight, max.height);
        }

        MeasureFunc measureFunc = tree.getMeasureFunc(child);
        boolean replaced = measureFunc != null && measureFunc.replaced();
        boolean stretchWidth = isNaN(width) && x.stretches(replaced);
        boolean stretchHeight = isNaN(height) && y.stretches(replaced);
        boolean bothSaidStretch = x.alignment == AlignItems.STRETCH && y.alignment == AlignItems.STRETCH;
        float stretchRatio = stretchWidth && stretchHeight && bothSaidStretch ? NaN : aspectRatio;
        if (stretchWidth) {
            width = x.stretchFit();
            height = clamp(or(height, width / stretchRatio), minHeight, max.height);
            width = clamp(width, minWidth, max.width);
        }
        if (isNaN(height) && stretchHeight) {
            height = y.stretchFit();
            width = clamp(or(width, height * stretchRatio), minWidth, max.width);
            height = clamp(height, minHeight, max.height);
        }

        float finalWidth = width, finalHeight = height;
        if (isNaN(width) || isNaN(height)) {
            // Shrink to fit is an intrinsic measurement: a definite size tells the subtree its size is decided, and a
            // descendant's min-width: 100% then becomes the answer. Only an axis that overruns is measured against the room
            float boundWidth = clamp(x.stretchFit(), minWidth, max.width);
            float boundHeight = clamp(y.stretchFit(), minHeight, max.height);
            AvailableSpace spaceWidth = isNaN(width) ? AvailableSpace.maxContent() : AvailableSpace.definite(width);
            AvailableSpace spaceHeight = isNaN(height) ? AvailableSpace.maxContent() : AvailableSpace.definite(height);
            FloatSize measured = measure(child, width, height, area, spaceWidth, spaceHeight);
            boolean overrunsWidth = isNaN(width) && measured.width > boundWidth;
            boolean overrunsHeight = isNaN(height) && measured.height > boundHeight;
            if (overrunsWidth || overrunsHeight) {
                measured = measure(child, width, height, area,
                    overrunsWidth ? AvailableSpace.definite(boundWidth) : spaceWidth,
                    overrunsHeight ? AvailableSpace.definite(boundHeight) : spaceHeight);
            }
            finalWidth = or(width, measured.width);
            finalHeight = or(height, measured.height);
            // CrystalGUI: with neither side given, a ratio takes the height from the content's width, as Chrome does
            if (isNaN(width) && isNaN(height) && !isNaN(aspectRatio)) {
                finalHeight = clamp(finalWidth, minWidth, max.width) / aspectRatio;
            }
        }
        finalWidth = clamp(finalWidth, minWidth, max.width);
        finalHeight = clamp(finalHeight, minHeight, max.height);
        // CrystalGUI: a table reads its own width and height, and can be bigger than them; only insets stretch it
        if (style.table != null) {
            FloatSize own = layoutComputer.computeChildLayout(child, new LayoutInput(
                RunMode.COMPUTE_SIZE, SizingMode.INHERENT_SIZE, RequestedAxis.BOTH,
                new FloatSize(stretchWidth || widthStyle.isStretch() ? finalWidth : NaN,
                    stretchHeight || heightStyle.isStretch() ? finalHeight : NaN), area,
                new TaffySize<>(AvailableSpace.definite(x.stretchFit()), AvailableSpace.definite(y.stretchFit())),
                TaffyLine.FALSE, false)).size();
            finalWidth = own.width;
            finalHeight = own.height;
        }

        LayoutOutput output = layoutComputer.computeChildLayout(child, new LayoutInput(
            RunMode.PERFORM_LAYOUT, SizingMode.CONTENT_SIZE, RequestedAxis.BOTH,
            new FloatSize(finalWidth, finalHeight), area,
            new TaffySize<>(AvailableSpace.definite(finalWidth), AvailableSpace.definite(finalHeight)),
            TaffyLine.FALSE, !isNaN(height) && !heightIsMeasured));

        float[] mx = new float[2];
        float[] my = new float[2];
        x.margins(finalWidth, mx);
        y.margins(finalHeight, my);
        TaffyPoint<Overflow> overflow = style.getOverflow();
        float scrollbar = style.getScrollbarWidth();
        FloatSize size = new FloatSize(finalWidth, finalHeight);
        tree.setInsetBasis(child, area);
        tree.setUnroundedLayout(child, new Layout(
            order,
            new FloatPoint(x.position(finalWidth, mx) + paddingBoxLeft, y.position(finalHeight, my) + paddingBoxTop),
            size,
            output.contentSize() != null ? output.contentSize() : size,
            new FloatSize(overflow.y == Overflow.SCROLL ? scrollbar : 0f, overflow.x == Overflow.SCROLL ? scrollbar : 0f),
            itemBorder,
            padding,
            new FloatRect(mx[0], mx[1], my[0], my[1])));
    }

    private FloatSize measure(NodeId child, float width, float height, FloatSize area,
                              AvailableSpace spaceWidth, AvailableSpace spaceHeight) {
        return layoutComputer.measureChildSize(child, new FloatSize(width, height), area,
            new TaffySize<>(spaceWidth, spaceHeight), SizingMode.CONTENT_SIZE, TaffyLine.FALSE);
    }

    private Edge mainStaticEdge() {
        boolean mainRtl = isRow && rtl;
        boolean reversed = isReverse ^ mainRtl;
        return switch (justifyContent) {
            // start and end follow the writing direction, not a reversed flex-direction
            case START -> mainRtl ? Edge.END : Edge.START;
            case END -> mainRtl ? Edge.START : Edge.END;
            case FLEX_END -> reversed ? Edge.START : Edge.END;
            case CENTER, SPACE_AROUND, SPACE_EVENLY -> Edge.CENTER;
            default -> reversed ? Edge.END : Edge.START;
        };
    }

    private Edge crossStaticEdge(AlignItems alignment) {
        boolean crossRtl = !isRow && rtl;
        boolean reversed = isWrapReverse ^ crossRtl;
        return switch (alignment) {
            case START, BASELINE -> crossRtl ? Edge.END : Edge.START;
            case END -> crossRtl ? Edge.START : Edge.END;
            case FLEX_END -> reversed ? Edge.START : Edge.END;
            case CENTER -> Edge.CENTER;
            default -> reversed ? Edge.END : Edge.START;
        };
    }

    // ---------------------------------------------------------------- alignment

    private static AlignContent fallback(float free, int count, AlignContent mode, boolean safe) {
        if (count <= 1 || free <= 0f) {
            switch (mode) {
                case STRETCH -> mode = AlignContent.FLEX_START;
                // CrystalGUI: not safe, as Chrome: in a reversed line it overflows past the far side
                case SPACE_BETWEEN -> mode = AlignContent.FLEX_START;
                case SPACE_AROUND, SPACE_EVENLY -> {
                    mode = AlignContent.CENTER;
                    safe = true;
                }
                default -> {
                }
            }
        }
        return free <= 0f && safe ? AlignContent.START : mode;
    }

    private static float alignmentOffset(float free, int count, float gap, AlignContent mode, boolean reversed,
                                         boolean first) {
        if (first) {
            return switch (mode) {
                case FLEX_START -> reversed ? free : 0f;
                case FLEX_END -> reversed ? 0f : free;
                case END -> free;
                case CENTER -> free / 2f;
                case SPACE_AROUND -> free >= 0f ? free / count / 2f : free / 2f;
                case SPACE_EVENLY -> free >= 0f ? free / (count + 1) : free / 2f;
                default -> 0f;
            };
        }
        float space = Math.max(free, 0f);
        return gap + switch (mode) {
            case SPACE_BETWEEN -> space / (count - 1);
            case SPACE_AROUND -> space / count;
            case SPACE_EVENLY -> space / (count + 1);
            default -> 0f;
        };
    }

    // ---------------------------------------------------------------- arithmetic

    private float insetMain() {
        return isRow ? insetLeft + insetRight : insetTop + insetBottom;
    }

    private float insetCross() {
        return isRow ? insetTop + insetBottom : insetLeft + insetRight;
    }

    private float gutterCross() {
        float border = isRow ? this.border.top + this.border.bottom : this.border.left + this.border.right;
        float paddingBox = isRow ? paddingBoxTop + paddingBoxBottom : paddingBoxLeft + paddingBoxRight;
        return paddingBox - border;
    }

    private FloatSize size(float main, float cross) {
        return isRow ? new FloatSize(main, cross) : new FloatSize(cross, main);
    }

    private TaffySize<AvailableSpace> size(AvailableSpace main, AvailableSpace cross) {
        return isRow ? new TaffySize<>(main, cross) : new TaffySize<>(cross, main);
    }

    private static AvailableSpace innerAvailable(float known, AvailableSpace outer, float inset) {
        if (!isNaN(known)) return AvailableSpace.definite(Math.max(0f, known - inset));
        return outer.isDefinite() ? AvailableSpace.definite(Math.max(0f, outer.getValue() - inset)) : outer;
    }

    private static boolean isKeyword(TaffyDimension dimension) {
        return dimension.isMinContent() || dimension.isMaxContent() || dimension.isFitContent() || dimension.isStretch();
    }

    /** The room to measure under for a sizing keyword; null for one that isn't measured, or can't be here. */
    private static AvailableSpace keywordSpace(TaffyDimension dimension, float stretch) {
        if (dimension.isMinContent()) return AvailableSpace.minContent();
        if (dimension.isMaxContent()) return AvailableSpace.maxContent();
        if (dimension.isFitContent() && !isNaN(stretch)) return AvailableSpace.definite(stretch);
        return null;
    }

    private static FloatSize add(FloatSize size, FloatSize addition) {
        return new FloatSize(size.width + addition.width, size.height + addition.height);
    }

    /** A resolved style size as a border box: the other axis from {@code aspect-ratio}, then padding and border. */
    private static FloatSize borderBox(FloatSize size, float aspectRatio, FloatSize adjustment) {
        return add(Resolve.maybeApplyAspectRatio(size, aspectRatio), adjustment);
    }

    /** The main side of a cross length through {@code aspect-ratio} (or back), NaN without both. */
    private float transfer(FlexItem item, float length, boolean toMain) {
        boolean toWidth = toMain == isRow;
        // CrystalGUI: the ratio is of the box that box-sizing names, as CSS has it, and every length here is the border box's
        boolean content = item.style.getBoxSizing() == BoxSizing.CONTENT_BOX;
        float from = content ? toMain ? item.pbCross : item.pbMain : 0f, to = content ? toMain ? item.pbMain : item.pbCross : 0f;
        float inside = Math.max(0f, length - from);
        return (toWidth ? inside * item.aspectRatio : inside / item.aspectRatio) + to;
    }

    private static float gaps(float gap, int count) {
        return count <= 1 ? 0f : gap * (count - 1);
    }

    private static float or(float value, float fallback) {
        return isNaN(value) ? fallback : value;
    }

    private static AlignItems or(AlignItems value, AlignItems fallback) {
        return value == null || value == AlignItems.AUTO ? fallback : value;
    }

    private static AlignContent or(AlignContent value, AlignContent fallback) {
        return value == null || value == AlignContent.AUTO ? fallback : value;
    }

    private static float atLeast(float value, float min) {
        return value < min ? min : value;
    }

    private static float atMost(float value, float max) {
        return value > max ? max : value;
    }

    /** The minimum wins, as in CSS; a NaN value or bound does nothing. */
    private static float clamp(float value, float min, float max) {
        return atLeast(atMost(value, max), min);
    }

    private static float sub(float value, float amount) {
        return value - amount;
    }
}
