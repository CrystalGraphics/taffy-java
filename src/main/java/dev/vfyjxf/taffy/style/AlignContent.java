package dev.vfyjxf.taffy.style;

/**
 * Sets the distribution of space between and around content items.
 * For Flexbox it controls alignment in the cross axis.
 * For Grid it controls alignment in the block axis.
 * 
 * @see <a href="https://developer.mozilla.org/en-US/docs/Web/CSS/align-content">MDN - align-content</a>
 */
public enum AlignContent {
    /**
     * Unspecified/auto value used as a non-null sentinel.
     * <p>
     * The effective behavior depends on the algorithm context (e.g. grid defaults to STRETCH).
     */
    AUTO,

    /** Items are packed toward the start of the axis */
    START,
    
    /** Items are packed toward the end of the axis */
    END,
    
    /**
     * Items are packed towards the flex-relative start of the axis.
     * For flex containers with flex_direction RowReverse or ColumnReverse this is equivalent to End.
     * In all other cases it is equivalent to Start.
     */
    FLEX_START,
    
    /**
     * Items are packed towards the flex-relative end of the axis.
     * For flex containers with flex_direction RowReverse or ColumnReverse this is equivalent to Start.
     * In all other cases it is equivalent to End.
     */
    FLEX_END,
    
    /** Items are centered around the middle of the axis */
    CENTER,
    
    /** Items are stretched to fill the container */
    STRETCH,
    
    /**
     * The first and last items are aligned flush with the edges of the container (no gap).
     * The gap between items is distributed evenly.
     */
    SPACE_BETWEEN,
    
    /**
     * The gap between the first and last items is exactly THE SAME as the gap between items.
     * The gaps are distributed evenly.
     */
    SPACE_EVENLY,
    
    /**
     * The gap between the first and last items is exactly HALF the gap between items.
     * The gaps are distributed evenly in proportion to these ratios.
     */
    SPACE_AROUND,

    // CrystalGUI: CSS's physical positions, which physical() turns into START or END

    LEFT,
    RIGHT,

    // CrystalGUI: CSS's `safe` before a position

    SAFE_START,
    SAFE_END,
    SAFE_FLEX_START,
    SAFE_FLEX_END,
    SAFE_CENTER,
    SAFE_LEFT,
    SAFE_RIGHT;

    /** Whether content too big for its room goes to the start instead. */
    public boolean isSafe() {
        return ordinal() >= SAFE_START.ordinal();
    }

    /**
     * {@code left} and {@code right} as the start or end they are on an axis; {@code start} on one that doesn't run
     * across. Anything else is itself.
     *
     * <pre>{@code justify = justify.physical(isRow, rtl).keyword();}</pre>
     */
    public AlignContent physical(boolean across, boolean rtl) {
        boolean left = this == LEFT || this == SAFE_LEFT;
        if (!left && this != RIGHT && this != SAFE_RIGHT) return this;
        boolean start = !across || left != rtl;
        if (this == SAFE_LEFT || this == SAFE_RIGHT) return start ? SAFE_START : SAFE_END;
        return start ? START : END;
    }

    /** This without {@code safe}: {@code SAFE_CENTER.keyword()} is {@code CENTER}. */
    public AlignContent keyword() {
        return switch (this) {
            case SAFE_START -> START;
            case SAFE_END -> END;
            case SAFE_FLEX_START -> FLEX_START;
            case SAFE_FLEX_END -> FLEX_END;
            case SAFE_CENTER -> CENTER;
            default -> this;
        };
    }
}
