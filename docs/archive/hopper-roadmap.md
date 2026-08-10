# Feature roadmap: from primitives to hopper

> **Status: COMPLETE (all seven phases, 2026-05-12 → 2026-08-08). Archived.** This is the historical planning record for the sequence that culminated in the hopper directive — retained for scope and rationale, not a to-do list. The live design/reference doc for the headline feature is `docs/hopper.md`.

Seven-phase sequence culminating in the **hopper directive** — a focused-view feature for ADHD-friendly task management. Each phase delivers independent user-visible or developer-experience value; together they build the foundation hopper needs without bundling unrelated work into the headline feature.

Individual phase plans:
- `docs/archive/recycle-primitive.md`
- `docs/archive/dsl-parity.md`
- `docs/archive/line-id-stability-audit.md`
- `docs/archive/id-as-reference.md`
- `docs/archive/deep-link-navigation.md`
- `docs/archive/hierarchical-storage.md` (pre-implementation audit: `docs/archive/hierarchical-storage-audit.md`)
- `docs/hopper.md`

## The end-state

A user with several contexts (Work, Evening, Weekend, ...) keeps each as a top-level note. Each context's tasks are direct children of that note. A "Today" note (or any other note) contains lines like:

```
{view(hopper(note(id: "<work-id>")))}
{view(hopper(note(id: "<evening-id>")))}
{view(hopper(note(id: "<weekend-id>")))}
```

Each renders a focused view of only the next actionable item per context — with its full subtree, so sub-bullets are visible as task context. Checking the item slides it down on save and the next one rises. Recycle lets users defer without checking. Multi-context overwhelm reduces to one item per context.

No new "hopper type" at the storage layer. No special screens. No bespoke UI. Everything composes from primitives that have value outside of hopper.

## The sequence

| # | Phase | Plan | Independent value |
|---|---|---|---|
| 1 | Recycle primitive | `docs/archive/recycle-primitive.md` | **Complete 2026-05-12** (`5d80733`). Defer an item without checking it — useful in any note. |
| 2 | DSL parity catch-up | `docs/archive/dsl-parity.md` | **Complete 2026-05-13** (`8655523`→`6363653`). Web/Android DSL identical; schema-driven arg binding; scalar→list coercion; conformance tests. |
| 3 | Line-id stability audit | `docs/archive/line-id-stability-audit.md` (plan), `docs/line-id-stability-catalog.md` (audit output) | **Audit complete 2026-05-13; all follow-up bugs closed.** 84 torture tests (42 web + 42 Android), `planSave` runtime assertion landed on both platforms, 6 bugs fixed. The two originally-deferred bugs are now fixed on both platforms (round 2): inline-edit `matchLinesToIds` (D1 — inline saves route through structural `session.getTrackedLines()`; content-matching survives only for non-session content-only callers) and web Gap B (D6 — `replaceSentinelIds` / `applySentinelReplacements` match sentinels by id, not prepare-time index). Reproduction tests flipped from KNOWN-BUG assertions to fix verification. No known open line-id bugs. |
| 4 | id-as-reference DSL | `docs/archive/id-as-reference.md` | **Complete 2026-05-13.** `note(id: "…")` builtin on both platforms; "Copy reference" action in the note menu writes `note(id: "<id>")` to the clipboard; conformance corpus extended to support a `notes` env fixture; mindl docs updated. |
| 5 | Deep-link navigation + link directive | `docs/archive/deep-link-navigation.md` | **Complete 2026-05-14.** `link(note(id: "…"))` builtin + `LinkVal` value type on both platforms; web reads `?target=<id>` from the URL and scrolls to the matching line on load; Android uses a pending-scroll-target on the screen and the existing `scrollIntoView` mechanism. Embedded `view` sections render a top-right "open" affordance per note. Resolution uses the stored `rootNoteId` (no parent-chain walk); broken references surface as Toast (Android) / `window.alert` (web). Conformance corpus extended with a `link()` case. |
| 6 | Hierarchical storage | `docs/archive/hierarchical-storage.md` (audit: `docs/archive/hierarchical-storage-audit.md`) | **Complete 2026-08-06.** Approach was dual-write → oracle → reader flip (F1 → F2). The editor now tracks outline depth on `LineState.parentBranchId`; tabs are gone from `LineState.text`; `planSave` reads the editor-threaded structural `parentIndex` (tab derivation survives only as a fallback for non-editor callers); render, indent/unindent, move, and paste are all structural. The main + embedded editors share one `EditSession` (task #30). No schema change, no data migration — the storage layer was already hierarchical. Fully green: web tsc + vitest + e2e; Android unit + instrumentation 68/68. The temporary dual-write oracle/scaffolding has been removed. |
| 7 | Hopper directive | `docs/hopper.md` | **Complete 2026-08-08.** The headline feature. `hopper(<ref>, n:)` builtin → read-only view → editable-in-place (filter-not-merge over the full backing note, so save can't clobber) → boundary protection → insert-after/recycle-advance. Window is editor-authoritative (frozen while checking, advances locally at save — no store round-trip) and note writes are local-first (`pushSavedLines`, no read-your-own-write via the Firestore echo). `branch(id:)` extends it to child sub-notes. Broken references render a clean `(invalid note)`. Green: web tsc + vitest + e2e `HopperFlow`; Android unit + instrumentation 70/70 incl. `HopperFlowTest` (root + child). |

## Dependencies

Hard dependencies (must land before):

- Phase 4 requires Phase 2 (schema + scalar→list coercion makes `{view(note(id: ...))}` work without explicit list wrapping).
- Phase 4 requires Phase 3 (line ids become user-visible in directive source; the audit must verify the underlying invariant first).
- Phase 5 requires Phase 4 (the `link` directive takes `note(id: ...)`; `view`'s label-click uses the navigation primitive).
- Phase 7 requires Phases 1, 2, 3, 4, 5, and 6 — every prior phase contributes a piece.

Independent of each other (could run in parallel if capacity allows):

- Phase 1 is independent of every other phase.
- Phase 3 is independent of Phase 2 (the audit doesn't touch the DSL); they can run concurrently.
- Phase 6 is independent of the DSL chain (Phases 2–5) but is required for Phase 7's boundary checks.

The critical path to hopper runs: max(Phase 2, Phase 3) → Phase 4 → Phase 5 → Phase 7, with Phases 1 and 6 needing to land by Phase 7 but not constraining the DSL chain.

## Cross-cutting themes

Several principles thread through multiple phases:

- **Directives are raw** (memory: `project_directives_are_raw`). Ids appear in directive source as raw ids; the editor never substitutes resolved labels for the underlying directive text. Threads through phases 4, 5, 7.
- **Scalar→list coercion** (memory: `project_dsl_scalar_to_list_coercion`). Auto-promote scalars to single-element lists at list-accepting parameters. Introduced in phase 2; relied on by phases 4, 5, 7.
- **Label from referenced line's text.** Established convention (alarms today; hopper labels, link directive, view header). The referenced note's first line provides the label automatically — no separate label authoring. Threads through phases 5, 7.
- **Line-id stability** (CLAUDE.md "Line identity invariant"; memory `project_line_identity_redesign`). Each editor line carries either a real Firestore doc id or a fresh-allocation sentinel; ids are never recovered by content match; sentinels are never aliased to existing siblings. Existing invariant — verified and runtime-asserted in phase 3; relied on by phases 4, 6, 7.
- **Subtree as a unit.** Operations on lines with children operate on the whole subtree. Already present (parent-checked-slurps-children); extended in phase 1 (recycle), formalized in phase 6 (subtree-as-pointer makes it first-class), enforced in phase 7 (boundary checks).
- **Cross-platform parity** (`docs/cross-platform-parity.md`). Every phase ships on both web and Android. Phase 2 closes the current gap and adds the conformance harness that keeps it closed for everything after.
- **Architectural fix over patch.** Each phase that touches a foundation (2's schema infrastructure, 3's runtime assertions, 6's hierarchy) chooses the structural answer rather than a per-feature workaround. Upfront cost is higher; ongoing patch surface area is smaller.

## What's explicitly out of scope

Deferred from this sequence by design decision during the conversation that produced it:

- **Delete-doesn't-slurp-children gap.** A *semantic* gap, not a data-corruption bug: deleting a parent line today **promotes** its children (they reparent up to the root on save) rather than taking them with it — verified by `NonLeafDeleteBehaviorTest`, no Firestore orphans result. Deferred. It dissolves as a free consequence of phase 6 (subtree pointers make slurp-on-delete a one-liner, and the editor can then tell slurp from promote by the operation). A data-layer-only "fix" is a trap — it would force slurp on every parent delete and silently break promotion — so deferring to phase 6 is the right call.
- **Picker UI for note id input.** The copy-reference action in phase 4 covers the authoring need at a fraction of the cost. Revisit only if a real workflow demands it.
- **Random / weighted item selection in hoppers.** Initially considered; resists the "minimal new UI; lean on flexibility" principle. Deferred indefinitely.
- **`where`-clause / query-style filter directive.** Slippery slope toward a query language. Deferred until concrete needs accumulate.
- **Round-trip indent-whitespace preservation.** Copy-out emits one tab per depth; the source's exact whitespace is not preserved. Deferred unless a paste-back-to-original-format workflow emerges.
- **Bullet / checkbox prefix extraction from line text.** The same "structure not in text" argument as tabs applies to bullet and checkbox prefixes. Deferred. If pursued, naturally lands after phase 6.
- **Structural `first(children-of(<id>))` primitive.** The existing `first` builtin operates on lists; a children-walking primitive isn't planned because hopper's actionable-filter is the only motivating use case, and that's covered by `hopper` directly.

## Sequencing notes

- **Phase 1 can start today.** No DSL or hierarchy dependencies.
- **Phase 2 is the largest individual phase by scope.** Audit + schema infrastructure + missing-builtin port + conformance harness. Don't underestimate it.
- **Phase 3 has hidden surface area.** "Audit every line-mutation path" is broad; subtle id-handling gaps may not surface during a quick pass. Don't undersize. Plan for fix work as part of the same phase, not as a follow-up.
- **Phase 6 was the riskiest — landed 2026-08-06 (retrospective).** The original "one-shot storage migration" framing was a misread: the storage layer was already hierarchical (`NoteBranch.parentId`/`children` are correct on disk), so there was **no schema change and no data migration** — it was an editor-layer refactor moving depth out of `LineState.text` tabs into a structural `parentBranchId`. The concentrated risk was the single file `planSave` (any path still parsing tabs after the switchover would silently corrupt parent assignment); the breadth risk was ~27 reader + 10 writer sites across both platforms. It was de-risked via dual-write → oracle (a temporary consistency check, since removed) → atomic reader flip, driven by the pre-implementation audit (`docs/archive/hierarchical-storage-audit.md`). Approach worth reusing for any future foundation-level flip.
- **Each phase has its own test plan.** No shared end-to-end suite covers the whole sequence; phase 7's tests validate hopper-specific behavior, but the underlying primitives are validated within their own phases. A misalignment between a primitive and what hopper needs surfaces during phase 7 implementation; treat that as a defect in the responsible primitive's phase, not a hopper problem.
- **Don't bundle phases.** Each is independently valuable and reviewable. Bundling makes diffs unreadable and slows everything down. The user has explicitly preferred separate landings for this reason.

## Living document

This roadmap reflects design as of writing. If a phase's plan changes during implementation (normal), update this doc — especially the Dependencies and Cross-cutting themes sections, since those are what future phases consult to stay aligned. The phase docs themselves are the source of truth for their phase's scope and approach; this doc only weaves them together.
