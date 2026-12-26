package dev.vfyjxf.taffy.style;

/** CSS {@code float}, in a block container. The inline sides follow the container's direction. */
public enum TaffyFloat {
    NONE,
    LEFT,
    RIGHT,
    INLINE_START,
    INLINE_END;

    /** {@link #LEFT}, {@link #RIGHT} or {@link #NONE}. */
    public TaffyFloat physical(boolean rtl) {
        return switch (this) {
            case INLINE_START -> rtl ? RIGHT : LEFT;
            case INLINE_END -> rtl ? LEFT : RIGHT;
            default -> this;
        };
    }
}
