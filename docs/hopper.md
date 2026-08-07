# Hopper directive

Plan for the `hopper(<note-ref>, n: 1)` Mindl builtin that returns a synthesized note containing the first N unchecked direct children of a referenced note. `[view(hopper(...))]` is the user-facing form. Final phase in the sequence; relies on every previous phase landing first.

## Why this exists

For users who get overwhelmed by long to-do lists, seeing only the next actionable item per context (Work, Evening, Weekend, etc.) is cognitively easier. The hopper directive is a focused view onto the next-N items of a referenced note's children. Multiple hoppers compose into a "Today" dashboard note via several `[view(hopper(...))]` lines.

The design is intentionally minimal in new UI. A hopper is a view-time transformation of an existing note. No new "hopper type" at the storage layer, no special screens. Everything falls out of existing primitives: note-as-list, auto-move-on-save, parent-checked-slurps-children, recycle (Phase 1), structural hierarchy (Phase 6), view directive composition (Phases 2–5).

## Scope

**Changes:**
- New Mindl builtin: `hopper(<note-ref>, n: 1)` returning a synthesized NoteVal whose lines are the first N unchecked direct children of the referenced note (with their full subtrees).
- View rendering of synthesized notes: identical to normal notes, with operation passthrough — each rendered line carries the backing line id, so edits / checks / deletes / moves dispatch to real documents.
- Boundary enforcement at the play-area edge: structural ops that would escape (move up of the top item, unindent past the play area's outer depth, cross-subtree re-parentings) are blocked.
- Hopper-aware move-down: knows the visible set; disabled when no next-unchecked item exists.
- Insert-after-stays-until-save: a line inserted after the top hopper item remains visible in the hopper view until save, then the hopper re-derives.
- Empty states: "(nothing to do)" for 0 unchecked direct children; "(invalid note)" for unresolvable references.
- Label rendering: the synthesized note's parent line *is* the referenced note's parent line, so labels come for free.

**Does not change:**
- Underlying note storage. Synthesized notes are virtual; they share line ids with the backing note.
- Auto-move-on-save, parent-checked-slurps-children — hopper inherits these.
- Recycle behavior — the hopper exposes the per-line recycle from Phase 1 on the visible top item.

## Dependencies

This is the headline feature. Every prior phase contributes a piece:

- **Phase 1 (recycle).** Hopper exposes recycle on the visible top item via the general per-line primitive — no hopper-specific recycle code.
- **Phase 2 (DSL parity + schema).** The `hopper` builtin uses the schema for its arg shape; scalar→list coercion lets `view(hopper(...))` work without explicit list wrapping.
- **Phase 3 (line-id stability audit).** Hopper depends absolutely on backing line ids being stable through edit operations — synthesized note lines are pure references to backing ids. A silent id swap during editing would break the routing of edits back to the right backing line.
- **Phase 4 (id-as-reference).** Authoring `view(hopper(note(id: "...")))` requires `note(id: ...)`. The copy-reference action shipped in Phase 4 is the canonical way to author hopper directives.
- **Phase 5 (deep-link + link).** The hopper label is clickable and uses the navigation primitive to open the backing note. Some operations on the top item (move-up among checked siblings, structural ops across the boundary) aren't available in the hopper view; users navigate to the backing note via the label.
- **Phase 6 (hierarchical storage).** Boundary checks (block unindent-out-the-top, block cross-subtree moves) rely on real subtree pointers. Without hierarchy, these checks require visual-depth-parsing of tab prefixes, which is brittle.

## Implementation

### Step 1 — `hopper` builtin

- Schema: required positional arg (a NoteVal — coerced from `note(id: ...)` or a single-element list per the scalar→list rule); optional named `n: number` defaulting to 1.
- Behavior:
  - Read the referenced note's direct children (via Phase 6's parent-pointer hierarchy).
  - Filter to unchecked actionable lines (same predicate used by auto-move-on-save to identify unchecked-checkable lines).
  - Take the first N.
  - Emit a synthesized NoteVal whose parent line is the referenced note's parent line and whose children are the filtered subset, each with its full subtree.
- Each line in the synthesized note carries its real backing line id (no copy; reference). The synthesized parent line is also a reference to the referenced note's parent.

### Step 2 — Synthesized note rendering in `view`

- `view` renders a synthesized note identically to a normal note — same `EditorState` pattern, same line-by-id mutation semantics. Reference `docs/editor-controller-parity.md` and the embedded-editor parity memory (`feedback_embedded_editor_parity`).
- A "synthesized" flag is metadata for editor ops to consult during boundary enforcement (Step 3) but isn't user-visible.

### Step 3 — Boundary enforcement

Editor ops on a synthesized note check whether the operation would push a line outside the play area:
- **Block:** move-up of the top item; unindent of the top item; structural ops that would re-parent a line across the outer boundary (e.g., unindent a depth-1 sub-bullet enough times to escape the synthesized parent).
- **Allow:** move-up / move-down / indent / unindent of *children* of the top item, as long as they stay within the play area; insert-before of the top (becomes new top); insert-after of the top (lands within, stays visible until save).
- For N>1: inter-item reorder is allowed within the visible set; cross-item indent (making one top-level visible item a child of another) is also allowed, since the top items are siblings within the play area.

### Step 4 — Hopper-aware move-down

- Move-down on the visible top item identifies the next unchecked item in the backing note.
- For N=1: there's no "next visible" — find the next unchecked sibling in the backing note, swap with it (the swap is committed on save; visually the previous top moves to position 2 of the backing children).
- Disable the move-down action if no next-unchecked exists.

### Step 5 — Empty states

- `hopper(<ref>)` returns a synthesized note with 0 children when the backing note has 0 unchecked direct children. View rendering shows "(nothing to do)".
- `hopper(<invalid id>)`: `note(id: ...)` already raises "Invalid note" per Phase 4; the view surfaces this as "(invalid note)" rather than the raw exception text.

### Step 6 — Insert-after-stays-until-save

- Insertion in a synthesized view goes through the normal editor flow: line appears in the visible play area, edits as usual.
- On save: backing note is updated, auto-move-on-save fires for any newly-checked items, the synthesized note is re-derived. The previously-inserted-after line may or may not be visible in the post-save state depending on its position in the re-derived set.
- This matches the existing user-visible behavior for checking a line: stays visible until save, then auto-move shuffles. The hopper inherits this property rather than reinventing it.

### Step 7 — Tests

- Unit: `hopper` filtering, take-N, synthesized note shape, label propagation.
- Boundary ops: each blocked operation raises or is greyed out appropriately.
- Insert-after retention through save cycle.
- Move-down with no next-unchecked: action disabled.
- Empty states render correctly ("(nothing to do)", "(invalid note)").
- End-to-end: a "Today" note with multiple `[view(hopper(...))]` directives renders, accepts checks, re-derives on save.

## Risks / open questions

- **Operation routing complexity.** Every editor mutation needs to be aware of whether it's operating on a synthesized note and whether the operation crosses the boundary. The synthesized flag must propagate through every code path. Audit ops surface before implementation.
- **N>1 inter-item operations.** User-confirmed that inter-item reorder / indent is allowed within the visible play area. Confirm the boundary check correctly distinguishes "moves between visible items" (allowed) from "moves outside the visible set" (blocked).
- **Live sync of backing note during a hopper editing session.** If the backing note is modified by another client mid-session, the synthesized note's derivation diverges from current state until save. Decide: re-derive at session start and treat as a snapshot (matches "play area is a snapshot," simpler, sometimes-stale), or re-derive on every backing change (reactive but disorienting). Default recommendation: snapshot at session start, re-derive on save.
- **Hopper of a hopper.** A backing note's children could include a line containing `[view(hopper(...))]`. The directive system handles arbitrary nesting today via circular-dependency detection in `view`. Confirm the same detection applies to `hopper`.

## Test plan

- Unit + integration as above.
- Cross-platform parity for the builtin and rendering via the conformance harness from Phase 2.
- Manual scenarios:
  - Single-hopper note: check the top item, save, next item appears.
  - Multi-hopper "Today" note: three hoppers across three contexts; check items across all three; verify labels.
  - Empty hopper render shows "(nothing to do)" with the correct label.
  - Invalid hopper render shows "(invalid note)".
  - Insert-after the top, save, observe correct post-save layout.
  - Hopper with N=3, exercise inter-item reorder and indent within the play area.

## Addendum — `branch()`: hoppers (and views) over a CHILD sub-note (2026-08-07)

`note(id:)` is conceptually **root-only** — it resolves a top-level note. To target a
sub-note (a child branch deep in a note's tree), use the general addresser:

```
[view(hopper(branch(id: "<childBranchId>")))]
```

- **`branch(id:)`** (both platforms, `dsl/builtins/NoteFunctions`) resolves ANY live branch —
  root or child — into a note projection **rooted at that branch's subtree**, via the pure
  `Note.extractSubtree` helper (`data/Note.kt` / `data/Note.ts`). The projection RE-ROOTS the
  subtree (top line → depth 0, re-tabbed to the reconstruction convention) so it renders/edits
  as a note in its own right, while PRESERVING the branch's real `parentId` (its parent in the
  full tree) and `rootId` (the original root). `branch(id: <root>)` ≡ `note(id: <root>)`.
- `hopper`/`view` compose unchanged — `hopper` just reads `note.lines`.
- **Editable sessions** over a child backing resolve the full subtree via
  `NoteStore.getSubtreeNote(branchId)` (works for root + child; `getNote` is root-only). Wired
  into session creation (`ensureSessions*`) and the re-derive/sync paths.
- **Save-back guard (the load-bearing correctness fix).** An editable session rooted at a child
  saves with `noteId = childId`. Line 0's `parentId`/`rootId` are preserved automatically
  (`baseNoteData` omits them; the write is a `merge`). But descendants would be written with
  `rootNoteId = childId`, orphaning them from the real root's incremental rebuild + rootId-based
  descendant enumeration. Fix: descendants inherit `existingRoot?.rootId ?: noteId` — the ORIGINAL
  root — only when the editor root is itself a child branch (`NoteRepository.planSave`, both
  platforms). Pinned by `NoteRepositoryTest` / `NoteRepository.test.ts` "child-rooted subtree" cases.
- **Android re-derive.** `CurrentNoteViewModel.pushHopperReconstruction` refreshes the backing
  ROOT's reconstruction after an own-save (the hopper builtin re-evaluates against roots). For a
  child backing it splices the edited subtree back into the root (re-tabbed to root depth, child's
  real parent restored). Web needs no equivalent (no D6/own-echo gap there).
- **Verified:** `extractSubtree` unit tests + 4 conformance cases; save-back corruption tests both
  platforms; e2e `HopperFlow` (web) / `HopperFlowTest` (Android) each cover root AND child loops.
