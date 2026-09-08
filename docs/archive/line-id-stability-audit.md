# Line-id stability audit

Plan for auditing and hardening line-identity stability across every code path that creates, mutates, or removes lines. Inserts a verification phase before id-as-reference (Phase 4) — the first phase where line ids become user-visible in directive source. Written against the alpha codebase.

## Why this exists

TaskBrain has invested heavily in stable line ids (CLAUDE.md's "Line identity invariant" section; memories `project_line_identity_redesign`, `feedback_save_after_switch_gate`, `project_inline_edit_stale_content`). The invariant: each editor line carries either a real Firestore doc id or a "fresh allocation" sentinel; ids are never recovered by content match; sentinels are never aliased to existing siblings.

The invariant is enforced today by convention across many code paths. Before Phase 4 makes ids user-visible in directive source, those code paths need to be *verified* — not just on paper, but with tests and runtime assertions that fail loud if the invariant ever breaks. After Phase 4, a silent id swap doesn't just shuffle docs; it breaks a user-authored directive that points at the old id, with no warning surface.

Without this phase, every subsequent feature that relies on id stability inherits unverified assumptions. The audit closes the gap between "we believe ids are stable" and "we can verify ids are stable, and any future change that breaks this fails loudly."

## Scope

**Changes:**
- A catalog of every line-mutation code path on both platforms, annotated with its id-preservation contract.
- A "torture-test" test suite exercising each path against the invariant.
- Runtime assertions at strategic chokepoints (save round-trip especially) that fail loud on invariant violation — production code, not just tests.
- Concrete fixes for any bugs the audit surfaces.

**Does not change:**
- The line-identity invariant itself; this phase verifies it, doesn't redefine it.
- Existing feature behavior, except where bugs are found.

## Dependencies

- Phase 1 (recycle) introduces a new mutation path (per-line subtree reorder); audit covers it.
- Phase 2 (DSL parity) is independent. Doesn't materially affect id handling.

This phase **must precede Phase 4** (id-as-reference) — otherwise the user-visible ids in directives are pointing at a foundation that hasn't been verified.

## Pre-implementation reading

Before starting:
- CLAUDE.md's "Foundational invariants" section, especially "Line identity invariant (strict structural)."
- Memory `project_line_identity_redesign` — the design decisions that led to the current state.
- Memory `feedback_save_after_switch_gate` — past incident: save round-trip replaced ids by position rather than sentinel match. Audit should verify the fix is fully present across *all* save paths, not just the one the memory was written about.
- Memory `project_inline_edit_stale_content` — past incident: IME orphaning and edit-session lifecycle bugs. Audit should verify these are fully resolved.
- `docs/archive/save-robustness-architecture.md` — the canonical description of how save flows handle id allocation and replacement.

## Implementation steps

### Step 1 — Catalog mutation paths

For each platform, enumerate every code site that creates, splits, merges, or removes a line. The list below is a starting point; the audit may discover more.

**Identity-preserving** (line keeps its id):
- Text edit (in-place character changes).
- Move up / down.
- Indent / unindent (today, pure textual; post-Phase 6, structural).
- Recycle (Phase 1).
- Soft-delete (`state = "deleted"`; id preserved for undelete).

**Identity-allocating** (creates new lines, each with a fresh sentinel until save):
- Enter at end of line.
- Enter mid-line (split — which half keeps the original id? Verify intent.).
- Paste (each new line gets a sentinel; sentinels never alias siblings on save).
- Undo of a delete (restoring a deleted line — does it come back with the original id, or is a new id allocated? Decide and document.).

**Identity-mutating** (potentially changes which doc id a line uses — these are the dangerous ones):
- Save round-trip: sentinel resolution against allocated doc ids.
- Backspace-merge (line + previous line): merged-out line is deleted; what about its children's parent pointer (under Phase 6) or contiguous-by-depth children (pre-Phase 6)?
- Sync-driven external update (a remote change arrives; how is it reconciled with local lines? Local line keeps its id; the remote update merges *into* the existing local representation).
- Inline-edit session save (memory `project_inline_edit_stale_content`; verify the fix held).
- Cross-tab / cross-device echo (the same doc updates locally and remotely; ensure the local representation doesn't get its id replaced when the echo arrives).

For each entry: characterize the operation, document the invariant guarantee, and confirm where in the code the guarantee is enforced.

### Step 2 — Build the torture-test suite

A vitest / junit suite where each test exercises one mutation path with strict id-preservation assertions:

- Snapshot every line's id before the operation.
- Perform the operation.
- Assert every still-existing line's id is unchanged; deleted lines' ids are accounted for (soft-deleted in store, or removed by intent); newly-created lines have ids that didn't exist before.

Cover at least:
- Round-trip save of a note (no changes) — every id unchanged after save.
- Round-trip save of a note with edits — only the edited lines' content changes; ids unchanged.
- Split-mid-line — original id stays with one half (specify which); new sentinel for the other half.
- Backspace-merge — merged-out line's id is deleted; surviving line's id unchanged.
- Paste of N lines — N new ids allocated; existing siblings unchanged.
- Undo of a multi-line edit — every restored line's id matches its pre-edit id.
- Cross-tab echo — receiving a remote update doesn't change the local id of an in-edit line.
- Recycle (Phase 1) — line's id unchanged through the move.
- Sync arriving during an inline-edit session — id preserved through the session lifecycle.

### Step 3 — Add runtime assertions

At strategic chokepoints, add production-code assertions that fail loud (throw, surface to the user, log to error reporting) if the invariant is violated:

- **Save round-trip**: after save completes, assert the post-save line-id set matches the pre-save set, minus intended deletions plus resolved sentinels. Any unexpected id change is a bug.
- **NoteStore listener**: when applying an incoming delta, assert that an incoming doc-id matches the local representation's noteId (or is a new line). A swap is a bug.
- **Inline-edit session**: at session end, assert every line carried into the session retains its id.

These stay in production. The cost of an assertion is negligible; the cost of a silent id swap reaching user-authored directives is high.

### Step 4 — Fix the bugs

For every gap, divergence, or silent-swap risk surfaced by Steps 1–3: file a fix, land it. The phase isn't complete until the audit + torture tests pass cleanly on both platforms.

### Step 5 — Document the invariant explicitly

Update `docs/archive/save-robustness-architecture.md` (or add a new dedicated doc) to enumerate the audited mutation paths and their guarantees. This becomes the reference for future PRs touching line identity. Reviewers consult it when reviewing edit-flow changes.

## Risks / open questions

- **Audit scope creep.** "Every mutation path" is broad; easy to miss one (debug-mode operations, migration paths, one-off legacy sites). The catalog should err on the side of including paths even if they look unrelated.
- **False-positive assertions.** Aggressive runtime assertions can fire during legitimate edge cases (e.g., paste creating new lines is correct, not a bug). Calibrate each assertion's predicate carefully; prefer "this specific shape of swap is illegal" over "any change is illegal."
- **Cross-platform divergence.** Web and Android have different code paths for the same operation; the invariant must hold on both. Conformance-style tests (running the same scenario on both platforms and asserting equal id outcomes) catch divergences.
- **Performance of the torture suite.** A thorough suite touching dozens of mutation paths may run slowly. Tag long-running ones so they don't run on every save in watch mode, but do run in CI.

## Test plan

- Each item in Step 2's torture-test list, as a separate test. CI gate on both platforms.
- Conformance: shared scenarios run against both web and Android with id-preservation asserted.
- Manual: re-execute the scenarios from the historical incident memories (`feedback_save_after_switch_gate`, `project_inline_edit_stale_content`) and verify those bugs stay fixed.
