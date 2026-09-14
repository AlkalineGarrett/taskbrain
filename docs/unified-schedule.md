# Unified schedule — attention over time

> **Status (2026-09-13): settled design, partially implemented.** Core types, parsing, derived attributes, line history, and alarm representation exist. Phase 6 recurring-task verification is complete. Visibility bands, save-time recurrence, reversible newest-occurrence views, and deferral/prominence rendering are implemented with browser/device verification pending. The alarm-driver cutover, server materializer, and long-offline hardening remain planned. The separate Android alarm stack still runs. See [implementation roadmap](unified-schedule-roadmap.md) for phase-level status; future-tense architecture below describes the target, not completed delivery.

## Thesis

Model what a task **demands of your attention** as a function of time: a step-function whose values are attention levels. An **alarm**, a **deferred task**, and a **recurring task** stop being three subsystems that can contradict each other and become three *configurations* of one model. Contradictions like "an alarm set before the deferral expires" become **unrepresentable**, not merely validated against.

The model is **text-authoritative** (see `docs/note-types.md` for the type vocabulary this builds on): everything lives in the line's own content, and the line's `branchId` is the identity. There is no schedule object, no parallel `scheduleId`, and no per-feature schema fields.

## The attention ladder and the platform seam

Six ordered levels, in two bands:

| band | levels | nature |
|---|---|---|
| **prominence** (non-device) | `hidden` · `dimmed` · `normal` | in-app render; a pure function of `now`; **cross-platform**, no runner |
| **device** (escapes to OS surfaces) | `device_top_n` · `device_bleed` · `device_alarm` | needs an OS wake-up to escalate; **Android** for the proactive part |

The boundary between `normal` and `device_top_n` is the platform seam, and it is **derived, not decreed**: at or below `normal`, attention is a value cross-platform code computes at render time from `now` and the anchor. Above it, something must proactively wake the device — which only Android can do locally. This is the same non-parity line alarms already live on, now derived from first principles.

| level | was | reach |
|---|---|---|
| `device_top_n` | `NOTIFICATION` | a silent standing presence in the device's ranked surfacing |
| `device_bleed` | `LOCK_SCREEN` | bleeds onto ambient surfaces (lock-screen / heads-up), visual not audible |
| `device_alarm` | `SOUND_ALARM` | full sound / wake / full-screen |

## Features are configurations of one model

| feature | recurrence | peak level | reach |
|---|---|---|---|
| plain task | none | `normal` | cross-platform |
| deferred task | none, released at anchor | `normal` (from `hidden`) | cross-platform |
| recurring habit | RRULE / after-completion | `normal` | cross-platform |
| reminder | none / RRULE | `device_top_n` | Android to notify |
| alarm | none | `device_alarm` | Android to fire |
| recurring alarm | RRULE | `device_alarm` | Android to fire |

The current `RecurringAlarm → Alarm` pair is the seed of this (template/instance, RRULE-vs-completion, retained instances, completion counts). This proposal generalizes it and **deletes the alarm's separate `status: DONE`** in favor of the line's completion glyph.

### The duplication is already real

Android runs **two independent scheduling subsystems today**, structurally parallel:

| dimension | Alarm stack | Directive `schedule()` |
|---|---|---|
| per-line link | `branchId` | `branchId` |
| "next fire" | `dueTime` + RRULE | `nextExecution` + `ScheduleFrequency` |
| runner | `AlarmScheduler` + `AlarmManager` | `ScheduleWorker` (15-min WorkManager) + `AlarmManager` |
| startup sweep | `bootstrapRecurringAlarms` | `schedulePreciseAlarmsOnStartup` |
| missed handling | reboot re-display | missed-execution review + banner |
| payload | raise attention → notify / sound | run an action lambda |

The payloads differ, but everything above the payload line is duplicated. The seam this cuts on: **unify the engine** (next-occurrence, reconcile, startup sweep, missed handling), leave the payload polymorphic. (Note: directive-`schedule()` is fully *wired* on Android but **unverified** — no integration test covers the fire path — and on **web it is a parse-only stub**.)

## The data model — it's all in the line's text

A managed task line carries everything in its content on one `NoteBranch`; `branchId` is the identity. branchId loss on split / cut-paste is a **bug to fix** (see `docs/line-id-stability-catalog.md`), not a case to route around with a parallel id.

```
☐ Water the plants  {recur("FREQ=DAILY")}  {escalate(top_n:"-2h", alarm:"0")}  {.due:"2026-08-24T08:00"}  {.prominence:"hidden"}
```

Two layers coexist on the line, split by **execution model** (see `docs/mindl-conventions.md` §2):

- **Rule layer** (the recurring definition): `{recur(...)}`, `{escalate(...)}` — **effectful** directives, a runner fires them (materialize the next occurrence; arm device stages).
- **Occurrence-state layer** (this instance): `{.due}`, `{.start}`, `{.prominence}`, `{.resolved_at}`, `{.canceled_at}` — **inert** dot-assignment attributes the engine reads at render. A manual change to occurrence-state sticks to the **current occurrence**, never the rule.

Four things the line's text encodes:

| facet | form | examples | kind |
|---|---|---|---|
| resolution | glyph prefix | `☐ ☑ ▣ ⊘` | the singular state |
| rule | `{fn(…)}` | `recur` · `escalate` | effectful · runner-fired |
| occurrence-state | `{.key: value}` | `.due` · `.start` · `.prominence` · `.resolved_at` · `.canceled_at` | declarative · inert |
| query cache | `attrs` bag | `{ due, start, … }` | **derived**, regenerated with content |

### Attribute syntax `{.key: value}`

Line attributes use the (pre-existing, largely-unused) directive dot-assignment syntax — `{.path: "journal/today"}` is the precedent. This is the reason there are **no per-feature schema fields**: prominence, due, start, resolved_at, and anything future all live as `{.key: value}` in the content. New feature = new key, no schema migration, and it all round-trips through clipboard/export. (Form follows execution model: `{fn(...)}` for the effectful rules a runner fires; `{.key: value}` for the inert state the engine reads — see `docs/mindl-conventions.md` §2.)

### The `attrs` bag (derived query cache)

A single generic map field on the branch, `attrs = parse(content)`, is the one denormalization — so the server can index `attrs.due` without reading content, and history can page by `attrs.due`. It is **strictly derived**: regenerated from text on every save, written **atomically with `content`** (so a field-level merge can't leave it lagging), never hand-edited. Deterministic parse → the bag converges wherever the text converges. Break that discipline and the two-sources-of-truth bug returns. (Same discipline as the `stats` cache and the optimistic `Note.text`.)

### Resolution glyphs

`☐` open (or **missed**, once a later occurrence supersedes it) · `☑` done explicitly · `▣` done by **implication** (a parent-clear cascaded it) · `⊘` cancelled / skipped. `missed` is **derived** (`☐` + a later occurrence exists), never stored. Adding these to the existing prefix machinery is one `SOURCE_PREFIX_TO_GLYPH` entry each plus the `isClosed` predicate extension (the same shape as the cancelled-glyph work).

**Resolution ≠ acknowledgement.** Completing (`☑`), implied-completing (`▣`), or cancelling (`⊘`) is resolution → the glyph, shared and persistent. Silencing / snoozing an alarm is **delivery-level** — ephemeral, per-device, and does **not** resolve the task. This was the alarm pain: two states for one fact, kept in sync by hand.

**Meta-rule:** every occurrence has exactly one resolution state — the **glyph** for a task, an **execution record** for an action-schedule (a lambda, no checkbox). Never two parallel statuses for one occurrence; aggregates (counts, streaks) are derived caches over that one state.

### Current editor timing and bands

The [visibility-band work order](work-order-visibility-bands.md) governs the implemented task editor: FUTURE → ACTIVE → HIDDEN → COMPLETED per sibling group, all shown by default. Save applies user-initiated consequences; opening and live checks only move arriving tasks into ACTIVE. Tasks with due but no explicit start/escalation use a local due-day-midnight reveal curve. Newest history views are implicit embedded projections; uncheck plus save reverses the latest completion. `.reactivated_at` keeps that restored occurrence ACTIVE until its next advance without replacing its authored start rule. See [task prominence](task-prominence.md) for the full current behavior. The generic runner/materializer architecture below remains planned for Phases 8–9.

### prominence resolves in three clamps

```
prominence(now) =
    hidden                       if now < {.start}             (the gate)
    else {.prominence} override  if present                     (occurrence-scoped; gone next occurrence)
    else escalate(now)           relative to {.due}             (the computed fallback)
```

Deterministic, and only the final fallback is computed — every override is a text attribute. **Device stages fire from escalation regardless of a manual prominence override**: dimming a task never silences its alarm.

### The temporal anchors

Three distinct roles, deliberately separate:

- **`.start`** — eligibility gate (attribute); clamps prominence to `hidden` until satisfied. Absolute (`parse_date("2026-09-01")`) or due-relative (`parse_day_time_offset("-2d")`).
- **`due`** — the deadline / reference point `escalate` counts down to (the `.due` attribute). Because escalation offsets are relative to `due`, moving the due date drags the whole curve with it.
- **`recur`** — the generator directive; produces the sequence of dues. Each occurrence gets its own due + start + escalation.

Level-first grammar throughout: say *what level to reach* and *when*. Defer = target `normal`; reminder = `device_top_n`; alarm = `device_alarm`.

## The two pure functions

- **`levelAt(now, anchor, glyph)`** — the highest stage whose `anchor + offsetMs ≤ now`, clamped by defer/snooze, and clamped below the `device_*` band once the glyph is closed. Total, deterministic, cross-platform. This is the seam that makes the glyph authoritative: **resolving on any device stops escalation everywhere**, because the firer reads it.
- **`reconcile(...)`** — materialize every occurrence whose anchor has passed since the watermark, surface superseded-open ones as missed (derived), advance the watermark. **Idempotent.** The Android scheduler and the cross-platform open-time path call the *same* function; the scheduler only makes it prompt.

## Line history — a separate out-of-tree structure

History is **per task line** (keyed by that line's own `branchId`), reversible at the newest occurrence, and **never hydrated with the note** — fetched branch-by-branch and **paged** (order by anchor-encoded doc id, or by `attrs.due`). This keeps history off the reconstruction path entirely (relevant to the large-note lag risk).

Each entry is minimal: a glyph + `{.due}` (+ optional `{.resolved_at}`), **no prose**. When browsing, the managed line's *current* text is shown against each historical glyph and date — a rename is not snapshotted per occurrence (judged not worth the cost). Appends use a deterministic id `f(branchId, anchor)`, so offline completions converge.

- **The managed line is a blend** of the recurrence rule + the current occurrence (glyph + `{.due}`/`{.prominence}`). One stable line you edit; its `branchId` persists across occurrences while its glyph tracks the current one. Saving a terminal glyph peels the current state off into history and resets the line for the next `{.due}`.
- **Subtrees self-log; nothing is embedded upward.** A recurring checklist is a parent task line plus child task lines, each with its own per-`branchId` history. Checking a parent to clear an occurrence **cascades** to still-`☐` descendants, which log `▣` (implied), not a miss; already-`☑`/`⊘` children are left as they are. Records stay minimal regardless of nesting, and history stays honest about what was engaged vs swept up.

## The running model — pull, push, converge

Split every runner into two modes:

- **Pull** — any active client runs `reconcile` + `levelAt` on becoming active or on a tick. Covers every *active* state for free, both platforms, zero infra.
- **Push** — waking an *inactive* surface. The available waker differs per surface, and it's the only hard part.

Everything at or below `normal` is pull-only (a pure function of `now`, no runner). Only materialization timeliness and `> normal` escalation need push.

### Availability matrix

| | Web active | Web inactive |
|---|---|---|
| **Android active** | either reconciles; both notify locally | Android reconciles + notifies; web backfills on next open |
| **Android inactive** | web reconciles + notifies in-tab; Android self-wakes | **dark** — no client-side waker; server only |

Android has an always-on local waker (WorkManager / AlarmManager); **web has no equivalent** (Periodic Background Sync is Chromium-only, PWA-gated, best-effort). So the dark cell — and notifying a closed web tab — needs a **server-side runner** (scheduled Cloud Function + FCM / Web Push).

### Eager vs lazy — settled by sharing

Eager = materialize at the anchor via a runner; lazy = materialize whenever a client next reconciles. They were never two mechanisms — **eager is lazy plus a best-effort promptness trigger** over the same idempotent `reconcile`. What forces the choice is *observability*:

- **State / action tier — eager, shared, absolute:** note creation & modification, miss records, spawning the next occurrence, out-of-client actions (alarms/notifications).
- **Render tier — lazy, per-viewer, relative:** hidden / dimmed / normal — pure `levelAt(now)`, deliberately inconsistent across viewers because nothing persists.

**Sharing is the forcing function.** Once notes are shared, the set of consumers grows larger than the set of reconcilers: a shared-with user has the note but not the schedule and can never reconcile. So any state another user can observe must be materialized eagerly — and since the owner may be offline, the only sufficient firer is the **server**. That promotes the server from optional to **required for shared materialization** (with a degraded Android-local-eager fallback). Alarms are the exception — eager for the *owner's own device*, which stays the natural firer.

*Boundary:* "at-top" ordering is lazy only if computed at render. The app persists auto-move-to-bottom today; if attention-driven ordering is ever built as a persisted reorder, it crosses into the shared-state tier and must become eager.

### Convergence — N runners, no coordination

Server, web, and Android may all reconcile the same schedule concurrently without corruption, because **state materialization is deterministic and idempotent**: `occurrenceId = f(branchId, anchorInstant)`. RRULE is pure → every runner writes the same doc id → create-if-absent dedups. Only the **notification** is a real side-effect, so only it needs a guard: a per-`(occurrence, stage, device)` `deliveredAt` flag (generalizing `notifiedStageType`).

Worked case — a daily lambda that *creates a note named by the date*, run offline on both web and Android, converges by construction if three things hold:

1. **Deterministic id, not `allocate()`** — the created note's id is `deterministicBranchId(sourceBranchId, anchorInstant, pathWithinTemplate)` via the shared FNV-1a hash, so both clients write the same document (no second doc to reconcile).
2. **Anchor-frozen clock** — the lambda reads the occurrence's *anchor* date, never `Date.now()`; the whole run is a `once{}` snapshot pinned to the anchor.
3. **Merge-aware writes** — route through the existing 3-way merge (`childrenBase`), never a blind `set`, so a user edit interleaved between the two runs survives. *(Must verify: `childrenBase` behavior for a fresh create whose base is empty — the crux, to pin with a test.)*

This is **CRDT-like convergence without a CRDT library** — deterministic identity handles the sameness, the existing 3-way merge handles content overlap. The server is needed only for shared materialization, timeliness when inactive, and at-most-once effects.

Convergent vs at-most-once: creates/appends with deterministic ids are **convergent** (run on N clients = run once, no server). Counters, external sends, notifications are **at-most-once** (need a single firer, or must be re-modeled as deterministically-keyed contributions).

### Coming back online — catch-up is a late reconcile

A device off then online (still offline, on a plane) runs the same idempotent `reconcile`, just late. There is only one reconcile; it must be correct when arbitrarily late; eager triggers are latency optimization that may fail freely. A second axis crossing convergent/at-most-once:

- **Time-agnostic** (note create/modify): late application still correct → just backfill.
- **Time-valid** (alarm/notify/send): late = wrong → apply a **staleness horizon**; don't re-perform. A returning device must not fire a storm of missed alarms (fire only within ε of now; `notifiedStageType` is exactly this guard), and it cannot dedup against a server `deliveredAt` it can't read while offline — so make the **owner's device authoritative for its own alarms** to shrink the racy window to the closed-web case.

### The long-offline horizon — a work budget, not a clock

Beyond a threshold, a returning client should **not attempt local catch-up at all**: suspend materialization + action-firing, wait for a successful server pull, resume from the server's watermark. Three reasons, the first primary:

1. **Catch-up cost / liveness** — the backfill is O(pending occurrences) in *work* (parsing, lambdas, merges, writes) and can freeze the device for minutes. It scales with accumulated work, not elapsed time, so a per-minute schedule hits it in ten minutes. Deferring moves the compute off-device. **The threshold is a work budget, not a duration.**
2. **Code divergence** — a long-offline client likely runs stale app / DSL / id-derivation / lambda logic; its catch-up would produce content (and possibly ids) that don't match the server, silently breaking convergence.
3. **Merge divergence** — a large gap collides with edits made elsewhere.

Before the hard defer: chunk the catch-up incrementally, and summarize old misses rather than materialize a doc each. Two *distinct* guards, different units: a **work budget** (cost/liveness) and a server-advertised **minimum-supported-version** gate (code divergence) — the version gate does not subsume the work budget. Principle: *a known-stale, suspended view is safer than a confidently-wrong — or frozen — reconstruction.* (Testing caveat: exercise the suspend-and-defer path with a tiny budget; the real long-horizon case cannot be tested short-term, so keep that path the simplest code in the system.)

## Device escalation — broadcast state, targeted intrusion

An alarm does two separable things:

1. **Represent that an alarm is active** — shared, absolute state, on *every* device (the red web banner, the phone's affordance). Because it's shared state, **ack / dismiss / snooze from any device silences all** — for free, no per-device sync.
2. **Intrude to reach the user** — the sound/wake — an at-most-once side-effect needing a single firer + the `deliveredAt` guard.

So the silent indicator everywhere is the primary representation; the sound is a targeted overlay. Only the disruptive levels need a targeting policy.

**Targeting = acknowledgement-driven escalation.** Presence-detection is the wrong mechanism — it can fail closed (silent on the phone you're not at → missed alarm). A bare primary has the same hole when you're away from it. Instead: fire on the primary; if unacked within a timeout, escalate to the next device, ultimately ring all. Reliability comes from *fan-out*, not from guessing. Presence may **reorder** the escalation (likely-active device first) but **never gate** it, so a wrong guess costs latency, never a miss. Ring-all is the safe terminal floor, not the default. Per-schedule overrides pin specific alarms to specific devices.

Degenerate cases: **1 web + 1 android** → android is the only sound-capable device (primary), web shows the silent banner and can ack. **2 android** → primary rings, escalates to the second if unacked (the "left phone A in the car" case).

*Infrastructure:* a **device registry** (device id, type, user role/priority, FCM token, last-seen); `deliveredAt` becomes per-`(occurrence, stage, device)`. Reinforces the server requirement.

## Directive taxonomy

Two directive families over one recurrence engine:

- **Task-facing** — `{recur(...)}` / `{escalate(...)}` directives + `{.due}` / `{.start}` / `{.prominence}` / `{.resolved_at}` / `{.canceled_at}` attributes. Payload: raise a task's attention. The directive is now **authoritative**: reconciliation on save is **total** (adds *and* removes — a line whose directive is gone has its schedule ended), so *what fires is exactly what's written*.
- **Code-facing** — `{schedule(freq, lambda)}`. Payload: run arbitrary code on a cadence. Kept separate deliberately.

Both share the recurrence engine (next-occurrence / reconcile); the payload stays polymorphic.

## Decisions (resolved)

1. **Reroot order — reroot first, direct.** Migrate alarms onto the model *before* building recurring tasks, to validate the abstraction against its hardest consumer. The gate was **criticality of the dependency, not user count** — alarms aren't currently load-bearing, so breakage is cheap: **direct cutover, no shadow/oracle dual-run**. Keep *representation-first* (express alarms as the model, prove `levelAt`/`reconcile` reproduce their semantics) for validation; drop the deferred driver-swap. Had alarms been load-bearing, this would have been reroot-*last* regardless of being the only user.
2. **Alarm-data migration — drop & start clean.** No migration of existing `Alarm`/`RecurringAlarm` records.
3. **Stage vocabulary — three device levels**, renamed off Android: `device_top_n` / `device_bleed` / `device_alarm`. Silent levels broadcast; only `device_alarm` carries the escalation/targeting policy.
4. **`escalate`** (not `trajectory`) — the curve is rising-only (plus the defer ramp-up).
5. **Server-side runner** — required for shared materialization, the dark cell, and at-most-once effects; prefer **per-occurrence task scheduling** (enqueue next fire on reconcile) over periodic scan, so "what's due" lives in the task queue, not a new source-of-truth field.

## Staging (land without breaking working alarms)

*Coarse stages below; the ground-up, least-disruptive-first build order is `docs/unified-schedule-roadmap.md`.*

1. **Introduce the model + the two pure functions** — `levelAt`, `reconcile`, the `recur`/`escalate` directives + `due`/`start` vocabulary. Cross-platform, unit-tested in isolation.
2. **Reroot the existing alarm stack onto it** (first, direct) — representation-first, then swap the Android scheduler to the thin driver over `reconcile`. No migration; existing alarm docs dropped.
3. **Recurring tasks** as `normal`-peak schedules — per-item mark, save-time advance + time-driven display reconciliation, glyph as source of truth.
4. **Deferral + the history view** — defer = the `.start` gate + a hidden→normal `escalate` ramp; per-task timelines from the out-of-tree paged history.
5. **Server-side materializer + long-offline horizon** (with sharing) — scheduled Cloud Function, FCM / Web Push, the `deliveredAt` guard, the work-budget horizon + version gate.

## Risks

- **Miss accumulation** — bounded reconcile: materialize within a window, summarize older misses; the lazy path must cap.
- **branchId churn** — branchId *is* the identity for the line, its schedule, and its history log. Fix the churn (the line-id catalog), don't route around it with a second id.
- **Snooze / defer in a monotonic model** — model them as clamps that shift the anchor, not competing fields.
- **Destabilizing working alarms** — Stage 2 rewrites a live subsystem; acceptable only because alarms aren't load-bearing now. Re-raise before they become load-bearing again.
- **Completion ↔ scheduler coupling** — saving a terminal line closes an occurrence and advances the next; keep the seam one-directional and optimistic (local-first; the echo reconciles but never drives the spawn).

## Open questions

- **Anchor-sharing rule** — a child task line without its own `recur` rolls with the nearest governing ancestor schedule and logs at that occurrence's `{.due}`; a child with its own `recur` self-schedules. Confirm this matches intent.
- **Do implied completions (`▣`) count toward streaks equally with `☑`?** Default: yes, but distinguishable in history.
- **UI rendering of `{.key: value}` attributes** — chip vs hidden; `{.prominence: hidden}` that hides its own line is a little self-referential. Deferred, needs fleshing out.
- **`childrenBase` empty-base merge** — verify a fresh create's user-edit survival (the crux of offline convergence).

## Related

- `docs/alarm-requirements.md` — the current Android-only alarm stack this supersedes.
- `docs/note-types.md` — `Note` / `NoteBranch` / `NoteLine` vocabulary and the text-shape anti-patterns.
- `docs/line-id-stability-catalog.md` — branchId identity; the churn paths this depends on being closed.
- `docs/hopper.md` — the view-over-backing-data precedent.
- `docs/firestore-efficiency.md` — the `recordRead`/`recordWrite` accounting any new reads/writes must call.
- `docs/cross-platform-parity.md` / `docs/cross-platform-non-parity.md` — the parity mandate and the documented Android-only exceptions (the device tier is one).
