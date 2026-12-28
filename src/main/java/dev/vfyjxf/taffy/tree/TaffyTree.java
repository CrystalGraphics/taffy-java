package dev.vfyjxf.taffy.tree;

import dev.vfyjxf.taffy.geometry.FloatSize;
import dev.vfyjxf.taffy.geometry.TaffySize;
import dev.vfyjxf.taffy.style.TaffyFloat;
import dev.vfyjxf.taffy.style.AvailableSpace;
import dev.vfyjxf.taffy.style.TaffyDisplay;
import dev.vfyjxf.taffy.style.FlexDirection;
import dev.vfyjxf.taffy.style.TaffyStyle;
import dev.vfyjxf.taffy.tree.grid.SubgridTracks;
import dev.vfyjxf.taffy.util.MeasureFunc;
import dev.vfyjxf.taffy.util.RoundLayout;
import dev.vfyjxf.taffy.collection.Long2ObjectOpenHashMap;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * An entire tree of UI nodes. The entry point to Taffy's high-level API.
 * <p>
 * Allows you to build a tree of UI nodes, run Taffy's layout algorithms over that tree,
 * and then access the resultant layout.
 */
public class TaffyTree {

    private static final int DEFAULT_CAPACITY = 16;

    /** Counter for generating unique node IDs */
    private final AtomicLong nodeIdCounter = new AtomicLong(0);

    /** NodeData storage by node ID -- a primitive-key map, so a lookup boxes nothing. */
    private final Long2ObjectOpenHashMap<NodeData> nodes;

    // CrystalGUI: the track lines of the grids a host watches, for the rules drawn between tracks
    private final Long2ObjectOpenHashMap<Boolean> watchedTracks = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<GridTracks> gridTracks = new Long2ObjectOpenHashMap<>();

    /**
     * A grid's tracks as last laid out: each track's start and size along each axis, in the grid's own pixels. Along
     * each axis, {@code Before} is how many implicit tracks come before the explicit grid, and {@code Template} how
     * many the template writes out, its {@code repeat()}s counted.
     *
     * <p>One is kept per watched grid and its arrays are written again at each layout, so copy what must outlast one.</p>
     */
    public record GridTracks(float[] columnStart, float[] columnSize, float[] rowStart, float[] rowSize,
                             int columnsBefore, int columnsTemplate, int rowsBefore, int rowsTemplate) {
    }

    /** Asks for {@code node}'s tracks each time it is laid out (a grid only); false stops. */
    public void watchTracks(NodeId node, boolean on) {
        if (on) watchedTracks.put(node.getId(), Boolean.TRUE);
        else {
            watchedTracks.remove(node.getId());
            gridTracks.remove(node.getId());
            cutCells.remove(node);
            cellShifts.remove(node);
        }
    }

    /** Whether {@code node}'s tracks are asked for. */
    public boolean watchingGridTracks(NodeId node) {
        return watchingTracks(node);
    }

    boolean watchingTracks(NodeId node) {
        return !watchedTracks.isEmpty() && watchedTracks.containsKey(node.getId());
    }

    /** CrystalGUI: table cells a collapsed row or column takes part of. */
    private final Set<NodeId> cutCells = new HashSet<>();

    void setCutByCollapse(NodeId node, boolean cut) {
        if (cut) cutCells.add(node);
        else cutCells.remove(node);
    }

    /** CrystalGUI: whether the table cell {@code node} lost part of itself to {@code visibility: collapse}, and clips. */
    public boolean cutByCollapse(NodeId node) {
        return !cutCells.isEmpty() && cutCells.contains(node);
    }

    /** CrystalGUI: how far down a table cell's content goes to share its row's baseline. */
    private final Map<NodeId, Float> cellShifts = new HashMap<>();

    void setCellShift(NodeId node, float shift) {
        if (shift > 0f) cellShifts.put(node, shift);
        else cellShifts.remove(node);
    }

    /** CrystalGUI: what to add to the {@code y} of everything in the table cell {@code node}; its layout hasn't got it. */
    public float cellShift(NodeId node) {
        Float shift = cellShifts.isEmpty() ? null : cellShifts.get(node);
        return shift == null ? 0f : shift;
    }

    public void setGridTracks(NodeId node, GridTracks tracks) {
        gridTracks.put(node.getId(), tracks);
    }

    /** The tracks of a watched grid at its last layout, or null. */
    public GridTracks gridTracks(NodeId node) {
        return gridTracks.get(node.getId());
    }

    /** Context data (measure functions) storage by node ID */
    private final Long2ObjectOpenHashMap<MeasureFunc> nodeContextData;

    /** Children of each node */
    private final Long2ObjectOpenHashMap<List<NodeId>> children;

    /** Parent of each node */
    private final Long2ObjectOpenHashMap<NodeId> parents;

    /** Whether to round layout values */
    private boolean useRounding = true;

    /**
     * CrystalGUI: what a percentage inset of {@code node} was of at its last layout, each side NaN where it was of nothing,
     * as with a height that comes from the content. For moving a box whose insets alone changed without a layout.
     */
    public FloatSize insetBasis(NodeId node) {
        return nodes.get(node.getId()).insetBasis;
    }

    void setInsetBasis(NodeId node, FloatSize basis) {
        nodes.get(node.getId()).insetBasis = basis;
    }

    /** CrystalGUI: numbers the layouts, so that what {@link #markFloats} found in an earlier one is out of date. */
    private int floatPass;

    /** CrystalGUI: whether laying {@code node} out places floats in the block formatting context it is in. */
    boolean holdsFloats(NodeId node) {
        return nodes.get(node.getId()).floatPass == floatPass;
    }

    private boolean measuredFloats(long id) {
        MeasureFunc measure = getMeasureFunc(NodeId.of(id));
        return measure != null && measure.holdsFloats();
    }

    /**
     * Marks each box between a float and the box that starts its formatting context, in and under {@code root}: all that is
     * laid out. A page's inline blocks are each laid out on their own, so the whole tree is not to be gone through for one.
     */
    private void markFloats(NodeId root) {
        floatPass++;
        if (nodes.containsKey(root.getId())) markFloatsIn(root);
    }

    /** @return whether {@code node} is a float, or lets one below it reach the box it is in */
    private boolean markFloatsIn(NodeId node) {
        NodeData data = nodes.get(node.getId());
        boolean holds = measuredFloats(node.getId());
        List<NodeId> under = children.get(node.getId());
        if (under != null) for (int i = 0, n = under.size(); i < n; i++) holds |= markFloatsIn(under.get(i));
        if (holds) data.floatPass = floatPass;
        return holds && !BlockComputer.establishesBfc(data.getStyle()) || data.getStyle().getFloating() != TaffyFloat.NONE;
    }

    /** Optional listener for layout change notifications */
    private LayoutChangeListener layoutChangeListener = null;

    /**
     * Creates a new TaffyTree with default capacity.
     */
    public TaffyTree() {
        this(DEFAULT_CAPACITY);
    }

    /**
     * Creates a new TaffyTree with the specified initial capacity.
     */
    public TaffyTree(int capacity) {
        this.nodes = new Long2ObjectOpenHashMap<>(capacity);
        this.nodeContextData = new Long2ObjectOpenHashMap<>(capacity);
        this.children = new Long2ObjectOpenHashMap<>(capacity);
        this.parents = new Long2ObjectOpenHashMap<>(capacity);
    }

    // === Configuration ===

    /**
     * Enable rounding of layout values. Rounding is enabled by default.
     */
    public void enableRounding() {
        this.useRounding = true;
    }

    /**
     * Disable rounding of layout values.
     */
    public void disableRounding() {
        this.useRounding = false;
    }

    /**
     * Returns whether rounding is enabled.
     */
    public boolean roundingEnabled() {
        return useRounding;
    }
    
    /**
     * Sets a listener to be notified when node layouts change during computation.
     * 
     * <p>This allows users to:
     * <ul>
     *   <li>Collect a dirty set of changed nodes for efficient incremental updates</li>
     *   <li>Define custom "root node" concepts and track changes within subtrees</li>
     *   <li>Implement custom layout change handling logic</li>
     * </ul>
     * 
     * @param listener the listener, or null to remove the current listener
     * @see LayoutChangeListener
     */
    public void setLayoutChangeListener(LayoutChangeListener listener) {
        this.layoutChangeListener = listener;
    }
    
    /**
     * Gets the current layout change listener.
     * @return the current listener, or null if none is set
     */
    public LayoutChangeListener getLayoutChangeListener() {
        return layoutChangeListener;
    }

    // === Node Creation ===

    /**
     * Creates and adds a new unattached leaf node to the tree.
     */
    public NodeId newLeaf(TaffyStyle style) {
        long id = nodeIdCounter.getAndIncrement();
        NodeId nodeId = new NodeId(id);
        
        nodes.put(id, new NodeData(style));
        children.put(id, new ArrayList<>());
        parents.put(id, null);
        
        return nodeId;
    }

    /**
     * Creates and adds a new unattached leaf node with a measure function.
     */
    public NodeId newLeafWithMeasure(TaffyStyle style, MeasureFunc measureFunc) {
        long id = nodeIdCounter.getAndIncrement();
        NodeId nodeId = new NodeId(id);
        
        NodeData data = new NodeData(style);
        data.setHasContext(true);
        nodes.put(id, data);
        nodeContextData.put(id, measureFunc);
        children.put(id, new ArrayList<>());
        parents.put(id, null);
        
        return nodeId;
    }

    /**
     * Creates and adds a new node with children.
     */
    public NodeId newWithChildren(TaffyStyle style, NodeId... childNodes) {
        long id = nodeIdCounter.getAndIncrement();
        NodeId nodeId = new NodeId(id);
        
        nodes.put(id, new NodeData(style));
        
        List<NodeId> childList = new ArrayList<>(childNodes.length);
        for (NodeId child : childNodes) {
            parents.put(child.getId(), nodeId);
            childList.add(child);
        }
        
        children.put(id, childList);
        parents.put(id, null);
        
        return nodeId;
    }

    /**
     * Creates and adds a new node with children from a list.
     */
    public NodeId newWithChildren(TaffyStyle style, List<NodeId> childNodes) {
        return newWithChildren(style, childNodes.toArray(new NodeId[0]));
    }

    // === Tree Manipulation ===

    /**
     * Drops all nodes in the tree.
     */
    public void clear() {
        nodes.clear();
        nodeContextData.clear();
        children.clear();
        parents.clear();
    }

    /**
     * Remove a specific node from the tree.
     */
    public void remove(NodeId node) {
        long key = node.getId();
        
        // Remove from parent's children list
        NodeId parent = parents.get(key);
        if (parent != null) {
            List<NodeId> parentChildren = children.get(parent.getId());
            if (parentChildren != null) {
                parentChildren.removeIf(n -> n.equals(node));
            }
        }
        
        // Remove parent references from this node's children
        List<NodeId> nodeChildren = children.get(key);
        if (nodeChildren != null) {
            for (NodeId child : nodeChildren) {
                parents.put(child.getId(), null);
            }
        }
        
        children.remove(key);
        parents.remove(key);
        nodes.remove(key);
        nodeContextData.remove(key);
    }

    // === Context (Measure Function) Management ===

    /**
     * Sets the measure function for a node.
     */
    public void setMeasureFunc(NodeId node, MeasureFunc measureFunc) {
        long key = node.getId();
        NodeData data = nodes.get(key);
        if (data == null) {
            throw TaffyException.invalidInputNode(node);
        }
        
        if (measureFunc != null) {
            data.setHasContext(true);
            nodeContextData.put(key, measureFunc);
        } else {
            data.setHasContext(false);
            nodeContextData.remove(key);
        }
        
        markDirty(node);
    }

    /**
     * Gets the measure function for a node.
     */
    public MeasureFunc getMeasureFunc(NodeId node) {
        return nodeContextData.get(node.getId());
    }

    // === Child Management ===

    /**
     * Adds a child node under the parent.
     */
    public void addChild(NodeId parent, NodeId child) {
        long parentKey = parent.getId();
        long childKey = child.getId();
        
        if (!nodes.containsKey(parentKey)) {
            throw TaffyException.invalidParentNode(parent);
        }
        if (!nodes.containsKey(childKey)) {
            throw TaffyException.invalidChildNode(child);
        }
        
        parents.put(childKey, parent);
        children.get(parentKey).add(child);
        markDirty(parent);
    }

    /**
     * Inserts a child at the given index.
     */
    public void insertChildAtIndex(NodeId parent, int childIndex, NodeId child) {
        long parentKey = parent.getId();
        List<NodeId> parentChildren = children.get(parentKey);
        
        if (parentChildren == null) {
            throw TaffyException.invalidParentNode(parent);
        }
        
        int childCount = parentChildren.size();
        if (childIndex > childCount) {
            throw TaffyException.childIndexOutOfBounds(parent, childIndex, childCount);
        }
        
        parents.put(child.getId(), parent);
        parentChildren.add(childIndex, child);
        markDirty(parent);
    }

    /**
     * Sets the children of a node, replacing existing children.
     */
    public void setChildren(NodeId parent, NodeId... newChildren) {
        long parentKey = parent.getId();
        List<NodeId> parentChildList = children.get(parentKey);
        
        if (parentChildList == null) {
            throw TaffyException.invalidParentNode(parent);
        }
        
        // Remove parent reference from current children
        for (NodeId child : parentChildList) {
            parents.put(child.getId(), null);
        }
        
        // Set new children
        for (NodeId child : newChildren) {
            // Remove from previous parent if any
            NodeId previousParent = parents.get(child.getId());
            if (previousParent != null) {
                removeChild(previousParent, child);
            }
            parents.put(child.getId(), parent);
        }
        
        parentChildList.clear();
        parentChildList.addAll(Arrays.asList(newChildren));
        markDirty(parent);
    }

    /**
     * Removes a child from a parent.
     */
    public void removeChild(NodeId parent, NodeId child) {
        List<NodeId> parentChildren = children.get(parent.getId());
        if (parentChildren == null) {
            throw TaffyException.invalidParentNode(parent);
        }
        
        int index = -1;
        for (int i = 0; i < parentChildren.size(); i++) {
            if (parentChildren.get(i).equals(child)) {
                index = i;
                break;
            }
        }
        
        if (index >= 0) {
            removeChildAtIndex(parent, index);
        }
    }

    /**
     * Removes the child at the given index.
     */
    public NodeId removeChildAtIndex(NodeId parent, int childIndex) {
        long parentKey = parent.getId();
        List<NodeId> parentChildren = children.get(parentKey);
        
        if (parentChildren == null) {
            throw TaffyException.invalidParentNode(parent);
        }
        
        int childCount = parentChildren.size();
        if (childIndex >= childCount) {
            throw TaffyException.childIndexOutOfBounds(parent, childIndex, childCount);
        }
        
        NodeId child = parentChildren.remove(childIndex);
        parents.put(child.getId(), null);
        markDirty(parent);
        
        return child;
    }

    /**
     * Gets the child at the given index.
     */
    public NodeId getChildAtIndex(NodeId parent, int childIndex) {
        long parentKey = parent.getId();
        List<NodeId> parentChildren = children.get(parentKey);
        
        if (parentChildren == null) {
            throw TaffyException.invalidParentNode(parent);
        }
        
        int childCount = parentChildren.size();
        if (childIndex >= childCount) {
            throw TaffyException.childIndexOutOfBounds(parent, childIndex, childCount);
        }
        
        return parentChildren.get(childIndex);
    }

    /**
     * Replaces the child at the given index with a new child.
     */
    public NodeId replaceChildAtIndex(NodeId parent, int childIndex, NodeId newChild) {
        long parentKey = parent.getId();
        List<NodeId> parentChildren = children.get(parentKey);
        
        if (parentChildren == null) {
            throw TaffyException.invalidParentNode(parent);
        }
        
        int childCount = parentChildren.size();
        if (childIndex >= childCount) {
            throw TaffyException.childIndexOutOfBounds(parent, childIndex, childCount);
        }
        
        parents.put(newChild.getId(), parent);
        NodeId oldChild = parentChildren.set(childIndex, newChild);
        parents.put(oldChild.getId(), null);
        markDirty(parent);
        
        return oldChild;
    }

    // === Getters ===

    /**
     * Returns the number of children of a node.
     */
    public int childCount(NodeId parent) {
        List<NodeId> parentChildren = children.get(parent.getId());
        return parentChildren != null ? parentChildren.size() : 0;
    }

    /**
     * Returns an unmodifiable list of children.
     */
    public List<NodeId> getChildren(NodeId parent) {
        List<NodeId> parentChildren = children.get(parent.getId());
        return parentChildren != null ? parentChildren : Collections.emptyList();
    }

    /**
     * Returns the children list directly without creating a wrapper.
     * Only for internal use where the caller guarantees not to modify the list.
     */
    List<NodeId> getChildrenInternal(NodeId parent) {
        return children.get(parent.getId());
    }

    /**
     * Returns the total number of nodes in the tree.
     */
    public int totalNodeCount() {
        return nodes.size();
    }

    /**
     * Returns the parent of a node.
     */
    public NodeId getParent(NodeId child) {
        return parents.get(child.getId());
    }

    // === Style Management ===

    /**
     * Sets the style of a node.
     */
    public void setStyle(NodeId node, TaffyStyle style) {
        NodeData data = nodes.get(node.getId());
        if (data == null) {
            throw TaffyException.invalidInputNode(node);
        }
        data.setStyle(style);
        markDirty(node);
    }

    /**
     * Gets the style of a node.
     */
    public TaffyStyle getStyle(NodeId node) {
        NodeData data = nodes.get(node.getId());
        if (data == null) {
            throw TaffyException.invalidInputNode(node);
        }
        return data.getStyle();
    }

    // === Layout Access ===

    /**
     * Returns the layout of a node.
     */
    public Layout getLayout(NodeId node) {
        NodeData data = nodes.get(node.getId());
        if (data == null) {
            return null;
        }
        return useRounding ? data.getFinalLayout() : data.getUnroundedLayout();
    }

    /**
     * Returns the unrounded layout of a node.
     */
    public Layout getUnroundedLayout(NodeId node) {
        NodeData data = nodes.get(node.getId());
        return data != null ? data.getUnroundedLayout() : null;
    }

    // === Layout Change Tracking (Yoga-style dirty propagation) ===

    /**
     * Returns true if this node has a new layout that hasn't been acknowledged.
     * <p>
     * Similar to Yoga's hasNewLayout - set after layout computation, cleared by acknowledgeLayout().
     * Unlike the previous version-based approach, this is set regardless of whether the layout
     * actually changed, allowing users to walk the tree efficiently from root.
     * 
     * @deprecated Use {@link #hasNewLayout(NodeId)} instead for clearer naming.
     */
    @Deprecated
    public boolean hasUnconsumedLayout(NodeId node) {
        return hasNewLayout(node);
    }

    /**
     * Returns true if this node has a new layout that hasn't been acknowledged.
     * <p>
     * Similar to Yoga's hasNewLayout - set after layout computation, cleared by acknowledgeLayout().
     */
    public boolean hasNewLayout(NodeId node) {
        NodeData data = nodes.get(node.getId());
        if (data == null) {
            throw TaffyException.invalidInputNode(node);
        }
        return data.hasNewLayout();
    }

    /**
     * Returns true if any descendant of this node has a new layout.
     * <p>
     * This allows efficient tree walking from root - you can skip entire subtrees
     * where no layout changes occurred.
     */
    public boolean hasDirtyDescendant(NodeId node) {
        NodeData data = nodes.get(node.getId());
        if (data == null) {
            throw TaffyException.invalidInputNode(node);
        }
        return data.hasDirtyDescendant();
    }

    /**
     * Returns true if this node or any of its descendants has a new layout.
     * <p>
     * Convenience method for tree walking - returns true if you need to visit
     * this node or any of its children.
     */
    public boolean needsVisit(NodeId node) {
        NodeData data = nodes.get(node.getId());
        if (data == null) {
            throw TaffyException.invalidInputNode(node);
        }
        return data.needsVisit();
    }

    /**
     * Marks the current layout as consumed/acknowledged for this node.
     */
    public void acknowledgeLayout(NodeId node) {
        NodeData data = nodes.get(node.getId());
        if (data == null) {
            throw TaffyException.invalidInputNode(node);
        }
        data.acknowledgeLayout();
    }

    /**
     * Acknowledges layout for this node and clears dirty descendant flag.
     * <p>
     * Call this after you have processed this node AND all its descendants.
     * This is useful for bottom-up acknowledgement during tree traversal.
     */
    public void acknowledgeSubtree(NodeId node) {
        NodeData data = nodes.get(node.getId());
        if (data == null) {
            throw TaffyException.invalidInputNode(node);
        }
        data.acknowledgeLayout();
        data.clearDirtyDescendant();
    }

    /**
     * Marks a node as having a new layout and propagates dirty flag up to ancestors.
     * Also notifies the layout change listener if one is set.
     */
    private void markNodeLayoutUpdated(NodeId node, Layout oldLayout, Layout newLayout) {
        NodeData data = nodes.get(node.getId());
        if (data == null) return;
        
        data.markNewLayout();
        
        // Notify the layout change listener
        if (layoutChangeListener != null) {
            layoutChangeListener.onLayoutChanged(node, oldLayout, newLayout);
        }
        
        // Propagate dirty descendant flag up to ancestors
        NodeId parent = parents.get(node.getId());
        while (parent != null) {
            NodeData parentData = nodes.get(parent.getId());
            if (parentData == null) break;
            
            // If already marked, all ancestors are already marked too
            if (parentData.markDirtyDescendant()) {
                break;
            }
            parent = parents.get(parent.getId());
        }
    }

    /**
     * Sets the final (rounded) layout of a node.
     */
    public void setLayout(NodeId node, Layout layout) {
        NodeData data = nodes.get(node.getId());
        if (data != null) {
            Layout oldLayout = data.getFinalLayout();
            data.setFinalLayout(layout);
            // When rounding is enabled, mark after setting final layout
            if (useRounding) {
                markNodeLayoutUpdated(node, oldLayout, layout);
            }
        }
    }

    /**
     * Sets the unrounded layout of a node.
     */
    public void setUnroundedLayout(NodeId node, Layout layout) {
        NodeData data = nodes.get(node.getId());
        if (data != null) {
            Layout oldLayout = data.getUnroundedLayout();
            data.setUnroundedLayout(layout);
            // When rounding is disabled, mark after setting unrounded layout
            if (!useRounding) {
                markNodeLayoutUpdated(node, oldLayout, layout);
            }
        }
    }

    // CrystalGUI: what a subgrid takes from its parent grid

    /** Hands {@code node} the tracks it shares with its parent grid, or null for a node that shares none. */
    public void setSubgridTracks(NodeId node, SubgridTracks tracks) {
        NodeData data = nodes.get(node.getId());
        if (data != null) data.setSubgridTracks(tracks);
    }

    /** What the parent grid handed {@code node}, or null where it isn't an item of a grid any more. */
    public SubgridTracks subgridTracks(NodeId node) {
        NodeData data = nodes.get(node.getId());
        return data == null ? null : data.getSubgridTracks();
    }

    // === Cache Management ===

    /**
     * Gets the cache entry for a node.
     */
    public LayoutOutput getCacheEntry(NodeId node, FloatSize knownDimensions,
                                      TaffySize<AvailableSpace> availableSpace, RunMode runMode,
                                      boolean indefiniteHeight) {
        NodeData data = nodes.get(node.getId());
        if (data == null || data.cachedForOtherTracks()) return null;
        return data.getCache().get(knownDimensions, availableSpace, runMode, indefiniteHeight);
    }

    /**
     * Stores a cache entry for a node.
     */
    public void storeCacheEntry(NodeId node, FloatSize knownDimensions,
                                TaffySize<AvailableSpace> availableSpace, RunMode runMode,
                                LayoutOutput output, boolean indefiniteHeight) {
        NodeData data = nodes.get(node.getId());
        if (data != null) {
            data.cacheForTracks();
            data.getCache().store(knownDimensions, availableSpace, runMode, output, indefiniteHeight);
        }
    }

    /**
     * CrystalGUI: {@code node} was laid out for this place alone, among floats: nothing cached answers for it again, but it
     * is clean, so that a change in it reaches its ancestors.
     */
    void laidOutUncached(NodeId node) {
        nodes.get(node.getId()).getCache().passOver();
    }

    /**
     * Clears the cache for a node.
     */
    public void clearCache(NodeId node) {
        NodeData data = nodes.get(node.getId());
        if (data != null) {
            data.getCache().clear();
        }
    }

    // === Dirty State ===

    /**
     * Marks the node and its ancestors as needing layout recalculation.
     */
    public void markDirty(NodeId node) {
        markDirtyRecursive(node);
    }

    private void markDirtyRecursive(NodeId node) {
        NodeData data = nodes.get(node.getId());
        if (data == null) return;
        
        boolean wasAlreadyDirty = data.markDirty();
        if (!wasAlreadyDirty) {
            NodeId parent = parents.get(node.getId());
            if (parent != null) {
                markDirtyRecursive(parent);
            }
        }
    }

    /**
     * Returns whether a node needs layout recalculation.
     */
    public boolean isDirty(NodeId node) {
        NodeData data = nodes.get(node.getId());
        return data == null || data.getCache().isEmpty();
    }

    // === Layout Computation ===

    /**
     * Computes the layout for the tree starting from the given root node.
     */
    public void computeLayout(NodeId rootNode, TaffySize<AvailableSpace> availableSpace) {
        computeLayoutWithMeasure(rootNode, availableSpace, null);
    }

    /**
     * Computes the layout with a custom measure function for all nodes.
     */
    public void computeLayoutWithMeasure(NodeId rootNode, TaffySize<AvailableSpace> availableSpace,
                                          MeasureFunc defaultMeasureFunc) {
        // This will be implemented by the compute module
        // For now, delegate to the LayoutComputer
        markFloats(rootNode);
        LayoutComputer computer = new LayoutComputer(this, defaultMeasureFunc);
        computer.computeLayout(rootNode, availableSpace);
        
        // Round layouts if enabled
        if (useRounding) {
            RoundLayout.roundLayout(this, rootNode);
        }
    }

    // === Utility Methods ===

    /**
     * Returns the node data for internal use.
     */
    NodeData getNodeData(NodeId node) {
        return nodes.get(node.getId());
    }

    /**
     * Checks if a node exists in the tree.
     */
    public boolean containsNode(NodeId node) {
        return nodes.containsKey(node.getId());
    }

    /**
     * Returns all node IDs in the tree.
     */
    public Set<NodeId> getAllNodes() {
        Set<NodeId> result = new HashSet<>();
        for (Long id : nodes.keySet()) {
            result.add(new NodeId(id));
        }
        return result;
    }

    /**
     * Prints a debug representation of the tree.
     */
    public void printTree(NodeId root) {
        printTreeRecursive(root, 0);
    }

    private void printTreeRecursive(NodeId node, int depth) {
        NodeData data = nodes.get(node.getId());
        if (data == null) return;
        
        String indent = "  ".repeat(depth);
        Layout layout = getLayout(node);
        
        System.out.printf("%s[%s] %s%n", indent, getDebugLabel(node), 
            layout != null ? layout.toString() : "no layout");
        
        for (NodeId child : getChildren(node)) {
            printTreeRecursive(child, depth + 1);
        }
    }

    private String getDebugLabel(NodeId node) {
        NodeData data = nodes.get(node.getId());
        if (data == null) return "UNKNOWN";
        
        int numChildren = childCount(node);
        TaffyDisplay display = data.getStyle().getDisplay();
        
        if (display == TaffyDisplay.NONE) return "NONE";
        if (numChildren == 0) return "LEAF";
        
        switch (display) {
            case BLOCK: return "BLOCK";
            case FLEX:
                FlexDirection dir = data.getStyle().getFlexDirection();
                if (dir == FlexDirection.ROW ||
                    dir == FlexDirection.ROW_REVERSE) {
                    return "FLEX ROW";
                }
                return "FLEX COL";
            case GRID: return "GRID";
            default: return display.toString();
        }
    }
}
