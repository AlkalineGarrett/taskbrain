# Note Types — Authoritative Schema

This is the **target vocabulary** for the three core types in TaskBrain's data model. It is the reference any other doc, code comment, or agent should align to when describing the note model.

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

Landings 1a + 1b + 2 are done. The full target schema is in place: InlineEditSession uses `savedBaseline` / `resetBaseline` / `text` / `childrenBases` / `refreshChildrenBase`; NoteRepository exposes `saveNote` / `saveNotes` / `saveNoteFromText` / `loadNote` / `loadNoteAwait` (returns `Result<Note>`); SaveResult/SavePlan/SaveContext use `createdBranchIds` / `postSaveChildren` / `survivingBranchIds` / `globalSurvivingBranchIds`. Documented in [`archive/note-types-migration-plan.md`](archive/note-types-migration-plan.md).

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
| `branchId` (variable / parameter name) | `branchId` ✓ (in the per-line / sentinel layer) | landed |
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

## The model in one paragraph

A **`Note`** is what a user sees and edits as a coherent block. It's a *tree* of **`NoteBranch`** records — each branch is one Firestore document contributing one **`NoteLine`** to the note's rendered form. The branch tree assembles into the note's `lines` and `text`. `Note` is the user-facing concept. `NoteBranch` is the persistence implementation. `NoteLine` is the editor's projection of a single line.

```
Note  (user-facing whole)
 ├── id              = the root NoteBranch's id
 ├── lines: List<NoteLine>
 ├── text            = lines.joinToString("\n") { it.content }
 ├── showCompleted, tags, state, …    (surfaced from root branch)
 └── (assembled from root + descendant NoteBranches)

NoteBranch  (one Firestore document = one branch in some Note's tree)
 ├── id              = a branchId
 ├── selfLine        = this branch's single line of text
 ├── children: List<branchId>  = direct sub-branches, in display order
 ├── parentId        = parent branch's id (null on a root)
 ├── rootId          = root branch's id (= the owning Note's id)
 └── …state, deletionBatchId, tags, path, showCompleted, onceCache, timestamps

NoteLine  (one line of a rendered Note, for the editor)
 ├── content         = this line's text
 └── branchId        = the NoteBranch this line maps to (or a sentinel for not-yet-allocated)
```

## The three types

### `NoteBranch`

One Firestore document. Stores one line of text plus the structural pointers (parent, root, children).

```kotlin
data class NoteBranch(
    val id: String,
    val userId: String,
    val selfLine: String,                // THIS BRANCH'S single line of content
    val children: List<String>,          // direct child branchIds, in display order
    val parentId: String?,               // null on a root branch
    val rootId: String?,                 // = owning Note's id
    val childrenBase: List<String>?,     // 3-way merge anchor
    val state: String?,                  // null / "deleted" / "cut-delete"
    val deletionBatchId: String?,
    val tags: List<String>,              // only meaningful on a root branch
    val path: String,                    // only meaningful on a root branch
    val showCompleted: Boolean,          // only meaningful on a root branch
    val onceCache: Map<String, …>,       // only meaningful on a root branch
    val createdAt: Timestamp?,
    val updatedAt: Timestamp?,
)
```

**Critical**: `selfLine` is one line of text. It is NEVER the full content of a note. The "first line = parent note content; additional lines = contained child notes" Foundational Invariant is *just* the statement that root branches' `selfLine` happens to be the first line of the user-visible Note.

`NoteBranch`es are what's loaded from Firestore, what's written by saves, and what the listener delivers. They live in `NoteStore.branches`.

### `Note`

The user-facing concept. A reconstructed tree, assembled from a root `NoteBranch` and its descendants. **Not a Firestore record.** Has no Firestore mapper; not directly persisted.

```kotlin
data class Note(
    val id: String,                      // = root branch's id (= a "noteId")
    val lines: List<NoteLine>,           // flattened in display order
    val text: String,                    // = lines.joinToString("\n") { it.content }
    val showCompleted: Boolean,
    val tags: List<String>,
    val state: String?,
    // …other root-branch fields surfaced for convenience
)
```

`Note.text` is a stored field, not a computed one. It can momentarily be ahead of `lines` during optimistic-save windows (the save path writes the editor's joined text to `text` immediately; `lines` catches up when the Firestore echo lands and reconstruction reruns). The explicit field makes the optimistic-update divergence visible.

`Note`s live in `NoteStore.notes` (top-level reconstructed list). They're constructed by `NoteStore`'s reconstruction logic from the branches under a given root.

### `NoteLine`

One line of a rendered `Note`, as the editor consumes it.

```kotlin
data class NoteLine(
    val content: String,
    val branchId: String,                // the NoteBranch this line corresponds to,
                                         // or a sentinel for not-yet-allocated lines
)
```

Editor mutations operate on `NoteLine`s. The save path takes a `List<NoteLine>` and computes the `NoteBranch` writes needed to persist them. Sentinels in `branchId` mark new lines whose Firestore docs don't yet exist; planSave allocates real IDs and writes them.

## Identity conventions

Two id concepts. The variable name signals which:

| name | meaning | example |
|---|---|---|
| `branchId` | identifies a `NoteBranch` (any node in any tree) | `NoteLine.branchId`, `NoteBranch.parentId`, sentinel IDs |
| `noteId` | identifies a `Note` (a whole user-facing note, addressed by its root branch's id) | `getNote(noteId)`, `softDeleteNote(noteId)`, `loadNoteAwait(noteId)` |

Every `noteId` *is* a `branchId` (the root branch's id). Not every `branchId` is a `noteId` (child branches' ids are valid branchIds but aren't note ids). When a function signature accepts the id of "the whole tree" it takes a `noteId`; when it accepts the id of "any node," it takes a `branchId`.

In the old vocabulary, everything was called `noteId`, masking this distinction. The 581c5a1 regression was an instance of the asymmetry biting through that misleading name.

## Legacy on-disk field names

A few record types store a **`branchId`** in code but persist it on disk under the **legacy Firestore key `"noteId"`**. These predate the noteId/branchId distinction; the key was kept to avoid a data migration. The in-code field is `branchId` (the value identifies a single line/branch — the directive's line, the alarm's line, or the link target, which may be a non-root descendant); the document field stays `"noteId"`. Hand-rolled (de)serialization preserves the mapping — **don't "fix" the on-disk key** without a coordinated data migration.

| type | in-code field | on-disk key | mapping site |
|---|---|---|---|
| `Alarm` | `branchId` | `"noteId"` | `AlarmRepository.alarmToMap` / `mapToAlarm` |
| `RecurringAlarm` | `branchId` | `"noteId"` | `RecurringAlarmRepository` toMap / fromMap |
| `Schedule` | `branchId` | `"noteId"` | `ScheduleRepository.scheduleToMap` / `mapToSchedule` (+ `upsertSchedule` write & query filters) |
| `LinkVal` | `branchId` | `"noteId"` | `LinkVal.serializeValue` / `deserialize` (Android); `serializeValue` / `deserializeValue` `case 'link'` (web `DslValue.ts`) |

(This is distinct from the `NoteBranch` field renames — `content`/`containedNotes`/`parentNoteId`/`rootNoteId`/`containedNotesBase` — which are preserved via `@PropertyName` / `noteFromFirestore`. Those are documented in the migration plan.)

`LinkVal`/`Schedule` are Android+web and Android-only respectively; web has no alarm code. A future migration could rename these on-disk keys to `"branchId"`, but it's not required for correctness.

## The two NoteStore views

`NoteStore` exposes two indexes over the same underlying Firestore data:

| view | type | how it changes | when to use |
|---|---|---|---|
| `NoteStore.branches: Map<String, NoteBranch>` | full branch index, every branch the listener has delivered | mutated only by Firestore deltas / listener echoes / the `applyDeltaForTest` test seam | when you need a per-doc Firestore field (`children`, `parentId`, `state`, etc.) |
| `NoteStore.notes: List<Note>` | top-level user-facing notes, reconstructed | rebuilt from `branches` on every relevant delta; *also* receives optimistic writes via `updateNoteText` | when you need "the note's content as the user sees it"; when comparing against an editor's `text` or `InlineEditSession.savedBaseline` |

**Rule**: comparing against an editor's full text? Use the `Note` view, not the `NoteBranch` view. Mixing layers — comparing `NoteBranch.selfLine` (first-line-only) against `editorState.text` (multi-line) — is the bug class that took down 581c5a1.

Optimistic updates flow into `notes`, not `branches`. A save-in-flight that writes `noteStore.updateNoteText("abc", fullText)` mutates `notes`'s entry for "abc" immediately; `branches["abc"].selfLine` stays at the Firestore-stored first line until the listener echo arrives. This intentional asymmetry is what lets the editor see "the save committed" before Firestore confirms.

## What lives where

| concept | persisted? | source of truth | typical accessor |
|---|---|---|---|
| The Firestore-stored fields of one document | yes | `NoteStore.branches[branchId]` | `getBranch(branchId)` |
| The full multi-line content the user types | derived | `Note.text` (or `Note.lines` flattened) | `getNote(noteId)?.text` |
| The structural shape of a note's tree | yes (per-branch via `children`/`parentId`) | reconstruction over `branches` | `getNote(noteId)?.lines` |
| The 3-way merge anchor for a save | yes | `NoteBranch.childrenBase` (per root + descendants snapshotted at edit-session start) | `snapshotChildrenBases(noteId)` |
| The editor's per-line tracked id | not persisted (sentinels) | `NoteLine.branchId` in `editorState.lines` | `editorState.lines[i].branchId` |
| The session's "isDirty" baseline | not persisted | `InlineEditSession.savedBaseline` | session getter |

## Anti-patterns

These are concrete mistakes that have shipped at least once. Each is fenced by a test under the references section.

### Anti-pattern 1 — Compare `NoteBranch.selfLine` against an editor's joined-text

The selfLine is one line. The editor's `text` is many. They are never equal for a multi-line note. Code that writes such a comparison either always fires (the session is permanently treated as dirty / out-of-sync) or never fires (the comparison is silently elided), and in either case the downstream behavior is wrong.

If you have a `NoteBranch` and want the full content, you don't have it — you have to either route through `getNote(branch.rootId).text` or reconstruct via `getNoteLinesById` / equivalent and join.

### Anti-pattern 2 — Use `branches[id]` to detect optimistic-save state

The `branches` map doesn't reflect optimistic save writes. Only `notes` does (via `updateNoteText`). After `markSaved` runs on a session, `branches[id].selfLine` still has the Firestore-stored first line; `notes[…].text` has the user's joined save content. If you're checking "did the save go through yet," you check `notes`, not `branches`.

### Anti-pattern 3 — Set `InlineEditSession.savedBaseline` from a `NoteBranch.selfLine`

The baseline is compared against `editorState.text`. Anything written into it must be in the multi-line joined shape. Writing a `NoteBranch.selfLine` (first-line-only) value into `savedBaseline` makes the session permanently dirty for any multi-line note, which then drives a re-entrant reload after the next `markSaved` and can drop in-progress edits.

### Anti-pattern 4 — Conflate `branchId` and `noteId` in a function signature

If your function operates on "any tree node," the parameter is `branchId`. If it operates on "a whole user-visible note," the parameter is `noteId`. Calling a `branchId` parameter `noteId` is the smell that originally hid the 581c5a1 bug class; naming is load-bearing.

### Anti-pattern 5 — Change-detection on a *rendered* joined string instead of the *structured* form

This is the same disease as Anti-pattern 1, generalized past `selfLine`. Two forms of "the note's content" exist and they are NOT interchangeable:

- **Rendered / joined**: `Note.text` and `NoteLine.content` carry outline depth **re-prefixed as leading tabs** (`"\t".repeat(depth) + text`). This is the display shape.
- **Structured / tab-free**: the editor stores text **without** tabs (`LineState.text`) and depth lives in **`parentBranchId`** (a structural pointer). Depth is *derived* from the parent chain — there is exactly one valid depth per direct parent.

Any code that decides *"does the editor differ from the stored/loaded state?"* — dirty flags, reload guards, echo-suppression, optimistic-push equality — must NOT compare joined strings. It fails two ways:

1. **Tab mismatch (fires constantly).** Comparing a rendered (tab-ful) string against the editor's tab-free content reports a difference for *every indented line*, even when nothing changed. On the main editor this drove a `reloadFrom` on the note's **own save echo** → the editor rebuilt its lines → focus/scroll churn on every edit-save (fixed 2026-08-12). Same shape as Anti-pattern 3's re-entrant reload.
2. **Structure-blind (fires never, silently).** A tab-*stripped* text compare then misses an external **re-indent or same-depth reparent** — the text is identical, only `parentBranchId` changed — so the change never syncs.

**Rule — compare a structural signature, write the tab-bearing form:**

- **Compare** `structuralSignature()` — per line `(tab-free text, parentBranchId)`. `parentBranchId` is depth's source of truth, so it catches indents *and* same-depth reparents; the tab-free text sidesteps the representation mismatch. The three `NoteLine` sources encode the parent in different fields (reconstruction → `parentBranchId`; the editor's save payload → a positional `parentIndex`, `0` = root), so the signature normalizes both to a real head `branchId`. Reference implementations: `structuralSignature` — the store side on `List<NoteLine>` (Android `NoteLine.kt`, web `Note.ts`) and the editor side as `EditorState.structuralSignature()` (both platforms), so both sides of a compare go through one abstraction; and `EditSession.isDirty` (both platforms: `text` **and** `savedBaselineParents`).
- **Write** the store's `Note.text` with the **tab-bearing** form (`editorState.toSavedLines` / `toTabBearingText()`), never tab-free `lines.map { it.text }.join("\n")` — that stores the wrong shape and the next reconstruction/directive-eval reads it un-indented.
- **The former D6 `.lines`-lag is gone.** Historically a just-pasted line saved text-only (its *sentinel* id blocked the optimistic `.lines` push), so `NoteStore.getNote(id).lines` trailed `.text` in the post-save window, and comparing/reloading from the lagging `.lines` dropped the pasted line until the echo. Now every line carries a **real doc id from creation** (`allocateBranchId`), so `toSavedLines` always builds a full payload and `pushSavedLines` updates `.text` and `.lines` in lockstep — `.lines` no longer lags. `structuralSignature(NoteStore.getNote(id).lines)` is therefore safe again for post-save sync. (The old workaround — comparing the editor's tab-bearing form against the current `.text` — is no longer necessary, though still correct.)

## Reconstruction

`NoteStore.notes` is computed from `NoteStore.branches` by walking from each root branch:

1. Start at a root (a branch with `parentId == null`).
2. Append its `selfLine` as the first `NoteLine`.
3. For each id in `children` (in order), recurse: append the child branch's `selfLine`, then its children, depth-first. Tab indentation in `NoteLine.content` is derived from depth.
4. The flattened `List<NoteLine>` becomes the `Note.lines`. Joined with newlines, it's `Note.text`.

When a branch referenced in `children` is missing from `branches` (mid-pull race or genuine orphan), reconstruction may "heal" — drop the orphan, append strays found via `parentId` walks, or mark the note as `notesNeedingFix`. Code that walks the reconstructed view must tolerate the heal-or-skip outcome; see `getNoteLinesById` returning null on heal.

## Optimistic save flow (precise)

The path that puts `Note.text` ahead of `Note.lines`:

1. User edits in `InlineEditSession.editorState`. `editorState.text` is the joined editor lines.
2. `saveAll` (or `persistCurrentNote`) starts: `_saveStatus.value = Saving`.
3. Optimistic write: `noteStore.updateNoteText(noteId, editorState.text)` — only `notes` mutates, `branches` untouched.
4. `repository.saveNote(noteId, trackedLines, …)` runs. Builds a `SavePlan`, writes `NoteBranch` ops to Firestore.
5. On success: `session.markSaved()` sets `savedBaseline = editorState.text`. `_saveStatus.value = Saved`.
6. Firestore listener delivers echoes for the new/changed `NoteBranch`es. `branches` mutates. Reconstruction runs. `notes[…].text` is rebuilt from the now-current `branches` — converging with the optimistic value written in step 3.

Between step 3 and step 6, `notes[…].text` is "ahead" of `branches`. Any code comparing the two will see them disagree. That's why the comparison anchor for session sync is `notes[…].text` (or the directive's view of it), never `branches[…].selfLine`.

## Tests pinning the model

- **Data layer**, content-shape asymmetry: `NoteStoreTest` (Android) / `NoteStore.test.ts` (web), under the section pinning `getRawNoteById.content` vs `getNoteById.content` divergence (current naming) — these become `getBranch().selfLine` vs `getNote().text` after the rename.
- **Session creation**, multi-line note is not dirty on initial render: `InlineEditSessionTest` (Android) / `InlineSessionManager.test.ts` (web).
- **Post-save sync is a no-op**, the regression scenario: `InlineSessionManager.test.ts`, `post-save: optimistic update + markSaved + directive re-eval is a no-op`.
- **End-to-end**, view directive renders multi-line child correctly: `ViewDirectiveInlineSessionCleanFlowTest` (Android emulator).

## Related docs

- `docs/schema.md` — Firestore document field definitions (currently in old vocabulary; will be updated to reference this doc).
- `docs/data-model-overview.md` — higher-level data model overview (currently old vocabulary).
- `docs/line-id-stability-catalog.md` — every path that allocates / mutates / persists a branchId (currently uses `noteId`; same paths, new name).
- `docs/main-vs-inline-editor.md` — where the editor talks to NoteStore for sync.
- `docs/note-store-architecture.md` — NoteStore's internals.

## Why we did this rename

The original `Note` type was used for both the Firestore record and the user-facing reconstructed projection. The same field `Note.content` meant different things in each context (a single line vs. the full multi-line content). The same id was called `noteId` whether it identified "a whole user-visible note" or "any tree node." This conflation hid a content-drop regression (commit 581c5a1) that took two debugging sessions to fully diagnose, and only after explicit content-shape comparison tests pinned the asymmetry. The rename surfaces the distinction in type names, field names, and identity-naming conventions so the next author can't accidentally cross the layers.

The post-mortem for 581c5a1 is the canonical case study; any future change that touches `NoteStore.branches` / `NoteStore.notes` / `InlineEditSession` should be evaluated against the anti-pattern list above before landing.
