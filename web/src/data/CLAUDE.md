# Data layer (web)

Repositories (`NoteRepository.ts`, etc.), the notes cache (`NoteStore.ts`, signal-listener + delta-pull — see `docs/note-sync-pull-migration.md`), the schema (`Note.ts`, `NoteState.ts`), and reconstruction helpers (`NoteReconstruction.ts`).

## Cross-platform principles (load these too)

@docs/firestore-efficiency.md
@docs/live-cross-platform-sync.md
@docs/cross-platform-parity.md
@docs/cross-platform-non-parity.md
@docs/line-id-stability-catalog.md

## Cross-cutting: `Note.content` has two meanings — don't conflate them

Same field name, **different shape and freshness semantics** depending on which accessor produced the Note:

| accessor | `content` shape | reflects optimistic writes? |
| --- | --- | --- |
| `noteStore.getRawNoteById(id)` | **first line only** (Firestore `content` field) | no |
| delta-pull / `noteFromFirestore` raw doc | **first line only** | no |
| `noteStore.getNoteById(id)` | **full joined multi-line content** | yes (`updateContentIfChanged`) |
| `noteStore.notes.value` / `reconstructedNotes` | **full joined multi-line content** | yes |
| directive `viewNotes[*].content` | **full joined multi-line content** | yes |

The foundational invariant — "first line = parent note content; additional lines = contained child notes" — is what makes this asymmetry exist. The raw doc stores one line; reconstruction joins many docs into a multi-line string.

**The anti-pattern that broke this** (commit 581c5a1, "inline editor in flight fix"): authors aligning two sources of truth "to the same rawNotes snapshot" sometimes use `getRawNoteById(id).content` as a comparison anchor against `InlineEditSession.getOriginalContent()` (which is multi-line) or `editorState.text` (also multi-line). That's a shape mismatch *and* a staleness mismatch (raw doesn't see optimistic writes). It made every multi-line view-rendered inline session permanently dirty, and triggered a post-`markSaved` reload that dropped in-progress edits.

**Rule**: any code comparing or copying "the note's content" against an editor's text must use the **reconstructed** accessor (`getNoteById`, `notes.value`, directive `viewNotes`), or the joined-content projection of `getNoteLinesById`. The raw-doc `content` field is for per-doc Firestore work only.

Tests pinning this at two layers (Android also has an emulator end-to-end pin):
- Data: `NoteStore.test.ts` — content-shape asymmetry section (`getRawNoteById.content is the first line only`, etc.).
- Session sync: `InlineSessionManager.test.ts` — `post-save: optimistic update + markSaved + directive re-eval is a no-op`.

## Web-specific notes

**Soft-delete batches** — `softDeleteNote` and the editor save path stamp a `deletionBatchId` of the form `<source>_<uuid>` (see `DeletionSource.ts`). The reconstruction filter accepts same-batch deleted children when the parent itself is deleted; older-deleted descendants stay excluded. `undeleteNote` reads the root's authoritative state from Firestore directly (not NoteStore — listeners can lag), then restores only descendants whose `deletionBatchId` matches via a `where('deletionBatchId', '==', rootBatchId)` query.

**`noteFromFirestore` parses every schema field explicitly.** When you add a field on `Note`, also add it here. (Compile won't catch a missing line because `noteFromFirestore` returns `Note` and any missing field falls back to its declared default.) Similar discipline holds on the Android side — see `app/src/main/java/org/alkaline/taskbrain/data/CLAUDE.md`.

**Centralized signal bump** — every write path that touches `notes/{id}` must fire `UserDocSignal.bump(db, uid)` after the successful commit so other clients' NoteStores trigger a delta pull. `NoteRepository.commitInBatches` already does this for batched writes; `createNote`, `createMultiLineNote`, `updateShowCompleted`, `hardDeleteAllSoftDeleted`, and `NoteRepositoryOperations` (the DSL surface) do it inline. Adding a new write path means adding a bump — otherwise the change is invisible to other clients until they happen to foreground and trip the once-per-attach count() check.

**Hard delete is special.** The delta pull filter `updatedAt > lastSync` can't observe a vanished doc. `hardDeleteAllSoftDeleted` calls `noteStore.removeFromRawNotes(ids)` directly so the calling client's UI updates immediately; remote clients pick up the divergence at the next attach via the count() detection path.
