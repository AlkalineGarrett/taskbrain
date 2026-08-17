# Editor (web)

Editor state (`EditorState`), the controller (`EditorController`) that owns all mutations, paste handling, line state, undo manager, and the inline-edit session machinery.

## Cross-platform principles (load these too)

@docs/note-types.md
@docs/undo-redo-architecture.md
@docs/editor-callback-intent-vs-notification.md
@docs/live-cross-platform-sync.md
@docs/line-id-stability-catalog.md
@docs/main-vs-inline-editor.md
@docs/depth-representations.md

## Main ↔ embedded editor: the shell is single-sourced

The main editor (`NoteEditorScreen`) and the embedded view-directive editor (`ViewDirectiveRenderer`) share the same core AND the two seams that used to fork per-surface. **Render an editable line only via `EditorLineRow`** (`components/EditorLineRow.tsx`) — never hand-roll `<div><EditorLine/></div>` in a surface. **Add a save-time line transform only to `EditorController.prepareForSave()`** — it runs on every save path: the main controller at `onSaveClick`, and every dirty embedded session in `saveAll` + the unmount `saveInlineSession`. See `docs/main-vs-inline-editor.md` for what stays per-surface by design.

## Web-specific notes

**`editorState.lines` is mutable in place** — it's a stable array reference; individual `LineState` objects mutate when the user edits.

- React `useMemo` / `useEffect` deps cannot use `editorState.lines` (or anything keyed by its reference) as a trigger — the reference never changes. Key memos on a derived value, e.g. `lines.map(l => l.text).join('\n')`, with `// eslint-disable-next-line react-hooks/exhaustive-deps`.
- This is intentional, not a bug. Don't "fix" it by wrapping `lines.map(...)` in a `useMemo` keyed on `editorState.lines` — the memo would never invalidate.

**Active-editor state and ref both exist on purpose (`useActiveEditorSession`):**

- The `activeSession` state drives renders and derived values; the `activeSessionRef` gives event handlers (keyboard, gutter) a stale-closure-free read at fire time.
- Don't collapse them — removing the ref forces handlers to re-register on every activation; removing the state breaks downstream re-renders.

**Deletion source tracking** — `EditorController` records a per-line `DeletionSource` at every line-removal site (paste-replace, selection-delete, move, backspace-merge, delete-merge). The save layer reads `controller.consumePendingSoftDeletes()` and stamps a source-tagged `deletionBatchId` on each removed doc. Reset on external content reload.
