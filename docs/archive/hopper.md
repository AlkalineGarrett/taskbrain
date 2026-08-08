# Hopper directive — implementation plan (archived)

> **Status: COMPLETE (2026-08-08), both platforms. Archived.** This is the original phase-7 implementation plan, retained for scope and rationale — not a to-do list. The living design/reference for the shipped feature is `docs/hopper.md`; it carries the architecture as-built (which diverged from the step-by-step below where the filter-not-merge and editor-authoritative-window decisions landed) and the `branch()` addendum.

Plan for the `hopper(<note-ref>, n: 1)` Mindl builtin that returns a synthesized note containing the first N unchecked direct children of a referenced note. `[view(hopper(...))]` is the user-facing form. Final phase in the sequence; relied on every previous phase landing first.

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

## Implementation steps (as planned)

> The as-built architecture consolidated several of these. In particular, "synthesized note rendering with a synthesized flag propagated through mutation paths" (Steps 2–3) was replaced by the **filter-not-merge** design: an editable hopper session holds the full backing note behind a visibility filter, so ordinary editor ops and a normal full-note save need no synthesized-flag awareness. See `docs/hopper.md` for what actually shipped.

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
