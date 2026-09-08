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
