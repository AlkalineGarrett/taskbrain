# Data guidance migration record

**Codebase is migrated to target schema (Landings 1a, 1b, and 2 done 2026-05-25 / 2026-05-26).** Every raw Firestore record is `NoteBranch` with `selfLine` (first-line-only) / `children` / `parentId` / `rootId` / `childrenBase` fields. The reconstructed projection is a distinct user-facing `Note` type with `text` (joined multi-line) and `lines: List<NoteLine>?` (per-line, null when reconstruction healed). `NoteLine.branchId` is always a real doc id — new lines get one at creation via `BranchId.allocate` (`BranchId.kt`); there is no sentinel scheme (removed). NoteStore accessors: `getBranch` returns `NoteBranch?`, `getNote` returns `Note?`, `updateNoteText` mutates `Note.text` (the old D6 `.lines` lag is gone — real ids let `pushSavedLines` keep `.text`/`.lines` in lockstep), `snapshotChildrenBases` / `getDescendantBranchIds` unchanged. NoteRepository surface: `saveNote` / `saveNotes` / `saveNoteFromText` / `loadNote` / `loadNoteAwait` (returns `Result<Note>`). InlineEditSession uses `savedBaseline` / `resetBaseline` / `text` / `childrenBases` / `refreshChildrenBase`. SaveResult/SavePlan/SaveContext use `postSaveChildren` / `survivingBranchIds` / `globalSurvivingBranchIds` (no `createdBranchIds` — save mints no new ids). **The 581c5a1 conflation is structurally impossible** — mixing `NoteBranch.selfLine` (first-line-only) with `Note.text` (joined) is a compile error. See [`docs/archive/note-types-migration-plan.md`](note-types-migration-plan.md).

### The current-code anti-pattern (581c5a1 case study)

Different types with different shape and freshness semantics. Landing 1b made these distinct types so the contract is enforced by the compiler:

| accessor | return type | content shape | reflects optimistic writes? |
| --- | --- | --- | --- |
| `NoteStore.getBranch(branchId)` | `NoteBranch?` | `.selfLine` is **first line only** (the Firestore-stored field) | no |
| delta-pull / `noteFromFirestore` raw doc | `NoteBranch` | `.selfLine` is **first line only** | no |
| `NoteStore.getNote(noteId)` | `Note?` | `.text` is **full joined multi-line content**; `.lines` is the per-line projection (null on heal) | yes (via `updateNoteText`) |
| `NoteStore.notes.value` / `_notes` | `List<Note>` | `.text` is **full joined multi-line content** | yes |
| `directiveResults.viewNotes[*].text` | `Note` (in `ViewVal.notes: List<Note>`) | **full joined multi-line content** | yes |

Commit 581c5a1 ("inline editor in flight fix") aligned both sides of a session-sync comparison "to the same raw-branches snapshot," using `getBranch(id).selfLine` as the comparison anchor against `InlineEditSession.savedBaseline` (multi-line). Two compounding mismatches — shape (first-line vs. joined) and staleness (raw doesn't see optimistic writes) — made every multi-line view-rendered inline session permanently dirty, triggering a post-`markSaved` reload that dropped in-progress edits.

**Rule**: editor-text comparisons use the reconstructed view (`getNote(noteId)?.text` — joined-content); per-doc Firestore work uses `getBranch(branchId)?.selfLine`. The two return different types now; the compiler rejects the 581c5a1 mistake.

Tests pinning this at three layers:
- Data: `NoteStoreTest` — content-shape asymmetry section.
- Session construction: `InlineEditSessionTest` — `ensureSessionsForNotes creates non-dirty session for multi-line note`.
- End-to-end: `ViewDirectiveInlineSessionCleanFlowTest` — view directive renders multi-line child without corruption.
