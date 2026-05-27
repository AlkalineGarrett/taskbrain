# Recycle: per-line primitive

Plan for adding a `recycle` action that moves a line and its subtree to the bottom of its same-state sibling group. Useful as a "defer this for later" gesture; available in any note, not just hopper views. Written against the alpha codebase.

## Why this exists

Today, the only way to "skip" a task without checking it is to manually drag it down or move-up the next task. Both are friction-heavy. `recycle` is a one-action alternative: top of unchecked → bottom of unchecked, in one gesture. The lightweight version of skip-but-not-done.

Independently valuable outside hopper: any list-shaped note (chores, ideas, agenda) benefits from "shuffle this one to the back." This phase ships standalone so users see the value before hopper exists, and so hopper inherits it as a general primitive rather than a hopper-specific affordance.

## Scope

**Changes:**
- New `recycle` action on `EditorController` (web) and equivalent on Android.
- Operates on the currently focused line (no selection) or on a contiguous selection — see "Selection behavior" below.
- Moves the line and its full subtree (consistent with the parent-checked-slurps-children pattern and the subtree-as-unit convention used elsewhere).
- **Unchecked-only.** Recycle is the "defer this task" gesture; deferring a completed task is meaningless. Checked-line `sortCompletedToBottom` already runs at save time and pushes checked lines to the bottom of their sibling group, so a "recycle a checked line" branch would be dead weight that's also rarely reachable (completed lines are hidden in the default `showCompleted=false` mode). When the focused line (or any top-level line in the selection) is checked, recycle is disabled.
- Destination is computed once and drives both enablement and execution: walk forward past the moved subtree, then past each contiguous following sibling that is unchecked **and at the same indent**, skipping that sibling's full subtree (same block-walk logic as `findMoveDownTarget`). Stop at the first sibling that isn't unchecked-at-same-indent, or at the end of the sibling group. If the resulting target equals the line's current position (no eligible sibling to leapfrog), the action is disabled.
- Empty lines (indent 0, no checkbox) break the same-state run — they're neither checked nor unchecked, so they terminate the walk.

**Selection behavior:**
- No selection: act on the focused line's logical block.
- Multi-line selection: enabled iff (a) the selection is a contiguous range of top-level lines at the same indent, (b) every top-level line in the selection is unchecked, (c) the selection wouldn't orphan children (same `wouldOrphanChildren` check used by move), and (d) there is at least one further unchecked same-indent sibling after the selected range to leapfrog. The whole selected range plus each line's subtree moves as a unit; the selection follows.
- Any other selection shape (mixed states, mixed indents, deeper-first-line): disabled, not a silent no-op.

**Does not change:**
- Move-up / move-down behavior.
- The flat-document model. This phase lands before hierarchical-storage; recycle operates on the current visual-indent-based subtree definition. Will need revisiting in phase 6 alongside the move primitives.
- Existing line semantics (line text, ids, sentinels, soft-delete).

## Dependencies

None — independent of every other phase. Ships first.

## Implementation

### Step 1 — Subtree identification

`EditorController` already has logic for the parent-checked-slurps-children behavior; reuse the subtree-detection. The recycle target is the focused line plus contiguous following lines at deeper visual indent.

### Step 2 — Find destination

Implemented as a new target-finder (parallel to `findMoveDownTarget` in `MoveTargetFinder`). Walk forward from the moved range's last index past its subtree, then continue while the next line is unchecked **and at the same indent as the moved range's top-level lines**, skipping that sibling's subtree (`while next-indent > sibling-indent`) before advancing. Stop at the first line that fails the predicate (different state, different indent, empty line, or end of document). The destination is one past the last leapfrogged sibling.

The same finder drives both enablement (`getRecycleState()`) and execution. If the destination equals `rangeLast + 1` (nothing to leapfrog), the action is disabled.

### Step 3 — Move

Splice the subtree (or selected range + each top-level's subtree) out, splice in at the destination. Reuse `EditorState.moveLinesInternal` / `MoveExecutor.calculateMove` — same machinery as move-up/down, just with a different target.

**Focus diverges from move-up/down.** `moveLinesInternal` defaults to "focus follows the moved line." For recycle, that would land the cursor on the line that just floated to the bottom of the run — and `getRecycleTarget` would then report disabled, locking the user out of recycling further items at the same position. Recycle's UX is "defer this task and bring up the next one," so after the move the controller **resets focus to the original line index** (now occupied by what used to be the next sibling) and clears any selection. Repeated taps defer items in order from the same cursor position.

### Step 4 — Undo

Recycle is a structural reorder. Register it as its own `OperationType.RECYCLE` (or reuse `MOVE_LINES` if the post-conditions are identical to a move). **Each recycle is its own undo entry** — do **not** group consecutive recycles the way move-up/down groups. Recycle is a deliberate "kick this one down the road" gesture; grouping would mean one undo reverses two deferrals, which is surprising.

### Step 5 — Wiring

- **Toolbar button only.** Web: add a button to `CommandBar` next to move-up/move-down with a recycle icon; enabled state from `controller.getRecycleState()`. Android: add an `IconButton` to `components/CommandBar.kt` matching the same slot, plumbed through `CurrentNoteScreen`. No gutter action, no keyboard shortcut in this phase.
- **Embedded editors too.** Per `feedback_embedded_editor_parity`, recycle must be available from every editor surface — the directive-editing toolbar included — not just the main editor.
- Cross-platform parity per `docs/cross-platform-parity.md`; ship both platforms in the same PR.

## Risks / open questions

- **Recently-checked, unsaved lines.** A line just toggled to checked carries the checked prefix immediately but `sortCompletedToBottom` hasn't run yet (it fires at save). Recycle reads the in-memory prefix, so such a line is treated as checked → recycle disabled on it. That's consistent with the unchecked-only rule and matches user intent ("I just checked this, I'm not also deferring it").
- **Mixed-content edge: the only unchecked sibling.** When the focused line is the last unchecked sibling at its level (next sibling is checked, empty, or end-of-group), there's nothing to leapfrog — recycle is disabled. Same outcome whether the line has no siblings at all or only different-state siblings.
- **Embedded-editor surface.** Adding the toolbar button to embedded directive editors needs to confirm the shared component path actually renders in those contexts — historically some embedded surfaces have used a stripped-down toolbar. Audit before assuming the button shows up for free.

## Test plan

- Unit: target-finder correctness across structures (subtree-bearing siblings, mixed-state runs, empty-line terminators, last-unchecked-sibling case).
- Unit: `getRecycleState()` enable/disable matrix (checked line, unchecked with no eligible sibling, unchecked with eligible sibling, multi-line valid selection, multi-line invalid selection).
- Unit: move-correctness round-trip — state after recycle equals state after equivalent move-down sequence.
- Parity: same input/output on web and Android (mirror the target-finder tests on both platforms).
- Undo round-trip: each recycle is one undo step; two consecutive recycles → two undo steps.
- Embedded-editor smoke: button appears and works inside a directive edit session.
