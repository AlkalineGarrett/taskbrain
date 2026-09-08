# Flatten guard

A live, user-facing guard against a recurring, non-deterministic corruption: a note
whose whole tree collapses to the top level (every line reparented to the root, all
nesting lost). We can't yet root-cause it, so we **detect it at the boundaries,
refuse to persist it, record a thorough diagnostic, and prompt the user**. Successor
to the deleted content-drop guard (`ContentGuardFailureStore`, commits `e811b6c` /
`bdc67b6`) — same store/counter/admin shape, but always-on (not debug-gated) and
triggered by the flatten predicate below.

Mirror both platforms: `app/.../data/FlattenGuard.kt` ↔ `web/src/data/flattenGuard.ts`.

## Trigger predicate

A "parent" is any line that has ≥ 1 child — i.e. any branchId referenced as some
line's normalized parent. **The root line (index 0) counts** — it is the note's first
content line (`reconstructNoteLines` seeds `lines[0]`), and it has children. Fire when:

```
distinctParents(before) ≥ 2  AND  distinctParents(after) ≤ 1
```

i.e. the note had real nesting (root + ≥1 deeper parent) and is now flat. Parents are
normalized exactly as `NoteLine.structuralSignature` (`parentBranchId ?? parentIndex`
resolution), since the save payload uses `parentIndex` while reconstruction uses
`parentBranchId`.

- **Chain fires:** `parent → child → grandchild` (only 3 lines) → parents
  `[null, parent, child]` → `{parent, child}` = 2. Both `parent` and `child` have a
  child.
- **Minimal doesn't:** `[parent, child]` (no grandchild) → `{parent}` = 1 (already
  flat).
- Do **not** implement as "≥2 top-level lines with children" (misses the depth chain)
  and do **not** subtract the root (also misses the chain).

## Three detection contexts

| context | where | dialog options |
| --- | --- | --- |
| `SAVE` | `NoteRepository.planSave` — compares the edit session's `childrenBases` (pre-edit baseline) against the FINAL `postSaveChildren` (post-merge, so a legit partial/concurrent-merge save isn't a false positive). Records + throws `FlattenGuardAbortException`, so the flat structure never reaches Firestore. | Save anyway · Close without save · Cancel |
| `EDIT_OP` | `EditorState.reassignParentsFromDepths` (the choke point for indent/unindent/paste) fires `onParentsReassigned(before, after)` — caught before any save. Wired for the main editor and every embedded session. `initFromNoteLines` sets parents directly, so note loads don't false-fire. | Keep editing · Close without save |
| `LOAD` | the `changedNoteIds` reaction compares each changed note's fresh reconstruction against a per-note last-seen parent count (first sight has no baseline). Records for all; prompts only for the current note. | Keep editing · Close without save |

## Save-anyway, and the optimistic-revert subtlety

"Save anyway" re-runs the same save with `bypassFlattenGuard = true` (threaded
`saveNote`/`saveNotes`/`planSave`). Because `saveAll` pushes the editor's lines into
`NoteStore` **optimistically before** `planSave` runs the guard, a SAVE abort must
`NoteStore.revertOptimisticLines(...)` (re-derive from the authoritative raw branch
tree, which the blocked save never wrote) and reset the stuck "Saving…" status —
otherwise local state shows flat even though Firestore is still nested. "Close without
save" additionally reloads the editor from that reverted state so the navigate-away
panic save is a no-op.

## One dialog, and "accept"

A single flatten action is detected at up to three points (live op, the save it
triggers, the echo). To avoid stacking dialogs:
- the prompt **dedupes by note** (one dialog while one is showing for that note), and
- the store **dedupes by note within a 5s window** into one record + occurrence count.

Dismissing the dialog with anything but **Close without save** (Keep editing / Cancel /
Save anyway) **accepts** the flatten: `FlattenGuard.acceptFlatten(noteId)`. While a note
is accepted the guard skips it entirely — no dialog, and `planSave` persists it — until
the note is re-nested (a reassign back to ≥2 parents clears it) or the editor leaves it.
This is the "if they clicked Keep editing, they're OK with the content" contract.

## Diagnostics, counter, admin

- `FlattenGuardStore` (`app/.../data/FlattenGuardStore.kt` / `web/src/data/FlattenGuardStore.ts`):
  local persistence (SharedPreferences / localStorage), `{id, timestamp, noteId,
  context, summary, detail, occurrences, lastSeen}`, bounded 200, observable `count`.
- **Forensic `detail`** — the load-bearing capture (must be enough to root-cause the
  bug). Per context:
  - **SAVE**: `childrenBases`, prior reconstructed lines, `linesToSave` (index,
    branchId, **`parentIndex` AND `parentBranchId`** — to catch a null-pointer→tab
    fallback, the documented flatten mechanism), `postSaveChildren`, and the
    `existingDescendants` / `surviving` / `toDelete` id-sets + `pointerParentIndices`.
  - **EDIT_OP**: per-line index, branchId, content, and parent **before → after** (which
    line lost its parent, to what) + the op's stack trace.
  - **LOAD**: the retained prior line dump + the now-flat reconstruction.
  Line dumps go through `FlattenGuard.dumpNoteLines`; the detail always appends the stack.
- **Status-bar counter:** amber `F{n}` badge, hidden at zero, all builds
  (`FlattenGuardCounter`).
- **Admin viewer:** "Flatten failures (N)" → copy / clear (`AdminScreen`).

## Key files

- Predicate + detection: `data/FlattenGuard.kt` / `data/flattenGuard.ts` (unit-pinned
  in `FlattenGuardTest.kt` / `flattenGuard.test.ts`).
- Save hook + revert: `data/NoteRepository.kt`(`planSave`) + `data/NoteStore.kt`
  (`revertOptimisticLines`); web mirrors.
- Prompt + dialog: `CurrentNoteViewModel` (`FlattenGuardPrompt`) + `FlattenGuardDialog.kt`;
  web `flattenGuardPrompt.ts` + `components/FlattenGuardDialog.tsx`.
- Live-op hook: `EditorState.onParentsReassigned`.

## Open observations

- **Recurring daily-note `ygUxSX2EsSuI6vN6GUjv` (watch, opened 2026-09-08).** This note has
  flattened before. The guard's forensic `detail` capture is now in place, so the next time
  it fires on this note we should have enough to root-cause the non-deterministic collapse
  (parent → child → grandchild → all-at-root). Action: when the `F{n}` counter increments on
  this note, copy the record from the Admin viewer and root-cause from the `detail` dump
  (esp. the SAVE-context `parentIndex` vs `parentBranchId` — the documented null-pointer→tab
  fallback is the prime suspect). Until then the guard is protective (aborts + records), not
  yet diagnostic-of-cause.
