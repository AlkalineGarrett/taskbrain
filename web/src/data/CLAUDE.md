# Data layer (web)

Repositories (`NoteRepository.ts`, etc.), the notes cache (`NoteStore.ts`, signal-listener + delta-pull — see `docs/note-sync-pull-migration.md`), the schema (`Note.ts`, `NoteState.ts`), and reconstruction helpers (`NoteReconstruction.ts`).

## Cross-platform principles (load these too)

@docs/note-types.md
@docs/firestore-efficiency.md
@docs/live-cross-platform-sync.md
@docs/cross-platform-parity.md
@docs/cross-platform-non-parity.md
@docs/line-id-stability-catalog.md

## Core type vocabulary: `docs/note-types.md`

**Read `docs/note-types.md` before touching `noteStore` accessors or any code that compares "the note's content" against an editor's text.** That doc is the authoritative reference for three types — `Note` (user-facing whole), `NoteBranch` (one Firestore doc), `NoteLine` (one rendered line) — and the `noteId` vs `branchId` identity convention.

**Codebase is mid-migration from older vocabulary.** Current code still uses `Note` for raw Firestore records, `Note.content` for both first-line-only (on raw) and full multi-line (on reconstructed), `NoteLine.noteId` for what should be `branchId`, etc. The doc's rename table is the bridge: align new code to the target names; mirror the target when touching adjacent surface area.

### The current-code anti-pattern (581c5a1 case study)

Same `Note.content` field name, **different shape and freshness semantics** depending on which accessor produced the Note:

| accessor (current name → target name) | `content` shape | reflects optimistic writes? |
| --- | --- | --- |
| `noteStore.getRawNoteById(id)` → `getBranch(branchId).selfLine` | **first line only** | no |
| delta-pull / `noteFromFirestore` raw doc | **first line only** | no |
| `noteStore.getNoteById(id)` → `getNote(noteId).text` | **full joined multi-line content** | yes (via `updateContentIfChanged` → target `updateNoteText`) |
| `noteStore.notes.value` / `reconstructedNotes` → `noteStore.notes` | **full joined multi-line content** | yes |
| directive `viewNotes[*].content` → `viewNotes[*].text` | **full joined multi-line content** | yes |

Commit 581c5a1 ("inline editor in flight fix") aligned both sides of a session-sync comparison "to the same rawNotes snapshot," using `getRawNoteById(id).content` as the comparison anchor against `InlineEditSession.getOriginalContent()` (multi-line). Two compounding mismatches — shape (first-line vs. joined) and staleness (raw doesn't see optimistic writes) — made every multi-line view-rendered inline session permanently dirty, triggering a post-`markSaved` reload that dropped in-progress edits.

**Rule** (target vocabulary): editor-text comparisons use the `Note` view (`getNote(noteId).text` or equivalent); per-doc Firestore work uses the `NoteBranch` view (`getBranch(branchId)`). The two are not interchangeable.

Tests pinning this at two layers (Android also has an emulator end-to-end pin):
- Data: `NoteStore.test.ts` — content-shape asymmetry section.
- Session sync: `InlineSessionManager.test.ts` — `post-save: optimistic update + markSaved + directive re-eval is a no-op`.

## Web-specific notes

**Soft-delete batches** — `softDeleteNote` and the editor save path stamp a `deletionBatchId` of the form `<source>_<uuid>` (see `DeletionSource.ts`). The reconstruction filter accepts same-batch deleted children when the parent itself is deleted; older-deleted descendants stay excluded. `undeleteNote` reads the root's authoritative state from Firestore directly (not NoteStore — listeners can lag), then restores only descendants whose `deletionBatchId` matches via a `where('deletionBatchId', '==', rootBatchId)` query.

**`noteFromFirestore` parses every schema field explicitly.** When you add a field on `Note`, also add it here. (Compile won't catch a missing line because `noteFromFirestore` returns `Note` and any missing field falls back to its declared default.) Similar discipline holds on the Android side — see `app/src/main/java/org/alkaline/taskbrain/data/CLAUDE.md`.

**Centralized signal bump** — every write path that touches `notes/{id}` must fire `UserDocSignal.bump(db, uid)` after the successful commit so other clients' NoteStores trigger a delta pull. `NoteRepository.commitInBatches` already does this for batched writes; `createNote`, `createMultiLineNote`, `updateShowCompleted`, `hardDeleteAllSoftDeleted`, and `NoteRepositoryOperations` (the DSL surface) do it inline. Adding a new write path means adding a bump — otherwise the change is invisible to other clients until they happen to foreground and trip the once-per-attach count() check.

**Hard delete is special.** The delta pull filter `updatedAt > lastSync` can't observe a vanished doc. `hardDeleteAllSoftDeleted` calls `noteStore.removeFromRawNotes(ids)` directly so the calling client's UI updates immediately; remote clients pick up the divergence at the next attach via the count() detection path.
