# Refactoring Backlog

Pending code-quality and editor work. Preserve item numbers for cross-references. Completed and cancelled work is in `docs/archive/completed-refactoring.md`.

## Lower severity

- [ ] **18. Migrate the Android editor line list from `Column` + `verticalScroll` to `LazyColumn`.** _(deferred; substantial scope)_
  **Why:** the editor renders every line in a `Column` inside `verticalScroll` (`NoteTextField.kt` → `HangingIndentEditor.kt`), so scroll position is a raw pixel offset with no notion of *which line* is on screen. That makes it impossible to keep the reading position stable when content height changes (toggling show-completed adds/removes many lines): the pixel offset now points at different content. The current mitigation in `HangingIndentEditor` (pre-toggle top-anchor capture + a bounded `snapshotFlow` re-pin loop) lands the position correctly but has small residual jumps during the multi-frame re-measure — a plain scroll can only correct *after* the reflow, always ≥1 frame late. `LazyColumn` anchors natively on the first visible item's key (content above the viewport can grow/shrink with zero jump) and, as a bonus, only composes visible lines (big win on long notes; today all N lines measure every layout pass).
  **Why it's a project, not a patch:** the editor assumes *every* line is always composed. `LazyColumn` breaks that for: cross-line selection rendering (needs positions of possibly-off-screen lines), the id-keyed `LineLayoutCache` (off-screen lines never populate it), per-line `FocusRequester`s / IME (focusing an off-screen line needs a scroll-into-existence first), and drag-select / hanging-indent gesture math. Migrating means reworking selection, the layout cache, focus, and gestures — the editor's most fragile subsystems — with real regression risk to core editing. Needs its own testing pass. See the show-completed anchoring code + comments in `HangingIndentEditor.kt` for the interim approach this would replace.

- [ ] **19. Extract a `switchToNote(id, …)` primitive in Android `CurrentNoteScreen.kt`.** _(surfaced 2026-08-20 by the `/simplify` "+ New note" review)_
  The "leave the current note, land on another" choreography — `pushSwitchToHistory(id)` → `persistDirtyEditorBeforeSwitch()` → set `pendingScrollTargetLineId` → set `displayedNoteId = id` — is hand-rolled at 3+ forward-switch sites (tab click ~617, link nav ~735, the new "+ New note" handler ~673) plus a back-handler variant that *pops* history instead of pushing. The sites already drift on ordering (the new-note handler runs `persist` before its async `createNote` callback and `pushSwitchToHistory` after, unlike the tab-click order) — exactly the kind of divergence a single funnel prevents. Extract `fun switchToNote(id: String, pushHistory: Boolean = true, scrollTarget: String? = null)` and route the three forward-switch sites through it; leave the back-handler (pop) and the `closeTab`/`delete` `SwitchTo` arms (bare `displayedNoteId =`, no history/persist) as-is — don't over-generalize. Web has partial extraction (`useNavigateToNote`), so this also closes a small cross-platform-parity gap. Deferred from the button change because it touches pre-existing switch sites.

## Editor / directive backlog

Surfaced across the Phase-6 work and its `/simplify` passes, plus the standing editor task list. Terse where the driving context is a one-line observation — expand at pickup.

- [ ] **20. Deeper altitude for directive-ops resolution + note→editor routing.** _(surfaced by a `/simplify` altitude pass)_
  The directive-operation resolution path and the note→editor routing choreography were both flagged as sitting a layer too shallow — special cases layered on shared infrastructure rather than one seam. Companion to backlog #19 (`switchToNote` primitive) on the routing side. Needs a scoping pass before it's actionable; recorded so the altitude finding isn't lost.

- [ ] **21. Web: keep directive chips collapsed while editing (Android parity).** _(cross-platform non-parity)_
  Web expands directive chips to their source form while the line is being edited; Android keeps them collapsed. Pick the intended behavior (Android's is the reference) and close the gap, or document it in `docs/cross-platform-non-parity.md` if intentional.


- [ ] **23. Android: drop the text cursor for view-directive + button-directive lines.** _(UX)_
  A `{view}` / button-directive line still shows a text caret on Android, inviting edits into a non-text row. Web already suppresses it. Parity + correctness.

- [ ] **24. Android: selection handle can't be dragged when it's over a checkbox.** _(gesture conflict)_
  The gutter checkbox tap target swallows the drag, so a selection handle parked over a checkbox can't be moved. Needs the gesture-priority fix in the editor gesture handler.

- [ ] **25. Web: preserve gutter drag direction for `CompletedPlaceholderRow`.** _(gutter drag)_
  Dragging across the collapsed-completed placeholder row loses the drag direction, so the gutter selection resolves the wrong way. Thread the direction through the placeholder row's gutter handling.

- [ ] **26. Strip the `[cbx]` debug logging (web-only).** _(instrumentation; blocked on B2)_
  `web/src/editor/EditorController.ts` (`toggleCheckboxOnLine`, `cascadeOverGovernedDescendants`, the id-resolution `console.warn`) and `web/src/components/EditorLine.tsx` (`handleGutterClick`) carry `[cbx]` `console.log`/`console.warn` scaffolding — a cross-platform divergence (Android has none) flagged by all four `/simplify` agents. **Deliberately retained** to trap the intermittent B2 checkbox-routing bug (tapping one box toggles a sibling); remove once B2 is caught or ruled out. Removing them also lets `EditorLine.tsx`'s `handleGutterClick` `useCallback` drop the `line.parentBranchId` + `lineIndex` deps added only to feed the log.

> **Duplicate note:** the task-list item "Android: typing lag on large notes — virtualize the non-lazy editor" is the same work as **backlog #18** (Column+verticalScroll → LazyColumn). Track it there, not as a new item.

## Execution backlog

- [ ] **27. Web: time-driven execution of `refresh{...}`.** _(deferred; execution concern)_
  Initial evaluation already matches Android. Add trigger analysis and scheduled invalidation/reevaluation on web, with lifecycle cleanup and catch-up when a suspended tab resumes. Verify clock-threshold crossings with controlled time and browser execution tests. Track this in the execution layer; the shared DSL corpus only checks the initial value. See `docs/cross-platform-non-parity.md`.

## Data migration follow-up

- [ ] **28. Retire legacy band preference fields after complete seeding.** _(deferred until migration is complete; retention approved 2026-09-14)_
  Keep legacy content fields read-only while first-open migration seeds each applicable user/note context's completed default. Before removing `showCompleted` and the unused `showFuture`, `showActive`, and `showHidden` fields, verify that all applicable contexts have been seeded, including notes not yet opened. Preserve explicit side-store preferences; do not reset unseeded completed preferences. Seeding one viewer does not establish completion for other viewers of a shared note. Remove the migration fallback and legacy model/cache plumbing only after this prerequisite is met. See [band collapse settings](band-collapse-settings.md).

---

## Notes

- Move completed items to `docs/archive/completed-refactoring.md`, preserving their numbers and recording validation.
