package dev.vfyjxf.taffy.style;

/**
 * Used to control how child nodes are aligned.
 * For Flexbox it controls alignment in the cross axis.
 * For Grid it controls alignment in the block axis.
 * 
 * @see <a href="https://developer.mozilla.org/en-US/docs/Web/CSS/align-items">MDN - align-items</a>
 */
public enum AlignItems {
    /**
     * Unspecified/auto value used as a non-null sentinel.
     * <p>
     * The effective behavior depends on the algorithm context (e.g. defaulting to STRETCH).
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
    
    /** Items are packed along the center of the cross axis */
    CENTER,
    
    /** Items are aligned such as their baselines align */
    BASELINE,
    
    /** Stretch to fill the container */
    STRETCH,

    /** Line the last baselines up; an end where there's no row to share one. */
    LAST_BASELINE,

    // CrystalGUI: the start or end of the item's own direction, and CSS's `safe` before a position

    SELF_START,
    SELF_END,
    /** CSS's {@code anchor-center}: centre here, and on the anchor where its host places an anchored box. */
    ANCHOR_CENTER,
    /** CSS's {@code legacy left}, {@code right} and {@code center}: the position, which an unset child takes too. */
    LEGACY_LEFT,
    LEGACY_RIGHT,
    LEGACY_CENTER,
    SAFE_START,
    SAFE_END,
    SAFE_FLEX_START,
    SAFE_FLEX_END,
    SAFE_CENTER,
    SAFE_SELF_START,
    SAFE_SELF_END;

    /** Whether a box too big for its room goes to the start instead. */
    public boolean isSafe() {
        return ordinal() >= SAFE_START.ordinal();
    }

    /** This without {@code safe}: {@code SAFE_CENTER.keyword()} is {@code CENTER}. */
    public AlignItems keyword() {
        return switch (this) {
            case ANCHOR_CENTER, LEGACY_CENTER -> CENTER;
            case LEGACY_LEFT -> START;
            case LEGACY_RIGHT -> END;
            case SAFE_START -> START;
            case SAFE_END -> END;
            case SAFE_FLEX_START -> FLEX_START;
            case SAFE_FLEX_END -> FLEX_END;
            case SAFE_CENTER -> CENTER;
            case SAFE_SELF_START -> SELF_START;
            case SAFE_SELF_END -> SELF_END;
            default -> this;
        };
    }

    /**
     * The position a layout works with: no {@code safe}, and no {@code self}.
     *
     * <pre>{@code
     * AlignItems align = raw.resolved(childIsRtl != containerIsRtl);   // along the inline axis
     * AlignItems align = raw.resolved(false);                          // along the block axis
     * boolean safe = raw.isSafe();                                     // ask before resolving
     * }</pre>
     *
     * @param opposite whether the item's own start is the container's end on this axis
     */
    public AlignItems resolved(boolean opposite) {
        AlignItems keyword = keyword();
        if (keyword == SELF_START) return opposite ? END : START;
        if (keyword == SELF_END) return opposite ? START : END;
        return keyword;
    }
}
