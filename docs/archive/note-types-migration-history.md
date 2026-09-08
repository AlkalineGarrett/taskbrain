# Note Types Migration History

## Status: all landings complete

As of 2026-05-26, Landings 1a (mechanical renames), 1b (architectural — new user-facing `Note` type), and 2 (auxiliary renames) are all done on both platforms. The vocabulary in *code* fully matches the target schema:

- `NoteBranch` (type) ✓ — every raw Firestore record is a `NoteBranch`
- `NoteBranch` fields (`selfLine`, `children`, `parentId`, `rootId`, `childrenBase`) ✓
- `Note` (user-facing whole) ✓ — distinct type with `text` (joined) and `lines: List<NoteLine>?` (null-on-fix)
- `NoteReconstruction` returns `Note` ✓
- `NoteStore._notes: List<Note>` ✓ ; `getNote(): Note?` ✓
- `getNoteLinesById` deleted ✓ — callers go through `getNote(id)?.lines`
- `NoteLine.branchId` ✓
- `LineState.branchIds` ✓
- `BranchIdSentinel` ✓
- `NoteStore` accessors (`branches`, `getBranch`, `getNote`, `updateNoteText`, `snapshotChildrenBases`, `getDescendantBranchIds`) ✓
- **The 581c5a1 conflation is now structurally impossible** — mixing `NoteBranch.selfLine` (first-line-only) with `Note.text` (joined) is a compile error.

Landings 1a + 1b + 2 are done. The full target schema is in place: InlineEditSession uses `savedBaseline` / `resetBaseline` / `text` / `childrenBases` / `refreshChildrenBase`; NoteRepository exposes `saveNote` / `saveNotes` / `saveNoteFromText` / `loadNote` / `loadNoteAwait` (returns `Result<Note>`); SaveResult/SavePlan/SaveContext use `createdBranchIds` / `postSaveChildren` / `survivingBranchIds` / `globalSurvivingBranchIds`. Documented in [`archive/note-types-migration-plan.md`](note-types-migration-plan.md).

Rename mapping for anything still using old names:

| target | current code | status |
|---|---|---|
| `NoteBranch` (type) | `NoteBranch` ✓ | landed |
| `NoteBranch.selfLine` | `NoteBranch.selfLine` ✓ | landed |
| `NoteBranch.children` | `NoteBranch.children` ✓ | landed |
| `NoteBranch.parentId` | `NoteBranch.parentId` ✓ | landed |
| `NoteBranch.rootId` | `NoteBranch.rootId` ✓ | landed |
| `NoteBranch.childrenBase` | `NoteBranch.childrenBase` ✓ | landed |
| `Note` (the user-facing whole, distinct type) | `Note` ✓ — distinct data class | landed |
| `Note.text` (full joined-lines content) | `Note.text` ✓ | landed |
| `Note.lines: List<NoteLine>?` | `Note.lines` ✓ — null when reconstruction healed (mirrors the old null-on-fix contract) | landed |
| `NoteLine.branchId` | `NoteLine.branchId` ✓ | landed |
| `BranchIdSentinel` | `BranchIdSentinel` ✓ | landed |
| `branchId` (variable / parameter name) | `branchId` ✓ (in the per-line identity layer) | landed |
| `noteId` (variable / parameter name) | `noteId` ✓ — unchanged, correct for whole-Note id | landed |
| `NoteStore.branches` | `NoteStore.branches` ✓ (private field) | landed |
| `NoteStore.notes: StateFlow<List<Note>>` | `NoteStore.notes` ✓ | landed |
| `NoteStore.getBranch(branchId)` | `NoteStore.getBranch(noteId)` ✓ (param kept as `noteId`; either reads fine here) | landed |
| `NoteStore.getNote(noteId): Note?` | `NoteStore.getNote(noteId): Note?` ✓ | landed |
| `NoteStore.updateNoteText(noteId, text)` | `NoteStore.updateNoteText(noteId, text)` ✓ (web); `(noteId, text)` ✓ (Android) | landed |
| `getNoteLinesById` deleted | deleted on both platforms ✓ — callers use `getNote(id)?.lines` | landed |
| `InlineEditSession.savedBaseline` | `InlineEditSession.savedBaseline` ✓ | landed |
| `InlineEditSession.resetBaseline(text)` | `InlineEditSession.resetBaseline(text)` ✓ | landed |
| `InlineEditSession.text` (Android) / `getSavedBaseline()` (web) | landed ✓ | landed |
| `InlineEditSession.childrenBases` / `refreshChildrenBase(postSaveChildren)` | landed ✓ | landed |
| `NoteRepository.saveNote` / `saveNotes` / `saveNoteFromText` | landed ✓ | landed |
| `NoteRepository.loadNote` / `loadNoteAwait(): Result<Note>` | landed ✓ | landed |
| `SaveResult.createdBranchIds` / `postSaveChildren` | landed ✓ | landed |
| `SavePlan.survivingBranchIds` / `createdBranchIds` / `postSaveChildren` | landed ✓ | landed |
| `SaveContext.globalSurvivingBranchIds` | landed ✓ | landed |
