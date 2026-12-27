package dev.vfyjxf.taffy.tree;

import dev.vfyjxf.taffy.geometry.FloatPoint;
import dev.vfyjxf.taffy.style.TaffyClear;
import dev.vfyjxf.taffy.style.TaffyFloat;

/**
 * One block's view of its formatting context's floats, ported from Taffy's {@code block.rs} (MIT). Positions in and out
 * are relative to this block's border box.
 *
 * <pre>{@code
 * BlockContext root = BlockContext.root();                        // a box that starts a formatting context
 * BlockContext inner = root.child(y, insetLeft, insetRight);      // a block inside it, sharing its floats
 * }</pre>
 */
final class BlockContext {

    private final FloatContext floats;
    private final float y, left, right;
    private final boolean root;
    private float contentLeft, contentRight;
    private float floatBottom = Float.NEGATIVE_INFINITY;
    // Floats placed while the block's current margin strut could still move them, left then right
    private boolean adjoiningLeft, adjoiningRight;
    // The same for the top strut, set when the first content is committed
    private boolean committed, topLeft, topRight;

    private BlockContext(FloatContext floats, float y, float left, float right, boolean root) {
        this.floats = floats;
        this.y = y;
        this.left = left;
        this.right = right;
        this.root = root;
        this.contentLeft = left;
        this.contentRight = right;
    }

    static BlockContext root() {
        return new BlockContext(new FloatContext(), 0f, 0f, 0f, true);
    }

    BlockContext child(float offsetY, float insetLeft, float insetRight) {
        BlockContext child = new BlockContext(floats, y + offsetY, left + insetLeft, right + insetRight, false);
        child.adjoiningLeft = adjoiningLeft;
        child.adjoiningRight = adjoiningRight;
        return child;
    }

    boolean isRoot() {
        return root;
    }

    void setWidth(float width) {
        floats.setWidth(width);
    }

    void contentInsets(float insetLeft, float insetRight) {
        contentLeft = left + insetLeft;
        contentRight = right + insetRight;
    }

    /** The floats beside this block, from its border box: see {@link FloatContext#bands}. */
    float[] bands() {
        return floats.bands(y, left, right);
    }

    /** Whether any float was placed in the formatting context so far. */
    boolean hasFloats() {
        return floats.hasFloats();
    }

    boolean hasActiveFloats(float minY) {
        return floats.hasActiveFloats(minY + y);
    }

    /** Places a float's margin box, see {@link FloatContext#place}. */
    FloatPoint place(float width, float height, float minY, TaffyFloat side, TaffyClear clear, boolean adjoinsStrut) {
        if (adjoinsStrut) {
            if (side == TaffyFloat.LEFT) adjoiningLeft = true;
            else adjoiningRight = true;
        }
        FloatPoint at = floats.place(width, height, minY + y, contentLeft, contentRight, side, clear);
        floatBottom = Math.max(floatBottom, at.y - y + height);
        return new FloatPoint(at.x - left, at.y - y);
    }

    /** Takes in a float that a line of this block has placed at {@code y}, as high as it could go: its margin box. */
    void placed(float y, float width, float height, boolean toRight) {
        place(width, height, y, toRight ? TaffyFloat.RIGHT : TaffyFloat.LEFT, TaffyClear.NONE, false);
    }

    FloatContext.Slot findSlot(float minY, float minHeight, float marginLeft, float marginRight, boolean rtl,
                               TaffyClear clear, int after) {
        FloatContext.Slot slot = floats.findSlot(minY + y, minHeight, contentLeft, contentRight, marginLeft, marginRight,
                rtl, clear, after);
        return new FloatContext.Slot(slot.segment(), slot.x() - left, slot.y() - y, slot.borderWidth(),
                slot.stretchWidth(), slot.height());
    }

    /** The bottom of the floats {@code clear} names, or negative infinity. */
    float clearedThreshold(TaffyClear clear) {
        return floats.clearedThreshold(clear) - y;
    }

    boolean hasAdjoiningFloat(TaffyClear clear) {
        return switch (clear) {
            case LEFT -> adjoiningLeft;
            case RIGHT -> adjoiningRight;
            case BOTH -> adjoiningLeft || adjoiningRight;
            default -> false;
        };
    }

    /** Content has been put down, so the strut above it is settled and earlier floats no longer adjoin it. */
    void commitStrut() {
        if (!committed) {
            committed = true;
            topLeft = adjoiningLeft;
            topRight = adjoiningRight;
        }
        adjoiningLeft = adjoiningRight = false;
    }

    /** Takes what a child placed under its own top margin, which adjoins this block's strut too. */
    void mergeAdjoining(BlockContext child) {
        adjoiningLeft |= child.committed ? child.topLeft : child.adjoiningLeft;
        adjoiningRight |= child.committed ? child.topRight : child.adjoiningRight;
    }

    /** How far down the floats in this block reach, negative infinity with none. */
    float floatBottom() {
        return floatBottom;
    }

    void addFloatBottom(float bottom) {
        floatBottom = Math.max(floatBottom, bottom);
    }
}
