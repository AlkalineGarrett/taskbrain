# Visibility bands — test plan (from the 2026-12 audit)

Replaces the per-scenario manual checklists (`visibility-bands-manual-verification.md`, `band-collapse-manual-verification.md`) with layered tests per [verification strategy](verification-strategy.md). Check ids (`vb 1.1`, `bc 2.1`, `as 1.4`) refer to the audit's checklist.

## Audit findings (2026-12-06)

- Android instrumented sources did not compile: `TaskAttentionFlowTest.kt` used the removed `EditorState.showFuture/showHidden`.
- 7 of 25 Playwright specs failed, all stale against the band-collapse UI: `ShowCompletedToggle`, `RowAlignmentFlow`, `CancelledTaskFlow` (Show completed test), `TaskAttention` ×2 (Show/Hide reveal), `LiveRecurrence` ×2 (advance on check instead of save).
- Stale-but-passing: `useWallClockDeadline` / `awaitWallClockDeadline` (dead code) and their tests assert the old roll-at-deadline model; Android `ShowCompletedToggleTest`, `EmbeddedShowCompletedCollapseTest` (removed menu item), `RecurrenceReconcileFlowTest` (history outside the atomic save batch).
- Changed-line unit coverage: web 68/1104 uncovered; Android 487/979 uncovered (`TaskAttentionDisplay.kt` 0/128).
- Android "Unrecognized prominence" diagnostic lacked the quotes the web string has.

## Work list

### 1. Repair broken and stale suites
- [ ] Android instrumented sources compile; `TaskAttentionFlowTest` rewritten for band collapse.
- [ ] Rewrite stale Playwright specs for the current UI (band menu, chevrons, save-time recurrence).
- [ ] Rewrite or remove stale Android instrumented flows (`ShowCompletedToggleTest`, `EmbeddedShowCompletedCollapseTest`, `RecurrenceReconcileFlowTest`).
- [ ] Remove dead wall-clock deadline helpers and their tests.

### 2. Unit tests (both platforms)
- [ ] Whole-note save (`prepareForSave`): stamps + band order together for the band, nested, spacer, edit-test and save-only fixtures (vb 1.1, 1.5, 1.7, 3.1, 4.11, 4.13, 5.1, 5.7).
- [ ] Before-save invariants after checkbox toggles: only glyph changes, no history, no reorder (vb 5.3); recheck-then-save is a no-op (vb 7.2).
- [ ] Due curve gaps: date-only due equals midnight datetime (vb 2.3), future start beats today's due (vb 2.4), escalation reveal before a same-day due (vb 2.6).
- [ ] Diagnostic strings, exact text, both platforms (vb 2.8, 2.9); fix Android quoting.
- [ ] Move up past a collapsed HIDDEN group swaps with the group (vb 4.2).
- [ ] Reversal writes `.reactivated_at` (vb 7.7); catch-up with `savedAt` (vb 8.11).
- [ ] Ghost grouping deepest-first; ghosts carry no branch id text (vb 9.2, 9.3).
- [ ] Display settings write/read usage recording (bc 8.5).
- [ ] Android mirrors of web-only tests: newly hidden/unhidden order, child-local sort, collapse focus snap, account-switch isolation, pending-write refusal, uid-scoped listener.

### 3. End-to-end (Playwright; Android instrumented where the wiring differs)
- [ ] Band menu defaults and parent chevron overrides (vb 3.4–3.11); toggles don't dirty the note or enter undo (vb 3.12–3.13).
- [ ] Collapse persistence across save, reopen and reload (bc 1.x).
- [ ] Embedded context: override inside an embed persists in N and is independent in A (bc 3.3).
- [ ] Recurring complete → save → ghost with historical glyph; reversal restores previous ghost (vb 5.9, 7.5).
- [ ] Live arrival from FUTURE to ACTIVE without a write (vb 8.1, 8.4).
- [ ] Directive editor error stays selectable without closing (vb 4.9).
- [ ] Account stats recalculation against the emulator (as 1.4).

### 4. Manual, once
Color and dimming, chevron placement, gutter alignment visuals, cross-platform agreement, Firebase console setup (as 0.x). Track in the checklist artifact, reduced to these.
