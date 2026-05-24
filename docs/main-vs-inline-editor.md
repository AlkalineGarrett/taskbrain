# Main editor ↔ inline editor (parity & follow-ups)

The canonical list of behaviors that differ between the **main editor** (a note's primary editing surface, rendered via `HangingIndentEditor` inside `NoteEditorBody`) and the **inline editor** (a note rendered editable inside another note's `[view(...)]` directive, via `InlineNoteEditor` inside `ViewDirectiveContent.EditableViewNoteSection`).

The default expectation is **convergence**: both surfaces share `EditorState` + `EditorController`, the same `ControlledLineView`, the same `UnifiedUndoManager`, and the same save batching path (`saveMultipleNotes` with `session.getTrackedLines()`). Anything that diverges should appear here, marked either **by design** (don't propose parity work) or as an **open follow-up** (parity intended, not yet implemented).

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

## Open follow-ups (parity intended, not implemented)

### Symbol tap (alarm chip) doesn't open the dialog in inline

- **Main**: `NoteEditorBody.kt:88` passes `onSymbolTap = onAlarmSymbolTap`. Tapping an alarm chip opens the alarm dialog.
- **Inline**: `InlineNoteEditor.kt` does not pass `onSymbolTap` to `ControlledLineView`. Tapping an alarm chip inside a view directive does nothing.
- **Status**: Open. Threading `onSymbolTap` down via `LocalSymbolOverlaysProvider` (or a sibling CompositionLocal) gets parity without changing call signatures all the way down. Need to confirm the dialog state is owned at a level both editors can reach.

### Focus-requester stability across reorders

- **Main** (`HangingIndentEditor.kt:162-168`): `focusRequestersById` keyed by `LineState.effectiveId`. A line that moves drags its `FocusRequester` along with it, so focus survives reorder.
- **Inline** (`InlineNoteEditor.kt:76-79`): positional `lineFocusRequesters` list — the FocusRequester at index *i* is whatever line happens to be at *i*. After a move/sort, focus snaps to a different line.
- **Status**: Open. Port the keyed-by-effectiveId pattern from the main editor.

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
- **Inline** `editorPointerInput` (called from `InlineNoteEditor.kt:198-212`) passes `directiveResults = emptyMap()` and default empty `inlineEditLineIndices`. An inline editor can't host another nested view-directive line — a `[view]` directive inside an embedded note renders as raw text instead of as a nested editor.
- **Status**: Open. If we want nested view directives to be editable, the inline editor's pointer-input pipeline needs the same wiring as the main one. Worth checking the product question first: do we want recursive embedding, or is one level of embedding the supported ceiling?
