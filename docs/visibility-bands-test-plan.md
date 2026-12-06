# Visibility bands — test plan (from the 2026-12 audit)

Replaces the per-scenario manual checklists (`visibility-bands-manual-verification.md`, `band-collapse-manual-verification.md`) with layered tests per [verification strategy](verification-strategy.md). Check ids (`vb 1.1`, `bc 2.1`, `as 1.4`) refer to the audit's checklist.

## Audit findings (2026-12-06)

- Android instrumented sources did not compile: `TaskAttentionFlowTest.kt` used the removed `EditorState.showFuture/showHidden`.
- 7 of 25 Playwright specs failed, all stale against the band-collapse UI: `ShowCompletedToggle`, `RowAlignmentFlow`, `CancelledTaskFlow` (Show completed test), `TaskAttention` ×2 (Show/Hide reveal), `LiveRecurrence` ×2 (advance on check instead of save).
- Stale-but-passing: `useWallClockDeadline` / `awaitWallClockDeadline` (dead code) and their tests assert the old roll-at-deadline model; Android `ShowCompletedToggleTest`, `EmbeddedShowCompletedCollapseTest` (removed menu item), `RecurrenceReconcileFlowTest` (history outside the atomic save batch).
- Changed-line unit coverage: web 68/1104 uncovered; Android 487/979 uncovered (`TaskAttentionDisplay.kt` 0/128).
- Android "Unrecognized prominence" diagnostic lacked the quotes the web string has.

## Work list

### 1. Repair broken and stale suites — done (`9d0e8ad`)
- [x] Android instrumented sources compile; `TaskAttentionFlowTest` rewritten for band collapse.
- [x] Stale Playwright specs rewritten: `BandCollapse` (replaces `ShowCompletedToggle`), `TaskAttention` (live arrival, no write), `RecurrenceSave` (replaces `LiveRecurrence`), `CancelledTaskFlow`, `RowAlignmentFlow`.
- [x] Stale Android flows rewritten: `CollapseCompletedMenuTest`, `EmbeddedCollapseCompletedTest`, `CancelledTaskFlowTest`, `RecurrenceSaveFlowTest` (replaces `RecurrenceReconcileFlowTest`).
- [x] Dead wall-clock deadline helpers and their tests removed.
- [x] Found by the new `RecurrenceSave` e2e: the newest-first history read failed on the emulator ("descending key scans"); `LineHistoryRepository` now orders by `anchorMs` on both platforms.

### 2. Unit tests (both platforms) — done (`50f908c`)
- [x] `wholeNoteSave` / `WholeNoteSaveTest`: stamps + band order + advance + cascade on full notes; before-save invariants and the unchecked round trip.
- [x] Due-curve edge cases; arrival catch-up with `savedAt`.
- [x] Exact diagnostic strings; Android prominence message now quotes values like web.
- [x] Move up past a collapsed HIDDEN group.
- [x] Reversal writes `.reactivated_at`; recheck-before-save is a no-op.
- [x] Ghost rows: child groups first, no branch id (web component test).
- [x] Display-settings usage recording; Android account switch; Android pending-write refusal.

### 3. End-to-end — done except where noted (`9d0e8ad`, `f36bbb5`)
- [x] Band menu defaults, chevron overrides, clean note / no undo, reload persistence, sticky expansion through edit/save/reopen, embed context (`BandCollapse`).
- [x] Recurring complete → save → ghost → reversal (`RecurrenceSave`, web; `RecurrenceSaveFlowTest`, Android data path).
- [x] Live arrival without a write (`TaskAttention`).
- [x] Directive editor error selectable without closing (`DirectiveErrorSelection`).
- [x] Account stats recount against the emulator (`AccountStats`).
- [ ] Not automated: two-session sync of band toggles (anonymous e2e sessions are different users); legacy `showCompleted=false` note opening collapsed (unit-covered); gutter click/drag beside chevrons and ghosts; Android UI for ghosts, focus snap on collapse, lifecycle catch-up, account stats screen.

### 4. Manual, once
The checklist artifact holds only these: visual results, the not-automated items above, cross-platform agreement, and Firebase console setup.

## Fixed along the way

- **Endless recomposition with an out-of-band-order embedded/hopper note (Android)** — `a630845`. The view-session external-change sync compared store vs session text and reloaded on any difference, keyed on `savedBaseline`; the live band partition reorders the session (and its baseline) for display, so a backing note stored out of band order reloaded and re-sorted every frame. Surfaced as `ComposeNotIdleException` across the instrumented suite once it compiled again. Both platforms now compare via `CompletedLineUtils.sameInBandOrder`.
- **History read on the emulator** — `9d0e8ad`. `orderBy(__name__, desc)` is rejected by the Firestore emulator; history pages order by `anchorMs`.

## Instrumented suite status (2026-12-06, after `a630845`)

69/79 pass. The 10 failures also fail at the branch base `c40b750`, so they predate this branch: duplicate-title assertions (`OpenNoteFromListTest`, `EmbeddedNotePasteUndoFlowTest`, `ViewDirectiveLocalCreatePropagationTest`), edits/pastes never appearing (`EditExistingLineFlowTest`, `IndentEnterUnindentSaveFlowTest`, `PasteUndoFlowTest`, `ConsecutiveSavesNoOrphansFlowTest`), and `FlattenGuardAbortException` in structural save tests (`EditorPipelineSaveTest`, `NonLeafDeleteBehaviorTest`, `StructuralChangesTest`).
