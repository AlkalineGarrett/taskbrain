# Sync-brittleness work queue (2026-12-06 audit)

Places where data had to be kept in sync with logic (or other data) by hand, and the structural fix that makes the synchronized change automatic. Worked top to bottom; each bug gets a failing test first. Status is updated as items land.

| # | Item | Kind | Status |
|---|---|---|---|
| 1 | Cursor moves wipe merge history (`branchIdContentLengths`), so a later split loses a doc id | bug, both | done: merge history is cleared only when the text changes |
| 2 | Selection is stored as global offsets; a save-time reorder makes it cover other text. One `permuteLines` primitive owns reordering (objects, selection remap, atomic swap, notify) | bug + structure, both | done: `EditorState.permuteLines` (save sort + band reorder) and `preservingSelection` around `prepareForSave` |
| 3 | Directive error classification differs by platform (case, rules, fallback) | bug, Android | done: Android matches web (case-insensitive, same rules); shared corpus `dsl-conformance/error-classification.json` |
| 4 | `.created` / `.modified` are UTC on web, local on Android | bug, web | done: one `localDateTimeIso` formatter for all instants entering the DSL |
| 5 | Moves rebuild line objects (B2 shape): route through `permuteLines` | structure, both | done: moves go through `permuteLines` (web rebuilt objects; Android swapped non-atomically). Undo restore still rebuilds objects by design (snapshot content) |
| 6 | React handlers close over `LineState`; resolve the line by id when they fire | structure, web | done: EditorLine and useEditorLineKeyboard handlers capture id/text values; native-nav cursor sync resolves the line by id and moves only the cursor |
| 7 | Live band reorder vs reload/baseline/panic-save: Android `applyBandDisplayOrder` bypasses notify/atomic swap; main reload compares in order | structure, both | done: reorder applied by line id (skipped if lines changed; atomic via `permuteLines`); Android panic-save guard and main reload compare in band order (`sameInBandOrderBy`). Remaining larger option: keep `lines` in stored order and render a derived display order |
| 8 | Save bookkeeping: `markSaved` reads live state after the await; embedded reload bypasses `reloadFrom` (Android) | bug, both | done: `EditSession.beginSave()` captures the saved state before the await and `markSaved(snapshot)` records only that (both platforms; web had the same bug for structural edits). Android embedded reloads go through `reloadFrom` (web already did); this part is structural, not reproduced by a test (composable `LaunchedEffect`) |
| 9 | Task attribute keys listed in ~7 places per platform; unchanged-line skip ignores `attrs` | structure + latent bug, both | done: one `TASK_ATTRIBUTES` / `TaskAttribute` table per platform (key, `TaskAttrs` field, `perOccurrence`) drives recognition, extraction, the `attrs` bag, display validation and occurrence advancement; coverage enforced (web compile check, Android test). The unchanged-doc skip compares stored `attrs` with the derived bag |
| 10 | Firestore cycle-break writes `null` on web, deletes the field on Android | drift | done: both write explicit `null` (the shape roots are created with; a deleted field doesn't match `== null` queries); first tests of the cycle break on both platforms |
| 11 | Occurrence (line history) serialization written in 4 places | structure, both | done: one codec per platform (`occurrenceRef` / `occurrenceToDoc` / `occurrenceFromDoc`; Android `LineHistoryRepository.occurrenceRef` / `toDoc` / `fromDoc`) used by the save batch and `readPage`. The save batch wrote explicit nulls while `append` omitted them; now one shape (nulls omitted). The unused `append` was removed; the repository only reads |
| 12 | Line glyph detection has several definitions | structure, both | |
| 13 | Production security rules untested | enforcement | |
| 14 | Usage recording is manual (~160 calls) | enforcement | |
| 15 | Web strings vs Android strings mapped by comment only | drift | |
