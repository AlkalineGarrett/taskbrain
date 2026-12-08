# Unified schedule — implementation roadmap

> **Status (2026-12-08): Phases 0–6 complete; Phase 7 verified on web, Android device check pending.** Phase 7 (visibility bands, deferral, and recurring occurrence views) is implemented and automatically covered on both platforms; the user verified it in the browser on 2026-12-08 and will verify it on an Android device separately. Phases 8–10 remain unimplemented. The Phase 3 `attrs.due` index smoke test now runs as an e2e test.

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
| 7 | visibility bands + occurrence views | medium | yes | both |
| 8 | alarm driver reroot (direct cutover) | **high** | yes | Android |
| 9 | server materializer + device registry + eager | high (new component) | yes | server + both |
| 10 | long-offline horizon + hardening | medium | no | both |

---

## Implemented components and follow-ups

Phases 0–5 provide attention/recurrence primitives, directive parsing, the implied-completion glyph, derived attributes, line history, and Android alarm mapping. Phase 6 verification was completed against its original timing. The [visibility-band work order](work-order-visibility-bands.md) revises that timing: completion stamps, history writes, and recurrence advancement now happen at save. Opening and live clock checks only update FUTURE→ACTIVE attention and placement.

Phase 6 verification is complete. The completion record is in [implementation history](archive/unified-schedule-implementation-history.md#phase-6-verification-complete--2026-09-09).

Separate verification and non-blocking follow-ups:

- Phase 3 `attrs.due` index smoke test: done (2026-12-08) as `web/e2e/AttrsDueQuery.spec.ts` — values written by the app's create and save paths are range-queryable and sort chronologically. The emulator doesn't require composite indexes, so the production `(userId, attrs.due)` index is still unverified; see Phase 9.
- Decide whether internal `cancelled` terminology should match the DSL key `canceled_at`; the current DSL spelling has one L.
- Keep stored audit attributes while reducing directive-chip noise on closed tasks; rendering behavior needs specification.
- Sibling-checkbox routing issue (B2) fixed 2026-12-06: the save-time sort now reorders line objects instead of moving content between them (backlog #26).

## Phase 7 — Visibility bands and occurrence views — implemented, verification pending

- Four stable sibling bands, FUTURE time ordering, title/spacer protection, and per-note collapse controls.
- Default due-day reveal curve, explicit start/escalation precedence, and manual prominence overrides.
- Save-only recurrence history and advancement, with reversible newest-occurrence views outside the host line list.
- Render-only recurrence/future markers, live arrival ordering, and a transient activation highlight.
- Main/embedded parity on web and Android; stable focus, identity, dirty tracking, and gutter projection spacing.

Usage: [task prominence](task-prominence.md). Current manual cases: [visibility-band verification](visibility-bands-manual-verification.md). Earlier user findings remain in [Phase 7 verification](phase-7-manual-verification.md).

**Verification:** web — user-verified in the browser (2026-12-08). Android — on-device check by the user still pending. Automated coverage (see [verification strategy](verification-strategy.md)): unit tests on both platforms, Playwright e2e (`BandCollapse`, `TaskAttention`, `RecurrenceSave`, `CheckboxAfterSaveReorder`, …), and the Android instrumented suite (80 tests), which also passes with the production security rules loaded into the emulator. Phases 8–10 have not been implemented.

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

**Index prerequisite:** a per-user "what's due" query (`userId ==` + range/order on `attrs.due`) needs a composite index in production; the repo has no `firestore.indexes.json` yet. The emulator does not enforce indexes, so add and deploy the index with this phase and verify the query against production.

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
