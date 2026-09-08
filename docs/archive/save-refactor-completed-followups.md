# Completed save refactor follow-ups

## Phase 8 (done — kept here for context)

- **`updateFromText` migration and deletion** — completed. ~340 mechanical
  call-site replacements moved tests to a new `EditorState.initFromText`
  test helper (in `EditorStateTestHelpers.kt`); 4 redundant reconciliation
  tests in `NoteIdPropagationTest` were dropped (covered by
  `LineReconciliationTest`); production `updateFromText` is gone.

## Phase 9 (done — kept here for context)

- **Per-descendant 3-way merge for `containedNotes`** — completed. Phase 4's
  merge now runs uniformly at every depth instead of just the root.
  - `NoteStore.snapshotChildrenBases(rootId)` captures `containedNotes` for
    the root + every live descendant in a single map (keyed by id).
  - `SaveItem.childrenBases: Map<id, base>` replaces the previous
    `localBase + descendantBases` split — root and descendants travel as
    one anchor; null on legacy paths (RecoverScreen, etc.).
  - `findConcurrentSubtree` takes the same map and BFS-expands seeds drawn
    from every anchored parent — concurrent additions another client made
    under any depth are kept alive instead of soft-deleted by our save.
  - The merge loop runs once over `childrenOfLine`, producing a uniform
    `mergedContained: string[][]` that the root write and the descendant
    write loop both consume. Sentinel (new) lines fall through to the
    local list. `containedNotesBase` is stamped per-doc whenever an
    anchor exists for that id.
  - Captured + refreshed in `useEditor` / `InlineEditSession` (web) and
    `CurrentNoteViewModel` / `InlineEditSession` (Android), threaded
    through `useSaveCoordinator` (web) / `saveAll` (Android) as a single
    field per layer.

A few observations from the cleanup pass that became their own follow-ups:

- **`snapshotChildrenBases` is O(total live notes) per call.** Every edit-session
  start and every successful save calls it; `getDescendantIds` scans the
  whole `branches` map. For workspaces with M total notes and a root with N
  descendants, that's O(M) + O(N) per save. A precomputed `id → descendantIds`
  index on `NoteStore` (invalidated on listener delta) would reduce both
  this and `findConcurrentSubtree`'s BFS-index rebuild. **Low** until
  profiling flags it on a real workspace.

## Cleanup pass (after Phase 8 — done, kept for context)

The following items from earlier sections were resolved:

- **Phase 1**: Note.ts type-style migration (`?: T | null` → required), nullTrace allocation parity (web now lazy).
- **Phase 2**: Group B state-literal sweep (now `NoteState.DELETED`/`CUT_DELETE` everywhere except tests verifying the on-wire format).
- **Phase 3**: `persistHandler` → `mainHandler` rename on Android.
- **Phase 4**: `editorState` dropped from `useSaveCoordinator` interface; `findConcurrentSubtree` API symmetry.
- **Phase 5**: `planSave` parameter sprawl bundled into `SaveContext`.
- **Phase 6**: `alert()` in RecoverScreen replaced with in-page error banner.
- **Phase 7**: stringly-typed `state` literals at remaining read/write sites swept to `NoteState` constants (including the soft-delete write payloads, the `hardDeleteAllSoftDeleted` query, and `filterTopLevelNotes` `!= "deleted"` that pre-dated even Phase 1's Group A migration).

A few observations from the cleanup pass that became their own follow-ups:

- **`window.alert()` still called from `CommandBar.tsx:59` and
  `useEditorLineKeyboard.ts:129`** for paste failures — same pattern as
  the RecoverScreen call replaced in this pass. A shared `<ErrorBanner>`
  component would dedupe these and the existing
  `saveErrorBanner`/`saveErrorDismiss` styles in `NoteEditorScreen.module.css`
  + `RecoverScreen.module.css`. **Low.**

- **`SaveContext` interface/data class doc comment is byte-identical
  across web and Android.** Cross-platform parity by design (per
  CLAUDE.md), but worth watching for drift. **Low.**
