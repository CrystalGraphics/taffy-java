package dev.vfyjxf.taffy.tree;

import dev.vfyjxf.taffy.util.MeasureFunc;
import dev.vfyjxf.taffy.geometry.FloatPoint;
import dev.vfyjxf.taffy.geometry.FloatRect;
import dev.vfyjxf.taffy.geometry.FloatSize;
import dev.vfyjxf.taffy.geometry.TaffyLine;
import dev.vfyjxf.taffy.geometry.TaffyPoint;
import dev.vfyjxf.taffy.geometry.TaffyRect;
import dev.vfyjxf.taffy.geometry.TaffySize;
import dev.vfyjxf.taffy.style.AlignItems;
import dev.vfyjxf.taffy.style.AlignContent;
import dev.vfyjxf.taffy.style.AvailableSpace;
import dev.vfyjxf.taffy.style.BoxGenerationMode;
import dev.vfyjxf.taffy.style.BoxSizing;
import dev.vfyjxf.taffy.style.TaffyDirection;
import dev.vfyjxf.taffy.style.LengthPercentageAuto;
import dev.vfyjxf.taffy.style.TaffyClear;
import dev.vfyjxf.taffy.style.TaffyDisplay;
import dev.vfyjxf.taffy.style.TaffyFloat;
import dev.vfyjxf.taffy.style.Overflow;
import dev.vfyjxf.taffy.style.TaffyPosition;
import dev.vfyjxf.taffy.style.TaffyStyle;
import dev.vfyjxf.taffy.style.TextAlign;
import dev.vfyjxf.taffy.util.ContentSizeUtil;
import dev.vfyjxf.taffy.util.Resolve;
import dev.vfyjxf.taffy.util.TaffyMath;

import java.util.ArrayList;
import java.util.List;

import static java.lang.Float.NaN;

/**
 * Computes block layout for nodes with display: block, floats and clearance included. Ported from Taffy's
 * {@code block.rs} (MIT); absolute children are placed here and not hoisted as upstream does.
 */
public class BlockComputer {

    private final LayoutComputer layoutComputer;

    public BlockComputer(LayoutComputer layoutComputer) {
        this.layoutComputer = layoutComputer;
    }

    /**
     * Internal data structure for block items.
     */
    private static class BlockItem {
        NodeId nodeId;
        int order;
        boolean isTable;
        boolean isInSameBfc;
        MeasureFunc lines;
        TaffyFloat floating;
        TaffyClear clear;
        TaffyStyle style;
        FloatSize size;
        FloatSize minSize;
        FloatSize maxSize;
        TaffyPoint<Overflow> overflow;
        float scrollbarWidth;
        TaffyPosition position;
        TaffyRect<LengthPercentageAuto> inset;
        TaffyRect<LengthPercentageAuto> margin;
        FloatRect padding;
        FloatRect border;
        FloatSize paddingBorderSum;
        FloatSize computedSize;
        FloatPoint staticPosition;
        boolean canBeCollapsedThrough;
        /** Held until the container's height is known, so align-content can move it. */
        Layout finalLayout;
    }

    private record InFlowLayoutResult(
        float contentHeight, CollapsibleMarginSet firstChildTopMarginSet,
        CollapsibleMarginSet lastChildBottomMarginSet
    ) {}

    /**
     * Computes block layout for a node.
     *
     * @param inherited the parent block's formatting context, null where the node starts its own
     */
    LayoutOutput compute(NodeId node, LayoutInput inputs, TaffyStyle style, BlockContext inherited) {
        TaffyTree tree = layoutComputer.getTree();
        FloatSize knownDimensions = inputs.knownDimensions();
        FloatSize parentSize = inputs.parentSize();
        TaffySize<AvailableSpace> availableSpace = inputs.availableSpace();
        RunMode runMode = inputs.runMode();
        TaffyLine<Boolean> verticalMarginsAreCollapsible = inputs.verticalMarginsAreCollapsible();

        float aspectRatio = style.getAspectRatio();
        FloatRect padding = Resolve.resolveRectOrZero(style.getPadding(), parentSize.width);
        FloatRect border = Resolve.resolveRectOrZero(style.getBorder(), parentSize.width);
        TaffyDirection direction = layoutComputer.resolveDirection(node);
        boolean isRtl = direction != null && direction.isRtl();

        // Scrollbar gutter calculation - axes are transposed
        TaffyPoint<Overflow> overflow = style.getOverflow();
        float scrollbarWidth = style.getScrollbarWidth();
        float gutterX = overflow.y == Overflow.SCROLL ? scrollbarWidth : 0f;
        float gutterY = overflow.x == Overflow.SCROLL ? scrollbarWidth : 0f;
        FloatRect scrollbarGutter = new FloatRect(isRtl ? gutterX : 0f, isRtl ? 0f : gutterX,
            style.scrollbarAtTop ? gutterY : 0f, style.scrollbarAtTop ? 0f : gutterY);

        FloatSize paddingBorderSize = new FloatSize(
            padding.left + padding.right + border.left + border.right,
            padding.top + padding.bottom + border.top + border.bottom
        );

        FloatSize boxSizingAdjustment = style.getBoxSizing() == BoxSizing.CONTENT_BOX
                                        ? paddingBorderSize
                                        : new FloatSize(0f, 0f);

        FloatSize sizeStyle = maybeAdd(Resolve.maybeApplyAspectRatio(
            Resolve.maybeResolveSize(style.getSize(), parentSize), aspectRatio), boxSizingAdjustment);
        FloatSize minSize = maybeAdd(Resolve.maybeApplyAspectRatio(
            Resolve.maybeResolveSize(style.getMinSize(), parentSize), aspectRatio), boxSizingAdjustment);
        FloatSize maxSize = maybeAdd(Resolve.maybeApplyAspectRatio(
            Resolve.maybeResolveSize(style.getMaxSize(), parentSize), aspectRatio), boxSizingAdjustment);

        FloatSize clampedStyleSize = inputs.sizingMode() == SizingMode.INHERENT_SIZE
                                     ? maybeClamp(sizeStyle, minSize, maxSize)
                                     : new FloatSize(NaN, NaN);

        // If both min and max are set and max <= min, use min
        FloatSize minMaxDefiniteSize = new FloatSize(
            (!Float.isNaN(minSize.width) && !Float.isNaN(maxSize.width) && maxSize.width <= minSize.width)
            ? minSize.width : NaN,
            (!Float.isNaN(minSize.height) && !Float.isNaN(maxSize.height) && maxSize.height <= minSize.height)
            ? minSize.height : NaN
        );

        FloatSize known = maybeMax(orChain(knownDimensions, minMaxDefiniteSize, clampedStyleSize), paddingBorderSize);

        // Short-circuit if size is known and we're only computing size
        if (runMode == RunMode.COMPUTE_SIZE && !Float.isNaN(known.width) && !Float.isNaN(known.height)) {
            return LayoutOutput.fromOuterSize(known);
        }

        boolean establishesNewBfc = establishesBfc(style);
        BlockContext context = inherited == null || establishesNewBfc ? BlockContext.root() : inherited;

        boolean relative = style.getPosition() == TaffyPosition.RELATIVE;
        boolean childrenAdjoinTop = verticalMarginsAreCollapsible.start && !establishesNewBfc && relative
                                    && padding.top == 0 && border.top == 0;
        boolean childrenAdjoinBottom = verticalMarginsAreCollapsible.end && !establishesNewBfc && relative
                                       && padding.bottom == 0 && border.bottom == 0;
        TaffyLine<Boolean> ownMarginsCollapseWithChildren =
            new TaffyLine<>(childrenAdjoinTop, childrenAdjoinBottom && Float.isNaN(sizeStyle.height));
        // CrystalGUI: a margin that can pass through this box's edge is none of what `stretch` takes it from
        topAdjoins = childrenAdjoinTop;
        bottomAdjoins = childrenAdjoinBottom;

        boolean preventsCollapsingThrough = !style.isBlock() || context.isRoot() || establishesNewBfc || !relative
                                            || padding.top > 0 || padding.bottom > 0 || border.top > 0 || border.bottom > 0;

        float insetWidth = paddingBorderSize.width + scrollbarGutter.left + scrollbarGutter.right;
        float insetHeight = paddingBorderSize.height + scrollbarGutter.top + scrollbarGutter.bottom;
        context.contentInsets(padding.left + border.left + scrollbarGutter.left,
                              padding.right + border.right + scrollbarGutter.right);

        // A height the parent holds but never made definite is no basis for a child's percentage
        float basisHeight = !inputs.heightIsDefinite() && !Float.isNaN(knownDimensions.height) ? NaN : known.height;
        // CrystalGUI: the height a ratio gives is definite, so a child's percentage is of it (css-sizing-4 aspect-ratio)
        boolean sizedByRatio = !Float.isNaN(aspectRatio) && Float.isNaN(known.height);
        if (sizedByRatio) basisHeight = ratioHeight(known.width, aspectRatio, boxSizingAdjustment, minSize, maxSize, paddingBorderSize);
        FloatSize contentBoxSize = new FloatSize(known.width - insetWidth, basisHeight - insetHeight);

        List<BlockItem> items = generateItemList(node, contentBoxSize, isRtl);

        float containerOuterWidth = known.width;
        if (Float.isNaN(containerOuterWidth)) {
            AvailableSpace availableWidth = subtractFromAvailable(availableSpace.width, insetWidth);
            float intrinsicWidth = determineContentBasedContainerWidth(items, availableWidth) + insetWidth;
            // CrystalGUI: a content size is asked for without the box's own limits, which its parent applies
            containerOuterWidth = inputs.sizingMode() == SizingMode.CONTENT_SIZE ? intrinsicWidth
                : TaffyMath.clamp(intrinsicWidth, minSize.width, maxSize.width);
            containerOuterWidth = Math.max(containerOuterWidth, !Float.isNaN(paddingBorderSize.width) ? paddingBorderSize.width : 0);
        }

        // Short-circuit if computing size and both dimensions known
        if (runMode == RunMode.COMPUTE_SIZE && !Float.isNaN(known.height)) {
            return LayoutOutput.fromOuterSize(new FloatSize(containerOuterWidth, known.height));
        }
        float ratioHeight = !sizedByRatio ? NaN
            : ratioHeight(containerOuterWidth, aspectRatio, boxSizingAdjustment, minSize, maxSize, paddingBorderSize);
        if (sizedByRatio && Float.isNaN(known.width)) {
            contentBoxSize = new FloatSize(contentBoxSize.width, ratioHeight - insetHeight);
            items = generateItemList(node, contentBoxSize, isRtl);
        }

        float resolveAgainst = Float.isNaN(parentSize.width) ? containerOuterWidth : parentSize.width;
        FloatRect resolvedPadding = Resolve.resolveRectOrZero(style.getPadding(), resolveAgainst);
        FloatRect resolvedBorder = Resolve.resolveRectOrZero(style.getBorder(), resolveAgainst);
        FloatRect contentBoxInset = new FloatRect(
            resolvedPadding.left + resolvedBorder.left + scrollbarGutter.left,
            resolvedPadding.right + resolvedBorder.right + scrollbarGutter.right,
            resolvedPadding.top + resolvedBorder.top + scrollbarGutter.top,
            resolvedPadding.bottom + resolvedBorder.bottom + scrollbarGutter.bottom
        );
        if (context.isRoot()) {
            context.setWidth(containerOuterWidth);
            context.contentInsets(contentBoxInset.left, contentBoxInset.right);
        }

        float innerHeight = contentBoxSize.height;
        InFlowLayoutResult layoutResult = performFinalLayoutOnChildren(
            items, runMode, containerOuterWidth, innerHeight, contentBoxInset, style.getTextAlign(), isRtl,
            ownMarginsCollapseWithChildren, childrenAdjoinTop, childrenAdjoinBottom, context, style.justifyItems);

        float intrinsicHeight = layoutResult.contentHeight;
        // A formatting context holds its floats
        if (context.isRoot()) {
            intrinsicHeight = Math.max(intrinsicHeight, context.floatBottom() + contentBoxInset.bottom);
        }

        float containerOuterHeight = known.height;
        if (Float.isNaN(containerOuterHeight)) {
            float contentHeight = intrinsicHeight;
            if (sizedByRatio) {
                // CrystalGUI: content makes it taller only by the automatic minimum, which a scroll container has none of
                boolean growsWithContent = !overflow.y.isScrollContainer()
                    && Float.isNaN(Resolve.maybeResolveSize(style.getMinSize(), parentSize).height);
                contentHeight = growsWithContent ? Math.max(contentHeight, ratioHeight) : ratioHeight;
            }
            containerOuterHeight = inputs.sizingMode() == SizingMode.CONTENT_SIZE ? contentHeight
                : TaffyMath.clamp(contentHeight, minSize.height, maxSize.height);
            containerOuterHeight = Math.max(containerOuterHeight, !Float.isNaN(paddingBorderSize.height) ? paddingBorderSize.height : 0);
        }

        FloatSize finalOuterSize = new FloatSize(containerOuterWidth, containerOuterHeight);

        float alignOffset = alignContentOffset(style.getAlignContent(),
            containerOuterHeight - intrinsicHeight);
        // CrystalGUI: what a collapsed row or column cut off a cell is cut from its end, as in Chrome
        if (alignOffset < 0f && tree.cutByCollapse(node)) alignOffset = 0f;
        boolean childrenCollapseThrough = true;
        for (BlockItem item : items) {
            if (item.position == TaffyPosition.ABSOLUTE) {
                item.staticPosition = new FloatPoint(item.staticPosition.x, item.staticPosition.y + alignOffset);
                continue;
            }
            if (item.floating == TaffyFloat.NONE && !item.canBeCollapsedThrough) childrenCollapseThrough = false;
        }
        boolean canBeCollapsedThrough = !preventsCollapsingThrough && containerOuterHeight == 0f && childrenCollapseThrough;

        CollapsibleMarginSet topMargin = ownMarginsCollapseWithChildren.start
            ? layoutResult.firstChildTopMarginSet
            : CollapsibleMarginSet.fromMargin(Resolve.resolveLpaOrZero(style.getMargin().top, parentSize.width));
        // A box held open by its min-height keeps its last child's margin inside
        boolean heldByMinHeight = !Float.isNaN(minSize.height) && minSize.height > 0 && minSize.height >= containerOuterHeight;
        CollapsibleMarginSet bottomMargin = ownMarginsCollapseWithChildren.end && !heldByMinHeight
            ? layoutResult.lastChildBottomMarginSet
            : CollapsibleMarginSet.fromMargin(Resolve.resolveLpaOrZero(style.getMargin().bottom, parentSize.width));

        FloatSize contentSize = FloatSize.zero();
        if (runMode == RunMode.PERFORM_LAYOUT) {
            FloatSize insetBasis = new FloatSize(containerOuterWidth - insetWidth, contentBoxSize.height);
            for (BlockItem item : items) {
                Layout layout = item.finalLayout;
                if (layout == null) continue;
                if (alignOffset != 0f) {
                    layout = new Layout(layout.order(),
                        new FloatPoint(layout.location().x, layout.location().y + alignOffset), layout.size(),
                        layout.contentSize(), layout.scrollbarSize(), layout.border(), layout.padding(), layout.margin());
                }
                tree.setUnroundedLayout(item.nodeId, layout);
                tree.setInsetBasis(item.nodeId, insetBasis);
            }

            // Absolute position inset is border + scrollbar gutter (not padding), per CSS spec
            performAbsoluteLayoutOnChildren(items, finalOuterSize, new FloatRect(
                resolvedBorder.left + scrollbarGutter.left,
                resolvedBorder.right + scrollbarGutter.right,
                resolvedBorder.top + scrollbarGutter.top,
                resolvedBorder.bottom + scrollbarGutter.bottom));

            int order = 0;
            for (NodeId child : tree.getChildren(node)) {
                if (tree.getStyle(child).getBoxGenerationMode() == BoxGenerationMode.NONE) {
                    tree.setUnroundedLayout(child, Layout.withOrder(order));
                    layoutComputer.computeChildLayout(child, LayoutInput.hidden());
                }
                order++;
            }
            contentSize = computeContentSizeFromChildren(node);
        }

        return new LayoutOutput(
            finalOuterSize,
            contentSize,
            new FloatPoint(NaN, NaN),
            topMargin,
            bottomMargin,
            canBeCollapsedThrough
        );
    }

    /** How tall a box {@code width} wide is by its ratio, which is of the box that box-sizing names. */
    private static float ratioHeight(float width, float ratio, FloatSize adjustment, FloatSize min, FloatSize max, FloatSize least) {
        float height = TaffyMath.clamp((width - adjustment.width) / ratio + adjustment.height, min.height, max.height);
        return Float.isNaN(height) ? NaN : Math.max(height, least.height);
    }

    static boolean establishesBfc(TaffyStyle style) {
        TaffyPoint<Overflow> overflow = style.getOverflow();
        AlignContent align = style.getAlignContent();
        return style.isFlowRoot() || overflow.x.isScrollContainer() || overflow.y.isScrollContainer()
            || align != null && (align.keyword() == AlignContent.CENTER || align.keyword() == AlignContent.END
            || align.keyword() == AlignContent.FLEX_END);
    }

    private static float alignContentOffset(AlignContent align, float free) {
        if (align == null) return 0f;
        if (align.keyword() == AlignContent.CENTER) return free / 2f;
        if (align.keyword() == AlignContent.END || align.keyword() == AlignContent.FLEX_END) return free;
        return 0f;
    }

    private FloatSize computeContentSizeFromChildren(NodeId node) {
        TaffyTree tree = layoutComputer.getTree();
        FloatSize contentSize = FloatSize.zero();

        for (NodeId childId : tree.getChildren(node)) {
            TaffyStyle childStyle = tree.getStyle(childId);
            if (childStyle.getBoxGenerationMode() == BoxGenerationMode.NONE) continue;

            Layout childLayout = tree.getUnroundedLayout(childId);
            if (childLayout == null) continue;

            FloatSize childContentSize = childLayout.contentSize() != null ? childLayout.contentSize() : childLayout.size();
            FloatSize contribution = ContentSizeUtil.computeContentSizeContribution(
                childLayout.location(),
                childLayout.size(),
                childContentSize,
                childStyle.getOverflow()
            );
            contentSize = ContentSizeUtil.max(contentSize, contribution);
        }

        return contentSize;
    }

    /** CrystalGUI: a child that whoever asks lays out itself. */
    private NodeId leftOut;

    void leaveOut(NodeId child) {
        leftOut = child;
    }

    private List<BlockItem> generateItemList(NodeId node, FloatSize nodeInnerSize, boolean isRtl) {
        TaffyTree tree = layoutComputer.getTree();
        return generateItemList(tree.getChildren(node), nodeInnerSize, isRtl);
    }

    /**
     * CrystalGUI: places the absolute children of a box that another algorithm laid out, as a table's row, within
     * {@code area} less {@code inset}. One with no insets goes to the area's corner.
     */
    void placeAbsolute(List<NodeId> children, FloatSize area, FloatRect inset) {
        List<BlockItem> items = generateItemList(children,
                new FloatSize(area.width - inset.left - inset.right, area.height - inset.top - inset.bottom), false);
        for (BlockItem item : items) item.staticPosition = new FloatPoint(inset.left, inset.top);
        performAbsoluteLayoutOnChildren(items, area, inset);
    }

    private List<BlockItem> generateItemList(List<NodeId> children, FloatSize nodeInnerSize, boolean isRtl) {
        TaffyTree tree = layoutComputer.getTree();
        List<BlockItem> items = new ArrayList<>();

        int order = 0;
        for (NodeId childId : children) {
            if (childId.equals(leftOut)) {
                order++;
                continue;
            }
            TaffyStyle childStyle = tree.getStyle(childId);
            if (childStyle.getBoxGenerationMode() == BoxGenerationMode.NONE) {
                order++;
                continue;
            }

            BlockItem item = new BlockItem();
            item.nodeId = childId;
            item.order = order++;

            Float aspectRatio = childStyle.getAspectRatio();
            FloatRect itemPadding = Resolve.resolveRectOrZero(childStyle.getPadding(), nodeInnerSize.width);
            FloatRect itemBorder = Resolve.resolveRectOrZero(childStyle.getBorder(), nodeInnerSize.width);
            item.padding = itemPadding;
            item.border = itemBorder;
            item.paddingBorderSum = new FloatSize(
                itemPadding.left + itemPadding.right + itemBorder.left + itemBorder.right,
                itemPadding.top + itemPadding.bottom + itemBorder.top + itemBorder.bottom
            );

            FloatSize boxSizingAdj = childStyle.getBoxSizing() == BoxSizing.CONTENT_BOX
                                     ? item.paddingBorderSum
                                     : new FloatSize(0f, 0f);

            FloatSize size2 = Resolve.maybeResolveSize(childStyle.getSize(), nodeInnerSize);
            item.size = maybeAdd(Resolve.maybeApplyAspectRatio(size2, aspectRatio), boxSizingAdj);
            FloatSize size1 = Resolve.maybeResolveSize(childStyle.getMinSize(), nodeInnerSize);
            item.minSize = maybeAdd(Resolve.maybeApplyAspectRatio(size1, aspectRatio), boxSizingAdj);
            FloatSize size = Resolve.maybeResolveSize(childStyle.getMaxSize(), nodeInnerSize);
            item.maxSize = maybeAdd(Resolve.maybeApplyAspectRatio(size, aspectRatio), boxSizingAdj);
            // CrystalGUI: width keywords measured
            item.size = layoutComputer.resolveContentWidth(childId, childStyle.getSize().width, item.size, nodeInnerSize, nodeInnerSize.width);
            item.minSize = layoutComputer.resolveContentWidth(childId, childStyle.getMinSize().width, item.minSize, nodeInnerSize, nodeInnerSize.width);
            item.maxSize = layoutComputer.resolveContentWidth(childId, childStyle.getMaxSize().width, item.maxSize, nodeInnerSize, nodeInnerSize.width);

            item.overflow = childStyle.getOverflow();
            item.scrollbarWidth = childStyle.getScrollbarWidth();
            item.position = childStyle.getPosition();
            item.inset = childStyle.getInset();
            item.margin = childStyle.getMargin();
            item.computedSize = new FloatSize(0f, 0f);
            item.staticPosition = new FloatPoint(0f, 0f);
            item.canBeCollapsedThrough = false;
            // CrystalGUI: a table's part with no table round it shrinks to fit, as the table CSS wraps it in would
            item.isTable = childStyle.getItemIsTable() || childStyle.table != null;
            item.style = childStyle;
            item.floating = item.position == TaffyPosition.ABSOLUTE ? TaffyFloat.NONE : childStyle.getFloating().physical(isRtl);
            item.clear = childStyle.getClear().physical(isRtl);
            // CrystalGUI: a leaf of lines is in the context like a block, and breaks them round its floats itself
            MeasureFunc lines = layoutComputer.tree().getMeasureFunc(item.nodeId);
            if (lines != null && lines.flowsRoundFloats()) item.lines = lines;
            item.isInSameBfc = item.lines != null || childStyle.getDisplay() == TaffyDisplay.BLOCK && !item.isTable
                && !childStyle.getItemIsReplaced() && item.position != TaffyPosition.ABSOLUTE
                && item.floating == TaffyFloat.NONE && !establishesBfc(childStyle);

            items.add(item);
        }

        return items;
    }

    private float determineContentBasedContainerWidth(List<BlockItem> items, AvailableSpace availableWidth) {
        float maxChildWidth = 0f;
        FloatContext.IntrinsicWidth floats = null;

        for (BlockItem item : items) {
            if (item.position == TaffyPosition.ABSOLUTE) continue;

            // CrystalGUI: a table applies its own widths, and no max-width takes it under its content
            FloatSize knownDimensions = item.style.table != null
                ? new FloatSize(NaN, NaN) : maybeClamp(item.size, item.minSize, item.maxSize);
            float marginSum = resolveMarginSumOrZero(item.margin, availableWidth.isDefinite() ? availableWidth.getValue() : NaN);

            float width = knownDimensions.width;
            if (Float.isNaN(width)) {
                width = layoutComputer.measureChildSize(
                    item.nodeId,
                    knownDimensions,
                    new FloatSize(NaN, NaN),
                    new TaffySize<>(subtractFromAvailable(availableWidth, marginSum), AvailableSpace.minContent()),
                    SizingMode.INHERENT_SIZE,
                    new TaffyLine<>(item.isInSameBfc, item.isInSameBfc)
                ).width;
            }
            width = Math.max(width, item.paddingBorderSum.width) + marginSum;

            if (item.floating != TaffyFloat.NONE) {
                if (floats == null) floats = new FloatContext.IntrinsicWidth(availableWidth);
                floats.add(width, item.floating, item.clear);
                continue;
            }
            if (floats != null) {
                float basis = availableWidth.isDefinite() ? availableWidth.getValue() : 0f;
                width = floats.inFlow(width, !item.isInSameBfc, item.margin.left.resolveOrZero(basis),
                    item.margin.right.resolveOrZero(basis), item.clear);
            }
            maxChildWidth = Math.max(maxChildWidth, width);
        }

        return floats == null ? maxChildWidth : Math.max(maxChildWidth, floats.result());
    }

    private boolean topAdjoins, bottomAdjoins;

    /** The size an in-flow item is laid out at, given the width it has to fill. */
    private FloatSize inFlowSize(BlockItem item, float stretchWidth, float innerHeight, FloatRect margin) {
        // A table resolves its own size
        if (item.isTable) return new FloatSize(NaN, NaN);
        // CrystalGUI: a replaced element sizes itself, as a table does
        if (Float.isNaN(item.size.width) && item.style.getItemIsReplaced()) return replacedSize(item, stretchWidth);
        float width = Float.isNaN(item.size.width) ? stretchWidth : item.size.width;
        width = TaffyMath.clamp(width, item.minSize.width, item.maxSize.width);
        float height = item.size.height;
        if (item.style.getSize().height.isStretch()) {
            height = innerHeight - (topAdjoins ? 0f : margin.top) - (bottomAdjoins ? 0f : margin.bottom);
        }
        return maybeClamp(new FloatSize(width, height), item.minSize, item.maxSize);
    }

    /** Where {@code justify-self} puts an item across its block, or null where it fills the width as ever. */
    private static AlignItems justification(BlockItem item, AlignItems parents) {
        AlignItems self = item.style.justifySelf == AlignItems.AUTO ? parents : item.style.justifySelf;
        if (self == AlignItems.AUTO || self == AlignItems.STRETCH) return null;
        // `legacy` reaches an item through textAlign
        if (self == AlignItems.LEGACY_LEFT || self == AlignItems.LEGACY_RIGHT || self == AlignItems.LEGACY_CENTER) return null;
        return self.resolved(false);
    }

    /** An item with no width that is justified: as wide as its contents, up to the room. */
    private FloatSize shrunkToFit(BlockItem item, FloatSize known, FloatSize parentSize, float stretchWidth) {
        float width = layoutComputer.measureChildSize(item.nodeId, new FloatSize(NaN, known.height), parentSize,
            new TaffySize<>(AvailableSpace.definite(stretchWidth), AvailableSpace.maxContent()), SizingMode.INHERENT_SIZE,
            new TaffyLine<>(item.isInSameBfc, item.isInSameBfc)).width;
        width = TaffyMath.clamp(width, item.minSize.width, item.maxSize.width);
        return new FloatSize(Math.max(width, item.paddingBorderSum.width), known.height);
    }

    /** A replaced element with no width: the side its min or max holds, which the other follows by its own ratio. */
    private FloatSize replacedSize(BlockItem item, float stretchWidth) {
        if (!Float.isNaN(item.size.height)) return new FloatSize(NaN, TaffyMath.clamp(item.size.height, item.minSize.height, item.maxSize.height));
        FloatSize natural = layoutComputer.measureChildSize(item.nodeId, new FloatSize(NaN, NaN), new FloatSize(stretchWidth, NaN),
            new TaffySize<>(AvailableSpace.maxContent(), AvailableSpace.maxContent()), SizingMode.CONTENT_SIZE, TaffyLine.FALSE);
        float height = TaffyMath.clamp(natural.height, item.minSize.height, item.maxSize.height);
        if (height != natural.height) return new FloatSize(NaN, height);
        float width = TaffyMath.clamp(natural.width, item.minSize.width, item.maxSize.width);
        return new FloatSize(width != natural.width ? width : NaN, NaN);
    }

    private LayoutOutput layOutItem(BlockItem item, FloatSize known, FloatSize parentSize, float stretchWidth,
                                    RunMode runMode, BlockContext context) {
        return layoutComputer.computeChildLayout(item.nodeId, new LayoutInput(
            runMode,
            SizingMode.INHERENT_SIZE,
            RequestedAxis.BOTH,
            known,
            parentSize,
            new TaffySize<>(AvailableSpace.definite(stretchWidth), AvailableSpace.maxContent()),
            new TaffyLine<>(item.isInSameBfc, item.isInSameBfc)
        ), context);
    }

    private static FloatPoint relativeOffset(BlockItem item, FloatSize parentSize, boolean isRtl) {
        float left = item.inset.left.maybeResolve(parentSize.width);
        float right = item.inset.right.maybeResolve(parentSize.width);
        float top = item.inset.top.maybeResolve(parentSize.height);
        float bottom = item.inset.bottom.maybeResolve(parentSize.height);
        float x = isRtl ? (!Float.isNaN(right) ? -right : left) : (!Float.isNaN(left) ? left : -right);
        float y = !Float.isNaN(top) ? top : -bottom;
        return new FloatPoint(Float.isNaN(x) ? 0f : x, Float.isNaN(y) ? 0f : y);
    }

    private static FloatSize scrollbarSize(BlockItem item) {
        return new FloatSize(
            item.overflow.y == Overflow.SCROLL ? item.scrollbarWidth : 0f,
            item.overflow.x == Overflow.SCROLL ? item.scrollbarWidth : 0f
        );
    }

    private InFlowLayoutResult performFinalLayoutOnChildren(
        List<BlockItem> items,
        RunMode runMode,
        float containerOuterWidth,
        float innerHeight,
        FloatRect contentBoxInset,
        TextAlign textAlign,
        boolean isRtl,
        TaffyLine<Boolean> ownMarginsCollapseWithChildren,
        boolean childrenAdjoinTop,
        boolean childrenAdjoinBottom,
        BlockContext context,
        AlignItems justifyItems) {

        float innerWidth = Math.max(0f, containerOuterWidth - contentBoxInset.left - contentBoxInset.right);
        FloatSize parentSize = new FloatSize(innerWidth, innerHeight);

        // A top margin that stays inside settles where earlier floats are, as far as this block goes
        if (!ownMarginsCollapseWithChildren.start) context.commitStrut();

        float committedYOffset = contentBoxInset.top;
        float yOffsetForAbsolute = contentBoxInset.top;
        CollapsibleMarginSet firstChildTopMarginSet = CollapsibleMarginSet.zero();
        CollapsibleMarginSet activeMarginSet = CollapsibleMarginSet.zero();
        boolean isCollapsingWithFirstMarginSet = true;
        // A collapsed-through item with clearance keeps its margins inside the parent
        boolean activeSetHasClearance = false;
        boolean hasActiveFloats = context.hasActiveFloats(committedYOffset);

        for (BlockItem item : items) {
            if (item.position == TaffyPosition.ABSOLUTE) {
                float staticX = isRtl ? containerOuterWidth - contentBoxInset.right : contentBoxInset.left;
                item.staticPosition = new FloatPoint(staticX, yOffsetForAbsolute);
                continue;
            }

            FloatRect margin = resolveMarginOptional(item.margin, innerWidth);
            FloatRect nonAutoMargin = new FloatRect(
                Float.isNaN(margin.left) ? 0f : margin.left,
                Float.isNaN(margin.right) ? 0f : margin.right,
                Float.isNaN(margin.top) ? 0f : margin.top,
                Float.isNaN(margin.bottom) ? 0f : margin.bottom
            );
            float marginX = nonAutoMargin.left + nonAutoMargin.right;
            FloatPoint offset = relativeOffset(item, parentSize, isRtl);

            if (item.floating != TaffyFloat.NONE) {
                hasActiveFloats = true;
                float available = Math.max(0f, innerWidth - marginX);
                FloatSize known = maybeClamp(item.size, item.minSize, item.maxSize);
                if (item.style.getSize().height.isStretch()) {
                    known = new FloatSize(known.width, innerHeight - nonAutoMargin.top - nonAutoMargin.bottom);
                }
                LayoutOutput output = layoutComputer.computeChildLayout(item.nodeId, new LayoutInput(
                    runMode, SizingMode.INHERENT_SIZE, RequestedAxis.BOTH, known, parentSize,
                    new TaffySize<>(AvailableSpace.definite(available), AvailableSpace.maxContent()),
                    new TaffyLine<>(false, false)));
                FloatSize size = output.size();

                boolean adjoins = isCollapsingWithFirstMarginSet && ownMarginsCollapseWithChildren.start;
                float y = adjoins ? committedYOffset : committedYOffset + activeMarginSet.resolve();
                FloatPoint at = context.place(size.width + marginX,
                    size.height + nonAutoMargin.top + nonAutoMargin.bottom, y, item.floating, item.clear, adjoins);
                item.finalLayout = new Layout(item.order,
                    new FloatPoint(at.x + nonAutoMargin.left + offset.x, at.y + nonAutoMargin.top + offset.y), size,
                    output.contentSize(), scrollbarSize(item), item.border, item.padding, nonAutoMargin);
                continue;
            }

            float yMarginOffset = 0f;
            float stretchWidth = Math.max(0f, innerWidth - marginX);
            float slotX = contentBoxInset.left, slotY = 0f, slotWidth = innerWidth;
            boolean avoidsFloats = false, pushedBelowFloat = false;

            if (!item.isInSameBfc) {
                if (!isCollapsingWithFirstMarginSet || !ownMarginsCollapseWithChildren.start) {
                    yMarginOffset = activeMarginSet.copy().collapseWithMargin(nonAutoMargin.top).resolve();
                }
                float minY = committedYOffset + yMarginOffset;
                slotY = minY;
                if (hasActiveFloats || context.hasActiveFloats(minY)) {
                    FloatContext.Slot slot = findSlot(item, context, minY, nonAutoMargin, marginX, parentSize, innerHeight, runMode, isRtl);
                    pushedBelowFloat = slot.y() > minY;
                    hasActiveFloats = slot.segment() >= 0;
                    avoidsFloats = true;
                    stretchWidth = Math.max(Math.max(slot.stretchWidth(), -marginX), 0f);
                    slotX = slot.x();
                    slotY = slot.y();
                    slotWidth = slot.borderWidth();
                }
            }

            FloatSize known = inFlowSize(item, stretchWidth, innerHeight, nonAutoMargin);
            AlignItems justify = justification(item, justifyItems);
            if (justify != null && Float.isNaN(item.size.width) && !item.isTable && !item.style.getItemIsReplaced()) {
                known = shrunkToFit(item, known, parentSize, stretchWidth);
            }
            float clearThreshold = context.clearedThreshold(item.clear);

            LayoutOutput output;
            BlockContext child = null;
            if (item.isInSameBfc) {
                float width = Math.max(Float.isNaN(known.width) ? stretchWidth : known.width, item.paddingBorderSum.width);
                float insetLeft = nonAutoMargin.left + contentBoxInset.left;
                // Where the child will be, from its margin: its own collapsed children aren't known yet
                float estimate = committedYOffset
                    + activeMarginSet.copy().collapseWithMargin(nonAutoMargin.top).resolve();
                child = context.child(Math.max(estimate, clearThreshold), insetLeft,
                    containerOuterWidth - width - insetLeft);
                if (item.lines != null) item.lines.floats(child.bands());
                output = layOutItem(item, known, parentSize, stretchWidth, runMode, child);
                if (item.lines != null && item.lines.holdsFloats()) {
                    float[] placed = item.lines.placedFloats();
                    for (int i = 0; i < placed.length; i += 5) child.placed(placed[i + 1], placed[i + 2], placed[i + 3], placed[i + 4] == 1f);
                }
                context.mergeAdjoining(child);
            } else {
                output = layOutItem(item, known, parentSize, stretchWidth, runMode, null);
            }
            FloatSize size = output.size();

            CollapsibleMarginSet topMarginSet = output.topMargin().copy().collapseWithMargin(nonAutoMargin.top);
            CollapsibleMarginSet bottomMarginSet = output.bottomMargin().copy().collapseWithMargin(nonAutoMargin.bottom);

            float freeXSpace = Math.max(0f, stretchWidth - size.width);
            int autoCount = (item.margin.left.isAuto() ? 1 : 0) + (item.margin.right.isAuto() ? 1 : 0);
            float autoSize = autoCount > 0 ? freeXSpace / autoCount : 0f;
            FloatRect resolved = new FloatRect(
                Float.isNaN(margin.left) ? autoSize : margin.left,
                Float.isNaN(margin.right) ? autoSize : margin.right,
                nonAutoMargin.top,
                nonAutoMargin.bottom
            );

            if (item.isInSameBfc
                    && (!isCollapsingWithFirstMarginSet || !ownMarginsCollapseWithChildren.start)) {
                yMarginOffset = activeMarginSet.copy().collapseWithSet(topMarginSet).resolve();
            }

            // Clearance (CSS 2.2 9.5.2): the item goes below the floats it clears when collapsing would leave it beside them
            boolean hasClearance = false;
            if (item.isInSameBfc && clearThreshold > Float.NEGATIVE_INFINITY) {
                float hypothetical = committedYOffset + activeMarginSet.copy().collapseWithSet(topMarginSet).resolve();
                if (context.hasAdjoiningFloat(item.clear) || hypothetical < clearThreshold) {
                    hasClearance = true;
                    float escaped = isCollapsingWithFirstMarginSet && ownMarginsCollapseWithChildren.start
                        ? activeMarginSet.resolve() : 0f;
                    yMarginOffset = clearThreshold - committedYOffset - escaped;
                }
            }

            item.computedSize = size;
            item.canBeCollapsedThrough = output.marginsCanCollapseThrough() && !hasClearance;

            float x, y;
            if (item.isInSameBfc) {
                item.staticPosition = new FloatPoint(
                    isRtl ? containerOuterWidth - contentBoxInset.right - size.width : contentBoxInset.left,
                    Math.max(committedYOffset + activeMarginSet.resolve(), clearThreshold));
                x = isRtl ? containerOuterWidth - contentBoxInset.right - size.width - resolved.right + offset.x
                          : contentBoxInset.left + offset.x + resolved.left;
                y = committedYOffset + yMarginOffset + offset.y;
            } else {
                item.staticPosition = new FloatPoint(isRtl ? slotX + slotWidth - size.width : slotX, slotY);
                // Beside floats the slot already holds the fixed margins
                float extraLeft = avoidsFloats ? resolved.left - nonAutoMargin.left : resolved.left;
                float extraRight = avoidsFloats ? resolved.right - nonAutoMargin.right : resolved.right;
                x = isRtl ? slotX + slotWidth - size.width - extraRight + offset.x : slotX + extraLeft + offset.x;
                y = slotY + offset.y;
            }

            if (child != null) context.addFloatBottom(y - offset.y + child.floatBottom());

            float room = stretchWidth - size.width;
            if (justify != null && autoCount == 0 && room > 0f) {
                // An end is the left in right-to-left, where x already starts at the right
                if (justify == AlignItems.CENTER) x += isRtl ? -room / 2f : room / 2f;
                else if (justify == AlignItems.END || justify == AlignItems.FLEX_END) x += isRtl ? -room : room;
            }

            float free = innerWidth - (size.width + resolved.left + resolved.right);
            if (free > 0f) {
                if (isRtl) {
                    if (textAlign == TextAlign.LEFT || textAlign == TextAlign.END) x -= free;
                    else if (textAlign == TextAlign.CENTER) x -= free / 2f;
                } else {
                    if (textAlign == TextAlign.RIGHT || textAlign == TextAlign.END) x += free;
                    else if (textAlign == TextAlign.CENTER) x += free / 2f;
                }
            }

            item.finalLayout = new Layout(item.order, new FloatPoint(x, y), size, output.contentSize(),
                scrollbarSize(item), item.border, item.padding, resolved);

            if (isCollapsingWithFirstMarginSet) {
                if (pushedBelowFloat || hasClearance) {
                    // Separated from the parent's top by a float, so the margin stays inside
                    isCollapsingWithFirstMarginSet = false;
                } else if (item.canBeCollapsedThrough) {
                    firstChildTopMarginSet.collapseWithSet(topMarginSet).collapseWithSet(bottomMarginSet);
                } else {
                    firstChildTopMarginSet.collapseWithSet(topMarginSet);
                    isCollapsingWithFirstMarginSet = false;
                }
            }

            if (item.canBeCollapsedThrough) {
                activeMarginSet.collapseWithSet(topMarginSet).collapseWithSet(bottomMarginSet);
                yOffsetForAbsolute = committedYOffset + size.height + yMarginOffset;
            } else {
                committedYOffset = y - offset.y + size.height;
                if (hasClearance && output.marginsCanCollapseThrough()) {
                    committedYOffset -= topMarginSet.resolve();
                    activeMarginSet = topMarginSet.copy().collapseWithSet(bottomMarginSet);
                    activeSetHasClearance = true;
                } else {
                    activeMarginSet = bottomMarginSet;
                    activeSetHasClearance = false;
                }
                yOffsetForAbsolute = committedYOffset + activeMarginSet.resolve();
                context.commitStrut();
            }
        }

        float bottomOffset;
        if (activeSetHasClearance) {
            bottomOffset = activeMarginSet.resolve();
        } else if (childrenAdjoinBottom && ownMarginsCollapseWithChildren.end
                || isCollapsingWithFirstMarginSet && childrenAdjoinTop) {
            bottomOffset = 0f;
        } else {
            bottomOffset = activeMarginSet.resolve();
        }

        return new InFlowLayoutResult(
            Math.max(0f, committedYOffset + contentBoxInset.bottom + bottomOffset),
            firstChildTopMarginSet,
            activeSetHasClearance ? CollapsibleMarginSet.zero() : activeMarginSet
        );
    }

    /**
     * The highest room beside the floats that holds an item with its own formatting context. The item is laid out there
     * to learn its height, and moved on while that height reaches floats that leave too little.
     */
    private FloatContext.Slot findSlot(BlockItem item, BlockContext context, float minY, FloatRect margin, float marginX,
                                       FloatSize parentSize, float innerHeight, RunMode runMode, boolean isRtl) {
        float least = TaffyMath.clamp(item.size.height, item.minSize.height, item.maxSize.height);
        if (Float.isNaN(least)) least = Float.isNaN(item.minSize.height) ? 0f : item.minSize.height;
        least = Math.max(least, item.paddingBorderSum.height);

        int after = -1;
        while (true) {
            FloatContext.Slot slot = context.findSlot(minY, least, margin.left, margin.right, isRtl, item.clear, after);
            if (slot.segment() < 0) return slot;
            if (fitsInSlot(item, slot, marginX)) {
                FloatContext.Slot fitted = fitToSlot(item, context, slot, minY, least, margin, marginX, parentSize,
                    innerHeight, runMode, isRtl, after);
                if (fitted != null) return fitted;
            }
            after = slot.segment();
        }
    }

    private static boolean fitsInSlot(BlockItem item, FloatContext.Slot slot, float marginX) {
        float width = Float.isNaN(item.size.width)
            ? Math.max(Math.max(slot.stretchWidth(), -marginX), 0f) : item.size.width;
        width = TaffyMath.clamp(width, item.minSize.width, item.maxSize.width);
        return Math.max(width, item.paddingBorderSum.width) <= slot.borderWidth() + FloatContext.FIT_TOLERANCE;
    }

    private FloatContext.Slot fitToSlot(BlockItem item, BlockContext context, FloatContext.Slot slot, float minY,
                                        float least, FloatRect margin, float marginX, FloatSize parentSize,
                                        float innerHeight, RunMode runMode, boolean isRtl, int after) {
        // A table is never narrower than its content, so what it came out at is checked too
        if (slot.height() == Float.POSITIVE_INFINITY && !item.isTable) return slot;
        float stretchWidth = Math.max(Math.max(slot.stretchWidth(), -marginX), 0f);
        while (true) {
            FloatSize size = layOutItem(item, inFlowSize(item, stretchWidth, innerHeight, margin), parentSize,
                stretchWidth, runMode, null).size();
            if (item.isTable && size.width > slot.borderWidth() + FloatContext.FIT_TOLERANCE) return null;
            if (size.height <= slot.height()) return slot;
            slot = context.findSlot(minY, Math.max(size.height, least), margin.left, margin.right, isRtl, item.clear, after);
            if (!fitsInSlot(item, slot, marginX)) return null;
            float narrower = Math.max(Math.max(slot.stretchWidth(), -marginX), 0f);
            if (narrower >= stretchWidth) {
                return item.isTable && size.width > slot.borderWidth() + FloatContext.FIT_TOLERANCE ? null : slot;
            }
            stretchWidth = narrower;
        }
    }

    /**
     * Resolve margins returning null for auto margins.
     */
    private FloatRect resolveMarginOptional(TaffyRect<LengthPercentageAuto> margin, float contextWidth) {
        return new FloatRect(
            margin.left.isAuto() ? NaN : margin.left.maybeResolve(contextWidth),
            margin.right.isAuto() ? NaN : margin.right.maybeResolve(contextWidth),
            margin.top.isAuto() ? NaN : margin.top.maybeResolve(contextWidth),
            margin.bottom.isAuto() ? NaN : margin.bottom.maybeResolve(contextWidth)
        );
    }

    private void performAbsoluteLayoutOnChildren(
        List<BlockItem> items,
        FloatSize areaSize,
        FloatRect areaInset) {

        TaffyTree tree = layoutComputer.getTree();
        float areaWidth = areaSize.width - areaInset.left - areaInset.right;
        float areaHeight = areaSize.height - areaInset.top - areaInset.bottom;

        for (BlockItem item : items) {
            if (item.position != TaffyPosition.ABSOLUTE) continue;

            TaffyStyle childStyle = tree.getStyle(item.nodeId);
            if (childStyle.getBoxGenerationMode() == BoxGenerationMode.NONE) continue;

            Float aspectRatio = childStyle.getAspectRatio();

            // Get margin style - need to track which are auto
            TaffyRect<LengthPercentageAuto> marginStyle = childStyle.getMargin();
            FloatRect marginOpt = Resolve.maybeResolveRectLpa(marginStyle, areaWidth);
            FloatRect itemPadding = Resolve.resolveRectOrZero(childStyle.getPadding(), areaWidth);
            FloatRect itemBorder = Resolve.resolveRectOrZero(childStyle.getBorder(), areaWidth);
            FloatSize paddingBorderSum = new FloatSize(
                itemPadding.left + itemPadding.right + itemBorder.left + itemBorder.right,
                itemPadding.top + itemPadding.bottom + itemBorder.top + itemBorder.bottom
            );

            FloatSize boxSizingAdj = childStyle.getBoxSizing() == BoxSizing.CONTENT_BOX
                                     ? paddingBorderSum
                                     : new FloatSize(0f, 0f);

            // Resolve inset
            TaffyRect<LengthPercentageAuto> insetStyle = childStyle.getInset();
            float left = insetStyle.left.maybeResolve(areaWidth);
            float right = insetStyle.right.maybeResolve(areaWidth);
            float top = insetStyle.top.maybeResolve(areaHeight);
            float bottom = insetStyle.bottom.maybeResolve(areaHeight);

            // Compute size from style
            FloatSize size2 = Resolve.maybeResolveSize(childStyle.getSize(), new FloatSize(areaWidth, areaHeight));
            FloatSize styleSize = maybeAdd(Resolve.maybeApplyAspectRatio(size2, aspectRatio), boxSizingAdj);
            FloatSize size1 = Resolve.maybeResolveSize(childStyle.getMinSize(), new FloatSize(areaWidth, areaHeight));
            FloatSize minSz = maybeAdd(Resolve.maybeApplyAspectRatio(size1, aspectRatio), boxSizingAdj);
            minSz = maybeMax(minSz, paddingBorderSum);
            FloatSize size = Resolve.maybeResolveSize(childStyle.getMaxSize(), new FloatSize(areaWidth, areaHeight));
            FloatSize maxSz = maybeAdd(Resolve.maybeApplyAspectRatio(size, aspectRatio), boxSizingAdj);

            // CrystalGUI: a table reads its own width and height, and can be bigger than them
            boolean table = childStyle.table != null;
            FloatSize knownDimensions = table ? new FloatSize(NaN, NaN) : maybeClamp(styleSize, minSz, maxSz);

            // For calculating width from inset, use non-auto margins only
            float nonAutoMarginLeft = Float.isNaN(marginOpt.left) ? 0f : marginOpt.left;
            float nonAutoMarginRight = Float.isNaN(marginOpt.right) ? 0f : marginOpt.right;
            float nonAutoMarginTop = Float.isNaN(marginOpt.top) ? 0f : marginOpt.top;
            float nonAutoMarginBottom = Float.isNaN(marginOpt.bottom) ? 0f : marginOpt.bottom;

            // Fill in width from left/right if not set
            if (Float.isNaN(knownDimensions.width) && !Float.isNaN(left) && !Float.isNaN(right)) {
                float newWidth = areaWidth - nonAutoMarginLeft - nonAutoMarginRight - left - right;
                knownDimensions = new FloatSize(Math.max(newWidth, 0f), knownDimensions.height);
                knownDimensions = maybeClamp(Resolve.maybeApplyAspectRatio(knownDimensions, aspectRatio), minSz, maxSz);
            }

            // Fill in height from top/bottom if not set
            if (Float.isNaN(knownDimensions.height) && !Float.isNaN(top) && !Float.isNaN(bottom)) {
                float newHeight = areaHeight - nonAutoMarginTop - nonAutoMarginBottom - top - bottom;
                knownDimensions = new FloatSize(knownDimensions.width, Math.max(newHeight, 0f));
                knownDimensions = maybeClamp(Resolve.maybeApplyAspectRatio(knownDimensions, aspectRatio), minSz, maxSz);
            }

            LayoutOutput output = layoutComputer.performChildLayout(
                item.nodeId,
                knownDimensions,
                new FloatSize(areaWidth, areaHeight),
                new TaffySize<>(
                    AvailableSpace.definite(TaffyMath.clamp(areaWidth, minSz.width, maxSz.width)),
                    AvailableSpace.definite(TaffyMath.clamp(areaHeight, minSz.height, maxSz.height))
                ),
                table ? SizingMode.INHERENT_SIZE : SizingMode.CONTENT_SIZE,
                new TaffyLine<>(false, false)
            );

            FloatSize finalSize = table ? output.size() : maybeClamp(
                new FloatSize(
                    Float.isNaN(knownDimensions.width) ? output.size().width : knownDimensions.width,
                    Float.isNaN(knownDimensions.height) ? output.size().height : knownDimensions.height
                ),
                minSz, maxSz
            );

            // CrystalGUI: a min or max that changes a content size is what the contents are laid out at
            boolean widthClamped = !table && Float.isNaN(knownDimensions.width) && finalSize.width != output.size().width;
            boolean heightClamped = !table && Float.isNaN(knownDimensions.height) && finalSize.height != output.size().height;
            if (widthClamped || heightClamped) {
                output = layoutComputer.performChildLayout(
                    item.nodeId,
                    new FloatSize(widthClamped ? finalSize.width : knownDimensions.width,
                                  heightClamped ? finalSize.height : knownDimensions.height),
                    new FloatSize(areaWidth, areaHeight),
                    new TaffySize<>(AvailableSpace.definite(finalSize.width), AvailableSpace.definite(finalSize.height)),
                    SizingMode.CONTENT_SIZE,
                    new TaffyLine<>(false, false)
                );
            }

            // Ensure final size is at least padding + border
            finalSize = new FloatSize(
                Math.max(finalSize.width, paddingBorderSum.width),
                Math.max(finalSize.height, paddingBorderSum.height)
            );

            // Calculate non-auto margin (only count if inset is set on that side)
            FloatRect nonAutoMargin = new FloatRect(
                Float.isNaN(left) ? 0f : nonAutoMarginLeft,
                Float.isNaN(right) ? 0f : nonAutoMarginRight,
                Float.isNaN(top) ? 0f : nonAutoMarginTop,
                Float.isNaN(bottom) ? 0f : nonAutoMarginBottom
            );

            // Calculate auto margin space
            // Auto margins for absolutely positioned elements only resolve if inset is set
            float absoluteAutoMarginSpaceX = Float.isNaN(right) ? finalSize.width : areaWidth - right - (!Float.isNaN(left) ? left : 0f);
            float absoluteAutoMarginSpaceY = Float.isNaN(bottom) ? finalSize.height : areaHeight - bottom - (!Float.isNaN(top) ? top : 0f);

            float freeSpaceX = absoluteAutoMarginSpaceX - finalSize.width
                               - nonAutoMargin.left - nonAutoMargin.right;
            float freeSpaceY = absoluteAutoMarginSpaceY - finalSize.height
                               - nonAutoMargin.top - nonAutoMargin.bottom;

            // Calculate auto margin size
            float autoMarginSizeX = calcAutoMarginSize(marginOpt.left, marginOpt.right, styleSize.width, freeSpaceX);

            float autoMarginSizeY = calcAutoMarginSize(marginOpt.top, marginOpt.bottom, styleSize.height, freeSpaceY);

            FloatRect autoMargin = new FloatRect(
                Float.isNaN(marginOpt.left) ? autoMarginSizeX : 0f,
                Float.isNaN(marginOpt.right) ? autoMarginSizeX : 0f,
                Float.isNaN(marginOpt.top) ? autoMarginSizeY : 0f,
                Float.isNaN(marginOpt.bottom) ? autoMarginSizeY : 0f
            );

            FloatRect resolvedMargin = new FloatRect(
                Float.isNaN(marginOpt.left) ? autoMargin.left : marginOpt.left,
                Float.isNaN(marginOpt.right) ? autoMargin.right : marginOpt.right,
                Float.isNaN(marginOpt.top) ? autoMargin.top : marginOpt.top,
                Float.isNaN(marginOpt.bottom) ? autoMargin.bottom : marginOpt.bottom
            );

            // Position the item using resolved margins
            float x;
            if (!Float.isNaN(left)) {
                x = areaInset.left + left + resolvedMargin.left;
            } else if (!Float.isNaN(right)) {
                x = areaInset.left + areaWidth - finalSize.width - right - resolvedMargin.right;
            } else {
                x = item.staticPosition.x + resolvedMargin.left;
            }

            float y;
            if (!Float.isNaN(top)) {
                y = areaInset.top + top + resolvedMargin.top;
            } else if (!Float.isNaN(bottom)) {
                y = areaInset.top + areaHeight - finalSize.height - bottom - resolvedMargin.bottom;
            } else {
                y = item.staticPosition.y + resolvedMargin.top;
            }

            FloatSize scrollbarSize = new FloatSize(
                item.overflow.y == Overflow.SCROLL ? item.scrollbarWidth : 0f,
                item.overflow.x == Overflow.SCROLL ? item.scrollbarWidth : 0f
            );

            Layout layout = new Layout(
                item.order,
                new FloatPoint(x, y),
                finalSize,
                output.contentSize(),
                scrollbarSize,
                item.border,
                item.padding,
                resolvedMargin
            );

            tree.setInsetBasis(item.nodeId, new FloatSize(areaWidth, areaHeight));
            tree.setUnroundedLayout(item.nodeId, layout);
        }
    }

    private static float calcAutoMarginSize(float marginOpt, float marginOpt1, float styleSize, float freeSpace) {
        float autoMarginSizeX;
        {
            int autoMarginCountX = (Float.isNaN(marginOpt) ? 1 : 0) + (Float.isNaN(marginOpt1) ? 1 : 0);
            // If both margins are auto and size is >= free space, set auto margins to 0
            if (autoMarginCountX == 2 && (Float.isNaN(styleSize) || styleSize >= freeSpace)) {
                autoMarginSizeX = 0f;
            } else if (autoMarginCountX > 0) {
                // Allow negative margins when child is larger than parent
                autoMarginSizeX = freeSpace / autoMarginCountX;
            } else {
                autoMarginSizeX = 0f;
            }
        }
        return autoMarginSizeX;
    }

    // Helper methods

    private FloatSize maybeAdd(FloatSize size, FloatSize addition) {
        return new FloatSize(
            TaffyMath.maybeAdd(size.width, addition.width),
            TaffyMath.maybeAdd(size.height, addition.height)
        );
    }

    private FloatSize maybeClamp(FloatSize size, FloatSize min, FloatSize max) {
        return new FloatSize(
            TaffyMath.maybeClamp(size.width, min.width, max.width),
            TaffyMath.maybeClamp(size.height, min.height, max.height)
        );
    }

    private FloatSize maybeMax(FloatSize size, FloatSize min) {
        return new FloatSize(
            TaffyMath.maybeMax(size.width, min.width),
            TaffyMath.maybeMax(size.height, min.height)
        );
    }

    private FloatSize orChain(FloatSize... sizes) {
        float width = NaN;
        float height = NaN;
        for (FloatSize size : sizes) {
            if (Float.isNaN(width) && !Float.isNaN(size.width)) width = size.width;
            if (Float.isNaN(height) && !Float.isNaN(size.height)) height = size.height;
            if (!Float.isNaN(width) && !Float.isNaN(height)) break;
        }
        return new FloatSize(width, height);
    }

    private AvailableSpace subtractFromAvailable(AvailableSpace available, float value) {
        if (available.isDefinite()) {
            return AvailableSpace.definite(Math.max(0, available.getValue() - value));
        }
        return available;
    }

    private float resolveMarginSumOrZero(TaffyRect<LengthPercentageAuto> margin, float contextWidth) {
        float left = margin.left.isAuto() ? 0f : margin.left.resolveOrZero(contextWidth);
        float right = margin.right.isAuto() ? 0f : margin.right.resolveOrZero(contextWidth);
        return left + right;
    }
}
