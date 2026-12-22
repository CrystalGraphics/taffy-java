package dev.vfyjxf.taffy;

import static org.junit.Assert.assertArrayEquals;

import dev.vfyjxf.taffy.geometry.TaffySize;
import dev.vfyjxf.taffy.style.AlignContent;
import dev.vfyjxf.taffy.style.AvailableSpace;
import dev.vfyjxf.taffy.style.FlexDirection;
import dev.vfyjxf.taffy.style.TaffyDimension;
import dev.vfyjxf.taffy.style.TaffyStyle;
import dev.vfyjxf.taffy.tree.NodeId;
import dev.vfyjxf.taffy.tree.TaffyTree;
import org.junit.Test;

/**
 * CrystalGUI's test that a reversed flex line shares its free space from its last item, as upstream does. Three items,
 * {@code 20}, {@code 40} and {@code 60} long, in a line of {@code 240}: {@code 120} is free.
 */
public class TaffyReversedLineTest {

    private static final float[] LENGTHS = {20f, 40f, 60f};

    @Test
    public void spaceBetweenReachesBothEnds() {
        assertStarts(AlignContent.SPACE_BETWEEN, 220f, 120f, 0f);
    }

    @Test
    public void spaceAroundPutsHalfAShareAtEachEnd() {
        assertStarts(AlignContent.SPACE_AROUND, 200f, 120f, 20f);
    }

    @Test
    public void spaceEvenlyPutsAWholeShareAtEachEnd() {
        assertStarts(AlignContent.SPACE_EVENLY, 190f, 120f, 30f);
    }

    /** One offset for the whole line, which was right before too. */
    @Test
    public void flexStartPacksAgainstTheReversedStart() {
        assertStarts(AlignContent.FLEX_START, 220f, 180f, 120f);
    }

    private static void assertStarts(AlignContent justify, float... expected) {
        assertArrayEquals("row-reverse", expected, starts(FlexDirection.ROW_REVERSE, justify), 0.01f);
        assertArrayEquals("column-reverse", expected, starts(FlexDirection.COLUMN_REVERSE, justify), 0.01f);
    }

    /** Where each item starts along the line, in the order they were added. */
    private static float[] starts(FlexDirection direction, AlignContent justify) {
        boolean row = direction.isRow();
        TaffyTree tree = new TaffyTree();
        NodeId[] items = new NodeId[LENGTHS.length];
        for (int i = 0; i < items.length; i++) {
            TaffyStyle item = new TaffyStyle();
            item.flexShrink = 0f;
            item.size = size(row, LENGTHS[i], 10f);
            items[i] = tree.newLeaf(item);
        }
        TaffyStyle line = new TaffyStyle();
        line.flexDirection = direction;
        line.justifyContent = justify;
        line.size = size(row, 240f, 30f);
        NodeId root = tree.newWithChildren(line, items);
        tree.computeLayout(root, new TaffySize<>(AvailableSpace.definite(400f), AvailableSpace.definite(400f)));
        float[] starts = new float[items.length];
        for (int i = 0; i < items.length; i++) {
            starts[i] = row ? tree.getLayout(items[i]).location().x : tree.getLayout(items[i]).location().y;
        }
        return starts;
    }

    private static TaffySize<TaffyDimension> size(boolean row, float main, float cross) {
        return row ? new TaffySize<>(TaffyDimension.length(main), TaffyDimension.length(cross))
                : new TaffySize<>(TaffyDimension.length(cross), TaffyDimension.length(main));
    }
}
