# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

This file is loaded on every turn — keep it lean. Subsystem-specific guidance lives in nested `CLAUDE.md` files (auto-loaded when working in that directory) and `docs/*.md` (imported by the relevant subsystem CLAUDE.md). Don't duplicate guidance here; link to it.

## IMPORTANT interaction/operational principles

* Adopt a professional tone. DO NOT engage in flattery, or more generally express positive assessment ("this is great"), or assume that something is good enough without verification. PLEASE provide bad news, drawbacks, and concerning consequences. The developer has > 20 years of experience and can smell when something is off. They will get validation externally and you don't need to encourage them.
* ALWAYS assume the developer could be wrong, overlooked something, or is distracted. They might not even read all of your messages. Question the their assumptions and provide counterarguments.
* DO NOT make claims about code behavior that aren't backed by running the code. Run tests or run the app(s) with debug logs to get REAL data. Running code is truth. If anything is not empirically verifiable (like an edge case that can't be triggered), describe likelihoods in a very clear way, preferrably using numerical ranges (1% likelihood of happening over a year if there are 10 users).
  * Corollary: When fixing a bug, make a test that verifies the broken behavior before fixing it, so the claim that it is fixed is based on evidence.
* The developer won't get upset about one-time mistakes, but they may if the same mistake is made multiple times, or if there is a lot of churning on a single thing. If you detect repeated mistakes or churning, step back and consider fundamentally different options.

## Development process

* This app is in alpha, with one main user, the developer.
* ALWAYS prefer an architectural fix to a quick solution. The user is trying to set up the app for future success, not preserve a production system's current behavior. To tie it into tone: this is why the user needs bad news, because late bad news is 1000x worse than early bad news.
* DO NOT preserve backwards compatibility at the code level. Consult the user about backwards compatibility of their data, so they can decide what to do about preserving it.
* If you find "pre-existing" problems with tests, even if it seems unrelated, fix those tests too. Those are likely happening because you didn't properly run all tests before a prior commit.
* The user is ok with larger commits. They don't need to be broken down into small pieces.
* DO NOT commit for the developer.
* DO NOT estimate how long it would take a human developer to implement your proposal. Only estimate in terms of components impacted.

## Project layout

TaskBrain is a cross-platform ADHD task manager. Android (`app/`), web (`web/`), Firebase backend.

**Key directories:**
- `app/src/main/java/org/alkaline/taskbrain/data/` — Android data layer (models, repository, NoteStore)
- `app/src/main/java/org/alkaline/taskbrain/ui/currentnote/` — Android editor + screens
- `web/src/data/` — web data layer
- `web/src/editor/` — web editor
- `web/src/hooks/` — React hooks bridging editor + components
- `app/src/test/`, `web/src/__tests__/` — unit tests (JUnit 4 + MockK on Android, Vitest on web)

## Local test environment

Use the wrapper scripts; **don't invoke `firebase emulators:start` or `emulator -avd …` directly.**

```bash
scripts/test-env-up.sh             # Firebase emulator only
scripts/test-env-up.sh --with-avd  # Adds the Android AVD
scripts/test-env-down.sh
```

Scripts are idempotent.

**Do not run `firebase deploy --only firestore:rules`** — `firebase.json` points at the permissive emulator file; deploying would open prod to any signed-in user. Production rules are in `firestore.rules` and deploy manually via the Firebase console.

## Foundational invariants (apply everywhere)

**Authoritative type vocabulary: `docs/note-types.md`** — three core types (`Note`, `NoteBranch`, `NoteLine`) with the identity-naming convention (`noteId` vs `branchId`). Landings 1a + 1b landed 2026-05-25 and 2026-05-26: every raw Firestore record is a `NoteBranch` with fields `selfLine`/`children`/`parentId`/`rootId`/`childrenBase` (on-disk names preserved via `@PropertyName`); the reconstructed projection is a distinct user-facing `Note` type with `text` (joined multi-line) and `lines: List<NoteLine>?` (per-line, null when reconstruction healed); `NoteLine.branchId` exists; NoteStore accessors are renamed (`getBranch` returns `NoteBranch?`, `getNote` returns `Note?`, `updateNoteText` mutates `Note.text`, `snapshotChildrenBases`, `getDescendantBranchIds`). **The original 581c5a1 conflation is structurally impossible** — `NoteBranch.selfLine` (first-line-only) and `Note.text` (joined) are different fields on different types, so mixing them is a compile error. Landing 2 (auxiliary renames: `InlineEditSession.savedBaseline`, etc.) remains. The anti-pattern list in `note-types.md` is the load-bearing artifact — read it before touching `NoteStore` accessors or `InlineEditSession` baseline logic.

**Every branch is a Firestore document, every line is a branch:**
- Each editor line — including empty lines — round-trips as its own Firestore doc (= one `NoteBranch`).
- No auto-appended trailing-empty UI line; no trailing-empty stripping on save.
- New empty lines get a TYPED/SPLIT sentinel branchId at edit time so save can allocate fresh docs for them.

**Line identity invariant (two layers — see `docs/line-id-stability-catalog.md` for the full audit):**

*Data layer (`NoteLine.branchId`):* non-nullable single string (`String` / `string`). Either a real Firestore doc id or a sentinel (`@<origin>_<token>`, e.g. `@typed_xxx`). The type system enforces this — null arrival is impossible without an `as any` / unsafe cast. Sentinels are never content-matched against existing siblings during save; they always allocate fresh docs.

*Editor layer (`LineState.branchIds`):* list-valued (`string[]` on web, `List<String>` on Android). `branchIds[0]` is the head — the line's primary identity. Trailing entries are merge-history (which docs this line *also* claims, retained for accurate re-split semantics). Mutates in place. Conversion to NoteLine at the save boundary always goes through `resolveNoteIds` (structural, longest-content-wins arbiter for collisions) — both the main editor and inline-edit sessions use this path. `matchLinesToIds` (content-matching) remains in `NoteRepository` for non-session callers (agent output, persist callbacks) that only have content + parentNoteId; new code should not reach for it from a session site.

*Editor sessions* are initialized only from structurally-valid tracked lines. Inline-edit / view-directive sessions resolve real ids via `NoteRepository.loadNoteAwait` (awaits the listener, falls back to a Firestore one-shot read on timeout). Synthesizing lines from a content string is forbidden.

*Split-arbitration* (content-length-wins): when a line splits, the longer half retains the original id and the shorter half gets a sentinel. This is structural identity logic, not the prohibited content-matching — it decides which child of a 1→2 topology inherits the original id, using content length as the arbiter.

*Runtime assertion:* `planSave` throws on three classes of violation — effective-id collision, save-vs-delete conflict, spurious deletion. If you see a `planSave invariant violation [...]` error, the catalog's "Runtime assertions landed" section explains what each class means.

**Note structure in Firestore** (see `docs/note-types.md` for full rename map):
- A `Note` is a tree of `NoteBranch` records assembled by reconstruction. It's the user-facing whole, not a Firestore record itself. The `Note` type carries `text` (joined multi-line content) and `lines: List<NoteLine>?` (per-line projection; null when reconstruction had to heal — orphan drop / stray append / cycle).
- Each `NoteBranch` is one Firestore doc holding one `selfLine` (the first line of the user-visible note; additional body lines are separate child docs) + structural pointers (`children`, `parentId`, `rootId`). Lives in `NoteStore.branches`.
- The root branch's `selfLine` is what the user perceives as the note's "first line"; descendant branches' `selfLines` are the additional body lines, joined via tree reconstruction into `Note.text`.
- `NoteBranch.children` is the ordered list of direct child branchIds. **Empty-string entries are data corruption** — `reconstructNoteLines` logs them at error level and drops them.
- On-disk Firestore field names (unchanged): `content`, `containedNotes`, `parentNoteId`, `rootNoteId`, `containedNotesBase`. Mapped to in-code names via `@PropertyName` (Android) and explicit `noteFromFirestore` mapping (web).
- Deletion is soft (`state = "deleted"`). Soft-delete preserves `parentId` / `rootId` so the deletion can be inspected and undone. See subsystem docs for the per-line `deletionBatchId` design.

**Whitespace semantics:**
- Empty content string is a real, persisted, addressable line.
- Whitespace-only content (`"   "`) is also content — same as any other line.

## When to read which doc

These triggers live here (not inside the docs) so the agent knows to load them. Don't skip — most of these guard against bugs that have already shipped at least once.

- **Adding or changing a Firestore read/write** → `docs/firestore-efficiency.md` *before* writing the code. Every new read/write must call `firestoreUsage.recordRead` / `recordWrite` for the usage report to catch regressions.
- **Catching an error / writing a `try`/`catch` / handling a `Result.onFailure`** → `docs/error-handling.md`. The repo's stance on silent failures is unusual (alpha-stage; surface even implementation details), so check before defaulting to "log and move on."
- **Landing a non-trivial change on either platform** → `docs/cross-platform-parity.md` *before submission*. The two platforms mirror each other (with documented exceptions in `docs/cross-platform-non-parity.md`); a feature or fix on one almost always needs porting to the other in the same PR.
- **Touching the snapshot listener, NoteStore, editor-reload, or directive-cache code** → `docs/live-cross-platform-sync.md`. Three layers with strict responsibilities — getting them wrong leads to either echo loops or stale views.
- **Touching cold-start note loading, `NoteSnapshotStore`, the `NoteDirectiveManager` bootstrap, or `loadContent` Path 0** → `docs/cold-start-snapshots.md`. On-disk per-note snapshots decouple first paint from the O(collection) Firestore hydrate (Android only). The load-bearing invariant: **a snapshot is a non-authoritative bootstrap cache; the hydrate always reconciles.** Break it and it rots.
- **Adding a method to `EditorController` / `EditorState`, or wiring an `onFocusChanged` / `onSelectionChanged` / `onScroll` callback** → `docs/editor-callback-intent-vs-notification.md`. There's a known IME-storm trap; the rule prevents it.
- **Touching the content-drop guard, `planSave` deletion accounting, or its failure-diagnostics store** → `docs/content-drop-guard.md`. The guard hard-blocks saves that would delete >½ of a note's children; its trips persist to a debug-only `ContentGuardFailureStore` (Admin → Guard failures). Getting the `directToDelete` accounting wrong re-introduces the shipped bug where legitimate cuts hard-blocked autosave.
- **Touching anything that creates, splits, merges, deletes, moves, or assigns ids to lines** → `docs/line-id-stability-catalog.md`. Two identity layers (`NoteLine.noteId` vs `LineState.noteIds`) with different contracts; the catalog enumerates every mutation path on both platforms, the `planSave` runtime assertion contract, the (now-fixed) historically-buggy paths (inline-edit `matchLinesToIds` D1, web Gap B D6 — both closed round 2), and parity vs intentional non-parity.
- **Adding or changing a mutation that has undo/redo semantics** → `docs/undo-redo-architecture.md`, plus `app/src/main/java/org/alkaline/taskbrain/ui/currentnote/requirements.md` for the full spec.
- **Starting a refactor** → `docs/refactoring-workflow.md` (process), `docs/refactoring-checklist.md` (what to look for), `docs/refactoring-backlog.md` (tracked items).
- **Working on alarms / a feature listed in a `requirements.md`** → that requirements file, plus the relevant `docs/*.md` (e.g., `alarm-requirements.md`, `paste-requirements.md`).

## Subsystem-specific guidance

These auto-load via nested `CLAUDE.md` when you're working in the subtree:

- **Editor (Android):** `app/src/main/java/org/alkaline/taskbrain/ui/currentnote/CLAUDE.md`
- **Editor (web):** `web/src/editor/CLAUDE.md`
- **Data layer (Android):** `app/src/main/java/org/alkaline/taskbrain/data/CLAUDE.md`
- **Data layer (web):** `web/src/data/CLAUDE.md`
- **React hooks (web):** `web/src/hooks/CLAUDE.md`

