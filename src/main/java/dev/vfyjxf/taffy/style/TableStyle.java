package dev.vfyjxf.taffy.style;

/**
 * CrystalGUI: a node's part in a CSS table, which {@code TaffyStyle.table} holds in the web layout.
 *
 * <pre>{@code
 * style.table = new TableStyle(TableStyle.Part.TABLE, false, false, 2f, 2f, false, false, false);
 * cellStyle.table = TableStyle.of(TableStyle.Part.CELL);
 * }</pre>
 *
 * <p>Only the table's own {@code fixed}, {@code collapse} and spacing are read, and a caption's {@code captionBottom}.
 * A part that says it's a table is laid out by {@code TableComputer}, which also lays out the parts inside it; a cell
 * and a caption lay out their own children by their {@code display}.</p>
 *
 * @param fixed         {@code table-layout: fixed}
 * @param collapse      {@code border-collapse: collapse}
 * @param spacingX      {@code border-spacing} across, in pixels
 * @param spacingY      {@code border-spacing} down, in pixels
 * @param captionBottom {@code caption-side: bottom}
 */
public record TableStyle(Part part, boolean fixed, boolean collapse, float spacingX, float spacingY,
                         boolean captionBottom, boolean collapsed, boolean baseline) {

    /** What the node is in a table. */
    public enum Part {TABLE, HEADER_GROUP, ROW_GROUP, FOOTER_GROUP, ROW, CELL, CAPTION, COLUMN}

    /** A part that says nothing but what it is. */
    public static TableStyle of(Part part) {
        return new TableStyle(part, false, false, 0f, 0f, false, false, false);
    }
}
