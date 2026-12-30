# Modifications to `dev.vfyjxf:taffy`

MIT requires a statement of what was changed when a modified copy is distributed. This is that
statement. Upstream is <https://github.com/vfyjxf/taffy-java> (a pure-Java port of Rust
[Taffy](https://github.com/DioxusLabs/taffy)); the vendored baseline is the published sources of
**1.1.4**, unmodified except where listed below.

Every change is a diff against that baseline, kept small and annotated in place with a
`// CrystalGUI:` comment so it survives a future re-vendor. **Do not reformat these files** — a
whitespace pass would make the next upstream diff unreadable, which is the whole reason a vendored
dependency is worth less than a pinned one.

## Why vendored at all

The engine's leaf-measurement path (`MeasureFunc`) is unusable under `flex-wrap: wrap`, and that is
not a configuration we can avoid: it is the only way a row of widgets reflows. The defect is one line
inside the flexbox algorithm, so it can only be fixed here. `plan/engine-rewrite.md` D3 records the
decision; spike S1 is the measurement that justified it.

The package name is deliberately **left as `dev.vfyjxf.taffy`**. `mc1710` already declares Taffy as
`shadowImplementation`, which relocates it under `com.crystalgui.shadow.` in the shipped jar, so
another mod shipping stock 1.1.4 cannot win a classloader race against this fork — the hazard that
would otherwise make renaming compulsory. Keeping the name leaves 165 call sites across `core/` and
the harness untouched.

---

## 1. `tree/FlexboxComputer.determineHypotheticalCrossSize` — the `isWrap ? NaN` branch, deleted

Upstream line ~1469 read:

```java
float knownMain = isWrap ? NaN : (isRow ? item.targetSize.width : item.targetSize.height);
```

so an item's hypothetical **cross** size was measured against the *container's* inner main size
rather than its own flex-resolved main size, whenever the container had `flex-wrap: wrap`. The
`nowrap` path was correct. It is now unconditional, which is what upstream Rust Taffy does.

### The governing invariant

**A row whose items all fit on one line must lay out identically whether or not it is allowed to
wrap.** Upstream failed that for every shape whose cross size had to be *measured*, and only for
those — an item with a definite cross size never takes this path at all, which is why the defect
survived: it is invisible for every fixed-size widget in a layout.

### Two separate things broke, and neither announces itself

**A measured leaf reported a height for a width it was never given.** Measured on a 200px row holding
two `flex-grow: 1` leaves, each wrapping 300px of text:

| container | measure func told | leaf box | text needs |
|---|---|---|---|
| `nowrap` | `known.width = 100` → 3 lines | 100 × **30** | 30 ✓ |
| `wrap` (before) | `known.width = NaN`, falls back to available **200** → 2 lines | 100 × **20** | 30 ✗ |
| `wrap` (after) | `known.width = 100` → 3 lines | 100 × **30** | 30 ✓ |

The leaf's **width is correct either way** and only its height is short, so nothing about the box
looks wrong — the last line is simply clipped. That is what makes it expensive to find from a
screenshot.

**And aspect-ratio items — the case the branch was written for — collapsed.** Its comment claimed it
"prevents AR from inflating the hypothetical cross based on flex growth, keeping the container cross
based on pre-flex-growth AR values (matching browser behavior)". It does neither. Row heights for a
200px wrapping row, measured:

| shape (`aspect-ratio: 1`) | `nowrap` | `wrap` before | `wrap` after |
|---|---|---|---|
| one square, `flex-basis: 20` | 20 | **0** | 20 |
| one square, `flex-grow: 1` | 200 | **0** | 200 |
| two squares, `flex-grow: 1` | 100 | **0** | 100 |
| three fixed 80px squares (genuinely two lines) | 67 | 160 | 160 |
| a fixed-width square beside a plain item | 40 | 40 | 40 |

Four of five wrap shapes came out **zero-high**. The last row is the one that was never affected: a
definite `width` makes the cross definite through `maybeApplyAspectRatio`, so the measure path is
skipped. The two-line case is **unchanged** by the deletion — the fix does not stop wrapping working.

### Why deleting is right, rather than narrowing to aspect-ratio items

That narrowing was written first and rejected on the measurements above: it fixes the measured leaf
and leaves every aspect-ratio row zero-high, because those items *do* have aspect ratios and so keep
the branch. Three independent reasons agree on deletion:

1. **CSS Flexbox §9.4 step 7** determines the hypothetical cross size "by performing layout with the
   **used main size**" — the flex-resolved one. `resolveFlexibleLengths` runs immediately before this
   call (`FlexboxComputer` lines 281 and 287), so `targetSize` *is* the used main size.
2. **Upstream Rust Taffy** passes `child.target_size` unconditionally; there is no branch there.
3. **Measured**, per the tables above: after deletion every single-line shape agrees with `nowrap`,
   and the genuinely-wrapping shape is untouched.

### Covered by

`TaffyWrapMeasureTest` in this module — the measured-leaf case (asserting the *width handed to the
measure function*, not only the height that came out), the aspect-ratio case, and
`wrappingStillWraps()` as the counter-assertion, because every other assertion is of the form "wrap
must equal nowrap" and a fix that simply stopped wrapping would satisfy all of them. Mutation-checked:
restoring the `isWrap ? NaN` fails the first two and passes the third.

---

## 2. fastutil, replaced — `dev.vfyjxf.taffy.collection` (2026-09-10)

Upstream pulls **fastutil 8.5.12** for seven imports across two files, `tree/GridComputer` and
`tree/TaffyTree`: `IntList`/`IntArrayList`, `FloatList`/`FloatArrayList`,
`Int2FloatMap`/`Int2FloatOpenHashMap`, `Long2ObjectOpenHashMap`. fastutil is one artifact of 12,795
classes, and a jar that shades it pays all of it — measured in CrystalGUI's merged jar, **19.65 MB of
31.20, and 12,808 of 15,892 entries**. 63% of a mod, for seven collections.

**This fork no longer depends on fastutil at all.** The seven types are reimplemented in
`dev.vfyjxf.taffy.collection` under the same names and signatures, so the two files above changed
**only their import lines** and all ~80 call sites are untouched — which is what keeps the next
upstream diff readable. `build.gradle.kts` now declares no compile dependency whatsoever. The merged
jar went to **8.44 MB**.

### What it costs a reader of this fork

The replacements carry exactly the methods Taffy calls and no more — no `java.util.List` or `Map`
implementation, and no `remove` on `Int2FloatOpenHashMap`, because Taffy never removes from one. That
is deliberate: an unimplemented method is a compile error at the call site that wants it, which is the
right moment to decide whether the assumed semantics are the ones written here.
## 2. `tree/FlexboxComputer.layoutAbsoluteChildren` — an unsized abspos child is measured intrinsically

Upstream measured every absolutely positioned child against a **definite** available space:

```java
LayoutOutput output = layoutComputer.performChildLayout(
    childId, knownDimensions, new FloatSize(insetRelativeWidth, insetRelativeHeight),
    new TaffySize<>(AvailableSpace.definite(containerSize.width),
                    AvailableSpace.definite(containerSize.height)),
    SizingMode.INHERENT_SIZE, new TaffyLine<>(false, false));
```

even on an axis where `knownDimensions` is NaN — i.e. exactly where the box is *shrink-to-fit* and the
measurement is supposed to be answering what its content wants. Such an axis is now measured at
`AvailableSpace.maxContent()`, and **only if that overruns** what the containing block leaves
(`shrinkToFitBound`) is it measured a second time against that bound — which is the call above,
unmodified.

### The governing invariant

**A shrink-to-fit box takes `min(max-content, available)`, and its subtree must know it is being
measured.** A definite available space says the opposite: the size is already decided. Nothing below
is ever in an intrinsic pass, so a descendant percentage resolves against the containing block — and
CSS Sizing §5 says a percentage against an indefinite containing block behaves as `auto` during
intrinsic sizing precisely to stop what happens next.

### The failure it causes

A `min-width: 100%` on any descendant becomes **self-fulfilling**: the child claims the whole of the
outer width, the shrink-to-fit ancestor takes that as its content width, and the percentage is then
satisfied by the size it caused. The declaration decides the ancestor rather than following it.

It needs **three** things at once and is invisible with any two — an out-of-flow ancestor with no
width, a scroll container under it, and a percentage minimum under that. Measured on the real tree,
with 300px of content in an 800px work area:

| shape | width |
|---|---|
| the percentage minimum on an ordinary child | 300 ✓ |
| a scroll container with no percentage minimum under it | 300 ✓ |
| both, in flow | 300 ✓ |
| both, under an out-of-flow ancestor | **800** ✗ |

Found as every window on CrystalGUI's desktop coming out exactly as wide as the work area whatever it
contained — a window's content slot is a scroll container whose viewport carries `min-width: 100%`, so
a caller's own `width: 100%` row cannot collapse. A window that spans the area still *looks* like a
window, and a full-width one centres at x=0, which is where an unplaced one sits anyway; it surfaced
only in the cascade, which cannot step a window that already fills the area.

### Why a second pass, rather than clamping the first

Shrink-to-fit is `min(max(min-content, available), max-content)`, and **all three terms are
load-bearing**. `AvailableSpace.definite(...)` used to supply the bound as a side effect of being
wrong, so removing it is what makes the bound explicit; but clamping the max-content answer to
`available` and stopping there implements `min(max-content, available)` and drops the `max(min-content,
…)`, which squeezes anything that cannot shrink. That is not hypothetical — it took the editor's fold
chip, whose own inset leaves it almost no room, to a third of its width at high zoom.

Re-measuring against the bound gets the missing term for free, because a definite available space is
the *right* answer once the box genuinely is being sized to it: what made it wrong in the first place
was being told the size was decided while it was still being computed. `shrinkToFitBound` is the
containing block less the insets and margins that are stated, and the result is taken **before** the
style's own min/max clamp so a declared `min-width` still wins — which is CSS's order.

The second pass runs only when the first overruns, so nothing that fits pays for it.

### Covered by

`TaffyPercentMinIntrinsicTest` in this module — the reported shape, the same through a scroll
container, and the three-part repro. Then three counter-assertions, because the others are all of the
form "must not be widened" and a fix that ignored percentage minima, one that measured unboundedly,
and one that clamped flat to `available` would each satisfy every one of them:

| test | what it forbids |
|---|---|
| `andStillFillsAParentWhoseWidthIsKnown` | ignoring percentage minima — one against a *known* width must still bind |
| `shrinkToFitStillDoesNotExceedTheContainingBlock` | measuring unboundedly — content that *can* shrink (a wrapping row: max-content 1600, min-content 400, available 800) must come down to the block |
| `andContentThatCannotShrinkIsNotSqueezedBelowIt` | clamping flat to `available` — the fold-chip case |

The middle one deliberately uses a wrapping row rather than a rigid box: CSS lets rigid content
overflow, so asserting on it would pin a clamp CSS does not have.

---

## 3. `tree/FlexboxComputer.determineFlexBaseSize` — `max-size: max-content` on a flex item

Upstream resolved an intrinsic keyword in `maxSize` to no maximum: there is no length to resolve it against, so
`maybeResolveSize` answers NaN and the item is uncapped. The main-axis `max-content` case now measures the item at
max-content, as the flex-basis path already does, and uses that as its maximum.

It is what `flex: 1 1 0; max-width: max-content` needs to mean: an equal share of the row that stops at each item's
natural width — a squeezed tab strip, where a tab's width must not follow its content or a tab that grew its close
button on hover took width from every other.

Min-content, fit-content and the cross axis are unchanged.

### Covered by

`TaffyMaxContentMaxSizeTest` — items with room stop at their content; without it they share the row equally.

## 4. Grid placement and track order, width keywords, clamped cross sizes, negative margins (2026-12-10)

- The grid changes went with `GridComputer`, which section 5 replaces.
- **`LayoutComputer.contentWidth`** measures a box with the definite height its own style gives it (`definiteHeight`),
  so an `aspect-ratio` or percentage child of a `min-content` box can size from it.
- **`LayoutComputer.resolveContentWidth`**, used by flex and block items: `min-content`, `max-content` and
  `fit-content` widths are measured. Upstream resolves them to nothing, so they read as `auto`.
- **`FlexboxComputer.generateFlexItems`** clamps a set cross size by its bounds before laying out from it, so an
  overriding `min-width` or `max-width` decides the height.
- **A row item with percentage padding or margins** is measured for its base against the container's width, on the web's
  values, so they count in it.
- **`TableComputer`**, sizing intrinsically a table that an auto-width cell sizes, ignores its percentage columns' pull
  on the max-content width, as Chrome does.
- **`TableComputer`** gives an empty row group with no height no border spacing, as Chrome does, and places it before the
  spacing the next group takes.
- **A table as a flex item** with a stated width, height or `max-width`, on the web's values, is measured: never smaller
  than what is in it, and its captions add to its `height`, which is its grid's alone. A block's intrinsic width asks a
  table for its own too, unclamped.
- **A table cell's percentage padding** reads as 0 while columns are sized (a `calc()`'s length still counts), then is of
  the table's width inside its outer spacing. The cell stays as wide as its columns, and rows are measured with the
  padding of the whole table's width.
- **A table's columns, as Chrome sizes them**: a percentage column doesn't widen the max-content a flex or grid item is
  asked for, a fixed table of a percentage width has an unbounded max-content, `col` elements count in a collapsed
  table's grid, and a spanning cell's minimum grows fixed columns.
- **Rows with no cells, and hidden columns**: an empty grid's sections share the height less the spacing, and a column
  that shows nothing stands at the table's top.
- **Percentage heights in a cell**: in a table of a stated height, a scrolling box of one is measured as its minimum and
  then takes its share of the row. A replaced element gives a cell no baseline.
- **Two of flexbox's sizes**: a column item with a ratio takes no width from a stretch that isn't definite, and a column
  item's `min-height: fit-content` is its content's.
- **A row item with percentage padding or margins** is measured for its base against the container's width, on the web's
  values, so they count in it.
- **A captioned table as a flex item**, on the web's values, counts its captions on top of a stated `height`, which is its
  grid's alone.
- **`FlexboxComputer.determineContainerMainSize`**, on the web's values, sizes an auto-height column from its items'
  clamped flex bases, automatic minimum included, where the room is definite. Its min-content and max-content sizes
  still come from what its items hold, so that a window sized by its content doesn't collapse around a filling item.
- **`FlexboxComputer.determineContainerMainSize`** multiplies by the shrink factor it divided by. With `flex-shrink: 0`
  a negative margin was multiplied by the item's own size, collapsing the container.

- **`LayoutComputer.contentWidth`** measures with the cache off: the cache doesn't key on the sizing mode, and an
  entry from the measuring pass answered a later layout.
- **`MeasureFunc.firstBaseline`**, a default method, and leaf outputs carry it, so `align-items: baseline` lines up
  text.

### Covered by

`com.crystalgui.ui.box.GridPlacementTest` and `ContentSizingTest` (`:core:headlessTest`), `TextMinContentTest` and `TextBaselineTest` (`:core:test`).

## 5. Grid layout, replaced, with subgrid (2026-12-22)

`tree/GridComputer`, `tree/TrackCounts`, `tree/grid/NamedLineResolver` and `style/NamedGridLine` are gone. `tree/grid`
is a port of Rust Taffy's own grid module (`src/compute/grid`, commit `6552ae5054ca75803adb724dccb2df611c01de94`, MIT, Copyright (c) 2018 Visly Inc.,
Copyright (c) 2026 Taffy Authors), whose tests it's checked by. The Java port of 1.1.4 matched Chrome on 333 of those 588
layouts; this one matches 570, and `BrowserLayoutTest` gives the reason for each of the rest.

Added to it, from CSS Grid 2, with Chromium's behaviour where the spec leaves room:

- **Subgrids.** `TaffyStyle.gridTemplateRowsSubgrid` and `gridTemplateColumnsSubgrid` hold a `SubgridLineNames`, null for a
  grid with tracks of its own. A subgrid's items join the sizing of the grid that owns the tracks (`Grid.collect`), and
  the sized tracks are handed down in a `SubgridTracks` that `NodeData` keeps. A cached layout is dropped when they change.
- **Track sizing by the spec, where upstream differs**: a track whose items ask for nothing has a growth limit of 0,
  not an infinite one; `auto` counts as `max-content` when space goes past the limits; `fit-content()`'s argument does
  not hold back what a minimum asks for.
- **A rows-only subgrid with a keyword width and percentage columns** is as wide as its tracks came out, as in Chrome.
- **`sizeContained`**: `contain: size` leaves a subgrid along rows no height, as Chrome does.
- **`centralBaseline`**: a box with no baseline of its own has one through its middle, as in vertical text.
- **`blockStartsRight`, `blockBaseline`, `lastBlockBaseline`**: a grid lines vertical boxes up on their baselines
  along its columns, as it does everything along its rows, shimming them before the columns are sized. A vertical box
  with no line of its own has its baseline at its line-under edge, the left: a horizontal grid's is alphabetic.
- **A scroll container's baseline** is held within its border box, as in flex.
- **`scrollbarAtTop`** (grid, flex and block): the horizontal gutter is taken at the top, as a turned `vertical-rl` box
  needs for the bar Chrome draws on its right.
- **`gridRowsReversed`**: rows run from the bottom up, as a vertical subgrid's do where its lines run that way.
- **`rowGapNormal`, `columnGapNormal`**: a subgrid with a `normal` gap takes its parent's.
- **`minWidthUnset`, `minHeightUnset`**: a minimum nobody wrote is `auto` in a grid, though CrystalGUI's default is 0.
- **Line names per line**: a template's names are lists, `repeat()` has its own, and `GridPlacement.namedLine(name)` with no
  number looks for an area before a line.

Where it differs from Rust Taffy on purpose:

- A track's percentage is of the container's size only, never of its minimum, as in Chrome.
- An item is asked again after the other axis is sized only for a size that was used, and only one of them.
- An item's area is added up from its tracks, not taken from two positions, so a row that only moved keeps its cache.
- An auto-placed subgrid spans one track, as in Chrome, not as many as its list of line names asks for.

Outside the grid:

- **`LayoutCache`** doesn't let a size measured at min-content answer for the same size given as known. Rust Taffy has
  dropped that shortcut altogether.
- **`LayoutComputer.computeChildLayout`** forgets the tracks of a node that isn't a subgrid any more.

### Covered by

`com.crystalgui.ui.box.BrowserLayoutTest` (Taffy's grid tests and the Web Platform Tests for subgrid, against Chrome's
own boxes), `SubgridTest` and `GridPlacementTest` (`:core:headlessTest`).

## 6. Flexbox layout, replaced (2026-12-26)

`tree/FlexboxComputer` is a port of Rust Taffy's `src/compute/flexbox.rs` and, for absolutely positioned children,
`src/compute/oof.rs`, at the grid's commit (section 5). Sections 1, 2, 3, the flexbox bullets of 4 and the reversed
lines below describe what it has to keep doing; the upstream methods they name are gone.

`LayoutInput.heightIsDefinite`, with `LayoutCache` keying on it: a height that comes from a parent's content resolves
no percentages inside.

Where it differs from Rust Taffy, to match Chrome:

- A column whose height is indefinite still wraps against its `max-height`.
- A column item's width keyword is its width before its height is measured.
- A container's content size is not the sum of its flex bases, which read a basis of 0 as no width.
- A size a parent has decided is not clamped again, so a `max-width` carried over by `aspect-ratio` doesn't cut down a
  stretched item.
- A column's min-content height is its max-content height: its items are not put one to a line.
- A negative margin counts in a column's content height.
- A percentage gap against a height that isn't definite is 0.

`BrowserLayoutTest` lists the flexbox pages that still differ.

### `safe` and `self` alignment

`AlignItems` has `SELF_START`, `SELF_END` and a `SAFE_` form of each position, and `AlignContent` a `SAFE_` form of its own:
`keyword()` is the value without `safe`, `isSafe()` says whether it had it, and `AlignItems.resolved(opposite)` also turns
the `self` pair into `start` or `end`. Flex and grid act on both. A `switch` over either enum needs `keyword()` or a
`default`.

### Last baselines

`AlignItems.LAST_BASELINE`, `LayoutOutput.lastBaselines` and `MeasureFunc.lastBaseline`. Flex and grid line items up on
their last baselines and report their own; block containers report neither baseline. Along the inline axis, and for an
absolutely positioned box, `LAST_BASELINE` is `END`.

A column flex box lines vertical items up on their baselines too, by `blockStartsRight` and `blockBaseline` as a grid
does: each side they start from is its own group.

At min-content, a flex item that doesn't shrink is held at its basis only where the basis is definite, as in Chrome:
upstream holds it at a measured one too, which made a grid item as wide as its content's max-content.

### `flex-wrap: balance`

`FlexWrap.BALANCE` and `WRAP_REVERSE_BALANCE`, `TaffyStyle.flexLineCount`, and `tree/FlexBalancer`, ported from upstream's
`flexbox_balance` feature. Unlike upstream, the line count divides the cross space only in a balanced container, as the
property applies to no other.

### A written `min-width: auto` with an aspect ratio, in a grid

`GridItem.minimumSize` no longer takes the other axis's minimum through the ratio when its own is `auto`: the content's
minimum applies, as Chrome does (`xgrid_aspect_ratio_fill_child_min_width`, which upstream leaves disabled).

### Flexbox cases Chrome lays out differently from upstream

Found with upstream's `block` pages read as flex columns:

- an absolute child of a column took its `aspect-ratio` upside down, and with neither side given took its height from its
  content where the ratio gives it
- an `auto` cross margin on an item too big for its line went negative; the item now starts at the line's start
- a relative inset took a percentage of a height that only the content had decided
- `space-between` with no room falls back to plain `flex-start`, not a safe one
- a column item's `max-height: min-content` is measured, as its `max-content` is
- a min size written as `min-content` or `max-content` is that content, past the size and the max
- a box that doesn't wrap, measured for its content, isn't held to its own `min` and `max`; its parent applies them

## Known, not done: fastutil

Two behaviours are silent when wrong, and both are pinned by `CollectionsTest`:

- **`Int2FloatMap.defaultReturnValue`** is what `get` answers for an absent key, and it defaults to
  `0f`, not `NaN`.
- **`Long2ObjectOpenHashMap.remove` shifts, it does not tombstone.** Linear probing ends a chain at
  the first free slot, so blanking a slot mid-chain strands every entry behind it: they are still in
  the table, `get` returns null, `size` is right, and nothing throws. The removal is Knuth 6.4
  algorithm R in fastutil's own formulation, and the test drives it against a `java.util.HashMap` over
  200,000 random operations followed by a sweep of the whole key space — because no hand-written case
  finds a stranded entry, and a random one finds it on the first bad shift.

### Covered by

`dev.vfyjxf.taffy.collection.CollectionsTest` (12 assertions' worth, differential against the JDK),
`:core:test --tests "com.crystalgui.ui.box.*"`, and `prodSmoke` — the four installed Minecraft clients,
which lay out a full workbench and photograph it.

## Reversed flex lines share their free space from the right end

`FlexboxComputer.distributeRemainingMainSpace` gave each item of a `row-reverse` or `column-reverse` line the offset meant for the
item at the other end, so `space-between`, `space-around` and `space-evenly` put items of different sizes in the wrong
place. Upstream (`distribute_remaining_free_space`) walks a reversed line from its last item, and so does this now.

## A measured node may keep its size with children

`MeasureFunc.replaced()`, false by default: `LayoutComputer.computeLayoutUncached` then sizes the node by its measure function,
as if it were a leaf, and lays its children out in that size. It's CSS's replaced element, for an `svg` that holds a
`foreignObject`. Upstream measures leaves only.

## Grid track lines, for gap decorations

`TaffyTree.watchTracks(node, on)` asks for a grid's track starts and sizes at each layout, and
`TaffyTree.gridTracks(node)` answers them (`Grid.compute`). CrystalGUI draws
`column-rule` and `row-rule` between them; a grid nobody watches costs one empty-set check.

## Block layout and floats

`tree/BlockComputer` is ported again from Rust Taffy `src/compute/block.rs` at `6552ae5054ca75803adb724dccb2df611c01de94`,
with `FloatContext` (`src/compute/float.rs`) and `BlockContext`. New style fields: `floating`, `clear`, `flowRoot`.

Not ported: `justify-self` on a block's children, block baselines, hoisting of out-of-flow boxes, and `find_content_slot`
(line boxes beside floats).

Where a block has floats beside it or in it, it is laid out uncached, since a cached answer places none; every other
block is cached as usual (`TaffyTree.holdsFloats`, `BlockContext.hasFloats`). An uncached one drops its entries and is
marked clean, so that a change in it still reaches its ancestors.

## Size containment

`TaffyStyle.containedWidth` and `containedHeight` give a box that content size on its axis when nothing else sizes it, as
CSS's `contain: size` does. Asked for its width alone, it answers without its children.

## A wrapping column's intrinsic width

A wrapping column asked for its min-content or max-content width wraps at its own definite height, as Chrome does, so
it is as wide as its lines. Rust Taffy measures it as one line.

A column item with an `aspect-ratio`, no basis and no width yet takes its base height from its content's width through
the ratio.

In a right-to-left column, `align-self: baseline` items line up on their left edges and the group sits at the start,
as in Chrome.

A flex item that can't shrink or grow counts for no less, or no more, than its basis in its container's intrinsic size.

`height: stretch` in a block takes no margin that can collapse through the parent's edge, as upstream's
`resolve_stretch_height` does.

## `webLayout`: two layouts until the old defaults go

`TaffyStyle.webLayout` picks between CSS's layout and the one CrystalGUI's existing apps were written against. Off, the
default:

- a `display: block` node goes to `tree/TodayBlockComputer`, `BlockComputer` as it was before floats and margin
  collapsing;
- in `FlexboxComputer`, a container whose children are all out of flow is only its padding and border unless both its
  sizes are known; a percentage resolves against any height the parent hands down; and a min-content main size adds up
  the flex bases.

Where to look if an app on today's set lays a flexbox out differently: `computeFlex`, `compute` (its
`heightIsDefinite`) and `determineContainerMainSize`.

`TodayBlockComputer`, the branches and the flag go together.

In both, a flex container's padding and border are a floor for a size its parent hands down, and a percentage width in a
single-line column of unknown width resolves against the width the content and `min-width` give it.

In the web layout, a row item that measures itself takes its base size without a stretch that is not definite, so a
picture's base is its natural width. Its automatic minimum still sees the stretched height.

There too, a cross min or max that changes a measured item's natural size carries through its ratio into its flex base.

## `justify-content: left` and `right`

`AlignContent` has `LEFT`, `RIGHT` and their `SAFE_` forms. Flexbox and grid turn them into start or end by their axis
and direction (`AlignContent.physical`), and into start on an axis that doesn't run across.

## Tables

CSS table layout, which upstream Taffy has none of, in the web layout only: `TaffyStyle.table` (a `TableStyle`) says a
node's part, `tree/TableComputer` lays out a table and everything in it, and `LayoutComputer` sends a table there.
`BlockComputer` shrinks a table part that no table computes, and does not stretch a replaced item. The computer is ported
from Chromium's `layout/table/` (BSD-3-Clause). `TaffyStyle.columnSpan` and `rowSpan` say what a cell covers. Under
`border-collapse: collapse` each grid line takes the widest border on it and a cell is laid out with half of each
(`TaffyStyle.collapsedBorder`); only widths are resolved, not which style wins, so painting still draws each box's own.

- An absolute box in a table, a row group or a row (a positioned one holds it) is laid out against that box, by
  `BlockComputer.placeAbsolute`.
- `TableStyle.collapsed` (`visibility: collapse`) on a row, a column or a group of either: the table is sized with it,
  then it takes no room and no spacing. `TaffyTree.cutByCollapse` names the cells that lost part of themselves, which
  the engine clips. As Chrome does: a collapsed row stands where the row before it ends; a cell that starts in one has
  no height, and one with no width left ends the column before; a stated table height stays the table's; and
  `BlockComputer` never aligns a cut cell's content above the cell's top.
- `MeasureFunc.compressible` (a picture): with web layout, its min-content contribution is its edges where its width
  or max-width is a percentage (`LayoutComputer.compressed`), while its own automatic minimum as a flex item stays its
  size (`FlexboxComputer`).
- **`TableComputer`**: with web layout, a percentage column doesn't widen the max-content a flex or grid container asks
  of a table that is its item.
- **`FlexboxComputer`**: with web layout, a flex item's percentage minimum that can't resolve is 0, not the automatic
  minimum.
- **`TableComputer`** puts what is neither a row nor a cell, directly in a row group, in an anonymous cell.
- **`TableComputer`** takes a linear `calc()` with no length on a column or cell as a percentage.
- **`TableComputer`**: with web layout, `table-layout: fixed` on a table with no width lays out as auto, as in Chrome.
- `TableStyle.baseline`: the baseline cells of a row share the lowest of their first baselines, which can make the row
  taller; `TaffyTree.cellShift` is what the engine adds to everything in a cell. A block container passes its first
  line's up and a flex or grid one synthesizes it; a cell with text in it takes no part, as no text baseline gets here.

## Fieldsets

`TaffyStyle.holdsLegend` makes a web block a fieldset, laid out by `tree/FieldsetComputer`: its first child with a
`TaffyStyle.legend` is as wide as its words, centred on the top border, and the rest starts under it.

## Lines round floats

In the web layout, a leaf whose `MeasureFunc.flowsRoundFloats` is in its block's formatting context, as CSS line
boxes are, rather than beside its floats as a box. `BlockComputer` hands it the floats before measuring it
(`MeasureFunc.floats`, from `FloatContext.bands`). The floats in its own lines are the formatting context's too:
`MeasureFunc.holdsFloats` says there are some, and `placedFloats` where they went, so the node ends at its last line and what
follows it is beside them.

## Percentage padding in a content-sized row

In the web layout, `FlexboxComputer` builds a row's items again once its width has come from their content, where
one has a percentage padding or margin: the percentage read as 0 while sizing, and resolves against that width.

## `grid-template-areas`' empty cells

The explicit grid is as large as the area template draws it (`TaffyStyle.gridTemplateAreaRows`/`Columns`), named
cells or not, as CSS has it.

## A capped item in an auto-sized column

`FlexboxComputer.determineContainerMainSize` holds each item to its maximum as well as its minimum when it adds the bases
up in a definite space. Upstream ignores `max-height` there, so a column round a capped scroller came out as tall as
everything in the scroller.

## A ratio's height is definite

In the web layout, a block, flex or grid container with `aspect-ratio` and no height takes the ratio's height before its
children are laid out, so their percentages resolve against it. Content makes it taller only by the automatic minimum:
not where it scrolls or is hidden, nor where `min-height` is given. Upstream adds a block's ratio after its children, and
gives a flex or grid container one only with a width of its own.

## Floats are looked for under what is laid out

`TaffyTree.markFloats` walks the tree being laid out alone. It went through every node, for each inline block laid out on
its own, so a page of thousands of them took time with the square of its size.

## What a percentage inset is of

`TaffyTree.insetBasis` keeps, for each node, the size its percentage insets were of at its last layout, NaN where they
were of nothing. CrystalGUI moves a box whose insets alone changed by it, with no layout.

- **Grid lanes** (`LanesStyle`, `tree/grid/RunningPositions`, `Grid.stack`): a grid-lanes container sizes its tracks with a copy of each unpinned item in every lane it could start in, then stacks the items, as Chromium's `GridLanesLayoutAlgorithm` does (BSD-3-Clause).
