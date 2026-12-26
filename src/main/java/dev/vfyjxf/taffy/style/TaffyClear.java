package dev.vfyjxf.taffy.style;

/** CSS {@code clear}: the floats a block starts below. The inline sides follow the container's direction. */
public enum TaffyClear {
    NONE,
    LEFT,
    RIGHT,
    BOTH,
    INLINE_START,
    INLINE_END;

    /** {@link #LEFT}, {@link #RIGHT}, {@link #BOTH} or {@link #NONE}. */
    public TaffyClear physical(boolean rtl) {
        return switch (this) {
            case INLINE_START -> rtl ? RIGHT : LEFT;
            case INLINE_END -> rtl ? LEFT : RIGHT;
            default -> this;
        };
    }
}
