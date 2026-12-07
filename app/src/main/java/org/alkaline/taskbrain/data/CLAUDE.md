# Data layer (Android)

Repositories (`NoteRepository`, `AlarmRepository`, etc.), the notes cache (`NoteStore`, signal-listener + delta-pull — see `docs/archive/note-sync-pull-migration.md`), the schema (`NoteBranch.kt`, `NoteState.kt`), and reconstruction helpers (`NoteReconstruction.kt`).

## Cross-platform principles (load these too)

@docs/note-types.md
@docs/firestore-efficiency.md
@docs/live-cross-platform-sync.md
@docs/cross-platform-parity.md
@docs/cross-platform-non-parity.md
@docs/line-id-stability-catalog.md

## Core type vocabulary: `docs/note-types.md`

**Read `docs/note-types.md` before touching `NoteStore` accessors or any code that compares "the note's content" against an editor's text.** That doc is the authoritative reference for three types — `Note` (user-facing whole), `NoteBranch` (one Firestore doc), `NoteLine` (one rendered line) — and the `noteId` vs `branchId` identity convention.

## Current data-layer contracts

`NoteBranch` contains persisted single-line fields; `Note` contains reconstructed joined text and structured lines. Compare editor content against `Note`, not `NoteBranch.selfLine`. Both main and inline sessions use structural line identities and update text/lines together through optimistic structured pushes.

Real branch IDs exist before persistence. `EditorState.savedBranchIds` tracks loaded/saved identities; the repository checks document existence in `NoteStore`. Refresh session merge baselines from `SaveResult.postSaveChildren`, not a possibly delayed store echo.

## Android-specific notes

**Snapshot parser** — `NoteStore.parseNote` routes through Firestore's POJO mapper via `doc.toObject(NoteBranch::class.java)?.copy(id = doc.id)`, so new fields on `NoteBranch` are picked up automatically by reflection.

**Soft-delete batches** — `softDeleteNote` and the editor save path stamp a `deletionBatchId` of the form `<source>_<uuid>` (see `DeletionSource.kt`). The reconstruction filter accepts same-batch deleted children when the parent itself is deleted (so a deleted note can still be viewed with its structure intact); older-deleted descendants stay excluded because their batchId differs. `undeleteNote` reads the root's authoritative state from Firestore (not NoteStore — the listener can lag), then restores only descendants whose `deletionBatchId` matches.

**Centralized signal bump** — every write path that touches `notes/{id}` must fire `UserDocSignal.bump(db, uid)` after the successful commit so other clients' NoteStores trigger a delta pull. `NoteRepository.commitInBatches` already does this for batched writes; `createNote`, `createMultiLineNote`, and `NoteRepositoryOperations` (the DSL surface) do it inline. Adding a new write path means adding a bump — otherwise the change is invisible to other clients until they happen to foreground and trip the once-per-session count() check.

**Sign-out ends every listener first** — anything that attaches a Firestore listener (or holds account data) implements `SessionScoped` and calls `SignedInSession.register(this)`; sign-out calls `SignedInSession.end()` before `auth.signOut()`. `FirestoreIoGuardTest` fails if a file attaches a listener without registering; `SignOutFlowTest` asserts `LiveListeners.labels()` is empty after sign-out.
