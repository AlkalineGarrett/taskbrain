# Data Model Overview

Current architectural summary. See [note types](note-types.md) for the complete type contracts and [schema](schema.md) for Firestore wire fields.

## Three representations

| Type | Purpose | Identity and content |
|---|---|---|
| `NoteBranch` | One persisted Firestore document per line | `id`, `selfLine`, `parentId`, `rootId`, ordered `children` |
| `Note` | Reconstructed user-facing note or subtree | `id`, joined `text`, structured `lines` (null when reconstruction heals) |
| `NoteLine` | Structured line at reconstruction/save boundaries | Non-null `branchId`, `content`, structural parent metadata |

The editor holds mutable `LineState` objects with tab-free text, `branchIds` (head identity plus merge history), and `parentBranchId`. Main and inline sessions share the structural save boundary. Leading tabs are a boundary/render representation, not the editor's hierarchy source; see [depth representations](depth-representations.md).

## Tree structure

The wire fields `parentNoteId`, `containedNotes`, and `rootNoteId` map to `NoteBranch.parentId`, `children`, and `rootId`. `children` lists only direct children in order. A root has no parent; descendants retain the original root ID even when a child subtree is edited as its own view.

Every line, including empty content, has a real locally allocated branch ID from creation. Saving creates missing documents under those IDs. Empty-string child IDs are corruption, not spacer entries. Reconstruction checks child references and parent pointers, and marks healed projections for repair. Soft deletion preserves structure and stamps a `deletionBatchId`; `cut-delete` parks a cut branch for identity-preserving paste.

## Cross-references and Mindl

Directive discovery finds brace-delimited source, then a lexer, parser, and evaluator interpret Mindl. Examples:

```text
{view(note(id: "shopping-note-id"))}
{view(hopper(branch(id: "task-list-branch-id")))}
{link(note(id: "shopping-note-id"))}
{alarm("alarm-id")}
{recurringAlarm("template-id")}
{once{date}}
```

Views edit the referenced backing note/subtree; they do not add a second structural parent. `link` provides navigation without embedding an editor. Alarm references resolve through the separate Android alarm stack.

## Persistence and caches

```text
/notes/{branchId}                               — note branches
/notes/{noteId}/directiveResults/{hash}          — legacy directive results (unread by current builds)
/lineHistory/{branchId}/occurrences/{id}         — paged occurrence history
/users/{userId}                                 — change-signal fields
/users/{userId}/alarms/{alarmId}                 — Android alarm instances
/users/{userId}/recurringAlarms/{templateId}     — Android recurring templates
/users/{userId}/schedules/{scheduleId}           — scheduled directive actions
/users/{userId}/scheduleExecutions/{id}          — directive execution log
/users/{userId}/openTabs/{noteId}                — tab state
/users/{userId}/noteStats/{noteId}               — view statistics
```

Firestore is the authoritative backend. Its persistent cache supports local reads; Android also keeps per-note cold-start snapshots and a recent-tabs cache. These bootstrap caches are not authoritative and must reconcile with the store. Directive dependency caches are in memory on both platforms; neither persists directive display results.

## Tasks and alarms

Line glyphs encode open (`☐`), completed (`☑`), implied-completed (`▣`), and cancelled (`⊘`) states. Task directives in text are authoritative; `NoteBranch.attrs` is a derived query cache written with content. Save-time stamping records `resolved_at` or `canceled_at`; recurring-task reconciliation advances eligible completed occurrences and appends history.

Android's separate alarm documents still use `dueTime`, configurable `stages`, status, and snooze fields. Their in-code `branchId` persists under the legacy `noteId` key. The unified schedule model has not yet replaced that delivery stack; see [phase status](unified-schedule-roadmap.md).

## Sync Model — Signal Listener and Delta Pull

Both clients listen to the user's signal document (`users/{uid}`), then fetch note documents whose `updatedAt` is newer than the persisted watermark minus a five-second overlap. Persistent-cache hydration precedes the network pull; a count mismatch can trigger a full repair pull. Smaller collections, including open tabs, still use direct listeners.

1. **NoteStore:** maintains raw branches and reconstructed notes, applies local optimistic updates, and emits changed note IDs for incoming changes.
2. **Editor:** protects unsaved edits and compares against the incoming representation before reloading.
3. **Directive cache:** invalidates affected dependencies and recomputes embedded views.

Firestore supplies persistence and document-level last-write-wins. The application additionally implements serialized saves, structural children-list merging, delta watermarks, and repair logic. See [live cross-platform sync](live-cross-platform-sync.md) for the current contract.
