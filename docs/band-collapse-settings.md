# Band collapse settings

FUTURE, HIDDEN, and COMPLETED support expanded/collapsed state. ACTIVE is always expanded. Chevrons at the right edge of collapsed summaries or the first line of expanded groups change the owning parent's band setting. The note menu sets a band note-wide: it clears every parent's setting for that band in the context (including one on the note itself, written by a top-level chevron), then sets the context default — otherwise those settings outrank the default and the menu appears to do nothing. Its check mark shows the top level's resolved state. These writes never change note content or undo history.

## Context and cascade

The context is the top-level open note, passed through `DisplayContext` (web) / `LocalDisplayContext` (Android). A separate rendered-ancestor path connects each embedded root to its containing view line. Nested embeds retain the top-level context.

For the selected band, walk the owning parent followed by rendered ancestors. At each parent, check the current device then the `default` baseline. Next check `_defaults` using the same device fallback. Finally use collapsed for HIDDEN and expanded for FUTURE/COMPLETED (or the legacy completed preference until seeded). Explicit expanded settings remain expanded. Missing branches are ignored during resolution, never deleted from storage.

## Firestore

Each context slice is one document:

```text
users/{uid}/displaySettings/{deviceId}/contexts/{contextNoteId}
```

```json
{
  "_defaults": { "completed": "collapsed" },
  "parentBranchId": { "future": "expanded", "hidden": "collapsed" }
}
```

`_defaults` is a valid Firestore field name; names beginning and ending with double underscores are reserved.

`DEFAULT_DEVICE = "default"`; `currentDeviceId()` currently returns it. There is no generated identity or device registry. When real devices are introduced, existing default documents remain the baseline.

Stores deduplicate listeners for an open context, release them when the last subscriber leaves, keep their data across a lifecycle detach (tab idle, so collapse state doesn't revert while the editor stays on screen), and clear it on sign-out or account change (`clearAccount`). A synthetic device loads its own context slice and the baseline. Leaf-merge writes apply optimistically, preserve other bands, and roll back failures. Snapshot reads, local echoes, writes, and migration transactions are recorded in FirestoreUsage. The existing recursive owner-only `users/{uid}` rule covers this collection; no new rule is required.

## Migration and field retirement

First open transactionally seeds the default device's context-level completed state from legacy `showCompleted`. An explicit value is never overwritten. Until seeding succeeds, the old value remains the completed fallback. Toggling a band writes only the side store; the content preference writers have been removed.

**Approved migration plan (2026-09-14):** retain legacy content fields as read-only migration inputs until all applicable note contexts have been seeded. Unopened notes keep their completed preferences through first-open migration. Verify that seeding is complete before removing the fields; resetting unseeded preferences is not approved. Field retirement is tracked in [backlog #28](refactoring-backlog.md). No stored legacy fields have been deleted by this implementation.

This matters for future sharing: seeding is per viewer, so one user's seed cannot justify deleting the shared note's migration input for other viewers. The app currently uses the `default` device bucket for all of a user's devices.

## Verification

Automated tests cover cascade, device fallback, context isolation, rendered embed ancestry, retained entries, migration, optimistic failure, ACTIVE protection, save stability, and live deadlines. Run [manual verification](band-collapse-manual-verification.md) on web and Android for visual alignment, nested views, and persistence against Firestore.
