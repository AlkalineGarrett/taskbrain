# Documentation narrative history

## CLAUDE.md

**Authoritative type vocabulary: `docs/note-types.md`** — three core types (`Note`, `NoteBranch`, `NoteLine`) with the identity-naming convention (`noteId` vs `branchId`). Every raw Firestore record is a `NoteBranch` (`selfLine`/`children`/`parentId`/`rootId`); the reconstructed projection is a distinct user-facing `Note` (`text` = joined, `lines: List<NoteLine>?` = per-line, null-on-heal). **The 581c5a1 conflation is now a compile error** — `NoteBranch.selfLine` (first-line-only) and `Note.text` (joined) are different fields on different types. The anti-pattern list in `note-types.md` is the load-bearing artifact — read it before touching `NoteStore` accessors or `InlineEditSession` baseline logic.

## CLAUDE.md

*Data layer (`NoteLine.branchId`):* non-nullable single string (`String` / `string`) — always a real Firestore doc id (there is no sentinel/placeholder scheme; the old `@<origin>_<token>` sentinels were removed). "Is this line saved yet?" is NOT encoded in the id; it's answered by the editor's `savedBranchIds` set (see below). Because ids are real from birth, a new line's `.lines` pushes optimistically like everything else — the old D6 lag (`.lines` trailing `.text` because a sentinel blocked the push) is gone.

## CLAUDE.md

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
- **Touching alarms, deferral, recurrence, or building recurring tasks / scheduled attention** → `docs/unified-schedule.md`. The settled, partially implemented design that unifies all of these into one text-authoritative "attention over time" model; the separate alarm stack remains active until the planned driver cutover. Track implemented phases and pending verification in `docs/unified-schedule-roadmap.md`. Read it before extending the old alarm/`schedule()` subsystems — the plan is to reroot them, not grow them.

## app/src/main/java/org/alkaline/taskbrain/ui/currentnote/CLAUDE.md

The main editor (`EditorContent` in `HangingIndentEditor`) and the embedded view-directive editor (`InlineNoteEditor`) share the same core AND the two seams that used to fork per-surface. **Render an editable line only via `EditorLineItem`** (`rendering/EditorLineItem.kt`) — never call `ControlledLineView` directly in a surface; it owns selection/indent + the completion **alpha** (`CompletedLineUtils.completedLineAlpha`) + layout-cache wiring + the blur-trim of an IME auto-trailing-space (`finalizeAutoTrailingSpaceForLine`), with per-surface focus/tap callbacks passed in. **Add a save-time line transform only to `EditorController.prepareForSave()`.** Embedded sessions get it on every save path (`saveAll` runs it per dirty session). The MAIN controller gets it at `onSaveClick` + auto-heal; the tab-switch/lifecycle *panic* saves (`safePanicSaveLines`) deliberately don't call it — they guard on an editor/`userContent` match, and trimming there could trip that guard — so the main note relies on the blur-trim (`finalizeAutoTrailingSpaceForLine` in `EditorLineItem`) to have committed the space before those fire. What stays per-surface by design (scroll/gutter/IME-watchdog, directive-edit rows): `docs/main-vs-inline-editor.md`.

## app/src/main/java/org/alkaline/taskbrain/data/CLAUDE.md

**Snapshot parser** — `NoteStore.parseNote` routes through Firestore's POJO mapper via `doc.toObject(NoteBranch::class.java)?.copy(id = doc.id)`, so new fields on `NoteBranch` are picked up automatically by reflection. Don't reintroduce a hand-rolled `Map<String, Any>` extractor here — the schema and the parser silently drift apart, and the symptom is "deleted-parent reconstruction shows only the first line + Fix button" (we hit this once with `deletionBatchId`).

## web/src/editor/CLAUDE.md

The main editor (`NoteEditorScreen`) and the embedded view-directive editor (`ViewDirectiveRenderer`) share the same core AND the two seams that used to fork per-surface. **Render an editable line only via `EditorLineRow`** (`components/EditorLineRow.tsx`) — never hand-roll `<div><EditorLine/></div>` in a surface. **Add a save-time line transform only to `EditorController.prepareForSave()`** — it runs on every save path: the main controller at `onSaveClick`, and every dirty embedded session in `saveAll` + the unmount `saveInlineSession`. See `docs/main-vs-inline-editor.md` for what stays per-surface by design.

## docs/note-types.md

In the old vocabulary, everything was called `noteId`, masking this distinction. The 581c5a1 regression was an instance of the asymmetry biting through that misleading name.

## docs/note-types.md

**Rule**: comparing against an editor's full text? Use the `Note` view, not the `NoteBranch` view. Mixing layers — comparing `NoteBranch.selfLine` (first-line-only) against `editorState.text` (multi-line) — is the bug class that took down 581c5a1.

## docs/note-types.md

If your function operates on "any tree node," the parameter is `branchId`. If it operates on "a whole user-visible note," the parameter is `noteId`. Calling a `branchId` parameter `noteId` is the smell that originally hid the 581c5a1 bug class; naming is load-bearing.

## docs/note-types.md

1. **Tab mismatch (fires constantly).** Comparing a rendered (tab-ful) string against the editor's tab-free content reports a difference for *every indented line*, even when nothing changed. On the main editor this drove a `reloadFrom` on the note's **own save echo** → the editor rebuilt its lines → focus/scroll churn on every edit-save (fixed 2026-08-12). Same shape as Anti-pattern 3's re-entrant reload.
2. **Structure-blind (fires never, silently).** A tab-*stripped* text compare then misses an external **re-indent or same-depth reparent** — the text is identical, only `parentBranchId` changed — so the change never syncs.

## docs/note-types.md

- **Compare** `structuralSignature()` — per line `(tab-free text, parentBranchId)`. `parentBranchId` is depth's source of truth, so it catches indents *and* same-depth reparents; the tab-free text sidesteps the representation mismatch. The three `NoteLine` sources encode the parent in different fields (reconstruction → `parentBranchId`; the editor's save payload → a positional `parentIndex`, `0` = root), so the signature normalizes both to a real head `branchId`. Reference implementations: `structuralSignature` — the store side on `List<NoteLine>` (Android `NoteLine.kt`, web `Note.ts`) and the editor side as `EditorState.structuralSignature()` (both platforms), so both sides of a compare go through one abstraction; and `EditSession.isDirty` (both platforms: `text` **and** `savedBaselineParents`).
- **Write** the store's `Note.text` with the **tab-bearing** form (`editorState.toSavedLines` / `toTabBearingText()`), never tab-free `lines.map { it.text }.join("\n")` — that stores the wrong shape and the next reconstruction/directive-eval reads it un-indented.
- **The former D6 `.lines`-lag is gone.** Historically a just-pasted line saved text-only (its *sentinel* id blocked the optimistic `.lines` push), so `NoteStore.getNote(id).lines` trailed `.text` in the post-save window, and comparing/reloading from the lagging `.lines` dropped the pasted line until the echo. Now every line carries a **real doc id from creation** (`allocateBranchId`), so `toSavedLines` always builds a full payload and `pushSavedLines` updates `.text` and `.lines` in lockstep — `.lines` no longer lags. `structuralSignature(NoteStore.getNote(id).lines)` is therefore safe again for post-save sync. (Some legacy sync sites still compare tab-bearing text. That comparison can miss same-depth reparenting, so it is not equivalent to a structural comparison.)

## docs/firestore-efficiency.md

The notes-collection listener was retired in favor of a signal+pull architecture (see `docs/archive/note-sync-pull-migration.md`). Look for `NoteStore.pull.*` entries in the report rather than `NoteStore.listener` — the former bills exactly the delta size, the latter no longer fires for the notes collection (only for the 1-doc `users/{uid}` signal).

## docs/scaling-risks.md

The old per-document `isOurEcho` timestamp gate is no longer present. Delta application compares `updatedAt`; do not optimize or reintroduce the removed echo path.

## docs/hopper.md

- **The builtin.** `hopper(<note-ref>, n: 1)`: required positional arg (a NoteVal, coerced from `note(id: ...)` / `branch(id: ...)` or a single-element list via scalar→list); optional `n` (default 1). It reads the referenced note's direct children via the parent-pointer hierarchy, filters to unchecked actionable lines (same predicate as auto-move-on-save), takes the first N, and emits a note whose parent line **is** the referenced note's parent line — so the label comes for free — and whose children are the filtered subset with full subtrees. Every emitted line carries its real backing line id (reference, not copy).
- **Boundary enforcement.** Ops that would push a line out of the play area are blocked: moving the label/top boundary, or landing a line at index 0 (`moveCrossesTopBoundary`). Reorder / indent / unindent *within* the visible play area is allowed, including inter-item moves for N>1 (the visible top items are siblings within the play area).
- **Advance on save.** Checking the top item and saving advances the window to the next unchecked sibling. Insert-after the top stays visible until save, then the window re-derives — inherited from the existing "checked line stays visible until save, then auto-move shuffles" behavior, not reinvented.
- **Empty / invalid states.** 0 unchecked direct children renders "(nothing to do)". An unresolvable reference renders a clean "(invalid note)" rather than the raw `note(id:)` exception text.
- **Hopper of a hopper.** `hopper` composes under `view`, so `view`'s existing circular-dependency detection applies unchanged.

## docs/hopper.md

- **`branch(id:)`** (both platforms, `dsl/builtins/NoteFunctions`) resolves ANY live branch —
  root or child — into a note projection **rooted at that branch's subtree**, via the pure
  `Note.extractSubtree` helper (`data/Note.kt` / `data/Note.ts`). The projection RE-ROOTS the
  subtree (top line → depth 0, re-tabbed to the reconstruction convention) so it renders/edits
  as a note in its own right, while PRESERVING the branch's real `parentId` (its parent in the
  full tree) and `rootId` (the original root). `branch(id: <root>)` ≡ `note(id: <root>)`.
- `hopper`/`view` compose unchanged — `hopper` just reads `note.lines`.
- **Editable sessions** over a child backing resolve the full subtree via
  `NoteStore.getSubtreeNote(branchId)` (works for root + child; `getNote` is root-only). Wired
  into session creation (`ensureSessions*`) and the re-derive/sync paths.
- **Save-back guard (the load-bearing correctness fix).** An editable session rooted at a child
  saves with `noteId = childId`. Line 0's `parentId`/`rootId` are preserved automatically
  (`baseNoteData` omits them; the write is a `merge`). But descendants would be written with
  `rootNoteId = childId`, orphaning them from the real root's incremental rebuild + rootId-based
  descendant enumeration. Fix: descendants inherit `existingRoot?.rootId ?: noteId` — the ORIGINAL
  root — only when the editor root is itself a child branch (`NoteRepository.planSave`, both
  platforms). Pinned by `NoteRepositoryTest` / `NoteRepository.test.ts` "child-rooted subtree" cases.
- **Android re-derive.** `CurrentNoteViewModel.pushHopperReconstruction` refreshes the backing
  ROOT's reconstruction after an own-save (the hopper builtin re-evaluates against roots). For a
  child backing it splices the edited subtree back into the root (re-tabbed to root depth, child's
  real parent restored). Web needs no equivalent (no D6/own-echo gap there).

## docs/schema.md

> **Vocabulary note.** This file documents the on-disk Firestore field names, preserved across the type rename. In-code type names have migrated to target schema (Landings 1a + 1b, 2026-05-25 and 2026-05-26): the persistence record is `NoteBranch`, with `selfLine` / `children` / `parentId` / `rootId` / `childrenBase` fields backed by `@PropertyName`-preserved on-disk keys (`content` / `containedNotes` / `parentNoteId` / `rootNoteId` / `containedNotesBase`). The reconstructed projection is a distinct user-facing `Note` type with `text` (joined) and `lines: List<NoteLine>?` (per-line, null-on-fix). See [`note-types.md`](../note-types.md) for the full rename map. When this doc says "note document" it means one `NoteBranch`.

## docs/schema.md

### Field Explanations
- **noteId**: References the note document. Used as document ID for easy lookup/update.
- **displayText**: Cached first line of note content for quick display without loading full note. Can become stale if a save completes after a tab switch (the post-save handler misses the update). Both platforms run `refreshDisplayTexts` on tab load to cross-reference with NoteStore and fix stale values.
- **lastAccessedAt**: Used to order tabs (most recent first) and enforce 5-tab limit.

## docs/schema.md

The current Android stack persists `dueTime` plus configurable `stages`, not the old `upcomingTime` / `notifyTime` / `urgentTime` / `alarmTime` fields. `AlarmRepository.alarmToMap` / `mapToAlarm` define the wire representation.

## docs/schema.md

### Field Explanations
- **directiveHash**: Used to deduplicate schedules — if the directive text hasn't changed, the existing schedule is reused.
- **directiveSource**: Stored so the directive can be re-parsed and executed at runtime without loading the note.
- **frequency**: Execution interval. `hourly`, `daily`, `weekly`.
- **atTime**: For `daily`/`weekly` schedules, the specific time of day (e.g., `"09:00"`). Ignored for `hourly`.
- **precise**: `true` uses AlarmManager for exact timing; `false` uses WorkManager for battery-friendly approximate timing.
- **status**: `ACTIVE` → running, `PAUSED` → auto-paused after 3 failures, `FAILED` → last execution failed, `CANCELLED` → user-cancelled.
- **failureCount**: Tracks consecutive failures. Resets to 0 on success. Schedule auto-pauses at 3.

## docs/schema.md

Dependency sets and content/metadata hashes live in each client's L1 cache; current code does not persist the former proposed `/users/{userId}/directiveCache` structure. Android separately persists display results in `directiveResults` below; web has no Firestore L2 result cache. See [directive caching](../directive-caching.md).

## docs/unified-schedule.md

Device levels map to the old `AlarmStage`s:

## docs/unified-schedule.md

**Resolution ≠ acknowledgement.** Completing (`☑`), implied-completing (`▣`), or cancelling (`⊘`) is resolution → the glyph, shared and persistent. Silencing / snoozing an alarm is **delivery-level** — ephemeral, per-device, and does **not** resolve the task. The asymmetry is load-bearing: *done implies silenced; silenced does not imply done* — which is exactly why the old `status` collapses into the glyph without losing snooze. This was the alarm pain: two states for one fact, kept in sync by hand.

## docs/unified-schedule.md

- **`.start`** — eligibility gate (attribute); clamps prominence to `hidden` until satisfied. Absolute (`parse_date("2026-09-01")`) or due-relative (`parse_day_time_offset("-2d")`). This is the former `start_after` directive, demoted to an attribute: it holds one value and fires nothing, so by execution model it is inert state, not a verb.
- **`due`** — the deadline / reference point `escalate` counts down to (the `.due` attribute). Because escalation offsets are relative to `due`, moving the due date drags the whole curve with it.
- **`recur`** — the generator directive; produces the sequence of dues. Each occurrence gets its own due + start + escalation.

## docs/unified-schedule.md

- **Task-facing** — `{recur(...)}` / `{escalate(...)}` directives + `{.due}` / `{.start}` / `{.prominence}` / `{.resolved_at}` / `{.canceled_at}` attributes. Payload: raise a task's attention. Replaces the old `{alarm("id")}` marker, which was shaped backwards (identity in text, meaning in a doc — the cause of the "remove the directive but it still fires" drift). The directive is now **authoritative**: reconciliation on save is **total** (adds *and* removes — a line whose directive is gone has its schedule ended), so *what fires is exactly what's written*.
- **Code-facing** — `{schedule(freq, lambda)}`. Payload: run arbitrary code on a cadence. Kept separate deliberately.

## docs/firestore-billing-deploy.md

The `notes/{noteId}/directiveResults/{directiveHash}` block used to do a
`get(/databases/.../notes/$(noteId))` to verify ownership. That `get()` is a
billed read on every directive results read **and** every write — every
read/write of a directive result paid for an extra parent-note fetch.

## docs/alarm-requirements.md

**Trigger**: undo system recreates a previously deleted alarm.
**Precondition**: alarm was deleted, redo is invoked.
**State change**: ∅ → `PENDING`.
**Side effects**:
1. Create `Alarm` in Firestore with status `PENDING` (same fields as original).
2. Schedule PendingIntents via `AlarmScheduler.scheduleAlarm`.
3. Emit `AlarmUpdateEvent`.

## docs/cross-platform-non-parity.md

When you add or remove an entry here, also update the link from any nested doc that previously asserted the divergence inline.

## docs/cross-platform-non-parity.md

- **Where it lives:** Android `HangingIndentEditor.kt` / `InlineNoteEditor.kt` (`key("...tempId")`); web `NoteEditorScreen.tsx` (`key={effectiveId}`).
- **Why:** Both platforms key each rendered row by a stable per-line identity so a reorder *moves* the row subtree (its TextField/FocusRequester/cached layout) instead of reusing the slot by position. The **right** identity differs because the two `moveLinesInternal` implementations differ: Android rearranges the existing `LineState` instances in place, so `tempId` is stable across a move and stays stable through saves. The former sentinel-to-real save remap no longer exists; Android retains instance identity for its IME/render lifecycle. Web's `moveLinesInternal` builds `new LineState(...)`, minting fresh `tempId`s on every move, so `tempId` is useless as a key there and `effectiveId` is the stable choice. Each side's comment warns that the other platform's key would break it.
- **How to apply:** Preserve each platform's render/IME identity contract when changing keys; web cannot use a freshly minted `tempId` across moves. If you change how either platform's move rebuilds/rearranges `LineState`, re-check the key.

## docs/cross-platform-non-parity.md

- **Where it lives:** Android `app/.../ime/ImeConnection.kt` — `handleKeyEvent` consumes only `KEYCODE_DEL` / `KEYCODE_FORWARD_DEL` and returns `false` for arrow keys, so `DPAD_LEFT`/`DPAD_RIGHT` fall through to the platform default → `setSelection` sets `cursorPosition` to the *raw* source offset. `DirectiveAwareLineInput.kt`'s `cursorInDirective` then only *hides* the caret while it's inside a directive — it does not skip the directive.
- **⚠️ HAZARD (Android + physical keyboard):** arrowing "across" a chip steps through the raw directive source one character at a time with the **caret invisible** the whole way (many presses that appear to do nothing, then a jump — exactly the pre-fix web behavior). Worse, **Backspace/Delete at those hidden positions edit the raw directive source a character at a time**, silently corrupting it (`{alarm(id)}` → `{alarm(id}` → …) with no visible caret to warn the user. Touch users never reach these positions (taps snap out to `rangeEnd`); the app is touch-primary, so real-world impact is low — but a Bluetooth/USB keyboard makes it reachable.
- **Why not fixed:** closing it means a direction-aware "snap the cursor out of the directive" at the cursor-set choke point, which is *inside the hand-rolled custom IME* (`ImeConnection` — see its `DO NOT USE BasicTextField` warnings and `IME_FAILED_APPROACHES.md`). That's real regression risk to core text input for a secondary interaction. Deferred by decision.
- **How to apply:** Do NOT assume Android cursor movement over directives is atomic — only touch is. If you add hardware-keyboard parity, do the snap where the arrow event / `setSelection` lands, made direction-aware by comparing the new vs old `cursorPosition` (you can't reuse web's `atomicCaretStep` signature, which knows the direction directly), and **device-verify with a real physical keyboard** — headless/unit tests won't exercise the IME path.

## docs/cross-platform-non-parity.md

- **Where it lives:** Android `ui/currentnote/CurrentNoteScreen.kt` (the `LaunchedEffect(loadStatus)` that used to grab focus on first load); web `hooks/useEditor.ts` (`populateEditor` calls `editorState.requestFocusUpdate()` right after `initFromNoteLines`).
- **What differs:** On web, opening/switching a note focuses the editor (caret ready to type). On Android, opening/switching an **existing** note leaves the editor **unfocused** — no line grabs focus, so the soft keyboard stays down. A **brand-new** note (created via "+" or the first-note-for-new-user path) is the exception: Android focuses it on open so the user can type immediately (matching web for that case).
- **Why:** Android's soft keyboard covers ~40% of the screen; popping it on every note open hides content the user wants to scan first. Web has no soft keyboard, so auto-focus costs nothing and saves a click. An empty new note has nothing to scan, so focusing it is pure win. Android also RE-grabs focus after a mid-edit save reload (`contentChanged && hadFocus`) so the keyboard doesn't retract while typing, and explicit link-to-line navigation still focuses its target (`focusLine`).
- **How it's plumbed (Android):** `CurrentNoteViewModel.markCreatedForFocus(id)` sets a one-shot flag at the create sites (`MainScreen` "+" wiring via `NoteListScreen.onNoteCreated`; the first-note path inside `loadContent`); `CurrentNoteScreen`'s `LoadStatus.Success` effect consumes it via `consumeCreatedFocus(id)` and calls `requestFocusUpdate()`.
- **How to apply:** Don't port the *existing-note* open focus grab to Android or treat its absence as a bug. If you touch Android's `LoadStatus.Success` focus logic, preserve both the new-note flag consumption and the mid-edit re-grab guard.

## docs/unified-schedule-roadmap.md

- `docs/unified-schedule.md` — the design (what/why).
- `docs/alarm-requirements.md` — the behavior Phase 5's oracle must reproduce and Phase 8 must preserve.
- `docs/hopper.md` / `docs/archive/hopper-roadmap.md` — the primitives-first, phase-per-landing precedent this mirrors.
- `docs/line-id-stability-catalog.md`, `docs/firestore-efficiency.md`, `docs/cross-platform-parity.md` — the standing constraints.


## docs/editor-controller-parity.md

Public editor operations address lines by `lineId` / `effectiveId`, not mutable array position. Android retains internal index-based IME entry points (`setSelectionInLineAt`, `setContentCursorAt`). Both session save paths use `resolveBranchIds`; merge selection prefers saved IDs via `savedBranchIds`. The old sentinel-stamping helper was removed when IDs became real at creation.

## docs/directive-caching.md

- `loadedNoteId` from `useEditor` only changes after `editorState.text` is populated
- `useDirectives` uses `loadedNoteId` as a `useMemo` dependency, not the URL's `noteId`
- When navigating, the old note's rendered view stays on screen until the new note's content and directive results are both ready in the same render

## dsl-conformance/README.md

Listed but not asserted. Used to keep the corpus an accurate inventory of where parity is and isn't, and to make the gap visible when the runner reports skips. Track the underlying gap in [`docs/cross-platform-non-parity.md`](../cross-platform-non-parity.md).
