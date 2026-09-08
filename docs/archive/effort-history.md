# TaskBrain — Feature Progress over Effort Time

A coarse-grained map of what got built, plotted against **effort time** (weeks actually
spent working) rather than calendar time.

## Method

- Source: all 475 commits, `2025-12-24` → `2026-08-30` (249 calendar days).
- **Effort time** collapses idle stretches: the gap between two consecutive commit days
  counts as worked time only if it is ≤ 3 days apart (i.e. at most two commit-free days
  between commits, to absorb a single commit that spans a couple of days). A gap of 3+
  commit-free days is treated as "not working" and contributes zero.
- Result: **~18.0 effort-weeks** (126 effort-days) out of 249 calendar days — roughly
  half the calendar was idle.
- Work happened in **8 bursts** separated by real breaks:

| Burst | Calendar | Effort weeks | Break after |
|---|---|---|---|
| 1 | Dec 24 – Jan 2 | 0.0 → 1.3 | 16 days |
| 2 | Jan 18 – Feb 1 | 1.3 → 3.3 | 34 days |
| 3 | Mar 7 – Apr 13 | 3.3 → 8.6 | 5 days |
| 4 | Apr 18 – Apr 20 | 8.6 → 8.9 | 4 days |
| 5 | Apr 24 – May 19 | 8.9 → 12.4 | 5 days |
| 6 | May 24 – Jun 1 | 12.4 → 13.6 | 53 days |
| 7 | Jul 24 – Aug 24 | 13.6 → 18.0 | 6 days |
| 8 | Aug 30 | 18.0 | — |

Only coarse features are listed. Anything that was a sub-week polish item was folded into
its surrounding theme unless it was genuinely transformative on its own.

## Effort timeline (each block ≈ 1 effort-week)

```
wk:  0    2    4    6    8   10   12   14   16   18
     |----|----|----|----|----|----|----|----|----|
[Foundation      ]
     [Editor + Alarms v1 ]
          [Mindl DSL + Views ]
                    [Web app + live sync]
                    [Alarm maturity ]
                     [Hierarchy + show-completed]
                        [Line-identity + data-loss hardening]
                            [Embedded/inline editing parity]
                                 [Save-path robustness + universal ids]
                                    [Firestore efficiency + save refactor]
                                       [IME/sync-engine + DSL-parity hardening]
                                              [Schema vocabulary rename]
                                                 [Hopper: structural hierarchy    ]
                                                                  [Hopper directive]
                                                                   [Editor polish + consolidation]
                                                                            [Unified schedule*]
```
\* in progress at the time of writing.

## Coarse features, in effort order

### 1. Foundation — Firebase-backed note app  (wk 0.0 – 1.3, Dec 24 – Jan 2)
Bootstrapped the Android app, migrated to Jetpack Compose, added Firebase auth and
per-note Firestore persistence, built the note-list + current-note views, moved from a
single note to **multi-line "composed" notes** persisted line-by-line, and made the first
call out to an AI model to transform note content. This is the app's skeleton.

### 2. Rich block editor  (wk 1.3 – 2.0, Jan 18 – 23)
A real structured-text editor: asterisk→bullet and bracket→checkbox conversion, pasting
formatted bulleted lists, indent/unindent, a selection gutter with a command bar
(bullets/checkboxes/indent), undo/redo, moving line groups up/down, multi-tab notes with
caching, and soft-deletion of notes. Abandoned `BasicTextField` for lower-level control.

### 3. Alarms & notifications v1  (wk 1.3 – 1.6, Jan 18 – 20)
A 6-phase alarm engine with system notifications, scheduling-failure warnings, autosave,
and a red lock-screen surface inscribing the soonest alarms. (Matured substantially in
feature 6.)

### 4. Mindl DSL + directives + views  (wk 2.1 – 3.3, Jan 24 – Feb 1)
The transformative one: designed and named a typed embedded language (**Mindl**) — literals,
date/time and string builtins, patterns, find, note properties/operations, lambdas, sort —
runnable as inline `{...}` **directives**. Then a **view system**: directives that render
computed sub-notes, with dependency analysis, time-based refresh, a multi-phase cache,
Firestore-persisted results, inline editing of viewed notes, and mutation handling.

### 5. Web app + live cross-platform sync  (wk 3.3 – 4.1, Mar 7 – 12)
Stood up the **web client** on the shared Firestore backend with directive rendering, DSL
caching, and the view system at parity — then **real-time sync** between web and mobile,
cross-line selection, and web copy/cut/paste. Also added a scheduled-execution system for
directives. TaskBrain becomes cross-platform here.

### 6. Alarm system maturity  (wk 3.7 – 4.9, Mar 10 – 18)
Tappable/editable alarm icons and dialogs, done/cancelled/past-due overlays, **recurring
alarms** (fixed schedule + relative interval) with editable recurrence times and
terminate-recurrence controls, a centralized `AlarmStateManager` for transitions, and
DST-safe recurrence by replacing absolute times with `TimeOfDay`.

### 7. Hierarchical notes + show-completed  (wk 4.6 – 4.7, Mar 16 – 17)
Notes became a **true tree keyed by indentation**, plus a "Show Completed" toggle to hide
checked lines. Small in effort, foundational in consequence — the hierarchy underpins most
later work.

### 8. Line-identity model & data-loss hardening  (wk 5.1 – 6.0, Mar 20 – 26)
The "major change": every line carries a tracked **note id in memory**, preserved across
splits (longest-text-wins) and merge/re-split. Fixed a save race that lost data, hardened
alarm-on-unload, keyed directive caches by stable id instead of line position, restricted
Firestore access per user, and deleted the legacy UUID/L2-cache paths. Start of the long
identity-stability arc.

### 9. Embedded / inline note editing parity  (wk 6.4 – 7.6, Mar 29 – Apr 6)
Made editing an **embedded note inside a view** behave exactly like the main editor on both
platforms — note ids, focus/selection, checkbox sort-on-save, alarm creation, invalid-
directive editing — plus a **search** feature and live cross-platform sync for embedded
notes. Removed `NoteLineTracker` in favor of `EditorState` as the single identity source.

### 10. Save-path robustness & universal line ids  (wk 8.0 – 9.0, Apr 9 – 25)
Unified save/undo-redo and embedded editing across platforms, auto-fixed note cycles, made
the app **offline-friendly**, and closed a series of note-loss / note-id-loss routes in the
save path. Landed the rule that **all lines have ids, including empty ones**.

### 11. Firestore efficiency + save-pipeline refactor  (wk 9.1 – 10.1, Apr 26 – May 3)
Instrumented every Firestore read/write with a usage report, switched to **saving only
changed lines**, stopped orphaning deleted lines, and did the **8-phase save refactor**
plus a broad cross-platform refactor of `EditorController`/parser, backed by new emulator
tests. Efficiency became a tracked, first-class concern.

### 12. IME / sync-engine + DSL-parity hardening  (wk 10.3 – 11.9, May 4 – 15)
Added a Playwright web suite; the **IME buffer→controller refactor** (stages 0–5,
eliminating `EditingBuffer` so the controller is the sole state, bound to line id not
index); robust deletion via per-line deletion uuids; drag-select; a **`DeltaPullEngine`**
for far fewer reads; then **DSL cross-platform parity** (schema-driven argument binder,
conformance harness), the **line-id stability catalog** with torture tests + runtime
assertions, and note-by-id / deep-link / link directives.

### 13. Schema vocabulary rename  (wk 12.6 – 13.4, May 25 – 30)
A deliberate, staged rename toward the **three-type model** (`Note` / `NoteBranch` /
`NoteLine`) and `noteId` → `branchId` throughout, including alarms and test factories.
Transformative for the codebase's conceptual clarity even though it ships no user feature.

### 14. Hopper: structural hierarchy  (wk 13.6 – 15.4, Jul 24 – Aug 6)
Reworked hierarchy so **`parentBranchId` is the source of truth** (not tab layout), landed
under a dual-write oracle with a persistent mismatch store and real-data soak. Alongside:
cold-start snapshot speed-ups, and the **editor index→line-id refactor** (stages 1–7 —
focus, layout cache, render rows, hidden/checked sets, op APIs, undo grouping all keyed by
line identity). Then session-ified the main editor to share one `EditSession`.

### 15. Hopper directive  (wk 15.4 – 15.7, Aug 6 – 8)
The headline **hopper**: a DSL builtin surfacing a queue view (read-only then editable),
`branch()` child-note hoppers, and **local-first** note writes with no read-your-own-write
round-trip. Small effort, transformative feature.

### 16. Editor polish & consolidation  (wk 16.0 – 17.6, Aug 10 – 21)
Cancelled task state (⊘) at parity, switched DSL delimiters from `[...]` to `{...}`,
replaced branchId sentinels with **real ids at creation** (`savedBranchIds`), the
**single-source main+embedded editor shell**, `once{}` directive unification, self-echo
guards, line numbers, large-note perf, caret/drop-cursor fixes, and URL-opening. Codified
the position-is-not-identity and local-first invariants in `CLAUDE.md`.

### 17. Unified schedule  (wk 17.6 – 18.0, Aug 24 – 30) — *in progress*
Began the **attention-over-time** model unifying alarms, deferral, and recurrence:
`AttentionLevel`/`levelAt`, a zone-aware recurrence engine, `recur`/`escalate` DSL parsing,
the **⊡ implied-completion** glyph as a third closed state, a per-branch `attrs` cache and
append-only `lineHistory` store, an alarm→model conformance oracle, and the parent-clear
completion cascade. This is where the project currently stands.

## Reading the shape

- **~18 effort-weeks** delivered roughly **17 coarse features** — a steady cadence of one
  substantial capability every ~1 effort-week.
- Two long calendar gaps (34 days after burst 2, 53 days after burst 6) dominate the
  idle time; the actual working bursts were dense.
- The back half (wk 8 onward, ≈ Apr–Aug) is **less about new user features and more about
  correctness infrastructure** — identity stability, save robustness, Firestore efficiency,
  schema renames — the groundwork the hopper and unified-schedule features then build on.
