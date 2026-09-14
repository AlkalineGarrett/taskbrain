# Phase 7 manual verification

**Collapse controls superseded:** use [band-collapse manual verification](band-collapse-manual-verification.md) for band controls. References below to Show/Hide or Show completed describe the earlier verification protocol.

> The visibility-band revision supersedes the original in-place collapse and tap/open recurrence timing below. Preserve these recorded findings; use [the revised cases](visibility-bands-manual-verification.md) for new verification.

Verify start gates, prominence overrides, and their interaction with editing and recurrence. The results below preserve the initial web main-note run. Fixes for the reported issues are implemented; the revised cases still need a fresh run on all four surfaces. Implementation semantics: [task prominence](task-prominence.md).

## Setup and results

Use the updated web and Android builds. Create a disposable note with a plain title and paste test tasks **below the title**; the title is deliberately never hidden.

For timed cases, replace the example timestamp **before pasting** with the local date/time specified by the case. The examples are valid syntax, but their dates are not relative to when you run this checklist. Dates and times use the device/browser's local time zone.

Test each core case in these four surfaces:

- **WM:** web, main note.
- **WE:** web, embedded note.
- **AM:** Android, main note.
- **AE:** Android, embedded note.

To create an embedded test surface, create a host note and insert a view directive pointing at the test note. For example, replace `TEST_NOTE_ID` with the actual note ID in `{view(note(id: "TEST_NOTE_ID"))}`. Keep the host open during live-transition checks. Reset or duplicate the test note between runs so a previous completion or reveal does not affect the next result.

Enable **Show completed** unless the case says otherwise. Save the fixture before timed tests unless instructed otherwise. A hidden summary's count follows the existing outline grouping; do not assume every descendant counts as a separate top-level task.

Record ✓, failure reference, or N/A in each cell. Add build/commit and device/browser information here:

- Build/commit:
- Browser:
- Android device/version:
- Time zone:
- Date:

| Case | WM | WE | AM | AE |
|---|---|---|---|---|
| 1. Live absolute start | ADJ | | | |
| 2. Resume past a deadline | ok | | | |
| 3. Date-only gate | ADJ | | | |
| 4. Due-relative start and due edits | ok | | | |
| 5. Prominence choices and gate precedence | ok | | | |
| 6. Temporary reveal | FAIL | | | |
| 7. Hidden subtree and title exception | FAIL | | | |
| 8. Completed/deferred filtering and gutter | ADJ | | | |
| 9. Focus and selection when hiding | PARTIALLY UNACHIEVABLE | | | |
| 10. Directive edits, undo, and persistence | ok | | | |
| 11. Recurrence resets the override | ok | | | |
| 12. Unsupported/unanchored attributes | FAIL | | | |


## Initial web main-note findings

These observations and the matrix above describe the pre-fix build.

Case 1. **Adacent problem**: there should also be a hide button once a hidden element has been shown. The only way to hide now is to completely close the note and re-open it.
Case 3. **Adacent problems**:
* A pasted line that should be hidden shouldn't become hidden until save (this is just like checkbox checking). Underwise the line immediately disappears and there is no way to do further edits.
* The directive editor shouldn't be grayed out for a grayed out line (dimmed, or hidden & shown)
Case 6. **FAIL**: the hidden & re-shown line hides as soon as I start typing, instead of when focus leaves or save happens, so edits are impossible.
Case 7. **FAIL**:
* when a parent is shown, the children aren't shown as dimmed.
* when I hit enter after one of the undimmed children, a following hidden line appears after the child. This new line's show state is inconsistent with the parent / peer that it was just created next to.
Case 8. **Adjacent**:
* If this is the starting point:
```text
☐ 1
☐ 2
☐ Deferred {.prominence: "hidden"}
☐ Visible sibling
☑ Completed
```
Then When "Visible sibling" is moved up, it jumps above the 2, instead of swapping places with the Deferred line
Case 9. Subcases 3 and 4 are not acheivable because of pre-existing focus logic, and should be dropped from the cases.
* It is weird behavior for clicking on "show" for a hidden group to only show some of them because of a separate setting. Instead, hidden and complete items shouldn't be groupable - they should be different kinds of hidden groups.
Case 12. **FAIL**: unsupported values show as green, but should be marked as unrecognized


## 1. Live absolute start

```text
☐ Live release {.start: parse_datetime("2026-09-13 13:41:00")}
☐ Visible neighbor
```

1. Set the start to about one minute from now, then paste and save.
2. Keep this editor open without navigating, refreshing, saving again, or clicking Show.
3. Watch it across the deadline.

**Expected:** the first task starts hidden behind a “hidden · Show” summary. It appears at the deadline while the neighbor remains visible. Its text and checkbox state stay unchanged. The transition does not make the note dirty. In embedded mode, the host remains open throughout.

## 2. Resume past a deadline

Use case 1 with a fresh start about one minute ahead.

1. Before the deadline, switch away from the browser tab/window, or background/lock Android.
2. Wait until the deadline has passed.
3. Return to the same editor without navigating away from the note.

**Expected** the task becomes visible on resume. No manual refresh, duplicate row, or content change is needed.

## 3. Date-only gate

```text
☐ Date gate {.start: parse_date("2026-09-14")}
```

1. Paste with tomorrow's local date. Keep editing, then move to another line: the pasted task stays visible until save.
2. Save: expect hidden. Reveal it and open the directive editor: its controls should be fully opaque.
3. Edit the directive to today's local date and confirm: expect visible. Save and reopen.
4. Repeat the directive-editor opacity check on a task with a dimmed override.

**Expected:** a date-only start releases at local midnight, not at the current time of day or UTC midnight. Today's task stays visible after reopening. Optional midnight boundary testing is listed below.

## 4. Due-relative start and due edits

```text
☐ Relative gate {.due: parse_datetime("2026-09-13 13:53:00")} {.start: parse_day_time_offset("-1m")}
```

1. Set due about two minutes ahead: the task should be hidden.
2. Keep the editor open until one minute before due: the task should appear.
3. Change due to about five minutes ahead and confirm: the task should hide again.
4. Reveal it and remove the due attribute while keeping the relative start attribute.

**Expected:** the start follows due edits. Without a valid due anchor, the relative start has no effect and the task stays visible. The start expression itself is retained.

## 5. Prominence choices and gate precedence

```text
☐ Normal {.prominence: "normal"}
☐ Dimmed {.prominence: "dimmed"}
☐ Hidden {.prominence: "hidden"}
☐ Gated normal {.start: parse_datetime("2026-09-13 13:55:00")} {.prominence: "normal"}
☐ Gated dimmed {.start: parse_datetime("2026-09-13 13:55:00")} {.prominence: "dimmed"}
```

1. Set both starts about one minute ahead.
2. Compare the rows before and after that deadline without using Show.
3. Reveal the manually hidden task and change its override to normal.

**Expected:** normal is fully visible, dimmed is faded but editable, and hidden is summarized. Both gated tasks remain hidden before start regardless of override. At start, one becomes normal and the other dimmed. The ungated hidden override does not expire on its own. Changing it to normal restores visibility.

## 6. Temporary reveal

```text
☐ Parked {.prominence: "hidden"}
☐ Neighbor
```

1. Save, then click/tap the hidden summary's Show action.
2. Inspect the revealed task without editing it.
3. Reopen the note; repeat using a browser reload or closing/reopening the Android editor.
4. Reveal again, then change the task's prose without removing the hidden attribute. Continue typing: it must remain editable.
5. Move focus to the neighbor: the edited task hides. Repeat, saving while still editing: it hides on save.
6. Reveal again, then use Hide without closing the note. With two separate revealed groups, Hide should affect only the clicked group.

**Expected:** Show reveals the task without changing its attribute or making the note dirty. It is hidden again after reopening. An untouched reveal survives focus changes. Editing keeps the task visible until focus leaves its revealed subtree or save occurs. Hide ends the selected group's reveal immediately. Removing the hidden attribute instead makes it remain visible.

## 7. Hidden subtree and title exception

Create this structure using the editor's indentation command for the two child lines:

```text
☐ Parent {.prominence: "hidden"}
    ☐ Child
    • Child detail
☐ Sibling
```

☐ Parent
    ☐ Child
    • Child detail
☐ Sibling

1. Hide the parent, then reveal its summary.
2. Confirm that every revealed descendant is dimmed and the sibling is unaffected.
3. Press Enter after Child: the new child stays visible and dimmed alongside its peers. Edit it, then save and reveal again to check its content and indentation.
4. In this disposable note only, add `{.prominence: "hidden"}` to the title.

**Expected:** hiding the parent also hides its subtree. Show reveals and dims that subtree, including children added while editing. The sibling remains visible. The title remains visible even with a hidden override. No line IDs, indentation, or text are lost.

**Fixture note:** the spaces above illustrate structure; use actual editor indentation rather than relying on pasted spaces to create parent/child relationships.

## 8. Completed/deferred filtering and gutter

```text
☐ 1
☐ 2
☐ Deferred {.prominence: "hidden"}
☐ Visible sibling
☑ Completed
```

1. Turn Show completed off.
2. Move Visible sibling up once: it should swap with Deferred, remaining below 2. This also puts Deferred next to Completed; verify they have separate hidden summaries. Reveal the scheduled summary.
3. Turn Show completed on, then off again.
4. Select the visible sibling using the gutter. Repeat with adjacent and indented completed/deferred groups above it; each summary must have its own aligned gutter target.

**Expected:** scheduled-hidden and completed items never share a summary. Show reveals the entire scheduled group; completed items retain their separate control. The completed task appears only when Show completed is enabled. Summary heights and gutter targets remain aligned: selecting the sibling selects that sibling, not a hidden neighbor. Toggling completed visibility does not remove scheduling attributes.

## 9. Focus and selection when hiding

1. Start with a visible task and a visible neighbor.
2. Place the caret in the task, then add/confirm `{.prominence: "hidden"}`. - ok
3. If the task remains focused, verify it stays editable until save or focus moves away. After it hides, type a short marker and inspect which line receives it.

**Expected:** focus moves to a visible line, and stale selection is cleared. Typing does not modify an invisible task. Android must not crash, repeatedly summon the keyboard, or loop through focus changes. Embedded behavior should remain confined to the appropriate editor.

## 10. Directive edits, undo, and persistence

```text
☐ Editable {.prominence: "normal"}
```

1. Change normal to dimmed in the directive editor and confirm.
2. Undo, then redo.
3. Change to hidden, reveal it, then remove the prominence attribute.
4. Save and reopen after each final state you want to check.
5. Repeat with a start directive, changing its timestamp from future to past.

**Expected:** confirmed changes update the display, with hiding deferred while the line is being edited or held as an unsaved paste. Undo/redo restores the prior text and corresponding display. Saving/reopening retains the attributes and their effects. Surrounding prose and line identity remain intact. A clock-only transition or Show action does not create a content undo step.

## 11. Recurrence resets the override

```text
☐ Repeat {.prominence: "dimmed"} {recur(after: "1m")} {.start: parse_day_time_offset("-10s")}
```

1. Enable Show completed, save, and check the task.
2. Keep the editor open for at least one minute.
3. Inspect the new occurrence's text and display, then save/reopen.
4. Repeat with a hidden override: reveal the task to check it. It may hide again when checking changes its text; leave the editor open and watch for rollover.
5. As an edge case, put both `{.prominence: "dimmed"}` and `{.prominence: "hidden"}` on the same recurring line and repeat.

**Expected:** completion starts the interval immediately. Rollover resets the glyph to unchecked, advances due, clears resolved-at, and removes **all** prominence assignments. The start expression remains. The next occurrence appears with computed prominence, and the line ID stays the same. The old override must not return after save/reopen.

## 12. Unsupported/unanchored attributes

```text
☐ Missing due {.start: parse_day_time_offset("-1d")}
☐ Unsupported start {.start: "tomorrow"}
☐ Unknown prominence {.prominence: "unknown"}
☐ Device level is not a render override {.prominence: "device_alarm"}
```

**Expected:** these tasks remain visible and editable; unsupported values do not hide them or crash the editor. Each unsupported value is marked unrecognized (error styling, not green success). The relative start without a due anchor instead asks for a separate `.due` directive on the same line: add one with a date or datetime and confirm the error clears without changing the start directive. For unsupported values, correct the value in its editor and confirm the error clears. Malformed DSL syntax should continue to display its ordinary parse error.

## Additional integration checks

- [ ] **Cross-device synchronization:** open the same note on web and Android. Save a future start or dimmed override on one, verify the other reflects it, then remove it and save. With a shared future start and matching time zones, both should release without another write at the deadline.
- [ ] **Hopper:** embed a hopper containing a deferred item among its selected tasks. Verify the task's scheduling gate applies, release/reveal does not expose unrelated items excluded by the hopper window, and edits still save to the backing note.
- [ ] **Reveal follows identity:** reveal a hidden task, reorder it among same-level siblings, and verify reveal does not jump to a different task. Text edits remain visible while focus stays inside the revealed subtree; leaving it after edits or saving ends reveal. A simple same-level move should not transfer reveal to its former index.
- [ ] **Ordinary editing regression:** split, indent, move, undo, and save visible lines around hidden summaries. Check line IDs, text, and gutter alignment after reopening.

## Optional controlled-clock checks

Use an emulator or test browser environment where you can control time and time zone.

- [ ] **Backward clock:** after a gate has released, move the clock back before start. Resume the app/tab or wait at most one minute. The gate should hide the task again. Advance past start and confirm a second release.
- [ ] **Local midnight:** cross midnight with a date-only start. Confirm release at local midnight without navigation.
- [ ] **DST:** in `America/Los_Angeles`, use due `2027-03-15 08:00:00`. Compare starts `parse_day_time_offset("-2d")` and `parse_day_time_offset("-48h")`. The first releases March 13 at 08:00 local; the second at 07:00 local. The calendar-day case preserves wall-clock time across the spring-forward transition.

Device alarm firing and driver migration belong to Phase 8. A successful Phase 7 display check does not establish that `escalate(...)` is wired to the alarm driver.

## Failure record

For each failure, record:

- Case and surface (WM/WE/AM/AE):
- Exact task text and outline structure:
- Local date/time and time zone:
- Steps, expected result, and actual result:
- Whether Show completed or temporary reveal was enabled:
- Whether save/reopen changes the result:
- Screenshot/recording or relevant log:
