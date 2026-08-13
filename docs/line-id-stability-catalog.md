# Line-id stability catalog

> **⚠️ Sentinels removed (post-dating most of this doc).** The `BranchIdSentinel` scheme (`@<origin>_<token>` placeholder ids for not-yet-saved lines) has been **deleted**. New lines now get a **real Firestore doc id at creation** via `BranchId.allocate()` / `allocateBranchId()` (a local, offline generator matching Firestore's 20-char auto-id shape); the save writes each doc under its id, creating it if absent (the `getBranch(id) == null` → stamp `userId`/`createdAt` path). Consequences: (1) the **D6 `.lines`-lag is gone** — a new line's optimistic `pushSavedLines` updates `.text` and `.lines` together, so "Gap B" / the sentinel→real post-save remap (`applyCreatedIds`, `replaceSentinelIds`, `createdBranchIds`) no longer exists; (2) "is this line saved yet?" is answered by **`EditorState.savedBranchIds`** (ids loaded or saved; absence = unsaved), which replaced the sentinel's in-band role in merge head-selection, hopper visibility, and cut-reclaim; (3) split-arbitration still applies (longer half keeps the id, shorter gets a fresh **real** id). Read the sections below with "sentinel" → "a freshly-allocated real id not yet in `savedBranchIds`". The structural invariants (no content-matching across distinct lines, `planSave` collision/save-vs-delete assertions, split content-length-wins) are unchanged.

> **Vocabulary note.** Code has migrated (Landings 1a + 1b, 2026-05-25 and 2026-05-26): per-line/per-document ids are now `branchId` in source (`NoteLine.branchId`, `LineState.branchIds`, `BranchIdSentinel`), and `Note` (user-facing) is now a distinct type from `NoteBranch` (persistence). This doc's prose may still use `noteId` in many places — read it as `branchId` whenever the context is "the id of a Firestore doc / a tree node," and as `noteId` only when the context is "the id of a whole user-visible Note (= the root branch's id)." See [`note-types.md`](note-types.md) for the full target vocabulary.

Canonical list of every line-mutation code path on both platforms, with each path's id-preservation contract and where it's enforced. Output of Phase 3 / Step 1 (`docs/archive/line-id-stability-audit.md`). Supersedes the historical analysis in `docs/save-robustness-architecture.md`.

This doc is what reviewers consult when touching the editor, save planner, NoteStore listener, or any line-creating/mutating site. CLAUDE.md's "Line identity invariant" section is the short version; this is the comprehensive version.

## The two identity layers

Code paths in this catalog touch one or both of these layers. Their contracts are *different* — confusing them is the source of most line-identity confusion in the codebase.

### Data layer: `NoteLine.noteId`

- Single, non-nullable string.
- Either a real Firestore doc id or a sentinel (`@<origin>_<10-char-token>`).
- Lives in `NoteLine` (data/Note.ts, data/Note.kt) — the schema the save planner and Firestore see.
- **Invariant (strict structural):** never recovered by content match across distinct lines; sentinels never alias existing siblings during save.

### Editor layer: `LineState.noteIds`

- *List* of strings (`(string | null)[]` on web, `List<String>` on Android).
- `noteIds[0]` is the head — the line's primary identity.
- Trailing entries are merge-history (which docs this line *also* claims, retained for accurate re-split semantics).
- Mutates in place; reference is stable through edits.
- **Invariant (richer):** the head id is preserved through identity-preserving ops; the array grows on merge, shrinks on split.

### The boundary

LineState → NoteLine conversion happens at the save edge:
- **Main editor save** (`resolveNoteIds` — web/src/editor/resolveNoteIds.ts:18-68, app/.../ViewModelPureLogic.kt:189-222): takes `LineState.noteIds[0]` as the line's id; if two lines claim the same id (e.g. from an un-saved merge), longest-content wins and the loser is re-stamped as `@split_xxx`.
- **Inline-edit save** (`prepareInlineEditTrackedLines` → `matchLinesToIds` — web NoteRepository.ts:1380, app NoteRepository.kt:1076): **content-matching reconciliation**. Known bug; see Step 4 candidate #1.

## The sentinel taxonomy

Both platforms share the same sentinel format and origins. Defined in `web/src/data/NoteIdSentinel.ts` and `app/src/main/java/org/alkaline/taskbrain/data/NoteIdSentinel.kt`.

| Origin | Meaning | Stamped at |
|---|---|---|
| `typed` | New empty line from Enter-at-edge or IME content gain | `splitNoteIds` empty half; `stampNoteIdSentinelIfNeeded` (Android only — see D5) |
| `split` | Content-bearing fragment from mid-line split | `splitNoteIds` shorter half; `resolveNoteIds` loser-of-collision |
| `paste` | New line from clipboard | `PasteHandler` |
| `surgical` | Middle line of multi-line delete-and-replace | `EditorState.replaceRangeSurgical` |
| `recover` | (defined, unused) | — |
| `agent`, `directive` | (placeholders for future phases) | — |

Real ids vs sentinels are distinguished by the `@` prefix (real Firestore auto-ids never start with `@`). `isRealNoteId` / `isSentinel` predicates are trivial prefix checks.

## Cataloged paths

Categorized by identity contract. PARITY items have identical algorithms on both platforms unless noted.

### Category A — Identity-preserving

The line keeps its head noteId (both `LineState.noteIds[0]` and the resulting `NoteLine.noteId`) through the op.

| Op | Web | Android | Status |
|---|---|---|---|
| Text edit | `EditorController.updateLineContent` (EditorController.ts:988) → `LineState.updateContent` (LineState.ts:46) — modifies `text`, `cursorPosition`, clears `noteIdContentLengths`; `noteIds` untouched | `EditorController.updateLineContent` (EditorController.kt:1282) → `LineState.updateContent` (LineState.kt:69) — same | PARITY |
| Move up / down | `EditorController.moveUp/moveDown` → `moveLinesInternal` (EditorState.ts:394-419) reconstructs `LineState` instances with a `?? [newSentinelNoteId('surgical')]` fallback | `moveUp/moveDown` → `moveLinesInternal` (EditorState.kt:604-637) rearranges by reference — no reconstruction | **DIVERGENCE — see Step 4 D2** |
| Indent / Unindent | `LineState.indent/unindent` (LineState.ts:58-70) — prefix manipulation; `noteIds` untouched | `LineState.indent/unindent` (LineState.kt:92-107) — same | PARITY |
| Toggle bullet / checkbox / checkbox-state | `LineState.toggleBullet/toggleCheckbox/toggleCheckboxState` — prefix toggles | `LineState.toggleBullet/toggleCheckbox/toggleCheckboxState` (:112, :142, :171) | PARITY |
| Recycle | `EditorController.recycle` (EditorController.ts:505) → `moveLinesInternal` (focus stays at original position) | `EditorController.recycle` (EditorController.kt:736) → `moveLinesInternal` | PARITY (inherits the moveLinesInternal divergence above) |
| Cursor / focus move | `EditorController.setCursor/focusLine` (EditorController.ts:953, :1040) | `EditorController.setCursorByLineId` (EditorController.kt:1707) | PARITY |
| Sort completed to bottom | `controller.sortCompletedToBottom()` applies permutation to text + noteIds + contentLengths in lockstep | `EditorController.sortCompletedToBottom` (EditorController.kt:759-777) — same lockstep permutation | PARITY |
| Soft-delete | `NoteRepository.ts:820-835` — merge-write `{state: DELETED, deletionBatchId, updatedAt}`; doc id preserved | `NoteRepository.kt:983-993` → `buildStateChangeOps` (NoteRepository.kt:1235+) — same | PARITY |

### Category B — Identity-allocating

The op *creates* new lines. Each gets a sentinel that resolves to a fresh Firestore doc id at save.

| Op | Web | Android | Status |
|---|---|---|---|
| Enter at end (TYPED) | `EditorController.splitLine` (EditorController.ts:815) → `splitLineByContent` (:864) → `splitNoteIds` (ContentSimilarity.ts:103-127) | `splitLine` (EditorController.kt:1061) → `splitLineByContent` (:1118) → `splitNoteIds` (ContentSimilarity.kt:112-136) | PARITY (algorithm body identical) |
| Enter mid-line (SPLIT) | Same path | Same path | PARITY |
| IME newline | (Handled via React contenteditable → `updateLineContent` then `splitLine` if a newline is detected) | `splitLineOnNewline` (EditorController.kt:1306) → `splitLineByContent` | PARITY |
| Paste | `PasteHandler.executePaste` (PasteHandler.ts:45) — every new line stamped `paste`; `recoverCutNoteIds` (:304-325) replaces sentinels with cut-line ids by content match *within the same op only* | `PasteHandler` (PasteHandler.kt:158, :321) — same algorithm; cross-save reclaim via `NoteStore.tryReclaim` (EditorController.kt:360-367) | PARITY |
| Surgical replace (multi-line delete + insert) | `EditorState.replaceRangeSurgical` (EditorState.ts:147-204) — middle lines + last fragment stamped `surgical` | `EditorState.kt:338, :350` — same `Origin.SURGICAL` | PARITY |
| `stampNoteIdSentinelIfNeeded` (defensive TYPED stamp on IME-induced content gain) | No explicit equivalent — verify D5 | `EditorController.kt:1338-1342` — fires if `lineIndex > 0 && noteIds.isEmpty() && content.isNotEmpty()` | **DIVERGENCE — see Step 4 D5** |
| Undo of delete | `UndoManager.restoreFromSnapshot` (UndoManager.ts:196-208) — restores **original** noteIds from snapshot, NOT fresh sentinels | `EditorController.restoreFromSnapshot` (EditorController.kt:174-188) — same | PARITY (with an open design question: collision with concurrent allocation between delete and undo. Both platforms inherit the risk.) |
| Snapshot-corruption handling (size mismatch between lineContents and lineNoteIds) | (TBD — UndoManager.ts handling not quoted by agent; verify) | `EditorController.kt:174-181` — only logs; lines silently lose ids | **DIVERGENCE — see Step 4 D3** |

### Split-decision rule (the canonical content-length-wins logic)

When `splitNoteIds` runs with both halves having content:
1. If `noteIdContentLengths` is populated (a line that previously consumed merged ids): `distributeNoteIdsByOverlap` assigns each id to the half containing more of its original span.
2. Otherwise: `beforeContentLen >= afterContentLen ? before : after` — longer wins; equal-length favors `before`.
3. Empty halves always get `TYPED` sentinels; content-bearing halves with no inherited ids get `SPLIT` sentinels.

This is **structural identity logic**, not the prohibited content-matching: it decides which child of a 1→2 topology inherits the original id, using content length as the arbiter. CLAUDE.md's "never recovered by content match" prohibition applies to cross-line id recovery, not to split-arbitration.

### Category C — Identity-mutating (HIGH RISK)

Ops that could change which Firestore doc id a line is associated with. The most consequential category for Phase 4 (id-as-reference) — a silent swap here turns a user-authored `[note(id: "abc")]` directive into a dangling reference.

| Op | Web | Android | Status |
|---|---|---|---|
| Main editor save round-trip (sentinel→real-id) | `useEditor.prepareMainSaveItem` (useEditor.ts:304) → `resolveNoteIds` (resolveNoteIds.ts:18-68) → `saveNote` (NoteRepository.ts:480) → `planSave` allocates fresh docs for sentinels via `newRefs` map (:480-507) | `CurrentNoteViewModel.persistCurrentNote/saveAll` → `saveNote` (NoteRepository.kt:449) → `planSave` (:558) — `effectiveId` via `newRefs` (:598) | PARITY |
| `feedback_save_after_switch_gate` enforcement | Pre-await: `targetNoteId` captured in `prepareMainSaveItem`; post-await: `useEditor.ts:331 if (currentNoteIdRef.current !== targetNoteId) return` | Pre-await: ViewModel :915 captures `savedNoteId`; post-await: :971 `stillCurrent`; Screen :943 `if (saveStatus.noteId == currentNoteId)` | PARITY (both gates verified present) |
| `feedback_save_after_switch_gate` id-vs-position rule (sentinel match by id, not by position) | `resolveNoteIds.ts:62-65` uses `noteIdWinner.get(primaryId) === index` — id-based | `ViewModelPureLogic.kt:189-222` same content-length-wins arbiter | PARITY |
| Inline-edit save (content-matching) — 4-phase `matchLinesToIds` | `NoteRepository.ts:1380-1486`: Phase 0 foreign-id detection; Phase 1 exact content; Phase 2 similarity; Phase 3 positional fallback | `NoteRepository.kt:1076-1142` delegating reconciliation to `LineReconciliation.reconcileLineNoteIds` (exact then similarity); Phase 3 positional in `enforceParentNoteId` | **BOTH PLATFORMS HAVE THE KNOWN BUG — see Step 4 D1** |
| First-line forced override (line 0 always carries the parent noteId) | Main save: `useEditor.ts:321-323`. Inline save: `NoteRepository.ts:1476-1486` | Main save: `effectiveId(0) = noteId` (:598). Inline save: `enforceParentNoteId` (:1117+) | PARITY (silently consumes any foreign id pasted into line 0; acceptable semantics but undocumented in CLAUDE.md) |
| Backspace-merge | `EditorController.deleteBackward/deleteForward` (:701/:747) → three-case decision (:724-735) → `mergeNoteIds` (:1129-1146): real-ids-win-over-sentinels in survivor's array; merged-out line's id goes to `pendingSoftDeletes` | `EditorController.kt:880` → same three-case decision (:888-910) → `recordRemoval(... DeletionSource.BACKSPACE_MERGE)` | PARITY |
| `mergeNoteIds` survivor logic | `combined.filter(id => !isSentinelNoteId(id))` — sentinels dropped if any real id present | (same pattern via mergeToPreviousLine / deleteLineAndMergeIds, agent confirmed structurally equivalent) | PARITY |
| NoteStore listener `applyDelta` | `NoteStore.ts:157-166` — replaces `rawNotes[id]` by id, idempotent | `NoteStore.kt:87-95` — same under `rawNotesLock.write` | PARITY (Android adds explicit write-lock for the JVM multi-thread model) |
| `preservePartialReconstructions` (shrink-defense — keep prior reconstruction if new one would drop from many lines to ≤1) | `NoteStore.ts:565, :580` (cross-platform comment confirms identity with Android) | `NoteStore.kt:464` — flags `_notesNeedingFix` | PARITY |
| Multi-session save `globalSurvivingBranchIds` (a real id claimed by any session in the batch can't be soft-deleted by another) | `saveNotes` flow in NoteRepository.ts; uses cross-session id reservation | `NoteRepository.kt:485-489` builds `globalSurvivingBranchIds`; `:647` excludes it from `toDelete` | PARITY |
| Cross-session foreign-id-in-containedNotes | Not specifically audited on web | Flagged by 1f agent (NoteRepository.kt around `globalSurvivingBranchIds`): foreign id preserved on destination, but source's `containedNotes` may still reference it after multi-session save | **POSSIBLE DIVERGENCE — see Step 4 D4** |
| Echo-suppression | Optimistic update: `useEditor.ts:410-412 noteStore.updateNoteSilently` pushes editor's dirty content into rawNotes before save; post-save applyResult writes real ids back | Equivalent via `LoadStatus.Success(savedNoteId, currentNoteLines)` (:1008) seeding the next comparison; Screen's `LaunchedEffect(saveStatus)` does the post-save apply | PARITY (no explicit echo gate; relies on optimistic-then-real convergence) |
| Cross-tab / cross-device echo race | No explicit guard; brief window where editor state and reconstructed views can show different ids for the same logical line | Same model | PARITY (acceptable today, but Phase 4 directive-id-source-of-truth must address) |
| `loadNoteAwait` Firestore fallback on listener timeout | No equivalent (web's promise-based listener attachment has different semantics) | `NoteRepository.kt:134` — 1.5s timeout then Firestore one-shot read; agent verified safe (deterministic id set) | **INTENTIONAL NON-PARITY** (record in `docs/cross-platform-non-parity.md`) |

### Apply-time post-save: createdBranchIds mapping (Gap B)

Both platforms write the save's `createdBranchIds` back into the editor by **line index** captured at prepare-time. If the user adds a line *between* prepare and the post-save apply (slow save + fast typing), the new line's index doesn't appear in `createdBranchIds`, leaving its sentinel un-replaced.

- Web: `useEditor.ts:332-333 editorState.updateNoteIds(newTracked.map((line, index) => [result.createdBranchIds.get(index) ?? line.noteId]))`
- Android: `CurrentNoteViewModel.kt:240-247` apply createdBranchIds when `stillCurrent`

**Fixed (D6, round 2).** Both platforms now map `createdBranchIds` back by head id, not prepare-time index (`replaceSentinelIds` on web, `applySentinelReplacements` on Android), so a line inserted between prepare and apply keeps its sentinel and prepare-time sentinels resolve regardless of position shift. Covered by the flipped reproduction tests in `IdStabilityMutating.test.ts` (web) / `IdStabilityMutatingTest.kt` (Android). See Step 4 D6 below.

## Runtime assertions landed (Step 3)

Phase 3 Step 3 added chokepoint assertions in production code that fail loud on invariant violation. As of 2026-05-13:

**`planSave` chokepoint** (web `NoteRepository.ts` end of `planSave`; Android `NoteRepository.kt` end of `planSave`): asserts before returning the save plan:
1. **No effective-id collision.** Every line's `effectiveId(i)` is unique across the save. A collision would mean two lines write to (or merge into) the same Firestore doc — the corruption class that motivated the audit.
2. **No save-vs-delete conflict.** No real id appears in both `linesToSave` and `toDelete`. The save can't simultaneously claim and soft-delete the same doc.
3. **No spurious deletion.** Every `toDelete` entry was actually in `existingDescendantIds` (not a phantom id passing through).

Throws on violation with a diagnostic message identifying the offending id(s) and the note. Per `feedback_surface_errors`.

**Deferred (with rationale):**

- **NoteStore listener `applyDelta` assertion (3b in the original plan).** Firestore's doc-id is the doc's identity; the listener does idempotent map replacement keyed by `note.id`. The plausible assertion ("incoming `note.id` is real, not a sentinel") would only catch synthesis bugs in our own serialization layer — Firestore-allocated ids by construction never carry the `@` sentinel prefix. Not worth the calibration burden.
- **Inline-edit session end-of-session assertion (3c in the original plan).** The natural chokepoint is `applyCreatedIds`, but mid-save typing between prepare and apply is **normal user behavior** that legitimately leaves sentinels for the next save (Gap B in the audit). A throwing assertion would crash the app on fast typing during slow saves; a log-only assertion is too quiet to be load-bearing. The structural fix for Gap B is a Step 4 candidate (#6) instead — once the apply-time mapping is robust to mid-flight inserts, this becomes worth revisiting.

## Step 4 status (bugs / hardening surfaced by the audit)

### Landed

- **D2 — Web `moveLinesInternal` silent fallback** ✅ Removed the `?? [newSentinelNoteId('surgical')]` fallback in `EditorState.ts:moveLinesInternal`; now throws if `calculateMove` returns a malformed permutation. No existing test relied on the fallback. Per `feedback_surface_errors`.
- **D3 — Snapshot-corruption silent-log** ✅ Fixed on both platforms. Web `EditorController.ts:restoreFromSnapshot` now throws on size mismatch (was silently substituting `?? []` for missing entries); Android `EditorController.kt:restoreFromSnapshot` now uses `check(...)` to throw (was `Log.e` then continuing). Tests not yet added for the throw path — manual verification only.
- **D5 — Stampless-IME-update on web** ✅ Resolved as a **false alarm.** Web's `resolveNoteIds.ts:62-65` stamps a fresh `split` sentinel at save time for any line with empty `noteIds`, providing equivalent coverage to Android's eager `stampNoteIdSentinelIfNeeded`. The save-edge arbiter is load-bearing; Android's IME stamp is a defensive belt-and-suspenders. No fix needed; documented for future readers.
- **D7 — Android `matchLinesToIds` line-0 foreign-id override** ✅ Fixed. The function now applies the parent override AFTER Phase 0 in both branches (existingLines-empty and main). Test `matchLinesToIds always assigns parentNoteId to line 0...` flipped from documenting the divergence to asserting the fix. Added second test for the existingLines-empty branch.

### Landed (round 2)

- **D1 — Inline-edit `matchLinesToIds` content-matching** ✅ Inline-edit save sites on both platforms now route through `session.getTrackedLines()` (structural `resolveNoteIds`) instead of `prepareInlineEditTrackedLines` + `matchLinesToIds` (content-matching). Web: `useSaveCoordinator.ts` (both `saveAll` and `saveInlineSession`). Android: `CurrentNoteViewModel.kt` (`saveAll`) and `NoteDirectiveManager.kt` (`saveInlineEditSession`, `saveInlineEditSessionSync`). `matchLinesToIds` is preserved for legitimate non-session callers (agent output, persist callbacks); those have only content + parentNoteId and have no structural input. A new regression test in `IdStabilityMutating.test.ts` verifies substantially-edited lines retain their real id through the structural path; pre-existing KNOWN BUG tests for `matchLinesToIds` direct invocation still pass and now have updated comments scoping them to the remaining content-only callers.
- **D6 — Web Gap B (stale apply-time mapping)** ✅ Added `EditorState.replaceSentinelIds(map)` which walks lines by head id (not by index). `useEditor.applyResult` now builds a `Map<sentinel, real>` from `result.createdBranchIds` against the prepare-time snapshot and calls `replaceSentinelIds`. Same fix on Android via `applySentinelReplacements` helper in `CurrentNoteViewModel.kt`, applied at both `persistCurrentNote` and `saveAll` apply sites. The two Gap B reproduction tests were flipped from KNOWN BUG assertions to fix verification: lines inserted between prepare and apply keep their sentinels intact, and prepare-time sentinels resolve to their real ids regardless of position shift.
- **D4 — Cross-tree paste duplicate-id in `containedNotes`** ✅ Verified not a bug on either platform. Both web's existing `NoteRepository.test.ts` "does NOT write cut-delete when a destination revives the line" test and Android's `NoteRepositoryTest.kt` equivalent got new D4 assertions: the source note's `containedNotes` write drops the cut line (via `mergeContainedNotes` 3-way: base had it, local doesn't, remote still does → result excludes it) AND the destination's `containedNotes` write adds it. Both pass on first run. The Android catalog agent's flagged concern was based on a static read of `globalSurvivingBranchIds`; the 3-way merge cleanly handles the cross-tree case in practice.

## Test files referenced (most relevant for Step 2)

**Web:**
- `web/src/__tests__/editor/NoteIdPropagation.test.ts` — split, merge, identity through edit/move/save
- `web/src/__tests__/editor/resolveNoteIds.test.ts` — sentinel vs real id validation, longest-content-wins arbiter
- `web/src/__tests__/integration/NoteIdentityLifecycle.test.ts` — full round-trip identity preservation
- `web/src/__tests__/data/NoteRepository.test.ts` — save planner, planSave behavior, soft-delete batches
- `web/src/__tests__/editor/RecycleLogic.test.ts`, `MoveLineLogic.test.ts`, `BackspaceDelete.test.ts`
- `web/src/__tests__/editor/PasteHandler.test.ts`
- `web/src/__tests__/data/NoteStoreCutBuffer.test.ts` — cross-note move identity
- `web/src/__tests__/hooks/useSaveCoordinator.test.ts` — multi-session save coordination

**Android:**
- `app/src/test/java/.../NoteIdPropagationTest.kt` — split, newline, identity through edit
- `app/src/test/java/.../ResolveNoteIdsTest.kt` — duplicate id resolution, content-length-wins
- `app/src/test/java/.../util/PasteHandlerTest.kt`
- `app/src/test/java/.../undo/UndoManagerTest.kt`
- `app/src/test/java/.../data/NoteRepositoryTest.kt` (lines 303-560+; critical :330 asserting no aliasing on duplicate content)
- `app/src/test/java/.../data/LineReconciliationTest.kt` — exact and similarity content match in inline-edit reconciliation
- `app/src/androidTest/java/.../UndeleteSkipsEarlierBatchFlowTest.kt`

## Open questions (deferred — investigate during Step 2 or Step 4)

- **Snapshot-corruption: web behavior** (D3 verification): how does `UndoManager.ts:196` handle size mismatch between `lineContents` and `lineNoteIds`? If it silently continues like Android, both need fixing.
- **Cross-tree paste duplicate-id on web** (D4 verification): does the equivalent multi-session flow produce a destination `containedNotes` entry for an id the source still claims?
- **Stampless-IME on web** (D5 verification): trace every web entry point that could result in a `LineState` with empty `noteIds` and non-empty content. If such a path exists, port `stampNoteIdSentinelIfNeeded`.
- **Apply-time stale mapping** (D6 verification): write a torture-test scenario for rapid typing during a slow save, asserting all sentinels eventually get real ids.
- **Toggle bullet/checkbox on Android — id contract**: verified the ops exist; confirm they don't touch `noteIds` (likely PARITY; the bullet/checkbox state lives on the line itself, not the id).
- **Undo-of-delete vs concurrent allocation**: open design question on both platforms. If user deletes line A, creates new sibling B, then undoes the delete, A's original id is restored. If B somehow got A's id (unlikely with sentinels but possible across save boundaries), collision results. Post-undo runtime assertion should catch this — see Step 3.

## Source artifacts

Per-agent detailed catalogs lived at `/tmp/phase3-audit/{1a,1b,1c,1d,1e,1f,1g}-*.md` during the audit. Their content is consolidated here; the raw outputs are not committed to the repo (they're audit-session scratchpads, not authoritative).
