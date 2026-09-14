# Work order — sticky band collapse settings (per-device side store)

**Status:** implemented on web and Android (2026-09-14); the developer approved retaining read-only legacy fields until all applicable note contexts have been seeded (§6). Manual UI/Firestore verification remains to run. Supersedes the note-level `showCompleted` behavior and transient reveal from the visibility-bands work order.

Implementation: [band collapse settings](band-collapse-settings.md). Manual cases: [band-collapse verification](band-collapse-manual-verification.md). The requirements below retain the pre-change symbols for traceability; their runtime replacements are implemented.

Validation (2026-09-14): web production build passed; full web suite passed 2,468 tests with one skipped, followed by nine passing store/ancestry tests after the final store changes. Full Android Kotlin/Compose source compilation and 85 selected JVM tests passed using the cached compiler and AGP mockable Android jar. Manual UI and live Firestore checks have not been run.

**Vocabulary:** **expanded / collapsed** is the *band* state (FUTURE / HIDDEN / COMPLETED summaries).
Reserve **hidden / dimmed** for the *line* attention state (`.prominence`, `.start`). Do not reuse
"show"/"hide" for bands — that was the naming collision this fixes. Rename the code seams accordingly.

**Parity:** land Kotlin + TS together (`docs/cross-platform-parity.md`). Every new read/write calls
`firestoreUsage.recordRead` / `recordWrite` (`docs/firestore-efficiency.md`).

---

## 1. What this replaces

- **Note-level `showCompleted`** — a single boolean on the root branch (`Note.showCompleted` / `NoteBranch.showCompleted`, written by `NoteRepository.updateShowCompleted`, read by the view renderer for embeds). One flag, note-global, synced in the content doc. It propagates to embeds as a single boolean via `ParentShowCompletedContext` (web) / `LocalParentShowCompleted` (Android) — the top-level note's flag overrides each embed's own (verified; exact symbols in §4).
- **Transient reveal** — `TaskRevealState` (`web/src/editor/TaskRevealState.ts` / `app/.../ui/currentnote/TaskRevealState.kt`) and its `revealScheduled` / `hideScheduled` / hold-set plumbing in `useTaskAttentionDisplay`. A tap-to-peek that reset on save/reopen.

Both go away. Collapse becomes **sticky, granular (per band, per parent), off-text, and stored in a per-device side store keyed by viewing context.**

---

## 2. Target model

- **Sticky, not transient.** A band's expanded/collapsed state persists until the user toggles it. No reset on save/reopen.
- **Granular + inherited (the cascade from the bands work).** A setting lives on a *parent* (which has at most one of each band among its children) and is the **default for everything beneath it** until a deeper parent overrides — resolved by walking up to the nearest ancestor with an explicit setting for that band type, else the context default, else the built-in default (HIDDEN `collapsed`; FUTURE/COMPLETED `expanded`). Only FUTURE / HIDDEN / COMPLETED are collapsible; ACTIVE never is.
- **Off the text.** This is view state, not content — never a directive, never in `selfLine`, never an undo entry, no directive-chip noise. It also must **not** live on the branch content doc (see §3 rationale).

---

## 3. The store

A dedicated per-user/per-device side store, **keyed by four dimensions**:

```
(uid, deviceId, contextNoteId, branchId | DEFAULT)  →  { future?, hidden?, completed?: 'collapsed' | 'expanded' }
```

Value shape mirrors the per-branch key→value bag (`NoteBranch.attrs`) in *form*, but it is **user-set display state**, not content-derived, and it is scoped by device + context.

- **Why not on the branch doc:** on a shared note, every viewer's every device would be writing view state into content documents they don't own — permission surface, write contention, unbounded per-(user,device) growth, and you'd load everyone's prefs to render your own. It belongs in the viewer's own space.
- **Suggested layout:** `users/{uid}/displaySettings/{deviceId}` document (or subcollection) holding `{ [contextNoteId]: { [branchId | "_defaults"]: {future,hidden,completed} } }`. New files: `web/src/data/DisplaySettingsStore.ts`, `app/.../data/DisplaySettingsStore.kt`. Load the open note's context slice on note open; write on toggle; optimistic-local then sync.
- **Retention — never reap orphans.** An entry keyed to a branch/embed that is no longer present in `contextNoteId` is **kept, not deleted** — the branch or embedded note may be moved/embedded back later, and its setting should reapply. Resolution simply ignores entries whose branchId isn't in the current render. **Do not** add cleanup that removes settings when a branch/embed disappears from its holder. Consequence to accept: the store grows monotonically for churned/deleted branches (entries are tiny and sparse, so this is fine). If accumulation ever becomes a real cost, a bounded/opt-in prune can be added later — but it is explicitly *not* default behavior.

### Device seam (deferred, but keyed in now)
`deviceId` is a real key dimension **now**, with a constant value:

- Define `DEFAULT_DEVICE = "default"` and a `currentDeviceId()` that returns it. All reads/writes go through `currentDeviceId()`.
- **Build the fallback resolution now:** look up `(uid, currentDeviceId(), …)`, else fall back to `(uid, DEFAULT_DEVICE, …)`. Today it's a no-op (only `"default"` exists) — but building it now makes turning on real per-device settings **purely additive**: implement device-UUID generation/persistence + return it from `currentDeviceId()`, and existing data is untouched (the `"default"` bucket becomes the cross-device **baseline**; per-device entries become **overrides**).
- **Do not** implement device identity, UUIDs, registration, or a device list in this work order. `"default"` = "all this user's devices," giving **per-user behavior today** (your view syncs across your own devices; isolated across users → sharing-ready).
- The unified-schedule **Phase 9 device registry** will need real device identity (type/token/escalation dedup); define `currentDeviceId()` so Phase 9 can extend the same id, but pull none of that complexity forward here.

---

## 4. Context dimension — the embed nuance (must retain)

Collapse is **contextual**: the same branch can be collapsed inside note N's view yet expanded when opened directly. This is why `contextNoteId` is in the key.

- **`contextNoteId` = the top-level open note.** Everything you collapse while viewing N is stored under `(…, N, …)`.
- **Resolution runs over the rendered tree of the open note, crossing embed boundaries.** When N embeds a view of A, A's lines are, in the render, descendants of the view node; walking up from an embedded A-line goes `A-line → A's parents → A's root → [view node in N] → N's root`, and **every lookup uses N's context**. Consequences (both required behaviors):
  - N's context default flows into the embed automatically → **the container governs its embeds** (retains today's "N's `showCompleted` applies to all embedded notes"), now as a cascade result, not a special case.
  - An override made inside the embed is keyed `(…, N, A-branchId)` → invisible when you open A directly (context = A, a different bucket). Independent states, as required.
- **Nested views** (N→A→B): context is the **top-level** open note (N governs B too), matching current behavior. If per-immediate-container scoping is ever wanted, that's a different resolution — out of scope here.
### Verified current behavior + exact reroute (traced — no need to re-trace)

The top-level open note's `showCompleted` **already** governs all embeds at any nesting depth, overriding each embedded note's own flag; a standalone-opened note uses its own. It's threaded as a single boolean down an existing context channel — which is precisely the context dimension we want, so **reuse this channel, don't invent one.**

- **Web** — provided once at `NoteEditorScreen.tsx:523` (`<ParentShowCompletedContext.Provider value={showCompleted}>`; channel declared in `web/src/editor/ParentShowCompletedContext.ts`). Consumed in `ViewDirectiveRenderer.tsx:382` and `:482` as `parentShowCompleted ?? note.showCompleted ?? true`. `ViewDirectiveRenderer` does **not** re-provide, so nested embeds read the top-level value.
- **Android** — provided once at `HangingIndentEditor.kt:329` (`CompositionLocalProvider(LocalParentShowCompleted provides showCompleted)`; declared `InlineEditSession.kt:199`). Consumed at `InlineNoteEditor.kt:273` (`LocalParentShowCompleted.current`, used at `:293`/`:309`) as `parentShowCompleted ?? …`. `InlineNoteEditor` does **not** re-provide either.

**Reroute:**
1. Change the channel payload from the boolean to the **top-level `contextNoteId`** (rename `ParentShowCompletedContext` → `DisplayContext`; `LocalParentShowCompleted` → `LocalDisplayContext`). Provide it at the same two top-level sites, carrying the open note's id — its **own** id when standalone.
2. At the consumer sites and the completed-hidden computations they feed — web `useCompletedLineDisplay.ts` / `useTaskAttentionDisplay.ts` and `ViewDirectiveRenderer.tsx:382/482`; Android `DirectiveResultsState.kt:119`, `HangingIndentEditor.kt:178/391`, `InlineNoteEditor.kt:293/309` — replace `parentShowCompleted ?? note.showCompleted` with a **band-collapse lookup in `DisplaySettingsStore` scoped to `contextNoteId`** (cascade per §2/§4). The `note.showCompleted` fallback disappears: standalone resolves against `(…, thisNoteId, …)`, seeded by migration (§6).

---

## 5. UI

- Collapsed band summary: a **caret/chevron icon at the end of the summary row** expands it (remove the inline "Show" text). `CompletedPlaceholderRow` (`.tsx` / `.kt`) is the row to change.
- Expanded band: the **same caret (rotated) at the right edge of the first line** collapses it — expand and collapse must be equally discoverable. Do not render an expanded summary/header row. Remove the old "Hide" affordance/text.
- No other layout change; the band placement/sort (`sortCompletedToBottomIndexed`, per-band placeholders in `computeDisplayItemsFromHidden`) stays as shipped.

---

## 6. Migration

- On first open under the new model, seed `(uid, "default", noteId, "_defaults").completed` from the legacy `Note.showCompleted` (so a note the user had set to hide-completed stays that way per user). Until seeded, **read the old `showCompleted` as the completed-band default fallback**.
- **Approved plan (2026-09-14):** retain the legacy fields as read-only migration inputs until all applicable note contexts have been seeded, preserving unopened notes’ completed preferences. The `updateShowCompleted` writer has been removed. Verify complete seeding before retiring the fields; track that follow-up in [backlog #28](refactoring-backlog.md).

---

## 7. Writes, undo, efficiency

- A toggle writes the side store only — **no note-text mutation, no undo entry, no directive**. It is view state.
- Optimistic local reflect (like `updateShowCompleted`'s optimistic path today) so embeds/peers don't lag the toggle; sync via the store's own channel. Account every read/write in `firestoreUsage`.
- Concurrency today: all of a user's devices write `"default"` (last-write-wins per band field). When per-device lands, each device writes its own bucket — no contention.

---

## 8. Tests (both platforms)

- Cascade resolution: nearest-ancestor-with-explicit-setting wins; context default; built-in defaults (HIDDEN collapsed, FUTURE/COMPLETED expanded); per-band-type independence.
- Context isolation: an override set in context N does not affect direct view (context A) of the same branch; N's default governs the embed.
- Device fallback: a `(uid, realDevice, …)` miss falls back to `(uid, "default", …)` (assert the seam works with a synthetic non-default id, even though production only writes `"default"`).
- Migration: legacy `showCompleted=false` → collapsed completed band under `"default"` after seed.
- Retention: a setting survives its branch/embed leaving `contextNoteId` and reapplies when it returns; render ignores dormant (not-currently-present) entries and never deletes them.
- Removal regressions: `TaskRevealState` gone; no transient-reveal behavior remains.

## 9. Out of scope
Real device identity / UUIDs / device registry (Phase 9). Per-immediate-container (vs top-level) embed scoping. The band model, sort, glyphs, and recurrence behavior from the prior (completed) work order are unchanged.
