# Unified schedule — implementation roadmap

> **Status (2026-09-08): partially implemented.** Phases 0–5 have implementations; Phase 3 index smoke verification remains pending. Phase 6 is implemented with integration verification still pending. Phases 7–10 remain planned. The roadmap below separates implemented components from pending verification and future phases.

The ground-up build order for the design in `docs/unified-schedule.md` (read that first for the *what* and *why* — this doc is only the *order*). Refines the coarse "Staging" section there into independently-landable phases, ordered **least-disruptive-first**: pure primitives that touch nothing existing come first, the working alarm stack is rerooted only after the model is validated and proven on a lower-stakes consumer, and the new server component comes last.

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

## Implemented components and remaining verification

Phases 0–5 provide attention/recurrence primitives, directive parsing, the implied-completion glyph, derived attributes, line history, and Android alarm mapping. Phase 6 provides recurring-task reconciliation, completion/cancellation audit stamps, and governed-descendant implication. Open main and embedded editors now arm live rollover deadlines on both platforms, with catch-up on resume. Explicit recurring-task checkbox completion records its timestamp immediately, so after-completion intervals do not wait for a save.

Pending verification/work:

- `attrs.due` index smoke test against the Firestore emulator.
- Browser/device render checks for task glyphs.
- Run the new web `LiveRecurrence.spec.ts` browser checks (blocked by the implementation session’s sandbox), plus browser/device verification of create → complete → roll → history → cascade. Android has `RecurrenceReconcileFlowTest`.
- Verify `childrenBase` empty-base merging preserves an edit interleaved with fresh occurrence creation.
- Verify/deploy the production `lineHistory` rule through the Firebase console; deployment remains pending in the work record. Do not deploy the permissive emulator rules.
- Smoke-test reconcile-on-load, cascade round-trips, Android glyph size, and web closed-glyph context-menu hit areas.
- Decide whether internal `cancelled` terminology should match the DSL key `canceled_at`; the current DSL spelling has one L.
- Keep stored audit attributes while reducing directive-chip noise on closed tasks; rendering behavior needs specification.
- Capture the intermittent sibling-checkbox routing issue with the retained `[cbx]` diagnostics (backlog #26).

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

- `docs/line-id-stability-catalog.md`, `docs/firestore-efficiency.md`, `docs/cross-platform-parity.md` — the standing constraints.
