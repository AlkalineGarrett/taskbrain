# Phase 6 (Hierarchical Storage) — Pre-implementation audit

Companion to `docs/hierarchical-storage.md`. Captures the audit findings, the open decisions, and the planned implementation entry point. Resume from this doc after the pause.

## Status

- Phases 2–5 landed; Phase 1 (Recycle) and Phase 6 remain before Phase 7.
- Audits run: tab-readers, tab-writers, undo-system, save-flow. Findings below.
- No code changes yet. Decisions A/B/C are open.

## Audit 1 — Tab-readers (~28 sites; web/Android mirror each other)

Every place that currently parses leading tabs out of line text to derive depth/indentation.

### Web (TypeScript)

| File:line | What it reads |
| --- | --- |
| `web/src/editor/LineState.ts:64` | `unindent()` — `startsWith('\t')` |
| `web/src/editor/LineState.ts:73` | `toggleBullet()` — counts `^\t*` |
| `web/src/editor/LineState.ts:99` | `toggleCheckbox()` — counts `^\t*` |
| `web/src/editor/LineState.ts:125` | `toggleCheckboxState()` — counts `^\t*` |
| `web/src/editor/LineState.ts:140` | `extractPrefix()` — walks chars |
| `web/src/components/EditorLine.tsx:65` | Render-time CSS indent computation (per-render regex) |
| `web/src/editor/LinePrefixes.ts:18,23,27` | `getPrefix`, `hasBullet`, `hasCheckbox` strip `^\t+` |
| `web/src/editor/LinePrefixes.ts:36,44` | `removePrefix`, `addPrefix` extract `^\t*` |
| `web/src/editor/IndentationUtils.ts:3-8` | `getIndentLevelFromText()` |
| `web/src/editor/PasteHandler.ts:178` | dest-indent extraction for paste-shift |
| `web/src/editor/ClipboardParser.ts:21,46` | Internal + markdown paste parsers |
| `web/src/data/NoteRepository.ts:673` | **`planSave()` — derives parent stack from tabs** |
| `web/src/data/NoteRepository.ts:1156` | `createMultiLineNote()` — same stack derivation |

### Android (Kotlin)

| File:line | What it reads |
| --- | --- |
| `app/.../ui/currentnote/LineState.kt:101` | `unindent()` |
| `app/.../ui/currentnote/LineState.kt:113,143,172` | `toggleBullet`, `toggleCheckbox`, `toggleCheckboxState` |
| `app/.../ui/currentnote/util/IndentationUtils.kt:14-25` | `getIndentLevel()` |
| `app/.../ui/currentnote/util/LinePrefixes.kt:27,35,42,58,69` | Bullet/checkbox prefix helpers |
| `app/.../ui/currentnote/util/ClipboardParser.kt:49,70` | Internal + markdown paste |
| `app/.../ui/currentnote/util/BulletTextTransformer.kt:162` | Enter handler reads `leadingTabs` from previous line |
| `app/.../ui/currentnote/util/PasteHandler.kt:160` | Paste-shift indent |
| `app/.../ui/currentnote/selection/LineSelectionUtils.kt:81` | Selection-unindent guard |
| `app/.../ui/currentnote/util/TextLineUtils.kt:74` | `extractIndentation()` |
| `app/.../data/NoteRepository.kt:613` | **`planSave()` — derives parent stack from tabs** |
| `app/.../data/NoteRepository.kt:967` | `createMultiLineNote()` |
| `app/.../ui/currentnote/util/CompletedLineUtils.kt:11,70,73,123` | Completed-line block-depth and visibility (Android-only) |

### Notes from the reader audit

- No directive reads tabs directly. Directives consume reconstructed notes; depth doesn't surface to the DSL.
- The Firestore listener (`NoteStore`) doesn't parse tabs — it just replays what was written.
- All hierarchy is computed at save time from tabs (no precomputed parent cache exists today).
- `CompletedLineUtils` is Android-only. Either web has no equivalent or there's a pre-existing parity gap — flag for confirmation when implementing.

## Audit 2 — Tab-writers (all structural intent; no content tabs found)

Every place that writes a tab to line text (or to clipboard / export output).

### Web

- `web/src/editor/LineState.ts:59` — `indent()` prepends `'\t'`
- `web/src/editor/LineState.ts:65` — `unindent()` strips leading `'\t'`
- `web/src/hooks/useEditorLineKeyboard.ts:232-236` — Tab key handler routes to `indent()` / `unindent()`
- `web/src/editor/ClipboardParser.ts:202` — `buildLineText()` reconstructs `'\t'.repeat(line.indent) + bullet + content`
- `web/src/editor/PasteHandler.ts:186` — calls `buildLineText()` during paste
- `web/src/editor/EditorController.ts:52,68` — strips tabs for cut/reclaim content matching
- `web/src/editor/EditorController.ts:401, 562-579, 665-670` — `cutSelection` / `copySelection` use `getSelectedTextWithPrefix()` (clipboard export with tabs)
- `web/src/data/NoteReconstruction.ts:148` — adds `'\t'.repeat(childDepth)` when reconstructing under a deleted parent

### Android

- `app/.../ui/currentnote/LineState.kt:93,101` — `indent()` / `unindent()`
- `app/.../ui/currentnote/CurrentNoteScreen.kt:621-622` — space-key indent handler
- `app/.../ui/currentnote/util/ClipboardParser.kt:15` — `ParsedLine.toLineText()` reconstructs tabs + bullet + content
- `app/.../ui/currentnote/util/PasteHandler.kt:142` — uses `toLineText()` during paste
- `app/.../ui/currentnote/EditorController.kt:592` — strips tabs for cut reclaim
- `app/.../ui/currentnote/EditorController.kt:596, 783-788, 807` — cut/copy clipboard export
- `app/.../ui/currentnote/rendering/CompletedPlaceholderRow.kt:28` — `"\t".repeat(indentLevel)` for "(N completed)" placeholder
- `app/.../data/NoteReconstruction.kt:182` — same as web reconstruction

### Conclusion

Every tab write encodes hierarchy depth. No user-typed-tab-as-content cases exist. Clean migration boundary: each structural write becomes a parent-pointer mutation; clipboard export still emits tabs (but reads them from `parentLineId`-derived depth, not from text).

## Audit 3 — Undo system

Both platforms use **snapshot-based undo** (not intent-typed deltas).

### Current snapshot shape

**Web** — `web/src/editor/UndoManager.ts:10-15`:
```ts
interface UndoSnapshot {
  lineContents: string[]
  lineNoteIds: string[][]
  focusedLineIndex: number
  cursorPosition: number
}
```

**Android** — `app/.../ui/currentnote/undo/UndoSnapshot.kt:10-16`:
```kotlin
data class UndoSnapshot(
  val lineContents: List<String>,
  val focusedLineIndex: Int,
  val cursorPosition: Int,
  val createdAlarm: AlarmSnapshot? = null,
  val lineNoteIds: List<List<String>> = emptyList(),
)
```

### Recording & grouping

`CommandType` (web) / `OperationType` (Android) enums: `BULLET`, `CHECKBOX`, `INDENT`, `UNINDENT`, `MOVE`, `OTHER`. `recordCommand(type)` is called explicitly by `EditorController` ops. Consecutive INDENT/UNINDENT presses group into one undo step; BULLET/CHECKBOX presses are separate boundaries; MOVE consecutives group when affecting the same line range.

50-entry history. Baseline snapshot on note load.

### Phase 6 implications (correcting the Explore agent's claim)

The explore agent claimed reparenting is "absorbed automatically" because text changes capture indent. **Wrong** — once tabs leave text, `lineContents` no longer encodes hierarchy, so the snapshot needs a new field. Required changes:

- Add `parentLineIds: (string | null)[]` (or equivalent) to `UndoSnapshot` on both platforms.
- Add `REPARENT` to `CommandType` / `OperationType` for grouping behavior.
- Wire `EditorController.indentLine` / `unindentLine` through the new command type.

Snapshot capture/restore logic is still pure snapshot-comparison; no intent-typed delta logic needed.

## Audit 4 — Save flow

The central change. Both platforms' save planners are stack-based depth derivation from tab counts.

### Today

- `web/src/data/NoteRepository.ts:planSave` (lines 637–883) and Android equivalent `planSaveNoteWithChildren` (lines 558–812).
- Inputs: `trackedLines: NoteLine[]` (flat, with effective ids), `localBases: Map<string, string[]> | null` (3-way-merge anchors).
- Steps: parse tabs → build `parentOfLine[]` via stack → group children → fetch existing descendants → compute soft-delete set → 3-way-merge `containedNotes` for root + each real-id descendant → emit batch writes.
- Output: `SavePlan` with batch ops and `postSaveContainedNotes` map.
- **Assumes all lines belong to one parent note** (the root). Cross-note moves arrive as new sentinels in the destination.

### `Note` doc shape (no parent pointer per line today)

- Web (`web/src/data/Note.ts:4-40`): `parentNoteId`, `containedNotes: string[]`, `containedNotesBase`.
- Android (`app/.../data/Note.kt:6-49`): mirror.
- `NoteLine` is editor-runtime: `content: string` + `noteId: string`. Adding a parent-pointer field is low-risk at the type level but requires updating every constructor.

### Phase 6 structural changes

- Save planner stops deriving parent stack from tabs; reads `parentLineId` from tracked lines.
- Every descendant write stamps `parentLineId: effectiveId(parentOfLine[i])` (single new field per write).
- New invariant: a line's `parentLineId` must match which parent's `containedNotes` it appears in. Validate pre-save.
- New 3-way merge rule for the per-line `parentLineId` field (concurrent reparent tie-break).
- Soft-delete of a non-leaf line must cascade to descendants — currently only the named line is soft-deleted.

## Risks summary

1. **Undo snapshot schema change is required** (correcting the agent's claim that snapshots already cover it).
2. **3-way merge for parent pointers is new territory.** Today only `containedNotes` is merged; per-line `parentLineId` needs a defined tie-break and must remain consistent with `containedNotes` membership.
3. **`planSave` is the highest-risk single file.** Any code path that still parses tabs after migration will silently flip reparents back on the next save.
4. **`CompletedLineUtils` is Android-only.** Either web lacks the feature or there's a pre-existing parity gap to confirm.
5. **`EditorLine.tsx:65` runs a regex per render** for CSS indent — replacing it with a stored depth/parent is a net perf win but yet another reader to switch over.
6. **No "reparent" op exists today.** Cross-note moves are cut/paste. New `EditorController.indentLine` / `unindentLine` semantics, new undo command type, new save-flow field stamping.

## Open decisions (need confirmation before implementation)

### A. Parent-pointer vs children-pointer

- **Recommendation: parent-pointer (`parentLineId: string?` per line).** 1 write per re-parent. "Children of X" becomes a query but matches actual access patterns.
- Children-pointer would essentially extend `containedNotes` into a nested structure — 2 writes per move and partial overlap with existing `containedNotes` semantics.

### B. Storage of the parent pointer

- **B1 — On each line's own doc (`parentLineId: string?`):** matches per-line-doc invariant (memory `project_per_line_doc_foundational`), avoids contention on the root note doc.
- **B2 — Map on the containing note (`lineHierarchy: Map<lineId, parentLineId>`):** one field per subtree change, contention point at root.
- **Recommendation: B1.**

### C. Migration timing

- **C1 — Dual-read in clients, auto-migrate on first edit:** lower coordination risk; old-format notes still readable during transition. Trade-off: dual-read code carried until a follow-up cleanup commit.
- **C2 — One-shot Firestore migration after coordinated cross-platform cutover:** matches the plan as written; clean code state immediately; harder rollback.
- **Recommendation: C1** given single-user alpha.

### D. Phase 1 (Recycle) ordering

Phase 1 is independent of every other phase per the roadmap but Step 6 of the Phase 6 plan notes recycle's subtree handling is cleaner against real parent pointers. Confirm whether to defer Phase 1 until after Phase 6.

## Planned implementation entry point (once decisions are confirmed)

Steps from `docs/hierarchical-storage.md`:

1. Schema (Step 1) on Android first — type system surfaces issues earlier — then mirror to web.
2. Read path (Step 3) — `reconstructNoteLines` walks parent pointers, emits flat lines + depth-derived indent for the editor.
3. Save planner (Step 4 of audit, Step 1 here once schema lands) — switch `planSave` to read `parentLineId` instead of tab-counting. **Highest risk change; full test pass required.**
4. Structural indent/unindent (Step 4 of plan) — new `EditorController` methods, new undo command type, snapshot schema update.
5. Paste algorithm (Step 5 of plan).
6. Other structural ops (Step 6 of plan): backspace-merge cascade, move up/down, paste-replace, selection delete/cut subtree-aware.
7. Serialization out (Step 7 of plan) — clipboard/export re-adds tabs from stored depth.
8. Tests (Step 8 of plan).
9. Migration runtime (Step 9 of plan) — implementation depends on decision C.

## Sources

- Roadmap: `docs/hopper-roadmap.md`
- Phase plan: `docs/hierarchical-storage.md`
- Line identity contract: `docs/line-id-stability-catalog.md` and `CLAUDE.md` "Line identity invariant"
- Save flow today: `docs/save-robustness-architecture.md`
- Undo: `docs/undo-redo-architecture.md`, `app/.../ui/currentnote/requirements.md`
- Cross-platform parity: `docs/cross-platform-parity.md`, `docs/cross-platform-non-parity.md`
