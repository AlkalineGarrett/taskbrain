# Cross-platform non-parity (Android ↔ Web)

The canonical list of features that **intentionally** or **knowingly** diverge between the two platforms. Companion to `docs/cross-platform-parity.md` (which asserts the default expectation: same experience on both sides).

Two stances are recorded here:

- **By design** — the asymmetry is a product decision; do NOT propose parity work, do NOT flag the absence on the other platform as a known limitation in user-facing copy.
- **Known gap** — parity is intended but not implemented yet. Open follow-up.

When you add or remove an entry here, also update the link from any nested doc that previously asserted the divergence inline.

## By design

### Alarms — Android only

- **Where it lives:** `app/src/main/java/org/alkaline/taskbrain/notifications/`, `AlarmRepository.kt`, `RecurringAlarmRepository.kt`, `AlarmManager.kt`.
- **Why:** Web has no equivalent OS-level notification scheduling primitive that satisfies the recurring/precise behavior the alarm feature needs. Browser notifications are best-effort and require the tab to be open.
- **How to apply:** If you find yourself writing alarm code on web, stop. The DSL `alarm(...)` builtin returns an `AlarmVal` on both platforms (so directive evaluation doesn't crash on web), but the alarm is never actually scheduled by the web client.

### Recover screen — web only

- **Where it lives:** `web/src/screens/RecoverScreen.tsx`.
- **Why:** Building this kind of cross-note recovery UI on Android is harder than the value justifies. The user explicitly chose to scope it to web.
- **How to apply:** When extending Recover-screen functionality (parked cuts, orphan recovery, batch-deleted clusters, etc.), do not propose Android parity as a follow-up. Android's `NoteListScreen` has an inline deleted-notes section, but that's a different concern (top-level soft-deleted notes in the list view) — not a Recover-screen substitute and not something to expand toward Recover-screen feature parity.

### Fresh-load performance optimizations — some web-only

A round of cold-start / view-directive load tuning landed on both platforms where it applied, and web-only where the mechanism has no Android analog. Ported to **both**: view directives / editor loads complete off the cache hydrate rather than the network pull (`DeltaPullEngine.hydrateFromCache` calls `markLoaded`); and healed notes (dangling child ref → `getNote().lines == null`) are served from the in-memory tree via `NoteStore.reconstructLinesFromCache` instead of a Firestore round-trip in `loadNoteFullyAwait`.

**Web-only, by design:**
- **`field-sizing: content` textarea auto-size** (`EditorLine.module.css` + `useTextareaAutoResize` feature-detect). Eliminates a per-`<textarea>` `scrollHeight` reflow storm when many embedded view editors mount at once. Android's editor doesn't render a DOM textarea per line, so there's no analog.
- **Optimistic pre-auth cache hydrate** (`authCache.ts`, `NoteStore.attach` → `DeltaPullEngine.hydrateOnlyFromCache`, `ProtectedRoute`). Paints from the local cache using a cached uid before Firebase JS auth restoration finishes; network pull/writes still wait for real auth. Specific to the web Firebase-JS cold-start sequence.
- **Incremental inline-session publishing + in-flight dedup** (`InlineSessionManager.ensureSessions`). Android's `InlineEditState.ensureSessionsForNotes` deliberately publishes all sessions in one `Snapshot.withMutableSnapshot` (one recomposition), and its `LaunchedEffect(viewNotes)` cancels-and-restarts rather than overlapping — so neither the per-session incremental publish nor the concurrent-load dedup applies. The shared in-memory-heal fix already removes the slow-note (orphan-fallback) gate that motivated incremental publishing on web.
- **How to apply:** Don't port these to Android or treat them as parity gaps.

### Save-button dirty *UI* — web session-derived, Android eager LiveData

- **Where it lives:** the shared `EditSession` (`web/src/editor/EditSession.ts`, `app/.../ui/currentnote/EditSession.kt`) is the single source of truth for merge-base / reload / save-payload / created-id / edit-dirtiness on BOTH platforms (task #30, main + embedded editors). The divergence is only in what the **Save button** reads.
- **Web:** the button reads `mainSession.isDirty` (via `useSaveCoordinator`'s `anyDirty`) — a baseline comparison, so it flips false on undo-back-to-original.
- **Android:** the button reads the eager `EditorContentState.isSaved` flag + the `_saveStatus` LiveData state machine (Saving / Saved / Dirty / PartialError), set on every edit. The session drives Android's reload guard + save orchestration; only the button UI stays eager.
- **Why:** Android's Save button isn't a boolean — it's a LiveData state machine threaded through ~8 Compose sites (`CurrentNoteScreen` flush gates, `ContentSyncEffects`, `DataLoadingEffects`). Converging it onto `session.isDirty` is a Save-button rewrite with real Compose-lifecycle regression risk, for refinement value only: the eager flag is already structurally correct (it goes dirty on structural indent/unindent too — `onMarkDirty` fires on every `notifyChange`). The one behavioral difference (Android stays "dirty" after you undo an edit back to its original text; web flips clean) is minor.
- **How to apply:** don't treat Android's eager Save-button dirtiness as a bug. If you do rework it, `editorContent.session.isDirty` already computes the precise value — wire the button to it and drop the eager `isSaved` writes.

### Editor line-layout cache (`LineLayoutCache`) — Android only

- **Where it lives:** `app/.../ui/currentnote/gestures/LineLayoutCache.kt` (+ `rememberLineLayoutCache`), consumed by `HangingIndentEditor.kt` and `InlineNoteEditor.kt`.
- **Why:** It caches per-line *measured* layout (y-offset, height, `TextLayoutResult`, prefix width) for gesture hit-testing and selection-handle placement — data Compose doesn't expose declaratively. Web has no analog because the browser measures the DOM directly (`getBoundingClientRect` / textarea metrics), so there's nothing to cache. Keyed by `LineState.effectiveId` so an entry follows its line across a reorder.
- **How to apply:** Don't look for a web `LineLayoutCache`; web's selection/gesture code reads live DOM geometry.

### Editor outline-indent rendering — Android leading spacer, web CSS margin

- **Where it lives:** Android `rendering/LineView.kt` (`ControlledLineView` takes an `indentLevel` and renders a leading `Box(Modifier.width(indentWidth))` before the prefix, folding that width into the reported prefix width so selection-handle math stays correct); web `components/EditorLine.tsx` (`indentLevel` drives a CSS margin/padding).
- **Why:** Post-flip (Phase 6) the editor's `LineState.text` is tab-free and outline depth lives in `LineState.parentBranchId`, so both platforms compute depth structurally (`structuralIndentLevels` / `IndentationUtils.getIndentLevel(lines, i)`) and render it as visual indent — but the mechanism differs because Android draws each line through a measured hanging-indent prefix box (indent width must be measured in the same text style and included in the reported prefix width for handles), whereas web lays it out with normal box-model margins. Pre-flip, Android got indentation "for free" from the literal leading tabs in the prefix text; that source is gone, so `LineView` now injects the indent explicitly.
- **How to apply:** When touching indent rendering, change depth *derivation* in the shared `structuralIndentLevels` and each platform's indent *application* in its own renderer. Don't try to unify the spacer-vs-margin mechanism.

### Editor render row key — Android `tempId`, web `effectiveId`

- **Where it lives:** Android `HangingIndentEditor.kt` / `InlineNoteEditor.kt` (`key("...tempId")`); web `NoteEditorScreen.tsx` (`key={effectiveId}`).
- **Why:** Both platforms key each rendered row by a stable per-line identity so a reorder *moves* the row subtree (its TextField/FocusRequester/cached layout) instead of reusing the slot by position. The **right** identity differs because the two `moveLinesInternal` implementations differ: Android rearranges the existing `LineState` instances in place, so `tempId` is stable across a move but `effectiveId` changes at the sentinel→real save (keying by `effectiveId` would recreate the row on a new line's first save and drop focus/IME). Web's `moveLinesInternal` builds `new LineState(...)`, minting fresh `tempId`s on every move, so `tempId` is useless as a key there and `effectiveId` is the stable choice. Each side's comment warns that the other platform's key would break it.
- **How to apply:** Don't "fix" the inconsistency by making the keys match — it's forced by the per-platform move semantics. If you change how either platform's move rebuilds/rearranges `LineState`, re-check the key.

### Directive-cursor atomicity — touch-atomic on both; hardware-keyboard-atomic on web only ⚠️

A directive's collapsed source (`{alarm(id)}` rendered as one `⏰` chip) is meant to be ATOMIC for the caret: the cursor can sit at its start or its end, never *inside* the source. That invariant holds for **touch/click on both platforms** (Android `mapDisplayToSourceOffset` and web `mapDisplayOffsetToSource` both snap a hit on a chip to `rangeEnd`) and for **web keyboard navigation** (`atomicCaretStep` / `moveHorizontalOnDirectiveLine` in `web/src/hooks/useEditorLineKeyboard.ts` skip the whole directive in one arrow/shift-arrow press). It does **NOT** hold for **Android hardware-keyboard** cursor movement.

- **Where it lives:** Android `app/.../ime/ImeConnection.kt` — `handleKeyEvent` consumes only `KEYCODE_DEL` / `KEYCODE_FORWARD_DEL` and returns `false` for arrow keys, so `DPAD_LEFT`/`DPAD_RIGHT` fall through to the platform default → `setSelection` sets `cursorPosition` to the *raw* source offset. `DirectiveAwareLineInput.kt`'s `cursorInDirective` then only *hides* the caret while it's inside a directive — it does not skip the directive.
- **⚠️ HAZARD (Android + physical keyboard):** arrowing "across" a chip steps through the raw directive source one character at a time with the **caret invisible** the whole way (many presses that appear to do nothing, then a jump — exactly the pre-fix web behavior). Worse, **Backspace/Delete at those hidden positions edit the raw directive source a character at a time**, silently corrupting it (`{alarm(id)}` → `{alarm(id}` → …) with no visible caret to warn the user. Touch users never reach these positions (taps snap out to `rangeEnd`); the app is touch-primary, so real-world impact is low — but a Bluetooth/USB keyboard makes it reachable.
- **Why not fixed:** closing it means a direction-aware "snap the cursor out of the directive" at the cursor-set choke point, which is *inside the hand-rolled custom IME* (`ImeConnection` — see its `DO NOT USE BasicTextField` warnings and `IME_FAILED_APPROACHES.md`). That's real regression risk to core text input for a secondary interaction. Deferred by decision.
- **How to apply:** Do NOT assume Android cursor movement over directives is atomic — only touch is. If you add hardware-keyboard parity, do the snap where the arrow event / `setSelection` lands, made direction-aware by comparing the new vs old `cursorPosition` (you can't reuse web's `atomicCaretStep` signature, which knows the direction directly), and **device-verify with a real physical keyboard** — headless/unit tests won't exercise the IME path.

### Editor scroll-vs-focus coupling — Android decouples via `requestSilentUpdate` + blur-on-scroll-off; web is inherently decoupled

- **Where it lives:** Android `HangingIndentEditor.kt` (blur-on-scroll-off effect; focus effect), `EditorState.kt` (`requestFocusUpdate` vs `requestSilentUpdate`), `EditorController.kt` (gutter/command-bar prefix toggles, indent/unindent), `CurrentNoteScreen.kt` (post-load focus grab gated to first load only). Web `EditorState.ts` (`requestFocusUpdate` = re-render only), `EditorLine.tsx` (`.focus({ preventScroll: true })`, separate `scrollIntoView` keyed on `scrollIntoViewVersion`).
- **Why:** On Android a `Modifier.verticalScroll` **auto-scrolls to the focused `focusable()` child** — both on focus-grab and on any content resize while that child is off-screen. So a passive op that bumped `focusVersion` (checkbox/cancel/uncancel toggle, command-bar checkbox/bullet, indent/unindent, post-save reload) — or a content-height change like toggling *show completed* — would yank the viewport to an off-screen caret. Android fixes this two ways: (1) passive/structural ops use `requestSilentUpdate` (state bump, no `focusVersion`) so only genuine caret-moving text edits scroll; (2) an effect **clears focus when the caret scrolls out of view** (debounced ~450ms so the soft-keyboard-appearance transient doesn't self-blur), which removes the "magnet" and — intentionally — dismisses the keyboard on scroll-away. Web has neither problem: its `requestFocusUpdate` only re-renders, it focuses with `preventScroll: true`, and scrolling is a *separate* explicit channel (`scrollIntoViewVersion`), so passive ops and content resizes never move the viewport. Web also has no soft keyboard to dismiss.
- **How to apply:** Don't port the Android `requestSilentUpdate` conversions or the blur-on-scroll-off effect to web — web is already decoupled and would gain a spurious keyboard/scroll behavior. If you add a new Android op that mutates a line without moving the caret, use `requestSilentUpdate`, not `requestFocusUpdate`. If you touch the web focus path, preserve `preventScroll: true` and the separate `scrollIntoView` channel.

### Editor IME-facing op inners (`setSelectionInLineAt` / `setContentCursorAt`) — Android only, index-based

- **Where it lives:** `app/.../ui/currentnote/EditorController.kt`.
- **Why:** As of the editor id-addressing refactor (Stage 5), the public op APIs take a `lineId` (`effectiveId`) on both platforms. Two Android ops — `setSelectionInLineAt`, `setContentCursorAt` — stay `internal` and index-based because their *only* callers are the Android IME (`LineImeState`, `DirectiveAwareLineInput`), which is tempId/index-based by design (it resolves `indexOfTempId` and drives these directly). Adding a public id overload would be dead code. Web exposes an id-based `setSelectionInLine` because its callers differ.
- **How to apply:** Don't add a public id-based `setSelectionInLine`/`setContentCursor` to the Android controller for parity's sake — there's no id-holding caller for them.

### DSL cache hash algorithm — different by platform

- **Web:** `web/src/dsl/cache/ContentHasher.ts` / `MetadataHasher.ts` use a fast DJB2-style string hash, 8-char hex output.
- **Android:** `app/src/main/java/org/alkaline/taskbrain/dsl/cache/ContentHasher.kt` / `MetadataHasher.kt` use `Sha256Hasher.hash(...)`.
- **Why:** These are in-memory cache keys only — never persisted, transmitted, or migrated. The cache is rebuilt from scratch each session per platform. Android picks up `Sha256Hasher` as a transitive dependency; web avoids adding a crypto dependency for a per-session in-memory map.
- **How to apply:** Don't "fix" this. The cache key just needs to be deterministic and collision-resistant within one platform.

### Focus on note open/switch — web auto-focuses, Android stays unfocused

- **Where it lives:** Android `ui/currentnote/CurrentNoteScreen.kt` (the `LaunchedEffect(loadStatus)` that used to grab focus on first load); web `hooks/useEditor.ts` (`populateEditor` calls `editorState.requestFocusUpdate()` right after `initFromNoteLines`).
- **What differs:** On web, opening/switching a note focuses the editor (caret ready to type). On Android, opening/switching an **existing** note leaves the editor **unfocused** — no line grabs focus, so the soft keyboard stays down. A **brand-new** note (created via "+" or the first-note-for-new-user path) is the exception: Android focuses it on open so the user can type immediately (matching web for that case).
- **Why:** Android's soft keyboard covers ~40% of the screen; popping it on every note open hides content the user wants to scan first. Web has no soft keyboard, so auto-focus costs nothing and saves a click. An empty new note has nothing to scan, so focusing it is pure win. Android also RE-grabs focus after a mid-edit save reload (`contentChanged && hadFocus`) so the keyboard doesn't retract while typing, and explicit link-to-line navigation still focuses its target (`focusLine`).
- **How it's plumbed (Android):** `CurrentNoteViewModel.markCreatedForFocus(id)` sets a one-shot flag at the create sites (`MainScreen` "+" wiring via `NoteListScreen.onNoteCreated`; the first-note path inside `loadContent`); `CurrentNoteScreen`'s `LoadStatus.Success` effect consumes it via `consumeCreatedFocus(id)` and calls `requestFocusUpdate()`.
- **How to apply:** Don't port the *existing-note* open focus grab to Android or treat its absence as a bug. If you touch Android's `LoadStatus.Success` focus logic, preserve both the new-note flag consumption and the mid-edit re-grab guard.

### Click on a selection — web places the caret, Android keeps the selection

- **Where it lives:** web `editor/useEditorInteractions.ts` (the move-drag mouseup, gated by `moveDidDragRef` / `MOVE_DRAG_THRESHOLD_PX`). Android's selection drag-move is in `EditorGestureHandler` and has no equivalent click-collapses-to-caret path.
- **What differs:** On web, a mousedown on selected text arms a drag-move; if the pointer never travels past ~4px it's treated as a plain **click** and the selection collapses to a caret at the release point (standard desktop-editor behavior — contenteditable / CodeMirror / Monaco all do this). Android leaves this alone.
- **Why:** The user is intentionally moving the web editor toward standard desktop-editor mouse semantics while keeping Android on its own touch conventions. Deferring the decision to mouseup is the only correct seam — at mousedown it's unknowable whether a drag will follow, and the native caret has already been suppressed to arm the move.
- **How to apply:** Web-only by intent. Don't port the click-to-place-caret behavior to Android or treat its absence as a bug.

## Known gaps (parity intended, not yet implemented)

### DSL `refresh{}` time-trigger scheduler — Android only

- **Android:** `app/src/main/java/org/alkaline/taskbrain/dsl/cache/RefreshScheduler.kt` polls every 60s. `RefreshTriggerAnalyzer.kt` walks the AST extracting `time.gt(...)` / `date.eq(...)` thresholds. `TimeTrigger.kt` is the sealed hierarchy. Wired in `NoteDirectiveManager.kt`.
- **Web:** `evaluateRefresh` at `web/src/dsl/runtime/Executor.ts:113-115` is a pass-through (`return this.evaluate(expr.body, env)`). No analyzer, no scheduler, no time-driven invalidation anywhere in `web/src/dsl/`, `web/src/hooks/`, or `web/src/data/`.
- **User-visible consequence:** `refresh{if(time.gt("12:00"), "afternoon", "morning")}` on web returns whatever it evaluated to on initial load and never updates as the clock passes 12:00. On Android it re-fires at 12:00 and re-evaluates.
- **Status:** Open. Identified during the DSL parity audit (`docs/archive/dsl-parity-audit.md`). Decision deferred pending phase-2 scope. Conformance harness (step 6 of `docs/archive/dsl-parity.md`) should mark `refresh{}` directives as known-divergent rather than asserting equality.

### DSL `pattern(punct)` matching

- **Web** (`compilePattern` in `web/src/dsl/runtime/DslValue.ts`): compiles the `punct` char class to `[\p{P}]` and constructs `new RegExp(...)` without the `u` flag. Without `u`, `\p{P}` is interpreted as literal `p` / `{` / `P` / `}` — `matches("!", pattern(punct))` returns **false**.
- **Android** (`PatternVal.kt`): compiles to `[\p{Punct}]` using Java regex's ASCII punct property — same call returns **true**.
- **Status:** Open. Fix direction undecided because beyond the missing-flag bug, the semantics differ: `\p{P}` (Unicode) is broad (matches `…`, smart quotes, etc.); `\p{Punct}` (Java ASCII) is narrow (ASCII punctuation only). Picking one defines what `punct` means in Mindl.
- **Tracked in corpus as `knownDivergent`.**

### DSL `EditSessionManager.requestInvalidation` granularity

- **Android:** `requestInvalidation(noteId, reason, directiveKeys)` supports per-directive invalidation.
- **Web:** note-level only.
- **User-visible consequence:** Web invalidates more directives than necessary under edit churn — a performance limitation, not a correctness gap.
- **Status:** Open. Low priority; produces correct results either way.

