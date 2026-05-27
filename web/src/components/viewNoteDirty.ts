/**
 * Determines whether a view note's inline editor has unsaved changes.
 *
 * Not dirty when:
 * - noteText matches the note's current content (no local changes)
 * - noteText matches lastSavedContent (save in flight / just completed)
 *
 * Dirty when:
 * - noteText differs from both noteContent and lastSavedContent
 */
export function isViewNoteDirty(
  noteText: string,
  noteContent: string,
  lastSavedContent: string | null,
): boolean {
  return noteText !== noteContent && noteText !== lastSavedContent
}
