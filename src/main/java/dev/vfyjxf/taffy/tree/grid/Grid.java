package dev.vfyjxf.taffy.tree.grid;

import dev.vfyjxf.taffy.style.GridRepetition;
import dev.vfyjxf.taffy.style.GridTemplateComponent;
import dev.vfyjxf.taffy.geometry.AbsoluteAxis;
import dev.vfyjxf.taffy.geometry.FloatPoint;
import dev.vfyjxf.taffy.geometry.FloatRect;
import dev.vfyjxf.taffy.geometry.FloatSize;
import dev.vfyjxf.taffy.geometry.TaffyLine;
import dev.vfyjxf.taffy.geometry.TaffyRect;
import dev.vfyjxf.taffy.geometry.TaffySize;
import dev.vfyjxf.taffy.style.AlignContent;
import dev.vfyjxf.taffy.style.AlignItems;
import dev.vfyjxf.taffy.style.AvailableSpace;
import dev.vfyjxf.taffy.style.BoxGenerationMode;
import dev.vfyjxf.taffy.style.BoxSizing;
import dev.vfyjxf.taffy.style.GridPlacement;
import dev.vfyjxf.taffy.style.LanesStyle;
import dev.vfyjxf.taffy.style.LengthPercentageAuto;
import dev.vfyjxf.taffy.style.Overflow;
import dev.vfyjxf.taffy.style.SubgridLineNames;
import dev.vfyjxf.taffy.style.TaffyDimension;
import dev.vfyjxf.taffy.style.TaffyDirection;
import dev.vfyjxf.taffy.style.TaffyDisplay;
import dev.vfyjxf.taffy.style.TaffyPosition;
import dev.vfyjxf.taffy.style.TaffyStyle;
import dev.vfyjxf.taffy.tree.CollapsibleMarginSet;
import dev.vfyjxf.taffy.tree.Layout;
import dev.vfyjxf.taffy.tree.LayoutComputer;
import dev.vfyjxf.taffy.tree.LayoutInput;
import dev.vfyjxf.taffy.tree.LayoutOutput;
import dev.vfyjxf.taffy.tree.NodeId;
import dev.vfyjxf.taffy.tree.RunMode;
import dev.vfyjxf.taffy.tree.SizingMode;
import dev.vfyjxf.taffy.tree.TaffyTree;
import dev.vfyjxf.taffy.util.ContentSizeUtil;
import dev.vfyjxf.taffy.util.Resolve;
import dev.vfyjxf.taffy.util.TaffyMath;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static dev.vfyjxf.taffy.geometry.AbsoluteAxis.HORIZONTAL;
import static dev.vfyjxf.taffy.geometry.AbsoluteAxis.VERTICAL;
import static java.lang.Float.NaN;

/**
 * Lays out one grid container.
 *
 * <pre>{@code
 * LayoutOutput output = new Grid(layoutComputer, node, inputs).compute();
 * }</pre>
 *
 * <p>Ported from Taffy's {@code compute/grid/mod.rs} and {@code alignment.rs}, MIT: place the items, size the columns,
 * size the rows, size either again where the other changed what it needs, then line the tracks and the items up.</p>
 *
 * <p>Subgrids are CrystalGUI's. While a grid sizes its tracks, each item that shares them has a {@code Grid} of its own
 * that only knows its items' places. Those items join the ones being sized. The subgrid's own layout then starts from
 * tracks that are already placed ({@link SubgridTracks}).</p>
 */
public final class Grid {

    private static final TaffyLine<Boolean> NO_COLLAPSE = new TaffyLine<>(false, false);

    /** The height the style gives, or NaN: unlike {@code outer}, not one the parent passed back. */
    private final float definiteHeight;
    private final LayoutComputer layout;
    private final TaffyTree tree;
    private final NodeId node;
    private final TaffyStyle style;
    private final LayoutInput inputs;
    private final boolean rightToLeft, bottomUp;
    private final Map<Long, Float> inheritedShims;

    private final FloatRect padding;
    private final FloatRect border;
    /** Border, padding and scrollbar. */
    private final FloatRect inset;
    private final float scrollbarWidth;
    private final float scrollbarHeight;
    private final FloatSize paddingBorder;
    private final FloatSize min;
    private final FloatSize max;
    /** Its size where its parent or its style says it, before and after its limits. */
    private final FloatSize wanted;
    private final FloatSize outer;
    private final FloatSize innerMin;
    private final FloatSize innerMax;
    private final TaffySize<AvailableSpace> available;

    private final GridAxis columns;
    private final GridAxis rows;
    private GridNames names;
    private final List<GridItem> items = new ArrayList<>();
    private boolean anySubgrids;
    private Map<Long, Float> shims = Map.of();

    public Grid(LayoutComputer layout, NodeId node, LayoutInput inputs) {
        this(layout, node, inputs, layout.getTree().subgridTracks(node));
    }

    private Grid(LayoutComputer layout, NodeId node, LayoutInput inputs, SubgridTracks shared) {
        this.layout = layout;
        this.tree = layout.getTree();
        this.node = node;
        this.style = tree.getStyle(node);
        this.inputs = inputs;
        this.rightToLeft = layout.resolveDirection(node) == TaffyDirection.RTL;
        this.bottomUp = style.gridRowsReversed;
        this.inheritedShims = shared == null ? Map.of() : shared.baselineShims;

        FloatSize parent = inputs.parentSize();
        padding = Resolve.resolveRectOrZero(style.getPadding(), parent.width);
        border = Resolve.resolveRectOrZero(style.getBorder(), parent.width);
        FloatRect edges = padding.add(border);
        paddingBorder = edges.sumAxes();
        scrollbarWidth = style.getOverflow().y == Overflow.SCROLL ? style.getScrollbarWidth() : 0f;
        scrollbarHeight = style.getOverflow().x == Overflow.SCROLL ? style.getScrollbarWidth() : 0f;
        inset = new FloatRect(edges.left + (rightToLeft ? scrollbarWidth : 0f),
            edges.right + (rightToLeft ? 0f : scrollbarWidth), edges.top + (style.scrollbarAtTop ? scrollbarHeight : 0f),
            edges.bottom + (style.scrollbarAtTop ? 0f : scrollbarHeight));

        FloatSize adjustment = style.getBoxSizing() == BoxSizing.CONTENT_BOX ? paddingBorder : FloatSize.zero();
        min = resolve(style.getMinSize(), parent, adjustment);
        max = resolve(style.getMaxSize(), parent, adjustment);
        FloatSize preferred = inputs.sizingMode() == SizingMode.INHERENT_SIZE
            ? resolve(style.getSize(), parent, adjustment) : FloatSize.none();
        FloatSize known = inputs.knownDimensions();
        wanted = new FloatSize(Float.isNaN(known.width) ? preferred.width : known.width,
            Float.isNaN(known.height) ? preferred.height : known.height);
        outer = limited(wanted);
        FloatSize styled = resolve(style.getSize(), parent, adjustment);
        definiteHeight = Float.isNaN(styled.height) ? Float.NaN : limited(styled).height;
        FloatSize insets = inset.sumAxes();
        innerMin = Resolve.maybeSubSize(min, insets);
        innerMax = Resolve.maybeSubSize(max, insets);
        available = new TaffySize<>(
            available(outer.width, inputs.availableSpace().width, min.width, max.width, paddingBorder.width, insets.width),
            available(outer.height, inputs.availableSpace().height, min.height, max.height, paddingBorder.height, insets.height));

        columns = axis(HORIZONTAL, shared == null ? null : shared.columns);
        rows = axis(VERTICAL, shared == null ? null : shared.rows);
    }

    private FloatSize resolve(TaffySize<TaffyDimension> size, FloatSize parent, FloatSize adjustment) {
        return Resolve.maybeAddSize(Resolve.maybeApplyAspectRatio(Resolve.maybeResolveSize(size, parent),
            style.getAspectRatio()), adjustment);
    }

    private FloatSize limited(FloatSize size) {
        return Resolve.maybeMaxSize(Resolve.maybeClampSize(size, min, max), paddingBorder);
    }

    private static AvailableSpace available(float outer, AvailableSpace offered, float min, float max, float least,
                                            float inset) {
        if (Float.isNaN(outer)) {
            if (!offered.isDefinite()) return offered;
            outer = Math.max(TaffyMath.clamp(offered.getValue(), min, max), least);
        }
        return AvailableSpace.definite(outer - inset);
    }

    private GridAxis axis(AbsoluteAxis of, SubgridAxis inherited) {
        boolean across = of == HORIZONTAL;
        TemplateTracks template = style.lanes != null && style.lanes.columns() != across
            ? new TemplateTracks(style) : new TemplateTracks(style, of);
        GridAxis axis = new GridAxis(of, template);
        axis.gapNormal = across ? style.columnGapNormal : style.rowGapNormal;
        SubgridLineNames own = across ? style.gridTemplateColumnsSubgrid : style.gridTemplateRowsSubgrid;
        if (own != null && inherited != null) axis.inherited = inherited;
        FloatRect margin = Resolve.resolveRectLpaOrZero(style.getMargin(), inputs.parentSize().width);
        axis.edgeStart = across ? rightToLeft ? margin.right + inset.right : margin.left + inset.left
            : bottomUp ? margin.bottom + inset.bottom : margin.top + inset.top;
        axis.edgeEnd = across ? rightToLeft ? margin.left + inset.left : margin.right + inset.right
            : bottomUp ? margin.top + inset.top : margin.bottom + inset.bottom;
        return axis;
    }

    private GridAxis axis(AbsoluteAxis axis) {
        return axis == HORIZONTAL ? columns : rows;
    }

    // Building

    /** The grid of {@code item}, one of {@code parent}'s that shares its tracks: its items, for the parent to size. */
    private static Grid of(Grid parent, GridItem item, SubgridTracks shared) {
        LayoutInput inputs = new LayoutInput(RunMode.PERFORM_LAYOUT, SizingMode.INHERENT_SIZE, parent.inputs.axis(),
            FloatSize.none(), FloatSize.none(), new TaffySize<>(AvailableSpace.MAX_CONTENT, AvailableSpace.MAX_CONTENT),
            NO_COLLAPSE);
        Grid grid = new Grid(parent.layout, item.node, inputs, shared);
        for (AbsoluteAxis axis : AbsoluteAxis.values()) {
            if (!item.span(axis).subgrid) continue;
            GridAxis along = grid.axis(axis);
            along.owner = parent.axis(axis);
            along.self = item;
            along.opposite = axis == HORIZONTAL ? grid.rightToLeft != parent.rightToLeft : grid.bottomUp != parent.bottomUp;
        }
        grid.build();
        return grid;
    }

    /** Set on the grid that only sizes a lane's intrinsic repeat: every item in every lane, whatever places it. */
    private boolean probing;

    /**
     * Sizes the tracks of an intrinsic {@code repeat()} with enough repetitions for every item to span any of them, as
     * CSS Grid 3 does, so the real grid can count its repetitions.
     */
    private void measureRepeat(AbsoluteAxis of, TemplateTracks template) {
        Grid probe = new Grid(layout, node, inputs, null);
        probe.probing = true;
        GridRepetition repeat = template.intrinsic();
        int widest = 1;
        GridNames lines = new GridNames(style, columns.template.components, 1, rows.template.components, 1, null, null);
        for (NodeId child : tree.getChildren(node)) {
            TaffyLine<GridPlacement> placement = of == HORIZONTAL ? tree.getStyle(child).gridColumn : tree.getStyle(child).gridRow;
            widest = Math.max(widest, length(lines.resolve(of, placement)));
        }
        int tracks = repeat.getTrackCount();
        probe.axis(of).template.probes = 2 + Math.max(0, widest - 2) / tracks;
        probe.build();
        probe.size(of);
        float[] sizes = new float[tracks];
        GridAxis along = probe.axis(of);
        int before = along.counts.before;
        for (GridTemplateComponent component : template.components) {
            if (component.isSingle()) before++;
            else if (component.getRepeat().isAutoRepetition()) break;
            else before += component.getRepeat().getCount() * component.getRepeat().getTrackCount();
        }
        for (int i = 0; i < probe.axis(of).template.repeats * tracks; i++) {
            int at = 2 * (before + i) + 1;
            if (at >= along.list.tracks.length) break;
            GridTrack track = along.list.tracks[at];
            float size = Float.isInfinite(track.fitContentLimitedGrowthLimit()) ? track.baseSize : track.fitContentLimitedGrowthLimit();
            sizes[i % tracks] = Math.max(sizes[i % tracks], size);
        }
        template.measured = sizes;
    }

    private void build() {
        FloatSize insets = inset.sumAxes();
        for (AbsoluteAxis of : AbsoluteAxis.values()) {
            GridAxis axis = axis(of);
            if (axis.inherited != null) continue;
            float size = outer.get(of);
            boolean filled = !Float.isNaN(size) || !Float.isNaN(max.get(of));
            if (Float.isNaN(size)) size = Float.isNaN(max.get(of)) ? min.get(of) : max.get(of);
            size = Math.max(TaffyMath.clamp(size, min.get(of), max.get(of)), paddingBorder.get(of));
            if (style.lanes != null && !probing && axis.template.intrinsic() != null) measureRepeat(of, axis.template);
            axis.template.resolve(Float.isNaN(size) ? NaN : size - insets.get(of), filled);
        }
        names = new GridNames(style, columns.template.components, columns.template.repeats, rows.template.components,
            rows.template.repeats, columns.inherited, rows.inherited);
        int explicitColumns = explicit(columns), explicitRows = explicit(rows);

        List<NodeId> children = tree.getChildren(node);
        for (int i = 0; i < children.size(); i++) {
            NodeId child = children.get(i);
            TaffyStyle childStyle = tree.getStyle(child);
            if (childStyle.getBoxGenerationMode() == BoxGenerationMode.NONE
                || childStyle.getPosition() == TaffyPosition.ABSOLUTE) continue;
            GridItem item = new GridItem(child, childStyle, i, style.getAlignItems(), style.justifyItems, opposes(child));
            item.wantedColumns = wanted(columns, item, childStyle.gridColumn, childStyle.gridTemplateColumnsSubgrid);
            item.wantedRows = wanted(rows, item, childStyle.gridRow, childStyle.gridTemplateRowsSubgrid);
            if (style.lanes != null) item.columns().subgrid = item.rows().subgrid = false;
            anySubgrids |= item.isSubgrid();
            items.add(item);
        }
        if (style.lanes != null) spread(style.lanes.columns() ? columns : rows, style.lanes.columns() ? explicitColumns : explicitRows);
        Set<AbsoluteAxis> shared = EnumSet.noneOf(AbsoluteAxis.class);
        if (columns.inherited != null) shared.add(HORIZONTAL);
        if (rows.inherited != null) shared.add(VERTICAL);
        CellOccupancy cells = GridPlacer.place(items, explicitColumns, explicitRows, style.gridAutoFlow, shared);
        track(columns, cells);
        track(rows, cells);
        for (GridItem item : items) {
            columns.cover(item);
            rows.cover(item);
        }
        if (!anySubgrids) return;
        for (GridItem item : items) {
            if (item.isSubgrid()) item.grid = of(this, item, handed(item, Map.of()));
        }
    }

    /**
     * CrystalGUI: a grid-lanes container sizes its tracks with a copy of each unpinned item in every place it could go,
     * as Chromium's virtual items do. The items themselves are kept aside, to be stacked once the tracks are sized.
     */
    private void spread(GridAxis lanes, int explicit) {
        AbsoluteAxis axis = lanes.axis, stacking = axis.other();
        int first = 0, last = explicit, widest = 0, unpinned = 0;
        for (GridItem item : items) {
            Placement wanted = item.wanted(axis);
            if (wanted.isDefinite() && !probing) {
                first = Math.min(first, wanted.firstLine());
                last = Math.max(last, wanted.lastLine());
            } else {
                widest = Math.max(widest, length(wanted));
                unpinned += length(wanted);
            }
        }
        last = Math.min(Math.max(last, first + widest), TrackCounts.MAX_TRACKS);
        int[] autoFit = lanes.template.autoFit();
        stacked = new ArrayList<>(items);
        // Lanes fill in order-modified document order, not the order the grid's placement took them in
        stacked.sort(Comparator.comparingInt(item -> item.order));
        items.clear();
        for (GridItem item : stacked) {
            item.wanted(stacking, Placement.lines(0, 1));
            Placement wanted = item.wanted(axis);
            if (wanted.isDefinite() && !probing) {
                items.add(copy(item, wanted));
                continue;
            }
            int span = length(wanted);
            for (int at = first; at + span <= last; at++) {
                // auto-fit keeps no more tracks than the unpinned items could cover
                if (autoFit != null && !probing && at < autoFit[0] + autoFit[1] && at + span > autoFit[0] && at + span > unpinned) continue;
                items.add(copy(item, Placement.lines(at, at + span)));
            }
        }
    }

    private static int length(Placement wanted) {
        return wanted.isDefinite() ? wanted.lastLine() - wanted.firstLine() : wanted.span();
    }

    private GridItem copy(GridItem item, Placement along) {
        AbsoluteAxis axis = style.lanes.columns() ? HORIZONTAL : VERTICAL;
        // Its size is measured as it will be along the stacking axis, where it isn't stretched
        GridItem copy = new GridItem(item.node, item.style, item.order,
            axis == VERTICAL ? style.getAlignItems() : AlignItems.START,
            axis == HORIZONTAL ? style.justifyItems : AlignItems.START, opposes(item.node));
        copy.laneBasis = stackingBasis(axis.other());
        copy.wanted(axis, along);
        copy.wanted(axis.other(), item.wanted(axis.other()));
        return copy;
    }

    /**
     * The content size items resolve their stacking percentages against, or NaN: a height the style gives, or a width
     * however it came, as a block's is.
     */
    private float stackingBasis(AbsoluteAxis stacking) {
        float size = stacking == HORIZONTAL ? outer.width : definiteHeight;
        return Float.isNaN(size) ? Float.NaN : Math.max(0f, size - inset.sumAxes().get(stacking));
    }

    private int explicit(GridAxis axis) {
        int tracks = axis.inherited != null ? axis.inherited.span
            : Math.min(TrackCounts.MAX_TRACKS, Math.max(axis.template.count, names.areaTracks(axis.axis)));
        names.setExplicit(axis.axis, tracks);
        return tracks;
    }

    private Placement wanted(GridAxis axis, GridItem item, TaffyLine<GridPlacement> placement,
                             SubgridLineNames subgrid) {
        Placement wanted = names.resolve(axis.axis, placement);
        if (subgrid != null && item.style.getDisplay() == TaffyDisplay.GRID) {
            item.span(axis.axis).subgrid = true;
        }
        if (axis.inherited != null && !wanted.isDefinite()) wanted.clampTo(axis.inherited.span);
        return wanted;
    }

    private void track(GridAxis axis, CellOccupancy cells) {
        TrackCounts counts = cells.counts(axis.axis);
        if (axis.inherited != null) {
            int span = axis.inherited.span;
            for (GridItem item : items) {
                GridSpan at = item.span(axis.axis);
                int start = Math.max(0, Math.min(span - 1, at.start));
                at.place(start, Math.max(start + 1, Math.min(span, at.end)));
            }
            counts = new TrackCounts(0, span, 0);
        }
        axis.counts = counts;
        if (axis.owner != null) {
            axis.share();
            return;
        }
        axis.own(axis.template.build(counts, cells, axis.axis));
        float size = outer.get(axis.axis);
        axis.list.innerSize = Float.isNaN(size) ? NaN : size - inset.sumAxes().get(axis.axis);
        if (axis.inherited != null && axis.inherited.starts != null) {
            axis.placed = true;
            axis.place();
        }
    }

    // Sizing

    /** Every item on {@code axis}' tracks, subgrids' items included, with the edges the subgrids add to them. */
    private List<GridItem> sharing(AbsoluteAxis axis) {
        if (!anySubgrids) return items;
        List<GridItem> all = new ArrayList<>(items.size() * 2);
        collect(axis, all, null);
        return all;
    }

    /** @param edges gets what the subgrids have at each track, or null */
    private void collect(AbsoluteAxis axis, List<GridItem> into, float[] edges) {
        for (GridItem item : items) {
            if (!item.span(axis).subgrid) {
                into.add(item);
                continue;
            }
            GridAxis shared = item.grid.axis(axis);
            for (GridItem inner : item.grid.items) shared.addEdges(inner);
            if (edges != null) shared.addEdges(edges);
            item.grid.collect(axis, into, edges);
        }
    }

    private void size(AbsoluteAxis axis) {
        GridAxis along = axis(axis), across = axis(axis.other());
        if (!along.ownsTracks()) return;
        if (style.lanes != null && style.lanes.columns() != (axis == HORIZONTAL)) return;
        List<GridItem> all = items;
        float[] edges = null;
        if (anySubgrids) {
            all = new ArrayList<>(items.size() * 2);
            edges = new float[along.list.tracks.length];
            collect(axis, all, edges);
        }
        for (GridItem item : all) item.span(axis).readTracks();
        for (GridItem item : all) item.span(axis.other()).readTracks();
        TrackSizing.run(layout, axis, along.list, all, innerMin.get(axis), innerMax.get(axis), available.get(axis),
            alignment(axis), across.list, alignment(axis.other()), edges);
    }

    private AlignContent alignment(AbsoluteAxis axis) {
        AlignContent alignment = axis == HORIZONTAL ? style.justifyContent : style.alignContent;
        return alignment == null || alignment == AlignContent.AUTO ? AlignContent.STRETCH
            : alignment.physical(axis == HORIZONTAL, rightToLeft).keyword();
    }

    private boolean safe(AbsoluteAxis axis) {
        AlignContent alignment = axis == HORIZONTAL ? style.justifyContent : style.alignContent;
        return alignment != null && alignment.isSafe();
    }

    /** Whether an item's own start is this grid's end, along the inline axis. */
    private boolean opposes(NodeId item) {
        return rightToLeft != (layout.resolveDirection(item) == TaffyDirection.RTL);
    }

    /** Tells each subgrid what it shares, as far as it is known, so it can be measured and laid out. */
    private void hand() {
        if (!anySubgrids) return;
        for (GridItem item : items) {
            if (!item.isSubgrid()) continue;
            tree.setSubgridTracks(item.node, handed(item, rows.inherited != null ? inheritedShims : shims));
            item.grid.shims = shims;
            item.grid.hand();
        }
    }

    private SubgridTracks handed(GridItem item, Map<Long, Float> shims) {
        boolean opposite = rightToLeft != (layout.resolveDirection(item.node) == TaffyDirection.RTL);
        return new SubgridTracks(item.span(HORIZONTAL).subgrid ? columns.hand(names, item, opposite) : null,
            item.span(VERTICAL).subgrid ? rows.hand(names, item, bottomUp != tree.getStyle(item.node).gridRowsReversed) : null, shims);
    }

    /** Sizes the columns of each subgrid that shares only rows, whose items need their widths before those are sized. */
    private void sizeSubgridColumns() {
        if (!anySubgrids) return;
        for (GridItem item : items) {
            if (!item.span(VERTICAL).subgrid) continue;
            Grid grid = item.grid;
            if (!item.span(HORIZONTAL).subgrid) {
                float width = item.width(layout, new FloatSize(item.span(HORIZONTAL).sizedLength(), NaN));
                grid.outer.width = width;
                grid.columns.list.innerSize = width - grid.inset.horizontalAxisSum();
                grid.available.width = AvailableSpace.definite(grid.columns.list.innerSize);
                for (GridItem inner : grid.sharing(HORIZONTAL)) inner.forget(HORIZONTAL);
                grid.size(HORIZONTAL);
                grid.hand();
            }
            grid.sizeSubgridColumns();
        }
    }

    /**
     * Works out how far each item sharing a baseline moves to its row's: down from the top of the row it starts in for
     * {@code baseline}, up from the bottom of the row it ends in for {@code last baseline}.
     */
    private void alignBaselines() {
        if (rows.placed) {
            for (GridItem item : items) item.setBaselineShim(inheritedShims.getOrDefault(item.node.getId(), 0f));
            return;
        }
        Map<Integer, List<GridItem>> byRow = null;
        for (GridItem item : sharing(VERTICAL)) {
            if (!item.alignsBaseline()) continue;
            if (byRow == null) byRow = new HashMap<>();
            // one group a row for each side, a last baseline's keyed below zero
            int key = item.alignSelf == AlignItems.LAST_BASELINE ? -item.span(VERTICAL).to : item.span(VERTICAL).from;
            byRow.computeIfAbsent(key, row -> new ArrayList<>()).add(item);
        }
        if (byRow == null) return;
        // the columns' are already in it
        if (anySubgrids) shims = new HashMap<>(shims);
        for (List<GridItem> row : byRow.values()) {
            float[] baselines = new float[row.size()];
            float lowest = Float.NEGATIVE_INFINITY;
            for (int i = 0; i < baselines.length && baselines.length > 1; i++) {
                GridItem item = row.get(i);
                item.setBaselineShim(0f);
                FloatSize area = new FloatSize(style.lanes != null ? stackingBasis(HORIZONTAL) : item.span(HORIZONTAL).sizedLength(), NaN);
                float room = GridItem.room(area.width, item.margins(area.width).width);
                LayoutOutput output = layout.performChildLayout(item.node, item.known(area), area,
                    new TaffySize<>(AvailableSpace.definite(room), AvailableSpace.minContent()), SizingMode.INHERENT_SIZE,
                    NO_COLLAPSE);
                boolean last = item.alignSelf == AlignItems.LAST_BASELINE;
                float baseline = last ? output.lastBaselines().y : output.firstBaselines().y;
                baseline = baselineOf(item, baseline, output.size().height);
                // from the row's edge the group hangs from
                baselines[i] = last
                    ? item.span(VERTICAL).extraEnd + Resolve.resolveLpaOrZero(item.style.getMargin().bottom, area.width)
                        + output.size().height - baseline
                    : item.span(VERTICAL).extraStart + Resolve.resolveLpaOrZero(item.style.getMargin().top, area.width)
                        + baseline;
                lowest = Math.max(lowest, baselines[i]);
            }
            for (int i = 0; i < baselines.length && baselines.length > 1; i++) {
                GridItem item = row.get(i);
                item.setBaselineShim(lowest - baselines[i]);
                item.forget(VERTICAL);
                if (anySubgrids) shims.put(item.node.getId(), item.baselineShim);
            }
        }
        hand();
    }

    /**
     * {@link #alignBaselines} along the columns, which only a vertical box has a baseline for: {@code justify-self:
     * baseline} groups by the column line on its block-start side, {@code last baseline} by the one opposite.
     */
    private void alignColumnBaselines() {
        if (columns.placed) {
            for (GridItem item : items) item.columnShim = inheritedShims.getOrDefault(columnKey(item), 0f);
            for (GridItem item : items) item.columnShimRight = atRight(item);
            return;
        }
        Map<Integer, List<GridItem>> byColumn = null;
        for (GridItem item : sharing(HORIZONTAL)) {
            if (item.style.blockStartsRight == null || !item.justifyLast && item.justifySelf != AlignItems.BASELINE) continue;
            if (byColumn == null) byColumn = new HashMap<>();
            item.columnShimRight = atRight(item);
            GridSpan span = item.span(HORIZONTAL);
            int key = item.columnShimRight != rightToLeft ? -span.to : span.from;
            byColumn.computeIfAbsent(key, column -> new ArrayList<>()).add(item);
        }
        if (byColumn == null) return;
        if (anySubgrids) shims = new HashMap<>(shims);
        for (List<GridItem> column : byColumn.values()) {
            float[] baselines = new float[column.size()];
            float furthest = Float.NEGATIVE_INFINITY;
            for (int i = 0; i < baselines.length; i++) {
                GridItem item = column.get(i);
                item.columnShim = 0f;
                FloatSize area = FloatSize.none();
                float width = item.width(layout, area);
                float own = item.justifyLast ? item.style.lastBlockBaseline : item.style.blockBaseline;
                // A horizontal grid's baseline is alphabetic, so a box with none has it at its line-under edge, the left
                if (Float.isNaN(own)) own = item.columnShimRight ? width : 0f;
                GridSpan span = item.span(HORIZONTAL);
                boolean endSide = item.columnShimRight != rightToLeft;
                LengthPercentageAuto margin = item.columnShimRight ? item.style.getMargin().right : item.style.getMargin().left;
                baselines[i] = (endSide != span.flipped ? span.extraEnd : span.extraStart) + Resolve.resolveLpaOrZero(margin, 0f) + own;
                furthest = Math.max(furthest, baselines[i]);
            }
            for (int i = 0; i < baselines.length; i++) {
                GridItem item = column.get(i);
                item.columnShim = furthest - baselines[i];
                item.forget(HORIZONTAL);
                if (anySubgrids) shims.put(columnKey(item), item.columnShim);
            }
        }
        hand();
    }

    private static boolean atRight(GridItem item) {
        return item.style.blockStartsRight != null && item.style.blockStartsRight != item.justifyLast;
    }

    /** Where a column's shim is kept among the rows', which go by the node's own id. */
    private static long columnKey(GridItem item) {
        return -item.node.getId() - 1;
    }

    private void afterColumns() {
        hand();
        sizeSubgridColumns();
        alignBaselines();
    }

    /** Whether any item asks for something else along {@code axis} now that the other one is sized. */
    private boolean contributionsChanged(AbsoluteAxis axis) {
        if (!axis(axis).ownsTracks()) return false;
        boolean changed = false;
        for (GridItem item : sharing(axis)) {
            if (item.span(axis).crossesIntrinsic) changed |= item.remeasure(layout, axis);
        }
        return changed;
    }

    private void forget(AbsoluteAxis axis) {
        for (GridItem item : sharing(axis)) item.forget(axis);
    }

    private float outerSize(AbsoluteAxis axis) {
        float size = wanted.get(axis);
        if (Float.isNaN(size)) size = axis(axis).list.total() + inset.sumAxes().get(axis);
        return Math.max(TaffyMath.clamp(size, min.get(axis), max.get(axis)), paddingBorder.get(axis));
    }

    public LayoutOutput compute() {
        boolean measuring = inputs.runMode() == RunMode.COMPUTE_SIZE;
        if (measuring && !Float.isNaN(outer.width) && !Float.isNaN(outer.height)) return LayoutOutput.fromOuterSize(outer);

        build();
        hand();
        if (style.lanes != null) return stack(measuring);
        alignColumnBaselines();
        size(HORIZONTAL);
        if (Float.isNaN(columns.list.innerSize)) columns.list.innerSize = columns.list.total();
        afterColumns();
        for (GridItem item : sharing(VERTICAL)) item.forgetArea();
        size(VERTICAL);

        FloatSize size = new FloatSize(outerSize(HORIZONTAL), outerSize(VERTICAL));
        FloatSize content = content(size);
        sizeAgain(size, content);
        if (measuring) return LayoutOutput.fromOuterSize(size);
        if (columns.ownsTracks()) align(columns, content.width);
        if (rows.ownsTracks()) align(rows, content.height);
        origins(size);
        hand();

        for (GridItem item : items) place(item);
        placeRest(size);
        if (tree.watchingGridTracks(node)) tree.setGridTracks(node, trackLines());
        return new LayoutOutput(size, contentSize(), new FloatPoint(NaN, baseline()), CollapsibleMarginSet.ZERO,
            CollapsibleMarginSet.ZERO, false, new FloatPoint(NaN, lastBaseline()));
    }

    // Grid lanes

    /** The items of a grid-lanes container, in order: {@link #items} holds the copies its tracks were sized with. */
    private List<GridItem> stacked;

    /** Set while a measuring run stacks the items, which must leave their layouts alone. */
    private boolean measuringLanes;
    private float measuredLength;

    private LayoutOutput stack(boolean measuring) {
        measuringLanes = measuring;
        LanesStyle lanes = style.lanes;
        AbsoluteAxis axis = lanes.columns() ? HORIZONTAL : VERTICAL, stacking = axis.other();
        GridAxis along = axis(axis), over = axis(stacking);
        // Row lanes share baselines a lane: the copies make room in the tracks, then the items are shifted where they went
        if (!lanes.columns()) alignBaselines();
        size(axis);
        float outerAlong = outerSize(axis);
        float contentAlong = Math.max(0f, outerAlong - inset.sumAxes().get(axis));
        along.list.innerSize = contentAlong;
        if (Float.isNaN(outer.get(axis)) && along.list.usesPercentage()) {
            forget(axis);
            size(axis);
        }
        align(along, contentAlong);

        // The items in place of their copies, and the lanes' own origin
        items.clear();
        items.addAll(stacked);
        float[] sizes = new float[along.list.tracks.length / 2];
        boolean[] collapsed = new boolean[sizes.length];
        for (int i = 0; i < sizes.length; i++) {
            GridTrack track = along.list.tracks[2 * i + 1];
            sizes[i] = track.baseSize;
            collapsed[i] = track.collapsed;
        }
        float tolerance = Float.isNaN(lanes.tolerancePercent()) ? lanes.tolerance() : lanes.tolerancePercent() * contentAlong;
        RunningPositions positions = new RunningPositions(sizes, collapsed, tolerance, lanes.trackReverse(), lanes.dense());

        float known = outer.get(stacking);
        float fixed = Float.isNaN(known) ? Float.NaN : Math.max(0f, known - inset.sumAxes().get(stacking));
        float gap = Math.max(0f, GridTrack.resolve(stacking == HORIZONTAL ? style.getGap().width : style.getGap().height,
            Float.isNaN(fixed) ? 0f : fixed));

        float basis = stackingBasis(stacking);
        float alongStart = axis == HORIZONTAL
            ? rightToLeft ? outerAlong - inset.right - firstTrack(along) : inset.left + firstTrack(along)
            : bottomUp ? outerAlong - inset.bottom - firstTrack(along) : inset.top + firstTrack(along);
        along.list.origin(alongStart, axis == HORIZONTAL ? rightToLeft : bottomUp);

        int count = items.size();
        int[] laneOf = new int[count], spanOf = new int[count];
        float[] at = new float[count], length = new float[count];
        for (int i = 0; i < count; i++) {
            GridItem item = items.get(i);
            Placement wanted = item.wanted(axis);
            boolean pinned = wanted.isDefinite();
            int span = Math.max(1, Math.min(pinned ? wanted.lastLine() - wanted.firstLine() : wanted.span(), sizes.length));
            int lane = pinned ? Math.max(0, Math.min(sizes.length - span, along.counts.indexOf(wanted.firstLine()) / 2))
                : positions.choose(span);
            length[i] = lay(item, along, over, lane, span, basis, Float.NaN);
            float[] earlier = positions.opening(lane, span, length[i] + gap, pinned);
            if (earlier != null) {
                if ((int) earlier[0] != lane) {
                    lane = (int) earlier[0];
                    length[i] = lay(item, along, over, lane, span, basis, Float.NaN);
                }
                at[i] = earlier[1];
            } else {
                at[i] = positions.add(lane, span, Math.max(0f, length[i] + gap), pinned);
            }
            laneOf[i] = lane;
            spanOf[i] = span;
        }

        if (!lanes.columns()) alignBaselines();
        float used = count == 0 ? 0f : Math.max(0f, positions.longest() - gap);
        float outerStacking = wanted.get(stacking);
        if (Float.isNaN(outerStacking)) outerStacking = used + inset.sumAxes().get(stacking);
        outerStacking = Math.max(TaffyMath.clamp(outerStacking, min.get(stacking), max.get(stacking)), paddingBorder.get(stacking));
        float content = Math.max(0f, outerStacking - inset.sumAxes().get(stacking));
        FloatSize size = lanes.columns() ? new FloatSize(outerAlong, outerStacking) : new FloatSize(outerStacking, outerAlong);
        if (measuring) return LayoutOutput.fromOuterSize(size);

        float shift = shifted(stacking, content - used);
        boolean reversed = lanes.fillReverse() ^ (stacking == HORIZONTAL ? rightToLeft : bottomUp);
        float near = stacking == HORIZONTAL ? inset.left : inset.top;
        float first = Float.NaN, last = Float.NaN;
        for (int i = 0; i < count; i++) {
            GridItem item = items.get(i);
            // The room between it and the next item of its lanes, or the end
            float end = at[i] + length[i], next = Float.POSITIVE_INFINITY;
            for (int j = 0; j < count; j++) {
                if (j != i && laneOf[j] < laneOf[i] + spanOf[i] && laneOf[i] < laneOf[j] + spanOf[j] && at[j] >= end - 0.01f) {
                    next = Math.min(next, at[j] - gap);
                }
            }
            float free = Math.max(0f, (next == Float.POSITIVE_INFINITY ? content - shift : next) - end);
            AlignItems alignment = stacking == VERTICAL ? item.alignSelf : item.justifySelf;
            float position = at[i], room = length[i];
            if (alignment == AlignItems.STRETCH && stretchable(item, stacking) && free > 0f
                && !(stacking == HORIZONTAL && item.style.justifySelfNormal)) {
                room += free;
                lay(item, along, over, laneOf[i], spanOf[i], basis, room);
            } else {
                lay(item, along, over, laneOf[i], spanOf[i], basis, Float.NaN);
                if (alignment == AlignItems.CENTER) position += free / 2f;
                else if (alignment == AlignItems.END || alignment == AlignItems.FLEX_END) position += free;
            }
            float physical = near + (reversed ? content - shift - position - room : position + shift);
            Layout placed = tree.getUnroundedLayout(item.node);
            if (stacking == HORIZONTAL) {
                placed.location().x += physical;
            } else {
                placed.location().y += physical;
                item.containerBaseline += physical;
                item.containerLastBaseline += physical;
                if (at[i] <= 0.01f) first = Float.isNaN(first) ? item.containerBaseline : Math.min(first, item.containerBaseline);
                if (next == Float.POSITIVE_INFINITY) {
                    last = Float.isNaN(last) ? item.containerLastBaseline : Math.max(last, item.containerLastBaseline);
                }
            }
        }
        over.list.origin(stacking == HORIZONTAL ? rightToLeft ? size.width - inset.right : inset.left
            : bottomUp ? size.height - inset.bottom : inset.top, stacking == HORIZONTAL ? rightToLeft : bottomUp);
        placeRest(size);
        if (tree.watchingGridTracks(node)) tree.setGridTracks(node, trackLines());
        return new LayoutOutput(size, contentSize(), new FloatPoint(NaN, lanes.columns() ? first : baseline()),
            CollapsibleMarginSet.ZERO, CollapsibleMarginSet.ZERO, false,
            new FloatPoint(NaN, lanes.columns() ? last : lastBaseline()));
    }

    /** Lays a lane item out at the start of the stacking axis, and returns how long it is there, margins included. */
    private float lay(GridItem item, GridAxis along, GridAxis over, int lane, int span, float basis, float stretched) {
        int line = lane - along.counts.before;
        item.span(along.axis).place(line, line + span);
        item.span(over.axis).place(0, 1);
        along.cover(item);
        over.cover(item);
        item.laneRoom = stretched;
        float extent = along.list.extent(item.span(along.axis));
        float position = along.list.physical(along.list.tracks[item.span(along.axis).from + 1].position);
        boolean columns = along.axis == HORIZONTAL;
        if (columns ? rightToLeft : bottomUp) position -= extent;
        place(item, columns ? position : 0f, columns ? 0f : position,
            columns ? new FloatSize(extent, basis) : new FloatSize(basis, extent), false);
        if (measuringLanes) return measuredLength;
        Layout placed = tree.getUnroundedLayout(item.node);
        return columns ? placed.size().height + placed.margin().top + placed.margin().bottom
            : placed.size().width + placed.margin().left + placed.margin().right;
    }

    private static boolean stretchable(GridItem item, AbsoluteAxis axis) {
        TaffySize<TaffyDimension> size = item.style.getSize();
        return (axis == HORIZONTAL ? size.width : size.height).isAuto();
    }

    /** How far {@code justify-content} or {@code align-content} moves the whole stack. */
    private float shifted(AbsoluteAxis stacking, float free) {
        AlignContent alignment = alignment(stacking);
        if (free < 0f && safe(stacking)) return 0f;
        return switch (alignment) {
            case END, FLEX_END -> free;
            case CENTER -> free / 2f;
            case SPACE_AROUND, SPACE_EVENLY -> Math.max(0f, free) / 2f;
            default -> 0f;
        };
    }

    private FloatSize content(FloatSize size) {
        return new FloatSize(Math.max(0f, size.width - inset.horizontalAxisSum()),
            Math.max(0f, size.height - inset.verticalAxisSum()));
    }

    /** Sizes an axis again where a percentage now has something to be of, or the other axis changed what an item needs. */
    private void sizeAgain(FloatSize size, FloatSize content) {
        if (columns.ownsTracks()) columns.list.innerSize = content.width;
        if (rows.ownsTracks()) rows.list.innerSize = content.height;
        hand();
        boolean percentColumns = columns.list.usesPercentage(), percentRows = rows.list.usesPercentage();
        boolean columnsAgain = columns.ownsTracks() && Float.isNaN(outer.width) && percentColumns;
        boolean columnsChanged = false, rowsChanged = false;
        if (columnsAgain) forget(HORIZONTAL);
        else columnsChanged = contributionsChanged(HORIZONTAL);
        boolean rowsAgain = rows.ownsTracks() && Float.isNaN(outer.height) && percentRows;
        if (rowsAgain) forget(VERTICAL);
        if (columnsAgain || columnsChanged) {
            alignColumnBaselines();
            size(HORIZONTAL);
            afterColumns();
            if (!rowsAgain) rowsChanged = contributionsChanged(VERTICAL);
        }
        if (rowsAgain || rowsChanged) size(VERTICAL);
        if (columnsChanged && !percentColumns) size.width = outerSize(HORIZONTAL);
        if (rowsChanged && !percentRows) size.height = outerSize(VERTICAL);
        FloatSize now = content(size);
        content.width = now.width;
        content.height = now.height;
    }

    // Lining up

    private float firstTrack(GridAxis axis) {
        return axis.axis == HORIZONTAL ? alignedColumns : alignedRows;
    }

    private float alignedColumns;
    private float alignedRows;

    /** {@code justify-content} and {@code align-content}. */
    private void align(GridAxis axis, float content) {
        TrackList list = axis.list;
        int tracks = 0;
        for (GridTrack track : list.tracks) {
            if (!track.gutter && !track.collapsed) tracks++;
        }
        float free = content - list.total(), first = 0f, between = 0f;
        AlignContent alignment = alignment(axis.axis);
        if (tracks <= 1 || free <= 0f) {
            alignment = switch (alignment) {
                case STRETCH, SPACE_BETWEEN -> AlignContent.START;
                case SPACE_AROUND, SPACE_EVENLY -> free < 0f ? AlignContent.START : AlignContent.CENTER;
                default -> alignment;
            };
        }
        if (free < 0f && safe(axis.axis)) alignment = AlignContent.START;
        switch (alignment) {
            case END, FLEX_END -> first = free;
            case CENTER -> first = free / 2f;
            case SPACE_BETWEEN -> between = free / (tracks - 1);
            case SPACE_AROUND -> {
                between = free / tracks;
                first = between / 2f;
            }
            case SPACE_EVENLY -> first = between = free / (tracks + 1);
            default -> {
            }
        }
        list.position(between);
        if (axis.axis == HORIZONTAL) alignedColumns = first;
        else alignedRows = first;
    }

    private void origins(FloatSize size) {
        if (columns.placed) {
            float margin = columns.edgeStart - (rightToLeft ? inset.right : inset.left);
            columns.list.origin(rightToLeft ? size.width + margin : -margin, rightToLeft);
        } else {
            columns.list.origin(rightToLeft ? size.width - inset.right - firstTrack(columns) : inset.left + firstTrack(columns),
                rightToLeft);
        }
        if (rows.placed) {
            float margin = rows.edgeStart - (bottomUp ? inset.bottom : inset.top);
            rows.list.origin(bottomUp ? size.height + margin : -margin, bottomUp);
        } else {
            rows.list.origin(bottomUp ? size.height - inset.bottom - firstTrack(rows) : inset.top + firstTrack(rows), bottomUp);
        }
    }

    private static AlignItems alignment(AlignItems alignment, boolean sized) {
        return alignment != AlignItems.AUTO ? alignment : sized ? AlignItems.START : AlignItems.STRETCH;
    }

    /** Lays an item out in its cells. */
    private void place(GridItem item) {
        GridSpan across = item.span(HORIZONTAL), down = item.span(VERTICAL);
        FloatSize area = new FloatSize(across.list.extent(across), down.list.extent(down));
        float start = across.list.physical(across.list.tracks[across.from + 1].position);
        float top = down.list.physical(down.list.tracks[down.from + 1].position);
        place(item, rightToLeft ? start - area.width : start, bottomUp ? top - area.height : top, area, false);
    }

    private void place(GridItem item, float left, float top, FloatSize area, boolean absolute) {
        TaffyStyle style = item.style;
        float ratio = style.getAspectRatio();
        FloatRect inset = Resolve.maybeResolveRectLpa(style.getInset(), area.width);
        inset.top = style.getInset().top.maybeResolve(area.height);
        inset.bottom = style.getInset().bottom.maybeResolve(area.height);
        FloatRect padding = Resolve.resolveRectOrZero(style.getPadding(), area.width);
        FloatRect border = Resolve.resolveRectOrZero(style.getBorder(), area.width);
        FloatSize edges = padding.add(border).sumAxes();
        FloatSize adjustment = style.getBoxSizing() == BoxSizing.CONTENT_BOX ? edges : FloatSize.zero();
        FloatSize size = Resolve.maybeAddSize(Resolve.maybeApplyAspectRatio(
            Resolve.maybeResolveSize(style.getSize(), area), ratio), adjustment);
        FloatSize min = Resolve.maybeAddSize(Resolve.maybeResolveSize(style.getMinSize(), area), adjustment);
        min = Resolve.maybeApplyAspectRatio(new FloatSize(Float.isNaN(min.width) ? edges.width : Math.max(min.width, edges.width),
            Float.isNaN(min.height) ? edges.height : Math.max(min.height, edges.height)), ratio);
        FloatSize max = Resolve.maybeAddSize(Resolve.maybeApplyAspectRatio(
            Resolve.maybeResolveSize(style.getMaxSize(), area), ratio), adjustment);

        TaffyDimension widthStyle = style.getSize().width, heightStyle = style.getSize().height;
        boolean keywordWidth = GridItem.isKeyword(widthStyle), keywordHeight = GridItem.isKeyword(heightStyle);
        AlignItems justify = alignment(item.justifySelf, absolute || !Float.isNaN(size.width) || keywordWidth || style.getItemIsReplaced());
        AlignItems align = alignment(item.alignSelf, absolute || !Float.isNaN(size.height) || keywordHeight
            || !Float.isNaN(ratio) || style.getItemIsReplaced());
        // CrystalGUI: a lane item only fills its stacking axis when told to
        AbsoluteAxis stacking = this.style.lanes == null || absolute ? null : this.style.lanes.columns() ? VERTICAL : HORIZONTAL;
        if (stacking == VERTICAL) align = Float.isNaN(item.laneRoom) ? AlignItems.START : AlignItems.STRETCH;
        if (stacking == HORIZONTAL) justify = Float.isNaN(item.laneRoom) ? AlignItems.START : AlignItems.STRETCH;

        TaffyRect<LengthPercentageAuto> marginStyle = style.getMargin();
        FloatRect margin = Resolve.maybeResolveRectLpa(marginStyle, area.width);
        FloatRect fixed = Resolve.resolveRectLpaOrZero(marginStyle, area.width);
        float roomWidth = Math.max(0f, area.width - fixed.horizontalAxisSum());
        float roomHeight = Math.max(0f, area.height - fixed.verticalAxisSum() - item.baselineShim);
        if (stacking == VERTICAL) roomHeight = item.laneRoom - fixed.verticalAxisSum();
        if (stacking == HORIZONTAL) roomWidth = item.laneRoom - fixed.horizontalAxisSum();

        float width = size.width, height = size.height;
        // CrystalGUI: along a row lane, an item not told to stretch is as wide as its content
        if (stacking == HORIZONTAL && Float.isNaN(item.laneRoom) && Float.isNaN(width) && !keywordWidth && Float.isNaN(ratio)
            && !style.getItemIsReplaced()) {
            width = TaffyMath.clamp(layout.resolveContentWidth(item.node, TaffyDimension.fitContent(), size, area,
                area.width - fixed.horizontalAxisSum()).width, min.width, max.width);
        }
        if (item.span(HORIZONTAL).subgrid && !absolute) {
            width = roomWidth;
        } else if (Float.isNaN(width)) {
            if (absolute && !Float.isNaN(inset.left) && !Float.isNaN(inset.right) && !keywordWidth) {
                width = Math.max(0f, roomWidth - inset.left - inset.right);
            } else if (keywordWidth) {
                width = widthStyle.isStretch() ? roomWidth
                    : layout.resolveContentWidth(item.node, widthStyle, size, area, roomWidth).width;
            } else if (!absolute && justify == AlignItems.STRETCH && !Float.isNaN(margin.left) && !Float.isNaN(margin.right)) {
                width = roomWidth;
            }
        }
        FloatSize both = Resolve.maybeApplyAspectRatio(new FloatSize(width, height), ratio);
        width = both.width;
        height = both.height;
        if (item.span(VERTICAL).subgrid && !absolute) {
            height = style.sizeContained ? 0f : roomHeight;
        } else if (Float.isNaN(height)) {
            if (absolute && !Float.isNaN(inset.top) && !Float.isNaN(inset.bottom) && !keywordHeight) {
                height = Math.max(0f, roomHeight - inset.top - inset.bottom);
            } else if (keywordHeight) {
                if (heightStyle.isStretch()) height = roomHeight;
            } else if (!absolute && align == AlignItems.STRETCH && !Float.isNaN(margin.top) && !Float.isNaN(margin.bottom)) {
                height = roomHeight;
            }
        }
        both = Resolve.maybeClampSize(Resolve.maybeApplyAspectRatio(new FloatSize(width, height), ratio), min, max);
        if (!absolute) {
            if (item.span(HORIZONTAL).subgrid) both.width = roomWidth;
            if (item.span(VERTICAL).subgrid) both.height = height;
        }

        TaffySize<AvailableSpace> space = new TaffySize<>(room(roomWidth), room(roomHeight));
        if (absolute && (Float.isNaN(both.width) || Float.isNaN(both.height))) {
            FloatSize measured = layout.measureChildSize(item.node, both, area, space, SizingMode.INHERENT_SIZE, NO_COLLAPSE);
            boolean byContent = Float.isNaN(both.height);
            both = Resolve.maybeClampSize(new FloatSize(Float.isNaN(both.width) ? measured.width : both.width,
                byContent ? measured.height : both.height), min, max);
            // left unknown, so a percentage height inside has nothing to be of
            if (byContent && both.height == measured.height) both.height = NaN;
        }
        if (measuringLanes) {
            FloatSize measured = layout.measureChildSize(item.node, both, area, space, SizingMode.INHERENT_SIZE, NO_COLLAPSE);
            measuredLength = stacking == VERTICAL
                ? (Float.isNaN(both.height) ? TaffyMath.clamp(measured.height, min.height, max.height) : both.height) + fixed.verticalAxisSum()
                : (Float.isNaN(both.width) ? TaffyMath.clamp(measured.width, min.width, max.width) : both.width) + fixed.horizontalAxisSum();
            return;
        }
        LayoutOutput output = layout.performChildLayout(item.node, both, area, space, SizingMode.INHERENT_SIZE, NO_COLLAPSE);
        width = Float.isNaN(both.width) ? TaffyMath.clamp(output.size().width, min.width, max.width) : both.width;
        height = Float.isNaN(both.height) ? TaffyMath.clamp(output.size().height, min.height, max.height) : both.height;
        // As Chrome: a subgrid along rows alone, as wide as a keyword says, resolves percentage columns against that
        // width and is then as wide as the tracks came out
        if (!absolute && keywordWidth && !widthStyle.isStretch() && item.span(VERTICAL).subgrid
            && !item.span(HORIZONTAL).subgrid && item.grid.columns.list.usesPercentage()) {
            width = TaffyMath.clamp(item.grid.columns.list.total() + item.grid.inset.horizontalAxisSum(), min.width, max.width);
        }

        if (item.justifySafe && width + fixed.left + fixed.right > area.width) justify = AlignItems.START;
        if (item.alignSafe && height + fixed.top + fixed.bottom > area.height) align = AlignItems.START;
        // A vertical box's baselines are along this axis, so it falls back to its own block start and end
        if ((item.justifyLast || item.justifySelf == AlignItems.BASELINE) && style.blockStartsRight != null) {
            boolean atRight = style.blockStartsRight != item.justifyLast;
            justify = atRight == rightToLeft ? AlignItems.START : AlignItems.END;
        }
        if (stacking == VERTICAL) {
            float taken = Float.isNaN(item.laneRoom) ? height + fixed.verticalAxisSum() : item.laneRoom;
            area = new FloatSize(area.width, taken);
        } else if (stacking == HORIZONTAL) {
            area = new FloatSize(Float.isNaN(item.laneRoom) ? width + fixed.horizontalAxisSum() : item.laneRoom, area.height);
        }
        // What a column's baseline moved it by comes out of the area, from the side the group hangs from
        if (!absolute && item.columnShim > 0f) {
            if (!item.columnShimRight) left += item.columnShim;
            area = new FloatSize(area.width - item.columnShim, area.height);
        }
        float x = left + within(area.width, width, justify, inset.left, inset.right, margin.left, margin.right, 0f,
            absolute, rightToLeft);
        float y = top + within(area.height, height, align, inset.top, inset.bottom, margin.top, margin.bottom,
            item.baselineShim, absolute, bottomUp);
        item.containerBaseline = y + baselineOf(item, output.firstBaselines().y, height);
        item.containerLastBaseline = y + baselineOf(item, output.lastBaselines().y, height);
        if (style.getPosition() == TaffyPosition.RELATIVE) {
            boolean fromRight = Float.isNaN(inset.left) || rightToLeft && !Float.isNaN(inset.right);
            x += !fromRight ? inset.left : Float.isNaN(inset.right) ? 0f : -inset.right;
            y += !Float.isNaN(inset.top) ? inset.top : Float.isNaN(inset.bottom) ? 0f : -inset.bottom;
        }
        resolveAuto(margin, area, width, height, item.baselineShim);
        tree.setUnroundedLayout(item.node, new Layout(item.order, new FloatPoint(x, y), new FloatSize(width, height),
            output.contentSize(), new FloatSize(style.getOverflow().y == Overflow.SCROLL ? style.getScrollbarWidth() : 0f,
            style.getOverflow().x == Overflow.SCROLL ? style.getScrollbarWidth() : 0f), border, padding, margin));
    }

    private static AvailableSpace room(float size) {
        return Float.isNaN(size) ? AvailableSpace.MAX_CONTENT : AvailableSpace.definite(size);
    }

    /**
     * The baseline {@code item} lines up by, {@code height} tall: the one it reported, or one of its own where it has
     * none. CrystalGUI: a scroll container's is held within its border box, as Chrome does.
     */
    private static float baselineOf(GridItem item, float reported, float height) {
        float baseline = Float.isNaN(reported) ? synthesized(item, height) : reported;
        return item.style.getOverflow().y.isScrollContainer() ? Math.max(0f, Math.min(baseline, height)) : baseline;
    }

    /** The baseline of a box with none of its own. */
    private static float synthesized(GridItem item, float height) {
        return item.style.centralBaseline ? height / 2f : height;
    }

    /** What each {@code auto} margin came to. */
    private static void resolveAuto(FloatRect margin, FloatSize area, float width, float height, float shim) {
        float left = margin.left, right = margin.right, top = margin.top, bottom = margin.bottom;
        margin.left = autoMargin(left, right, area.width - width);
        margin.right = autoMargin(right, left, area.width - width);
        margin.top = autoMargin(top, bottom, area.height - height - shim);
        margin.bottom = autoMargin(bottom, top, area.height - height - shim);
    }

    private static float autoMargin(float margin, float other, float free) {
        if (!Float.isNaN(margin)) return margin;
        return Float.isNaN(other) ? Math.max(0f, free) / 2f : Math.max(0f, free - other);
    }

    /** Where a box of {@code size} starts in an area, by its insets, its {@code auto} margins or its alignment. */
    private static float within(float area, float size, AlignItems alignment, float insetStart, float insetEnd,
                                float marginStart, float marginEnd, float shim, boolean absolute, boolean reversed) {
        area = Math.max(area, 0f);
        float fixedStart = (Float.isNaN(marginStart) ? 0f : marginStart) + shim, fixedEnd = Float.isNaN(marginEnd) ? 0f : marginEnd;
        if (absolute && !(Float.isNaN(insetStart) && Float.isNaN(insetEnd))) {
            boolean fromEnd = Float.isNaN(insetStart) || reversed && !Float.isNaN(insetEnd);
            return fromEnd ? area - insetEnd - size - fixedEnd : insetStart + fixedStart;
        }
        float start = autoMargin(marginStart, marginEnd, area - size - shim) + shim;
        float end = autoMargin(marginEnd, marginStart, area - size - shim);
        // a last baseline's shim is under the box
        if (alignment == AlignItems.LAST_BASELINE) return area - size - end - shim;
        boolean atEnd = switch (alignment) {
            case END, FLEX_END -> !reversed;
            default -> reversed;
        };
        if (alignment == AlignItems.CENTER) return (area - size + start - end) / 2f;
        return atEnd ? area - size - end : start;
    }

    /** Hidden children, and the absolutely positioned ones. */
    private void placeRest(FloatSize size) {
        List<NodeId> children = tree.getChildren(node);
        for (int i = 0; i < children.size(); i++) {
            NodeId child = children.get(i);
            TaffyStyle childStyle = tree.getStyle(child);
            if (childStyle.getBoxGenerationMode() == BoxGenerationMode.NONE) {
                tree.setUnroundedLayout(child, Layout.withOrder(i));
                layout.performChildLayout(child, FloatSize.none(), FloatSize.none(),
                    new TaffySize<>(AvailableSpace.MAX_CONTENT, AvailableSpace.MAX_CONTENT), SizingMode.INHERENT_SIZE, NO_COLLAPSE);
            } else if (childStyle.getPosition() == TaffyPosition.ABSOLUTE) {
                FloatRect area = absoluteArea(childStyle, size);
                place(new GridItem(child, childStyle, i, style.getAlignItems(), style.justifyItems, opposes(child)), area.left, area.top,
                    new FloatSize(area.right - area.left, area.bottom - area.top), true);
            }
        }
    }

    /** The cells an absolutely positioned child names; along an axis it doesn't, or where they aren't there, the padding box. */
    private FloatRect absoluteArea(TaffyStyle child, FloatSize size) {
        Placement across = names.resolve(HORIZONTAL, child.gridColumn), down = names.resolve(VERTICAL, child.gridRow);
        float left = border.left + (rightToLeft ? scrollbarWidth : 0f);
        float right = size.width - border.right - (rightToLeft ? 0f : scrollbarWidth);
        boolean rowless = style.lanes != null && style.lanes.columns(), columnless = style.lanes != null && !style.lanes.columns();
        float start = columnless ? rightToLeft ? right : left : edge(columns, across.absoluteStart(), true, rightToLeft ? right : left);
        float end = columnless ? rightToLeft ? left : right : edge(columns, across.absoluteEnd(), false, rightToLeft ? left : right);
        float above = border.top, below = size.height - border.bottom - scrollbarHeight;
        float top = rowless ? bottomUp ? below : above : edge(rows, down.absoluteStart(), true, bottomUp ? below : above);
        float bottom = rowless ? bottomUp ? above : below : edge(rows, down.absoluteEnd(), false, bottomUp ? above : below);
        return new FloatRect(rightToLeft ? Math.min(start, end) : start, rightToLeft ? start : Math.max(start, end),
            bottomUp ? Math.min(top, bottom) : top, bottomUp ? top : Math.max(top, bottom));
    }

    private static float edge(GridAxis axis, int line, boolean start, float otherwise) {
        int index = line == CellOccupancy.FREE ? -1 : axis.counts.indexOf(line);
        if (index < 0) return otherwise;
        GridTrack[] tracks = axis.list.tracks;
        // the gutters each side of collapsed tracks overlap: an area starts after them all and ends before them all
        int at = start ? index + 1 : index - 1, step = start ? 2 : -2;
        if (at < 0 || at >= tracks.length) return axis.list.physical(tracks[index == 0 && tracks.length > 1 ? 1 : index].position);
        int beside = at;
        while (beside >= 0 && beside < tracks.length && tracks[beside].collapsed) beside += step;
        GridTrack track = tracks[beside >= 0 && beside < tracks.length ? beside : at];
        return axis.list.physical(start ? track.position : track.position + track.baseSize);
    }

    /** The first row's: an item's there that aligns to it, or else the first item's. */
    private float baseline() {
        GridItem best = null;
        for (GridItem item : items) {
            if (best == null || item.span(VERTICAL).start < best.span(VERTICAL).start
                || item.span(VERTICAL).start == best.span(VERTICAL).start && item.alignsBaseline() && !best.alignsBaseline()) {
                best = item;
            }
        }
        return best == null ? NaN : best.containerBaseline;
    }

    /**
     * The last row's: what its last-baseline items share, or else its baseline items, or else its last item's last
     * baseline.
     */
    private float lastBaseline() {
        GridItem best = null;
        int rank = 0;
        for (GridItem item : items) {
            // CrystalGUI: a first-baseline group stands for the row too, ahead of an item aligned some other way
            int shares = item.alignSelf == AlignItems.LAST_BASELINE ? 2 : item.alignSelf == AlignItems.BASELINE ? 1 : 0;
            if (best == null || item.span(VERTICAL).end > best.span(VERTICAL).end
                || item.span(VERTICAL).end == best.span(VERTICAL).end && shares >= rank) {
                best = item;
                rank = shares;
            }
        }
        if (best == null) return NaN;
        return rank == 1 ? best.containerBaseline : best.containerLastBaseline;
    }

    private FloatSize contentSize() {
        FloatSize size = FloatSize.zero();
        for (NodeId child : tree.getChildren(node)) {
            TaffyStyle childStyle = tree.getStyle(child);
            if (childStyle.getBoxGenerationMode() == BoxGenerationMode.NONE) continue;
            Layout placed = tree.getUnroundedLayout(child);
            if (placed == null) continue;
            size = ContentSizeUtil.max(size, ContentSizeUtil.computeContentSizeContribution(placed.location(), placed.size(),
                placed.contentSize() == null ? placed.size() : placed.contentSize(), childStyle.getOverflow()));
        }
        return size;
    }

    /** Written into the arrays the last layout made, while the grid has as many tracks as it had. */
    private TaffyTree.GridTracks trackLines() {
        TaffyTree.GridTracks out = tree.gridTracks(node);
        int across = columns.list.tracks.length / 2, down = rows.list.tracks.length / 2;
        if (out == null || out.columnSize().length != across || out.rowSize().length != down
            || out.columnsBefore() != columns.counts.before || out.columnsTemplate() != columns.template.count
            || out.rowsBefore() != rows.counts.before || out.rowsTemplate() != rows.template.count) {
            out = new TaffyTree.GridTracks(new float[across], new float[across], new float[down], new float[down],
                columns.counts.before, columns.template.count, rows.counts.before, rows.template.count);
        }
        lines(columns.list, out.columnStart(), out.columnSize());
        lines(rows.list, out.rowStart(), out.rowSize());
        return out;
    }

    /** Each track's left or top and its size, from the left or the top whichever way the axis runs. */
    private static void lines(TrackList list, float[] starts, float[] sizes) {
        int size = starts.length;
        boolean reversed = list.physical(1f) < list.physical(0f);
        for (int i = 0; i < size; i++) {
            GridTrack track = list.tracks[2 * i + 1];
            int at = reversed ? size - 1 - i : i;
            starts[at] = list.physical(reversed ? track.position + track.baseSize : track.position);
            sizes[at] = track.baseSize;
        }
    }
}
