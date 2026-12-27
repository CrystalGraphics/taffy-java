package dev.vfyjxf.taffy;

import static org.junit.Assert.assertEquals;

import dev.vfyjxf.taffy.geometry.TaffySize;
import dev.vfyjxf.taffy.style.AvailableSpace;
import dev.vfyjxf.taffy.style.FlexDirection;
import dev.vfyjxf.taffy.style.TaffyDimension;
import dev.vfyjxf.taffy.style.TaffyStyle;
import dev.vfyjxf.taffy.tree.NodeId;
import dev.vfyjxf.taffy.tree.TaffyTree;
import org.junit.Test;

/** <b>CrystalGUI's</b>: a column as tall as its content counts a child's {@code max-height}, whatever room it is given. */
public class TaffyColumnMaxHeightTest {

    private static TaffyStyle column() {
        TaffyStyle style = new TaffyStyle();
        style.flexDirection = FlexDirection.COLUMN;
        return style;
    }

    private static float heightIn(AvailableSpace room) {
        TaffyTree tree = new TaffyTree();
        TaffyStyle tall = column();
        tall.size = new TaffySize<>(TaffyDimension.length(100f), TaffyDimension.length(800f));
        tall.flexShrink = 0f;
        TaffyStyle capped = column();
        capped.maxSize = new TaffySize<>(TaffyDimension.auto(), TaffyDimension.length(400f));
        NodeId scroller = tree.newWithChildren(capped, tree.newLeaf(tall));
        TaffyStyle foot = column();
        foot.size = new TaffySize<>(TaffyDimension.length(100f), TaffyDimension.length(24f));
        foot.flexShrink = 0f;
        NodeId box = tree.newWithChildren(column(), scroller, tree.newLeaf(foot));
        tree.computeLayout(box, new TaffySize<>(AvailableSpace.definite(500f), room));
        return tree.getLayout(box).size().height;
    }

    @Test
    public void aCappedChildCountsAsTallAsItsCap() {
        assertEquals(424f, heightIn(AvailableSpace.maxContent()), 0.01f);
        assertEquals(424f, heightIn(AvailableSpace.definite(600f)), 0.01f);
        assertEquals(424f, heightIn(AvailableSpace.definite(2000f)), 0.01f);
    }
}
