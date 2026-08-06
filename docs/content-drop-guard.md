# Content-drop guard + failure diagnostics

The **content-drop guard** is a save-time hard block in `NoteRepository.planSave` (both platforms) that refuses a save which would soft-delete more than half of a note's declared children. It exists because a class of editor-state bugs (lost line ids, partial reconstruction, snapshot/sync races) can make the save planner see every existing line as "new" and schedule all real descendants for deletion. The guard turns that silent data loss into a loud, recoverable abort.

> The guard is now **cross-platform**. The historical `save-robustness-architecture.md` (dated 2026-04-09) still says "web has NO content drop guard" — that gap was closed; ignore that claim.

## The guard

- **Where:** `NoteRepository.planSave` — web `NoteRepository.ts`, Android `NoteRepository.kt`.
- **Condition:** `realContainedNotes.size >= 3 && directToDelete.size > realContainedNotes.size / 2`, where
  - `realContainedNotes` = the note's declared `children` intersected with live descendants (orphan `children` refs are excluded — the auto-fix reconstruction routinely drops them, and counting them would falsely trip the guard).
  - `directToDelete` = `realContainedNotes` intersected with the save's actual `toDelete` set. Using `children − survivors` instead over-counts: a child parked in the cut buffer (`pendingCuts`) or preserved as a concurrent subtree is not a survivor but is *not* being deleted. This distinction is the fix from commit `9136853` — cutting a majority of a note's children (a legitimate move pending paste) was hard-blocking every autosave of the source note.
- **On trip:** builds `buildContentDropDiagnostics(...)`, logs it (`Log.e` / `console.error`), records it to the failure store (debug only — see below), then throws `ContentDropAbortException` (Android) / `ContentDropAbortError` (web). The batch is aborted atomically — nothing commits. The user sees the error (Android `ErrorDialog`; web `saveError` banner) and the note content stays safe for a re-save.

## Persistent failure diagnostics (`ContentGuardFailureStore`)

The guard's diagnostics historically went only to logcat / the devtools console, which rotate out before the device can be inspected — a guard trip encountered away from a computer was gone by the time one was reached. `ContentGuardFailureStore` persists each trip so it survives app restarts and is readable an indefinite amount of time later.

- **Files (cross-platform mirror — keep record model + clipboard format in sync):**
  - Store: `web/src/data/ContentGuardFailureStore.ts` (localStorage) / `app/.../data/ContentGuardFailureStore.kt` (SharedPreferences).
  - Status badge: `web/src/components/ContentGuardFailureCounter.tsx` / `app/.../components/ContentGuardFailureCounter.kt` — left of the structural-mismatch badge in the command/status bar. **Amber** when non-zero (the mismatch badge is red, so the two are distinguishable).
  - Read/copy: Admin → **Guard failures** (`web/src/screens/AdminScreen.tsx` / `app/.../ui/admin/AdminScreen.kt`) — full detail with a Copy-all button and Clear.
  - Init: Android `TaskBrainApplication.onCreate` `attach`es the store on `BuildConfig.DEBUG`; web loads lazily from localStorage.
  - Tests: `web/src/__tests__/data/ContentGuardFailureStore.test.ts` / `app/.../data/ContentGuardFailureStoreTest.kt`.
- **Debug-only.** The guard runs in every build; only this diagnostic capture is gated (`BuildConfig.DEBUG` / `import.meta.env.DEV`), at the `planSave` call site. Mirrors the Phase-6 `StructuralMismatchStore` gating.
- **One record per occurrence.** Unlike `StructuralMismatchStore` (which dedups by signature with an occurrence count), each guard trip is a distinct, timestamped record — these are rare events worth inspecting individually. Bounded to 200 records; oldest dropped first.
- **Record shape:** `{ id, timestamp, noteId, summary, detail }`. `summary` is the one-line human description (`would delete X of Y child notes (saving Z lines)`); `detail` is the full `buildContentDropDiagnostics` output. Note: `detail` includes ~60-char per-line content previews, so note snippets sit in on-device storage until Cleared.

## Related

- Root cause of most trips is line-id loss — see `docs/line-id-stability-catalog.md`.
- Running the Android unit tests that cover the guard requires **JDK 21** (compileSdk 36 `removeLast` ABI) — `NoteRepositoryTest` fails on JDK 17.

(A sibling diagnostic store, `StructuralMismatchStore`, once recorded structural-parent drift during the Phase-6 flip; it was temporary scaffolding and was removed when the flip completed — see `docs/archive/hierarchical-storage.md`.)
