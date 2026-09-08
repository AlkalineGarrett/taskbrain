# Refactoring Backlog

Master list of code-quality issues identified in the codebase audit (2026-04-26). Work top-to-bottom; check items off as they land. Each entry cites file paths so the work can be picked up without re-discovering context.

## High severity

- [x] **1. `web/src/screens/NoteEditorScreen.tsx` — 660-line screen mixing concerns.** _(done; 693 → 258 lines)_
  Extracted 9 hooks under `web/src/hooks/`: `useNoteDeletion`, `useTabSync`, `useDirectiveMutations`, `useCompletedLineDisplay`, `useActiveEditorSession`, `useUnifiedUndo`, `useSaveCoordinator`, `useGlobalKeyboardShortcuts`, `useGutterRouting`. Screen body is now hook composition + JSX. All 1536 web tests pass.

- [x] **2. `app/src/main/java/org/alkaline/taskbrain/ui/currentnote/CurrentNoteScreen.kt` — 1316-line composable.** _(done; 1316 → 1068 total lines, main `CurrentNoteScreen` body 803 → ~530 lines)_
  Extracted 6 helpers under `ui/currentnote/`: `AlarmDialogState`, `DisplayedNoteIdState`, `EditorContentState`, `DirectiveResultsState`, `UnifiedUndoState`, `NoteEditorBody`. Added `EditorState.initFromNoteLines(List<NoteLine>, …)` overload to consolidate 6 inline-mapped call sites (screen, InlineEditSession ×2, DirectiveAwareLineInput ×2). Fixed a preexisting recurring no-op write to `controller.hiddenIndices` by wrapping in `SideEffect`. Two unit-test files for `AlarmDialogState` and the unified-undo context-id helpers.

- [x] **3. `app/src/main/java/org/alkaline/taskbrain/ui/currentnote/ime/DirectiveAwareLineInput.kt` — 1502 lines mixing composition, custom drawing, text measurement, and IME coordination.** _(done; 1497 → 292 lines for the main composable)_
  Extracted 6 sibling files in the same `ime/` package: `DirectiveStyles.kt` (14), `DirectiveCursorMapping.kt` (59), `DirectiveOverlayText.kt` (310), `ViewDirectiveContent.kt` (299), `InlineNoteEditor.kt` (333), `ButtonDirective.kt` (126). Cross-file consolidation: `mapSourceToDisplayCursor` / `mapDisplayToSourceCursor` were dupes of `mapSourceToDisplayOffset` (in `dsl/directives/DirectiveSegment.kt`) and a private `mapDisplayToSourceOffset` in `gestures/EditorGestureHandler.kt`; promoted both directions to canonical `DirectiveSegment.kt` and removed duplicates. Simplify pass also fixed: a real memory leak (`viewLineLayouts`/`viewGutterStates` now cleaned up via `DisposableEffect`), pre-computed directive geometry once per layout (was called twice per render in draw + tap-target loops), dropped an unused `focusRequester.requestFocus()` block on an unattached requester, deleted dead `renderContentWithDirectives`, removed unused `hostView`/`focusRequester`/`displayContent` params, collapsed single-vs-multi note branches, tightened `internal` constants to `private` where single-file. Added `CursorMappingTest.kt` (13 cases) for the cursor-mapping helpers.

- [x] **4. Cross-platform `EditorController` duplication (Android 1263 / web 929 lines).** _(done; chose option (a) — document parity + small port, not the EditOperation refactor)_
  The two implementations are already heavily mirrored: ~30 of ~40 methods are signature-identical or trivially equivalent. Investigation showed only a small set of intentional divergences (clipboard wiring, alarm undo hooks, IME plumbing helpers, `moveSelectionTo` mouse-drag, signature differences on `cut`/`copy`). The previously-suspected paste-undo divergence was a false positive — both platforms call `commitPendingUndoState` with no `beginEditingLine` after paste, identical behavior. Wrote `docs/editor-controller-parity.md` with a method-by-method table and a "documented divergences" section so future cross-platform changes can audit against it. Ported the web `findVisibleNeighbor(fromIndex, direction)` helper to Android `EditorController` and replaced the two inline `while (target ... in hiddenIndices)` walks in `deleteBackward`/`deleteForward`. Also deleted two dead public methods (`recordCommand`, `commitAfterCommand`) that were thin pass-throughs to `undoManager` with no external callers — aligns Android's surface with web's. Android tests pass; net diff was 18 insertions / 25 deletions on `EditorController.kt` plus the new doc. The heavier `EditOperation`-class refactor was deferred — two languages can't share code, so it would create parallel class trees in Kotlin and TS that still need hand-mirroring; the parity doc gives the same auditing benefit at much lower cost.

## Medium severity

- [x] **5. `app/src/main/java/org/alkaline/taskbrain/ui/currentnote/components/AlarmConfigDialog.kt` — 810 lines, 12 state vars in the composable, mode-dependent active state, inline validation.** _(done; 810 → 386 for the dialog, three new sibling files totalling 557 more lines for a coherent split)_
  Extracted to `AlarmConfigState.kt` (201) + `AlarmStageRow.kt` (243) + `AlarmStatusButtons.kt` (113). The state holder collapses 8 `mutableStateOf` vars into one class with `private set` fields and active-mode helpers (`setActiveDueTime`, `updateActiveStage`, `setCrossPropChecked`, `crossPropLabelRes`); `dispatchSave` consolidates the inline 4-arm save `when`. Skipped: a sealed `AlarmEditState` (would lose mode-toggle state preservation) and "move SaveState into ViewModel" (would change the public dialog API and is outside the file's scope). All tests pass.

- [x] **6. `web/src/components/EditorLine.tsx` — 683 lines; selection-rect math, ResizeObserver, DOM queries, and drag handlers entangled.** _(done; 679 → 245 lines)_
  Extracted 4 hooks under `web/src/hooks/`: `useSelectionRects` (111), `useTextareaAutoResize` (30), `useEditorLineKeyboard` (301), `useEditorLineMouse` (125). Simplify pass also added a `findVisibleNeighbor(fromIndex, direction)` method to `EditorController` and replaced 8 inline `while (target ≥ 0 && hiddenIndices.has(target)) target--/++` walks (6 in the new keyboard hook, 2 pre-existing in `deleteBackward`/`deleteForward`); moved `composingRef` into the keyboard hook; updated the test to import `shouldSyncCursorForKey` from `@/hooks/useEditorLineKeyboard` and dropped the EditorLine.tsx re-export. All 1596 web tests pass.

- [x] **7. `EditorController.kt` `updateLineContent` — ~77-line method with deep conditional state updates.** _(done; Android 77 → 25-line public body, web 52 → 19-line public body)_
  Extract-method pass on both platforms, kept signature-compatible. Three new private helpers per `docs/editor-controller-parity.md`:
  - `splitLineOnNewline(lineIndex, line, newContent)` — entire newline-insertion branch (prepareForStructuralChange → splitNoteIds → updateContent → createNewLineWithPrefix → continueAfterStructuralChange).
  - `applyContent(line, newContent, contentCursor)` — prefix-conversion-or-plain update; the `updateFull` vs `updateContent` choice based on `convertSourcePrefix`.
  - `stampNoteIdSentinelIfNeeded(lineIndex, line)` — Android-only TYPED sentinel stamp for the rotation/ON_STOP-before-Enter case; web has no equivalent lifecycle event so the helper is absent there. Documented as divergence #7 in the parity doc.
  Behavior is line-for-line preserved; the existing public-API tests (Android `EditorControllerTest`/`NoteIdPropagationTest`/`InlineEditSessionTest` and the 12 `convertSourcePrefix`-shaped cases in `web/src/__tests__/editor/EditorController.test.ts`) cover all three branches and pass on both platforms. Simplify pass surfaced no actionable findings; two pre-existing observations were filed as items #14 and #15 below.

## Lower severity

- [~] **8. `EditorState` (Android 850 / web 523 lines) — 40+ mutator helpers; invariants hard to track.** _(cancelled 2026-04-26)_
  Audit found the proposed direction ("push toward immutable `LineOperation` results; make `EditorState` more of a query object") is incompatible with the documented stable-reference invariant in CLAUDE.md. The React side relies on `editorState.lines` being a stable reference and `LineState` mutating in place; wrapping mutations in returned operations would either be boilerplate-without-behavior-benefit, or require rebuilding `lines` on every edit (which would defeat the invariant). The mutators are already orchestrated coherently through `EditorController` with proper undo boundaries. No concrete pain is driving this; deferred indefinitely.

- [x] **9. `Parser.kt` (718) / `Parser.ts` (511) — monolithic with 20+ private helpers, no phase separation.** _(done; main Parser body Android 718 → 385, web 511 → 377)_
  Split into three sibling files per platform: `TokenStream` (cursor mgmt), `PatternParser` (pattern grammar), and `ParseException` (extracted from Parser). `Parser` retains directive/statement/expression/primary plus the special-form helpers and now holds a `TokenStream` and a `PatternParser`.
  - Android: `dsl/language/{TokenStream.kt 56, PatternParser.kt 136, ParseException.kt 9}` (Parser.kt 385).
  - Web: `dsl/language/{TokenStream.ts 66, PatternParser.ts 116, ParseException.ts 8}` (Parser.ts 377).
  - Diverged from the original "TokenStream → ExpressionParser → StatementParser" sketch: statement and expression parsing recurse through each other (statements parse expressions; deferred-block expressions like `{stmt; stmt}` parse statements), so a hard class boundary between them would have created circular references with no clarity gain. Pattern grammar is genuinely self-contained and split cleanly.
  - TokenStream API is `match/check/checkNext/advance/peek/previous/consume/isAtEnd` plus a single `peekAt(offset)` lookahead helper (replaces a leakier `cursor`/`tokenAt`/`length` trio surfaced during the simplify pass). `MULTI_ARG_LAMBDA_MAX_LOOKAHEAD = 20` is now a named constant on each platform.
  - Web `Parser` no longer re-exports `ParseException`; web `index.ts` and `Parser.test.ts` import `ParseException` from `./ParseException` directly. Android has no module-index file; importers reach `ParseException.kt` by package.
  - Existing divergence preserved: web has `parseFlatArgCall` (for `string(...)`); Android does not.
  - All Android tests pass; all 1596 web tests pass.

- [x] **10. `DirectiveAwareLineInput.kt:145-166` — hardcoded `2.dp`, `16.dp`, `24.dp`, `32.dp`, stroke multipliers.** _(obsoleted by #3)_
  Item #3 split the file into 6 sibling files; the once-inline magic numbers now live as named `internal`/`private val` constants in `DirectiveStyles.kt` (`CursorWidth`, `ViewEditButtonSize`, `ViewEditIconSize`), `ButtonDirective.kt` (`ButtonMinHeight`, `ButtonCornerRadius`, `ButtonIconSize`), and `DirectiveOverlayText.kt` (`DirectiveBoxStyle.{strokeWidth, dashLength, gapLength, cornerRadius, padding}`, `EmptyDirectiveTapWidth`). Moving these to `Dimens.kt` (which scopes app-chrome dimensions like top-bar/status-bar) would lose the per-component grouping; remaining inline paddings (`4.dp`, `6.dp`, `8.dp`) are typical Compose layout values not worth abstracting.

- [x] **11. `NoteRepository` logging wrappers — Android `runCatching` repeats across 13+ methods.** _(done; 1018 → 996 lines for the Android repo)_
  Added a private `ioLogged(op: String, block: suspend CoroutineScope.() -> T): Result<T>` helper consolidating the `runCatching { withContext(Dispatchers.IO) {...} }.onFailure { Log.e(TAG, "Error <verb>", it) }` triad and migrated 13 sites. Two large bodies (`saveNote`, `createMultiLineNote`) use a labeled lambda (`body@{ ... return@body x }`) to keep their existing early-exit shape; the rest were rewritten to expression form. Removed an unused `descendantsByRoot` derivation surfaced during the rewrite. The original premise — "web's `logged()` swallows errors silently" — was inaccurate; the web helper already rethrows. Both platforms now log the same `<op> failed` shape. All Android tests pass.

- [x] **13. Source-space char-index resolver duplication (web).** _(done)_ Surfaced during item #6 simplify pass.
  Extracted `getSourceCharOffsetInLine(overlay, directive, textarea, resolveSegments, fallback, x, y)` in `web/src/editor/TextMeasure.ts` — both `useEditorLineMouse.getSourceCharIndex` (per-line) and `hitTestLineFromPoint` (across-lines) now route through it. `getCharOffsetHidingTextarea`/`getCharOffsetFromPoint` are no longer called outside `TextMeasure.ts`. The chip-line path uses a lazy `resolveSegments` thunk so segments are only computed when the directive content is actually hit. `hitTestLineFromPoint` and `positionDropCursorFromPoint` accept an optional `getSegments(lineIndex) => DirectiveSegment[] | null` resolver, and `useEditorInteractions` threads it through — opens the door for view editors / main editor to opt into source-space drag-selection on chip lines (correctness work tracked separately, requires plumbing directive results into the hook callers). All 1596 web tests pass.

- [x] **14. `splitLineOnNewline` ↔ `splitLine` scaffolding duplication (both platforms).** _(done; small extraction)_
  Extracted a private `splitLineByContent(lineIndex, line, beforeContent, afterContent, preserveCheckedAfter)` helper that owns the shared mechanics (`splitNoteIds` + `updateContent` first half + `createNewLineWithPrefix`). Both `splitLineOnNewline` and the cursor≥prefix branch of `splitLine` route through it; the cursor-within-prefix branch of `splitLine` stays inline since it's a text-level split with no prefix continuation. Documented in the parity doc.

- [x] **15. `convertSourcePrefix` runs on no-op IME syncs (both platforms).** _(done)_
  Replaced the `if (contentChanged) clearSelection() … if (contentChanged) markContentChanged()` shape with an early-return when `line.content === newContent`. The no-op path now does only `line.updateContent(...)` + `notifyChange()` — skipping prefix conversion, sentinel stamp (Android), selection clear, and `markContentChanged`. Same observable behavior, less per-keystroke work.

- [x] **12. Time-picker dialog + time formatting duplication.** _(done)_
  - Extracted `ui/components/TimePickerDialog.kt` (`TimePickerDialog(initialHour, initialMinute, is24Hour, onConfirm(hour, minute), onDismiss)`); both `DateTimePicker.kt` and `AlarmStageRow.StageTimePicker` now call it.
  - Added `util/DateTimeUtils.kt` top-level `formatTimeOfDay(context, Date)` and `formatTimeOfDay(context, hour, minute)` helpers; `AlarmStageRow.kt`, `DateTimePicker.kt`, and `service/AlarmUtils.kt` now use them.
  - Promoted `MINUTE_MS`/`HOUR_MS` to top-level `const` in `util/DateTimeUtils.kt`. `AlarmStageRow.kt` imports them; `RelativeUnit` (`RecurrenceConfigSection.kt`) and `AlarmUtils.calculateSnoozeEndTime` adopt them too. Other inline `60 * 1000L` sites (`ScheduleAlarmReceiver`, `ScheduleWorker`, `Alarm`, `EditSessionManager`, `CacheLogger`) deferred.

## High severity (added 2026-05-25)

- [x] **16. Note schema rename — `Note` → three coherent types.**
  - **Target schema**: [`docs/note-types.md`](note-types.md) (authoritative reference for the three-type model and identity convention)
  - **Execution plan**: [`docs/archive/note-types-migration-plan.md`](archive/note-types-migration-plan.md) (file inventory, non-mechanical spots, verification checklists, commit boundaries, executor's lessons from Landings 1a / 1b / 2)
  - **Triggered by**: 581c5a1 content-drop post-mortem
  - **Status**: All landings done. Landings 3 (docs) and 1a (mechanical renames) done 2026-05-25; Landing 1b (architectural — new user-facing `Note` type) done 2026-05-26; Landing 2 (auxiliaries: `InlineEditSession.savedBaseline`, `saveNote`, `SaveResult.createdBranchIds`, etc.) done 2026-05-26. **The 581c5a1 conflation is now structurally impossible** — `NoteBranch` (raw, first-line-only) and `Note` (reconstructed, joined-text + lines) are distinct types; mixing them is a compile error rather than a silent semantic bug. Unit + compile tests green on both platforms after Landing 2 (1920 web unit + 2955 Android unit). Instrumentation + e2e to be run pre-merge.

## Lower severity (added 2026-08-02)

- [x] **17. Inline directive-edit row gated by a raw line index against an id-based key.** _(done 2026-08-02)_ Surfaced by the `/simplify` altitude pass. Investigation found directive keys are *already* id-based (`DirectiveFinder.directiveKey(lineId, startOffset)` → `"lineId:startOffset"`, documented "Must never be line-index-based") on both platforms — so this was not a DSL refactor but a single stale gate: `InlineNoteEditor.kt` tested `expandedDirectiveKey?.startsWith("$index:")`, which never matches an id-based key, so the inline `DirectiveEditRow` never rendered. Fixed to `startsWith("${lineState.effectiveId}:")`. The `confirmDirective(index, …)` index is fresh (the row is `key(tempId)`-keyed, so it recomposes with the current index) and re-derives `line.effectiveId` internally, so it stays correct. **Re-enables a previously-dead inline path — needs device verification** (tap a directive chip inside an embedded `{view}` note → the edit row should appear and confirm/refresh should apply). Web renders inline directive editing per-line via `DirectiveLineContent`/`DirectiveEditRow` (already id-based), so no web change.

- [ ] **18. Migrate the Android editor line list from `Column` + `verticalScroll` to `LazyColumn`.** _(deferred 2026-08-11 — large, own project)_
  **Why:** the editor renders every line in a `Column` inside `verticalScroll` (`NoteTextField.kt` → `HangingIndentEditor.kt`), so scroll position is a raw pixel offset with no notion of *which line* is on screen. That makes it impossible to keep the reading position stable when content height changes (toggling show-completed adds/removes many lines): the pixel offset now points at different content. The current mitigation in `HangingIndentEditor` (pre-toggle top-anchor capture + a bounded `snapshotFlow` re-pin loop, added alongside the show-completed scroll-jump fix) lands the position correctly but has small residual jumps during the multi-frame re-measure — a plain scroll can only correct *after* the reflow, always ≥1 frame late. `LazyColumn` anchors natively on the first visible item's key (content above the viewport can grow/shrink with zero jump) and, as a bonus, only composes visible lines (big win on long notes; today all N lines measure every layout pass).
  **Why it's a project, not a patch:** the editor assumes *every* line is always composed. `LazyColumn` breaks that for: cross-line selection rendering (needs positions of possibly-off-screen lines), the id-keyed `LineLayoutCache` (off-screen lines never populate it), per-line `FocusRequester`s / IME (focusing an off-screen line needs a scroll-into-existence first), and drag-select / hanging-indent gesture math. Migrating means reworking selection, the layout cache, focus, and gestures — the editor's most fragile subsystems — with real regression risk to core editing. Needs its own testing pass. See the show-completed anchoring code + comments in `HangingIndentEditor.kt` for the interim approach this would replace.

- [ ] **19. Extract a `switchToNote(id, …)` primitive in Android `CurrentNoteScreen.kt`.** _(surfaced 2026-08-20 by the `/simplify` "+ New note" review)_
  The "leave the current note, land on another" choreography — `pushSwitchToHistory(id)` → `persistDirtyEditorBeforeSwitch()` → set `pendingScrollTargetLineId` → set `displayedNoteId = id` — is hand-rolled at 3+ forward-switch sites (tab click ~617, link nav ~735, the new "+ New note" handler ~673) plus a back-handler variant that *pops* history instead of pushing. The sites already drift on ordering (the new-note handler runs `persist` before its async `createNote` callback and `pushSwitchToHistory` after, unlike the tab-click order) — exactly the kind of divergence a single funnel prevents. Extract `fun switchToNote(id: String, pushHistory: Boolean = true, scrollTarget: String? = null)` and route the three forward-switch sites through it; leave the back-handler (pop) and the `closeTab`/`delete` `SwitchTo` arms (bare `displayedNoteId =`, no history/persist) as-is — don't over-generalize. Web has partial extraction (`useNavigateToNote`), so this also closes a small cross-platform-parity gap. Deferred from the button change because it touches pre-existing switch sites.

## Editor / directive backlog (added 2026-09-08)

Surfaced across the Phase-6 work and its `/simplify` passes, plus the standing editor task list. Terse where the driving context is a one-line observation — expand at pickup.

- [ ] **20. Deeper altitude for directive-ops resolution + note→editor routing.** _(surfaced by a `/simplify` altitude pass)_
  The directive-operation resolution path and the note→editor routing choreography were both flagged as sitting a layer too shallow — special cases layered on shared infrastructure rather than one seam. Companion to backlog #19 (`switchToNote` primitive) on the routing side. Needs a scoping pass before it's actionable; recorded so the altitude finding isn't lost.

- [ ] **21. Web: keep directive chips collapsed while editing (Android parity).** _(cross-platform non-parity)_
  Web expands directive chips to their source form while the line is being edited; Android keeps them collapsed. Pick the intended behavior (Android's is the reference) and close the gap, or document it in `docs/cross-platform-non-parity.md` if intentional.

- [ ] **22. Web: share directive segments across `useSelectionRects` + `useCaretRect`.** _(duplicate computation)_
  Both hooks independently recompute the line's directive segments. Compute once and thread the result through, or lift to a shared memo — same class of dedup as backlog #13/#31-region work.

- [ ] **23. Android: drop the text cursor for view-directive + button-directive lines.** _(UX)_
  A `{view}` / button-directive line still shows a text caret on Android, inviting edits into a non-text row. Web already suppresses it. Parity + correctness.

- [ ] **24. Android: selection handle can't be dragged when it's over a checkbox.** _(gesture conflict)_
  The gutter checkbox tap target swallows the drag, so a selection handle parked over a checkbox can't be moved. Needs the gesture-priority fix in the editor gesture handler.

- [ ] **25. Web: preserve gutter drag direction for `CompletedPlaceholderRow`.** _(gutter drag)_
  Dragging across the collapsed-completed placeholder row loses the drag direction, so the gutter selection resolves the wrong way. Thread the direction through the placeholder row's gutter handling.

- [ ] **26. Strip the `[cbx]` debug logging (web-only).** _(instrumentation; blocked on B2)_
  `web/src/editor/EditorController.ts` (`toggleCheckboxOnLine`, `cascadeOverGovernedDescendants`, the id-resolution `console.warn`) and `web/src/components/EditorLine.tsx` (`handleGutterClick`) carry `[cbx]` `console.log`/`console.warn` scaffolding — a cross-platform divergence (Android has none) flagged by all four `/simplify` agents. **Deliberately retained** to trap the intermittent B2 checkbox-routing bug (tapping one box toggles a sibling); remove once B2 is caught or ruled out. Removing them also lets `EditorLine.tsx`'s `handleGutterClick` `useCallback` drop the `line.parentBranchId` + `lineIndex` deps added only to feed the log.

> **Duplicate note:** the task-list item "Android: typing lag on large notes — virtualize the non-lazy editor" is the same work as **backlog #18** (Column+verticalScroll → LazyColumn). Track it there, not as a new item.

---

## Notes

- Items #5 and #2 both touch alarm/note UI; doing #5 first is independent and lower-risk.
- After completing each item, mark the checkbox here and note the resulting line counts in the commit message.
