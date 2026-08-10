# Hopper directive

> **Status: Complete (2026-08-08), both platforms — on-device verified.** This is the living design/reference for the shipped feature. Green on web (tsc + vitest + `HopperFlow` e2e) and Android (unit + instrumentation 70/70, root + child `HopperFlowTest`); the frozen-window single-beat save and `(invalid note)` render are confirmed on device. The original phase-7 implementation plan (scope, dependencies on prior phases, step-by-step, test plan) is archived at `docs/archive/hopper.md`; the full seven-phase roadmap is `docs/archive/hopper-roadmap.md`.

`hopper(<note-ref>, n: 1)` is a Mindl builtin that returns a synthesized note containing the first N unchecked direct children of a referenced note, each with its full subtree. `{view(hopper(...))}` is the user-facing form.

## Why this exists

For users who get overwhelmed by long to-do lists, seeing only the next actionable item per context (Work, Evening, Weekend, etc.) is cognitively easier. The hopper directive is a focused view onto the next-N items of a referenced note's children. Multiple hoppers compose into a "Today" dashboard note via several `{view(hopper(...))}` lines.

The design is intentionally minimal in new UI. A hopper is a view-time transformation of an existing note. No new "hopper type" at the storage layer, no special screens. Everything falls out of existing primitives: note-as-list, auto-move-on-save, parent-checked-slurps-children, recycle, structural hierarchy, view-directive composition.

## Architecture as built

The plan's original framing — a "synthesized note" carrying a synthesized flag propagated through every editor mutation path — was **not** what shipped. Two decisions collapsed most of that complexity:

**1. Filter-not-merge (the load-bearing correctness decision).** An editable hopper session holds the **full backing note** with a visibility filter, not a merged-down synthesized subset. Ordinary editor ops operate on the whole note, and save is a normal full-note write — so a save can never clobber the items the hopper was hiding, and no synthesized-flag has to thread through the mutation paths. The only hopper-specific piece at the editor layer is the label-line boundary (`EditorController.protectTopLine` / `moveCrossesTopBoundary`).

**2. Editor-authoritative, frozen window.** The visible window is a snapshot: it is **frozen while the user is checking items** (a spurious check is locally recoverable) and recomputed **editor-authoritatively at save** (`recomputeHopperVisibleIds`) — advancing locally, with no store round-trip. An external re-derive path exists but is guarded by dirty / save-in-flight so it can't yank the window mid-edit. Combined with local-first note writes (`pushSavedLines`, see the [[local-first-no-network-roundtrip]] principle), the user never depends on the Firestore echo to see the window advance after their own save.

### Behavior

- **The builtin.** `hopper(<note-ref>, n: 1)`: required positional arg (a NoteVal, coerced from `note(id: ...)` / `branch(id: ...)` or a single-element list via scalar→list); optional `n` (default 1). It reads the referenced note's direct children via the parent-pointer hierarchy, filters to unchecked actionable lines (same predicate as auto-move-on-save), takes the first N, and emits a note whose parent line **is** the referenced note's parent line — so the label comes for free — and whose children are the filtered subset with full subtrees. Every emitted line carries its real backing line id (reference, not copy).
- **Boundary enforcement.** Ops that would push a line out of the play area are blocked: moving the label/top boundary, or landing a line at index 0 (`moveCrossesTopBoundary`). Reorder / indent / unindent *within* the visible play area is allowed, including inter-item moves for N>1 (the visible top items are siblings within the play area).
- **Advance on save.** Checking the top item and saving advances the window to the next unchecked sibling. Insert-after the top stays visible until save, then the window re-derives — inherited from the existing "checked line stays visible until save, then auto-move shuffles" behavior, not reinvented.
- **Empty / invalid states.** 0 unchecked direct children renders "(nothing to do)". An unresolvable reference renders a clean "(invalid note)" rather than the raw `note(id:)` exception text.
- **Hopper of a hopper.** `hopper` composes under `view`, so `view`'s existing circular-dependency detection applies unchanged.

## Design decisions (originally open risks, now resolved)

- **Operation routing complexity.** Resolved by filter-not-merge (above): ordinary ops act on the full backing note; only `EditorController.protectTopLine` is hopper-specific.
- **N>1 inter-item operations.** Resolved: inter-item reorder/indent within the visible play area is allowed; only crossing the top boundary is blocked (`moveCrossesTopBoundary`). Pinned by boundary tests on both platforms.
- **Live sync of the backing note during an editing session.** Resolved as *snapshot until save, then advance locally* (the editor-authoritative frozen window above). No store round-trip; no read-your-own-write via the Firestore echo.
- **Hopper of a hopper.** Resolved via `view`'s existing circular-dependency detection.

## `branch()`: hoppers (and views) over a CHILD sub-note

`note(id:)` is conceptually **root-only** — it resolves a top-level note. To target a
sub-note (a child branch deep in a note's tree), use the general addresser:

```
{view(hopper(branch(id: "<childBranchId>")))}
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

## Code map

- **Builtins:** `dsl/builtins/NoteFunctions` (`.kt` / `.ts`) — `hopper()`, `note()`, `branch()`.
- **Subtree projection:** `Note.extractSubtree` in `data/Note.kt` / `data/Note.ts`.
- **Store accessors:** `NoteStore.getSubtreeNote(branchId)` (root + child) vs `getNote` (root-only).
- **Window selection:** `HopperSelection.kt` / `HopperSelection.ts` — the frozen window and `recomputeHopperVisibleIds`.
- **Editor boundary:** `EditorController.protectTopLine` / `moveCrossesTopBoundary`.
- **Save-back guard:** `NoteRepository.planSave` (child-rooted `rootId` inheritance).
- **Android own-save re-derive:** `CurrentNoteViewModel.pushHopperReconstruction`.
- **Session wiring / local-first push:** `InlineEditSession` (`pushSavedLines`), `ensureSessions*`.
- **Tests:** e2e `HopperFlow` (web) / `HopperFlowTest` (Android), each covering root AND child loops; `extractSubtree` unit tests + conformance cases; child-rooted save-back corruption tests both platforms.
