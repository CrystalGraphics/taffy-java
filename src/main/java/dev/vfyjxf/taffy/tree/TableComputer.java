package dev.vfyjxf.taffy.tree;

import dev.vfyjxf.taffy.style.TaffyDirection;
import java.util.Objects;
import dev.vfyjxf.taffy.style.LengthPercentage;
import dev.vfyjxf.taffy.geometry.TaffyRect;
import dev.vfyjxf.taffy.geometry.FloatPoint;
import dev.vfyjxf.taffy.geometry.FloatRect;
import dev.vfyjxf.taffy.geometry.FloatSize;
import dev.vfyjxf.taffy.geometry.TaffyLine;
import dev.vfyjxf.taffy.geometry.TaffySize;
import dev.vfyjxf.taffy.style.AvailableSpace;
import dev.vfyjxf.taffy.style.BoxSizing;
import dev.vfyjxf.taffy.style.TableStyle;
import dev.vfyjxf.taffy.style.CalcExpression;
import dev.vfyjxf.taffy.style.TaffyDimension;
import dev.vfyjxf.taffy.style.TaffyDisplay;
import dev.vfyjxf.taffy.style.TaffyPosition;
import dev.vfyjxf.taffy.style.TaffyStyle;
import dev.vfyjxf.taffy.util.Resolve;

import java.util.ArrayList;
import java.util.List;

/**
 * CrystalGUI: CSS table layout, for a node whose {@link TaffyStyle#table} says it is a table. Ported from Chromium's
 * {@code layout/table/table_layout_algorithm.cc} and {@code table_layout_utils.cc} (BSD-3-Clause).
 *
 * <p>Rows, cells and row groups missing from the tree are supplied as CSS supplies them: a run of cells in a table gets
 * a row, and content that is no cell gets a cell.</p>
 */
final class TableComputer {

    private final LayoutComputer layout;
    private final TaffyTree tree;

    TableComputer(LayoutComputer layout) {
        this.layout = layout;
        this.tree = layout.tree();
    }

    private static final class Cell {
        final List<NodeId> nodes = new ArrayList<>(1);
        NodeId own;
        float contentHeight;
        /** How far its content moves down to share its row's baseline. */
        float shift;
        int column, span = 1, rowSpan = 1;
    }

    private static final class Row {
        NodeId node;
        final List<Cell> cells = new ArrayList<>();
        float height;
        float percent = Float.NaN;
        boolean constrained;
        /** {@code visibility: collapse}, on it or on its group. */
        boolean collapsed;
        /** A cell that starts in it goes on into the next. */
        boolean spanStarts;
    }

    private static final class Section {
        NodeId node;
        final List<Row> rows = new ArrayList<>();
        float height;
        float percent = Float.NaN;
        boolean constrained;
        boolean tbody;
        boolean redistribute;
        /** Every row of it collapsed: it takes no room, and no spacing. */
        boolean gone;
    }

    private static final class Column {
        float min = Float.NaN, max = Float.NaN, percent = Float.NaN, percentExtra;
        boolean constrained;
        /** {@code visibility: collapse}: sized with the others, then given no width. */
        boolean collapsed;
        /** Only cells over several columns cover it, and another of theirs has their width: it has none, and no spacing. */
        boolean mergeable;

        boolean isFixed() {
            return constrained && Float.isNaN(percent) && !Float.isNaN(max);
        }

        float percentOf(float width) {
            return Math.max(or(min, 0f), percent * width / 100f + percentExtra);
        }
    }

    private record Positioned(NodeId child, NodeId owner) {}

    private static final class Grid {
        final List<NodeId> captions = new ArrayList<>();
        final List<NodeId> columnNodes = new ArrayList<>();
        final List<Positioned> outOfFlow = new ArrayList<>();
        final List<NodeId> hidden = new ArrayList<>();
        final List<Section> sections = new ArrayList<>();
    }

    LayoutOutput compute(NodeId node, LayoutInput inputs, TaffyStyle style) {
        TableStyle table = style.table;
        FloatSize parent = inputs.parentSize();
        float basis = Float.isNaN(parent.width) ? 0f : parent.width;
        FloatRect border = Resolve.resolveRectOrZero(style.getBorder(), basis);
        FloatRect padding = table.collapse() ? FloatRect.zero() : Resolve.resolveRectOrZero(style.getPadding(), basis);
        float edgeX, edgeY;
        float spacingX = table.collapse() ? 0f : table.spacingX();
        float spacingY = table.collapse() ? 0f : table.spacingY();

        Grid grid = gather(node);
        for (Section section : grid.sections) tabulate(section);
        if (table.collapse()) border = collapse(grid, style);
        else for (Section section : grid.sections) {
            for (Row row : section.rows) for (Cell cell : row.cells) share(cell, null);
        }
        edgeX = border.left + border.right + padding.left + padding.right;
        edgeY = border.top + border.bottom + padding.top + padding.bottom;
        // CrystalGUI: as in Chrome, a fixed table with no width of its own lays out as an auto one
        boolean fixed = table.fixed() && !style.getSize().width.isAuto();
        List<Column> columns = columns(grid, fixed, parent, spacingX);
        int spaced = 0;
        for (Column column : columns) if (!column.mergeable) spaced++;

        // A grid with no cells has no spacing either, though its sections still share the height less the spacing
        float sectionSpacing = spacingY;
        if (columns.isEmpty()) spacingX = spacingY = 0f;
        float undistributable = edgeX + (spaced + 1) * spacingX;
        float gridMin = 0f, gridMax = 0f, percentEstimate = 0f, others = 0f, percentSum = 0f;
        for (Column column : columns) {
            float min = or(column.min, 0f), max = or(column.max, 0f);
            gridMin += fixed && column.isFixed() ? max : min;
            gridMax += max;
            if (column.percent > 0f) {
                percentSum += column.percent;
                if (max > 0f) percentEstimate = Math.max(percentEstimate, 100f / column.percent * (max - column.percentExtra));
            } else {
                others += max;
            }
        }
        percentSum = Math.min(percentSum, 100f);
        // CrystalGUI: nor does a percentage pull the max-content a flex or grid container asks of its item, as in Chrome
        boolean item = inputs.availableSpace().width.isMaxContent() && (style.getSize().width.isAuto() || style.getSize().width.isMaxContent())
                && flexOrGridItem(node);
        if (percentSum > 0f && !item && (inputs.availableSpace().width.isDefinite() || !inAutoCell(node))) {
            if (others != 0f) gridMax = Math.max(gridMax, percentSum == 100f ? 1_000_000f : 100f / (100f - percentSum) * others);
            gridMax = Math.max(gridMax, percentEstimate);
        }
        gridMax = Math.max(gridMin, gridMax);
        gridMin += undistributable;
        gridMax += undistributable;
        // CrystalGUI: a fixed table of a percentage width wants all it can get, as in Chrome
        if (fixed && style.getSize().width.isPercent()) gridMax = Math.max(gridMax, 1_000_000f);

        float captionMin = 0f;
        for (NodeId caption : grid.captions) {
            float width = measure(caption, FloatSize.of(Float.NaN, Float.NaN), parent,
                    AvailableSpace.minContent(), AvailableSpace.maxContent(), SizingMode.INHERENT_SIZE).width;
            captionMin = Math.max(captionMin, width + margins(caption, 0f).left + margins(caption, 0f).right);
        }

        // Asked for its content's size, a table's own width and height don't count
        boolean styled = inputs.sizingMode() == SizingMode.INHERENT_SIZE;
        float boxX = style.getBoxSizing() == BoxSizing.CONTENT_BOX ? edgeX : 0f;
        float width = inputs.knownDimensions().width;
        if (Float.isNaN(width)) {
            float css = styled ? resolve(style.getSize().width, parent.width) + boxX : Float.NaN;
            float min = styled ? resolve(style.getMinSize().width, parent.width) + boxX : Float.NaN;
            float max = styled ? resolve(style.getMaxSize().width, parent.width) + boxX : Float.NaN;
            AvailableSpace space = inputs.availableSpace().width;
            if (!Float.isNaN(css)) width = css;
            else if (space.isMinContent()) width = gridMin;
            else if (space.isMaxContent()) width = gridMax;
            else width = Math.min(gridMax, space.getValue());
            if (!Float.isNaN(max)) width = Math.min(width, max);
            if (!Float.isNaN(min)) width = Math.max(width, min);
            width = Math.max(width, Math.max(gridMin, captionMin));
            // A table with no cells is its caption's width, or its border and padding
            if (columns.isEmpty() && Float.isNaN(css) && Float.isNaN(min)) {
                width = captionMin > 0f ? Math.max(captionMin, edgeX) : table.collapse() ? 0f : edgeX;
            }
        }
        // Whatever gave it its width, a table is never narrower than what is in it
        else width = Math.max(width, gridMin);
        float assignable = Math.max(0f, width - undistributable);

        float[] sizes = fixed ? distributeFixed(assignable, columns) : distributeAuto(assignable, columns, true);
        float[] offsets = new float[columns.size()];
        float at = 0f;
        for (int i = 0; i < sizes.length; i++) {
            offsets[i] = at;
            if (!columns.get(i).mergeable) at += sizes[i] + spacingX;
        }
        if (!columns.isEmpty() && !(at + edgeX + spacingX <= width + 0.01f)) width = at + edgeX + spacingX;

        float gridInner = Math.max(0f, width - edgeX);
        for (Section section : grid.sections) {
            rowHeights(section, columns, sizes, spacingX, spacingY, gridInner, !style.getSize().height.isAuto());
        }
        // Collapsed columns: the rows are as tall as if they were there, then the table loses their width and spacing
        float lost = 0f;
        for (int i = 0; i < sizes.length; i++) {
            offsets[i] -= lost;
            Column column = columns.get(i);
            if (!column.collapsed || column.mergeable) continue;
            lost += sizes[i] + spacingX;
            sizes[i] = 0f;
            column.mergeable = true;
        }
        width = Math.max(0f, width - lost);
        gridInner = Math.max(0f, width - edgeX);
        float rowWidth = Math.max(0f, gridInner - 2 * spacingX);
        // Right to left, the first column is the rightmost
        TaffyDirection direction = layout.resolveDirection(node);
        if (direction != null && direction.isRtl()) {
            for (int i = 0; i < sizes.length; i++) offsets[i] = rowWidth - offsets[i] - sizes[i];
        }

        float captionsHeight = 0f;
        float[] captionHeights = new float[grid.captions.size()];
        for (int i = 0; i < captionHeights.length; i++) {
            NodeId caption = grid.captions.get(i);
            FloatRect margin = margins(caption, width);
            float inside = Math.max(0f, width - margin.left - margin.right);
            captionHeights[i] = measure(caption, FloatSize.of(inside, Float.NaN), FloatSize.of(width, Float.NaN),
                    AvailableSpace.definite(inside), AvailableSpace.maxContent(), SizingMode.INHERENT_SIZE).height;
            captionsHeight += captionHeights[i] + margin.top + margin.bottom;
        }

        float cssHeight = inputs.knownDimensions().height;
        if (Float.isNaN(cssHeight) && styled) {
            float boxY = style.getBoxSizing() == BoxSizing.CONTENT_BOX ? edgeY : 0f;
            cssHeight = resolve(style.getSize().height, parent.height) + boxY;
            float max = resolve(style.getMaxSize().height, parent.height) + boxY;
            if (!Float.isNaN(max) && !Float.isNaN(cssHeight)) cssHeight = Math.min(cssHeight, max);
            float min = resolve(style.getMinSize().height, parent.height) + boxY;
            if (!Float.isNaN(min)) cssHeight = Float.isNaN(cssHeight) ? min : Math.max(cssHeight, min);
        } else {
            cssHeight -= captionsHeight; // NaN where there is none to take from
        }
        float rowsHeight = 0f;
        for (Section section : grid.sections) rowsHeight += section.height;
        float spaces = grid.sections.isEmpty() ? 0f : (spaced(grid.sections) + 1) * spacingY;
        if (!Float.isNaN(cssHeight) && cssHeight - edgeY > rowsHeight + spaces) {
            distributeToSections(sectionSpacing, cssHeight - edgeY, grid.sections);
            rowsHeight = 0f;
            for (Section section : grid.sections) rowsHeight += section.height;
        }
        float gridHeight = rowsHeight + spaces + edgeY;
        if (!Float.isNaN(cssHeight)) gridHeight = Math.max(gridHeight, cssHeight);
        gridHeight -= collapseRows(grid.sections, spacingY);
        // CrystalGUI: as in Chrome, a stated height is still the table's once rows have collapsed
        if (!Float.isNaN(cssHeight)) gridHeight = Math.max(gridHeight, cssHeight);
        FloatSize size = FloatSize.of(width, gridHeight + captionsHeight);

        if (inputs.runMode() == RunMode.PERFORM_LAYOUT) {
            place(node, grid, width, size, border, padding, spacingX, spacingY, rowWidth, columns, sizes, offsets, captionHeights, gridHeight);
        }
        return new LayoutOutput(size, size.copy(), new FloatPoint(Float.NaN, Float.NaN), CollapsibleMarginSet.ZERO,
                CollapsibleMarginSet.ZERO, false);
    }

    // ---------------------------------------------------------------- what is in the table

    private Grid gather(NodeId table) {
        Grid grid = new Grid();
        Section header = null, footer = null, loose = null;
        Row looseRow = null;
        Cell looseCell = null;
        List<Section> bodies = new ArrayList<>();
        for (NodeId child : tree.getChildren(table)) {
            TaffyStyle style = tree.getStyle(child);
            if (style.getDisplay() == TaffyDisplay.NONE) {
                grid.hidden.add(child);
                continue;
            }
            if (style.getPosition() == TaffyPosition.ABSOLUTE) {
                grid.outOfFlow.add(new Positioned(child, table));
                continue;
            }
            TableStyle.Part part = style.table == null ? null : style.table.part();
            if (part == TableStyle.Part.CAPTION) {
                grid.captions.add(child);
                continue;
            }
            if (part == TableStyle.Part.COLUMN) {
                grid.columnNodes.add(child);
                continue;
            }
            if (part == TableStyle.Part.HEADER_GROUP || part == TableStyle.Part.ROW_GROUP
                    || part == TableStyle.Part.FOOTER_GROUP) {
                Section section = section(grid, child);
                if (part == TableStyle.Part.HEADER_GROUP && header == null) header = section;
                else if (part == TableStyle.Part.FOOTER_GROUP && footer == null) footer = section;
                else bodies.add(section);
                loose = null;
                looseRow = null;
                looseCell = null;
                continue;
            }
            if (loose == null) {
                loose = new Section();
                loose.tbody = true;
                bodies.add(loose);
            }
            if (part == TableStyle.Part.ROW) {
                loose.rows.add(row(grid, child));
                looseRow = null;
                looseCell = null;
                continue;
            }
            if (looseRow == null) {
                looseRow = new Row();
                loose.rows.add(looseRow);
            }
            if (part == TableStyle.Part.CELL) {
                looseRow.cells.add(cell(child));
                looseCell = null;
                continue;
            }
            if (looseCell == null) {
                looseCell = new Cell();
                looseRow.cells.add(looseCell);
            }
            looseCell.nodes.add(child);
        }
        if (header != null) grid.sections.add(header);
        grid.sections.addAll(bodies);
        if (footer != null) grid.sections.add(footer);
        return grid;
    }

    private Section section(Grid grid, NodeId node) {
        Section section = new Section();
        section.node = node;
        TaffyStyle style = tree.getStyle(node);
        section.tbody = style.table.part() == TableStyle.Part.ROW_GROUP;
        TaffyDimension height = style.getSize().height;
        section.constrained = height.isLength();
        if (height.isPercent()) section.percent = height.getValue() * 100f;
        Row loose = null;
        Cell looseCell = null;
        for (NodeId child : tree.getChildren(node)) {
            if (tree.getStyle(child).getDisplay() == TaffyDisplay.NONE) continue;
            if (tree.getStyle(child).getPosition() == TaffyPosition.ABSOLUTE) {
                grid.outOfFlow.add(new Positioned(child, node));
                continue;
            }
            TableStyle of = tree.getStyle(child).table;
            if (of != null && of.part() == TableStyle.Part.ROW) {
                section.rows.add(row(grid, child));
                loose = null;
                looseCell = null;
                continue;
            }
            if (loose == null) {
                loose = new Row();
                section.rows.add(loose);
                looseCell = null;
            }
            if (of != null && of.part() == TableStyle.Part.CELL) {
                loose.cells.add(cell(child));
                looseCell = null;
                continue;
            }
            // CrystalGUI: what is neither a row nor a cell shares an anonymous cell, as directly in a table
            if (looseCell == null) {
                looseCell = new Cell();
                loose.cells.add(looseCell);
            }
            looseCell.nodes.add(child);
        }
        if (collapsed(node)) for (Row row : section.rows) row.collapsed = true;
        return section;
    }

    private Row row(Grid grid, NodeId node) {
        Row row = new Row();
        row.node = node;
        row.collapsed = collapsed(node);
        Cell loose = null;
        for (NodeId child : tree.getChildren(node)) {
            if (tree.getStyle(child).getDisplay() == TaffyDisplay.NONE) continue;
            if (tree.getStyle(child).getPosition() == TaffyPosition.ABSOLUTE) {
                grid.outOfFlow.add(new Positioned(child, node));
                continue;
            }
            TableStyle of = tree.getStyle(child).table;
            if (of != null && of.part() == TableStyle.Part.CELL) {
                row.cells.add(cell(child));
                loose = null;
                continue;
            }
            if (loose == null) {
                loose = new Cell();
                row.cells.add(loose);
            }
            loose.nodes.add(child);
        }
        return row;
    }

    private boolean collapsed(NodeId node) {
        TableStyle of = tree.getStyle(node).table;
        return of != null && of.collapsed();
    }

    private Cell cell(NodeId node) {
        Cell cell = new Cell();
        cell.span = Math.max(1, tree.getStyle(node).columnSpan);
        cell.rowSpan = Math.max(1, tree.getStyle(node).rowSpan);
        cell.own = node;
        cell.nodes.add(node);
        return cell;
    }

    /** {@code ColspanCellTabulator}: each cell's first column, past those a cell of a row above still covers. */
    private static void tabulate(Section section) {
        List<int[]> open = new ArrayList<>(); // first column, columns, rows left
        for (int r = 0; r < section.rows.size(); r++) {
            Row row = section.rows.get(r);
            int column = 0;
            for (Cell cell : row.cells) {
                for (int[] each : open) if (each[0] <= column && each[0] + each[1] > column) column = each[0] + each[1];
                cell.column = column;
                cell.rowSpan = Math.min(cell.rowSpan, section.rows.size() - r);
                if (cell.rowSpan > 1) {
                    row.spanStarts = true;
                    open.add(new int[] {column, cell.span, cell.rowSpan});
                }
                column += cell.span;
            }
            open.removeIf(each -> --each[2] == 0);
            open.sort((a, b) -> Integer.compare(a[0], b[0]));
        }
    }

    /** How wide the columns {@code cell} covers are together, with the spacing between them. */
    private static float width(Cell cell, List<Column> columns, float[] sizes, float spacing) {
        float width = 0f;
        boolean first = true;
        for (int i = cell.column; i < Math.min(cell.column + cell.span, sizes.length); i++) {
            if (columns.get(i).mergeable) continue;
            width += first ? sizes[i] : sizes[i] + spacing;
            first = false;
        }
        return width;
    }

    /** Where the leftmost of them starts. */
    private static float start(Cell cell, List<Column> columns, float[] offsets) {
        float x = Float.NaN;
        for (int i = cell.column; i < Math.min(cell.column + cell.span, offsets.length); i++) {
            if ((!columns.get(i).mergeable || columns.get(i).collapsed) && !(offsets[i] >= x)) x = offsets[i];
        }
        return or(x, 0f);
    }

    /** How tall the rows {@code cell} covers are together, from its own at {@code row}. */
    private static float height(Section section, int row, Cell cell, float spacing) {
        float height = 0f;
        boolean first = true;
        for (int i = 0; i < cell.rowSpan; i++) {
            Row covered = section.rows.get(row + i);
            if (covered.collapsed) continue;
            height += first ? covered.height : spacing + covered.height;
            first = false;
        }
        return height;
    }

    /** Takes the collapsed rows and their spacing out, and answers how much shorter that makes the table. */
    private static float collapseRows(List<Section> sections, float spacing) {
        float lost = 0f;
        for (Section section : sections) {
            int collapsed = 0;
            for (Row row : section.rows) {
                if (!row.collapsed) continue;
                collapsed++;
                section.height -= row.height + spacing;
                lost += row.height + spacing;
                row.height = 0f;
            }
            if (collapsed == 0 || collapsed < section.rows.size()) continue;
            // Its rows are all gone, so what is left is the one spacing too many taken above
            section.gone = true;
            section.height = 0f;
        }
        return lost;
    }

    /** Whether a collapsed row or column takes part of {@code cell}, which is then cut to what is left. */
    private static boolean cut(Section section, int row, Cell cell, List<Column> columns) {
        for (int i = 0; i < cell.rowSpan; i++) {
            if (section.rows.get(row + i).collapsed) return true;
        }
        for (int i = cell.column; i < Math.min(cell.column + cell.span, columns.size()); i++) {
            if (columns.get(i).collapsed) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- collapsed borders

    /** The widest border on each line of the grid: {@code across[line][column]} and {@code down[row][line]}. */
    private static final class Lines {
        final float[][] across, down;

        Lines(int rows, int columns) {
            across = new float[rows + 1][columns];
            down = new float[rows][columns + 1];
        }

        void merge(TaffyStyle style, int row, int rows, int column, int columns) {
            if (rows <= 0 || columns <= 0) return;
            FloatRect border = Resolve.resolveRectOrZero(style.border, 0f);
            for (int c = column; c < column + columns; c++) {
                across[row][c] = Math.max(across[row][c], border.top);
                across[row + rows][c] = Math.max(across[row + rows][c], border.bottom);
            }
            for (int r = row; r < row + rows; r++) {
                down[r][column] = Math.max(down[r][column], border.left);
                down[r][column + columns] = Math.max(down[r][column + columns], border.right);
            }
        }

        /** Half of the widest line on each side of a block of cells: that block's share of them. */
        FloatRect half(int row, int rows, int column, int columns) {
            float left = 0f, right = 0f, top = 0f, bottom = 0f;
            for (int r = row; r < row + rows; r++) {
                left = Math.max(left, down[r][column]);
                right = Math.max(right, down[r][column + columns]);
            }
            for (int c = column; c < column + columns; c++) {
                top = Math.max(top, across[row][c]);
                bottom = Math.max(bottom, across[row + rows][c]);
            }
            return new FloatRect(left / 2, right / 2, top / 2, bottom / 2);
        }
    }

    /** Gives every cell its share of the collapsed borders, and returns the table's own. */
    private FloatRect collapse(Grid grid, TaffyStyle table) {
        int rows = 0, columns = 0;
        for (Section section : grid.sections) {
            rows += section.rows.size();
            for (Row row : section.rows) for (Cell cell : row.cells) columns = Math.max(columns, cell.column + 1);
        }
        // Columns no cell reaches are still in the grid, and the table's edge is beyond them
        int declared = 0;
        for (NodeId node : grid.columnNodes) declared += span(node);
        columns = Math.max(columns, declared);
        if (rows == 0 || columns == 0) return FloatRect.zero();
        Lines lines = new Lines(rows, columns);
        int at = 0;
        for (Section section : grid.sections) {
            if (section.node != null) lines.merge(tree.getStyle(section.node), at, section.rows.size(), 0, columns);
            for (Row row : section.rows) {
                if (row.node != null) lines.merge(tree.getStyle(row.node), at, 1, 0, columns);
                for (Cell cell : row.cells) {
                    if (cell.own != null) lines.merge(tree.getStyle(cell.own), at, cell.rowSpan, cell.column, Math.min(cell.span, columns - cell.column));
                }
                at++;
            }
        }
        int column = 0;
        for (NodeId node : grid.columnNodes) {
            List<NodeId> inner = tree.getChildren(node);
            int next = column, end = Math.min(column + span(node), columns);
            lines.merge(tree.getStyle(node), 0, rows, column, end - column);
            for (NodeId col : inner) {
                int covers = tree.getStyle(col).columnSpan;
                for (int i = 0; i < covers && next < columns; i++) lines.merge(tree.getStyle(col), 0, rows, next++, 1);
            }
            column = end;
        }
        lines.merge(table, 0, rows, 0, columns);
        at = 0;
        for (Section section : grid.sections) {
            for (Row row : section.rows) {
                for (Cell cell : row.cells) share(cell, lines.half(at, cell.rowSpan, cell.column, Math.min(cell.span, columns - cell.column)));
                at++;
            }
        }
        return lines.half(0, rows, 0, columns);
    }

    /** Sets the border a cell is laid out with; null gives it its own back. */
    private void share(Cell cell, FloatRect border) {
        if (cell.own == null) return;
        TaffyStyle style = tree.getStyle(cell.own);
        TaffyRect<LengthPercentage> used = border == null ? null : new TaffyRect<>(LengthPercentage.length(border.left),
                LengthPercentage.length(border.right), LengthPercentage.length(border.top), LengthPercentage.length(border.bottom));
        if (Objects.equals(style.collapsedBorder, used)) return;
        style.collapsedBorder = used;
        tree.clearCache(cell.own);
    }

    // ---------------------------------------------------------------- columns

    /** How many columns a {@code col} or a group of them covers. */
    private int span(NodeId node) {
        List<NodeId> inner = tree.getChildren(node);
        if (inner.isEmpty()) return Math.max(1, tree.getStyle(node).columnSpan);
        int span = 0;
        for (NodeId col : inner) span += Math.max(1, tree.getStyle(col).columnSpan);
        return span;
    }

    /** Each column's constraints: its {@code col}'s, then every cell's in it. */
    private List<Column> columns(Grid grid, boolean fixed, FloatSize parent, float spacing) {
        List<Column> columns = new ArrayList<>();
        for (NodeId node : grid.columnNodes) {
            List<NodeId> inner = tree.getChildren(node);
            if (inner.isEmpty()) {
                for (int i = 0; i < span(node); i++) {
                    Column made = column(tree.getStyle(node), Float.NaN, fixed);
                    made.collapsed = collapsed(node);
                    columns.add(made);
                }
            } else for (NodeId col : inner) {
                float group = resolve(tree.getStyle(node).getSize().width, Float.NaN);
                for (int i = 0; i < Math.max(1, tree.getStyle(col).columnSpan); i++) {
                    Column made = column(tree.getStyle(col), fixed ? Float.NaN : group, fixed);
                    made.collapsed = collapsed(node) || collapsed(col);
                    columns.add(made);
                }
            }
        }
        // Columns with no width and no cell take no part
        boolean first = true;
        List<Column> cells = new ArrayList<>();
        List<Spanning> spanning = new ArrayList<>();
        for (Section section : grid.sections) {
            for (Row row : section.rows) {
                for (Cell cell : row.cells) {
                    while (cells.size() < cell.column + (fixed ? cell.span : 1)) cells.add(new Column());
                    if (fixed && !first) continue;
                    if (cell.span == 1) encompass(cells.get(cell.column), constraint(cell, fixed));
                    else spanning.add(new Spanning(cell.column, cell.span, constraint(cell, fixed)));
                }
                first = false;
            }
        }
        while (columns.size() > cells.size()) {
            if (!columns.get(columns.size() - 1).mergeable) break;
            columns.remove(columns.size() - 1);
        }
        while (columns.size() < cells.size()) {
            Column made = new Column();
            made.mergeable = !fixed;
            columns.add(made);
        }
        // One column of those a cell covers has to have its width
        for (Spanning each : spanning) columns.get(each.column).mergeable = false;
        for (int i = 0; i < cells.size(); i++) {
            Column column = columns.get(i), cell = cells.get(i);
            if (Float.isNaN(cell.max)) continue;
            column.mergeable = false;
            if (!(column.constrained && fixed)) merge(column, cell);
        }
        spanning.sort((a, b) -> a.span != b.span ? Integer.compare(a.span, b.span) : Integer.compare(a.column, b.column));
        for (Spanning each : spanning) {
            List<Column> covered = new ArrayList<>();
            for (int i = each.column; i < Math.min(each.column + each.span, columns.size()); i++) {
                if (!columns.get(i).mergeable) covered.add(columns.get(i));
            }
            float between = (covered.size() - 1) * spacing;
            if (fixed) spanFixed(each.wants, covered, between);
            else spanAuto(each.wants, covered, between);
        }
        float total = 0f;
        for (Column column : columns) {
            if (!Float.isNaN(column.percent)) {
                if (!fixed) column.percent = Math.min(column.percent, 100f - total);
                total += column.percent;
            }
            column.min = or(column.min, 0f);
            column.max = or(column.max, 0f);
        }
        if (fixed && total > 100f) {
            for (Column column : columns) if (!Float.isNaN(column.percent)) column.percent *= 100f / total;
        }
        return columns;
    }

    /** A cell over several columns, and what it wants of them together. */
    private record Spanning(int column, int span, Column wants) {}

    /** {@code DistributeColspanCellToColumnsAuto}. */
    private static void spanAuto(Column wants, List<Column> columns, float between) {
        float min = Math.max(0f, wants.min - between), max = Math.max(0f, wants.max - between);
        for (Column column : columns) {
            column.min = or(column.min, 0f);
            column.max = or(column.max, 0f);
        }
        if (!Float.isNaN(wants.percent)) {
            float percents = 0f, others = 0f;
            int open = 0;
            for (Column column : columns) {
                if (!Float.isNaN(column.percent)) percents += column.percent;
                else {
                    open++;
                    others += column.max;
                }
            }
            float surplus = wants.percent - percents;
            if (surplus > 0f && open > 0) {
                for (Column column : columns) if (Float.isNaN(column.percent)) column.percent = share(surplus, column.max, others, open);
            }
        }
        float[] sizes = distributeAuto(min, columns, true);
        for (int i = 0; i < sizes.length; i++) columns.get(i).min = Math.max(columns.get(i).min, sizes[i]);
        sizes = distributeAuto(max, columns, wants.constrained);
        for (int i = 0; i < sizes.length; i++) {
            Column column = columns.get(i);
            column.max = Math.max(Math.max(column.min, column.max), sizes[i]);
        }
    }

    /** {@code DistributeColspanCellToColumnsFixed}: an even share each. */
    private static void spanFixed(Column wants, List<Column> columns, float between) {
        int count = columns.size();
        float min = wants.constrained ? Math.max(0f, wants.min - between) / count : 0f;
        float max = Math.max(0f, wants.max - between) / count;
        for (Column column : columns) {
            if (Float.isNaN(column.min)) {
                column.constrained |= wants.constrained;
                column.min = min;
            }
            if (Float.isNaN(column.max)) {
                column.constrained |= wants.constrained;
                column.max = max;
            }
            if (Float.isNaN(column.percent) && !column.constrained && !Float.isNaN(wants.percent)) column.percent = wants.percent / count;
        }
    }

    private static Column column(TaffyStyle style, float fallback, boolean fixed) {
        Column column = new Column();
        TaffyDimension width = style.getSize().width;
        float min = resolve(style.getMinSize().width, Float.NaN);
        float size = width.isLength() ? width.getValue() : fallback;
        if (!Float.isNaN(size) && !Float.isNaN(min)) size = Math.max(size, min);
        float share = percent(width);
        if (share > 0f) column.percent = share;
        column.min = or(min, 0f);
        column.max = size;
        column.constrained = !Float.isNaN(size);
        column.mergeable = !fixed && or(size, 0f) == 0f && !(column.percent > 0f);
        return column;
    }

    /** The height a cell states, where a picture in it takes a percentage of that; NaN otherwise. */
    private float percentBase(NodeId cell) {
        TaffyDimension height = tree.getStyle(cell).getSize().height;
        if (!height.isLength()) return Float.NaN;
        for (NodeId child : tree.getChildren(cell)) {
            TaffyStyle style = tree.getStyle(child);
            if (style.itemIsReplaced
                    && (style.getSize().height.isPercent() || style.getMaxSize().height.isPercent())) return height.getValue();
        }
        return Float.NaN;
    }

    private Column constraint(Cell cell, boolean fixed) {
        float minContent = 0f, maxContent = 0f;
        TaffyStyle style = cell.own == null ? null : tree.getStyle(cell.own);
        float edges = style == null ? 0f : horizontalEdges(style);
        for (NodeId node : cell.nodes) {
            // A picture takes its percentage of a cell's stated height, and its width from that, as in Chrome
            float tall = node.equals(cell.own) ? percentBase(node) : Float.NaN;
            FloatSize unknown = FloatSize.of(Float.NaN, tall);
            SizingMode mode = sizing(cell, node);
            minContent = Math.max(minContent, measure(node, unknown, unknown, AvailableSpace.minContent(), AvailableSpace.maxContent(), mode).width);
            maxContent = Math.max(maxContent, measure(node, unknown, unknown, AvailableSpace.maxContent(), AvailableSpace.maxContent(), mode).width);
        }
        if (style != null && cell.nodes.contains(cell.own)) {
            float length = calcLength(style.getPadding().left) + calcLength(style.getPadding().right);
            minContent += length;
            maxContent += length;
        }
        Column column = new Column();
        float size = Float.NaN, min = Float.NaN, max = Float.NaN;
        if (style != null) {
            float box = style.getBoxSizing() == BoxSizing.CONTENT_BOX ? edges : 0f;
            TaffyDimension width = style.getSize().width;
            if (width.isLength()) size = Math.max(width.getValue() + box, edges);
            if (style.getMinSize().width.isLength()) min = Math.max(style.getMinSize().width.getValue() + box, edges);
            // A minimum past the maximum wins, as everywhere in CSS
            if (style.getMaxSize().width.isLength()) max = Math.max(style.getMaxSize().width.getValue() + box, Math.max(edges, or(min, 0f)));
            float share = percent(width);
            if (share > 0f) column.percent = share;
            if (style.getMaxSize().width.isPercent() && !Float.isNaN(column.percent)) {
                column.percent = Math.min(column.percent, style.getMaxSize().width.getValue() * 100f);
            }
            if (fixed && !Float.isNaN(column.percent) && style.getBoxSizing() == BoxSizing.CONTENT_BOX) column.percentExtra = edges;
        }
        float least = fixed ? 0f : Math.max(minContent, or(min, 0f));
        float most = or(size, maxContent);
        if (!Float.isNaN(max)) {
            most = Math.min(most, max);
            least = Math.min(least, max);
        }
        column.min = least;
        column.max = Math.max(least, most);
        column.constrained = !Float.isNaN(size);
        return column;
    }

    /** Two cells of one column, as one. */
    private static void encompass(Column into, Column other) {
        if (Float.isNaN(into.max)) {
            into.min = other.min;
            into.max = other.max;
            into.constrained = other.constrained;
        } else {
            into.min = Math.max(into.min, other.min);
            if (into.constrained == other.constrained) into.max = Math.max(into.max, other.max);
            else if (into.constrained) into.max = Math.max(into.max, other.min);
            else into.max = Math.max(into.min, other.max);
            into.constrained |= other.constrained;
        }
        if (!Float.isNaN(other.percent) && !(other.percent <= into.percent)) {
            into.percent = other.percent;
            into.percentExtra = other.percentExtra;
        }
    }

    /** A column's cells, into what its {@code col} said. */
    private static void merge(Column column, Column cell) {
        if (!Float.isNaN(column.min)) {
            column.min = Math.max(column.min, cell.min);
            if (column.constrained) column.max = Math.max(column.max, cell.constrained ? cell.max : cell.min);
            else column.max = Math.max(or(column.max, 0f), cell.max);
        } else {
            column.min = cell.min;
            column.max = cell.max;
        }
        column.max = Math.max(column.min, column.max);
        if (!Float.isNaN(cell.percent) && !(cell.percent <= column.percent)) {
            column.percent = cell.percent;
            column.percentExtra = cell.percentExtra;
        }
        column.constrained |= cell.constrained;
    }

    /**
     * {@code DistributeInlineSizeToComputedInlineSizeAuto}.
     *
     * @param constrained whether columns with a width of their own grow past it where no other can
     */
    private static float[] distributeAuto(float target, List<Column> columns, boolean constrained) {
        int count = columns.size();
        float[] sizes = new float[count];
        if (count == 0) return sizes;
        float[] guess = new float[4];
        float percentTotal = 0f, autoMax = 0f, fixedMax = 0f;
        int percents = 0, fixeds = 0, autos = 0;
        for (Column column : columns) {
            if (column.mergeable) continue;
            if (!Float.isNaN(column.percent)) {
                percents++;
                percentTotal += column.percent;
                float wanted = column.percentOf(target);
                guess[0] += column.min;
                guess[1] += wanted;
                guess[2] += wanted;
                guess[3] += wanted;
            } else if (column.constrained) {
                fixeds++;
                fixedMax += column.max;
                guess[0] += column.min;
                guess[1] += column.min;
                guess[2] += column.max;
                guess[3] += column.max;
            } else {
                autos++;
                autoMax += column.max;
                guess[0] += column.min;
                guess[1] += column.min;
                guess[2] += column.min;
                guess[3] += column.max;
            }
        }
        target = Math.max(target, guess[0]);
        int start = 0;
        while (start < 4 && guess[start] < target) start++;
        for (int i = 0; i < count; i++) {
            Column column = columns.get(i);
            if (column.mergeable) continue;
            boolean percent = !Float.isNaN(column.percent);
            sizes[i] = switch (start) {
                case 0 -> column.min;
                case 1 -> !percent ? column.min
                        : column.min + share(target - guess[0], column.percentOf(target) - column.min, guess[1] - guess[0], percents);
                case 2 -> percent ? column.percentOf(target) : !column.constrained ? column.min
                        : column.min + share(target - guess[1], column.max - column.min, guess[2] - guess[1], fixeds);
                case 3 -> percent ? column.percentOf(target) : column.constrained || target == guess[3] ? column.max
                        : column.min + share(target - guess[2], column.max - column.min, guess[3] - guess[2], autos);
                default -> {
                    float over = target - guess[3];
                    if (autos > 0) {
                        yield percent ? column.percentOf(target) : column.constrained ? column.max
                                : column.max + share(over, column.max, autoMax, autos);
                    }
                    if (fixeds > 0 && constrained) {
                        yield percent ? column.percentOf(target) : column.max + share(over, column.max, fixedMax, fixeds);
                    }
                    if (!percent) yield column.max;
                    yield column.percentOf(target) + share(over, column.percent, percentTotal, percents);
                }
            };
        }
        return sizes;
    }

    private static float share(float amount, float part, float whole, int count) {
        return whole > 0f ? amount * part / whole : amount / Math.max(1, count);
    }

    /** {@code SynchronizeAssignableTableInlineSizeAndColumnsFixed}. */
    private static float[] distributeFixed(float target, List<Column> columns) {
        float[] sizes = new float[columns.size()];
        if (sizes.length == 0) return sizes;
        float percentWidth = 0f, fixedWidth = 0f, assigned = 0f;
        int percents = 0, fixeds = 0, autos = 0, zeros = 0;
        for (Column column : columns) {
            if (!Float.isNaN(column.percent)) {
                percents++;
                percentWidth += column.percentOf(target);
            } else if (column.isFixed() && column.max != 0f) {
                fixeds++;
                fixedWidth += column.max;
            } else if (column.constrained && column.max == 0f) {
                zeros++;
            } else {
                autos++;
            }
        }
        int last = -1;
        if (fixeds > 0) {
            float room = Math.max(0f, target - percentWidth);
            boolean scaled = fixedWidth < room && autos == 0 || fixedWidth > target;
            float scale = scaled ? room / fixedWidth : 1f;
            for (int i = 0; i < sizes.length; i++) {
                Column column = columns.get(i);
                if (!Float.isNaN(column.percent) || !column.isFixed() || column.max == 0f) continue;
                last = i;
                sizes[i] = scale * column.max;
                assigned += sizes[i];
            }
        }
        if (assigned >= target) return sizes;
        if (percents > 0) {
            float room = target - assigned;
            boolean scaled = percentWidth < room && autos == 0 || percentWidth > room;
            float scale = scaled && percentWidth != 0f ? room / percentWidth : 1f;
            for (int i = 0; i < sizes.length; i++) {
                Column column = columns.get(i);
                if (Float.isNaN(column.percent)) continue;
                last = i;
                sizes[i] = scaled && percentWidth == 0f ? room / percents : scale * column.percentOf(target);
                assigned += sizes[i];
            }
        }
        float room = target - assigned;
        boolean widenZeros = zeros == sizes.length;
        for (int i = 0; i < sizes.length; i++) {
            Column column = columns.get(i);
            boolean zero = column.constrained && column.max == 0f;
            if (!Float.isNaN(column.percent) || column.isFixed() && column.max != 0f || zero && !widenZeros) continue;
            last = i;
            sizes[i] = room / (widenZeros ? zeros : autos);
            assigned += sizes[i];
        }
        if (last >= 0) sizes[last] += target - assigned;
        return sizes;
    }

    // ---------------------------------------------------------------- rows

    /** What {@link #firstBaseline} answers where only text could say. */
    private static final float UNKNOWN = -1f;

    /**
     * How far down {@code node}, as just laid out, its first baseline is: NaN where it has none. A flex or grid container
     * with children always has one, its first child's bottom where nothing in it does.
     */
    private float firstBaseline(NodeId node) {
        List<NodeId> children = tree.getChildren(node);
        // A replaced element is measured too, and has no line in it
        if (children.isEmpty()) {
            return tree.getMeasureFunc(node) == null || tree.getStyle(node).itemIsReplaced ? Float.NaN : UNKNOWN;
        }
        TaffyDisplay display = tree.getStyle(node).getDisplay();
        for (NodeId child : children) {
            TaffyStyle style = tree.getStyle(child);
            if (style.getDisplay() == TaffyDisplay.NONE || style.getPosition() == TaffyPosition.ABSOLUTE) continue;
            float baseline = firstBaseline(child);
            if (baseline == UNKNOWN) return UNKNOWN;
            Layout at = tree.getUnroundedLayout(child);
            if (!Float.isNaN(baseline)) return at.location().y + baseline;
            if (display == TaffyDisplay.FLEX || display == TaffyDisplay.GRID) return at.location().y + at.size().height;
        }
        return Float.NaN;
    }

    /**
     * The baseline cells of a row share one baseline, the lowest of theirs, and each moves its content down to it: how
     * tall the row has to be for that. A cell with no line in it lines up the bottom of its content box, and one over
     * several rows counts only above the line, as in Chrome.
     */
    private float alignBaselines(Row row, List<Column> columns, float[] sizes, float spacingX, float tableWidth) {
        List<Cell> cells = new ArrayList<>();
        for (Cell cell : row.cells) {
            cell.shift = 0f;
            if (cell.own == null) continue;
            TableStyle of = tree.getStyle(cell.own).table;
            if (of != null && of.baseline()) cells.add(cell);
        }
        if (cells.size() < 2 || row.node != null && !tree.getStyle(row.node).table.baseline()) return 0f;
        float[] baselines = new float[cells.size()];
        float ascent = 0f, descent = 0f;
        for (int i = 0; i < baselines.length; i++) {
            Cell cell = cells.get(i);
            float width = width(cell, columns, sizes, spacingX);
            FloatSize size = layout.performChildLayout(cell.own, FloatSize.of(width, Float.NaN),
                    FloatSize.of(width, Float.NaN), new TaffySize<>(AvailableSpace.definite(width), AvailableSpace.maxContent()),
                    SizingMode.CONTENT_SIZE, TaffyLine.FALSE).size();
            float baseline = firstBaseline(cell.own);
            if (Float.isNaN(baseline)) {
                TaffyStyle style = tree.getStyle(cell.own);
                baseline = tree.getChildren(cell.own).isEmpty() ? UNKNOWN : size.height
                        - Resolve.resolveRectOrZero(style.getPadding(), tableWidth).bottom
                        - Resolve.resolveRectOrZero(style.getBorder(), tableWidth).bottom;
            }
            baselines[i] = baseline;
            if (baseline == UNKNOWN) continue;
            ascent = Math.max(ascent, baseline);
            if (cell.rowSpan == 1) descent = Math.max(descent, size.height - baseline);
        }
        for (int i = 0; i < baselines.length; i++) {
            if (baselines[i] >= 0f) cells.get(i).shift = ascent - baselines[i];
        }
        return ascent + descent;
    }

    /**
     * Whether {@code node} is a scrolling box of a percentage height, which a row is measured with as its minimum only,
     * as in Chrome: what it holds scrolls in whatever height the row gives.
     */
    private boolean scrollsByPercent(NodeId node) {
        TaffyStyle style = tree.getStyle(node);
        return style.getSize().height.isPercent() && (style.getOverflow().x.isScrollContainer()
                || style.getOverflow().y.isScrollContainer());
    }

    private float leastHeight(NodeId node) {
        return Math.max(0f, or(resolve(tree.getStyle(node).getMinSize().height, Float.NaN), 0f));
    }

    /** How much of a cell's measured height its {@link #scrollsByPercent} children account for. */
    private float scrolledByPercent(NodeId cell, float width) {
        float over = 0f;
        for (NodeId child : tree.getChildren(cell)) {
            if (!scrollsByPercent(child)) continue;
            float height = measure(child, FloatSize.of(Float.NaN, Float.NaN), FloatSize.of(width, Float.NaN),
                    AvailableSpace.definite(width), AvailableSpace.maxContent(), SizingMode.INHERENT_SIZE).height;
            over += Math.max(0f, height - leastHeight(child));
        }
        return over;
    }

    /** Two margins meeting: the larger of those that push apart, less the larger of those that pull together. */
    private static float collapsed(float above, float below) {
        return Math.max(Math.max(above, 0f), Math.max(below, 0f)) + Math.min(Math.min(above, 0f), Math.min(below, 0f));
    }

    private void rowHeights(Section section, List<Column> columns, float[] sizes, float spacingX, float spacingY, float tableWidth,
                            boolean tableTall) {
        float total = 0f;
        List<Tall> spanning = new ArrayList<>();
        for (int r = 0; r < section.rows.size(); r++) {
            Row row = section.rows.get(r);
            float height = 0f;
            TaffyStyle style = row.node == null ? null : tree.getStyle(row.node);
            if (style != null) {
                TaffyDimension own = style.getSize().height;
                if (own.isPercent()) row.percent = own.getValue() * 100f;
                if (own.isLength()) height = own.getValue();
                row.constrained = own.isPercent() || own.isLength();
            }
            height = Math.max(height, alignBaselines(row, columns, sizes, spacingX, tableWidth));
            for (int i = 0; i < row.cells.size(); i++) {
                Cell cell = row.cells.get(i);
                float content = 0f, below = 0f, width = width(cell, columns, sizes, spacingX);
                for (NodeId node : cell.nodes) {
                    boolean padded = node.equals(cell.own) && percentPadding(tree.getStyle(node));
                    boolean own = node.equals(cell.own);
                    boolean restricted = tableTall || cell.own != null && tree.getStyle(cell.own).getSize().height.isLength();
                    if (!own) {
                        // Content with no cell of its own stands in one, where its margins count and meet as siblings' do
                        FloatRect margin = margins(node, width);
                        content += collapsed(below, margin.top);
                        below = margin.bottom;
                    }
                    content += restricted && !own && scrollsByPercent(node) ? leastHeight(node) : measure(node,
                            FloatSize.of(own ? width : filled(node, width), own ? percentBase(node) : Float.NaN),
                            FloatSize.of(padded ? tableWidth : width, Float.NaN), AvailableSpace.definite(width), AvailableSpace.maxContent(),
                            sizing(cell, node)).height;
                    if (restricted && own) content -= scrolledByPercent(node, width);
                }
                cell.contentHeight = content += below;
                if (cell.rowSpan > 1) {
                    TaffyStyle of = tree.getStyle(cell.own);
                    if (of.getSize().height.isLength()) {
                        float edges = verticalEdges(of, tableWidth), css = of.getSize().height.getValue();
                        content = Math.max(content, of.getBoxSizing() == BoxSizing.CONTENT_BOX ? css + edges : Math.max(css, edges));
                    }
                    spanning.add(new Tall(r, cell.rowSpan, content));
                    continue;
                }
                height = Math.max(height, content);
                if (cell.own == null) continue;
                TaffyStyle of = tree.getStyle(cell.own);
                TaffyDimension css = of.getSize().height;
                if (css.isPercent()) {
                    row.percent = Float.isNaN(row.percent) ? css.getValue() * 100f : Math.max(row.percent, css.getValue() * 100f);
                    row.constrained = true;
                } else if (css.isLength()) {
                    float edges = verticalEdges(of, tableWidth);
                    height = Math.max(height, of.getBoxSizing() == BoxSizing.CONTENT_BOX
                            ? css.getValue() + edges : Math.max(css.getValue(), edges));
                    row.constrained = true;
                }
            }
            row.height = height;
        }
        spanning.sort(Tall::inOrder);
        for (Tall each : spanning) {
            distributeToRows(section.rows.subList(each.row, each.row + each.rows), each.height, spacingY, Float.NaN, true);
        }
        for (Row row : section.rows) total += row.height;
        total += Math.max(0, section.rows.size() - 1) * spacingY;
        if (section.node != null) {
            TaffyDimension own = tree.getStyle(section.node).getSize().height;
            if (own.isLength() && own.getValue() > total) {
                distributeToRows(section.rows, own.getValue(), spacingY, own.getValue(), false);
                total = own.getValue();
            }
        }
        section.height = total;
    }

    /** A cell over several rows, and the height it wants of them together. */
    private record Tall(int row, int rows, float height) {

        /** Blink's order: the one inside another first, and the taller of two over the same rows. */
        static int inOrder(Tall a, Tall b) {
            if (a.row == b.row && a.rows == b.rows) return Float.compare(b.height, a.height);
            if (a.within(b)) return -1;
            if (b.within(a)) return 1;
            return Integer.compare(a.row, b.row);
        }

        private boolean within(Tall other) {
            return row >= other.row && row + rows <= other.row + other.rows;
        }
    }

    /**
     * {@code DistributeExcessBlockSizeToRows}.
     *
     * @param spanning whether it is for a cell over all of {@code rows}
     */
    private static void distributeToRows(List<Row> rows, float wanted, float spacing, float percentBasis, boolean spanning) {
        if (rows.isEmpty()) return;
        List<Row> percentShort = new ArrayList<>(), open = new ArrayList<>(), empty = new ArrayList<>(),
                emptyOpen = new ArrayList<>(), full = new ArrayList<>();
        float total = 0f, deficit = 0f, openHeight = 0f;
        int constrainedFull = 0;
        for (Row row : rows) {
            total += row.height;
            boolean isEmpty = row.height == 0f;
            if (row.percent > 0f && !Float.isNaN(percentBasis)) {
                float short_ = Math.max(0f, row.percent * percentBasis / 100f - row.height);
                if (short_ != 0f) {
                    percentShort.add(row);
                    deficit += short_;
                    isEmpty = false;
                }
            }
            boolean constrained = row.constrained && (Float.isNaN(row.percent) || !Float.isNaN(percentBasis));
            if (isEmpty) {
                empty.add(row);
                if (!constrained) emptyOpen.add(row);
            } else {
                full.add(row);
                if (constrained) constrainedFull++;
                else {
                    open.add(row);
                    openHeight += row.height;
                }
            }
        }
        float spare = wanted - spacing * (rows.size() - 1) - total;
        if (spare <= 0f) return;
        if (!percentShort.isEmpty()) {
            float give = Math.min(deficit, spare);
            for (Row row : percentShort) {
                float delta = give * Math.max(0f, row.percent * percentBasis / 100f - row.height) / deficit;
                row.height += delta;
                total += delta;
            }
            spare -= give;
            if (spare <= 0.01f) return;
        }
        if (spanning) {
            List<Row> starts = new ArrayList<>();
            for (Row row : rows.subList(1, rows.size())) if (row.spanStarts) starts.add(row);
            if (!starts.isEmpty()) {
                for (Row row : starts) row.height += spare / starts.size();
                return;
            }
        }
        if (!open.isEmpty()) {
            for (Row row : open) row.height += spare * row.height / openHeight;
            return;
        }
        if (spanning && empty.size() == rows.size()) {
            rows.get(rows.size() - 1).height += spare;
            return;
        }
        if (!spanning && !empty.isEmpty() && (empty.size() == rows.size() || empty.size() + constrainedFull == rows.size())) {
            List<Row> grow = emptyOpen.isEmpty() ? empty : emptyOpen;
            for (Row row : grow) row.height = spare / grow.size();
            return;
        }
        float fullTotal = total;
        for (Row row : full) row.height += spare * row.height / fullTotal;
    }

    /**
     * Whether a cell's content sizes this table with no width set on the way: then its percentages don't widen its
     * max-content width, as in Chrome.
     */
    private boolean inAutoCell(NodeId node) {
        for (NodeId above = tree.getParent(node); above != null; above = tree.getParent(above)) {
            TaffyStyle style = tree.getStyle(above);
            if (!style.getSize().width.isAuto()) return false;
            if (style.table != null && style.table.part() == TableStyle.Part.CELL) return true;
        }
        return false;
    }

    private boolean flexOrGridItem(NodeId node) {
        NodeId parent = tree.getParent(node);
        if (parent == null) return false;
        TaffyDisplay display = tree.getStyle(parent).getDisplay();
        return display == TaffyDisplay.FLEX || display == TaffyDisplay.GRID;
    }

    /** Whether a row group takes spacing: an empty one with no height takes none, as in Chrome. */
    private static boolean spaced(Section section) {
        return !section.rows.isEmpty() || section.height > 0f;
    }

    private static int spaced(List<Section> sections) {
        int count = 0;
        for (Section section : sections) if (spaced(section)) count++;
        return count;
    }

    /** {@code DistributeTableBlockSizeToSections}. */
    private static void distributeToSections(float spacing, float tableHeight, List<Section> sections) {
        if (sections.isEmpty()) return;
        float room = Math.max(0f, tableHeight - (spaced(sections) + 1) * spacing);
        float least = 0f, wanted = 0f;
        boolean hasBody = false;
        for (Section section : sections) {
            least += section.height;
            wanted += Float.isNaN(section.percent) ? section.height : Math.max(section.height, section.percent * room / 100f);
            hasBody |= section.tbody;
        }
        if (room <= least) return;
        List<Section> percents = new ArrayList<>();
        for (Section section : sections) if (!Float.isNaN(section.percent)) percents.add(section);
        if (!percents.isEmpty() && wanted > least) {
            float give = Math.min(wanted, room) - least, gap = wanted - least;
            for (Section section : percents) {
                float delta = give * (Math.max(section.height, section.percent * room / 100f) - section.height) / gap;
                section.height += delta;
                section.redistribute = true;
                least += delta;
            }
        }
        List<Section> grow = new ArrayList<>();
        for (int pick = 0; pick < 3 && grow.isEmpty(); pick++) {
            for (Section section : sections) {
                if (hasBody && !section.tbody) continue;
                int kind = !Float.isNaN(section.percent) ? 2 : section.constrained ? 1 : 0;
                if (kind == pick) grow.add(section);
            }
        }
        float spare = room - least;
        if (spare > 0f && !grow.isEmpty()) {
            float total = 0f;
            for (Section section : grow) total += section.height;
            for (Section section : grow) {
                section.height += share(spare, section.height, total, grow.size());
                section.redistribute = true;
            }
        }
        for (Section section : sections) {
            if (section.redistribute) distributeToRows(section.rows, section.height, spacing, section.height, false);
        }
    }

    // ---------------------------------------------------------------- placing

    private void place(NodeId table, Grid grid, float width, FloatSize size, FloatRect border, FloatRect padding, float spacingX,
                       float spacingY, float rowWidth, List<Column> columns, float[] sizes, float[] offsets, float[] captionHeights,
                       float gridHeight) {
        int order = 0;
        float top = 0f;
        for (int i = 0; i < captionHeights.length; i++) {
            NodeId caption = grid.captions.get(i);
            if (!tree.getStyle(caption).table.captionBottom()) top = placeCaption(caption, order++, top, width, captionHeights[i]);
        }
        float left = border.left + padding.left + spacingX;
        float y = top + border.top + padding.top + spacingY;
        float rowsTop = y;
        for (Section section : grid.sections) {
            float sectionY = 0f;
            for (int r = 0; r < section.rows.size(); r++) {
                Row row = section.rows.get(r);
                float rowX = section.node == null ? left : 0f;
                // CrystalGUI: a collapsed row stands where the row before it ends, as in Chrome
                float from = row.collapsed && sectionY > 0f ? sectionY - spacingY : sectionY;
                float rowY = section.node == null ? y + from : from;
                for (int i = 0; i < row.cells.size(); i++) {
                    Cell cell = row.cells.get(i);
                    float x = (row.node == null ? rowX : 0f) + start(cell, columns, offsets);
                    float cellWidth = width(cell, columns, sizes, spacingX);
                    float cellY = row.node == null ? rowY : 0f;
                    float stacked = 0f, below = 0f;
                    // CrystalGUI: as in Chrome, a cell with no width left ends the column before, without its spacing, and
                    // one that starts in a collapsed row has no height
                    if (cellWidth == 0f && cell.column > 0 && columns.get(cell.column).collapsed) x -= spacingX;
                    if (cell.own != null) {
                        tree.setCutByCollapse(cell.own, cut(section, r, cell, columns));
                        tree.setCellShift(cell.own, cell.shift);
                    }
                    for (NodeId node : cell.nodes) {
                        // A real cell fills its row; content with no cell of its own keeps its height
                        float height = node.equals(cell.own) ? height(section, r, cell, spacingY) : cell.contentHeight;
                        FloatSize known = node.equals(cell.own) ? FloatSize.of(cellWidth, height)
                                : FloatSize.of(filled(node, cellWidth), Float.NaN);
                        // A scrolling box of a percentage height takes it of the row, in a table of a stated height
                        if (!node.equals(cell.own) && scrollsByPercent(node) && !tree.getStyle(table).getSize().height.isAuto()) {
                            float row0 = height(section, r, cell, spacingY);
                            known = FloatSize.of(known.width, Math.max(leastHeight(node),
                                    tree.getStyle(node).getSize().height.getValue() * row0));
                        }
                        // Content with no cell of its own has no height to take a percentage of
                        // A cell's own percentage padding is of the table inside its outer spacing
                        boolean padded = node.equals(cell.own) && percentPadding(tree.getStyle(node));
                        FloatSize within = FloatSize.of(padded ? rowWidth : cellWidth, node.equals(cell.own) ? height : Float.NaN);
                        // CrystalGUI: a cell is as tall as its rows even where its padding is taller, as a collapsed row's is
                        float shown = node.equals(cell.own) ? row.collapsed ? 0f : height : Float.NaN;
                        if (!node.equals(cell.own)) {
                            FloatRect margin = margins(node, cellWidth);
                            stacked += collapsed(below, margin.top);
                            below = margin.bottom;
                        }
                        stacked += put(node, order++, x, cellY + stacked, known, within, shown).height;
                    }
                }
                if (row.node != null) set(row.node, order++, rowX, rowY, FloatSize.of(rowWidth, row.height));
                if (!row.collapsed) sectionY += row.height + spacingY;
            }
            // An empty group stands before the spacing the next one takes
            float sectionTop = spaced(section) ? y : y - spacingY;
            if (section.node != null) set(section.node, order++, left, sectionTop, FloatSize.of(rowWidth, section.height));
            if (!section.gone && spaced(section)) y += section.height + spacingY;
        }
        float columnsHeight = Math.max(0f, y - spacingY - rowsTop);
        int column = 0;
        for (NodeId node : grid.columnNodes) {
            List<NodeId> inner = tree.getChildren(node);
            int span = span(node);
            float x = column < offsets.length ? offsets[column] : 0f;
            int end = Math.min(column + span, sizes.length) - 1;
            float right = x;
            for (int i = column; i <= end; i++) {
                x = Math.min(x, offsets[i]);
                right = Math.max(right, offsets[i] + sizes[i]);
            }
            float spanned = right - x;
            boolean shut = collapsed(node);
            // CrystalGUI: a column the table has no track for has no box, as in Chrome
            // One that shows nothing stands at the table's top, outside its border and spacing
            set(node, order++, left + x, shut || spanned == 0f ? top : rowsTop, FloatSize.of(spanned, shut || column >= sizes.length ? 0f : columnsHeight));
            int at = column;
            for (NodeId col : inner) {
                Cell covers = new Cell();
                covers.column = at;
                covers.span = Math.max(1, tree.getStyle(col).columnSpan);
                boolean has = at < sizes.length;
                set(col, order++, has ? start(covers, columns, offsets) - x : 0f, 0f,
                        FloatSize.of(has ? width(covers, columns, sizes, spacingX) : 0f,
                                !has || sizes[at] == 0f || shut || collapsed(col) ? 0f : columnsHeight));
                at += covers.span;
            }
            column += span;
        }
        float bottom = top + gridHeight;
        for (int i = 0; i < captionHeights.length; i++) {
            NodeId caption = grid.captions.get(i);
            if (tree.getStyle(caption).table.captionBottom()) bottom = placeCaption(caption, order++, bottom, width, captionHeights[i]);
        }
        // An absolute box in the table, a row group or a row is laid out against it
        for (Positioned positioned : grid.outOfFlow) {
            boolean own = positioned.owner().equals(table);
            new BlockComputer(layout).placeAbsolute(List.of(positioned.child()),
                    own ? size : tree.getUnroundedLayout(positioned.owner()).size(), own ? border : FloatRect.zero());
        }
        for (NodeId child : grid.hidden) layout.computeHiddenLayout(child);
    }

    private float placeCaption(NodeId caption, int order, float y, float width, float height) {
        FloatRect margin = margins(caption, width);
        float inside = Math.max(0f, width - margin.left - margin.right);
        put(caption, order, margin.left, y + margin.top, FloatSize.of(inside, height), FloatSize.of(width, Float.NaN), Float.NaN);
        return y + margin.top + height + margin.bottom;
    }

    /** Lays a node out in the known size and puts it there, {@code shown} tall where that is given. */
    private FloatSize put(NodeId node, int order, float x, float y, FloatSize known, FloatSize parent, float shown) {
        TaffySize<AvailableSpace> space = new TaffySize<>(
                Float.isNaN(parent.width) ? AvailableSpace.maxContent() : AvailableSpace.definite(parent.width),
                Float.isNaN(parent.height) ? AvailableSpace.maxContent() : AvailableSpace.definite(parent.height));
        LayoutOutput output = layout.performChildLayout(node, known, parent, space, SizingMode.INHERENT_SIZE, TaffyLine.FALSE);
        TaffyStyle style = tree.getStyle(node);
        float basis = Float.isNaN(parent.width) ? 0f : parent.width;
        // A cell is as wide as its columns, whatever its padding comes to
        FloatSize size = Float.isNaN(shown) ? output.size() : FloatSize.of(known.width, shown);
        tree.setUnroundedLayout(node, new Layout(order, offset(style, x, y, parent), size, output.contentSize(),
                FloatSize.zero(), Resolve.resolveRectOrZero(style.getBorder(), basis),
                Resolve.resolveRectOrZero(style.getPadding(), basis), FloatRect.zero()));
        return size;
    }

    /** A row, a row group or a column: a rectangle with nothing to lay out of its own. */
    private void set(NodeId node, int order, float x, float y, FloatSize size) {
        tree.setUnroundedLayout(node, new Layout(order, offset(tree.getStyle(node), x, y, size), size, size.copy(), FloatSize.zero(),
                FloatRect.zero(), FloatRect.zero(), FloatRect.zero()));
        // Never cached, so left marked dirty a change inside it would stop here
        tree.laidOutUncached(node);
    }

    /** Where {@code position: relative} moves a part to. */
    private static FloatPoint offset(TaffyStyle style, float x, float y, FloatSize parent) {
        if (style.getPosition() == TaffyPosition.ABSOLUTE) return new FloatPoint(x, y);
        float left = or(style.getInset().left.maybeResolve(parent.width), Float.NaN);
        float right = or(style.getInset().right.maybeResolve(parent.width), Float.NaN);
        float top = or(style.getInset().top.maybeResolve(parent.height), Float.NaN);
        float bottom = or(style.getInset().bottom.maybeResolve(parent.height), Float.NaN);
        return new FloatPoint(x + (Float.isNaN(left) ? -or(right, 0f) : left), y + (Float.isNaN(top) ? -or(bottom, 0f) : top));
    }

    /** The width a block with no width of its own takes in a column; NaN for what sizes itself. */
    private float filled(NodeId node, float column) {
        TaffyStyle style = tree.getStyle(node);
        if (!style.getSize().width.isAuto() || style.itemIsTable) return Float.NaN;
        FloatRect margin = margins(node, column);
        return Math.max(0f, column - margin.left - margin.right);
    }

    private FloatSize measure(NodeId node, FloatSize known, FloatSize parent, AvailableSpace across, AvailableSpace down,
                              SizingMode mode) {
        return layout.measureChildSize(node, known, parent, new TaffySize<>(across, down), mode, TaffyLine.FALSE);
    }

    /** A cell's size is the row's and the column's to decide; content with no cell of its own keeps the one it asks. */
    private static SizingMode sizing(Cell cell, NodeId node) {
        return node.equals(cell.own) ? SizingMode.CONTENT_SIZE : SizingMode.INHERENT_SIZE;
    }

    private FloatRect margins(NodeId node, float basis) {
        TaffyStyle style = tree.getStyle(node);
        return new FloatRect(or(style.getMargin().left.maybeResolve(basis), 0f), or(style.getMargin().right.maybeResolve(basis), 0f),
                or(style.getMargin().top.maybeResolve(basis), 0f), or(style.getMargin().bottom.maybeResolve(basis), 0f));
    }

    private static float horizontalEdges(TaffyStyle style) {
        FloatRect border = Resolve.resolveRectOrZero(style.getBorder(), 0f), padding = Resolve.resolveRectOrZero(style.getPadding(), 0f);
        return border.left + border.right + padding.left + padding.right;
    }

    private static float verticalEdges(TaffyStyle style, float basis) {
        FloatRect border = Resolve.resolveRectOrZero(style.getBorder(), basis), padding = Resolve.resolveRectOrZero(style.getPadding(), basis);
        return border.top + border.bottom + padding.top + padding.bottom;
    }

    private static boolean percentPadding(TaffyStyle style) {
        TaffyRect<LengthPercentage> padding = style.getPadding();
        return padding.left.isPercent() || padding.left.isCalc() || padding.right.isPercent() || padding.right.isCalc();
    }

    /** The length in a {@code calc()} padding with a percentage, which a measure with no width reads as nothing. */
    private static float calcLength(LengthPercentage padding) {
        if (!padding.isCalc()) return 0f;
        CalcExpression calc = padding.getCalcExpression();
        return calc.resolve(0f) == calc.resolve(100f) ? 0f : calc.resolve(0f);
    }

    private static float resolve(TaffyDimension dimension, float basis) {
        return dimension.isLength() ? dimension.getValue() : dimension.isPercent() ? dimension.getValue() * basis : Float.NaN;
    }

    /** The percentage a column or cell's width is: a {@code calc()} with no length in it is one, as in Chrome. NaN if none. */
    private static float percent(TaffyDimension width) {
        if (width.isPercent()) return width.getValue() * 100f;
        if (!width.isCalc()) return Float.NaN;
        CalcExpression calc = width.getCalcExpression();
        float share = calc.resolve(100f);
        // Not a min() or a clamp(), which stop growing with the width
        return calc.resolve(0f) == 0f && Math.abs(calc.resolve(1_000_000f) - share * 10_000f) < 1f ? share : Float.NaN;
    }

    private static float or(float value, float otherwise) {
        return Float.isNaN(value) ? otherwise : value;
    }
}
