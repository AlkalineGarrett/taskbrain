# Work order — visibility bands & recurring-occurrence views

**Collapse follow-up:** sticky contextual collapse is specified in [the band-collapse work order](work-order-band-collapse-settings.md). Its model supersedes the temporary-reveal and note-level toggle requirements below.

**Status:** implemented (2026-09-13); browser/device verification pending. This revises Phase 7.
See [current behavior](task-prominence.md), [manual cases](visibility-bands-manual-verification.md), and [verification record](archive/unified-schedule-implementation-history.md#visibility-band-revision--2026-09-13).
The starting-point section below is retained as work-order context.

**Parity:** every change lands Kotlin + TS together (`docs/cross-platform-parity.md`).

---

## 1. What exists today (the starting point)

The Phase 7 uncommitted edits implement task attention as an **in-place collapse**, with
**no reordering** of hidden/deferred lines:

- **Attention compute** — `web/src/dsl/taskAttention.ts` (`compileTaskAttention` / `taskProminence`) and Android `app/.../dsl/TaskAttention.kt`. Reads `.start` gate, `.prominence` override, and the escalation curve into an `AttentionLevel`.
- **Display merge** — `web/src/editor/TaskAttentionDisplay.ts` (`applyTaskAttention`) / Android mirror. Produces `scheduledHidden` (attention-hidden lines) and merges it with the completed-hidden set, then collapses to placeholders **at the line's current position**.
- **Collapse to summaries** — `web/src/editor/CompletedLineUtils.ts` `computeDisplayItemsFromHidden` (per-run placeholders, `scheduled?` flag distinguishes the completed summary from the deferred summary). Android `.../util/CompletedLineUtils.kt`.
- **Save-time reorder — completed only** — `sortCompletedToBottomIndexed` (2-way open/closed partition within each sibling group), run from `prepareForSave`. **Hidden/deferred lines are NOT reordered** today.
- **Tap-to-reveal** — `web/src/editor/TaskRevealState.ts` / Android `.../ui/currentnote/TaskRevealState.kt`, driven by `useTaskAttentionDisplay` (`revealScheduled` / `hideScheduled`). Temporary reveal, identity-keyed, ends on save / reopen / group Hide.
- **Recurrence** — `RecurrenceBookkeeping` (both platforms): completion stamps `{.resolved_at}` and the line stays in place; **reconcile-on-open** advances it lazily when the next occurrence has passed. (This is the Phase 6 timing we are changing — see §4C.)

The current model is exactly the interleaved, in-place, ambiguous-ordering behavior we are replacing.

---

## 2. The target model (authoritative)

**Bands, per sibling group.** Within every parent's child list, lines partition into four bands, ordered top→bottom:

```
FUTURE  →  ACTIVE  →  HIDDEN  →  COMPLETED
```

At the **root** sibling group this reads as a global vertical timeline; nested, each parent has its own local bands. Relevance is gravity: set-aside and done sink; FUTURE is the one exception — a queue *above* active that feeds **down** into active as time passes.

**One rule generates all placement:** a **stable partition sort by band, run at save**, within each sibling group. Within a band, existing relative order is preserved (so ACTIVE / HIDDEN / COMPLETED stay user-orderable, exactly like completed reordering works today) — **except FUTURE, which sub-sorts by occurrence time** (soonest nearest the ACTIVE boundary). This single rule yields every behavior:

- newly hidden → top of HIDDEN (it was just above them; stable sort keeps it there);
- unhidden → bottom of ACTIVE (the still-hidden lines sink past it);
- newly completed → top of COMPLETED;
- a completed recurring line → FUTURE, at its next-occurrence slot.

**Everything is a save-time consequence.** A checkbox toggle is *only* a state change. Band placement, drop-to-bottom, advancing a recurring line to its next occurrence, writing the finished occurrence to history, and materializing the completed-instance view are **all applied at save, never at tap.** This is load-bearing: small tap targets → frequent mistaps → uncheck-before-save must mean *nothing happened*. Firing at tap would fragment a recurring line into a future instance + a completed ghost and make an accidental tap expensive to reverse.

**Bands as data order; display catches up between saves.** Save materializes band order into the document (like the existing completed-sort). Between saves, display groups by band from (current order + attention + pending toggles), so a checked line shows in place until save reorders it — same pattern as today's recently-checked fade.

**Everything shown by default.** The user hides a band via the per-note "show completed"-style toggle; bands collapse to an "N …" summary each.

---

## 3. Band membership (the classifier)

Each line's band is derived from its compiled `TaskAttention` + glyph:

- **FUTURE** — the computed attention level is currently `Hidden` because of an **upcoming anchor**: the escalation curve (explicit `{escalate}` or the default — §7) hasn't ramped up yet. This covers both a pending `.start` gate and a recurring line whose next occurrence is still ahead. **There is no separate "gate"** — visibility-over-time is the escalation structure's job; the recurrence advance just moves the anchor (`.due`) and the curve hides/reveals accordingly (§4C). This is the split the current code does *not* make: today future-gated and manual-`.prominence:hidden` both collapse into one "scheduled" group in place.
- **ACTIVE** — normal / dimmed and not hidden.
- **HIDDEN** — hidden by a **manual** `{.prominence: "hidden"}` override, with no upcoming anchor driving it. (The FUTURE/HIDDEN split is by *reason*: hidden-by-upcoming-anchor → FUTURE, above; hidden-by-manual-override → HIDDEN, below.)
- **COMPLETED** — terminal glyph `☑` / `⊘` / `▣` for a **non-recurring** line (the real line sinks here, as today). A **recurring** line never sits in COMPLETED as itself — see §4D.

Precedence already in `task-prominence.md` holds: the start gate wins over a `normal` override, so "gated" → FUTURE regardless of override.

---

## 4. The work (deltas from current implementation)

### 4A. Generalize the save-time sort from 2 bands to 4
Extend `sortCompletedToBottomIndexed` (`CompletedLineUtils.ts` / `.kt`) from open/closed to a 4-band stable partition keyed by the §3 classifier, within each sibling group, FUTURE sub-sorted by occurrence time. Keep it a pure index-permutation returned to `prepareForSave`. The spacer/empty-line barrier behavior stays.
**Coupling to flag:** the classifier needs the compiled attention (`taskProminence`), so the save-time sort now depends on the attention module + a clock. Thread `nowMs`/zone in like the display path does.

### 4B. Display: contiguous band groups, FUTURE above (shown by default)
`applyTaskAttention` + `computeDisplayItemsFromHidden` currently emit per-run placeholders in document position. Once lines are band-sorted, each band is contiguous per sibling group → one summary per band. Add the **FUTURE** band rendering *above* the active lines of its group (new; `CompletedPlaceholderRow` is completed/scheduled-only today — add the future summary + its expanded rows). **FUTURE renders shown/expanded by default** (its time-sort is only useful if seen); all bands are shown by default and collapsible via their toggle, per the "everything shown until you uncheck it" rule in §2. Keep the temporary-reveal machinery (`TaskRevealState`) working per band; the completed/deferred "separate summaries" split already exists and generalizes to future.

### 4C. Move recurrence consequences to save; narrow reconcile-on-open
**This changes the Phase 6 code you just built — coordinate before touching the reconcile path.**
- On **save**, a completed recurring line: writes the finished occurrence to `lineHistory` and advances the branch to its next occurrence (`{.due}` forward via the existing `RecurrenceBookkeeping` next-occurrence math). Its advanced `.due` is the new anchor; the escalation curve (default or declared — §7) then keeps it in FUTURE until that occurrence approaches. **No separate gate** — see §7.
- **Reconcile-on-open now does only the time-driven FUTURE→ACTIVE drop** when a gate passes. It no longer advances completed recurring lines (that moved to save). Two triggers, two timings: **user-initiated consequences at save; time-arrival consequences at open** (plus the bounded 1-minute clock recheck already in `useTaskAttentionDisplay`).

### 4D. Completed-instance view (implicit directive, recurring only)
A recurring line, after it advances into FUTURE at save, gets an **implicit directive line** in its sibling group's COMPLETED band that projects the **newest `lineHistory` occurrence** (`↺☑`, dimmed). Requirements:
- **Reuse the view/embedded-render + write-back machinery** (`ViewDirectiveRenderer` / `InlineNoteEditor` path). It must render **outside** the host editor's `state.lines` — it is a projection of the backing branch + its history, **not** an editor line. Injecting a synthetic branch into `state.lines` is forbidden (reintroduces the sentinel-line bug class).
- **Implicit, not authored** — auto-generated for any recurring line when the COMPLETED band is shown; the user never writes a directive for it. New system-driven invocation of the view engine.
- **New data source** — the view reads `lineHistory` (out-of-tree), not branch content. The history record carries `glyph/due/resolvedAt`; render the ghost from *current* line text + the historical timestamps. (If historical text fidelity is wanted later, `lineHistory` must snapshot `selfLine` — out of scope now.)
- **Uncheck = reverse the last completion, at save.** Its checkbox is an ordinary checkbox (no special "action" category — it's just a toggle whose save-time consequence is the reversal): unchecking + save pops the newest history occurrence, returns the branch to that occurrence in ACTIVE, and re-projects the *prior* occurrence as the new ghost (confirmed desired). Before save, re-checking restores.
- Only the **newest** occurrence ghosts; older ones are history-log-only. (Bonus, later: the same view with the limit removed is a full prior-occurrence drill-down.)

### 4E. Glyph pairs (render-derived, do not store)
Prefix a **derived** category marker before the checkbox at render; the stored prefix stays the checkbox glyph only. Do **not** add a marker char to the stored text (would rework prefix parsing / cursor mapping / `LinePrefixes`).
- `↺` — **intrinsic** to any line with `{recur}`; shown in every band (active `↺☐`, future `↺☐`, ghost `↺☑`).
- `⧖` — **conditional**: shown only while a one-shot line is future-gated; drops to plain `☐` once active.
- FUTURE rows keep a **live, interactive checkbox** — completing early is allowed (recurring → advances to the occurrence *after*; one-shot → terminal, sinks to COMPLETED).

### 4F. Transition highlight
When a FUTURE line's gate passes and it drops into ACTIVE (at open / on the bounded clock recheck), give it a **transient "recently activated" style — a distinct color, not the recently-completed fade.** This is the only highlight (future→active); no highlight on entering FUTURE.

---

## 5. Tests (both platforms)

- Band classifier unit tests: future-gated vs manual-hidden vs dimmed vs completed, incl. gate-precedence-over-override.
- 4-band stable partition: newly-hidden→top-of-HIDDEN, unhidden→bottom-of-ACTIVE, FUTURE time-sort (soonest at boundary), per-sibling-group with nesting; the 10-item interleaved case from design discussion.
- Save-time-only consequences: check + uncheck before save = no-op (the mistap-reversibility contract).
- Recurrence: complete → (at save) history append + advance + FUTURE placement + ghost appears; ghost uncheck → reversal + prior-occurrence re-projection; reconcile-on-open does FUTURE→ACTIVE only.
- Glyph derivation: `↺` persists across bands, `⧖` drops on activation, neither stored in text.
- Extend the existing `taskAttention` / `TaskRevealState` / `CompletedLineUtils` suites rather than forking.

---

## 6. Resolved decisions

- **Between-save display**: a checked line shows its checked glyph in place, in its current band, until save reorders it — identical to today's recently-checked completed fade (`computeEffectiveHidden` / `computeFadedIndices`). No immediate reposition hint.
- **FUTURE band default**: **shown** (expanded), like the other bands; collapsible via its toggle. The time-sort is only useful if the band is visible.

## 7. Default escalation curve (settled)

Visibility-over-time is the **escalation structure's** job, not a separate gate: `prominenceAt(now, anchor, stages, …)` maps time-relative-to-due → level. So a task needs no gate — the anchor is its `.due`, and the curve hides it (FUTURE) while far from due, revealing it (ACTIVE) as due approaches; the recurrence advance just moves the anchor. Today `stages` is empty when no `{escalate}` is declared, so `prominenceAt` returns `normal` always (never hides). The **default curve** fills that in, and it applies to **all tasks**:

- **A task with a `.due` → hidden until the start of the due day (local midnight of the due date), then normal.** "Same day" default: everything with a future due parks in FUTURE and appears on its due day; a completed recurring occurrence re-parks until its next due day. Uniform — recurring and non-recurring alike.
- **A declared `.start` or `{escalate}` overrides the default reveal point** — `.start` reveals at its time (earlier or later than the due day), an explicit `{escalate}` supplies its own curve.
- **No `.due` (and no `.start` / `{escalate}`) → normal always** (nothing to anchor on).

Note this is *not* "invisible until due day": the FUTURE band is **shown** (§4B), so a future-due task lives in the FUTURE band (sorted soonest-nearest-ACTIVE) until its due day, then moves into ACTIVE. Watch the sizing consequence — with same-day default, FUTURE becomes the home for most future-dated work; the shown-by-default band + collapse toggle is the mitigation.

Implement as a default `stages`/level-function injected in `compileTaskAttention` when `config.stages` is empty **and** no `.start` is present, anchored at start-of-due-day — **not** as a special case in the band classifier. Escalation stays the single source of visibility; a declared `.start` / `{escalate}` transparently overrides.

## 8. Out of scope
Device tiers / alarm driver (Phase 8) and the server materializer (Phase 9). Attention stays capped at `normal` for the editor, as it is today.
