# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

This file is loaded on every turn — keep it lean. Subsystem-specific guidance lives in nested `CLAUDE.md` files (auto-loaded when working in that directory) and `docs/*.md` (imported by the relevant subsystem CLAUDE.md). Don't duplicate guidance here; link to it.

## IMPORTANT interaction/operational principles

* Adopt a professional tone. DO NOT engage in flattery, or more generally express positive assessment ("this is great"), or assume that something is good enough without verification. PLEASE provide bad news, drawbacks, and concerning consequences. The developer has > 20 years of experience and can smell when something is off. They will get validation externally and you don't need to encourage them.
* ALWAYS assume the developer could be wrong, overlooked something, or is distracted. They might not even read all of your messages. Question the their assumptions and provide counterarguments.
* DO NOT make claims about code behavior that aren't backed by running the code. Run tests or run the app(s) with debug logs to get REAL data. Running code is truth. If anything is not empirically verifiable (like an edge case that can't be triggered), describe likelihoods in a very clear way, preferrably using numerical ranges (1% likelihood of happening over a year if there are 10 users).
  * Corollary: When fixing a bug, make a test that verifies the broken behavior before fixing it, so the claim that it is fixed is based on evidence.
  * Corollary: For UI-framework internals (Compose scroll/focus especially), get a device trace (logcat) before theorizing — the framework's real behavior (e.g. a focused off-screen child magnetizing `verticalScroll` on relayout) isn't derivable from its API surface, and reasoning about it burns rounds.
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

**Authoritative type vocabulary: `docs/note-types.md`** — three core types (`Note`, `NoteBranch`, `NoteLine`) with the identity-naming convention (`noteId` vs `branchId`). Every raw Firestore record is a `NoteBranch` (`selfLine`/`children`/`parentId`/`rootId`); the reconstructed projection is a distinct user-facing `Note` (`text` = joined, `lines: List<NoteLine>?` = per-line, null-on-heal). **The 581c5a1 conflation is now a compile error** — `NoteBranch.selfLine` (first-line-only) and `Note.text` (joined) are different fields on different types. The anti-pattern list in `note-types.md` is the load-bearing artifact — read it before touching `NoteStore` accessors or `InlineEditSession` baseline logic.

**Every branch is a Firestore document, every line is a branch:**
- Each editor line — including empty lines — round-trips as its own Firestore doc (= one `NoteBranch`).
- No auto-appended trailing-empty UI line; no trailing-empty stripping on save.
- New lines get a **real Firestore doc id at creation** (`BranchId.allocate()` / `allocateBranchId()` — a local, offline, Firebase-free generator matching Firestore's 20-char auto-id shape). No temp-id/sentinel phase; save writes the doc under that id, creating it if absent.

**Line identity invariant (two layers — see `docs/line-id-stability-catalog.md` for the full audit):**

*Data layer (`NoteLine.branchId`):* non-nullable single string (`String` / `string`) — always a real Firestore doc id (there is no sentinel/placeholder scheme; the old `@<origin>_<token>` sentinels were removed). "Is this line saved yet?" is NOT encoded in the id; it's answered by the editor's `savedBranchIds` set (see below). Because ids are real from birth, a new line's `.lines` pushes optimistically like everything else — the old D6 lag (`.lines` trailing `.text` because a sentinel blocked the push) is gone.

*Saved-id set (`EditorState.savedBranchIds`):* the store-independent "does this id have a Firestore doc yet" signal — the ids the editor loaded (`initFromNoteLines`) plus the ids it has saved (`markCurrentLinesSaved`, called from `markSaved`). Absence = freshly allocated, not yet persisted. Editor-layer identity logic — merge head-selection (keep the saved id, drop the unsaved one), hopper visibility, cut-reclaim — consults this instead of a NoteStore lookup, so it works in unit tests that only call `initFromNoteLines`. The save layer (`NoteRepository`) uses the real `NoteStore.getBranch` (doc-existence) since it runs with the store populated.

*Editor layer (`LineState.branchIds`):* list-valued (`string[]` on web, `List<String>` on Android). `branchIds[0]` is the head — the line's primary identity. Trailing entries are merge-history (which docs this line *also* claims, retained for accurate re-split semantics). Mutates in place. Conversion to NoteLine at the save boundary always goes through `resolveNoteIds` (structural, longest-content-wins arbiter for collisions) — both the main editor and inline-edit sessions use this path. `matchLinesToIds` (content-matching) remains in `NoteRepository` for non-session callers (agent output, persist callbacks) that only have content + parentNoteId; new code should not reach for it from a session site.

*Editor sessions* are initialized only from structurally-valid tracked lines. Inline-edit / view-directive sessions resolve real ids via `NoteRepository.loadNoteAwait` (awaits the listener, falls back to a Firestore one-shot read on timeout). Synthesizing lines from a content string is forbidden.

*Split-arbitration* (content-length-wins): when a line splits, the longer half retains the original id and the shorter half gets a freshly-allocated real id. This is structural identity logic, not the prohibited content-matching — it decides which child of a 1→2 topology inherits the original id, using content length as the arbiter.

*Runtime assertion:* `planSave` throws on three classes of violation — effective-id collision, save-vs-delete conflict, spurious deletion. If you see a `planSave invariant violation [...]` error, the catalog's "Runtime assertions landed" section explains what each class means.

**Position is not identity (the through-line of the Stage 1–7 refactor).** Any editor state that must survive a line mutation — move, split/merge, hide, reorder, save-time id remap — keys or compares by stable line identity, never array index: render keys, `LineLayoutCache`, focus requesters, hidden/recently-checked sets, undo grouping, and change-detection (`structuralSignature`). Index-based tracking of a collection a mutation permutes is a latent bug (e.g. the selection cleared on show-completed toggle because the hidden set was diffed by index; `structuralSignature` compares parents by `branchId`, not depth/position).

**Note structure in Firestore** (a `Note` is a reconstructed tree of `NoteBranch` docs — see `docs/note-types.md` for the full model + on-disk field-name map):
- `NoteBranch.children` is the ordered list of direct child branchIds. **Empty-string entries are data corruption** — `reconstructNoteLines` logs them at error level and drops them.
- Deletion is soft (`state = "deleted"`) and preserves `parentId` / `rootId` so it can be inspected and undone; see subsystem docs for the per-line `deletionBatchId` design.

**Whitespace semantics:**
- Empty content string is a real, persisted, addressable line.
- Whitespace-only content (`"   "`) is also content — same as any other line.

**Local-first — never render or reload from the echo of your own write.** A user's own action reflects in local state optimistically; the Firestore echo (and any reload it triggers) reconciles but must be a *no-op when nothing structurally changed*. Depending on the echo to see your own write is a read-your-own-write bug — flicker, spurious reloads that rebuild the editor and drop focus, hopper/embedded staleness. The change-detection guards (`structuralSignature`, `EditSession.isDirty`) exist precisely to make the self-echo a no-op; compare structured forms, never rendered/joined strings (see `docs/note-types.md` Anti-pattern 5).

## When to read which doc

These triggers live here (not inside the docs) so the agent knows to load them. Don't skip — most of these guard against bugs that have already shipped at least once.

- **Adding or changing a Firestore read/write** → `docs/firestore-efficiency.md` *before* writing the code. Every new read/write must call `firestoreUsage.recordRead` / `recordWrite` for the usage report to catch regressions.
- **Catching an error / writing a `try`/`catch` / handling a `Result.onFailure`** → `docs/error-handling.md`. The repo's stance on silent failures is unusual (alpha-stage; surface even implementation details), so check before defaulting to "log and move on."
- **Landing a non-trivial change on either platform** → `docs/cross-platform-parity.md` *before submission*. The two platforms mirror each other (with documented exceptions in `docs/cross-platform-non-parity.md`); a feature or fix on one almost always needs porting to the other in the same PR.
- **Touching the snapshot listener, NoteStore, editor-reload, or directive-cache code** → `docs/live-cross-platform-sync.md`. Three layers with strict responsibilities — getting them wrong leads to either echo loops or stale views.
- **Touching cold-start note loading, `NoteSnapshotStore`, the `NoteDirectiveManager` bootstrap, or `loadContent` Path 0** → `docs/cold-start-snapshots.md`. On-disk per-note snapshots decouple first paint from the O(collection) Firestore hydrate (Android only). The load-bearing invariant: **a snapshot is a non-authoritative bootstrap cache; the hydrate always reconciles.** Break it and it rots.
- **Adding a method to `EditorController` / `EditorState`, or wiring an `onFocusChanged` / `onSelectionChanged` / `onScroll` callback** → `docs/editor-callback-intent-vs-notification.md`. There's a known IME-storm trap; the rule prevents it.
- **Touching anything that creates, splits, merges, deletes, moves, or assigns ids to lines** → `docs/line-id-stability-catalog.md`. Two identity layers (`NoteLine.branchId` vs `LineState.branchIds`) with different contracts; the catalog enumerates every mutation path on both platforms, the `planSave` runtime assertion contract, the (now-fixed) historically-buggy paths, and parity vs intentional non-parity.
- **Adding or changing a mutation that has undo/redo semantics** → `docs/undo-redo-architecture.md`, plus `app/src/main/java/org/alkaline/taskbrain/ui/currentnote/requirements.md` for the full spec.
- **Starting a refactor** → `docs/refactoring-workflow.md` (process), `docs/refactoring-checklist.md` (what to look for), `docs/refactoring-backlog.md` (tracked items).
- **Working on alarms / a feature listed in a `requirements.md`** → that requirements file, plus the relevant `docs/*.md` (e.g., `alarm-requirements.md`, `paste-requirements.md`).
- **Adding a Mindl DSL builtin, value type, directive, or coercion rule** → `docs/mindl-conventions.md`. The language's design conventions — the small-grammar rule, the two-form split (`{fn()}` vs `{.key: value}`), the typed value families, and especially the terse/explicit coercion line (directive args interpret their own strings; general value slots require explicit `parse_*`). Read it before extending the DSL so the language stays coherent.
- **Touching alarms, deferral, recurrence, or building recurring tasks / scheduled attention** → `docs/unified-schedule.md`. The settled (not-yet-implemented) design that unifies all of these into one text-authoritative "attention over time" model; it supersedes the separate alarm stack. Read it before extending the old alarm/`schedule()` subsystems — the plan is to reroot them, not grow them.

## Subsystem-specific guidance

These auto-load via nested `CLAUDE.md` when you're working in the subtree:

- **Editor (Android):** `app/src/main/java/org/alkaline/taskbrain/ui/currentnote/CLAUDE.md`
- **Editor (web):** `web/src/editor/CLAUDE.md`
- **Data layer (Android):** `app/src/main/java/org/alkaline/taskbrain/data/CLAUDE.md`
- **Data layer (web):** `web/src/data/CLAUDE.md`
- **React hooks (web):** `web/src/hooks/CLAUDE.md`

