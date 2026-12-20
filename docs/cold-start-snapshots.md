# Cold-start snapshots (Android)

## The problem

`NoteStore` eagerly reads the **entire** notes collection out of Firestore's
on-disk (SQLite) cache at launch — `DeltaPullEngine.hydrateFromCache` calls
`get(Source.CACHE)` with no filter. For a ~4,300-doc account that measures
**~1.4–3s**, and it grows linearly with note count. Worse, Firestore's SDK
serializes every operation on a **single AsyncQueue worker thread**, so the
hydrate *monopolizes* that worker while it runs. Consequences proven by
on-device timing:

- A targeted `Source.CACHE` read of a single note doc — normally ~5ms — measured
  **1,607ms** on cold start because it queued *behind* the hydrate.
- So **no Firestore read, however small, can beat the hydrate.** The editor
  (which loads via `loadNoteFullyAwait`, gated on `NoteStore.ensureLoaded()`)
  painted blank for the whole hydrate.

This is a Firebase-documented anti-pattern ("query the whole collection at
startup to warm the cache"), but it's forced here: the DSL's `find()`/`view`
run arbitrary client-side `where { lambda }` filters that can't be pushed
server-side or paginated. So the whole-collection load stays; we decouple *first
paint* from it instead.

## The design

Persist, to local disk, everything needed to repaint a note's editor view —
independent of Firestore. `NoteSnapshotStore` writes one JSON file per note under
`<filesDir>/note_snapshots/<uid>/<noteId>.json`, holding:

- the main note's `NoteLine[]` (content **+ branchIds** — identity-safe, the
  same shape the editor loads; never synthesized from text);
- the computed directive results (keyed by directive hash), **including the
  `{view}` result** — a serialized `ViewVal` carrying every embedded note's
  rendered content, so the embedded view paints too;
- the ids of every embedded note (for invalidation).
- the note context's band-collapse settings (`DisplaySettingsStore` slices, by device);
- the newest occurrence of each recurring line (`LineHistoryRepository`), which the
  completed-occurrence rows render.

**Rule: anything the first paint reads from Firestore belongs in the snapshot.** Every
Firestore read queues behind the hydrate, so a section missing here paints wrong (or not at
all) for the length of the hydrate — seconds on a slow phone — and then visibly corrects.
Collapse settings and occurrence history were added after the snapshot and were missing from
it until 2026-12-20 (bands expanded, completed rows absent until the hydrate). When adding UI
state that comes from Firestore, add it here: a field on `NoteSnapshot`, written only from
authoritative data (never a pre-hydrate guess — `DisplaySettingsStore.authoritativeSlices`
returns null until the server has answered), primed on Path 0, and patched
(`NoteSnapshotStore.patch`) when it changes without a note save.

Reading a snapshot is plain file IO on no shared worker, so first paint drops
from ~1.4s to tens of ms. Measured: the snapshot serve fires *before the hydrate
fetch even starts*.

### Load path (`CurrentNoteViewModel.loadContent`, "Path 0")

On cold start (`!NoteStore.isLoaded()`), for a **non-dirty** snapshot: prime the
directive bootstrap, `applyNoteContent` from the snapshot lines, return. The
view paints via `NoteDirectiveManager` bootstrap (below); the main note
reconciles via `reconcileMainNoteAfterHydrate`.

### Bootstrap (`NoteDirectiveManager`)

`computeDirectiveResults` runs at render time and normally returns nothing for a
`{view}` when the store isn't loaded (`find()` needs the full note list). The
bootstrap map (`primeBootstrapResults`) lets it return the **persisted** view
result while `notes == null`, so the embedded view paints. Once the store
hydrates, the real execution path takes over and the bootstrap is ignored.

### Write path

`persistSnapshotIfLoaded` runs after every load (`loadDirectiveResults`) and
every save (`onSaveCompleted`), but **only once `NoteStore.isLoaded()`** — so a
snapshot always holds real, reconciled results, never bootstrap placeholders.
Bounded by an LRU (`MAX_SNAPSHOTS_PER_USER = 16`, > the 10-tab cap, so every open
tab keeps a snapshot). This makes cold start invisible across the whole open-tab
set, not just the front tab.

## The load-bearing invariant

**A snapshot is a NON-AUTHORITATIVE bootstrap cache. The background hydrate is
always the authority and always reconciles.**

Hold this and the design lasts; break it (let the snapshot become a shadow
source of truth with bespoke invalidation) and it rots. It's what keeps
invalidation tractable: perfect local invalidation of a *view* snapshot is
impossible (a note created elsewhere could change what `find()` matches, and the
snapshot can't know without the full store) — but we don't need it, because:

- **View reconcile:** `applyNoteContent` → `loadDirectiveResults` re-executes
  directives against the hydrated store and bumps the directive generation, so
  the view corrects within the same ~1.4s hydrate the app already pays.
- **Main-note reconcile:** `reconcileMainNoteAfterHydrate` loads the
  authoritative note post-hydrate and re-applies **only** if the user hasn't
  edited (`dirty`/`saving` guard) and the content actually differs — otherwise
  it just adopts refreshed branchIds. This catches remote edits made while the
  app was closed (which the live invalidation below can't see).
- **Live invalidation (belt to reconcile's suspenders):** while the app is open, a
  `NoteStore.changedNoteIds` change to the *open* note (or a note its view embeds)
  rewrites that note's snapshot from the store (`persistSnapshotIfLoaded`); any other
  snapshot whose main or embedded note changed is marked dirty (`invalidateContaining`,
  which skips the open note), and Path 0 distrusts dirty snapshots. The open note is
  never dirtied: `changedNoteIds` can't tell our own save's echo from a remote change,
  and dirtying on our own echo sent every edit-save-restart down the slow path
  (spinner) until 2026-12-20 (`SaveKeepsSnapshotCleanFlowTest`).

## Honest limits

- This **hides** the O(collection) hydrate from first paint; it doesn't kill it.
  The hydrate still runs every cold start and still holds the worker for its
  (growing) duration. The **first tab switch to an un-cached note each session
  still waits the full hydrate**, and Firestore ops during that window are
  delayed. Perceived cold-start latency is now O(open-tab working set) ≈
  constant; the background cost keeps scaling with total notes.
- Brief staleness is possible (a snapshot shows last-known-good for the ~1.4s
  until reconcile). Strictly better than a blank editor, and self-correcting.

## The tab bar (same problem, same shape)

The recent-tabs row is fed by a Firestore snapshot listener on
`users/{uid}/openTabs` (`RecentTabsRepository`). On cold start that listener's
first delivery is *also* queued behind the hydrate on the SDK worker, so the bar
shows only a placeholder "New Note" tab (no others, and the current tab's real
title missing) until it lands. `RecentTabsLocalCache` mirrors the tab list
(id + display text, in order) to `<filesDir>/recent_tabs/<uid>.json`;
`ensureListenerAttached` seeds `_cachedTabs` from it *before* attaching the
listener (without completing `loadDeferred`, so mutation paths still await real
Firestore data — only the reactive bar observers see the seed). The listener
overwrites and re-saves on first delivery. `refreshDisplayTexts` already keeps
the persisted title when `NoteStore.getNote` is null (cold start), so a restored
title isn't blanked back to a placeholder.

## Cross-platform

Web is **not** ported. The single-worker contention is a Firestore-Android-SDK
characteristic; web uses IndexedDB persistence with different cold-start
behavior. Porting needs its own investigation of whether the problem even
manifests there — do not assume parity.

## Files

- `data/NoteSnapshotStore.kt` (+ `NoteSnapshot`) — the disk cache.
- `ui/currentnote/NoteDirectiveManager.kt` — `bootstrapResults` /
  `primeBootstrapResults` + the `notes == null` branch of
  `computeDirectiveResults`.
- `ui/currentnote/CurrentNoteViewModel.kt` — Path 0, `persistSnapshotIfLoaded`,
  `reconcileMainNoteAfterHydrate`, `changedNoteIds` invalidation, `LAST_UID_KEY`.
- `data/RecentTabsLocalCache.kt` — the tab-bar disk mirror.
- `data/RecentTabsRepository.kt` — seed on attach + save on listener delivery.
- `TaskBrainApplication.kt` — `NoteSnapshotStore.attach` + `RecentTabsLocalCache.attach`.
- `MainActivity.kt` — `clearUser` / `clear` on sign-out.
- Tests: `NoteSnapshotStoreTest`, `NoteDirectiveManagerBootstrapTest`,
  `RecentTabsLocalCacheTest`.
