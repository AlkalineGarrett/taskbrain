# IME implementation

`LineInputConnection` delegates IME operations to `LineImeState`, which translates them into `EditorController` operations. The controller owns line content, cursor, and composing range; `LineImeState` does not maintain a parallel editing buffer.

The IME binds to the line's stable `tempId` and resolves its current position before operating, so reordering does not redirect input to a different line. Query methods read the controller's current state. Preserve batch notification boundaries and avoid feeding a notification callback into an intent method that requests focus or starts another mutation.

`commitCorrection` reports correction metadata; it must not apply a second text mutation. Text changes arrive through the mutation callbacks.

See `ime/LineImeConnection.kt`, `ime/LineImeState.kt`, and [callback contracts](../../../../../../../../../docs/editor-callback-intent-vs-notification.md).
