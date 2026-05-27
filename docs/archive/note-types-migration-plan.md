# Note Types Migration — Execution Plan

Runbook for migrating from the overloaded `Note` type to the three-type model (`Note` / `NoteBranch` / `NoteLine`). The target schema is documented in [`note-types.md`](../note-types.md); this doc is how that schema gets into the code.

## Status

| landing | scope | status |
|---|---|---|
| 1a — Bones (mechanical) | type renames + NoteStore accessors + NoteLine.branchId + LineState.branchIds + sentinel + field-name @PropertyName preservation | **done 2026-05-25** (both platforms; unit tests + Android UI + web e2e green except the documented IME flake `UndeleteSkipsEarlierBatchFlowTest`) |
| 1b — Bones (architectural) | new user-facing `Note` type (id, lines, text, surfaced root fields) + `NoteReconstruction` returns it + `_notes` typed to it + `getNote` return-type flip | **done 2026-05-26** (both platforms; 1920 web unit + 11 web e2e + 2955 Android unit + 65 Android instrumentation tests green; **`NoteBranch` and `Note` are now structurally distinct — the 581c5a1 conflation is impossible at the type level**) |
| 2 — Auxiliaries | InlineEditSession baselines + repository methods + SaveResult/SavePlan fields | **done 2026-05-26** (both platforms; 1920 web unit + 2955 Android unit tests green; instrumentation + e2e to be run pre-merge) |
| 3 — Docs | authoritative reference + transition banners + CLAUDE.md imports | **done 2026-05-25** |

Landing 1a was split from Landing 1 mid-execution: the mechanical renames could land cleanly on top of the existing conflated shape (every `Note` reference, raw or reconstructed, became `NoteBranch`). The architectural step (introducing a separate user-facing `Note` type that diverges in shape) was Landing 1b, which has now also landed. Both platforms now have `NoteBranch` (one Firestore doc) and `Note` (user-facing whole) as distinct types — the conflation that 581c5a1 surfaced is no longer expressible.

Picked up cold? Read [`note-types.md`](../note-types.md) first (target schema, identity convention, anti-patterns). Read this doc second (execution mechanics). Reference [`refactoring-backlog.md`](../refactoring-backlog.md) item #16 for the high-level summary.

## What actually happened in Landing 1a (executor notes)

Landing 1a was executed by a mix of agent-driven sed/perl renames (early sentinel + field renames, before discovering parity drift) followed by IDE-driven `Refactor → Rename` for the type-level and method-level renames. The IDE approach is dramatically more reliable for symbol renames, but several classes of breakage slip past both the IDE and the agent's regex tools. Document them so the executor of 1b / Landing 2 expects them:

1. **Object-literal keys in spread expressions** — TS type-widening on spread (`{ ...note, content: joined }`) accepts arbitrary extra keys. The IDE renamed the *field* `content` → `selfLine` but left this spread-assignment writing the old key, which then never matched on read. **One such bug in `NoteReconstruction.ts:135` broke every multi-line reconstruction at runtime**, and tests passed at compile time. Fix: grep for `{ ...note, content:` / `{ ...note, noteId:` / spread-then-key patterns after the rename.
2. **String-keyed accessor names** — `vi.spyOn(noteStore, 'getRawNoteById')`, `vi.mock('@/data/NoteStore', () => ({ noteStore: { getNoteById: ... } }))`, and dynamic `import().then(mod => mod.noteStore.getNoteById(...))` in e2e helpers. The IDE doesn't rewrite string literals. Grep `'getRawNoteById'|'getNoteById'|'getDescendantIds'|'updateContentIfChanged'|'snapshotLocalBases'` (with quotes, on both single and double quotes for web).
3. **Browser-evaluated code in `web/e2e/`** — `page.evaluate(async () => { const mod = await import('/src/data/NoteStore.ts'); return mod.noteStore.getRawNoteById(id) })` style helpers. These execute *inside the browser*, not Node, and the IDE doesn't trace the dynamic import. Same grep, but explicitly include `web/e2e/**`.
4. **User-facing strings caught by the perl `\bNote\b` rename** — `'Note menu'`, `'Note has no created date'`, `'Note was auto-healed'`, `'Note sync interrupted'`, `'Create Note Error'`. The agent's first-pass perl renamed these to `'NoteBranch …'` because the regex didn't exclude all string-literal contexts (single-quoted strings, end-of-string `"` taken as protection). These are user-facing — must stay as `Note`. The e2e suite catches them because the test queries `getByTitle('Note menu')`; unit tests don't. Grep `'NoteBranch [a-z]|"NoteBranch [a-z]|`NoteBranch [a-z]` after the rename and revert each.
5. **Test mock objects that simulate Firestore raw data** — `data: () => ({ content: 'x', containedNotes: ['c1'] })`. The keys are *on-disk* Firestore field names (which stay), but my regex also caught these and renamed them to in-code field names. After: `noteFromFirestore` read `data.containedNotes` (on-disk) and got `undefined` because the mock had `children`. Fix: revert keys inside `data: () => ({...})` mock callbacks to on-disk names.
6. **Write-payload object keys to Firestore** — `batch.set(ref, { parentNoteId: ..., containedNotes: ... })`. Same trap as (5): the keys are on-disk names that the perl mass-renamed. Fix: revert keys in `setDoc`/`addDoc`/`batch.set`/`updateDoc` payload object literals to on-disk names.
7. **Local `noteId =` and function-parameter `noteId: string` renames over-applied** — perl renamed many parameter declarations and local variables named `noteId` (a legitimate whole-note id) to `branchId`, breaking the bodies. The IDE handles this correctly (it knows the type and scope); the perl approach does not.
8. **NoteLine constructions that look like POJO literals** — `{ content, noteId: id }` written as a NoteLine elsewhere in the codebase. The IDE renamed `NoteLine.noteId` → `NoteLine.branchId` but didn't always catch every literal because the literal's type was inferred from context the IDE couldn't trace (e.g., array literals in test fixtures, return-from-loose-callbacks). Grep `, noteId:` and `, noteId }` after rename.

The takeaway: **the architectural step (Landing 1b) should be IDE-driven from the start**. Agent-driven mass renames are usable for tightly scoped, identifier-unique symbols like `NoteIdSentinel` (where the symbol does not appear in user-facing strings, parameter names, or on-disk Firestore keys). They are *not* usable for fields like `content` or class names like `Note` whose tokens appear in dozens of overlapping contexts.

## Cross-cutting mechanics

These apply to both Landings 1 and 2.

### Cross-platform parity is non-negotiable

Both platforms MUST land in the same PR. Per [`cross-platform-parity.md`](../cross-platform-parity.md). Half-renaming the codebase across the parity boundary is strictly worse than the original conflation — agents reading one platform and inferring the other will produce wrong code. Resist the urge to "land Android first to validate, then do web."

### Firestore on-disk field names DO NOT change

In-code field names rename; the document field names in Firestore stay as-is. **No data migration.** The mechanism per platform:

**Android** — `@PropertyName("<on-disk>")` annotations on the data class fields. Firestore's POJO mapper reads the annotation when deserializing and serializing.

```kotlin
data class NoteBranch(
    @get:PropertyName("content") @set:PropertyName("content")
    val selfLine: String = "",
    @get:PropertyName("containedNotes") @set:PropertyName("containedNotes")
    val children: List<String> = emptyList(),
    @get:PropertyName("parentNoteId") @set:PropertyName("parentNoteId")
    val parentId: String? = null,
    @get:PropertyName("rootNoteId") @set:PropertyName("rootNoteId")
    val rootId: String? = null,
    @get:PropertyName("containedNotesBase") @set:PropertyName("containedNotesBase")
    val childrenBase: List<String>? = null,
    // unchanged-name fields keep no annotation
    ...
)
```

Both `@get:` and `@set:` annotations are required because Firestore's reflection-based mapper reads and writes through the property's getter and setter independently. If you only annotate the getter, deserialization breaks silently (`selfLine` reads back empty).

**Web** — explicit mapping in `noteFromFirestore` (deserialization) AND in `noteToFirestore` / wherever writes assemble doc payloads (serialization).

```typescript
// noteFromFirestore (read path)
export function noteFromFirestore(id: string, data: Record<string, unknown>): NoteBranch {
  return {
    id,
    userId: (data.userId as string) ?? '',
    selfLine: (data.content as string) ?? '',
    children: (data.containedNotes as string[]) ?? [],
    parentId: (data.parentNoteId as string | null) ?? null,
    rootId: (data.rootNoteId as string | null) ?? null,
    childrenBase: (data.containedNotesBase as string[] | undefined) ?? undefined,
    // …
  }
}

// Write path: every place that builds a doc payload writes the on-disk names.
// `NoteRepository.planSaveNoteWithChildren` and its callers assemble
// `Map<string, unknown>` payloads — those keys must continue to be
// `content`, `containedNotes`, `parentNoteId`, `rootNoteId`,
// `containedNotesBase`, not the renamed code names.
```

### Verification that POJO compatibility works

After the rename:
1. Use the Firestore emulator. Seed a `NoteBranch` directly to Firestore using on-disk field names (e.g., `{ "content": "hello", "containedNotes": ["x", "y"] }`).
2. Open the app. Confirm the branch loads correctly into NoteStore.
3. Edit and save. Confirm Firestore receives writes with on-disk field names (not the renamed code names).
4. Use the Firestore console / emulator UI to read the saved doc and verify the field names.

Skipping this check is the single biggest risk in the migration. If POJO mapping is wrong, every user's existing data appears empty. The emulator round-trip catches it before merge.

### Renaming strategy

Mostly mechanical search-and-replace. Use IDE refactoring tools wherever possible:
- **Android Studio**: `Refactor > Rename` (Shift+F6) on each symbol. The IDE catches every reference (including reflection, Compose params, lambda captures) that a `sed` would miss.
- **VS Code (TS)**: `F2` rename. Same principle.

Hand-edit only for the spots flagged as non-mechanical in each Landing section. Those are the spots where the conflated old vocabulary actually meant two different things, and the rename forces a real choice.

After mechanical rename, run the verification checklist for that landing.

### Architecture: in-code shape `Note` is computed, not loaded

The new `Note` type doesn't come from Firestore — it's computed by `NoteStore` from a root `NoteBranch` + its descendants. The reconstruction code currently in `NoteReconstruction.kt` / `NoteReconstruction.ts` is the producer. Its signature changes (returns a `Note`, not just `List<NoteLine>` + flag).

`Note.text` is a stored field (not a getter). The optimistic-update path mutates `text` ahead of `lines`. Be careful in tests: setting `lines` doesn't automatically update `text`.

### Aligning the existing 581c5a1 cleanup tests

The unit/UI tests added during the 581c5a1 cleanup are the load-bearing pins for the new schema. After the rename, those tests need their *names* and *symbol references* updated — but the *invariants they verify* stay the same. Specifically:
- `NoteStoreTest` content-shape asymmetry → renames `getRawNoteById` to `getBranch`, `.content` to `.selfLine` (on raw) or `.text` (on reconstructed); reads in the new naming as "branch.selfLine ≠ note.text for multi-line notes."
- `InlineEditSessionTest` clean-on-creation → renames `originalContent` to `savedBaseline`; same invariant.
- `InlineSessionManager.test.ts` post-save no-op → same.
- `ViewDirectiveInlineSessionCleanFlowTest` end-to-end → unchanged at the user-visible level; symbol renames inside.

These tests are how you confirm Landing 1's semantic correctness, beyond just "compiles + unit tests pass."

---

## Landing 1a — Bones (mechanical renames) — DONE 2026-05-25

Landed on `main` in commit `26c3320` ("Rename note schema vocabulary toward target three-type model"), followed by cleanup commits for the issues enumerated in [What actually happened](#what-actually-happened-in-landing-1a-executor-notes) above.

The rest of this section is the *original specification* for Landing 1a; preserved for reference and so the executor of 1b can see what shipped. The status is "all field/class/accessor renames done; new user-facing `Note` type NOT yet introduced" — see [Landing 1b](#landing-1b--architectural-introducing-the-new-note-type) for the architectural step that's still pending.

### Scope

Type renames:
- Raw `Note` → `NoteBranch` ✓
- Reconstructed `Note` → `Note` (new shape: `id`, `lines: List<NoteLine>`, `text: String`, surfaced root fields) — **NOT DONE** (moved to Landing 1b); reconstructed notes are still typed `NoteBranch`
- Add new `Note` type with the new shape — **NOT DONE** (Landing 1b)
- `NoteIdSentinel` → `BranchIdSentinel` ✓

Field renames on `NoteBranch`:
- `content` → `selfLine` (on-disk: still `content`) ✓
- `containedNotes` → `children` (on-disk: still `containedNotes`) ✓
- `parentNoteId` → `parentId` (on-disk: still `parentNoteId`) ✓
- `rootNoteId` → `rootId` (on-disk: still `rootNoteId`) ✓
- `containedNotesBase` → `childrenBase` (on-disk: still `containedNotesBase`) ✓

Field rename on `NoteLine`:
- `noteId` → `branchId` (no on-disk concern — NoteLine isn't persisted directly) ✓

Field rename on `LineState`:
- `noteIds: List<String>` → `branchIds: List<String>` (the per-line merge-history list — see corollary above) ✓
- `splitNoteIds(...)` helper → `splitBranchIds(...)` (Android + web) ✓

Field rename on data-class id surface:
- `NoteBranch.id: String` — stays (the Firestore doc id, populated by `doc.id` not stored under any `@PropertyName`). It IS a branch id; no rename needed since the *type* now disambiguates.
- New `Note.id: String` — holds the root branch's id. Same string as `rootBranch.id`; the new type's `id` is conceptually a `noteId`. No rename, just clarified semantics in the field's KDoc/JSDoc.

NoteStore renames:
- `rawNotes: Map<String, Note>` → `branches: Map<String, NoteBranch>` ✓
- `_notes: List<Note>` (reconstructed) → still `_notes`, typed `List<NoteBranch>` (the rename to a separate `Note` projection is Landing 1b)
- `getRawNoteById(id): Note?` → `getBranch(branchId: String): NoteBranch?` ✓ — note: the executor kept the param name `noteId` rather than `branchId`; per the convention either works since at this layer it could be either ("get me the branch with this id"). 1b may revisit.
- `getNoteById(id): Note?` → `getNote(noteId: String): NoteBranch?` ✓ — return type still `NoteBranch` (Landing 1b changes it to the new `Note`)
- `getNoteLinesById(id): List<NoteLine>?` → **KEPT** (not deleted). Decision: leave until Landing 1b's reconstruction-returns-new-`Note` change, because the new `Note.lines` must match the old `getNoteLinesById`'s null-on-partial-tree semantics before callers can migrate to `getNote(noteId)?.lines`. Three load-bearing 581c5a1 regression tests pin the null-on-partial behavior.
- `updateContentIfChanged(id, content)` → `updateNoteText(noteId, text)` ✓
- `snapshotLocalBases(rootId)` → `snapshotChildrenBases(noteId)` ✓
- `getDescendantIds(rootId): Set<String>` → `getDescendantBranchIds(noteId): Set<String>` ✓
- `applyDeltaForTest(notes: List<Note>)` → `applyDeltaForTest(branches: List<NoteBranch>)` ✓
- `markNoteFixed(noteId)` — name stays; concept stays ✓
- `notesNeedingFix: StateFlow<Set<String>>` — name stays; the set holds `noteId`s (root branchIds), unchanged ✓

Parameter naming convention (rule, not a list):
- A function operating on "a whole user-facing note" takes `noteId: String`
- A function operating on "any branch in any tree" takes `branchId: String`
- Apply this consistently; don't rename indiscriminately

**Important corollary: `noteId === rootBranchId` at the string level.** A Note's identity IS its root branch's id — same Firestore document id, same string value. The rename is *semantic*, not structural. When a function takes a `String` id today, the executor must judge what role that id plays:
- "this id identifies the user-facing whole" → param is `noteId` (and must be the root's branchId)
- "this id identifies any branch in any tree" → param is `branchId`

The compiler can't catch a misclassification (both are `String`). The judgment call is what makes the parameter rename non-mechanical. Lean on call-site semantics, not the variable name at the previous layer.

`LineState.noteIds: List<String>` is a per-line merge-history list of branch ids (see `docs/line-id-stability-catalog.md`). It renames to `branchIds: List<String>` — every entry is a branch id, never a root/whole-note id. The `effectiveId` getter (currently `noteIds.firstOrNull() ?: tempId`) renames its internals to `branchIds.firstOrNull() ?: tempId`; the getter name stays.

### File inventory

#### Android

**Data layer (semantic changes):**
- `app/src/main/java/org/alkaline/taskbrain/data/Note.kt` — Reshape. Keep file name as `Note.kt` for the user-facing `Note` data class. Extract the old `Note` shape into a new file `NoteBranch.kt`.
- `app/src/main/java/org/alkaline/taskbrain/data/NoteBranch.kt` — NEW. The `NoteBranch` data class with `@PropertyName` annotations.
- `app/src/main/java/org/alkaline/taskbrain/data/NoteStore.kt` — Accessor renames; internal field renames (`rawNotes` → `branches`, `_notes` → `_notes` but emit as `notes`); reconstruction produces `Note` instances with `lines` + `text`.
- `app/src/main/java/org/alkaline/taskbrain/data/NoteRepository.kt` — Every accessor call updates; save paths still write on-disk field names; method bodies use new code names.
- `app/src/main/java/org/alkaline/taskbrain/data/NoteReconstruction.kt` — `reconstructNoteLines(NoteBranch, branches, childrenByParent): ReconstructionResult` where `ReconstructionResult { note: Note?, fixed: Boolean }`. Or whatever signature shape fits — the producer of `Note` lives here.
- `app/src/main/java/org/alkaline/taskbrain/data/NoteIdSentinel.kt` → rename file to `BranchIdSentinel.kt`; class rename.
- `app/src/main/java/org/alkaline/taskbrain/data/DeletionSource.kt` — touches branch ids in batch IDs; rename `noteId` parameters to `branchId` where the semantic is "any branch."
- `app/src/main/java/org/alkaline/taskbrain/data/UserDocSignal.kt` — touches NoteRepository; mechanical.
- `app/src/main/java/org/alkaline/taskbrain/data/FirestoreUsage.kt` — labels mention "noteId"; update where the semantic is "branchId."
- `app/src/main/java/org/alkaline/taskbrain/data/PullEngine.kt` — delta pull; processes branch records; rename param names.
- `app/src/main/java/org/alkaline/taskbrain/data/SignalListener.kt` — signal channels; mostly unchanged.

**Editor (mechanical for the most part):**
- `app/src/main/java/org/alkaline/taskbrain/ui/currentnote/*.kt` — every file
- `app/src/main/java/org/alkaline/taskbrain/ui/currentnote/ime/*.kt` — every file
- `app/src/main/java/org/alkaline/taskbrain/ui/currentnote/gestures/*.kt` — every file
- `app/src/main/java/org/alkaline/taskbrain/ui/currentnote/rendering/*.kt` — every file
- `app/src/main/java/org/alkaline/taskbrain/ui/currentnote/selection/*.kt` — every file
- `app/src/main/java/org/alkaline/taskbrain/ui/currentnote/move/*.kt` — every file
- `app/src/main/java/org/alkaline/taskbrain/ui/currentnote/util/*.kt` — every file
- `app/src/main/java/org/alkaline/taskbrain/ui/currentnote/components/*.kt` — every file

**DSL (the find directive and ViewVal need attention — see Non-mechanical):**
- `app/src/main/java/org/alkaline/taskbrain/dsl/**/*.kt` — every file
- Particularly: `dsl/builtins/NoteFunctions.kt`, `dsl/runtime/values/ViewVal.kt`, `dsl/runtime/Environment.kt`, `dsl/directives/DirectiveFinder.kt`

**Other:**
- `app/src/main/java/org/alkaline/taskbrain/MainScreen.kt`
- `app/src/main/java/org/alkaline/taskbrain/data/AlarmRepository.kt` and alarm-related files
- `app/src/main/java/org/alkaline/taskbrain/ui/notelist/*.kt`
- `app/src/main/java/org/alkaline/taskbrain/ui/recover/*.kt`
- `app/src/main/java/org/alkaline/taskbrain/ui/recenttabs/*.kt`
- `app/src/main/java/org/alkaline/taskbrain/service/*.kt`

**Tests:**
- `app/src/test/**/*.kt` — every file. Many tests construct `Note(...)` literals; choose `NoteBranch(...)` or new `Note(...)` based on the test's intent.
- `app/src/androidTest/**/*.kt` — every file
- `NoteStoreOwnEchoIncrementalTest` accesses `_notes.value` directly (it's the only test reaching into the private MutableStateFlow). If you keep the field name `_notes` post-rename (it's an internal Kotlin convention for the mutable backing of an immutable flow), this test is unaffected. If you rename the backing field, update this test in lockstep.

#### Web

**Data layer (semantic changes):**
- `web/src/data/Note.ts` — Reshape. Keep file name; `Note` is the user-facing type.
- `web/src/data/NoteBranch.ts` — NEW. The `NoteBranch` type. Also exports `noteFromFirestore` returning `NoteBranch` (renamed/relocated from `Note.ts` if it lives there).
- `web/src/data/NoteStore.ts` — Same shape of changes as Android.
- `web/src/data/NoteRepository.ts` — Same.
- `web/src/data/NoteReconstruction.ts` — Same.
- `web/src/data/NoteIdSentinel.ts` → `BranchIdSentinel.ts`
- `web/src/data/DeletionSource.ts`
- `web/src/data/UserDocSignal.ts`
- `web/src/data/FirestoreUsage.ts`
- `web/src/data/PullEngine.ts`

**Editor and components:**
- `web/src/editor/*.ts` — every file
- `web/src/components/*.tsx` — every file
- `web/src/hooks/*.ts` — every file
- `web/src/screens/*.tsx`
- `web/src/dsl/**/*.ts` — every file

**Tests:**
- `web/src/__tests__/**/*.ts` — every file
- `web/src/__tests__/factories.ts` — the `note(...)` factory likely produces `NoteBranch` shape now; consider adding a `noteWithBody(...)` factory for the user-facing `Note` type
- `web/e2e/*.ts` — Playwright tests; mostly unaffected by symbol renames but check fixtures

### Non-mechanical spots — handle by hand

These are spots where the rename forces a real semantic choice, not a typed substitution. **For each, decide explicitly which side of the asymmetry the code belongs on.**

**Spot 1: NoteStore optimistic update path** (`NoteStore.updateContentIfChanged` on both platforms)
- Today: looks up via `getNoteById(noteId)` (reconstructed projection), bails on equality, otherwise calls `updateNote(noteId, existing.copy(content = content), persist = false)`. The `_notes` list (the reconstructed `Note` projection) gets the mutation; `rawNotes` is untouched.
- After rename: `updateNoteText(noteId, text)`. The `text` here is the joined full multi-line content, not a single line.
- Verify the underlying update mutates the reconstructed-Note list and NOT `branches`/`rawNotes`. The current code already gets this right — preserve that. If you find yourself reaching for `branches[noteId]` here, stop: you've crossed the asymmetry.

**Spot 2: ViewDirectiveContent LaunchedEffect** (`ime/ViewDirectiveContent.kt`)
- Just fixed in the 581c5a1 cleanup. The comparison uses `editContent` (= directive's `note.content`, reconstructed) against `session.originalContent` (joined full text). After rename: both are `Note.text`. The `syncOriginalContent` call also writes `editContent` → it'll write `note.text`. **Verify the renamed code doesn't accidentally pull `branch.selfLine`** — that's the regression we just fixed.
- Same applies to web `InlineSessionManager.syncExternalChanges`.

**Spot 3: `InlineEditSession.ensureSessionsForNotes` initial `originalContent`** (Android only — web is already correct)
- Already fixed: uses `lines.joinToString("\n") { it.content }`. After rename, this becomes `note.text` since the function receives Notes (post-Landing-2) or constructs the joined text from NoteLines.
- Don't regress to `note.content` / `note.selfLine`.

**Spot 4: `directiveResults.viewNotes`** — DSL output type
- `ViewVal.notes: List<Note>` today. After rename: what does `find(...)` return?
- The find directive produces matched notes for inline rendering. Inline rendering needs the multi-line content (the `text` field). So `ViewVal.notes: List<Note>` (the new `Note` type with `text` and `lines`).
- Internally, `find` likely iterates `NoteStore.notes` (the reconstructed list) or pulls from `branches` and reconstructs per-match. **Make the call here**: if find operates only on roots (which it does for `pattern(name)` searches), iterating `notes` is correct and cheap. Don't iterate `branches`.

**Spot 5: `NoteFunctions.find` and similar DSL functions**
- Same logic as Spot 4. The output type changes from "old `Note`" to "new `Note`." The values returned still have what they need (multi-line content, structural id), just under the new type name. Verify every call site that consumes `ViewVal.notes` doesn't accidentally drop to `.selfLine`.

**Spot 6: NoteRepository.matchLinesToIds (legacy content-matching path)**
- Operates on raw Notes (now NoteBranches). Iterates `branches`. Mechanical rename. **DON'T** add it to non-legacy call paths during the rename — it's a legacy path being kept for specific callers.

**Spot 7: Save planning** (`NoteRepository.planSaveNoteWithChildren`)
- Operates on NoteLines (input) and produces NoteBranch writes (output). Mechanical rename throughout. The `containedNotesBase` field stays as `containedNotesBase` on-disk; the in-code name is `childrenBase`.

**Spot 8: Reconstruction's `(lines, fixed)` return type**
- Currently `Pair<List<NoteLine>, Boolean>`. After rename: choose either `Pair<Note?, Boolean>` or a named data class `ReconstructionResult(note: Note?, fixed: Boolean)`. **Recommendation**: named data class — Pair-of-nullable-and-bool reads poorly.

### Architectural decisions to lock in during execution

These are decisions the executor needs to make. The recommendations are mine; the executor can override but should record the choice in the PR description.

**D1: Should `Note.text` always equal `Note.lines.joinToString("\n") { it.content }`?**
- Normally yes. Optimistic update path advances `text` ahead of `lines` briefly.
- Recommendation: `Note` constructor / factory accepts both; the equal-by-default case has a convenience builder. Tests assert the equality in the steady state.

**D2: Should `Note` be immutable (copy on update) or mutable (in-place fields)?**
- The Kotlin convention is `data class` (immutable, copy-on-update). The web convention follows.
- Recommendation: immutable. The `_notes` list rebuilds on changes anyway; mutating in place would break Compose snapshot semantics.

**D3: Where does the `Note` data class live in the file system?**
- Recommendation: `Note.kt` / `Note.ts` keeps the file, holds the user-facing `Note`. `NoteBranch.kt` / `NoteBranch.ts` is a new sibling file holding the persistence record.
- Don't combine them. The file names match the type names, and an agent searching for "where is `Note` defined" should land on `Note.kt`.

**D4: Should `NoteLine` move closer to `Note`?**
- It's already in `Note.kt` / `Note.ts` today (NoteLine and raw Note in the same file).
- Recommendation: keep `NoteLine` in `Note.kt` (it's part of the `Note` shape — Note.lines: List<NoteLine>).

**D5: Should `getNoteLinesById` be deleted or kept as a deprecated alias?**
- Recommendation: delete. Callers should use `getNote(noteId)?.lines`. The intermediate helper hid that the actual return was the lines projection of a Note. Removing it forces callers to acknowledge the data flow.
- Scope: ~47 references across both platforms (callers, KDoc/JSDoc cross-references, and a web test that spies on it via `vi.hoisted`). Plan for ~30 minutes of mechanical edits here. The web test (`useSaveCoordinator.test.ts`) spies on `getNoteLinesByIdSpy` — that becomes `getNoteSpy` returning a `Note`, and the test assertions read `.lines` from the spy's return.

### Verification checklist (Landing 1)

After applying all renames, run through:

- [ ] All Kotlin sources compile (`./gradlew compileDebugKotlin`)
- [ ] All TypeScript sources type-check (`cd web && npx tsc --noEmit`)
- [ ] Android unit tests pass (`./gradlew test`)
- [ ] Web unit tests pass (`npx vitest run`)
- [ ] Android emulator instrumentation tests pass (`./gradlew connectedAndroidTest -PuseFirebaseEmulator=true`)
  - Pre-existing flake `UndeleteSkipsEarlierBatchFlowTest` IME timeout is acceptable; everything else green
  - `ViewDirectiveInlineSessionCleanFlowTest` (the 581c5a1 regression pin) MUST pass — this is the load-bearing end-to-end check that the rename didn't reintroduce the bug
- [ ] Firestore POJO round-trip emulator check: seed a `NoteBranch` directly with on-disk field names; verify it loads correctly; save; verify on-disk shape is unchanged
- [ ] No stale references to the old vocabulary in code (not docs):
  - `grep -rn "rawNotes" app/src/main web/src --include="*.kt" --include="*.ts" --include="*.tsx"` → only legitimate hits (e.g., `branches` private name aliases or `@PropertyName` annotation values)
  - `grep -rn "noteId" app/src/main web/src --include="*.kt" --include="*.ts" --include="*.tsx" | grep -v "// .*noteId" | grep -v "PropertyName"` → only hits where `noteId` is semantically correct (parameter is a whole-note id, not any branch id)
  - `grep -rn "getRawNoteById\|getNoteById\|getNoteLinesById\|updateContentIfChanged" app/src web/src` → only docs and intentional shim
  - `grep -rn "NoteIdSentinel\|containedNotes\b" app/src/main web/src/data --include="*.kt" --include="*.ts" --include="*.tsx"` → only @PropertyName / noteFromFirestore
  - `grep -rn "splitNoteIds\|LineState.noteIds\|\.noteIds\b" app/src/main web/src --include="*.kt" --include="*.ts" --include="*.tsx"` → no hits in source (allowed in `node_modules` / `.git`)
- [ ] The 581c5a1 regression tests, renamed but invariant-preserving, all pass:
  - `NoteStoreTest` content-shape asymmetry (now branch vs note text asymmetry)
  - `InlineEditSessionTest` ensureSessionsForNotes-not-dirty
  - `InlineSessionManager.test.ts` post-save-no-op
  - `ViewDirectiveInlineSessionCleanFlowTest`

### Suggested commit boundaries (within the single Landing 1 PR)

The PR should land atomically, but the diff is large. Use these commit boundaries within the PR for review legibility:

1. **Add new types alongside old.** Introduce `NoteBranch` (new data class with @PropertyName annotations), reshape `Note` to the user-facing form. Both old `Note` and new types exist briefly. No callers updated yet — just type definitions.
2. **Update reconstruction.** `NoteReconstruction` produces the new `Note` shape. NoteStore stores reconstructed `Note`s in `_notes`/`reconstructedNotes`.
3. **Rename NoteStore internals.** `rawNotes` → `branches`, accessor renames. Public API of NoteStore now uses new vocabulary.
4. **Rename NoteLine.noteId → branchId, LineState.noteIds → branchIds, splitNoteIds → splitBranchIds.** This is the editor-heavy rename — touches LineState, EditorState, every save/load path. Includes the `effectiveId` getter's internal `noteIds` access.
5. **Rename NoteIdSentinel → BranchIdSentinel.** Sentinel allocation paths.
6. **Update DSL.** `ViewVal.notes`, find, view-content rendering.
7. **Update editor + UI.** Every callsite of NoteStore accessors and NoteLine.branchId.
8. **Update tests.** Symbol renames in unit + emulator tests.
9. **Remove old `Note` raw + intermediate compat.** Final cleanup.
10. **Final verification commit.** Lint/format pass; checklist run.

If any commit doesn't compile, fix it before the next commit. Don't squash if you need bisectability across these stages.

### Rollback / safety

The migration is type-renames only. If something goes catastrophically wrong:
- **Pre-merge**: `git reset --hard` to before the PR start. No external state changed.
- **Post-merge**: revert the PR. No data migration to undo. Existing user data on Firestore is untouched.

The Firestore POJO mapping is the only place where a bug could corrupt user data (writing or reading with wrong field names). The emulator round-trip check catches this. If it passes, you can't corrupt prod data via this PR.

---

## Landing 1b — Architectural: introducing the new `Note` type

**Status: done 2026-05-26.** Both platforms; 1920 web unit + 11 web e2e + 2955 Android unit + 65 Android instrumentation tests green.

Landing 1a renamed the existing conflated type from `Note` to `NoteBranch` everywhere. Reconstructed multi-line "notes" returned by `NoteStore.getNote` / `notes.value` were still `NoteBranch` instances — same shape as raw branches, just with the joined-content quirk that 581c5a1 was about. The conflation was wearing the right name but was still the conflation.

1b broke it: introduced a separate `Note` type for the reconstructed projection, with `text` (joined multi-line) and `lines: List<NoteLine>?` (per-line projection, null when reconstruction healed). The type system now enforces the distinction — mixing `NoteBranch.selfLine` (first-line-only) with `Note.text` (joined) is a compile error, not a silent semantic bug.

The original specification follows; preserved unchanged for reference. See [§What actually happened in Landing 1b](#what-actually-happened-in-landing-1b-executor-notes) below for the executor postmortem.

### Scope

**New `Note` type** (both platforms):
- Fields: `id: String` (the root branch's id, doubles as the "noteId"), `lines: List<NoteLine>`, `text: String`, plus surfaced root-branch fields the editor consumes (`userId`, `path`, `state`, `showCompleted`, `onceCache`, `deletionBatchId`, `createdAt`, `updatedAt`).
- Lives in `Note.kt` / `Note.ts` (file currently holds `NoteBranch`; move `NoteBranch` into a new sibling `NoteBranch.kt` / `NoteBranch.ts`, or keep both types in the same file with a clear section separator — executor's call).
- `Note.text` is a stored field (not a getter). The optimistic-update path mutates `text` ahead of `lines`. Tests must assert their equality in the steady state but tolerate transient skew.

**`NoteReconstruction` reshapes its output:**
- Today: `reconstructNoteLines(...) → (List<NoteLine>, Boolean)` and `reconstructNoteContent(...) → (NoteBranch, Boolean)` (where the returned NoteBranch has the joined content squatting on `selfLine`).
- After 1b: a single primitive `reconstructNote(...) → ReconstructionResult { note: Note?, fixed: Boolean }` (or `Pair<Note?, Boolean>`). The new `Note` carries both `lines` and `text` (the joined form); the `selfLine`-as-multi-line hack disappears.

**`NoteStore._notes` typing flips:**
- `_notes: MutableStateFlow<List<NoteBranch>>` → `_notes: MutableStateFlow<List<Note>>`.
- `notes: StateFlow<List<NoteBranch>>` → `notes: StateFlow<List<Note>>`.
- `getNote(noteId)` returns the new `Note`; every consumer that read `.selfLine` for the multi-line shape now reads `.text`.

**`getNoteLinesById` can finally be deleted** — `getNote(noteId)?.lines` is now type-correct (the new `Note.lines` mirrors `getNoteLinesById`'s output, including null-on-partial-tree semantics inherited from reconstruction). 8 production callsites + 3 dedicated tests in `NoteStoreTest` / `NoteStore.test.ts`; the tests' invariants migrate to the new `Note.lines` accessor.

**`updateNoteText` mutates `_notes[i].text` (and `.lines`):**
- Today: rewrites the `NoteBranch.selfLine` field of the reconstructed entry.
- After 1b: rewrites `Note.text`. Whether to also rewrite `Note.lines` synchronously is a real design question — see D6 below.

### Architectural decisions to lock in

**D6: Does `updateNoteText` also update `Note.lines`?**
- Argument for "yes": consumers reading `.lines` immediately after an optimistic update get a consistent view.
- Argument for "no": the optimistic update is a coarse "the user's editor says X" signal; the `.lines` decomposition is the save path's job. Letting `.lines` lag matches today's behavior (where `_notes[i]` is `copy(content = joined)` and lines aren't recomputed until the next reconstruction).
- Recommendation: **no** — mirror today's behavior. `Note.text` advances optimistically; `Note.lines` stays stale until reconstruction fires. Document this clearly on the `Note` data-class KDoc. Callers that need `lines` post-edit should explicitly re-read.

**D7: Does the new `Note` type live in `Note.kt`/`Note.ts` alongside `NoteBranch`, or in its own file?**
- Argument for same file: small types, both belong to the same conceptual layer, fewer imports.
- Argument for separate file: matches `note-types.md`'s "one type per file" mental model; agent grepping for "where is X defined" hits `X.kt` exactly.
- Recommendation: **separate file**. Move `NoteBranch` from `Note.kt` → new `NoteBranch.kt` (sibling); leave `NoteLine` + `firstLineOf` helper in `Note.kt`; put new `Note` data class in `Note.kt`. Same for web.

**D8: `notes.value` consumers.** Every existing consumer reads `.selfLine` (post-1a rename) expecting full multi-line content. After 1b they read `.text`. The rename is mechanical via IDE Refactor → Rename on `Note.selfLine → text` IF the executor first introduces `Note` as a distinct type. If `Note` and `NoteBranch` share the field name `selfLine` they can't be safely renamed in one step. Recommended sequence:
  1. Introduce new `Note` type with `text` field (not `selfLine`).
  2. Switch `_notes` typing and `getNote` return type to `Note`.
  3. Compile errors flag every consumer that was reading `.selfLine` on what's now a `Note` — fix each to `.text`.

### Non-mechanical spots (Landing 1b-specific)

**Spot 9: optimistic update path** (`NoteStore.updateNoteText` on both platforms) — needs to construct a new `Note` (rather than `NoteBranch.copy(selfLine = ...)`) when applying the optimistic write. Per D6, `lines` stays stale; only `text` advances.

**Spot 10: `viewNotes` in DSL `ViewVal`** — currently typed as `List<NoteBranch>` (because `find` returns reconstructed notes that are still NoteBranches). Flips to `List<Note>`. Every consumer of `viewNotes[*].selfLine` becomes `viewNotes[*].text`.

**Spot 11: `_notes.value` test access in `NoteStoreOwnEchoIncrementalTest.kt`** — the test reads `_notes.value` directly. After type flip, the assertions read `Note` instances; field accesses migrate `.selfLine` → `.text`.

**Spot 12: ViewDirective LaunchedEffect comparison anchor** (`ime/ViewDirectiveContent.kt` Android, `ViewDirectiveRenderer.tsx` web) — the comparison anchor is the directive's reconstructed `note.text` post-1b. The KDoc + comment block must update from `note.selfLine` to `note.text`. The invariant doesn't change.

**Spot 13: `getNoteLinesById` deletion** — 8 production callers on each platform, 3 dedicated null-on-partial tests. Replace `getNoteLinesById(noteId)` with `getNote(noteId)?.lines` everywhere. Verify the new `Note.lines` is `null` (or absent) when reconstruction would have failed — *that's the load-bearing semantic transfer*.

### Verification checklist (Landing 1b)

- [x] All Kotlin sources compile (`./gradlew compileDebugKotlin`)
- [x] All TypeScript sources type-check
- [x] Android unit tests pass (`./gradlew :app:testDebugUnitTest`) — 2955 tests
- [x] Web unit tests pass (`npm --prefix web run test`) — 1920 tests
- [x] Android emulator instrumentation tests pass — 65/65 passed (the documented `UndeleteSkipsEarlierBatchFlowTest` IME flake didn't fire on this run)
- [x] Web e2e tests pass (`npm --prefix web run test:e2e`) — 11/11 (after one ignored flake on a navigation race)
- [x] **581c5a1 regression tests still pass with their invariants migrated to the new type:**
  - `NoteStoreTest` content-shape asymmetry: reads as "`branch.selfLine` (raw, first-line) ≠ `note.text` (reconstructed, joined)" ✓
  - `InlineEditSessionTest` ensureSessionsForNotes-not-dirty: same invariant ✓
  - `InlineSessionManager.test.ts` post-save no-op: same ✓
  - `ViewDirectiveInlineSessionCleanFlowTest`: same ✓
- [x] No remaining `_notes: MutableStateFlow<List<NoteBranch>>` — both platforms now `List<Note>` ✓
- [x] `getNoteLinesById` deleted from both platforms; grep returns zero hits ✓
- [x] `Note.text` is mutated by `updateNoteText`; reconstruction sets both `lines` and `text`; per D6, `updateNoteText` only advances `text` ✓

### Executor warning (from before execution)

Per the [Landing 1a lessons-learned section](#what-actually-happened-in-landing-1a-executor-notes): **do this with IDE refactor tools** (Android Studio Shift+F6, VS Code F2). Don't try to rename `NoteBranch.selfLine → Note.text` with regex — `selfLine` would also match on `NoteBranch` instances, and the executor will spend more time fixing over-renames than doing real work. The IDE knows the difference.

## What actually happened in Landing 1b (executor notes)

Landing 1b was executed by an AI agent (Claude) against the recommendation in the executor warning above. The executor judged that the symbol overlap was narrower than Landing 1a's (since `selfLine` would now only exist on `NoteBranch`, not on the new `Note`) and that agent-driven mass edits would be faster. **That judgment was wrong** — substantial test-file churn resulted, and the executor probably spent 3× the time fixing test compile errors that an IDE Refactor → Rename would have handled in one pass. Document the new failure modes encountered, in addition to Landing 1a's:

1. **Cumulative perl substitutions corrupting tokens.** Pattern: a multi-substitution perl one-liner replaced `NoteBranch \| null` → `Note | null` and then in a later pass `NoteBranch \| undefined` → `Note | undefined`. The first substitution emitted `Note | null` literally into the file. The second substitution then matched parts of *that* output, producing `Note |Note | null` and similar nested garbage. By the third pass, valid `null` and `undefined` tokens elsewhere in the file had been chewed. Recovery required `git checkout` and starting over. **Mitigation: never chain perl substitutions on overlapping namespaces in one run; use `git diff` after each pass.**

2. **Balanced-paren regex doesn't handle nested call expressions.** Pattern: `NoteBranch\(((?:[^()]*|\([^()]*\))*)\)` to match a balanced `NoteBranch(...)` literal. Worked for one level of nesting (`NoteBranch(id = "x")`), failed for two (`NoteBranch(id = "x", createdAt = Timestamp(Date()))` — two levels of `(...)`). Resulted in many multi-line `NoteBranch(...)` literals in test fixtures NOT getting `.toNote()` appended. **Mitigation: for multi-line literals with nested calls, append the `.map { it.toNote() }` to the outer `listOf(...)` wrapper or do the change manually.**

3. **Test factories with overloaded semantics.** Existing test factories named `note(...)` returned `NoteBranch`. After the migration, code that consumed them expected `Note`. Two strategies — (a) change factory to return `Note` and break call sites that wanted `NoteBranch`, or (b) keep factory returning `NoteBranch` and call `.toNote()` at each call site. Different test files needed different choices. Some tests use the result as a branches map (NoteBranch), others as the existing-reconstructed list (Note). Doing this with regex required per-file judgment; the IDE would have been cleaner with a manual factory rename. **Mitigation: introduce explicit `branch(...)` and `note(...)` factories side by side; never reuse a single factory name across both consumers.**

4. **Inline `as any` / `as Note` casts to silence type errors masked the runtime breakage.** Pattern: mock implementations of methods whose signatures changed (e.g., `noteStore.getNote`) had their callbacks cast to `any` to silence the type error. The test files compiled but runtime behavior diverged — the mock returned a `NoteBranch`-shaped value where production code now reads `.text`, getting `undefined` and crashing the diagnostics path. Caught only because content-drop tests exercise the diagnostics path. **Mitigation: when a mock signature changes, produce a correctly-typed value, not a cast. A type-correct `.toNote()` projection is right; `as any` is wrong.**

5. **Hybrid `branch(...).toNote()` patterns in test files read awkwardly.** When the test imports both factories and converts on the fly, the call sites become noisy: `NoteBranch(id = "x", selfLine = "y").toNote()` instead of a clean `testNote(id = "x", text = "y")`. **Resolved 2026-05-26** in a follow-up pass: added a `testNote(...)` factory in `app/src/test/.../testutil/NoteFactories.kt` returning `Note` directly, then used Android Studio's Structural Search and Replace (Edit → Find → Replace Structurally, language Kotlin) with four patterns (`NoteBranch(id = $id$, selfLine = $sl$[, path = $p$][, userId = $u$]).toNote()` → `testNote(id = $id$, text = $sl$[, ...])`) to convert ~77 of the 80 single-line sites. The 20 multi-line literals + 3 outliers were skipped (manual mop-up if needed) but compile fine. Caveats encountered: AS Kotlin SSR requires Gradle sync (Find button greys out otherwise — there's no visible error explaining why); SSR cannot reference an undefined target symbol, so the `testNote` helper file must exist before running the patterns; Android Studio's Optimize Imports won't auto-add an import for a symbol that didn't exist when the pass last ran, so the imports may need a second Optimize Imports run or a bulk script after the helper lands.

6. **`cd` instruction violations.** The agent had `feedback_agent_prompts_no_cd.md` in its memory ("STOP USING CD!!!"). It violated the instruction once during this landing (running `cd /Users/.../taskbrain && curl ...`) and got interrupted. The instruction is durable; the agent must internalize it on the next landing. **Mitigation: there is no mitigation other than not doing it.**

The takeaway: **for Landing 2, follow the executor warning and use IDE refactor.** Field renames like `originalContent → savedBaseline` and `currentContent → text` are exactly the cases the IDE was built for. Resist the temptation to think "I can do this faster with perl." You cannot.

## What actually happened in Landing 2 (executor notes)

Landed 2026-05-26 in commit `c24515d`. Executed by an AI agent (Claude) collaborating with the user as the IDE driver — the user ran Shift+F6 / F2 renames in Android Studio and VS Code one batch at a time, and the agent verified between batches, handled non-mechanical work (return-type evolution, prose cleanup, test fixture updates), and surfaced compile errors. **This split worked dramatically better than the agent-driven approach in Landing 1b** — minimal test-file churn, no chained-perl token corruption, no `git checkout` rollbacks. Pre-merge tests all green: 1920 web unit + 2955 Android unit + 65 Android instrumentation + 11 web e2e.

Failure modes specific to Landing 2, in addition to those from 1a and 1b:

1. **IDE field renames don't cascade to local variables of the same name in unrelated scopes.** When the user renamed `SavePlan.survivingIds` → `survivingBranchIds`, the IDE caught `plan.survivingIds` and named-argument call sites cleanly. But `val survivingIds = mutableSetOf<String>()` inside `planSave`'s body stayed (different scope, different symbol). Same pattern for `globalSurvivingIds`, `postSaveContainedNotes`, `createdIds`. Cleaned up with a targeted word-boundary perl pass scoped to the file. **Mitigation: after a field/parameter rename, grep the same file for the old name's local-var declarations and rename them too for naming consistency, even though the code compiles either way.**

2. **Destructure-rename aliasing.** When `SaveItem.localBases` → `childrenBases` cascaded into a destructure site (`const { trackedLines, localBases, ... } = item`), the IDE produced `const { trackedLines, childrenBases: localBases, ... } = item` — preserving the local-var name `localBases` so existing references in the function body kept working. Functionally correct, awkward to read, and asymmetric with same-named field on the source object. Cleaned up by editing the destructure to use the new name directly and updating in-body references. **Mitigation: after a field rename, grep `\b<oldName>:\s` in the file to spot destructure-aliasing introduced by the IDE.**

3. **Object literal keys with structural typing drift.** When `SaveItem.localBases` → `childrenBases` cascaded, TS caught most call sites by type-inference. But an array-map building `SaveItem[]` in `useSaveCoordinator.ts` had `localBases: s.childrenBases,` after the rename — the object-literal key wasn't renamed because the IDE couldn't trace the outer `SaveItem[]` inference. Caught at TS compile. **Mitigation: after every IDE field rename, run TS / Kotlin compile; grep the file for the old key name as a literal.**

4. **Test mocks return old-shape values, silently.** `saveChildrenSpy.mockResolvedValue({ createdIds: ..., postSaveContainedNotes: ... })` — typed as `any` (via vitest's spy), so TS didn't flag the stale keys. Consumer reads the new field names → undefined → silent runtime divergence. Caught by a real test exercising the mock's payload. **Mitigation: when a public interface field renames, grep test files for `\b<oldName>:\s` inside object literals; mocks need explicit updates.**

5. **`loadNoteAwait` return-type evolution was non-mechanical.** Plan called for `Result<List<NoteLine>>` → `Result<Note>`. Refactored the private `loadNoteFullyAwait` to return `Note` directly (instead of a slim `NoteLoadResult`); `loadNote` now derives `NoteLoadResult` from the returned Note for backward compatibility with main-editor load callers. The Firestore "doc doesn't exist" branch is new code — synthesizes an empty Note with `userId` from `requireUserId()` and empty/null defaults for the rest. Verified by emulator instrumentation but worth watching during dev for brand-new-note creation flows.

6. **Test file rename was a separate manual step.** `LoadNoteLinesAwaitTest.kt` → `LoadNoteAwaitTest.kt` — IDE Shift+F6 on the class renames the symbol but not the file. Did this with `git mv` + Edit to update the class name inside. **Mitigation: in Android Studio, refactor a class via "Rename" with "Search in comments and strings" checked, then let it rename the file too — or do the file rename explicitly.**

7. **`cd` slip recurred.** Agent slipped on `cd /Users/alkaline9/workspace/taskbrain && perl -i -pe ...` even though perl accepts absolute file paths directly. User rejected the tool call; agent updated `feedback_agent_prompts_no_cd.md` with the 2026-05-26 date. Same lesson as Landing 1b: **scan every shell command for the literal token `cd ` before invoking Bash.**

The takeaway: **the IDE-driven + agent-verified collaboration model is the recommended approach for any future rename batches.** Agent drafts the rename list with exact line numbers; user runs the IDE refactor; agent verifies, handles non-mechanical bits, and surfaces compile errors. Faster, cleaner, and avoids the regex-token-corruption failure mode that haunted 1b.

---

## Landing 2 — Auxiliaries

Single PR. Both platforms. Depends on Landing 1.

### Scope

`InlineEditSession` field renames:
- `originalContent: String` → `savedBaseline: String`
- `syncOriginalContent(content: String)` → `resetBaseline(text: String)`
- `currentContent: String` (getter) → `text: String`
- `markSaved()` — unchanged name; the implementation sets `savedBaseline = editorState.text`

View directive parameter renames:
- `EditableViewNoteSection(editContent: String, ...)` → `EditableViewNoteSection(noteText: String, ...)` (Android `ime/ViewDirectiveContent.kt`)
- web equivalent in `components/ViewDirectiveRenderer.tsx`

NoteDirectiveManager method rename:
- `loadNoteLinesForSession(noteId): List<NoteLine>` → `loadNoteForSession(noteId): Note` — returns the whole user-facing Note; caller pulls `.lines` if that's what's needed
- `inlineEditState.ensureSessionsForNotes(notes, loadLines: suspend (String) -> List<NoteLine>)` → callback signature changes to `suspend (String) -> Note`

NoteRepository method renames:
- `saveNoteWithChildren(noteId, trackedLines, ...)` → `saveNote(noteId, trackedLines, ...)` — "with children" is hedging; saving a Note inherently includes its tree
- `saveMultipleNotes(items)` → `saveNotes(items)` — plural is the convention
- `saveNoteWithFullContent(noteId, newContent)` → `saveNoteFromText(noteId, text)` — describes what makes the path distinct (text-only, no tracked lines)
- `loadNoteWithChildren(noteId)` → `loadNote(noteId)`
- `loadNoteLinesAwait(noteId): Result<List<NoteLine>>` → `loadNoteAwait(noteId): Result<Note>` — return shape evolves; callers that want lines pull `.lines`
- `prepareInlineEditTrackedLines(noteId, newContent, ...)` → rename `newContent` parameter to `text`; method name unchanged

SaveResult / SavePlan / SaveContext field renames:
- `SaveResult.createdIds: Map<Int, String>` → `createdBranchIds: Map<Int, String>` (each value is a branch id)
- `SaveResult.postSaveContainedNotes: Map<String, List<String>>` → `postSaveChildren: Map<String, List<String>>`
- `SaveContext.globalSurvivingIds: Set<String>` → `globalSurvivingBranchIds: Set<String>`
- `SavePlan.survivingIds: Set<String>` → `survivingBranchIds: Set<String>`
- `SavePlan.createdIds`, `postSaveContainedNotes`, etc. — same renames as SaveResult

internal field on `InlineEditSession`:
- `localBases: Map<String, List<String>>` (the 3-way merge anchor map) → `childrenBases: Map<String, List<String>>` (matches `NoteBranch.childrenBase`)
- `refreshLocalBase(postSaveContainedNotes)` → `refreshChildrenBase(postSaveChildren)`

### File inventory

Subset of Landing 1's inventory — mainly:
- Data layer: `NoteRepository.kt` / `.ts` for method renames and SaveResult/SavePlan shapes
- Editor: `InlineEditSession.kt` / `.ts`, `NoteDirectiveManager.kt`, `DirectiveResultsState.kt`
- UI: `ime/ViewDirectiveContent.kt`, `components/ViewDirectiveRenderer.tsx`, `DirectiveCallbacksFactory.kt`, `useSaveCoordinator.ts`, `useEditor.ts`, `CurrentNoteScreen.kt`
- Hooks (web): `useActiveEditorSession.ts`, `useSaveCoordinator.ts`, `useInlineEditSession.ts` (if exists)
- Tests touching these surfaces

### Non-mechanical spots

**Spot 1: `loadNoteAwait` return shape evolution**
- The function changes from returning `List<NoteLine>` to returning a `Note` (which contains `.lines`).
- Callers: session init paths, fallback Firestore-bypass path.
- The signature change is mechanical but every caller needs to read `.lines` instead of treating the result as the lines list.
- The `loadNoteLinesFromFirestoreOneShot` helper (introduced in 581c5a1) returns `List<NoteLine>`. After Landing 2, it could return `Note` — but it doesn't have all the surfaced root fields conveniently. **Decision**: keep this helper returning `List<NoteLine>` (private); the public `loadNoteAwait` wraps and exposes a Note.

**Spot 2: `markSaved` behavior is unchanged but the field name underneath changes**
- `session.markSaved()` sets `savedBaseline = editorState.text` (was `originalContent = editorState.text`). Same semantics, new field name.
- Verify no caller was reading the field name through a different path.

**Spot 3: `saveNoteWithFullContent` rename to `saveNoteFromText`**
- This is the legacy content-matching path. Caller is `saveInlineNoteContent` in `NoteDirectiveManager`, which still has its old call site. Trace the rename through.
- The legacy path will probably be deletable after the line-id stability work fully lands — but that's a different scope.

**Spot 4: `containedNotesBase` → `childrenBase` on `NoteBranch`** is in Landing 1, but `localBases` → `childrenBases` on `InlineEditSession` is in Landing 2.
- These are linked: the session captures `containedNotesBase` snapshots; the in-flight 3-way merge anchor is the same data. Names should match across the layers.

### Verification checklist (Landing 2)

- [x] Kotlin compiles, TypeScript type-checks
- [x] Android unit tests pass (2955), web unit tests pass (1920 + 2 skipped)
- [x] Android emulator tests pass (65/65; documented `UndeleteSkipsEarlierBatchFlowTest` IME flake did not fire on this run)
- [x] Web e2e tests pass (11/11)
- [x] `ViewDirectiveInlineSessionCleanFlowTest` still passes (load-bearing)
- [x] `loadNoteAwait` callers all read `.lines` from the returned Note (no callsite treats the result as a list directly)
- [x] `markSaved` callsites are unchanged in behavior — the only change is the field name inside the method body
- [x] No leftover `originalContent`, `syncOriginalContent`, `currentContent`, `editContent`, `saveNoteWithChildren`, `saveMultipleNotes`, `saveNoteWithFullContent`, `loadNoteLinesAwait`, `localBases`, `globalSurvivingIds`, `postSaveContainedNotes`, `createdIds`, `survivingIds` references in non-doc files (the still-present `currentContent` / `originalContent` matches are independent symbols in `PrompterAgent`, `ViewContentTracker`, `DisplayedNoteIdState`, and `useEditor`-local vars — pre-existing and out of scope)

### Commit boundaries

1. InlineEditSession field renames (originalContent → savedBaseline, etc.)
2. NoteRepository method renames (saveNoteWithChildren → saveNote, etc.)
3. SaveResult / SavePlan / SaveContext field renames
4. ViewDirective parameter and consumer renames (editContent → noteText)
5. Update tests
6. Final verification

### Rollback / safety (Landing 2)

Strictly symbol renames — no on-disk format change, no behavioral change. If something goes catastrophically wrong:
- **Pre-merge**: `git reset --hard` before the PR start.
- **Post-merge**: revert the PR. Nothing persisted is affected.

Note: Landing 2 has no Firestore round-trip risk (unlike Landing 1's POJO mapping). The only real risk is the 581c5a1 regression class returning via the editor's session-sync logic — which the load-bearing tests (`InlineEditSessionTest`, `InlineSessionManager.test.ts`, `ViewDirectiveInlineSessionCleanFlowTest`) pin.

---

## What can go wrong

Listed by probability × severity.

**HIGH probability, LOW severity — symbol straggler.** A grep misses a reference. Compiler catches it. Fix and continue.

**MEDIUM probability, MEDIUM severity — incorrect @PropertyName / mapping.** Field annotated wrong; Firestore round-trip fails silently (reads back empty). **Caught by**: emulator round-trip check in the verification list. Pre-merge.

**LOW probability, HIGH severity — POJO compatibility gap missed.** A field is renamed in code without a `@PropertyName` annotation, AND no test exercises that field. New writes lose the field; reads return null. **Caught by**: the data round-trip emulator check + grep for every renamed field having a corresponding annotation. Pre-merge.

**LOW probability, HIGH severity — semantic crossover at a non-mechanical spot.** A spot flagged in "Non-mechanical spots" gets resolved in the wrong direction (e.g., `editContent` → `branch.selfLine` instead of `note.text`). The 581c5a1 regression returns. **Caught by**: the 581c5a1 regression tests (`InlineEditSessionTest`, `InlineSessionManager.test.ts`, `ViewDirectiveInlineSessionCleanFlowTest`). If any of those fails, STOP and review the non-mechanical spot.

**MEDIUM probability, LOW severity — test rename incomplete.** A test still references old symbols, fails to compile. Mechanical fix.

**LOW probability, MEDIUM severity — DSL evaluation broken.** `find(...)` returns wrong type or wrong shape; view directives render incorrectly. **Caught by**: `ViewDirectiveInlineSessionCleanFlowTest` end-to-end, and the DSL test suite. Pre-merge.

## Pre-flight check before starting Landing 2

(Landings 1a and 1b are done. Items below apply to the executor picking up Landing 2.)

- [ ] Branch is clean; main is up to date
- [ ] Firebase emulator is running (`scripts/test-env-up.sh`); will be needed for round-trip check
- [ ] Android emulator is running (or `--with-avd`); will be needed for instrumentation suite
- [ ] You've read [`note-types.md`](../note-types.md) end to end, including the anti-pattern list
- [ ] You've read this doc's executor notes for both [Landing 1a](#what-actually-happened-in-landing-1a-executor-notes) and [Landing 1b](#what-actually-happened-in-landing-1b-executor-notes) — that's 14 documented failure modes between them, and the Landing 1b ones are the more recent.
- [ ] You understand `NoteBranch` (raw, single Firestore doc) vs `Note` (user-facing whole, reconstructed) — if not, re-read the 581c5a1 post-mortem in the relevant `data/CLAUDE.md` files
- [ ] **Use IDE Refactor → Rename, not regex.** This is non-optional. The Landing 1b executor learned this the hard way; don't repeat the lesson.

If the executor is an AI agent: confirm context window has room for ~30 file edits across both platforms (Landing 2 is smaller than 1b — mostly field renames on `InlineEditSession`, repository methods, and `SaveResult`/`SavePlan`). If close to a compaction, do prep reads first, then edits, then verify in a single push.
