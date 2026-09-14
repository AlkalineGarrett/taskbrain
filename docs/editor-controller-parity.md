# EditorController Parity (Android ↔ Web)

Both platforms ship parallel `EditorController` implementations:

- **Android:** `app/src/main/java/org/alkaline/taskbrain/ui/currentnote/EditorController.kt`
- **Web:** `web/src/editor/EditorController.ts`

This doc tracks the public/internal API of each so cross-platform fixes can mirror cleanly.
**When you change one side, update the other and revise this doc.**

The two are intentionally kept signature-compatible: same method names, same arg
order, same return semantics. Internal helpers may differ in idiom (Kotlin
class-private vs TS module-level functions) but their inputs and outputs match.

Platform-specific APIs and subsystem behavior (alarms, recover screen, etc.) are documented in [`cross-platform-non-parity.md`](cross-platform-non-parity.md).

## Current API convention

Public editor operations address lines by `lineId` / `effectiveId`, not mutable array position. Android retains internal index-based IME entry points (`setSelectionInLineAt`, `setContentCursorAt`). Both session save paths use `resolveBranchIds`; merge selection prefers saved IDs via `savedBranchIds`.

## Glyph selection

Both controllers expose `setLineGlyph(lineId, prefix, nowMs?, zoneId?)`. The glyph popup offers ☐ unchecked, ☑ checked, ▣ implied checked, ⊘ canceled, • bullet, and plain text (no prefix, shown as —). It shows a checkmark beside the current choice. Open it by long-pressing a checkbox or bullet on either platform, or right-clicking it on web.

The operation targets the clicked line, preserves its content and structural identity, and records the glyph change and task descendant cascade together for undo. Selecting the current glyph is a no-op. Closed choices imply-complete governed unchecked descendants; open choices restore governed implied descendants. Choosing a glyph only stages the state change; recurrence timing and history consequences run at save. Main and embedded editors share the same menu implementation on each platform.

## Scheduled visibility

Both platforms apply the same task-attention overlay after completed/hopper filtering, including controller hidden indices and focus handling. Start gates and prominence overrides are ordinary text attributes, edited through existing controller operations; clock ticks and temporary reveal do not mutate content or add undo entries. See [task prominence](task-prominence.md).

## Save-time scheduling

`prepareForSave(nowMs, zoneId)` applies pending occurrence reversals, stamps terminal tasks, calls `advanceRecurringOnSave`, then partitions sibling bands. `reconcileOnLoad` performs no recurrence writes. `applyBandDisplayOrder` reorders existing line objects on load/clock arrival while the session independently reorders its saved baseline, preserving dirty detection. Pending history mutations travel on save-only line payloads and clear after successful save.

History projections use the shared embedded-render entry point with an occurrence source. They never enter `state.lines`. The pending reversal map participates in dirty detection; checking a ghost back before save removes the draft.
