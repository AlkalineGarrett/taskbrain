# Firestore Schema Design

## Collection: `notes`
Path: `/notes/{branchId}` (`{noteId}` is also accurate for root branches — every noteId is a branchId, but not every branchId is a noteId; see [`note-types.md`](note-types.md))

### Document Structure
**IMPORTANT** Keep in sync with NoteBranch.kt (Android) and NoteBranch.ts (web)
```json
{
  "id": "String: the ID of this note.",
  "userId": "String: the user ID of the owner.",
  "parentNoteId": "String (branchId) [optional]: Immediate parent branch ID",
  "content": "String: The main text content.",
  "createdAt": "Timestamp: Server timestamp of creation",
  "updatedAt": "Timestamp: Server timestamp of last update",
  "tags": [
    "String",
    "String"
  ],
  "containedNotes": [
    "String (branchId)",
    "String (branchId)"
  ],
  "state": "String: null (active), 'deleted' (soft-delete), or 'cut-delete' (parked awaiting paste)",
  "path": "String: Unique path identifier (URL-safe: alphanumeric, -, _, /). Used by DSL find().",
  "rootNoteId": "String (noteId) [optional]: Root note ID for tree queries. Null for root notes, set on all descendants.",
  "showFuture": "Boolean [optional]: Whether the FUTURE band is shown; defaults to true.",
  "showActive": "Boolean [optional]: Whether the ACTIVE band is shown; defaults to true.",
  "showHidden": "Boolean [optional]: Whether the HIDDEN band is shown; defaults to true.",
  "showCompleted": "Boolean [optional]: Legacy completed preference, read only to seed per-user display settings on first open.",
  "attrs": "Map [optional]: Derived task attributes from content; removed when empty",
  "onceCache": {
    "<normalizedAstKey>": {
      "type": "String: DslValue type (number, string, date, time, datetime, etc.)",
      "value": "Any: Serialized DslValue payload"
    }
  },
  "containedNotesBase": "Array<String> [optional]: Snapshot of containedNotes the saving client read before applying its diff. Receivers use this for 3-way merge of the children list.",
  "deletionBatchId": "String [optional, format <source>_<uuid>]: Source-tagged batch identifier stamped when state flips to `deleted`. Notes deleted in the same operation share an id. Used by reconstruction (same-batch children render with their deleted parent), undelete (scope the restore set), and forensics (`unknown_*` flags an uninstrumented removal path). Cleared on undelete."
}
```

### Field Explanations
- **content**: First line of the note. Each remaining line goes in its own note and is referenced under containedNotes.
- **tags**: Array of strings for filtering. Use `array-contains` queries.
- **containedNotes**: Ordered array of direct child branch IDs; descendants are represented recursively.
  - Notes are composed recursively.
  - Empty lines have their own branch documents and real IDs. Empty-string child entries are corruption: reconstruction logs and drops them.
- **showCompleted**: Legacy migration input. On first open, its value seeds the viewing user's `displaySettings/default/contexts/{noteId}` completed default. It is no longer written by UI toggles. `showFuture`, `showActive`, and `showHidden` are unused legacy fields. The approved plan retains these fields until all applicable note contexts have been seeded; see [band collapse settings](band-collapse-settings.md).
- **attrs**: Derived from task directives in `content`, written in the same operation as content. Keys are `due`, `start`, `prominence`, `resolved_at`, `canceled_at`, and `reactivated_at` when present. Typed values are flattened by `extractAttrs`; date/time values are ISO strings. Merge writes delete the field when empty; new-document writes omit it. It is a query cache, not the source of truth.
- **onceCache**: Persistent cache for `once{...}` expression results. Keys are normalized AST strings (from AstNormalizer), values are serialized DslValues. Enables cross-client consistency: the first client to evaluate `once{datetime}` caches the result, and all subsequent evaluations (including on other devices) return the same value.
- **rootNoteId**: Set on all non-root notes to enable `where('rootNoteId', '==', rootId)` single-query loading. Null for root notes. During tree save, all descendants get this set to the root note's ID. Old-format notes without this field are migrated lazily on save.
- **path**: Unique identifier for the note, used by DSL `find(path: ...)` for pattern matching.
  - URL-safe characters only: alphanumeric, `-`, `_`, `/` (for hierarchy).
  - Can be set via DSL: `{.path: "journal/2026-01-25"}`
- **state**: Lifecycle marker. `null` (or `"active"`) = live, visible in reconstruction and queries. `"deleted"` = soft-deleted, excluded from reconstruction. `"cut-delete"` = doc was cut from its parent and is parked awaiting paste; excluded from reconstruction but can be reclaimed by a paste that knows the doc's id (preserves identity through cut/paste across save boundaries). Use `isLive(state)` from `NoteState.kt` / `NoteState.ts` to test for the live state — never compare strings directly.
- **containedNotesBase**: Snapshot of `containedNotes` as the saving client read it before applying its diff. Used for 3-way merge of cross-device concurrent edits to the children list (different positions, different inserts, etc.). Only present on writes that staged a 3-way-merge-eligible change.
- **deletionBatchId**: Format `<source>_<uuid>`. Stamped only when `state` flips to `"deleted"` (not on `"cut-delete"`). The `<source>` prefix is one of a fixed vocabulary (`whole-note`, `selection-delete`, `backspace-merge`, `delete-merge`, `paste-replace`, `move`, `external`, `unknown`); see `DeletionSource` in code. Notes deleted in the same operation share the same id. **Reconstruction:** when the parent itself is deleted, children whose `deletionBatchId` matches the parent's are rendered as part of the structure. **Undelete:** restore set is descendants whose `deletionBatchId` matches; the field is cleared on the restored docs. **Forensics:** `unknown_*` flags a removal path that hasn't been instrumented to record its source — drive these to zero.

## Potential future fields

```json
  "resources": [
    {
      "url": "String: URL to the external resource (e.g., Firebase Storage, YouTube)",
      "type": "String: 'image', 'audio', 'video', etc."
    }
  ],
```

### Explanations
- **resources**: Array of objects for external media. `caption` is omitted as it lives in `content`.

## Collection: `noteStats` (per user)
Path: `/users/{userId}/noteStats/{noteId}`

### Document Structure
**IMPORTANT** Keep in sync with NoteStats.kt (Android) and NoteStats.ts (web)
```json
{
  "lastAccessedAt": "Timestamp: Server timestamp of last primary-view open. Used for Recents ordering.",
  "viewCount": "Number: Lifetime count of times the note has been opened as the primary view.",
  "viewedDays": {
    "<YYYY-MM-DD>": "Boolean: true. One entry per distinct local-timezone day the note was opened."
  }
}
```

### Field Explanations
- These fields live in a per-user subcollection (not on the note doc) so view tracking writes don't bump the notes change signal and don't trigger any directive cache invalidation. Embedded `{view ...}` directive renders do NOT count as views — only top-level note opens (after a 1.5s dwell) do.
- **`recordView` is a single non-transactional merge-write** (no read needed). The map write `viewedDays.{today}: true` is idempotent — multiple opens on the same day collapse to one entry. `daysViewed`, `firstViewedAt`, and the recency-decayed score are all derived at read time:
  - `daysViewed = Object.keys(viewedDays).length`
  - `firstViewedAt = min(viewedDays.keys())` (lexicographic min on `YYYY-MM-DD`)
  - `decayedScore = Σ exp(-(now - dayMs) / τ)` over each day in the map (τ = 14 days)
- The day key uses the device's local timezone so a note crossing midnight reads as the calendar day the user perceives.
- A 5-minute per-note cooldown on the client suppresses duplicate writes from rapid tab-switching.

## Collection: `openTabs` (per user)
Path: `/users/{userId}/openTabs/{noteId}`

### Document Structure
```json
{
  "noteId": "String: the note ID this tab represents",
  "displayText": "String: first line of note content (truncated for display)",
  "lastAccessedAt": "Timestamp: when this tab was last accessed"
}
```

### Field Explanations
- **noteId**: References the note document. Used as document ID for easy lookup/update.
- **displayText**: Cached first line of note content for quick display without loading full note. Can become stale if a save completes after a tab switch (the post-save handler misses the update). Both platforms run `refreshDisplayTexts` on tab load to cross-reference with NoteStore and fix stale values.

## Collection: `alarms` (per user, Android)
Path: `/users/{userId}/alarms/{alarmId}`

`AlarmRepository.alarmToMap` / `mapToAlarm` define the wire representation.

```json
{
  "userId": "String: owner UID",
  "noteId": "String: associated branchId (legacy on-disk name)",
  "lineContent": "String: cached line text",
  "createdAt": "Timestamp",
  "updatedAt": "Timestamp",
  "dueTime": "Timestamp or null",
  "stages": [
    {
      "type": "SOUND_ALARM, LOCK_SCREEN, or NOTIFICATION",
      "offsetMs": "Number: milliseconds before dueTime",
      "enabled": "Boolean",
      "absoluteTimeHour": "Number [optional]: 0–23",
      "absoluteTimeMinute": "Number [optional]: 0–59"
    }
  ],
  "status": "PENDING, DONE, or CANCELLED",
  "snoozedUntil": "Timestamp or null",
  "recurringAlarmId": "String or null: source template ID",
  "notifiedStageType": "String or null: highest stage presented with sound"
}
```

The document ID supplies `Alarm.id`. An absolute stage time overrides its offset and resolves on the due date in the device timezone. The upcoming list is a UI grouping, not a fourth persisted stage. Recurring templates live under `/users/{userId}/recurringAlarms/{templateId}`; see `RecurringAlarm.kt` and `RecurringAlarmRepository` for their mapper. This separate stack remains active until the unified driver cutover.

## Collection: `lineHistory`
Path: `/lineHistory/{branchId}/occurrences/{occurrenceId}`

Each history document stores `userId`, `branchId`, `anchorMs`, and optional `glyph`, `due`, and `resolvedAt`. `due` and `resolvedAt` are ISO strings. `occurrenceId` is non-negative epoch milliseconds padded to 16 digits, making repeated writes idempotent and document-ID pagination chronological. Saving a terminal recurring occurrence writes history in the same batch as its branch advance. Saving an unchecked newest-occurrence projection deletes that record in the same batch as restoring the branch. History is therefore reversible, not append-only. `historyChange` is a save-payload instruction, never a stored note field. History is fetched per branch, not hydrated with the note. See `LineHistoryRepository` on both platforms.

## Document: `users/{userId}`

`lastNoteChange` and Android's `lastAlarmChange` are server-timestamp wake-up signals for delta pulls. They are not the authoritative change log; collection `updatedAt` values and local per-channel watermarks drive catch-up. See [live sync](live-cross-platform-sync.md).

## Collection: `schedules` (per user)
Path: `/users/{userId}/schedules/{scheduleId}`

### Document Structure
```json
{
  "id": "String: Document ID",
  "userId": "String: ID of the user who owns this schedule",
  "noteId": "String: branchId of the line containing the schedule directive (legacy wire name)",
  "notePath": "String: Note's path for display purposes",
  "directiveHash": "String: Hash of the directive source text (for deduplication)",
  "directiveSource": "String: Full directive source text (for re-parsing at execution)",
  "frequency": "String: 'hourly', 'daily', or 'weekly'",
  "atTime": "String [optional]: Specific time for daily/weekly schedules (HH:MM format)",
  "precise": "Boolean: Whether to use exact timing (AlarmManager) vs approximate (WorkManager)",
  "nextExecution": "Timestamp: Next scheduled execution time",
  "status": "String: 'ACTIVE', 'PAUSED', 'FAILED', or 'CANCELLED'",
  "lastExecution": "Timestamp [optional]: When the schedule last executed",
  "lastError": "String [optional]: Error message from last failed execution",
  "failureCount": "Number: Consecutive failures (max 3 before auto-pause)",
  "createdAt": "Timestamp: Server timestamp of creation",
  "updatedAt": "Timestamp: Server timestamp of last update"
}
```

### Field Explanations

- **directiveSource**: Stored so the directive can be re-parsed and executed at runtime without loading the note.
- **frequency**: Execution interval. `hourly`, `daily`, `weekly`.
- **atTime**: For `daily`/`weekly` schedules, the specific time of day (e.g., `"09:00"`). Ignored for `hourly`.
- **precise**: `true` uses AlarmManager for exact timing; `false` uses WorkManager for battery-friendly approximate timing.
- **status**: `ACTIVE` → running, `PAUSED` → auto-paused after 3 failures, `FAILED` → last execution failed, `CANCELLED` → user-cancelled.
- **failureCount**: Tracks consecutive failures. Resets to 0 on success. Schedule auto-pauses at 3.

## Collection: `scheduleExecutions` (per user)
Path: `/users/{userId}/scheduleExecutions/{executionId}`

### Document Structure
```json
{
  "id": "String: Document ID",
  "scheduleId": "String: ID of the associated schedule",
  "userId": "String: ID of the user",
  "scheduledFor": "Timestamp: The original time the schedule was supposed to execute",
  "executedAt": "Timestamp [optional]: When the schedule actually executed (null = missed)",
  "success": "Boolean: Whether the execution was successful",
  "error": "String [optional]: Error message if execution failed",
  "manualRun": "Boolean: True if triggered manually from Schedules screen",
  "createdAt": "Timestamp: Server timestamp when this record was created"
}
```

### Field Explanations
- **scheduledFor**: The intended execution time. Used for audit trail and missed-execution detection.
- **executedAt**: `null` means the execution was missed (e.g., device was off). Non-null means it ran.
- **success**: Only meaningful when `executedAt` is set. `true` = directive executed without error.
- **manualRun**: Distinguishes user-triggered executions from scheduled ones.

## Directive dependency cache (in memory)

Neither platform persists directive display results any more; `directiveResults` below is legacy. See [directive caching](directive-caching.md).

## Collection: `directiveResults` (per note)
Path: `/notes/{noteId}/directiveResults/{directiveHash}`

Legacy: current builds neither read nor write here (removed 2026-12-20, docs/directive-caching.md). Builds older than that still do, so the rules keep the path; the docs are otherwise orphaned and safe to delete once no old build is in use.

### Document Structure
```json
{
  "userId": "String: owner UID used by security rules",
  "result": "Map [optional]: Serialized DslValue result",
  "executedAt": "Timestamp: Server timestamp of execution",
  "error": "String [optional]: Error message if execution failed",
  "warning": "String [optional]: Warning if directive had no effect",
  "collapsed": "Boolean: Whether the result is collapsed in the UI"
}
```

### Field Explanations
- **result**: The serialized execution result, displayed inline in the note.
- **error**: If execution failed, the error message to display.
- **warning**: Set when a directive is syntactically valid but has no effect (e.g., `"Uncalled lambda has no effect"`, `"Unused pattern has no effect"`).
- **collapsed**: UI state — whether the user has collapsed this directive's output.


`attrs.reactivated_at` is a save-generated, zone-less timestamp for a restored recurring occurrence. It temporarily supplies normal editor prominence and the reveal point, preserving the authored `.start` rule. Recurrence advance removes it. It is derived from the text directive like the other occurrence attributes, not an independent status field.
