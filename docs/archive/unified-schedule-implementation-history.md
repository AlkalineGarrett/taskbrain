# Unified schedule implementation record

## Phase 0 — Pure core primitives — implemented

*Initially introduced without consumers; now used by task parsing, alarm mapping, and recurring-task reconciliation.*

- `AttentionLevel` ordered enum: `hidden < dimmed < normal < device_top_n < device_bleed < device_alarm`.
- `levelAt(now, anchor, glyph, stages, startAfter, prominenceOverride)` — the three-clamp pure function (§ "prominence resolves in three clamps"). Clamps below `device_*` once the glyph is closed.
- `reconcile(rule, now, existingOccurrences) → materializations` — idempotent; materialize occurrences past the watermark, surface superseded-open as missed, advance the watermark.
- `deterministicBranchId(sourceBranchId, anchor, path)` — extend the existing shared FNV-1a `directiveHash` to a valid 20-char id.
- **Cross-platform recurrence engine** — the real work of this phase. `RecurrenceEngine.kt` and `RecurrenceEngine.ts` implement matching next-occurrence logic covering RRULE **and** after-completion. The legacy Android alarm stack still has its separate `RRuleParser`. Everything downstream depends on this being identical on both platforms.

**Done when:** exhaustive unit tests pass both platforms (`:app:testDebugUnitTest`, `npx vitest run`); a golden-vector suite pins `levelAt`/`reconcile`/next-occurrence identical across Kotlin and TS. The original Phase-0 isolation criterion no longer applies after Phase-6 wiring.

## Phase 1 — Directive & attribute parsing — implemented

*Low disruption. Additive to the DSL; existing directives untouched.*

- Task-facing rule directives: `{recur(...)}` (one verb — `after:` named arg for completion-anchored), `{escalate(top_n?, bleed?, alarm?)}` (named-param device levels) — parse to the Phase-0 rule types. Level-first grammar. New value type `DayTimeOffsetVal` + `day_time_offset`/`parse_day_time_offset` builtins.
- Dot-assignment attributes `{.key: value}` for `.due` / `.start` / `.prominence` / `.resolved_at` / `.canceled_at` — formalize the existing `{.path:...}` precedent into a general attribute parser. `.start` is the eligibility gate (former `start_after` directive, demoted to an attribute per the execution-model split — see `docs/mindl-conventions.md` §2).
- `extractTaskConfig(content) → { recurrence, stages, attrs{due,start,prominence,resolved_at,canceled_at}, glyph }` — pure, no writes.

**Done when:** parse/round-trip tests both platforms; a fuzz check that adding these keys leaves all existing directive parsing unchanged. Still fires nothing. *(UI rendering of `{.key:value}` chips is deferred — see design "Open questions".)*

## Phase 2 — The `▣` implied-completion glyph — ✅ COMPLETE

*Low disruption. Same shape as the cancelled-glyph (`⊘`) landing.*

- ✅ `CHECKBOX_IMPLIED = "▣ "` added to `LINE_PREFIXES` + `CHECKBOX_PREFIXES`; `isImpliedLine` predicate folded into `isClosedLine` (the hub) so hiding / sorting / fading / `hopper` cover it for free; `demoteToUnchecked` maps `▣ → ☐`.
- ✅ Renders **dimmed like `☑`** (via `isClosedLine` → `completedLineAlpha` / `rowOpacityStyle`), deliberately **not** the cancelled strikethrough (that stays keyed on `isCancelledLine`).
- ✅ Defensive parity with `⊘`: tap reactivates to unchecked; recycle treats it as a closed, non-recyclable state (new `RecycleState.IMPLIED` / `'implied'`).
- **No `SOURCE_PREFIX_TO_GLYPH` entry** (correcting the original plan): `⊘` itself has no typed source form, and `▣` is set by the Phase-6 cascade, not typed — so mirroring `⊘` faithfully means no typed trigger.
- Cascade behavior was added in Phase 6; the original Phase-2 landing covered only the glyph, filtering, and rendering.

**Done:** prefix/predicate/filter/recycle tests both platforms (green — web 2275, Android unit suite passing). On-device/browser render check still pending a manual pass.

## Phase 3 — The derived `attrs` bag — ✅ COMPLETE (index smoke test pending emulator)

*Medium disruption. First save-path touch.*

- ✅ `attrs: Map` field added to `NoteBranch` (both platforms; Android POJO-mapper auto-reads it, web parses in `noteFromFirestore`). Not projected into `Note` — it lives only on the raw branch.
- ✅ `TaskConfigExtractor.extractAttrs(selfLine)` (both platforms) projects the occurrence *directive* attributes — `{.due}` / `{.start}` / `{.prominence}` / `{.resolved_at}` / `{.canceled_at}` — flattened to primitives (temporals → ISO strings so `attrs.due` sorts). **Glyph / recurrence / escalate are NOT in the bag** — it's the dot-attribute values only.
- ✅ Written **atomically with `content`** on *every* content-write path — `planSave` root+descendant (merge writes, using a `FieldValue.delete()` sentinel when empty to clear stale attrs), plus the full-`set` create paths (`newNoteData`/`createNote`, `createMultiLineNote` nodes, using conditional-include-when-non-empty since `delete()` is invalid in a non-merge set). Since attrs and content are built from the same source line and set in the same op, the bag can't diverge; the 3-way `childrenBase` merge only touches `children`.
- ✅ No extra reads (`extractAttrs` is pure); rides the existing per-batch `recordWrite`.

**Done:** parse→bag correctness both platforms (`extractAttrs` unit tests); a save-path test both platforms proving `attrs` is written in the same op as `content` (atomic, can't diverge) and cleared via the delete sentinel when the directive is removed. Full suites green (web 2283, Android unit passing). **Still pending:** an `attrs.due` **index smoke test** (queryable) — needs the Firestore emulator, not a unit test. This is a derived cache, so a bug degrades queries but cannot corrupt the source of truth.

## Phase 4 — Line-history store — ✅ COMPLETE

*Low disruption. New out-of-tree collection; touches nothing in the note tree.*

- ✅ `LineHistoryRepository` + `LineHistoryEntry` (both platforms), stored **top-level, keyed by branchId**: `lineHistory/{branchId}/occurrences/{occurrenceId}` — parallel to `notes`, since history belongs to the line it's a history of (not a user path). Each occurrence carries a `userId` field; the security rule enforces ownership against the doc and trusts the allowlist for `list` (mirroring the `/notes/{id}/directiveResults` trade-off — no billed `get()` of the parent note, no `.where('userId')` filter, no composite index). **Never hydrated** with the note. ⚠️ **Added a `lineHistory` block to `firestore.rules`** — needs manual deployment via the console (prod rules aren't auto-deployed); not exercised until Phase 6 wires the writer.
- ✅ Deterministic id `occurrenceId = zeroPad16(anchorMs)` — both idempotent (`set` at that id dedups a re-run) **and** anchor-sortable, so a page is `orderBy(__name__).limit().startAfter()` with **no composite index**. Record: `branchId`, `anchorMs`, `glyph`, `due`, `resolvedAt?` (null fields omitted). `firestoreUsage` accounted (`SET` / `GET_DOCS`).
- ✅ **Writer wired in Phase 6** — recurring-task roll appends history; bootstrap attaches the repository on web. Android constructs the repository for its reconciliation flow.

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

## Live recurring-task rollover — 2026-09-09

Open main and embedded editors now schedule the earliest completed-task recurrence deadline on web and Android. Rollover updates the existing line in place and uses the existing history and save paths. Web checks overdue work on focus/visibility restoration; Android cancels the wait below STARTED and catches up on resume. Waits are bounded to recheck wall-clock adjustments. Deadline parsing is memoized against line text, not cursor movement.

Explicit recurring-task checkbox completion stamps its completion time immediately, before save, so `recur(after: "1m")` starts counting at the check. Unchecking disarms the deadline; checking again records a fresh completion time. Other save-time stamping remains the fallback. Web's timer-triggered save explicitly includes the changed main note even before React refreshes its derived dirty flag.

Validation: 2,377 web unit tests passed (one existing refresh-execution divergence skipped); web typecheck/build passed with existing bundle warnings. Compiled changed Android production sources, including the Compose screen and controller, using the cached Kotlin/Compose compiler and ran 34 recurrence/controller/deadline JUnit tests successfully. Full Gradle was blocked by sandbox socket permissions even with an isolated writable cache. Added `web/e2e/LiveRecurrence.spec.ts` for main/embedded rollover and reload; browser execution was blocked by the sandbox's dev-server port restriction. Android device checks remain pending.
