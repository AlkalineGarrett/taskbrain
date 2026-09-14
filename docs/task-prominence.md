# Visibility bands and task prominence

Main and embedded editors on web and Android group each parent's children into **FUTURE → ACTIVE → HIDDEN → COMPLETED**. HIDDEN is collapsed by default; FUTURE and COMPLETED are expanded by default. All three support sticky collapse. ACTIVE never collapses. The note’s three-dot menu controls context defaults; band chevrons set parent-specific overrides. Legacy completed preferences are migrated on first open. The title stays visible. Save materializes the stable partition; FUTURE sorts by occurrence time, with the soonest nearest ACTIVE. Blank spacer lines remain ordering barriers.

## Scheduling and band membership

A due date supplies a default escalation curve: hidden until local midnight at the start of its due day, then normal. Such tasks appear in FUTURE while waiting, with lavender-gray text. A declared `.start` or `{escalate}` supplies its own reveal point:

```text
☐ File report {.due: parse_date("2026-10-05")}
☐ Call Alex {.start: parse_datetime("2026-10-01 09:00:00")}
☐ Prepare report {.due: parse_datetime("2026-10-05 09:00:00")} {.start: parse_day_time_offset("-2d")}
```

Dates resolve at local midnight. Relative calendar days preserve wall-clock time across daylight-saving transitions; hours/minutes/seconds are elapsed durations. A relative start follows edits to due. Missing due produces the diagnostic `relative .start also needs .due to be set`; due may be supplied by another directive on the same line. Unsupported attribute types and unknown prominence values are marked unrecognized.

Upcoming reveal points place a line in FUTURE, even with a normal override. After reveal, manual prominence overrides the curve, which is capped at normal for the editor:

```text
☐ Optional reading {.prominence: "dimmed"}
☐ Parked task {.prominence: "hidden"}
☐ Important task {.prominence: "normal"}
```

Dimmed and normal tasks are ACTIVE. Manual hidden tasks without an upcoming reveal point are HIDDEN. Non-recurring terminal glyphs (☑, ▣, ⊘) are COMPLETED. Recurring terminal occurrences advance at save instead of leaving their backing branch in COMPLETED.

## Save and clock behavior

Checkbox changes stay in place until save. Checking then unchecking before save writes no timestamps or history. Save stamps resolution, advances terminal recurring tasks, records their finished occurrence, and applies band ordering. A recurring task completed early advances beyond its existing due anchor. Recurrence rollover clears occurrence prominence and reactivation overrides while preserving the authored start expression.

Opening and live clock checks only update time-dependent attention and band placement; they never complete or advance occurrences. FUTURE arrivals drop into ACTIVE with a distinct blue highlight for five seconds. Web catches up on focus/visibility restoration; Android on lifecycle resume. Rechecks are bounded to one minute. Display reordering preserves line identity and focus and does not make an otherwise clean session dirty.

## Persistent band collapse

Each collapsed band has a summary with a chevron at the right edge. Expanded groups have no summary row; the rotated chevron sits at the right edge of the first line. A collapsed parent includes its descendants. The title and hopper's next-N boundary remain protected. Completed and scheduled bands have separate summaries. Real completed lines and recurring occurrence views share their parent's completed setting.

A toggle persists across editing, focus changes, saves, and reopening. Expanded HIDDEN descendants, including inserted children, inherit dimming. Draft changes to band membership take effect on save; pasted and newly created lines remain editable until save. Directive editor controls remain opaque and errors are selectable while the editor is open.

Settings belong to the viewing user and top-level open note, including nested embeds. Resolution walks rendered ancestors to the nearest explicit setting for that band, then the context default, then collapsed for HIDDEN or expanded for FUTURE/COMPLETED. The device key is currently `default`; the per-device fallback seam is implemented without device identity. See [band collapse settings](band-collapse-settings.md) for persistence and migration.

If a collapse hides the focused line, focus moves to a visible line and stale selection is cleared. Moving a visible sibling still swaps with an adjacent collapsed sibling.

## Recurring occurrence views

`↺` marks recurring tasks in every band; `⧖` marks future one-shot tasks and disappears on activation. These markers are render-only. FUTURE checkboxes remain interactive.

Each recurring branch's newest history record projects into its sibling group's COMPLETED band. The view uses current prose with the historical glyph, due, and resolution timestamp. It uses the embedded view renderer outside the host editor's line list; it creates no branch. Older occurrences remain available through paged history.

Unchecking the ghost stages a reversal. Rechecking before save cancels that draft. Saving deletes that newest history record and restores its due and unchecked glyph on the backing branch; the prior history record becomes the ghost. A save-generated `.reactivated_at` timestamp keeps the restored occurrence ACTIVE without rewriting its authored start rule. This occurrence override is removed on its next advance. History append/delete and the corresponding branch update share an atomic write batch.

Device escalation is unchanged by editor prominence. The Android alarm driver and server materializer remain separate planned work.
