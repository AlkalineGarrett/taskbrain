# Editor (Android)

Editor lives here: state (`EditorState`), the controller (`EditorController`) that owns all mutations, IME wiring (`ime/`), gesture handling (`gestures/`), rendering (`rendering/`), and selection (`selection/`).

## Cross-platform principles (load these too)

@docs/note-types.md
@docs/undo-redo-architecture.md
@docs/editor-callback-intent-vs-notification.md
@docs/live-cross-platform-sync.md
@docs/line-id-stability-catalog.md
@docs/main-vs-inline-editor.md
@docs/depth-representations.md

## Per-feature requirements

@app/src/main/java/org/alkaline/taskbrain/ui/currentnote/requirements.md

## Main ↔ embedded editor: the shell is single-sourced

The main editor (`EditorContent` in `HangingIndentEditor`) and the embedded view-directive editor (`InlineNoteEditor`) share the same core AND the two seams that used to fork per-surface. **Render an editable line only via `EditorLineItem`** (`rendering/EditorLineItem.kt`) — never call `ControlledLineView` directly in a surface; it owns selection/indent + the completion **alpha** (`CompletedLineUtils.completedLineAlpha`) + layout-cache wiring, with per-surface focus/tap callbacks passed in. **Add an explicit-save line transform only to `EditorController.prepareForExplicitSave()`** — `onSaveClick` runs it on the main controller and every dirty embedded session's controller. What stays per-surface by design (scroll/gutter/IME-watchdog, directive-edit rows): `docs/main-vs-inline-editor.md`.

## Android-specific implementation notes

**`markLineFocused(idx)` vs `focusLine(idx)`** — concrete instantiation of the intent-vs-notification rule (see `editor-callback-intent-vs-notification.md`). `markLineFocused` updates `focusedLineIndex` and undo boundary without bumping `focusVersion`; called from `onFocusChanged`. `focusLine` bumps `focusVersion` (firing the focus-grabbing `LaunchedEffect`); call this when programmatically moving focus. Wiring `onFocusChanged → focusLine` is the IME-storm bug — don't.

**Deletion source tracking** — the editor records a per-line `DeletionSource` (`SELECTION_DELETE`, `BACKSPACE_MERGE`, `DELETE_MERGE`, `PASTE_REPLACE`, `MOVE`) at every line-removal site via `recordRemoval`/`recordRemovalForRange`. The save layer reads `controller.consumePendingSoftDeletes()` and stamps a source-tagged `deletionBatchId` on each removed doc. Reset on external content reload (`controller.resetPendingSoftDeletes()` in the `LoadStatus.Success` handler).
