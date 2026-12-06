# Band collapse manual verification

> **Superseded (2026-12-06)** by automated tests and a short manual list — see [visibility-bands test plan](visibility-bands-test-plan.md). Kept for reference only.

Run on web and Android. Save fixtures before checking collapse; draft band changes take effect at save.

```text
Band test
☐ Future {.start: parse_datetime("2099-01-01 09:00")}
☐ Active
☐ Hidden {.prominence: "hidden"}
	☐ Child
☑ Completed
```

1. **Controls:** The note menu offers Collapse future, hidden, and completed, with their current default states. There is no Active collapse option. Each collapsed summary has a chevron at the right edge. Expanded groups have no summary row; their first line has the rotated chevron at the same right edge. No Show/Hide text remains.
2. **Persistence:** Collapse a band using the caret on its first line. Save, navigate away, reopen, and refresh/restart. It stays collapsed. Expand it, edit a child, move focus, save, and reopen: it stays expanded.
3. **Inheritance:** Add two active parents with future, hidden, and completed children. Change a context default. Override one parent's band using its chevron. Only that subtree overrides the default, independently for each band. Add a nested parent and override its band; its nearer setting wins.
4. **Embeds:** Open N containing a view of A, where A contains a view of B. N's defaults apply throughout. Override a band inside A/B while viewing N. Open A/B directly: their separate context settings apply. Return to N: its embedded override persists.
5. **Retention:** Remove an embedded view or move a branch out of the context, save, and restore it. Its prior setting reapplies. Unrelated branches never inherit the dormant entry merely because it exists.
6. **Occurrence views:** Complete a recurring task and save. Check a completed band containing only its ghost, then one containing ghosts and ordinary completed tasks. Both collapse/expand with one parent setting; mixed collapsed bands have one summary with a combined count; expanded bands have one caret on their first line. Reversing a ghost still stages a normal save-time recurrence reversal.
7. **Layout and focus:** Check gutter alignment around first lines of expanded groups, collapsed summaries, and recurring ghosts at several nesting depths. Future rows and summaries retain the lavender-gray color. Collapse a band containing the focused line: focus moves to a visible line, with no stale selection. Directive editors on dimmed rows remain opaque.
8. **Drafts and deadlines:** Paste a hidden/future/completed line into an expanded editing area: it stays editable until save. Set a start one minute ahead, save, and collapse FUTURE. At the deadline the task becomes ACTIVE without navigation, preserving the future-collapse preference for other future tasks.
9. **Migration and sync:** Open an existing note whose legacy completed preference was false. It starts collapsed and remains so after migration/reopen. An already-set completed display preference wins over the legacy flag. With two sessions signed in as the same user, toggles sync; a different user has independent settings. Inspect FirestoreUsage for displaySettings reads/writes.
