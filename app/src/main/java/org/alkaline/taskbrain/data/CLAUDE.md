# Data layer (Android)

Repositories (`NoteRepository`, `AlarmRepository`, etc.), the notes cache (`NoteStore`, signal-listener + delta-pull — see `docs/note-sync-pull-migration.md`), the schema (`Note.kt`, `NoteState.kt`), and reconstruction helpers (`NoteReconstruction.kt`).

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
| `NoteStore.getRawNoteById(id)` | **first line only** (Firestore `content` field) | no |
| delta-pull / `noteFromFirestore` raw doc | **first line only** | no |
| `NoteStore.getNoteById(id)` | **full joined multi-line content** | yes (`updateContentIfChanged`) |
| `NoteStore.notes.value` / `_notes` | **full joined multi-line content** | yes |
| `directiveResults.viewNotes[*].content` | **full joined multi-line content** | yes |

The foundational invariant — "first line = parent note content; additional lines = contained child notes" — is what makes this asymmetry exist. The raw doc stores one line; reconstruction joins many docs into a multi-line string.

**The anti-pattern that broke this** (commit 581c5a1, "inline editor in flight fix"): authors aligning two sources of truth "to the same rawNotes snapshot" sometimes use `getRawNoteById(id).content` as a comparison anchor against `InlineEditSession.originalContent` (which is multi-line) or `editorState.text` (also multi-line). That's a shape mismatch *and* a staleness mismatch (raw doesn't see optimistic writes). It made every multi-line view-rendered inline session permanently dirty, and triggered a post-`markSaved` reload that dropped in-progress edits.

**Rule**: any code comparing or copying "the note's content" against an editor's text must use the **reconstructed** accessor (`getNoteById`, `notes.value`, directive `viewNotes`), or the joined-content projection of `getNoteLinesById`. The raw-doc `content` field is for per-doc Firestore work only.

Tests pinning this at three layers:
- Data: `NoteStoreTest` — content-shape asymmetry section (`getRawNoteById content is first line only`, etc.).
- Session construction: `InlineEditSessionTest` — `ensureSessionsForNotes creates non-dirty session for multi-line note`.
- End-to-end: `ViewDirectiveInlineSessionCleanFlowTest` — view directive renders multi-line child without corruption.

## Android-specific notes

**Snapshot parser** — `NoteStore.parseNote` routes through Firestore's POJO mapper via `doc.toObject(Note::class.java)?.copy(id = doc.id)`, so new fields on `Note` are picked up automatically by reflection. Don't reintroduce a hand-rolled `Map<String, Any>` extractor here — the schema and the parser silently drift apart, and the symptom is "deleted-parent reconstruction shows only the first line + Fix button" (we hit this once with `deletionBatchId`).

**Soft-delete batches** — `softDeleteNote` and the editor save path stamp a `deletionBatchId` of the form `<source>_<uuid>` (see `DeletionSource.kt`). The reconstruction filter accepts same-batch deleted children when the parent itself is deleted (so a deleted note can still be viewed with its structure intact); older-deleted descendants stay excluded because their batchId differs. `undeleteNote` reads the root's authoritative state from Firestore (not NoteStore — the listener can lag), then restores only descendants whose `deletionBatchId` matches.

**Centralized signal bump** — every write path that touches `notes/{id}` must fire `UserDocSignal.bump(db, uid)` after the successful commit so other clients' NoteStores trigger a delta pull. `NoteRepository.commitInBatches` already does this for batched writes; `createNote`, `createMultiLineNote`, `updateShowCompleted`, and `NoteRepositoryOperations` (the DSL surface) do it inline. Adding a new write path means adding a bump — otherwise the change is invisible to other clients until they happen to foreground and trip the once-per-session count() check.
