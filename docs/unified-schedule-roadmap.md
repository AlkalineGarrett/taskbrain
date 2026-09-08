# Unified schedule — implementation roadmap

> **Status: Plan (2026-08-24), not started.** The ground-up build order for the design in `docs/unified-schedule.md` (read that first for the *what* and *why* — this doc is only the *order*). Refines the coarse "Staging" section there into independently-landable phases, ordered **least-disruptive-first**: pure primitives that touch nothing existing come first, the working alarm stack is rerooted only after the model is validated and proven on a lower-stakes consumer, and the new server component comes last.

## Ordering principles (from the hopper roadmap)

- **Primitives before wiring.** Build pure, standalone, exhaustively-unit-tested functions/types first — wired to nothing, changing no behavior. Disruption rises phase by phase.
- **Validate against the hardest consumer early, but cheaply.** "Reroot alarms first" (the design decision) means validate the *representation* against alarms early (pure mapping + a conformance oracle), **not** cut over the live firing early. Representation-first is low-disruption; the driver swap is high-disruption and lands late.
- **Each phase is independently landable and verifiable**, with a concrete definition of done, and lands **both platforms** together (Kotlin `app/` + TS `web/`) per `docs/cross-platform-parity.md` — except the Android device tier / scheduler and the server, which are single-surface by nature.
- **Every new read/write calls `firestoreUsage.recordRead`/`recordWrite`** (`docs/firestore-efficiency.md`); the completion→spawn seam stays **local-first** (`docs/live-cross-platform-sync.md`).

## Phase map at a glance

| phase | builds | disruption | user-visible | platforms |
|---|---|---|---|---|
| 0 | pure core (levels, `levelAt`, `reconcile`, recurrence, det-id) | none | no | both |
| 1 | directive + attribute parsing | low (additive) | no | both |
| 2 | `▣` implied-completion glyph | low (additive) | yes (cosmetic) | both |
| 3 | derived `attrs` bag | medium (save path) | no | both |
| 4 | line-history store (out-of-tree, paged) | low (additive) | no | both |
| 5 | alarm representation + conformance oracle | low (validation only) | no | Android |
| 6 | **recurring tasks on the model** | medium | **yes** | both |
| 7 | deferral + prominence overrides | medium | yes | both |
| 8 | alarm driver reroot (direct cutover) | **high** | yes | Android |
| 9 | server materializer + device registry + eager | high (new component) | yes | server + both |
| 10 | long-offline horizon + hardening | medium | no | both |

---

## Phase 0 — Pure core primitives

*Zero disruption. New code wired to nothing; changes no behavior.*

- `AttentionLevel` ordered enum: `hidden < dimmed < normal < device_top_n < device_bleed < device_alarm`.
- `levelAt(now, anchor, glyph, stages, startAfter, prominenceOverride)` — the three-clamp pure function (§ "prominence resolves in three clamps"). Clamps below `device_*` once the glyph is closed.
- `reconcile(rule, now, existingOccurrences) → materializations` — idempotent; materialize occurrences past the watermark, surface superseded-open as missed, advance the watermark.
- `deterministicBranchId(sourceBranchId, anchor, path)` — extend the existing shared FNV-1a `directiveHash` to a valid 20-char id.
- **Cross-platform recurrence engine** — the real work of this phase. `RRuleParser` is Android-only today and web has only `ScheduleFrequency`; port/extract one shared next-occurrence implementation covering RRULE **and** after-completion. Everything downstream depends on this being identical on both platforms.

**Done when:** exhaustive unit tests pass both platforms (`:app:testDebugUnitTest`, `npx vitest run`); a golden-vector suite pins `levelAt`/`reconcile`/next-occurrence identical across Kotlin and TS. Nothing else in the app references any of it yet.

## Phase 1 — Directive & attribute parsing

*Low disruption. Additive to the DSL; existing directives untouched.*

- Task-facing rule directives: `{recur(...)}` (one verb — `after:` named arg for completion-anchored), `{escalate(top_n?, bleed?, alarm?)}` (named-param device levels) — parse to the Phase-0 rule types. Level-first grammar. New value type `DayTimeOffsetVal` + `day_time_offset`/`parse_day_time_offset` builtins.
- Dot-assignment attributes `{.key: value}` for `.due` / `.start` / `.prominence` / `.resolved_at` — formalize the existing `{.path:...}` precedent into a general attribute parser. `.start` is the eligibility gate (former `start_after` directive, demoted to an attribute per the execution-model split — see `docs/mindl-conventions.md` §2).
- `extractTaskConfig(content) → { recurrence, stages, attrs{due,start,prominence,resolved_at}, glyph }` — pure, no writes.

**Done when:** parse/round-trip tests both platforms; a fuzz check that adding these keys leaves all existing directive parsing unchanged. Still fires nothing. *(UI rendering of `{.key:value}` chips is deferred — see design "Open questions".)*

## Phase 2 — The `▣` implied-completion glyph — ✅ COMPLETE

*Low disruption. Same shape as the cancelled-glyph (`⊘`) landing.*

- ✅ `CHECKBOX_IMPLIED = "▣ "` added to `LINE_PREFIXES` + `CHECKBOX_PREFIXES`; `isImpliedLine` predicate folded into `isClosedLine` (the hub) so hiding / sorting / fading / `hopper` cover it for free; `demoteToUnchecked` maps `▣ → ☐`.
- ✅ Renders **dimmed like `☑`** (via `isClosedLine` → `completedLineAlpha` / `rowOpacityStyle`), deliberately **not** the cancelled strikethrough (that stays keyed on `isCancelledLine`).
- ✅ Defensive parity with `⊘`: tap reactivates to unchecked; recycle treats it as a closed, non-recyclable state (new `RecycleState.IMPLIED` / `'implied'`).
- **No `SOURCE_PREFIX_TO_GLYPH` entry** (correcting the original plan): `⊘` itself has no typed source form, and `▣` is set by the Phase-6 cascade, not typed — so mirroring `⊘` faithfully means no typed trigger.
- No cascade behavior yet (that's Phase 6) — the glyph exists, filters, and renders.

**Done:** prefix/predicate/filter/recycle tests both platforms (green — web 2275, Android unit suite passing). On-device/browser render check still pending a manual pass.

## Phase 3 — The derived `attrs` bag — ✅ COMPLETE (index smoke test pending emulator)

*Medium disruption. First save-path touch.*

- ✅ `attrs: Map` field added to `NoteBranch` (both platforms; Android POJO-mapper auto-reads it, web parses in `noteFromFirestore`). Not projected into `Note` — it lives only on the raw branch.
- ✅ `TaskConfigExtractor.extractAttrs(selfLine)` (both platforms) projects the four occurrence *directive* attributes — `{.due}` / `{.start}` / `{.prominence}` / `{.resolved_at}` — flattened to primitives (temporals → ISO strings so `attrs.due` sorts). **Glyph / recurrence / escalate are NOT in the bag** — it's the dot-attribute values only.
- ✅ Written **atomically with `content`** on *every* content-write path — `planSave` root+descendant (merge writes, using a `FieldValue.delete()` sentinel when empty to clear stale attrs), plus the full-`set` create paths (`newNoteData`/`createNote`, `createMultiLineNote` nodes, using conditional-include-when-non-empty since `delete()` is invalid in a non-merge set). Since attrs and content are built from the same source line and set in the same op, the bag can't diverge; the 3-way `childrenBase` merge only touches `children`.
- ✅ No extra reads (`extractAttrs` is pure); rides the existing per-batch `recordWrite`.

**Done:** parse→bag correctness both platforms (`extractAttrs` unit tests); a save-path test both platforms proving `attrs` is written in the same op as `content` (atomic, can't diverge) and cleared via the delete sentinel when the directive is removed. Full suites green (web 2283, Android unit passing). **Still pending:** an `attrs.due` **index smoke test** (queryable) — needs the Firestore emulator, not a unit test. This is a derived cache, so a bug degrades queries but cannot corrupt the source of truth.

## Phase 4 — Line-history store — ✅ COMPLETE

*Low disruption. New out-of-tree collection; touches nothing in the note tree.*

- ✅ `LineHistoryRepository` + `LineHistoryEntry` (both platforms), stored **top-level, keyed by branchId**: `lineHistory/{branchId}/occurrences/{occurrenceId}` — parallel to `notes`, since history belongs to the line it's a history of (not a user path). Each occurrence carries a `userId` field; the security rule enforces ownership against the doc and trusts the allowlist for `list` (mirroring the `/notes/{id}/directiveResults` trade-off — no billed `get()` of the parent note, no `.where('userId')` filter, no composite index). **Never hydrated** with the note. ⚠️ **Added a `lineHistory` block to `firestore.rules`** — needs manual deployment via the console (prod rules aren't auto-deployed); not exercised until Phase 6 wires the writer.
- ✅ Deterministic id `occurrenceId = zeroPad16(anchorMs)` — both idempotent (`set` at that id dedups a re-run) **and** anchor-sortable, so a page is `orderBy(__name__).limit().startAfter()` with **no composite index**. Record: `branchId`, `anchorMs`, `glyph`, `due`, `resolvedAt?` (null fields omitted). `firestoreUsage` accounted (`SET` / `GET_DOCS`).
- ✅ **No writer wired** — Phase 6 (recurring-task roll) is the sole appender; the singleton is created but not `attach`ed into bootstrap yet.

**Done:** append idempotency (same anchor → same doc id → overwrite), paging (cursor via `startAfter`), and a test on **both** platforms proving `loadNote`/reconstruction never touches the `lineHistory` collection (the load path stays entirely within `notes`). Full suites green (web 2290, Android unit passing).

## Phase 5 — Alarm representation + conformance oracle — ✅ COMPLETE

*Low disruption. Pure mapping + tests; the "reroot-first" validation, with no live cutover.*

- ✅ `AlarmScheduleMapping` (data-shape only, nothing rerouted yet): `Alarm.stages`→`List<Stage>` (`offsetMs` negated: alarm "before due" → unified "relative to anchor"), `AlarmStageType`→device tier (`SOUND_ALARM`/`LOCK_SCREEN`/`NOTIFICATION` → `DEVICE_ALARM`/`DEVICE_BLEED`/`DEVICE_TOP_N`), `RecurringAlarm`→`Recurrence` (`FIXED`→`Rrule`, `RELATIVE`→`AfterCompletion`), `DONE`/`CANCELLED`→`resolved`.
- ✅ **Conformance oracle** (`AlarmConformanceOracleTest`, green): `levelAt` over the mapped stages == `Alarm.currentTriggeredStage` (mapped) at every point on the curve + the resolution clamp; `RecurrenceEngine.nextOccurrence` == `RRuleParser.nextOccurrence` for every alarm RRULE vector (DAILY / INTERVAL / WEEKLY±BYDAY in-week+wrap / MONTHLY month-end clamp); `AfterCompletion` == the relative-interval advance. The `escalatedLevel`↔`currentTriggeredStage` equivalence rests on priority order == level order.

**Model-expressibility findings** (the "cheap to change the model now" gate — the abstraction holds):
- `AlarmStage.absoluteTimeOfDay` (a stage firing at a fixed wall-clock time, e.g. "08:00", not a due-relative offset) **is** expressible — resolved **per occurrence** to a concrete anchor-relative offset via the alarm's DST-aware `AlarmStage.resolveTime` (sets `HOUR:MINUTE` in local time on the occurrence's due date, so "08:00" stays 08:00 wall-clock across a DST transition; the resolved offset differs per occurrence, correctly). No wall-clock field on `Stage`; the flat model carries the resolved offset. Pinned by an oracle test that resolves an "08:00" stage on each side of the LA 2026-03-08 spring-forward.
- Snooze / `notifiedStageType` are **delivery-level** (Phase 7 / Phase 9 `deliveredAt`), not escalation — outside the oracle's scope by design.

**Done:** oracle green; no live firing changed. The model can express its hardest consumer.

## Phase 6 — Recurring tasks on the model — 🚧 IMPLEMENTED, verification pending

*Medium disruption. The first user-visible feature; entirely ≤ `normal`, so no scheduler.*

Landed (both platforms, unit-green — web full suite + Android affected suites):
- ✅ **Reconcile-on-open (6c):** `EditorController.reconcileOnLoad` advances a completed (`☑`) recurring line once `now ≥ nextDue` — reset to `☐`, `{.due}` forward, drop `{.resolved_at}`, append the finished occurrence to Phase-4 `LineHistoryRepository`. Wired at the note-load site (`CurrentNoteScreen` / `useEditor`); `lineHistoryRepo` now `attach`ed in bootstrap.
- ✅ **Completion audit stamp (6b):** at save (`prepareForSave` → `stampResolutionOnClosedLines`), a completed `☑` task gets `{.resolved_at: now}` and a cancelled `⊘` task gets `{.canceled_at: now}` (audit records for recurring **and** plain tasks). A completed recurring line also gets a `{.due: now}` occurrence anchor when it had none. `▣` (implied) is never stamped; cancel never advances.
- ✅ **Implication cascade (6a):** a parent CLOSING (`☑` check OR `⊘` cancel) implies-completes its still-`☐` governed descendants to `▣`; a parent OPENING (uncheck / uncancel / reactivate-`▣`) reverts those `▣` back to `☐`. Governed = the block minus any explicitly-closed (`☑`/`⊘`) child's subtree. Applied identically at all three entry points (gutter tap, command-bar toggle, long-press cancel/uncancel) via one shared walk (`cascadeOverGovernedDescendants`).
- ✅ `▣` glyph swapped from the too-small `⊡`; web context menus on closed glyphs portaled to `document.body` (opacity/stacking fix).

**Remaining before Phase 6 is "done":**
- [ ] **e2e recurring-task flow both platforms** (create → complete → roll → history entry → cascade), mirroring `HopperFlowTest` rigor. Android emulator e2e exists (`RecurrenceReconcileFlowTest`); web e2e + on-device/browser passes still owed.
- [ ] **Gating test:** `childrenBase` empty-base merge preserves a user edit interleaved with a fresh occurrence create (the offline-convergence crux).
- [ ] **Deploy the prod `lineHistory` Firestore rule via the console** — added to `firestore.rules` in Phase 4 but never deployed (prod rules aren't auto-deployed; do NOT `firebase deploy` — see `docs/firestore-billing-deploy.md`). The reconcile writer is now live, so this is load-bearing.
- [ ] **On-device / browser smoke:** reconcile trigger fires at load; the cascade (check/cancel/uncheck/uncancel round-trips); the `▣` glyph size on Android; the web closed-glyph context-menu fix (full-height clickable, opaque).
- [ ] **`canceled_at` spelling:** the DSL key is `canceled_at` (one L, per the user's request) while the internal glyph code is `cancelled` (two L). Decide whether to reconcile them or keep the split documented.
- [ ] **Directive-noise cleanup (deferred to a followup):** closed tasks accumulate visible `{.resolved_at}` / `{.canceled_at}` / `{.due}` chips. Intended direction is rendering-side — keep them stored but hide the chips on closed lines (or fold into an `attrs`-only view). Not yet scoped.
- [ ] **B2 intermittent bug watch:** tapping one checkbox occasionally toggles a sibling (reported at the same visual level). Non-reproducible on demand; `[cbx]` debug logs are in place (backlog #26) to capture a trace when it recurs.

**Done when:** all of the above clear. This is the payoff milestone — recurring tasks ship without touching alarms or the server.

## Phase 7 — Deferral + prominence overrides

*Medium disruption. Cross-platform, still ≤ `normal`.*

- `.start` gate (hidden until satisfied; absolute or `due`-relative offset); manual `{.prominence}` override written as an occurrence-scoped attribute.
- Full three-clamp `prominence(now)` resolution driving render; override resets at the next occurrence.

**Done when:** defer hides until `.start`; a manual override sticks to the current occurrence and is gone after roll; device stages (none yet) unaffected by a prominence override. Both platforms + on-device/browser.

## Phase 8 — Alarm driver reroot (direct cutover)

*High disruption. Rewrites the live Android alarm stack. Highest-risk phase — deliberately after 5–7.*

- Swap `AlarmScheduler`/`RecurrenceScheduler` to the `reconcile` driver; alarms become `device_alarm`-peak schedules; **delete `Alarm.status: DONE`** (glyph authoritative). **Drop existing alarm data** (decision — no migration).
- Reroot directive-`schedule()`'s recurrence onto the shared engine (keep its lambda payload); collapse the two duplicated scheduler subsystems into one engine.
- Device tier rendering: `device_top_n`/`device_bleed`/`device_alarm` presentation.

**Done when:** the alarm instrumentation tests (`docs/alarm-requirements.md`) pass through the reroot; on-device fire / snooze / recurrence / reboot-recovery verified. **Direct cutover, no shadow-run** — justified only because alarms aren't load-bearing now (`docs/unified-schedule.md` decision 1; re-raise if that changes before this phase).

## Phase 9 — Server materializer + device registry + eager

*High disruption via a new component, but isolated from existing client behavior. Required once sharing lands.*

- Scheduled Cloud Function (or Cloud Tasks per-occurrence — preferred, so "what's due" lives in the queue, not a new source-of-truth field) that eagerly materializes shared state and reconciles concurrently with clients (dedup via deterministic ids).
- FCM / Web Push; **device registry** (id, type, user role/priority, token, last-seen); `deliveredAt` per `(occurrence, stage, device)`.
- Ack-driven escalation (ordered device list; presence reorders, never gates; ring-all terminal).
- Eager materialization of the state/action tier; covers the dark cell + closed-web notifications.

**Done when:** the server fires when all clients are inactive; a client reconcile after the server's converges to one doc (no duplicate); escalation across two Android devices behaves (primary → fallback on no-ack); ack from any device silences all. `firestore.rules` review (the `docs/firestore-billing-deploy.md` caution goes live here).

## Phase 10 — Long-offline horizon + hardening

*Medium disruption. Robustness, mostly client-side.*

- Work-budget horizon: suspend local catch-up past a budget, wait for a server pull, resume from the server watermark. Server-advertised **minimum-supported-version** gate (distinct guard for code divergence).
- Bounded reconcile (materialize within a window, summarize older misses); chunked/incremental catch-up that yields to the UI.

**Done when:** a forced tiny-budget test exercises suspend-and-defer; a large synthetic backfill neither freezes the device nor materializes unbounded misses; the version gate blocks a stale client. (The real long-horizon case cannot be tested short-term — keep the defer path the simplest code in the system.)

---

## Cross-cutting, every phase

- **Parity:** land Kotlin + TS together; document any intentional non-parity in `docs/cross-platform-non-parity.md` (the device tier and server are the known Android/server-only exceptions).
- **Identity:** `branchId` is the sole identity for a line, its schedule, and its history. Any branchId-churn path found is a bug to fix (`docs/line-id-stability-catalog.md`), never routed around.
- **Efficiency & local-first:** `recordRead`/`recordWrite` on all new I/O; the glyph→spawn seam is one-directional and optimistic.

## Related

- `docs/unified-schedule.md` — the design (what/why).
- `docs/alarm-requirements.md` — the behavior Phase 5's oracle must reproduce and Phase 8 must preserve.
- `docs/hopper.md` / `docs/archive/hopper-roadmap.md` — the primitives-first, phase-per-landing precedent this mirrors.
- `docs/line-id-stability-catalog.md`, `docs/firestore-efficiency.md`, `docs/cross-platform-parity.md` — the standing constraints.
