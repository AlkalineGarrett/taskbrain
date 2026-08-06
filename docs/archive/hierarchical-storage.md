# Hierarchical note storage

> **STATUS: COMPLETE (Phase 6, 2026-08-06).** This landed on both platforms via the dual-write → oracle → reader-flip (F1 → F2) sequence, and the temporary oracle/dual-write scaffolding has since been removed. The editor tracks outline depth on `LineState.parentBranchId`; tabs are gone from `LineState.text`; `planSave` reads the editor-threaded structural `parentIndex` (the tab derivation survives only as a fallback for non-editor callers). Render, indent/unindent, move, paste, and undo are all structural. The main + embedded editors share one `EditSession` (task #30). Fully green: web tsc + vitest + e2e; Android unit + instrumentation 68/68. **The steps below are the original plan, retained as the historical record of scope and rationale — not a to-do list.**

Plan for moving the editor's source-of-truth for outline depth from tab characters in `LineState.text` to a structural parent pointer on `LineState`. The storage layer (Firestore `NoteBranch` schema) is already hierarchical — see `hierarchical-storage-audit.md` for the audit that confirmed this.

## Why this exists

The pre-rename framing of this phase ("add hierarchy to the storage layer") was based on a misread. Today's reality:

- **Storage is already hierarchical.** Every `NoteBranch` has `parentId` pointing at its immediate hierarchical parent's branchId and `children` listing direct children in order. `NoteRepository.planSave` writes these correctly today (web `NoteRepository.ts:872`, Android `NoteRepository.kt:788`).
- **`selfLine` is already tab-stripped on disk.** Save strips tabs before write (web :864, Android :769). Firestore data has no presentational tabs in line content.
- **Reconstruction already walks the parent tree.** `NoteReconstruction` iterates `parent.children` and recurses, computing `childDepth` by recursion (`NoteReconstruction.ts:184`+). Tabs are re-prefixed at the join step (line 208) purely for the editor's consumption.

The redundancy Phase 6 actually removes: the editor still encodes depth as tab characters in `LineState.text`, and `planSave` re-derives the parent stack from those tabs on every save — throwing away `NoteBranch.parentId`'s already-correct shape and rebuilding it from text.

Real problems this causes today:

- **The "first sub-bullet indent" case** (indenting a line with no previous sibling) inserts a tab character with no corresponding structural meaning. Save then assigns a parent based on the broken depth, sometimes producing orphan-shaped trees.
- **Mixed concerns in `LineState.text`.** Tabs are presentation; content is data. Anything that compares editor text (paste reclaim, content-match in tests, three-way merge in save) has to be tab-aware.
- **The delete-doesn't-slurp-children gap** is a consequence of the editor not tracking subtree boundaries. Deleting a parent line today *promotes* its children (they reparent up on save) rather than taking them with it — a semantic gap, not data corruption (see Step 7). Structural parent on `LineState` makes "what are this line's children" a list lookup, so slurp-vs-promote becomes an explicit choice.
- **Hopper boundary semantics need structural editor state.** Phase 7's "this operation can't escape the play area" requires the editor to know subtree boundaries. The storage layer already supports this; Phase 6 brings the editor in line.

This phase aligns the editor's representation with the storage layer's already-correct shape.

## Scope

**Changes:**
- Add `parentBranchId: string | null` to `LineState` (both platforms). (Decision A in the audit recommends parentBranchId over `depth`.)
- Make `EditorController.indentLine` / `unindentLine` reparent rather than insert tabs.
- Tabs leave `LineState.text` entirely. Render reads depth from structural state; save reads parent from structural state.
- Add `lineParentBranchIds` (or equivalent) to `UndoSnapshot`. (The `lineNoteIds` → `lineBranchIds` rename is already done — the field is `lineBranchIds` on both platforms.)
- Paste becomes a depth-aware structural import (see Step 5).
- Clipboard export continues to emit tabs (external format), now sourced from structural depth instead of `text`.

**Does not change:**
- Firestore `NoteBranch` schema (already correct).
- `NoteBranch.parentId` / `children` / `rootId` semantics.
- `selfLine` content shape on disk (already tab-stripped).
- Line identity invariant (every line is still its own `NoteBranch` doc).
- Soft-delete semantics.
- The directive system's interface.
- The visible render output.

## Dependencies

Independent of Phases 1–5. **Required for Phase 7 (hopper)** — boundary checks depend on editor-side structural state.

## Pre-implementation verification

See `hierarchical-storage-audit.md` for the comprehensive audit. The four sites that matter most:

1. **`planSave` parent-stack derivation** (web `NoteRepository.ts:723-736`, Android `NoteRepository.kt:649-661`; per-descendant `parentNoteId` write at web `:866-872` / Android `:788`). Highest-risk change. Read from `LineState` instead of parsing tabs. Note: `createMultiLineNote` has its own copy of the same tab-stack derivation (web `:1208-1227`, Android `:1004-1022`) that must switch too.
2. **Render-time CSS indent** (web `EditorLine.tsx:65`, Android Composable equivalent). Per-render regex today; net perf win once depth comes from structural state.
3. **`LineState.indent()` / `unindent()`** (web `LineState.ts:59`, Android `LineState.kt:92`). Convert from text mutation to structural reparenting on `LineState.parentBranchId`.
4. **Reconstruction's tab-prefix step** (web `NoteReconstruction.ts:167` prefix / `:208` join, Android `NoteReconstruction.kt:201` prefix / `:244` join). Make it optional; the editor consumes structural state, callers that need tabbed text get it through a helper.

The full reader/writer site lists (~27 sites total) are in the audit. Confirm against current code before each subsystem's switchover — line numbers drift.

## Implementation steps

### Step 1 — `LineState` gains structural parent

- Add `parentBranchId: string | null` to `LineState` on both platforms.
- **Android-specific:** wrap as `mutableStateOf<String?>(null)` so reparent triggers recomposition (depth → CSS indent changes). Following `branchIds`'s plain-field declaration would be a silent rendering bug.
- Every constructor (editor init, reconciler, undo restore, paste, agent rewrite) populates it from the reconstructed tree or sentinel context. Note: `EditorState.moveLinesInternal` rebuilds `LineState`s fresh via `new LineState(...)` — it must pass `parentBranchId` to the new instances or move will silently drop it.
- No logic wired to it yet — this step is type-system foundation.

### Step 2 — Editor init reads structural state

- `EditorState.initFromNoteLines` (or equivalent) populates `parentBranchId` for each line by reading `NoteBranch.parentId` for the line's branchId. Stop joining tabs into `text` at this step.
- `NoteReconstruction` gains a structured variant returning `(content, branchId, parentBranchId)` tuples without tab prefixes.

### Step 3 — `planSave` switch

- Read `parentOfLine[i]` from `LineState.parentBranchId` (resolved to the line's index in `linesToSave` via a reverse map).
- Continue to write `parentNoteId` / `containedNotes` / `rootNoteId` exactly as today — same output shape, different input source.
- Land this with Step 1 + 2 as one PR so the editor's structural state and the save planner agree.
- **Tests:** every save-flow test that injected tab-prefixed text now injects structural state. The 3-way-merge tests are unaffected (they merge `children` lists, which are already source-of-truth structural).

### Step 4 — Render path

- `EditorLine.tsx:65-66` (web) / Android Composable equivalent: read depth from `LineState` via parent-chain walk or memoized helper. Drop the regex.
- Audit Decision B recommends parent-chain walk (depth typically ≤5; caching adds invalidation surface area).

### Step 5 — Structural indent / unindent

- `EditorController.indentLine(branchId)`: re-parents the line to its previous sibling. Edge: indent a first sub-bullet → no previous sibling at the target depth, no-op.
- `EditorController.unindentLine(branchId)`: promotes the line to a sibling of its current parent. Edge: depth 0 unindent → no-op.
- Mirror at the selection level (`LineSelectionUtils`).
- Both update `LineState.parentBranchId` directly; cursor / focus follow the moved line.
- Toggle ops (`toggleBullet`/`toggleCheckbox`/`toggleCheckboxState`) stop reading tabs from `text`; read depth from structural state if needed.

### Step 6 — Paste algorithm (clipboard-in)

Replace the current tab-preserving paste with a structural import:
1. Pre-scan: identify unique leading-whitespace prefixes (skip empty lines).
2. Subtract common leading prefix so the shallowest pasted line is at relative depth 0.
3. Rank unique prefixes by length; assign each a depth level by sort order.
4. Walk sequentially; each line's depth = `min(rank-of-prefix, previous-line-depth + 1)`. The clamp prevents depth jumps that would orphan lines.
5. Anchor: shift all depths by the destination line's depth, so the shallowest pasted line lands at the same depth as the line being pasted onto.
6. Insert as `LineState`s with `parentBranchId` set per the resulting depth assignment (each line's parent is the most recent shallower line in the assignment order).

Edge: mixed tabs and spaces at the same nesting level in the source → distinct prefixes → distinct depths. Faithful to (inconsistent) source rather than over-clever coalescing.

### Step 7 — Other structural operations

Audit and rewrite:
- **Backspace-merge** (line + previous line): re-parent the merged-away line's children to the merged-with line; or block the merge if it would orphan children. Decide based on test cases.
- **Move up / down**: today's implicit reparent (via tab preservation + save re-derivation) becomes explicit. The move's helpers `getLogicalBlock` / `getIndentLevel` switch to reading structural state. **Decided (Open Decision F): recompute `parentBranchId` from the destination** for the moved range's top-level lines — preserves today's effective behavior (pinned by `MoveAcrossParentSaveTest` + the web move characterization test). Internal subtree parents are preserved.
- **Paste-replace**: same as Step 6, scoped to the replaced range.
- **Selection delete / cut**: subtree-aware (if slurp is chosen as the semantic — see below). Today a non-leaf delete **promotes** the children rather than orphaning them: deleting just the parent line leaves the child lines in the editor, so `planSave` re-derives their parent from tabs and reparents them up to the nearest surviving shallower line (verified by `NonLeafDeleteBehaviorTest` — `P.state="deleted"`, `C.state=null`, `C.parentNoteId=root`). The "delete-doesn't-slurp-children gap" is that delete leaves children behind instead of taking them with it — **not** a Firestore-orphan bug. Phase 6 makes the editor structurally aware of subtree boundaries so slurp-vs-promote can be decided from the operation (whole-subtree selection → slurp; parent-line-only delete → promote). When slurp is intended, `consumePendingSoftDeletes` walks the structural subtree at delete time and stamps one `deletionBatchId` across it. Do **not** force this in the data layer alone — that would impose slurp on every parent delete and break promotion.
- **Recycle** (Phase 1, shipped): re-verify after the editor switchover. Likely no behavior change since recycle operates on contiguous siblings, not subtrees.

### Step 8 — Clipboard export (clipboard-out)

- `ClipboardParser.buildLineText` / `toLineText`: continue emitting `'\t'.repeat(depth) + bullet + content`. Source `depth` from a parent-chain walk over the selected lines, not from `LineState.text`.
- Per the original design discussion, indent-style round-tripping (preserving the source's exact whitespace) stays deferred.

### Step 9 — Reconstruction

- Existing `reconstructNoteLines` continues to work for legacy callers (returns tab-prefixed `NoteLine[]`).
- Add `reconstructNoteLinesStructured` returning `(content, branchId, parentBranchId)` tuples without prefixes — this is what the editor consumes after Phase 6.
- Optionally: defensive strip-on-read for any legacy `selfLine` that still has leading tabs (data corruption recovery; not expected but cheap).

### Step 10 — Undo snapshot

- Add `lineParentBranchIds: (string | null)[]` to `UndoSnapshot` on both platforms. (The `lineNoteIds` → `lineBranchIds` rename already landed.)
- `CommandType.INDENT` / `UNINDENT` keep their grouping semantics; only the implementation shifts from text mutation to reparenting.

### Step 11 — Tests

- Unit: every structural op, including edge cases (first sub-bullet, depth-0 unindent, indent across non-sibling neighbors, subtree-aware delete).
- Paste tests with various source formats (Python 2-space, Python 4-space, single-tab, mixed-indent, depth jumps).
- Save-flow tests injecting structural `parentBranchId` (replacing tab-prefixed text fixtures).
- Cross-platform conformance: identical structural state renders identically on both platforms.
- Manual: end-to-end editing session covering common workflows, including paste from external sources (Python, Markdown outlines).
- Regression: every directive in `mindl/index.html`'s examples still works.

### Step 12 — Cross-platform cutover

- Deploy both clients with the editor refactor in the same PR. Per `docs/cross-platform-parity.md`, half-migrated platforms create indent/unindent semantic drift.
- No data migration step. The Firestore data is already in the target shape.

## Risks / open questions

- **`planSave` is the single highest-risk file.** A code path that still parses tabs after the switchover will silently corrupt parent assignment on the next save. The runtime invariant assertion in `planSave` catches some classes but not "parent derived from a stale field." Cover with explicit unit tests that inject `parentBranchId` directly and verify the resulting writes.
- **Undo across structural mutations.** Snapshot-based undo continues to work; new `lineParentBranchIds` field has to be captured / restored on both platforms. Mechanical but easy to miss in one platform.
- **Render perf.** Parent-chain walk at depth ≤5 per line per render is cheap, but at the scale of long notes (hundreds of lines) measure once before assuming. Reference `docs/firestore-efficiency.md`.
- **Save flow interaction.** The 3-way merge on `children` is unchanged — verified: all three merge inputs (local, base, remote) come from sources Phase 6 doesn't modify. Only risk: the new `childrenOfLine` construction must produce children in document order (= `i`-index order). Pin with a deeply-nested-note unit test.
- **Legacy tab-prefixed `selfLine`s.** Current saves strip tabs, so live data should be clean. Any anomaly (manual creation, pre-rename bug) would surface as double-tab rendering. Decide: strip-on-read guard in reconstruction, one-shot cleanup, or accept.
- **`CompletedLineUtils` (both platforms today)** parses tabs to compute block depth. Replace with structural parent walk; this is one of the four "matters most" sites.
- **`EditorLine.tsx:65-66` per-render regex** is the visible perf cost today. Confirm replacement is at least as fast (likely much faster).
- **Directive cache and live sync** invalidation: directives that walk note structure are already structurally-aware (they consume reconstructed `Note.lines` or per-branch reads, not editor text). Likely no impact, but spot-check `docs/directive-caching.md` callers.
- **NoteStore alignment:** the per-line doc model is preserved; nothing about reads / listener / delta-pull changes.

## Test plan

- Unit: structural ops, paste algorithm, backspace-merge with subtree, save planner with injected `parentBranchId`.
- Integration: full editor session on both platforms covering indent / unindent / paste / cut+paste / move / delete.
- Cross-platform conformance: identical structural state renders identically.
- Manual: end-to-end paste from external sources; visual regression on indent rendering.
- Regression: every directive in `mindl/index.html`'s examples still evaluates correctly.
- Save-flow emulator: `docs/archive/save-refactor-emulator-test-plan.md` covers the existing IT-* suite; verify it still passes (no expected behavior change at the Firestore level, since stored shape is identical).
