# Echo Suppression Scaling History

### Historical `isOurEcho` timestamp concern — retired

Delta application compares `updatedAt`; do not optimize or reintroduce the removed echo path.

---

## Listener / coordination

### `awaitNoteLoaded` — per-call listener fan-out — O(K) listeners
- **Path:** Web: `subscribeChangedNoteIds(...)` per call. Android:
  `changedNoteIds.first { ... }` per call (each creates its own
  `SharedFlow` collector).
- **Cost:** With K parallel `awaitNoteLoaded` calls (e.g. on a view
  directive returning K notes), every Firestore snapshot dispatches K
  callbacks/collectors. Net: O(K × snapshots).
- **Severity:** **Medium** for K ≤ 100; degrades non-linearly thereafter.
  Android `changedNoteIds` has `extraBufferCapacity=1, DROP_OLDEST` —
  bursty snapshots can drop emissions before just-registered collectors
  dispatch, leading to spurious 1500ms timeouts → Firestore one-shot
  fallback.
- **Fix sketch:** central waiter index on NoteStore, e.g.
  `Map<noteId, List<resolver>>`. Listener loop drains the relevant entry
  on every emission. One pass over the changed set, per snapshot.

### `awaitPendingSave` per `loadNoteAwait` call
- **Path:** Each `awaitNoteLoaded` first awaits any pending save for the
  same id. With K parallel awaits during view-directive load, K serialized
  awaits on the cut-paste mutex.
- **Cost:** Bounded by save throughput; mostly a no-op if no save is in
  flight.
- **Severity:** **Low.** Saves are infrequent enough that this is
  unobservable in practice.

### `viewSessions` snapshot writes — coalesced (was O(N))
- **Path:** Android `InlineEditState.viewSessions` — `mutableStateMapOf`.
  Each `viewSessions[id] = session` triggers a Compose snapshot write.
- **Status:** **Mitigated.** `ensureSessionsForNotes` now wraps all writes
  in `Snapshot.withMutableSnapshot { ... }` so K notes publish as one
  recomposition. Web's plain `Map` doesn't have this issue (re-render is
  driven by an explicit `setReadyTick`).

---
