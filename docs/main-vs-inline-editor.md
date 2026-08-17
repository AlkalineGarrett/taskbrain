# Main editor ↔ inline editor (parity & follow-ups)

> **Vocabulary note.** Code has migrated to target schema (Landings 1a + 1b, 2026-05-25 and 2026-05-26): in source it's `NoteBranch.selfLine` (first-line-only, raw doc), `branches` (the raw-doc map), `branchId` (per-doc surfaces), and `Note.text` (joined) / `Note.lines: List<NoteLine>?` (per-line, null-on-fix) on the reconstructed user-facing type returned by `getNote`. This doc's prose may still use some legacy names. See [`note-types.md`](note-types.md) for the rename map. The "Partial-tree defense" entry below discusses the asymmetry between raw and reconstructed views: `NoteBranch.selfLine` (first-line-only) and `Note.text` (joined) are now distinct types — mixing them is a compile error rather than a silent bug.

The canonical list of behaviors that differ between the **main editor** (a note's primary editing surface, rendered via `HangingIndentEditor` inside `NoteEditorBody`) and the **inline editor** (a note rendered editable inside another note's `{view(...)}` directive, via `InlineNoteEditor` inside `ViewDirectiveContent.EditableViewNoteSection`).

The default expectation is **convergence**: both surfaces share `EditorState` + `EditorController`, the same `ControlledLineView`, the same `UnifiedUndoManager`, and the same save batching path (`saveNotes`). Anything that diverges should appear here, marked either **by design** (don't propose parity work) or as an **open follow-up** (parity intended, not yet implemented).

**The two note↔editor conversion boundaries are single-sourced — do not fork them:**
- **Note → editor** goes through `toEditorLines` (strips reconstruction's depth tabs, carries `parentBranchId`). Both `useEditor`/`CurrentNoteViewModel` (main) and `InlineEditSession`/`InlineSessionManager` (embedded) call it. Hand-rolling `{ text: l.content }` is the bug that made embedded notes indent too far.
- **Editor → save payload** goes through `EditorState.toTrackedLines(rootId)` (web) / `EditorState.toNoteLines(rootIdOverride)` (Android) — `resolveBranchIds` + `structuralParentIndices` + pin line 0 to the note id. The main editor and `InlineEditSession.getTrackedLines()` both delegate to it, so they cannot drift on how the structural parent is persisted.

**The session bookkeeping is single-sourced too — the shared `EditSession` base (task #30).** Both surfaces' saved baseline (text + `parentBranchId` chain), 3-way-merge `childrenBases`, dirty detection, save payload, created-id remap, and external-reload body live on one class — `EditSession` (`web/src/editor/EditSession.ts`, `app/.../ui/currentnote/EditSession.kt`). `InlineEditSession extends EditSession` (embedded, adds directive-expansion + hidden-index ergonomics); the **main editor holds a plain `EditSession`**:
- **Web**: `useEditor` creates one per note over its stable `editorState`/`controller`; `dirty` is derived from `mainSession.isDirty`, `prepareMainSaveItem`/reload/created-id all delegate to it. `useSaveCoordinator`'s `anyDirty` reads it.
- **Android**: the session is created in `EditorContentState` (Compose) and bridged into `CurrentNoteViewModel` via `attachMainSession`; the VM's save orchestration (`saveAll`/`persistCurrentNote`) and the external-change reload guard read it instead of the old de-normalized `currentLocalBases` / `@Volatile dirty` / `_newlyAssignedBranchIds` event. The reload effect calls `session.reloadFrom`.

`reloadFrom` is the single external-reload body both the main editor and the inline resync use, so they can't drift on the reload sequence. What's *still* bound to each surface's lifecycle: the flush/save **orchestration** (React hooks vs Compose lifecycle effects vs the VM's coroutines) — the session provides the state + operations, but *when* to save/flush/reload is framework-specific and stays where it is.

**Intentional non-parity — the Save-button dirty *UI*** (see `docs/cross-platform-non-parity.md`): on **web** the Save button reads `mainSession.isDirty` (a baseline comparison — flips false on undo-back-to-original). On **Android** the Save button still uses the eager `EditorContentState.isSaved` + the `_saveStatus` LiveData state machine (Saving/Saved/Dirty/PartialError), set on every edit. The session drives Android's reload-guard + save orchestration, but the Save-button UI stays eager: it's woven through ~8 Compose sites + a richer LiveData state (not a boolean), so converging it is a Save-button rewrite with high Compose-lifecycle risk for refinement value (the eager flag is already structurally correct — it goes dirty on structural edits too). If you touch it, note the session already computes the precise value.

When you add or remove an entry, also update the link from any nested doc that previously asserted the divergence inline. Web has the same architecture distinction (`useEditor` for main, `useInlineEditSession` for inline) — the entries below apply to both platforms unless noted, and parity work that lands on Android should also land on web (see `docs/cross-platform-parity.md`).

## By design

### Save-on-blur is main-only

- **Main**: explicit Save button, lifecycle `ON_STOP`, `onDispose`, tab switch — never on blur. Blur within the editor doesn't trigger a Firestore write.
- **Inline**: same — no Firestore save on blur. The blur handler in `ViewDirectiveContent.EditableViewNoteSection` calls `NoteStore.updateNote(persist=false)` so other view directives referencing the same note pick up the optimistic edit, but does not enqueue a Firestore commit. The dirty session relies on the parent screen's Save button / lifecycle effect (which collects all dirty inline sessions via `inlineEditState.getAllDirtySessions()`) to actually persist.
- **Why**: blur-saves on either editor would fire on common gestures (tapping the keyboard's done key, tab navigation, dialog open) producing many duplicate Firestore writes; a single batched commit via the main Save button keeps the cost predictable and the network behavior identical to the main editor.
- **How to apply**: don't add save-on-blur to either editor. When you need an inline edit to definitely persist before something else (e.g. an alarm create that must land with its line edit), use `saveInlineEditSessionWithExtras` (or its main-editor equivalent) explicitly — don't piggyback on blur.

### Line gutter is main-only

- **Main**: renders the left rail (`LineGutter`) for line-level select, drag-to-multi-select, and visual line numbering. Gutter taps on view-directive lines route into that view's `viewGutterStates` entry, giving multi-line gutter selection that spans both the parent note and the embedded view.
- **Inline**: no rail of its own. The inline editor's `gutterSelectionState` exists so the **parent's** gutter can drive remote selection on the embedded note (the parent renders the rail; the inline editor reads selection state). Standalone gutter selection inside an inline editor isn't available.
- **Why**: the inline view is by definition *embedded* — it has a parent editor surface already carrying the rail. Two adjacent gutters (parent's + the embedded note's own) would look broken and would compete for hit-testing at the same screen x-coordinate.
- **How to apply**: don't add a gutter to `InlineNoteEditor`. If you need a gutter operation on an embedded note's line, route it through the parent's rail.

### Partial-tree defense: `getNoteLinesById` returns null on incomplete reconstruction; `loadNoteFullyAwait` is the shared recovery path

- **`NoteStore.getNoteLinesById`** returns null/undefined on the missing-note case AND on any heal (orphan drop, empty-string entry, stray-by-parentNoteId, cycle). The contract is encoded at the source — see the kdoc/jsdoc.
- **Both repository entry points** (`loadNoteAwait`, `loadNote`) route through `loadNoteFullyAwait`: prime via `NoteStore.ensureLoaded`, then `awaitNoteLoaded` (full-tree walk), then on miss/timeout a one-shot Firestore read that bypasses NoteStore.
- **Why**: pre-fix, NoteStore returned partial lines silently while flipping `notesNeedingFix` — editor and save would proceed with the partial view, allocate fresh docs for typed-over children, and the save would soft-delete the user's real content. Returning null forces *initial load* callers through the authoritative repository path.
- **Cost**: orphan-bearing notes pay one extra Firestore `DOC_GET` per *load* — session-init, tab switch, inline-edit start. The external-change handlers (`useEditor.ts` `subscribeChangedNoteIds`, `CurrentNoteViewModel.kt` `changedNoteIds.collect`, inline reload effects) short-circuit on null instead of re-loading, so echoes are free — at the price of a stale view for an orphan-bearing note whose content actually changes externally. The `notesNeedingFix` banner is the user-facing cue; healing happens on the next save (`planSave` rewrites `containedNotes`). Visibility tag: `loadNoteFullyAwait.firestoreOneShot`. Open follow-up: patch `softDeleteNote` / `undeleteNote` for non-root targets so new orphans can't be created.
- **How to apply**: don't add a separate cache or fast-path in callers — go through `loadNoteAwait` / `loadNote`. If a new path reads NoteStore directly, treat null as "fall through to the repository" — never synthesize a default tree.

### Flip-era save/flush parity — the embedded path must be structural- and dirty-aware (RESOLVED 2026-08-06)

After "the flip" moved outline depth out of line text into the structural `parentBranchId` pointer, several EMBEDDED-only save/flush/dirty checks still asked the pre-flip question *"did the text change?"* or *"is the MAIN note dirty?"*, and silently dropped structural-only embedded edits (indent/unindent/move change `parentBranchId` but not text). The load-bearing invariant now: **every embedded save/flush/dirty decision keys on `session.isDirty` (which compares text AND the `parentBranchId` chain) and on `getAllDirtySessions()` — never on a text diff or on the main note's saved flag.** Bugs found and fixed (audit 2026-08-06):

- **`InlineEditSession.isDirty`** compared text only → structural edits weren't dirty → undoable-but-never-saved. Now also compares a `savedBaselineParents` chain (both platforms).
- **Inline session init** hand-rolled tab-bearing lines / dropped `parentBranchId` (web) → embedded indented deeper than main. Now routes through `toEditorLines` (tab-free + parentBranchId), same as the main editor.
- **Android active-session flush** (`CurrentNoteScreen.kt` `LaunchedEffect(displayedNoteId)`) re-gated the save on a text diff after checking `isDirty` — dropped structural edits on note switch. Text gate removed.
- **Android flush paths** (`persistDirtyEditorBeforeSwitch`, ON_STOP, onDispose) early-returned on the MAIN note's `isSaved`, ignoring dirty embedded sessions. Now save when `!isSaved` OR any inline session is dirty (`saveAll` no-ops the unchanged main note).
- **Android stale-session eviction** (`DirectiveResultsState.removeStaleSessionsExcept`) discarded its returned dirty sessions unsaved on a parent-note/view-set switch. Now saves them (mirrors web's unmount save).
- **Web resync** (`InlineSessionManager.syncExternalChanges`) never refreshed the 3-way-merge base (`childrenBases`) or the pending-soft-delete tracker after an external reload (the main editor does via `captureLocalBase` / `resetPendingSoftDeletes`) → a remotely-added child could resurrect on a local delete+save. Now refreshes both.
- **Android `saveInlineEditSession`** didn't refresh `childrenBases` post-save → a second save in one session merged against a stale base. Now refreshes from the `SaveResult`.

Confirmed at parity (no divergence): mutation (`EditorController`/`EditorState`), render (`ControlledLineView`/`EditorLine` structural indent), `getTrackedLines`/`parentIndex` threading, `planSave`, and `UserDocSignal.bump`. Propagation of an embedded structural edit works once a save actually fires — these fixes are all about making the embedded flush paths fire.

### Render + explicit-save-transform parity — the embedded *shell* must run them too (RESOLVED 2026-08-17)

The core (state/controller/session) is single-sourced, but each surface has its own **render component** and **save orchestrator**, and two features were wired into the main one only:

- **Recently-checked "grayed until save" overlay** was applied only by the main editor's render hook (`useCompletedLineDisplay`); `ViewDirectiveRenderer` built display items from the raw `hiddenIndices`, so checking a box in an embedded note collapsed it into the "n completed" placeholder immediately. Fixed by single-sourcing the whole computation into **`computeCompletedDisplay(rawHidden, recentlyChecked, lineTexts, isHopper)`** (`CompletedLineUtils.ts`), now called by both surfaces; `rowOpacityStyle` moved there too. **Rule: render the collapsed-completed view only via `computeCompletedDisplay` — never hand-roll `computeDisplayItemsFromHidden(raw)` in a surface.**
- **Explicit-save transforms** (`finalizeAutoTrailingSpaces` — the autocomplete trailing-space trim; Android-only) ran on the main controller in `onSaveClick` but not on the embedded sessions saved in the same handler. Fixed by finalizing each `getAllDirtySessions()` session's own controller. **Rule: any transform applied to the main controller at save must also be applied to every dirty embedded session's controller (`session.controller`) — they are separate `EditorController` instances.** (Superseded 2026-08-17: these now run on *every* save path, not just the explicit button — see "Save transforms" below.)

### Shell single-sourcing — the two remaining "wired twice" seams are now one each (2026-08-17)

After the two fixes above kept re-appearing (a render behaviour or a save transform added to one shell only), the two seams were single-sourced so the fork is structurally impossible, not a remembered discipline:

- **Save transforms → `EditorController.prepareForSave()`** (both platforms; renamed from `prepareForExplicitSave` 2026-08-17 when the trailing-space rule went from "explicit save only" to "every save"). The single home for save-time line transforms — Android: `finalizeAutoTrailingSpaces()` + `sortCompletedToBottom()`; web: `sortCompletedToBottom()`. **Embedded sessions** get it on every save path — inside `saveAll` (both platforms), plus web `saveInlineSession` and Android `NoteDirectiveManager.saveInlineEditSession*`. The **main controller** gets it at `onSaveClick` and auto-heal (before `toNoteLines()`); the tab-switch/lifecycle **panic** saves (`safePanicSaveLines`) intentionally do NOT — they refuse on an editor/`userContent` mismatch, and trimming there could trip that guard — so the main note relies on the blur-trim below having already committed the space before those fire. `commitUndoState` stays main-only (global undo). Idempotent (trailing-space flags cleared on trim, sort no-ops when sorted), so double-application across paths is harmless. **Rule: add a new save-time line transform to `prepareForSave`, nowhere else — and don't reintroduce a bare `sortCompletedToBottom()` at a save site.**
  - **Trailing-space also trims on blur (Android).** The IME auto-inserted trailing space (`autoInsertedTrailingSpace`) is committed on Enter, on any save (above), AND on clicking away from the line — the shared `EditorLineItem.onFocusChanged(isFocused=false)` calls `finalizeAutoTrailingSpaceForLine`, so both surfaces get it. Scrolling keeps focus, so it doesn't trim. (Web has no autocomplete-trailing-space feature — Android-only per `cross-platform-non-parity.md`.)
- **The per-line editor row is one shared component.** Web: **`EditorLineRow`** (`web/src/components/EditorLineRow.tsx`) owns the row `<div>` + `rowOpacityStyle` + `<EditorLine>`; both `NoteEditorScreen` and `ViewDirectiveRenderer` render it. Android: **`EditorLineItem`** (`app/.../rendering/EditorLineItem.kt`) owns the `ControlledLineView` call + selection/indent + completion **alpha** (`CompletedLineUtils.completedLineAlpha`) + layout-cache wiring; both `EditorContent` (HangingIndentEditor) and `InlineNoteEditor` call it, passing their per-surface focus/tap/directive-tap callbacks as lambdas. **Rule: render an editable line only via `EditorLineRow`/`EditorLineItem` — never hand-roll a `<div><EditorLine>` or a `ControlledLineView` call in a surface.**

Still per-surface **by design** (parameters on the shared pieces, not copied code): the scroll viewport + IME scroll-watchdog + show-completed anchor (main-only chrome), the line gutter, hopper mode, pure-view-host hiding, save-on-blur, and the **directive-edit rows** (main's generic multi-row vs embedded's single-expand — a separate open follow-up below).

## Open follow-ups (parity intended, not implemented)

### Symbol tap (alarm chip) opens the dialog in inline — RESOLVED

- Tapping an alarm chip inside a `{view}`-embedded note now opens the same alarm dialog as the main editor, and edits/converts/deletes target the embedded note (not the host).
- **How**: `NoteEditorBody` provides a sibling CompositionLocal `LocalAlarmSymbolTapHandler` (`AlarmSymbolTap.kt`) — `(SymbolTapInfo, InlineEditSession?) -> Unit` — mirroring how `LocalSymbolOverlaysProvider` delivers the badge lookup. `InlineNoteEditor` reads it, resolves the tap against its OWN session via the shared `resolveAlarmSymbolTap(editorState, directiveResults, …)` helper (extracted from the main editor's `NoteTextField` adapter), and passes its session so the dialog targets the right note. The tapped-alarm dialog openers (`beginOpenForTappedAlarm/Recurring`) now carry the `inlineSession`; the apply paths (`onAlarmSave*`, `switchDirectiveIfNeeded`) route through `inlineSession?.controller ?: controller` — `switchDirectiveIfNeeded` was the one straggler still bound to the main `editorState` and is now session-aware.
- **Android-only**: web has no alarm chips / alarm dialog, so no parity work (like the autocomplete trailing-space feature).

### Focus-requester stability + line-layout cache across reorders — RESOLVED

- **Main** (`HangingIndentEditor.kt`): `focusRequestersById` keyed by `LineState.effectiveId`, row-keyed by `tempId`, and an id-keyed `LineLayoutCache`. A line that moves drags its `FocusRequester` and measured layout along with it, so focus and selection handles survive reorder.
- **Inline** (`InlineNoteEditor.kt`): now mirrors the main editor exactly — `focusRequestersById` (id map + positional view), `key(tempId)` per row, and the same shared `rememberLineLayoutCache` (`gestures/LineLayoutCache.kt`). The positional `orderedLayouts` view is published to `viewLineLayouts` for the cross-editor gutter via `SideEffect` (the derived list re-publishes on each measurement change, replacing the old live `mutableStateList`).
- **Status**: Resolved (editor id-addressing refactor, Stage 7). Both surfaces share `rememberLineLayoutCache`; the row-key uses `tempId` (survives move + sentinel→real save; `effectiveId` would recreate the row at the save remap and drop focus/IME).

### Scroll-into-view

- **Main** (`HangingIndentEditor.kt:210-233`): observes `state.scrollIntoViewVersion`; scrolls the focused line into view with one-line context buffer above and below.
- **Inline**: no `scrollState`, no scroll-into-view effect. `controller.requestScrollIntoView()` from a CommandBar command (e.g. move-line, focus restore) is silently ignored.
- **Status**: Open. The inline editor doesn't own a scroll surface (the parent does), so the fix is to bubble the scroll request to the parent's scroll state when the active controller is an inline session's. The `SelectionCoordinator` already tracks which editor is active and could carry this.

### Directive editing UX — single-vs-multi expand

- **Main** (`HangingIndentEditor.kt:698-726`): any number of non-view directives can be expanded into a `DirectiveEditRow` at once (loops over `directiveResults` per line).
- **Inline** (`InlineNoteEditor.kt:312-331`, `InlineEditSession.toggleDirectiveExpanded`): a single `expandedDirectiveKey` per session — expanding one collapses the previously-expanded one.
- **Status**: Open. Move the expanded-set off `InlineEditSession` and onto the same model the main editor uses (per-line directive results carrying `collapsed`), so the inline editor can show several at once.

### Gesture-router awareness of nested directives

- **Main** `editorPointerInput` receives `directiveResults` + `inlineEditLineIndices`; taps on view-directive lines are routed to nested sessions.
- **Inline** `editorPointerInput` (called from `InlineNoteEditor.kt:198-212`) passes `directiveResults = emptyMap()` and default empty `inlineEditLineIndices`. An inline editor can't host another nested view-directive line — a `{view}` directive inside an embedded note renders as raw text instead of as a nested editor.
- **Status**: Open. If we want nested view directives to be editable, the inline editor's pointer-input pipeline needs the same wiring as the main one. Worth checking the product question first: do we want recursive embedding, or is one level of embedding the supported ceiling?
