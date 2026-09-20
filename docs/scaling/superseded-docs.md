# Overlap with existing docs — reconciliation report

This is a maintenance report, not part of the architecture itself. It records which existing files in `docs/` overlap with or are superseded by the scaling architecture docs in this directory, so the older content can be pruned, reconciled, or relabelled. Each entry says what overlaps and the recommended action. Nothing listed here has been edited.

## `docs/scaling-risks.md` — largest overlap

The architectural entries are now answered by the new docs, and several assume the pre-migration design.

| Entry in `scaling-risks.md` | Now covered by | Action |
| :- | :- | :- |
| NoteStore in-memory mirror — O(M) | `hybrid-tiering.md` (residency `R(t)`, working-set computer) | Remove the architectural entry; the bound is now a designed part of the system, not an open risk. |
| `snapshotChildrenBases(rootId)` — O(M) per call; per-descendant `getBranch` in `planSave` — N+1 | `hybrid-tiering.md` (bounded-local save path: save scoped to the edited tree via an `id → descendantIds` index) | Remove; superseded by the save-path design. |
| Per-line document model — every line is a doc | `substrate.md` (line-per-record on Postgres) | Remove the Firestore-cost framing; the model is retained but its cost profile is now relational, not per-document-read. |
| Firestore reads / writes section | `substrate.md` (PowerSync + Postgres substrate) | Remove once the Phase-0 migration lands. |

The remaining code-path/severity entries (`useEditor.ts` clean-load, `ViewDirectiveRenderer.tsx` `useEffect` re-fires, `loadNoteAwait` fallback, `saveAll` batch chunking) are a present-state bug/tech-debt catalog and are still useful. Recommended: keep those, delete the architectural entries above, and add a pointer from the top of `scaling-risks.md` to `docs/scaling/`.

## `docs/data-model-overview.md` — overlaps `substrate.md`

- *Tree structure*, *cross-references and Mindl* — consistent with the new docs; keep.
- *Persistence and caches*, *Sync Model — Signal Listener and Delta Pull* — superseded by `substrate.md`. The signal-listener + delta-pull sync mechanism is replaced by PowerSync sync over a Postgres source of truth. Reconcile these two sections.

## `docs/line-id-stability-catalog.md` — consistent, cross-link only

Its identity contract aligns with and reinforces the "`branchId` is frozen identity; order is a separate attribute" rule in `order-key-scheme.md`. No conflict. Recommended: add a cross-link between the two.

## Firestore-specific docs — retire or relabel as the migration lands

These describe the current Firestore-backed implementation. They are not contradicted while the product still runs on Firestore, but they become historical once Phase 0 migrates to Postgres:

- `docs/firestore-efficiency.md`
- `docs/firestore-followups.md`
- `docs/firestore-billing-deploy.md`
- `docs/firestore-account-stats.md`
- Firestore-assuming parts of `docs/cold-start-snapshots.md` and `docs/live-cross-platform-sync.md`

Recommended: leave in place until the migration, then retire or move to a historical/archive location.

## Summary of recommended actions

- **Prune** the architectural entries and Firestore section from `scaling-risks.md`; keep its code-path catalog; add a pointer to `docs/scaling/`.
- **Reconcile** the *Persistence and caches* and *Sync Model* sections of `data-model-overview.md` with `substrate.md`.
- **Cross-link** `line-id-stability-catalog.md` and `order-key-scheme.md`.
- **Retire on migration** the Firestore-specific docs.
