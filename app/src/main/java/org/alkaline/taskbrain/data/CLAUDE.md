# Data layer (Android)

Repositories (`NoteRepository`, `AlarmRepository`, etc.), the notes cache (`NoteStore`, signal-listener + delta-pull — see `docs/note-sync-pull-migration.md`), the schema (`Note.kt`, `NoteState.kt`), and reconstruction helpers (`NoteReconstruction.kt`).

## Cross-platform principles (load these too)

@docs/note-types.md
@docs/firestore-efficiency.md
@docs/live-cross-platform-sync.md
@docs/cross-platform-parity.md
@docs/cross-platform-non-parity.md
@docs/line-id-stability-catalog.md

## Core type vocabulary: `docs/note-types.md`

**Read `docs/note-types.md` before touching `NoteStore` accessors or any code that compares "the note's content" against an editor's text.** That doc is the authoritative reference for three types — `Note` (user-facing whole), `NoteBranch` (one Firestore doc), `NoteLine` (one rendered line) — and the `noteId` vs `branchId` identity convention.

**Codebase is mid-migration (Landing 1a done 2026-05-25).** All mechanical renames have landed: every raw Firestore record is now `NoteBranch`, fields are `selfLine`/`children`/`parentId`/`rootId`/`childrenBase`, `NoteLine.branchId` exists, `BranchIdSentinel` exists, NoteStore accessors are renamed (`getBranch`, `getNote`, `updateNoteText`, `snapshotChildrenBases`, `getDescendantBranchIds`). **What's NOT yet landed**: the new user-facing `Note` type as a *distinct shape* from `NoteBranch`. The reconstructed projection returned by `getNote(noteId)` is still a `NoteBranch` with the joined multi-line content squatting on `selfLine`. So the conflation 581c5a1 surfaced is still there — wearing the renamed `NoteBranch` label. Landing 1b finishes the job; see [`docs/note-types-migration-plan.md`](../../../../../../../docs/note-types-migration-plan.md) §Landing 1b.

### The current-code anti-pattern (581c5a1 case study)

Same `NoteBranch.selfLine` field name, **different shape and freshness semantics** depending on which accessor produced the NoteBranch:

| accessor | `selfLine` shape | reflects optimistic writes? |
| --- | --- | --- |
| `NoteStore.getBranch(branchId)` | **first line only** (the Firestore-stored field) | no |
| delta-pull / `noteFromFirestore` raw doc | **first line only** | no |
| `NoteStore.getNote(noteId)` | **full joined multi-line content** (reconstructed) | yes (via `updateNoteText`) |
| `NoteStore.notes.value` / `_notes` | **full joined multi-line content** | yes |
| `directiveResults.viewNotes[*].selfLine` | **full joined multi-line content** | yes |

Commit 581c5a1 ("inline editor in flight fix") aligned both sides of a session-sync comparison "to the same raw-branches snapshot," using `getBranch(id).selfLine` as the comparison anchor against `InlineEditSession.originalContent` (multi-line). Two compounding mismatches — shape (first-line vs. joined) and staleness (raw doesn't see optimistic writes) — made every multi-line view-rendered inline session permanently dirty, triggering a post-`markSaved` reload that dropped in-progress edits.

**Rule**: editor-text comparisons use the reconstructed view (`getNote(noteId).selfLine` — joined-content shape; will be `getNote(noteId).text` after Landing 1b introduces the new `Note` type); per-doc Firestore work uses `getBranch(branchId)`. The two return the same type today (`NoteBranch`) but carry different semantics; Landing 1b makes them different types.

Tests pinning this at three layers:
- Data: `NoteStoreTest` — content-shape asymmetry section.
- Session construction: `InlineEditSessionTest` — `ensureSessionsForNotes creates non-dirty session for multi-line note`.
- End-to-end: `ViewDirectiveInlineSessionCleanFlowTest` — view directive renders multi-line child without corruption.

## Android-specific notes

**Snapshot parser** — `NoteStore.parseNote` routes through Firestore's POJO mapper via `doc.toObject(Note::class.java)?.copy(id = doc.id)`, so new fields on `Note` are picked up automatically by reflection. Don't reintroduce a hand-rolled `Map<String, Any>` extractor here — the schema and the parser silently drift apart, and the symptom is "deleted-parent reconstruction shows only the first line + Fix button" (we hit this once with `deletionBatchId`).

**Soft-delete batches** — `softDeleteNote` and the editor save path stamp a `deletionBatchId` of the form `<source>_<uuid>` (see `DeletionSource.kt`). The reconstruction filter accepts same-batch deleted children when the parent itself is deleted (so a deleted note can still be viewed with its structure intact); older-deleted descendants stay excluded because their batchId differs. `undeleteNote` reads the root's authoritative state from Firestore (not NoteStore — the listener can lag), then restores only descendants whose `deletionBatchId` matches.

**Centralized signal bump** — every write path that touches `notes/{id}` must fire `UserDocSignal.bump(db, uid)` after the successful commit so other clients' NoteStores trigger a delta pull. `NoteRepository.commitInBatches` already does this for batched writes; `createNote`, `createMultiLineNote`, `updateShowCompleted`, and `NoteRepositoryOperations` (the DSL surface) do it inline. Adding a new write path means adding a bump — otherwise the change is invisible to other clients until they happen to foreground and trip the once-per-session count() check.
