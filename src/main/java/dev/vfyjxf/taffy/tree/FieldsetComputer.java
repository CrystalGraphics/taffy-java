package dev.vfyjxf.taffy.tree;

import dev.vfyjxf.taffy.geometry.FloatPoint;
import dev.vfyjxf.taffy.geometry.FloatRect;
import dev.vfyjxf.taffy.geometry.FloatSize;
import dev.vfyjxf.taffy.geometry.TaffyLine;
import dev.vfyjxf.taffy.geometry.TaffyRect;
import dev.vfyjxf.taffy.geometry.TaffySize;
import dev.vfyjxf.taffy.style.AvailableSpace;
import dev.vfyjxf.taffy.style.LengthPercentage;
import dev.vfyjxf.taffy.style.LengthPercentageAuto;
import dev.vfyjxf.taffy.style.TaffyDirection;
import dev.vfyjxf.taffy.style.TaffyDisplay;
import dev.vfyjxf.taffy.style.TaffyFloat;
import dev.vfyjxf.taffy.style.TaffyPosition;
import dev.vfyjxf.taffy.style.TaffyStyle;
import dev.vfyjxf.taffy.util.Resolve;

/**
 * CrystalGUI: lays out HTML's fieldset, after Blink's {@code fieldset_layout_algorithm.cc} (BSD-3-Clause, Copyright 2018
 * The Chromium Authors). Its legend is as wide as its words and centred on the top border, and the rest is laid out as a
 * block whose top border is as tall as the legend needs. Drawing the border through the legend's middle is the painter's.
 */
final class FieldsetComputer {

    private final LayoutComputer layout;

    FieldsetComputer(LayoutComputer layout) {
        this.layout = layout;
    }

    LayoutOutput compute(NodeId node, LayoutInput inputs, TaffyStyle style, BlockContext context) {
        NodeId legend = legendOf(node);
        BlockComputer block = new BlockComputer(layout);
        if (legend == null) return block.compute(node, inputs, style, context);
        block.leaveOut(legend);

        FloatSize parent = inputs.parentSize();
        FloatRect border = Resolve.resolveRectOrZero(style.getBorder(), parent.width);
        FloatRect padding = Resolve.resolveRectOrZero(style.getPadding(), parent.width);
        float inset = border.left + padding.left + border.right + padding.right;
        TaffyStyle own = layout.getTree().getStyle(legend);

        float width = inputs.knownDimensions().width;
        if (Float.isNaN(width)) {
            FloatRect margin = margins(own, 0f);
            float least = measure(legend, Float.NaN, inputs.availableSpace().width).width + margin.left + margin.right + inset;
            width = Math.max(least, block.compute(node, sizing(inputs), style, null).size().width);
            inputs = inputs.withKnownDimensions(new FloatSize(width, inputs.knownDimensions().height));
        }
        float content = Math.max(0f, width - inset);
        FloatRect margin = margins(own, content);
        float room = Math.max(0f, content - margin.left - margin.right);
        FloatSize size = measure(legend, content, AvailableSpace.definite(room));

        float top = Math.max(0f, (border.top - size.height) / 2f);
        TaffyStyle rest = style.copy();
        TaffyRect<LengthPercentage> asked = style.getBorder();
        // One contained in its size takes no notice of its legend
        if (Float.isNaN(style.containedHeight)) {
            rest.border = new TaffyRect<>(asked.left, asked.right,
                    LengthPercentage.length(Math.max(border.top, top + size.height + margin.bottom)), asked.bottom);
        }
        LayoutOutput output = block.compute(node, inputs, rest, context);
        if (inputs.runMode() != RunMode.PERFORM_LAYOUT) return output;

        TaffyDirection direction = layout.resolveDirection(node);
        boolean rtl = direction != null && direction.isRtl();
        float free = room - size.width;
        float x = border.left + padding.left + margin.left + switch (own.legend) {
            case START -> rtl ? free : 0f;
            case CENTER -> free / 2f;
            case END -> rtl ? 0f : free;
        };
        LayoutOutput placed = layout.performChildLayout(legend, size, new FloatSize(content, Float.NaN),
                new TaffySize<>(AvailableSpace.definite(size.width), AvailableSpace.maxContent()), SizingMode.INHERENT_SIZE, TaffyLine.FALSE);
        layout.getTree().setUnroundedLayout(legend, new Layout(0, new FloatPoint(x, top), size, placed.contentSize(), FloatSize.zero(),
                Resolve.resolveRectOrZero(own.getBorder(), content), Resolve.resolveRectOrZero(own.getPadding(), content), margin));
        return output;
    }

    private static LayoutInput sizing(LayoutInput inputs) {
        return new LayoutInput(RunMode.COMPUTE_SIZE, inputs.sizingMode(), RequestedAxis.HORIZONTAL, inputs.knownDimensions(),
                inputs.parentSize(), inputs.availableSpace(), inputs.verticalMarginsAreCollapsible(), inputs.heightIsDefinite());
    }

    /** As wide as its words, or as {@code available} lets it be. */
    private FloatSize measure(NodeId legend, float parentWidth, AvailableSpace available) {
        return layout.computeChildLayout(legend, new LayoutInput(RunMode.COMPUTE_SIZE, SizingMode.INHERENT_SIZE, RequestedAxis.BOTH,
                new FloatSize(Float.NaN, Float.NaN), new FloatSize(parentWidth, Float.NaN),
                new TaffySize<>(available, AvailableSpace.maxContent()), TaffyLine.FALSE, true)).size();
    }

    /** An automatic one is 0 here: it says which side the legend goes to. */
    private static FloatRect margins(TaffyStyle style, float width) {
        TaffyRect<LengthPercentageAuto> margin = style.getMargin();
        return new FloatRect(orZero(margin.left.maybeResolve(width)), orZero(margin.right.maybeResolve(width)),
                orZero(margin.top.maybeResolve(width)), orZero(margin.bottom.maybeResolve(width)));
    }

    private static float orZero(float value) {
        return Float.isNaN(value) ? 0f : value;
    }

    private NodeId legendOf(NodeId node) {
        for (NodeId child : layout.getTree().getChildren(node)) {
            TaffyStyle style = layout.getTree().getStyle(child);
            if (style.legend != null && style.getDisplay() != TaffyDisplay.NONE && style.getFloating() == TaffyFloat.NONE
                    && style.getPosition() != TaffyPosition.ABSOLUTE) return child;
        }
        return null;
    }
}
