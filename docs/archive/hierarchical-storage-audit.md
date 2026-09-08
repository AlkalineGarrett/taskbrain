# Phase 6 (Hierarchical Storage) — Pre-implementation audit

> **ARCHIVED — Phase 6 is COMPLETE (2026-08-06).** This pre-implementation audit did its job: the dual-write → oracle → reader-flip (F1 → F2) sequence landed on both platforms and the temporary oracle scaffolding (`assertParentBranchIdsConsistent` / `setStructuralParentOracle` / `structuralParentOracle.test.ts` / `StructuralParentOracleTest.kt`) has been deleted. It's retained as the historical record of the audit findings and rationale. See `hierarchical-storage.md` for the completion summary. **Not a live to-do; do not "resume from this doc."**

Companion to `docs/archive/hierarchical-storage.md`. Captures the audit findings, the open decisions, and the planned implementation entry point.

## Status

- Phases 1–5 landed (Phase 1 Recycle 2026-05-12, Phase 2 DSL parity 2026-05-13, Phases 3–5 2026-05-13/14); Phase 6 remains before Phase 7.
- **Phase 6 core started 2026-07-23 (uncommitted working tree).** Approach chosen: **dual-write → oracle → flip** (readers stay on tabs until an atomic cutover). Landed so far, both platforms, verified inert (full unit suites green):
  - Step 1 (partial): `LineState.parentBranchId` field added (web `LineState.ts`, Android `LineState.kt`), seeded at editor init only (`EditorState.initFromNoteLines`) from the loaded tab depth via `deriveParentBranchIds` (web `deriveParentBranchIds.ts`, Android `DeriveParentBranchIds.kt`, each with a mirrored unit test). `deriveParentBranchIds` is a line-for-line mirror of `planSave`'s tab-stack derivation.
  - **Dual-write oracle** (`assertParentBranchIdsConsistent` + `setStructuralParentOracle`, default OFF, wired into `EditorState.notifyChange`): asserts the natively-maintained `parentBranchId` matches the tab derivation after every mutation. Proven to have teeth by `structuralParentOracle.test.ts` / `StructuralParentOracleTest.kt`. This is temporary scaffolding, deleted at the reader flip.
  - **Shared flip-safe derivation core** (`deriveParentsFromDepths` + `structuralDepths`, both platforms): `deriveParentsFromDepths` is the single positional stack algorithm that both the tab seed and every per-op conversion delegate to (so they cannot drift); `structuralDepths` reads depth from the `parentBranchId` chain (never tabs), so per-op logic built on it survives the flip and keeps the oracle a genuine pointer-vs-tab cross-check. `EditorState.tabDepthsFromStructure()` adapts it to tab-convention depths (root and top-level both 0).
  - **Per-op conversion contract:** each mutation site produces a `newDepths` array aligned to the post-op line array (from `tabDepthsFromStructure()` ± the op's own delta / permutation / splice), then calls `deriveParentsFromDepths` + assigns pointers. That single contract keeps every op flip-safe (depth from structure, not tabs) and oracle-consistent.
  - **indent / unindent converted (both platforms, 2026-07-24):** `indentInternal`/`unindentInternal` snapshot depths → bump/drop selected → re-derive, reproducing today's POSITIONAL detach-on-indent, with the first-child indent now a no-op (Locked decision #1). Verified oracle-on by `indentStructuralParent.test.ts` / `IndentStructuralParentTest.kt` (5 tests each). Tests that pinned the old meaningless first-child tab updated (`EditorState.test.ts`/`EditorStateTest.kt`, `IdStabilityPreserving*`, Android `UndoManagerTest`).
  - **reorder cluster converted (both platforms, 2026-07-24):** move up/down (`moveLinesInternal`), recycle (delegates to move), and sort-completed (`sortCompletedToBottom`) capture per-line depth before the reorder and re-derive parents positionally on the new order (decision F: recompute from destination). Web rebuilds lines (permute via `newLineOrder`); Android reorders instances in place (depth keyed by identity) / sort permutes content+ids in place. Verified oracle-on by `reorderStructuralParent.test.ts` / `ReorderStructuralParentTest.kt` (4 tests each).
  - **split / merge cluster converted (both platforms, 2026-07-24):** split (`createNewLineWithPrefix` choke + `splitLine` cursor-in-prefix branch) inserts the after-half at the source depth so a child reattaches positionally to the after-half; merge (`deleteLineAndMergeIds` / `mergeToPreviousLine` / `mergeNextLine`) drops the removed line's depth entry so orphaned children promote to the nearest surviving shallower line. Shared choke: `EditorState.reassignParentsFromDepths(newDepths)`. **Load-bearing subtlety the oracle caught:** `splitBranchIds` arbitration can move the original id onto the after-half, which *transiently dangles* a child's `parentBranchId` — so the depth snapshot (`tabDepthsFromStructure`) MUST be taken **before** `splitBranchIds`/`mergeBranchIds`, else the child's depth reads as 0 and it wrongly reparents to the root. `createNewLineWithPrefix` takes an optional `preDepths` for exactly this. Verified oracle-on by `splitMergeStructuralParent.test.ts` / `SplitMergeStructuralParentTest.kt` (4 tests each).
  - **multi-line boundary ops converted (both platforms, 2026-07-24):** two flavours. (1) *Surgical replace / delete-selection* (`replaceRangeSurgical` web; `deleteSelectionInternal`/`replaceSelectionInternal` → `removeSelectedRange`/`insertTextAt` Android): untouched lines keep structural depth (identity-keyed, flip-safe), the boundary lines + newly inserted lines take their resulting leading-tab depth, then re-derive positionally (helpers `captureStructuralDepthsExcluding`/`reassignParentsAfterBoundaryEdit` on Android). (2) *Tab-payload boundaries* (`reassignParentsFromTabs`): paste (`applyPasteResult*`), undo-restore (`restoreFromSnapshot`), agent-rewrite (web `updateFromText`; Android has none — replaced by surgical/directive helpers), directive insert/append (web `useDirectiveMutations` CONTENT_APPENDED; Android `replaceFirstLineContent`/`appendContent`). These are inherently tab-driven (the payload carries its own indentation) and stay oracle-consistent because a retained line's tab depth equals its structural depth during dual-write. **Reconcile / external reload** goes through `initFromNoteLines` (already seeds parents) — no separate work. Directive CONTENT_CHANGED (line-0 edit) and `replaceDirectiveText` don't change depth, so they need nothing. Verified oracle-on by `multilineStructuralParent.test.ts` / `MultilineStructuralParentTest.kt` (5 tests each). Full web (1954 pass) + Android unit suites green.
  - **Increment A construction/mutation-site conversion is now COMPLETE on both platforms.** Every line-count / reorder / depth-changing site maintains `parentBranchId` natively; targeted oracle-on suites cover each cluster.
  - **Global-oracle gate RUN as a diagnostic 2026-07-24 — passed clean on both platforms.** Temporarily forced the oracle on for every test (web: `beforeEach` in `setup.ts`; Android: `isStructuralParentOracleEnabled()` hardcoded true), ran the full suites, then reverted. Result: web **1 failure / 1956**, Android **1 failure / 2991** — in both cases the *same self-referential* test (`structuralParentOracle*.test > "fires from notifyChange only when enabled"`), which asserts the oracle is off by default and is deleted at the flip anyway. **No real missed sites.** The run surfaced and fixed one genuine issue: the `controllerWithNoteIds` web fixture built `LineState`s without seeding `parentBranchId`, so `tabDepthsFromStructure` read all-zero depths and a subtree sort mis-parented the child — fixed by seeding the fixture via `reassignParentsFromTabs` (production always seeds via `initFromNoteLines`). **Takeaway: the ops correctly assume the pre-op state is already consistent (seed + maintain invariant); any fixture that builds `LineState`s directly must seed.**
  - **Real-data diagnostic surface (2026-07-24, both platforms).** For soaking on real data the oracle must **never throw** (a throw in `notifyChange` would interrupt a live edit) — and since tabs are still authoritative, a drift is a *signal*, not data loss. So the drift check is split:
    - `findParentBranchIdViolations(lines)` — pure, returns the drifted lines (editor layer).
    - **`StructuralMismatchStore`** (`web/src/data/StructuralMismatchStore.ts` / `app/.../data/StructuralMismatchStore.kt`) — **persists** distinct drifts (localStorage / SharedPreferences) so they survive restarts. Dedup key = `noteId + violation signature`, so the same drift on the same note is one record with an occurrence count; the same drift on a different note is distinct. Capped at 500 records (oldest dropped).
    - **Counter badge left of Undo** (web `StructuralMismatchCounter.tsx` in `CommandBar`; Android `StructuralMismatchCounter.kt` in `StatusBar`) — shows the distinct-record count; **black on zero, red when > 0**. Dev/debug builds only (`import.meta.env.DEV` / `BuildConfig.DEBUG`).
    - **Admin → Mismatches** — full detail per record (note, first/last seen, occurrences, each drifted line with expected-vs-actual) plus **Copy all** (whole report to clipboard) and **Clear**.
    - Wiring: `EditorState.notifyChange` records to the store when `isStructuralParentOracleLoggingEnabled()`; enabled in web `main.tsx` (DEV) and Android `TaskBrainApplication.onCreate` (DEBUG, which also `attach`es the store for persistence). The **throwing** oracle stays test-only. Covered by `structuralParentOracleLogging.test.ts` (11) / `StructuralMismatchStoreTest.kt` (7).
  - **Scaffolding proven INERT (2026-07-24).** `indentInternal` used to read `parentBranchId` to decide its decision-#1 no-op — and that decision controls whether a tab is written, i.e. what gets **saved**. So a drifted pointer could silently drop a real indent, or fabricate a spurious one. Fixed: during dual-write the sibling test reads the *authoritative* representation (the tab derivation); it flips to the pointer chain with every other reader. Pinned by `structuralScaffoldingInertness.test.ts` / `StructuralScaffoldingInertnessTest.kt` — 7 ops × 2 pointer-corruption shapes × 2 platforms, asserting saved text is byte-identical to a clean run. Also: `notifyChange` now wraps diagnostics in `try/finally` so `onTextChange` (which marks the note dirty and schedules the save) **always** fires — a throwing diagnostic can no longer silently lose an edit.
  - **The oracle's coverage is asymmetric — know which half is real.** At the structural sites (indent/unindent/move/recycle/sort/split/merge) the pointer is computed from the pointer chain ± the op's delta and compared against the tab derivation: a genuine independent cross-check. At the six **tab-derived** sites (load-seed, paste, undo-restore, agent-rewrite, `updateBranchIds`, directive-append) the pointer is assigned *from* `deriveParentBranchIds`, so the oracle compares the tab derivation **against itself** and can never fail. Two mitigations: (a) `findStructuralPointerAnomalies` — representation-independent (every non-null pointer must resolve to a *strictly preceding* line; catches dangling/self/forward refs), wired into both the oracle and the diagnostic; (b) the stored-hierarchy check below.
  - **Stored-vs-tab hierarchy verification (both platforms, wired into `initFromNoteLines`).** `compareStoredHierarchyToTabs` compares Firestore's `NoteBranch.parentId` — the only genuinely independent source, and the one the editor reads *after* the flip — against the tab layout of the reconstructed lines, on **every note load**, for every editor (main, inline-edit, embedded). Read-only, contained, records into `StructuralMismatchStore` tagged `STORED` (pointer drift is tagged `POINTER`). It answers the actual flip question: *would switching readers to the structural pointer change the tree we persist?* **Known semantic gap it detects:** tab derivation refuses to make an empty line a parent, so a stored tree that parents a child directly onto an empty branch disagrees by design — flipping would move that child. `planSave` applies the same empty-line rule when writing, so data it wrote is consistent; a hit therefore indicates legacy/non-`planSave` structure that blocks the flip for that note.
  - **Coverage instrumentation (2026-08-01, both platforms).** A clean mismatch store proves "no drift was *seen*" — not that the drifting path ever *ran*. The mismatch store records only failures, so a green counter after a passive soak could equally mean "all paths correct" or "half the paths never executed." `StructuralCoverageStore` (`web/src/data/StructuralCoverageStore.ts` / `app/.../data/StructuralCoverageStore.kt`) closes that gap: it counts EXECUTIONS of every parentBranchId path and both checks, and its report enumerates *all* `KNOWN_PATHS` including the zeros — the unexercised paths are the point. Instrumented at the two chokes (`reassignParentsFromDepths` / `reassignParentsFromTabs`) via a threaded `coverageLabel`, plus the two check sites; each op passes its label (indent/unindent/move/recycle/sort-completed/split/merge/surgical-edit; load-seed/paste/undo-restore/agent-rewrite [web only]/directive-append; pointer-check/stored-check). Per-path it tracks total count, distinct notes (the breadth metric that matters for the checks), and last-seen. Same enablement gate as the oracle (dev/debug), persisted; persists only on a *structural* change (new label or new distinct note) so the per-keystroke `pointer-check` doesn't hammer storage. Read from **Admin → Coverage** (`Coverage (exercised/total)`). Covered by `StructuralCoverageStore.test.ts` (6) + `structuralCoverageWiring.test.ts` (5) / `StructuralCoverageStoreTest.kt` (7). **Use it to drive a *deliberate* exercise pass before the flip** — passive observation leaves the load-bearing pointer-ops (split/merge/sort/recycle) and the per-note stored-check breadth unproven.
  - **STORED-check transient false positive found & fixed (2026-08-02, both platforms).** A test note tripped the STORED check during an unindent. Device forensics (logcat + the on-device Firestore SQLite cache) showed the synced end-state was **fully consistent** (`parentId` matched the parents' `children`), and the mismatch was logged **~1 second before** the save's atomic echo landed. Root cause: `verifyStoredHierarchyAgainstTabs` compared the editor's **live (optimistic, unsaved) `lines`** against the stored `parentId`, which still held the pre-save value (raw `branches` only advance on Firestore sync; `updateNoteText` optimism touches only reconstructed `_notes.text`). During the save→echo window the two legitimately disagree, so ordinary edits produced transient false positives — undermining the "clean soak gates the flip" premise. **Fix:** the check now derives its tab layout from `NoteStore.reconstructLinesFromCache(noteId)` (the settled raw-branch tree) instead of the editor's live lines, gated on `isLoaded()`. It compares two *stored* representations, so an unsaved editor edit can't trip it. **Corrected model of what it catches:** reconstruction is *`parentId`-authoritative* (walks `children` for order but skips any child whose `parentId` disagrees — `NoteReconstruction` line ~195 — and appends strays by `parentId`), so a raw children-vs-`parentId` disagreement auto-heals and is NOT reported. The one genuine case that survives is the **empty-line-parent gap** (`deriveParentBranchIds` refuses an empty line as parent; a stored `parentId` pointing at an empty branch disagrees) — the real flip blocker. Pinned by `storedCheckOptimisticWindow.test.ts` (2) / `StoredCheckOptimisticWindowTest.kt` (2): transient window → no record; empty-line gap → still recorded. **Increment-C implication (unfixed, flagged):** post-flip the editor *seeds* `parentBranchId` from stored `parentId`, so a reconcile landing in that same optimistic window would seed a stale parent — the seed-source switch needs its own settle guard when the flip is built.
  - **Indent/unindent pointer drift found & fixed (2026-08-02, both platforms).** The oracle surfaced a real bug: an `indent → unindent` round-trip on the device note "scratch testing" left `parentBranchId` disagreeing with the tab layout (oracle POINTER drift). Root cause was **gaps** — states where a line's leading-tab count exceeds its structural (pointer-chain) depth. `deriveParentBranchIds` tolerates gaps (parent = nearest preceding *strictly-shallower* content line, not exactly one less), so a gap state passes the oracle, but then `tabDepthsFromStructure()` (chain depth) diverges from the text, and the next op — which seeded `newDepths` from the chain while mutating the text — drifted. Two gap sources: (1) indent's decision-#1 counted an **empty** previous line as a valid sibling, but an empty line can never be a parent, so indenting "under" it only added a tab (gap) without reparenting; (2) unindenting a line left its deeper descendants behind at their old tab depth (gap). **Fix (systemic — all reorder/reindent ops):** (a) indent's decision #1 now requires a *content-bearing* previous sibling; (b) every op that reorders or reindents lines re-derives `parentBranchId` from the **resulting text tabs** rather than seeding from `tabDepthsFromStructure()` — `indentInternal`/`unindentInternal` seed `newDepths` from `lines.map { tabDepth(text) }`; `moveLinesInternal`, `sortCompletedToBottom`, and recycle (which routes through move) end with `reassignParentsFromTabs(...)`. The text is the dual-write representation the oracle checks against, so pointers derived from it can't drift even across gap states. **Not touched:** the split/merge sites (`createNewLineWithPrefix` / `splitLine` / merge) deliberately capture `preDepths` from the structure BEFORE `splitBranchIds` to survive the transient-dangling-pointer window — they're pinned by `splitMergeStructuralParent*` and left as-is pending a separate gap audit. **Flip note:** this reverts these ops' depth *seed* from the pointer chain to tabs; it does NOT touch pointer *maintenance* (`reassignParentsFromDepths` unchanged, pointers stay correct). At the flip the seed switches back to the chain (no tabs ⇒ no gaps possible). Pinned by exhaustive brute-force guards with the throwing oracle on — every indent/unindent sequence ≤4 (`indentDriftRepro.test.ts` / `IndentDriftReproTest.kt`, 589→0) and every single-line move sequence ≤3 (`moveDriftRepro.test.ts` / `MoveDriftReproTest.kt`, 82→0) — over an empty-line-plus-subtree structure. **Residual:** gaps are still *representable* (a line's text can carry more tabs than its structural depth); `planSave` tolerates them (nearest-preceding-shallower). No drift, no data loss — but a full fix (forbid gaps: clamp indent to parent+1, keep subtrees contiguous) is deferred as its own change.
  - **Next: Increment C (the atomic flip).** Gated on a clean real-data soak with both check kinds green **and** the coverage report showing every load-bearing path actually exercised (not just zero drift — see coverage bullet above). Note the oracle is a *verification campaign*, not permanent infrastructure — run it globally on during verification, then delete it with the tab representation. Make the harness flip permanent (oracle on by default in test setup, delete/adapt the one toggle test), then: readers (`planSave`, render, `createMultiLineNote`) switch to `parentBranchId`; tabs leave `LineState.text`; `lineParentBranchIds` is added to `UndoSnapshot`; the oracle + `deriveParentBranchIds` (tab derivation) are deleted. Paste/undo/agent/directive then read depth from their payload directly and retained lines keep their pointers. This is the irreversible-direction change — worth a review checkpoint before starting.
- Audit refreshed 2026-05-27 against post-rename code (Landings 1a/1b/2). The pre-rename version of this doc significantly misframed the scope — see "What the rename changed" below.
- **Re-verified 2026-05-31** against current code (after the alarm/Schedule/LinkVal branchId renames landed). Scope of the re-verification: the load-bearing sites only — `planSave`, `createMultiLineNote`, `NoteReconstruction`, the undo snapshot, `LineState`, the render regex, and the "four sites that matter most." The broad prefix-helper reader/writer tables below are as-of-2026-05-27 and still carry the "re-confirm before switchover" caveat. Three stale claims were corrected: (a) the undo field is **already** `lineBranchIds` (not `lineNoteIds`) on both platforms; (b) the per-line content-length field is **already** `branchIdContentLengths` (not `noteIdContentLengths`); (c) the "selection-delete of a non-leaf line orphans its descendants in Firestore" claim was **wrong** — see the non-leaf-delete correction in "Audit 4 — Save flow" below. The correction is backed by a test (`app/src/androidTest/.../saverefactor/NonLeafDeleteBehaviorTest.kt`).
- Audits run: storage layer (already tree-aware), tab-readers, tab-writers, undo-system, save-flow. Findings below.
- Production code changes to date: the inert scaffold + oracle described in the Status bullets above. The readers (`planSave`, render, `createMultiLineNote`) are unchanged and still derive depth from tabs. Open decisions revisited.

## Re-verification after the index→line-ID refactor (2026-08-03)

The editor's index→line-ID addressing refactor (Stages 1–7 + follow-ups, commits `4554129`..`0621bdc`) landed **after** this audit was last refreshed (`f2f2aa0`). A holistic re-verification found the audit's cited reader/writer sites all still exist (line numbers shifted — see "Line numbers" at the end of this section) and, more importantly, that the refactor **pre-built much of the flip's identity work** while introducing a few new must-switch sites the tables below don't list. This section supersedes the specific stale claims it names.

**Already done by the refactor (was a flip TODO, now closed — do NOT re-plan):**
- **`parentBranchId` is remapped at sentinel→real on both platforms** (`EditorState.replaceSentinelIds`, the "Phase 6: a child's parentBranchId references its parent's head" block; covers main + inline save paths, since `sentinelToReal` is built from every `createdBranchIds`). The "child points at parent's stale id after a save remap" hazard is closed.
- `focusedLineId` is the focus source of truth (`focusedLineIndex` is a get/set shim over it); the undo grouping key is `editingLineId` (a stable `effectiveId`), not an index.
- The structural-parent **depth math stayed positional** (`this.lines`-indexed). The refactor layered id-addressing (focus / render row keys / `LineLayoutCache` / per-line op entry points) as a *shell* over the unchanged positional core, so **the flip does not have to move depth logic into id-space.**

**New must-flip reader NOT in Audit-1 — treat as a fifth "site that matters most":**
- **`canIndentLines` / `canIndent` / `canUnindent`** (`EditorState` — web `~:461-479`, Android `~:628-644`), added with the indent/unindent gray-out. `canIndentLines` reads `deriveParentBranchIds` (tabs) + `tabDepth(text) < text.length`; `canUnindent` reads `text.startsWith('\t')`. `canIndentLines` also gates `indentInternal`'s Decision-#1 no-op — a **savable** decision (drops or fabricates an indent) — so at the flip it must switch to the pointer chain with the same care as `planSave`.

**Undo (supersedes Audit-3 "just add a field" and entry-point step 11):** `restoreFromSnapshot` currently rebuilds lines from `lineContents` (tabs intact) and calls `reassignParentsFromTabs('undo-restore')`. Once tabs leave `lineContents` that call reads nothing, so the flip must:
- capture `lines.map(l => l.parentBranchId)` in `captureSnapshot`;
- restore it directly in `restoreFromSnapshot` and **delete the `reassignParentsFromTabs('undo-restore')` call**;
- extend the corruption guard (`lineContents.length !== lineBranchIds.length`) to `lineParentBranchIds.length`;
- add an "unresolvable restored pointer (a stale sentinel after a post-snapshot save-remap) → re-derive positionally" fallback — pin with a `snapshot → save(remap) → undo` test.
`UndoSnapshot` already gained `focusedLineId` in Stage 6 (both platforms); the flip adds `lineParentBranchIds` alongside it. The Audit-3 snapshot snippets below are pre-Stage-6 (see "shape corrections").

**Plan/reality mismatch — `indentLine(branchId)` does not exist and should not:** Stage 5 ("op APIs take lineId") id-ified only the **per-line IME/text ops** (split / delete-merge / checkbox-on-line / cursor / content-update / directive-edit). The **command-bar structural ops** (`indent` / `unindent` / `move*` / `toggleBullet`) stayed **selection/focus-based on both platforms.** Entry-point step 5 and `hierarchical-storage.md` step 5 should read "`indentInternal` reparents the selected block," not a per-line `indentLine(branchId)` signature.

**Move section is stale:** `moveLinesInternal` already implements recompute-from-destination via `reassignParentsFromTabs(coverageLabel)`. The "Move up/down semantics — re-evaluated" section still frames it as an open three-way decision; rewrite it around the current shape. Flip replacement: permute the pre-move structural depths onto the new order (no tabs to read).

**P1 — tests / notes:**
- **Copy-reference has no oracle coverage.** `handleCopyReferenceLine` (web `NoteEditorScreen.tsx`) does a **single-entry** `replaceSentinelIds` on the focused line *outside a save* — the one sentinel-remap path `notifyChange`'s oracle never sees. Add a "copy-reference a parent line → save → children's `parentId` resolves" test.
- **Seed-guard scope:** `initFromNoteLines` already seeds `parentBranchId` `parentId`-derived (via the reconstructed tabs), so the flip's "seed from stored `parentId`" (step 2) is mostly *dropping the tab round-trip*. The settle-guard the 2026-08-02 status bullet flags is specifically for the reconcile-in-optimistic-window (`preserveCursor` reload) path; reuse `verifyStoredHierarchyAgainstTabs`'s stored-vs-stored model.
- **Identity discipline for the flip:** pointer references use the mutable head id and MUST be remapped at save (done for `parentBranchId`); anything needing save-stable identity uses `tempId` (see the inline-editor row-key rule in `docs/main-vs-inline-editor.md` — Stage 7 keys inline rows by `tempId`, not `effectiveId`, precisely because `effectiveId` changes at the save remap).

**Corrections to citations elsewhere in this doc:**
- `NoteRepositoryOperations` is at `web/src/dsl/runtime/` (not `web/src/data/` as cited at line ~71).
- Android `MoveTargetFinder.kt` is at `ui/currentnote/move/` (relocated in an earlier commit, **not** this refactor; web stays `web/src/editor/MoveTargetFinder.ts`).
- The Audit-2 tab-writer rows for `BulletTextTransformer.kt:324` (space-to-tab) and `CurrentNoteScreen.kt:621-622` (space-key indent) are **GONE** — `handleSpaceToTabIndent` was removed per Decision E2 (2026-05-31); those two writer rows were never reconciled with that decision.

**Shape corrections (the Audit-3 / Audit-4 code snippets are pre-refactor):**
- `UndoSnapshot` now carries `focusedLineId` (web: 5 fields; Android: 6) — see the Audit-3 snippet.
- `LineState` already carries the scaffold `parentBranchId` (Android `mutableStateOf` at `~:38`; web equivalent) — the Audit-4 `LineState` snippet predates it, and `branchIdContentLengths` moved (Android `:34`→`:47`).

**Line numbers:** the Audit-1/2/4 tables and the "four sites that matter most" refs are stale by tens of lines — e.g. web `NoteRepository` planSave block `:698`→`~:724+`, per-descendant write `:866-873`→`~:890-912`, `createMultiLineNote` `:1181`→`:1211`, `newNoteData` `:310`→`:336`; Android `planSave` `:643-661`→`~:638-652`, `newNoteData` `:116`→`:111`; `LineState` toggles/`indent`/`extractPrefix` +10–16 on both platforms; `EditorController` cut/copy strips web still `:52`/`:68`, Android `:364`/`:519`/`:592`→`:387`/`:545`/`:618`, web `getSelectedTextWithPrefix` `:562`→`:598`, prefix-guard `:1180`→`:1277`. **Re-derive line numbers at each subsystem's switchover** rather than trusting the refs — nothing was deleted, everything moved.

## What the rename changed (load-bearing)

The original audit's framing — "today, a note's children are stored as a flat ordered list (`containedNotes`); hierarchy is purely visual, derived from tab-prefix counts" — was wrong even before the rename, and the rename made the gap obvious.

Reality today:

1. **Every line is its own Firestore doc (`NoteBranch`) with `parentId` set to its immediate hierarchical parent's branchId** — not the root, not the containing note. `NoteRepository.planSave` already writes this correctly: `parentNoteId: effectiveId(parentOfLine[i])` (web `NoteRepository.ts:872`, Android `NoteRepository.kt:788`).
2. **Tabs are already stripped from `selfLine` at save time.** `linesToSave[i].content.replace(/^\t+/, '')` (web `NoteRepository.ts:864`) / `linesToSave[i].content.trimStart('\t')` (Android `NoteRepository.kt:769`). The Firestore data is already tab-free; depth lives in `parentId` / `children`.
3. **Reconstruction already walks the parent tree (not tabs).** `NoteReconstruction.ts:184` iterates `parent.children`, recurses on each child, and computes `childDepth` by recursion. Tabs are re-prefixed at the join step (line 208: `lines.push({ content: childPrefix + child.selfLine, branchId: child.id })`) for the editor's benefit only.

The redundancy that Phase 6 actually has to remove is between **editor `LineState.text` (carries tabs as the editor's depth representation)** and **`NoteBranch.parentId` (already structurally correct)**. The save path re-derives `parentId` from `LineState.text` tabs on every save, throwing away the editor's already-implicit hierarchy and rebuilding it from text.

**Schema doesn't change.** Open decisions A, B from the prior version are moot.

## Storage layer (pre-existing condition)

Quoting the current `NoteBranch` interface (web; Android mirrors via `@PropertyName`):

```typescript
export interface NoteBranch {
  id: string
  parentId: string | null      // ← immediate hierarchical parent (root: containing-note id; descendant: parent line's branchId)
  children: string[]            // ← ordered list of direct child branchIds
  rootId: string | null         // ← the user-facing Note's root branch id
  selfLine: string              // ← tab-stripped first-line content
  childrenBase: string[] | null // ← 3-way-merge anchor for children list
  // ...other fields not relevant to hierarchy
}
```

Firestore on-disk field names (preserved via `@PropertyName`): `parentNoteId`, `containedNotes`, `rootNoteId`, `content`, `containedNotesBase`. In-code reads/writes use the new names.

`parentId` semantics in practice (verified by reading every code path that writes it):

- **Root branch (= user-facing Note):** `parentId` is **always `null`**. Every note-creation path sets it to null: `NoteRepository.newNoteData` defaults `parentId ?? null` (web :310, Android :116) and no caller passes a non-null value; the DSL's `createNote` hard-codes `parentNoteId: null` (web `NoteRepositoryOperations.ts:61`); the synthesized empty Note in `loadNoteFullyAwait` uses `parentId = null` (Android :174).
- **Descendant branch:** `parentId` points at the *immediate parent line's branchId* — populated by `planSave` from the tab-stack derivation.

The schema permits a non-null root `parentId` (note-level "folder" hierarchy), and reconstruction's `branch.parentId == null` check (`NoteReconstruction.ts:39`) is the load-bearing "is-a-root" predicate. But no active code populates that sense. Phase 6 doesn't have to worry about preserving folder-hierarchy semantics that aren't being used.

## Audit 1 — Tab-readers (current code, hierarchy-relevant)

> ⚠ **Line numbers stale + one reader missing** (see "Re-verification 2026-08-03"): everything below still exists but has shifted by tens of lines; add `canIndentLines`/`canIndent`/`canUnindent` (`EditorState`) as a new must-flip reader not in this table.

Every place that currently parses tabs to derive depth or strips them to access pure content. **Excluded** from this count: DSL lexer whitespace handling, DSL `tab` character constant, DSL AST normalizer's `\t → \\t` escaping for cache keys, and alarm-marker extraction — these are orthogonal to outline hierarchy.

### Web (14 sites)

| File:line | What it reads |
| --- | --- |
| `web/src/editor/IndentationUtils.ts:6` | `getIndentLevelFromText()` — while-loop counts leading `\t` |
| `web/src/editor/LineState.ts:73, 99, 125` | `toggleBullet`/`toggleCheckbox`/`toggleCheckboxState` — `/^\t*/` to measure indent before re-emitting prefix |
| `web/src/editor/LineState.ts:140` | `extractPrefix()` — character walk over leading tabs |
| `web/src/editor/LinePrefixes.ts:18, 23, 27, 36, 44` | `getPrefix`/`hasBullet`/`hasCheckbox`/`removePrefix`/`addPrefix` strip or measure `^\t+` / `^\t*` |
| `web/src/editor/ClipboardParser.ts:21, 45-49` | Internal + markdown parsers — `/^\t*/` and `\t→4 spaces` for depth calc |
| `web/src/editor/PasteHandler.ts:178` | dest-indent extraction for paste-shift |
| `web/src/editor/EditorController.ts:52, 68` | cut/copy clipboard recording — strip `^\t+` for content-match |
| `web/src/editor/EditorController.ts:1180` | prefix-guard: `/[^\t]/` confirms no non-tab chars |
| `web/src/editor/MoveTargetFinder.ts:134` | strip `^\t+` for move-target content compare |
| `web/src/components/EditorLine.tsx:65-66` | **Render-time** — `/^\t*/` per line per render to compute CSS indent |
| `web/src/editor/CompletedLineUtils.ts:12, 142, 150` | Checked-line block-depth + tab-strip empty-check |
| `web/src/data/NoteRepository.ts:698, 724, 726, 802, 864` | **`planSave` parent-stack derivation** + per-line content strip |
| `web/src/data/NoteRepository.ts:1181, 1184, 1209, 1211` | `createMultiLineNote()` parent-stack derivation |

### Android (13 sites)

| File:line | What it reads |
| --- | --- |
| `app/.../ui/currentnote/util/IndentationUtils.kt:16` | `getIndentLevel()` — `takeWhile { it == '\t' }` |
| `app/.../ui/currentnote/LineState.kt:113, 143, 172` | `toggleBullet`/`toggleCheckbox`/`toggleCheckboxState` — `takeWhile` for depth |
| `app/.../ui/currentnote/LineState.kt:197` | `extractPrefix()` — char walk |
| `app/.../ui/currentnote/util/LinePrefixes.kt:27, 35, 42, 58, 69` | Prefix helpers — `trimStart(TAB[0])` |
| `app/.../ui/currentnote/util/ClipboardParser.kt:49, 70-71` | Internal + markdown paste |
| `app/.../ui/currentnote/util/PasteHandler.kt:160` | Paste-shift indent |
| `app/.../ui/currentnote/util/TextLineUtils.kt:74, 81` | `extractIndentation()` / `removeIndentation()` |
| `app/.../ui/currentnote/util/CompletedLineUtils.kt:11, 138, 189` | Checked-line block-depth |
| `app/.../ui/currentnote/util/BulletTextTransformer.kt:162, 313, 337, 347` | Enter handler reads `leadingTabs` + indent-area validation |
| `app/.../ui/currentnote/MoveTargetFinder.kt:166` | strip for move-target content compare |
| `app/.../ui/currentnote/selection/LineSelectionUtils.kt:81` | Selection-unindent guard |
| `app/.../ui/currentnote/EditorController.kt:364, 519, 592, 1356` | cut/copy strip; prefix guards |
| `app/.../data/NoteRepository.kt:622, 650-651, 769, 977, 980, 1005-1006` | **`planSave` parent-stack derivation** + `createMultiLineNote` |

### Reader audit notes

- **`CompletedLineUtils` parity confirmed.** Both platforms have it now (`web/src/editor/CompletedLineUtils.ts` + `app/.../ui/currentnote/util/CompletedLineUtils.kt`). The pre-rename audit said "Android-only" — that was either always wrong or web caught up since. Either way, no parity gap to chase.
- **No DSL code reads tabs from line text.** Directives consume reconstructed notes (or the per-line `selfLine`, which is already tab-free); depth never surfaces to the DSL evaluator. The DSL Lexer's `\t` handling is for *DSL source* whitespace, unrelated.
- **The Firestore listener / `NoteStore` doesn't parse tabs** — it stores raw `NoteBranch` records as-is, then reconstruction synthesizes depth from `parentId`.
- **All editor-side hierarchy is computed from tabs in `LineState.text`.** No precomputed parent / depth cache exists on `LineState`. The sites that matter most are: render (`EditorLine.tsx:65`), save (`planSave`), indent/unindent (`LineState` indent/unindent), toggle operations, **and — added 2026-08-03 — the gray-out/guard reader `canIndentLines`/`canIndent`/`canUnindent` in `EditorState`** (its no-op decision is savable; see "Re-verification"). Line numbers here are stale — re-derive at switchover.

## Audit 2 — Tab-writers (current code, hierarchy-relevant)

> ⚠ **Two rows now GONE** (see "Re-verification 2026-08-03"): `BulletTextTransformer.kt:324` (space-to-tab) and `CurrentNoteScreen.kt:621-622` (space-key indent) were removed with `handleSpaceToTabIndent` per Decision E2 — these writer rows were never reconciled with that decision. Remaining line numbers are stale.

Every place that emits tabs to line text or to clipboard/export output. **Excluded:** DSL `tab` character constant, DSL AST normalizer escaping, alarm markers.

### Web (3 sites)

| File:line | What it writes |
| --- | --- |
| `web/src/editor/LineState.ts:59` | `indent()` — prepends single `'\t'` to `text` (the only place tabs originate in editor state) |
| `web/src/editor/ClipboardParser.ts:202` | `buildLineText()` — `'\t'.repeat(indent) + bullet + content` (clipboard export builder; also called by `PasteHandler` for paste reconstruction) |
| `web/src/data/NoteReconstruction.ts:167, 208` | **Tab re-prefix on read** — `'\t'.repeat(childDepth) + child.selfLine` joining children at depth |

Note: `EditorController` cut/copy paths call `getSelectedTextWithPrefix` (web :562) which slices `state.text` and prepends `line.prefix`. Neither operation originates tab characters — they pass through tabs that `LineState.indent` already placed in `text`. Not independent writer sites.

### Android (7 sites)

| File:line | What it writes |
| --- | --- |
| `app/.../ui/currentnote/LineState.kt:93` | `indent()` — prepends `"\t"` (one of two places tabs originate in editor state) |
| `app/.../ui/currentnote/util/BulletTextTransformer.kt:324` | **Android-only** — space-to-tab conversion when user types space in indent area: `text.substring(0, cursor - 1) + TAB + text.substring(cursor)`. No web equivalent (would be a new parity item under `cross-platform-non-parity.md` if not already there). |
| `app/.../ui/currentnote/util/ClipboardParser.kt:15` | `ParsedLine.toLineText()` — `"\t".repeat(indent) + bullet + content` (also called by `PasteHandler.kt:142`) |
| `app/.../ui/currentnote/CurrentNoteScreen.kt:621-622` | Space-key indent handler — adds `"\t"` to text |
| `app/.../ui/currentnote/selection/LineSelectionUtils.kt:43` | Selection indent — `"\t$line"` (`:81` and `:92` strip; readers, not writers) |
| `app/.../ui/currentnote/rendering/CompletedPlaceholderRow.kt:28` | `"(N completed)"` placeholder — `"\t".repeat(indentLevel)` for visual alignment |
| `app/.../data/NoteReconstruction.kt:201` | **Tab re-prefix on read** — mirror of web `NoteReconstruction.ts:208` |

Note: `EditorController.kt:519, 592, 596, 784` call `getSelectedTextWithPrefix` for cut/copy clipboard text. Same as web — pass-through, not independent writer sites.

### Writer audit conclusion

Every tab-write site falls into one of three categories:
1. **Editor mutation (`indent`, `unindent`, space-key, selection indent):** writes tabs to `LineState.text`. Phase 6 converts these to structural reparenting on `LineState.parentBranchId` (new field).
2. **Clipboard export (`buildLineText` / `toLineText`, cut/copy):** writes tabs so external pastes (terminal, editor, etc.) render hierarchy. **Keep this** — but read depth from the structural source instead of from text.
3. **Read-side re-prefixing (`NoteReconstruction`):** synthesizes tabbed text from the tree for the editor's consumption. Phase 6 makes this optional: the editor can consume `(text, parentBranchId)` tuples instead of a single tab-joined string.

No user-typed-tab-as-content cases exist. Migration boundary is clean.

## Audit 3 — Undo system

> ⚠ **Snapshot shape changed since this was written** (Stage 6, 2026): `UndoSnapshot` now carries `focusedLineId` (both platforms) and the grouping key is `editingLineId`. See "Re-verification (2026-08-03)" for the full flip-time undo changes — the "just add a field" framing below understates the work (`restoreFromSnapshot` re-derives parents from tabs today and breaks at the flip).

Both platforms use **snapshot-based undo** (not intent-typed deltas).

### Current snapshot shape

**Web** (`web/src/editor/UndoManager.ts:8-13`):
```ts
export interface UndoSnapshot {
  lineContents: string[]
  lineBranchIds: string[][]    // ← renamed from lineNoteIds; holds per-line branchIds
  focusedLineIndex: number
  cursorPosition: number
}
```

**Android** (`app/.../ui/currentnote/undo/UndoSnapshot.kt:10-16`):
```kotlin
data class UndoSnapshot(
    val lineContents: List<String>,
    val focusedLineIndex: Int,
    val cursorPosition: Int,
    val createdAlarm: AlarmSnapshot? = null,
    val lineBranchIds: List<List<String>> = emptyList(),
)
```

**Naming already aligned (corrected 2026-05-31):** the prior version of this audit claimed both platforms still called the field `lineNoteIds`. That is no longer true — the field is `lineBranchIds` on both platforms (web `UndoManager.ts:12`, Android `UndoSnapshot.kt:15`). The rename rode along with the broader noteId→branchId work. No rename remains; Phase 6 still has to ADD a new field (`lineParentBranchIds`) to the snapshot.

### Recording & grouping

`CommandType` (web) / `OperationType` (Android) enums: `BULLET`, `CHECKBOX`, `INDENT`, `UNINDENT`, `MOVE`, `OTHER`. `recordCommand(type)` is called explicitly by `EditorController` ops. Consecutive INDENT/UNINDENT presses group into one undo step; BULLET/CHECKBOX presses are separate boundaries; MOVE consecutives group when affecting the same line range. 50-entry history. Baseline snapshot on note load.

### Phase 6 implications

Once tabs leave `LineState.text`, `lineContents` no longer encodes hierarchy. The snapshot needs a new field. Required changes:

- Add `lineParentBranchIds: (string | null)[]` (or `lineDepths: number[]` — see Open Decision A below) to `UndoSnapshot` on both platforms. (The `lineNoteIds` → `lineBranchIds` rename is already done — no longer bundled here.)
- Keep `CommandType.INDENT` / `UNINDENT` — semantics shift from "text mutation" to "reparent", but the grouping behavior is identical.
- Wire `EditorController.indentLine` / `unindentLine` through the existing command type (no new enum value needed).

Snapshot capture / restore logic stays pure-snapshot-comparison; no intent-typed delta logic needed.

## Audit 4 — Save flow

The central refactor. Both platforms' save planners currently do tab-stack derivation in `planSave`.

### Today (web `NoteRepository.ts:715-735`, Android `NoteRepository.kt:643-661`)

Snippet (web):
```ts
const parentOfLine = new Array<number>(linesToSave.length).fill(0)
const stack: { depth: number; lineIndex: number }[] = [{ depth: 0, lineIndex: 0 }]
for (let i = 1; i < linesToSave.length; i++) {
  const tabMatch = linesToSave[i]!.content.match(/^\t*/)
  const depth = tabMatch ? tabMatch[0]!.length : 0
  const content = linesToSave[i]!.content.replace(/^\t+/, '')
  while (stack.length > 1 && stack[stack.length - 1]!.depth >= depth) stack.pop()
  parentOfLine[i] = stack[stack.length - 1]!.lineIndex
  childrenOfLine[parentOfLine[i]!]!.push(effectiveId(i))
  if (content !== '') stack.push({ depth, lineIndex: i })
}
```

Then per-descendant write (web line 866-873):
```ts
const parentId = effectiveId(parentOfLine[i]!)
// ...
parentNoteId: parentId,
rootNoteId: noteId,
containedNotes: mergedContained[i]!,
```

**Key observation:** the *stored* shape is already correct. `parentNoteId` (Firestore field for `NoteBranch.parentId`), `containedNotes` (= `children`), and `rootNoteId` (= `rootId`) are all populated per descendant exactly as Phase 6 wants. The tab parsing is purely an intermediate step to compute `parentOfLine[]` from the editor's text representation.

### `NoteLine` and `LineState` field shapes today

**`NoteLine`** (both platforms, post-Landing 1a):
```typescript
interface NoteLine {
  content: string    // tab-stripped at save (planSave); tab-prefixed at read (NoteReconstruction)
  branchId: string   // sentinel `@typed_xxx` for new lines, real Firestore id otherwise
}
```

**`LineState`** (web, `web/src/editor/LineState.ts`):
```typescript
class LineState {
  text: string                          // contains tabs as depth representation
  cursorPosition: number
  branchIds: string[]                   // merge-history list; [0] is the head
  branchIdContentLengths: number[]      // post-merge per-branchId content tracking (:17)
  readonly tempId: string
}
```

**`LineState`** (Android, `app/.../ui/currentnote/LineState.kt`, mirrors web with Compose `mutableStateOf` wrappers):
```kotlin
class LineState(text: String, cursorPosition: Int, branchIds: List<String>) {
  var text: String                      // :19 mutableStateOf (observable)
  var cursorPosition: Int               // :21 mutableIntStateOf (observable)
  var branchIds: List<String>           // :25 plain var, internal set (NOT observable)
  var branchIdContentLengths: List<Int> // :34 plain var, internal set (NOT observable)
  var composingRange: IntRange?         // :45 mutableStateOf (Android-only IME composing)
  val tempId: String
}
```

Adding `parentBranchId: string | null` (or `depth: number`) to both `LineState` and `NoteLine` is the central Phase 6 type change. Updates every constructor / reconstructor.

### Phase 6 structural changes

- `LineState` gains a structural parent pointer (or depth field — Open Decision A).
- `planSave` reads the structural pointer from `LineState` / `NoteLine` instead of parsing tabs.
- Tabs leave `LineState.text` at all times (not just at save). `EditorController.indentLine` / `unindentLine` mutate the structural field.
- Render path (`EditorLine.tsx:65-66` web, equivalent Android composable) reads depth from structural state, not from `text`.
- Reconstruction stops prepending tabs to children (line 208 web / line 201 Android) — or callers that need the joined-text shape get it from a thin wrapper.
- Non-leaf delete currently **promotes** children rather than slurping them. **This is a deferred semantic decision, NOT a data-corruption bug** (the prior version of this doc wrongly described it as orphaning). Verified 2026-05-31 by `NonLeafDeleteBehaviorTest`: seed `R → P → C`, selection-delete only line `P`, save → `P.state="deleted"`, `C.state=null`, `C.parentNoteId=R` (the root). The children survive with a valid parent. The mechanism: deleting `P` removes only that line from the editor; the child line `C` stays in the tracked lines (keeping its tab prefix), so `planSave` re-derives its parent from tabs+position and reparents it up to the nearest surviving shallower line. So neither orphaned (parent stays valid) nor cascade-deleted.
  - The "delete-doesn't-slurp-children gap" is therefore: deleting a parent leaves its children behind (promoted) instead of taking them with it. Whether that's desirable is a UX question. A data-layer-only "fix" (walk `NoteBranch.children` in `planSave` and force the descendants into `toDelete`) would **impose slurp semantics on every parent delete** — silently breaking the current promotion behavior, which is sometimes what the user wants. That's why this is deferred to Phase 6: once the editor tracks subtree boundaries, slurp-vs-promote can be decided from the actual operation (e.g. selecting the whole subtree → slurp; deleting just the parent line → promote) rather than guessed at in the data layer. Phase 6's `consumePendingSoftDeletes` can then stamp one `deletionBatchId` across a structurally-known subtree when slurp is the intended semantic.

### What does NOT change at the save layer

- The 3-way merge on `containedNotes` / `children` continues exactly as today. Verified: all three merge inputs come from sources Phase 6 doesn't touch — `local` = `childrenOfLine[i]` (same array, different population path), `base` = `snapshotChildrenBases` (reads `branch.children.slice()`, untouched), `remote` = `noteStore.getBranch(id)?.children` (untouched). Only ordering risk: `childrenOfLine[parent]` must be populated in document (= `i`-index) order. Pin with a unit test on a deeply-nested note.
- `childrenBase` snapshotting is unchanged.
- Soft-delete / undelete flows are unchanged.
- Save planner's runtime invariant assertions (`planSave invariant violation`) carry over.

### Move up/down semantics — re-evaluated

> ⚠ **Stale as of 2026-08-03** (see "Re-verification"): this three-way "must choose" framing is out of date. `moveLinesInternal` **already** implements recompute-from-destination via `reassignParentsFromTabs(coverageLabel)` (Decision F, locked 2026-07-24). The flip's only remaining work here is replacing the tab read with permuting the pre-move structural depths onto the new order. The options below are historical context.

Today's move (`MoveExecutor.calculateMove` + `EditorState.moveLinesInternal`):
1. Operates on `lines[].text` strings and index permutation only.
2. Rebuilds `LineState`s fresh (re-confirm the exact constructor call before relying on it). Any field not passed (`branchIdContentLengths`, `composingRange`, future `parentBranchId`) is reset. Note: the `MoveExecutor` coordinate-math path (`MoveExecutor.ts:95`, `MoveExecutor.kt:141`) instantiates text-only temp `LineState`s for offset calculation and discards them — the persisted rebuild is in `EditorState.moveLinesInternal`, which is the one that must carry `parentBranchId` post-Phase-6.
3. Moved text keeps its leading tabs through permutation.
4. Save re-derives parent from tabs+position → **implicitly reparents** the moved range's top-level lines if the new neighborhood has a different ambient parent.

Post-Phase-6, this implicit re-derivation is gone. Phase 6 must choose move semantics explicitly:

- **Preserve `parentBranchId` through move** (same-sibling moves only; cross-parent becomes no-op). Cleanest; behavior change from today.
- **Recompute `parentBranchId` from destination** for the moved range's top-level lines, mirroring today's effective behavior. More logic; more closely matches user expectations from today.
- **Subtree-aware hybrid** — internal parents preserved, top-level reparented based on destination. Likely the intended semantic, but requires the move's helpers (`getLogicalBlock`, `getIndentLevel`) to switch to structural state first.

`IndentationUtils.getLogicalBlock` and `getIndentLevel` are central to move, selection, recycle, and wouldOrphanChildren. All currently tab-based (web `IndentationUtils.ts:6-25`, Android `IndentationUtils.kt`). They appear in the reader list above, but their downstream impact on move/selection semantics is broader than that single audit row suggests — every caller has to be re-tested.

### Compose state observation (Android-only concern)

Android `LineState` uses `mutableStateOf` selectively. Quoting current code:

```kotlin
var text by mutableStateOf(text)                              // observable
var cursorPosition by mutableIntStateOf(...)                  // observable
var branchIds: List<String> = branchIds; internal set            // NOT observable (:25)
var branchIdContentLengths: List<Int> = emptyList(); internal set  // NOT observable (:34)
var composingRange: IntRange? by mutableStateOf<IntRange?>(null)  // observable (:45)
```

The plain (non-observable) fields are fields that don't affect rendering — Compose doesn't need to repaint when they change. **`parentBranchId` affects depth, which affects CSS indent on screen.** It must be wrapped as `mutableStateOf<String?>(null)` or indent/unindent will mutate state without triggering recomposition. Silent rendering bug; easy to miss if someone copy-pastes `branchIds`'s declaration as a template. Web has no equivalent concern.

## Risks summary (refreshed)

1. **No schema change. No data migration.** The storage layer is already structured for Phase 6. The original audit's "Decision A/B" framing was based on a misread of the schema.
2. **Editor-layer churn is real.** `LineState` gains a field; every constructor, every reconciler, every test fixture has to deal with it. The 27 hierarchy-relevant reader sites + 10 writer sites cataloged above all need to switch over (web: 14R + 3W; Android: 13R + 7W).
3. **`planSave` is still the highest-risk single file.** Any code path that still parses tabs after the switchover will silently corrupt parent assignment on the next save. The runtime assertion in `planSave` catches some classes of violation but not "parent derived from a stale field."
4. **`EditorLine.tsx:65-66` runs a regex per render** for CSS indent — net perf win to replace with a stored depth.
5. **Undo snapshot schema needs a new field** (`lineParentBranchIds` or `lineDepths`). Mechanical but easy to forget on either platform.
6. **`lineNoteIds` → `lineBranchIds` undo rename — landed pre-Phase-6.** Renamed in a separate commit so Phase 6's diff doesn't have to absorb the rename noise. Web (`UndoManager.ts` + `EditorController.ts`) and Android (`UndoSnapshot.kt` + `UndoManager.kt` + `EditorController.kt`). Other stale `lineNoteIds` parameter/variable names in the codebase (`resolveNoteIds`, `parseAllDirectiveLocations`, `updateNoteIds`) were left untouched — they're scattered cleanup outside Phase 6's scope.
7. **Defensive selfLine cleanup — decision: strip-on-read guard (H1).** Today's saves strip tabs from `selfLine` before write, so live data should be tab-free. If any legacy record still has tabs (manual creation, pre-rename bug, etc.), reconstruction would emit double-tabs. Phase 6 adds `child.selfLine.replace(/^\t+/, '')` at the join step (web `NoteReconstruction.ts:208`, Android `NoteReconstruction.kt:201`) — permanent ~1ns per child render, defends against any future code path that writes tabs.
8. **Cross-platform parity.** Editor changes ship on both platforms in the same PR per `docs/cross-platform-parity.md`. Half-migrating one platform creates a parity bug where indent/unindent semantics diverge.

## Open decisions

**Locked 2026-07-23 (this session — some REVISE the 2026-05-31 locks below):**
- **Cutover shape → dual-write → oracle → flip (REVISES the "all-at-once" lock).** `parentBranchId` is maintained in parallel with tabs (both representations live) and cross-checked by a strict runtime oracle; readers (`planSave`, render, `createMultiLineNote`) flip to `parentBranchId` only after the oracle is green across the suite, at which point tabs leave `LineState.text`. Rationale: front-loads the risky per-op logic under a tab safety net. The oracle (`assertParentBranchIdsConsistent`, default off, wired into `notifyChange`) asserts `parentBranchId == deriveParentBranchIds(tabs)` after every mutation.
- **Representation → `parentBranchId` UPHELD (Decision A stands), despite the positional-semantics choice below.** Considered switching to `depth: int` (the natural fit for positional semantics — planSave's algorithm would be unchanged, ops become `depth±1`). Developer chose to keep explicit structural pointers as the infrastructure for future subtree operations, accepting that per-op logic must reproduce positional behavior in pointer terms.
- **Editing semantics → PRESERVE POSITIONAL behavior (NOT subtree-preserving).** In-place edits of a line that has descendants reparent those descendants *positionally* (nearest-shallower-preceding), exactly as tabs do today: indenting a parent **detaches** its direct children to the parent's new parent; splitting reattaches a child to the after-line. Rationale (developer): restructuring individual lines among spots in the tree is important and gets hard if children always tag along; whole-subtree ops are available via the gutter; the individual-vs-subtree-op UX is still being designed. Per-op pointer rules must reproduce this. The oracle enforces `parentBranchId == positional` at all times.
- **Indent with no previous sibling (first child) → NO-OP** (small behavior change from today, which adds a structurally-meaningless tab). Both the tab-write and the pointer-write skip; existing tests asserting the meaningless tab get updated.
- **Merge (backspace/delete) of a line with children → PROMOTE** children to the nearest surviving ancestor (matches today; pinned by Phase6Characterization).
- **Selection-delete of a non-leaf → PROMOTE** (upholds the 2026-05-31 lock; defer slurp to a post-flip change).
- **Move across parents → RECOMPUTE from destination** (upholds Decision F).
- Known implementation subtlety (oracle will surface it): on **split** where the *before* half keeps the id (before-half longer), a child's `parentBranchId` (= original id, now on the before-half) can disagree with the positional parent (the after-half). Positional wins (matches today's save, which derives parent from position). The split op reattaches the child to the after-line.

**Locked 2026-05-31 (developer decisions):**
- **Cutover shape → all-at-once.** Tabs leave `LineState.text` in one cross-platform PR; render, save, indent/unindent, toggle, paste, clipboard all switch to structural state together. (A dual-representation transition was considered and rejected in favor of the clean end state. Note the consequence: once tabs leave `text`, every tab-reading/-writing site must switch in the same PR — the cutover is mostly atomic, not stageable.)
- **A → A1 (`parentBranchId: string | null`)**, not a `depth` integer.
- **B → parent-chain walk at render**, no cached depth field.
- **E → drop the Android-only space-to-tab affordance (E2).** Done as a pre-Phase-6 parity step: `handleSpaceToTabIndent` removed 2026-05-31. Both platforms now indent via the Tab key / indent button / space-with-selection only. (The space-with-selection indent + double-space-unindent affordance is shared by both platforms and stays — it was never the divergence.)
- **F → recompute `parentBranchId` from destination** on move (preserves today's implicit-reparent behavior, pinned by `MoveAcrossParentSaveTest` + the web move characterization). This is NOT the subtree-aware hybrid the audit originally recommended.
- **Delete semantics → keep promotion** (non-leaf delete promotes children, exactly as today; do NOT switch to slurp). See "Audit 4 — Save flow".

Only Decision D below remains genuinely open (and is likely a no-op). A/B/C/E/F are resolved as above.

### A. `parentBranchId` vs `depth` on `LineState`

- **A1 — `parentBranchId: string | null`:** structurally accurate; matches `NoteBranch.parentId`. Mutations are single-write reparents. Render computes depth by walking parent chain (or memoizing).
- **A2 — `depth: number` + sibling order (implicit by list position):** simpler render path; matches what tabs encoded. Mutations adjust depth integers, which must remain consistent with sibling order.
- **Recommendation: A1.** `depth` is derived from parent; storing `depth` directly makes the indent/unindent invariant easier to break (two adjacent lines at the same depth but different parents). Render-depth memoization is cheap.
- **Implication:** the save planner walks `LineState.parentBranchId` to build `parentOfLine[]` — same shape as today, different source.

### B. Render-time depth caching

- Per-render regex (`EditorLine.tsx:65`) is acceptable while `text` has tabs. Once depth comes from structural state, decide: compute depth from parent-chain walk at render (O(d) per line), or maintain a `cachedDepth` on `LineState` that's bumped on reparent.
- **Recommendation: parent-chain walk at render.** Depth d is bounded by note depth (typically ≤5). Caching adds invalidation surface area.

### C. ~~Migration timing~~

**Removed.** No data migration needed; the storage layer is already correct. The optional one-shot for legacy tab-prefixed `selfLine`s (risk #7) is independent of the editor refactor and can run any time.

### D. Phase 1 (Recycle) ordering

Per the roadmap, recycle's subtree handling could be cleaner against structural parents. Recycle landed (commit `5d80733`); revisit only if Phase 6 surfaces an issue with the current implementation. Likely a no-op.

### E. Android-only space-to-tab behavior (`BulletTextTransformer.kt:324`)

Android converts a space typed in the indent area to a tab (turning "type space at start of line then bullet/checkbox" into an indent gesture). Web has no equivalent. Phase 6 must decide:

- **E1 — Keep the affordance, restructure it.** Space typed in indent area triggers a *structural reparent* (`indentLine`) instead of writing a tab. Same UX, structural plumbing.
- **E2 — Drop the affordance.** Remove from Android; users rely on Tab key alone (matches web).
- **E3 — Port to web.** Add the affordance on web with the structural semantics, document as intentional parity behavior.

This is undocumented in `cross-platform-non-parity.md` today — it's been silently Android-only. Decide before Phase 6 ships; the choice affects what `EditorController.indentLine`'s callers look like on Android.

### F. Move up/down semantics across parent boundaries

Today's implicit re-derivation of parent from tabs+position must become explicit. See "Move up/down semantics — re-evaluated" above. Three options: preserve `parentBranchId` (cleanest, behavior change), recompute from destination (matches today), or subtree-aware hybrid. **Recommendation: subtree-aware hybrid** — most closely matches today's user-observed behavior while keeping a clean structural model. Pin with explicit tests for cross-parent move scenarios since today there is no explicit test for that case (it works by accident via tab preservation).

## Pre-core independent work (helpful regardless of the editor refactor)

Identified/verified 2026-05-31. Each can land before — or independently of — the structural refactor, and each has value even if Phase 6 slips. Ordered by value.

1. **Characterization tests for the operations Phase 6 will rewrite.** Highest value: a regression net for the riskiest phase, and a record of current behavior regardless of whether the refactor happens. Several of these paths have **no** explicit test today, so the refactor would otherwise have nothing to diff against:
   - *Non-leaf delete → promotion.* **Landed** as `app/src/androidTest/.../saverefactor/NonLeafDeleteBehaviorTest.kt` (2026-05-31). Web parity test still TODO.
   - *Move up/down across a parent boundary.* Today this "works by accident" via tab preservation + save re-derivation — no explicit test pins it (see "Move up/down semantics — re-evaluated").
   - *Backspace-merge of a line that has children* — what happens to the children's parent.
   - *Paste of a multi-depth external block* — current tab-preserving import behavior.
   Assert on the resulting Firestore shape / reconstructed tree (not on `LineState.text`), so the tests survive the switch from tab-based to structural state.

2. **Document the Android-only space-to-tab affordance** (`BulletTextTransformer.kt:302-326`, `handleSpaceToTabIndent`; tab written at `:324`) in `docs/cross-platform-non-parity.md`. Confirmed absent from that doc — it is silently Android-only (web has a *different* double-space-to-unindent affordance instead). Pure documentation, independent of the refactor. Deciding what to *do* with it is Open Decision E (Phase 6); recording the divergence is overdue and unblocks that decision.

3. **`selfLine` strip-on-read defensive guard in reconstruction** (Open Decision H1 / risk #7). One line each platform — `child.selfLine` stripped of leading tabs before re-prefixing (web `NoteReconstruction.ts:208`, Android `NoteReconstruction.kt:244`); there is **no** such guard today. Saves already strip tabs so live data should be clean, making this purely defensive against any legacy/buggy tab-prefixed `selfLine` rendering as double-tabs. Low urgency, cheap, removes risk #7 from Phase 6's plate. Optional.

**Explicitly NOT pre-core** (corrected from this doc's earlier framing):
- ~~Undo `lineNoteIds` → `lineBranchIds` rename~~ — already done (Audit 3).
- ~~`noteIdContentLengths` → `branchIdContentLengths` rename~~ — already done (Audit 4).
- ~~"Fix the orphan-delete bug" in the data layer~~ — there is no orphan bug; the behavior is promotion (see "Audit 4 — Save flow"). A data-layer cascade would force slurp semantics and silently break the current promotion behavior. Slurp-vs-promote is a Phase 6 decision, not a pre-core fix.

## Planned implementation entry point

1. **`LineState` schema** — add `parentBranchId: string | null` to both platforms. Update every constructor and test fixture. Don't wire any logic to it yet.
2. **Editor init** — `EditorState.initFromNoteLines` populates `parentBranchId` from the reconstructed tree (walk `branch.parentId` for each line's branch). Stop joining tabs into `text` at this step.
3. **`planSave` switch** — read `parentOfLine[i]` from `LineState.parentBranchId` (resolved to `lineIndex` via reverse map) instead of from tab parsing. Same `parentNoteId` write, different source. Land with the `LineState` field migration in one PR.
4. **Render path** — `EditorLine.tsx` / Android composable reads depth from `LineState` (walks parent chain or via memoized helper). Drop the regex.
5. **Structural `indent` / `unindent`** — ⚠ **corrected 2026-08-03** (see "Re-verification"): the command-bar ops are selection/focus-based on both platforms, so this is `indentInternal`/`unindentInternal` reparenting the **selected block**, NOT a per-line `indentLine(branchId)` signature. They already re-derive `parentBranchId` (today from tabs); the flip switches the depth source to the pointer chain. Also convert the new `canIndentLines`/`canIndent`/`canUnindent` guard/enablement reader here. Edge cases (first sub-bullet = no-op per Decision #1, depth-0 unindent) are already handled.
6. **Selection-level indent / unindent** (`LineSelectionUtils`) — mirror the structural ops for multi-line selections.
7. **Toggle ops** (`toggleBullet`/`toggleCheckbox`) — stop reading tabs from `text`; read depth from structural state if depth is needed.
8. **Paste algorithm** — depth-aware import per the plan (see `hierarchical-storage.md` Step 5). Parses tabs from clipboard text (intentional — clipboard is an external format), produces structural `parentBranchId` on the resulting `LineState`s.
9. **Reconstruction** — make tab-prefixing optional. Add a `reconstructNoteLinesStructured` that returns `(NoteLine + parentBranchId)[]` without tab prefixes. Keep the tab-prefixing helper for legacy callers / clipboard export.
10. **Clipboard export** (`buildLineText` / `toLineText`) — read depth from structural state via parent-chain walk; continue emitting tabs in the export output.
11. **Undo snapshot** — add `lineParentBranchIds` field, ⚠ **expanded 2026-08-03** (see "Re-verification"): also capture `parentBranchId` in `captureSnapshot`, restore it directly in `restoreFromSnapshot`, **delete the `reassignParentsFromTabs('undo-restore')` call** (it reads nothing once tabs leave `lineContents`), extend the length-corruption guard, and add the stale-restored-pointer fallback + a `snapshot→save→undo` test. `focusedLineId` already landed (Stage 6); `lineParentBranchIds` sits alongside it.
12. **Tests** — every editor op test that asserts on `text` content with tabs gets two versions or shifts to asserting on structural state. Migration verification for any legacy tab-prefixed `selfLine`s (if risk #7 is taken seriously).

## Sources

- Roadmap: `docs/archive/hopper-roadmap.md`
- Phase plan: `docs/archive/hierarchical-storage.md`
- Schema: `docs/note-types.md`, `docs/schema.md`, `web/src/data/NoteBranch.ts`, `app/src/main/java/.../data/NoteBranch.kt`
- Line identity contract: `docs/line-id-stability-catalog.md`, `CLAUDE.md` "Line identity invariant"
- Save flow today: `docs/archive/save-robustness-architecture.md`
- Undo: `docs/undo-redo-architecture.md`, `app/.../ui/currentnote/requirements.md`
- Cross-platform parity: `docs/cross-platform-parity.md`, `docs/cross-platform-non-parity.md`
- Rename completion: `docs/archive/note-types-migration-plan.md`
