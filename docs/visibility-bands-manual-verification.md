# Visibility bands — manual verification

Status: pending browser/device verification. Run each case in web main, web embedded, Android main, and Android embedded editors. Use a disposable note. Record failures with platform, surface, exact text, and save/focus actions. The earlier [Phase 7 findings](phase-7-manual-verification.md) remain preserved.

| Case | Web main | Web embedded | Android main | Android embedded |
|---|---|---|---|---|
| 1. Band partition and stable ordering | Pending | Pending | Pending | Pending |
| 2. Default due curve and explicit start | Pending | Pending | Pending | Pending |
| 3. Collapse, Show, Hide, and preferences | Pending | Pending | Pending | Pending |
| 4. Edit/paste reveal stability | Pending | Pending | Pending | Pending |
| 5. Save-only completion and mistaps | Pending | Pending | Pending | Pending |
| 6. Recurring history projection | Pending | Pending | Pending | Pending |
| 7. Ghost reversal and prior history | Pending | Pending | Pending | Pending |
| 8. Live arrival, focus, and highlight | Pending | Pending | Pending | Pending |
| 9. Nested projections and gutter alignment | Pending | Pending | Pending | Pending |
| 10. Save failure/retry and cross-client sync | Pending | Pending | Pending | Pending |

## 1. Band partition and stable ordering

Paste this note, then save. Adjust future dates if necessary.

```text
Bands
☐ Active A
☐ Hidden A {.prominence: "hidden"}
☐ Future soon {.due: parse_date("2099-10-01")}
☑ Done A
☐ Active B
☐ Future far {.due: parse_date("2099-11-01")}
☐ Hidden B {.prominence: "hidden"}
⊘ Done B
☐ Dim {.prominence: "dimmed"}
☐ Future middle {.due: parse_date("2099-10-15")}
```

Expect title, Future far/middle/soon, Active A/B/Dim, Hidden A/B, Done A/B. Everything is shown initially. Repeat the mix under a parent: only siblings reorder, children stay with parents. Insert a blank spacer: lines do not cross it. Make an ACTIVE line hidden and save: it leads HIDDEN. Remove a hidden override and save: the restored line trails ACTIVE.

## 2. Default due curve and explicit start

A task due tomorrow is FUTURE even without `.start`; one due today is ACTIVE. A date-only due behaves like a datetime due at local due-day midnight. An explicit future start overrides today's due; a past start overrides tomorrow's due. An explicit escalation curve controls its own reveal point. Normal prominence cannot defeat an upcoming start. Manual hidden with no upcoming reveal remains HIDDEN. Invalid attributes show unrecognized diagnostics; relative start without due says `relative .start also needs .due to be set`.

## 3. Collapse, Show, Hide, and preferences

Open the note’s three-dot menu and toggle Show future, Show active, Show hidden, and Show completed separately. No inline filter checkboxes should appear in the note. For embedded band preferences, open the backing note to change its menu settings, then return to the host. Each sibling group has an appropriately named/count summary; completed and scheduled bands do not merge. Show opens the whole selected group; Hide closes it again. Test a COMPLETED group containing only recurring ghosts and one containing both ghosts and ordinary completed tasks. Reopen and confirm per-note preferences persisted; a different note retains its own preferences. Collapsing a parent subsumes its descendants. Hopper next-N behavior remains intact.

## 4. Edit/paste reveal stability

Reveal a collapsed parent and edit its child. The whole subtree is dimmed, including a new child inserted with Enter. The directive editor stays opaque; an opened error is selectable without closing the editor or losing a draft. Typing does not immediately hide the line. Group blur/save/Hide ends the edit reveal. Paste a hidden or future line and continue editing: it remains visible until save. Move a visible sibling up across a collapsed sibling: it swaps with that sibling.

## 5. Save-only completion and mistaps

Check a one-shot and a recurring task, including tasks in FUTURE. Before saving only glyph/cascade/fade changes; positions, due, history, and ghost count stay unchanged. Uncheck before saving: no timestamps, rollover, or history are written. Check again and save: one-shot moves to COMPLETED; recurring task advances/reset immediately. Repeat with canceled and implied-complete recurring glyphs: history preserves the chosen terminal glyph.

## 6. Recurring history projection

Use `☐ Ping {recur(after: "1m")}`. Check and save. The real branch retains its ID, becomes unchecked with its next due, and displays ↺. Exactly one dimmed history view shows ↺ plus its historical terminal glyph and timestamps in the sibling COMPLETED band. Complete another occurrence and save: only the newest ghosts. Edit current prose: the ghost uses that prose with historical timestamps. Markers never appear in copied/saved source text. Future one-shot rows show ⧖; all recurring rows show ↺.

## 7. Ghost reversal and prior history

After at least two saved completions, uncheck the ghost. Before save it stays in place and the real branch remains unchanged. Recheck it: no-op after save. Uncheck again and save: newest history is removed, the branch returns to that occurrence's due in ACTIVE, and the previous history record becomes the ghost. Repeat for a task completed early while FUTURE, including a due-relative start rule. Its authored start remains unchanged; `.reactivated_at` records the occurrence override. Complete again: reactivation clears and the next occurrence follows the original curve.

## 8. Live arrival, focus, and highlight

Set start approximately one minute ahead. Keep the note open with another line focused. On arrival the FUTURE line moves down into ACTIVE without navigation, with a distinct blue highlight that clears after five seconds. Focus stays on the same line ID. No save is triggered and an otherwise clean note remains clean. Unsaved checkbox/text changes are preserved. Test two tasks whose due order differs from start order. Background/resume across a deadline, then open a note last saved before a deadline: arrival catches up. One-shot ⧖ disappears; recurring ↺ remains.

## 9. Nested projections and gutter alignment

Create recurring tasks at root and child levels, including a recurring parent with a recurring last child. Complete/save several times. Each ghost stays in its own sibling COMPLETED group, child ghosts before parent-group ghosts. Add spacers and collapsed parents. No synthetic branch IDs or host line numbers appear for ghosts. Clicking/dragging in the gutter beside controls or projections does not select an unrelated line. Add/remove history and toggle bands: main and embedded gutter heights remain aligned.

## 10. Save failure/retry and cross-client sync

Using an emulator or controlled network interruption, fail a save after staging recurrence advancement or reversal. Retry: branch state and the corresponding history append/delete converge together, without duplicate history or another advance. Restore connectivity and open on the other platform: order, preferences, current occurrence, and newest ghost agree. Device alarm behavior is outside this work order.
