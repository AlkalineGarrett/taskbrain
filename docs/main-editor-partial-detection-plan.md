# Main editor partial-detection convergence — plan

Self-contained execution plan. Delete this file once steps 1–4 land.

## Background

The recent content-drop incident hit the **inline** editor: a session initialized from a partial NoteStore (parent + only some `containedNotes` children, others still in flight from delta-pull), the user typed in lines that happened to match the not-yet-arrived children's content, save tried to allocate fresh docs and delete the existing ones, content-drop guard caught it.

Fixes already landed for the inline path (Android + web):
- `NoteStore.awaitNoteLoaded` walks the full `containedNotes` tree (not just the parent doc).
- `NoteRepository.loadNoteLinesAwait` falls through to a Firestore one-shot that **bypasses NoteStore** when `awaitNoteLoaded` times out — the old fallback (`loadNoteWithChildren`) would short-circuit back to the same partial NoteStore.
- Inline reload effect aligned to use NoteStore as the comparison anchor + `LocalSaveInFlight` (Android) / `ActiveEditorContext.isSaveInFlight` (web) guard.

The **main** editor's load path (`loadNoteWithChildren`) has the same in-flight failure mode but hasn't been hit yet — its wait condition (`NoteStore.isLoaded()`) is global and stricter than the inline pre-fix, so partial-tree exposure is narrower. Still real. See `docs/main-vs-inline-editor.md` for the parity table.

## Decision

**Apply the same partial-detection + Firestore-bypass to `loadNoteWithChildren`** by extracting a shared loader. Skip the `confirmedOrphans` primitive that an earlier proposal considered — true orphans are rare (only narrow active creation path: `softDeleteNote`/`undeleteNote` on a non-root note), so the per-session-init Firestore-read cost on the rare orphan-bearing note is acceptable. Instrument via `FirestoreUsage` so if the cost ever becomes visible we can revisit.

## Steps

### 1. Extract shared loader (Android)

In `app/src/main/java/org/alkaline/taskbrain/data/NoteRepository.kt`:

- Add `private suspend fun loadNoteFullyAwait(noteId: String): NoteLoadResult`.
- Logic:
  - `if (NoteStore.awaitNoteLoaded(noteId))` → read `getRawNoteById` + `getNoteLinesById` from NoteStore; assemble `NoteLoadResult(lines, isDeleted, showCompleted)`.
  - else → log warning, call existing `loadNoteLinesFromFirestoreOneShot` semantics, but extended: also return the parent doc's `state` and `showCompleted` (single `getDoc` call covers both lines and metadata; the descendants query is unchanged).
- Make `loadNoteLinesAwait` a thin wrapper: `loadNoteFullyAwait(noteId).lines`.
- Make `loadNoteWithChildren` a thin wrapper: `loadNoteFullyAwait(noteId)`. **Delete** the existing inline NoteStore short-circuit / Firestore-fallback logic in `loadNoteWithChildren` — the helper owns it now.

### 2. Mirror on web

In `web/src/data/NoteRepository.ts`, same structure. `loadNoteLinesFromFirestoreOneShot` is already extracted on web; absorb it into the new shared loader.

### 3. Tests

**Android emulator** (`app/src/androidTest/.../LoadNoteLinesAwaitTest.kt`):

- Add a "partial children" test: seed parent + only some descendants via a hand-rolled write (bypassing `createMultiLineNote` so the listener can be detached mid-tree). Verify `loadNoteFullyAwait` waits then falls through to Firestore, returning the full tree.
- Verify existing tests still pass (listener-fast-path, timeout-fallback, pending-save bridge).
- Add a "main editor partial → Firestore-bypass" test that invokes `loadNoteWithChildren` directly under the same partial-children seed.

**Web** (`web/src/__tests__/data/NoteRepository.test.ts`):

- Mirror the partial-children + Firestore-bypass tests against the in-memory NoteStore mock.

### 4. Document the trade-off

Add a one-paragraph entry to `docs/main-vs-inline-editor.md` (under the "By design" section, or move caveats #1 and #2 entries inline if not already there) explaining that orphan-bearing notes pay a Firestore one-shot read per session-init until the next save heals `containedNotes`. Cite `FirestoreUsage.recordRead("loadNoteLinesAwait.firestoreOneShot")` as the visibility channel.

## Optional follow-up (separate change)

Close the only active orphan-creation path: when `softDeleteNote(noteId)` / `undeleteNote(noteId)` targets a non-root note, look up `parentNoteId`, recompute the parent's `containedNotes` minus (or plus, on undelete) the target id, and write it in the same atomic batch. After this lands, the only orphans in the wild are legacy data; new ones can't be created.

Both platforms. Worth doing because the operations are infrequent and the fix is local, but it's not blocking this plan.

## Out of scope (do not pull in)

- **`confirmedOrphans` tracking** — over-engineered for the actual orphan frequency.
- **Concurrent-edit-during-dirty-session** — children arriving (or being removed) via cross-device sync while the inline session is dirty. The inline reload effect skips while `isDirty=true`; convergence then relies on `planSaveNoteWithChildren`'s 3-way `containedNotes` merge. Worth auditing in a separate pass; doesn't block this plan.
- **Other main-vs-inline parity gaps** (#3 symbol tap, #4 focus-requester stability, #5 scroll-into-view, #7 directive editing UX, #8 gesture-router awareness). Tracked in `docs/main-vs-inline-editor.md` follow-ups.

## Status anchors

- Inline fix landed: commit not yet made; staged changes in `NoteStore.kt`, `NoteRepository.kt`, `InlineEditSession.kt`, `NoteEditorBody.kt`, `CurrentNoteScreen.kt`, `ViewDirectiveContent.kt` (Android) and equivalents on web.
- `markAsDirty` PartialError-protection fix landed in the same staged batch (`CurrentNoteViewModel.kt:markAsDirty`).
- `docs/main-vs-inline-editor.md` already exists with caveats #1/#2 under "Open follow-ups" — this plan resolves #1; #2 stays as documented trade-off.

## Verification checklist

- [ ] `loadNoteFullyAwait` extracted (Android).
- [ ] `loadNoteLinesAwait` + `loadNoteWithChildren` route through it (Android).
- [ ] Same on web.
- [ ] Partial-children emulator test added and green.
- [ ] Partial-children vitest added and green.
- [ ] All existing unit + emulator tests green on both platforms.
- [ ] `docs/main-vs-inline-editor.md` updated; caveat #1 moved out of follow-ups.
- [ ] (Optional) `softDeleteNote` / `undeleteNote` grandparent-patch landed.
