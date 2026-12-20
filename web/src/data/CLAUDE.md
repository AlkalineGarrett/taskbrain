# Data layer (web)

Repositories (`NoteRepository.ts`, etc.), the notes cache (`NoteStore.ts`, signal-listener + delta-pull — see `docs/archive/note-sync-pull-migration.md`), the schema (`Note.ts`, `NoteState.ts`), and reconstruction helpers (`NoteReconstruction.ts`).

## Cross-platform principles (load these too)

@docs/note-types.md
@docs/firestore-efficiency.md
@docs/live-cross-platform-sync.md
@docs/cross-platform-parity.md
@docs/cross-platform-non-parity.md
@docs/line-id-stability-catalog.md

## Core type vocabulary: `docs/note-types.md`

**Read `docs/note-types.md` before touching `noteStore` accessors or any code that compares "the note's content" against an editor's text.** That doc is the authoritative reference for three types — `Note` (user-facing whole), `NoteBranch` (one Firestore doc), `NoteLine` (one rendered line) — and the `noteId` vs `branchId` identity convention.

## Current data-layer contracts

`NoteBranch` contains persisted single-line fields; `Note` contains reconstructed joined text and structured lines. Compare editor content against `Note`, not `NoteBranch.selfLine`. Both main and inline sessions use structural line identities and update text/lines together through optimistic structured pushes.

Real branch IDs exist before persistence. `EditorState.savedBranchIds` tracks loaded/saved identities; the repository checks document existence in `NoteStore`. Refresh session merge baselines from `SaveResult.postSaveChildren`, not a possibly delayed store echo.

## Web-specific notes

**Soft-delete batches** — `softDeleteNote` and the editor save path stamp a `deletionBatchId` of the form `<source>_<uuid>` (see `DeletionSource.ts`). The reconstruction filter accepts same-batch deleted children when the parent itself is deleted; older-deleted descendants stay excluded. `undeleteNote` reads the root's authoritative state from Firestore directly (not NoteStore — listeners can lag), then restores only descendants whose `deletionBatchId` matches via a `where('deletionBatchId', '==', rootBatchId)` query.

**`noteFromFirestore` parses every schema field explicitly.** When you add a field on `NoteBranch`, also add it here. (Compile won't catch a missing line because `noteFromFirestore` returns `NoteBranch` and any missing field falls back to its declared default.) Similar discipline holds on the Android side — see `app/src/main/java/org/alkaline/taskbrain/data/CLAUDE.md`.

**Centralized signal bump** — every write path that touches `notes/{id}` must fire `UserDocSignal.bump(db, uid)` after the successful commit so other clients' NoteStores trigger a delta pull. `NoteRepository.commitInBatches` already does this for batched writes; `createNote`, `createMultiLineNote`, `hardDeleteAllSoftDeleted`, and `NoteRepositoryOperations` (the DSL surface) do it inline. Adding a new write path means adding a bump — otherwise the change is invisible to other clients until they happen to foreground and trip the once-per-attach count() check.

**Hard delete is special.** The delta pull filter `updatedAt > lastSync` can't observe a vanished doc. `hardDeleteAllSoftDeleted` calls `noteStore.removeFromRawNotes(ids)` directly so the calling client's UI updates immediately; remote clients pick up the divergence at the next attach via the count() detection path.

**Idle detach keeps data; sign-out drops it.** A lifecycle stop (tab idle) calls each lifecycle-bound repo's `detach()`, which stops listeners but keeps the last-known data — the editor keeps rendering while asleep, and lookups (host notes, collapse settings) must keep resolving until the next attach's pull replaces them. Dropping an account's data is `clearAccount()`, called for every repo by `clearAccountData` (`firebase/bootstrap.ts`) on sign-out or account change; a new repo must implement both.

**Sign-out ends every listener first** — `useAuth.signOut` stops `firestoreLifecycle` (detaching every lifecycle-bound repo) and calls `clearAccountData()` before `signOut(auth)`, then restarts it. A sign-out from outside the app (revoked token, another tab) clears account data and restarts the lifecycle too (`endSessionOnSignOut` in `firebase/bootstrap.ts`, which also handles an account switch). A new listener owner must be lifecycle-bound (`firebase/bootstrap.ts`) or detached by one; `SignOutFlow.spec.ts` asserts `liveListenerLabels()` is empty after both kinds of sign-out.
