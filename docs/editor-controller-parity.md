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

The operation targets the clicked line, preserves its content and structural identity, and records the glyph change and task descendant cascade together for undo. Selecting the current glyph is a no-op. Closed choices imply-complete governed unchecked descendants; open choices restore governed implied descendants. Choosing checked starts recurrence timing immediately. Main and embedded editors share the same menu implementation on each platform.
