import { toEditorLines, type Note, type NoteLine } from '@/data/Note'
import { noteStore } from '@/data/NoteStore'
import { InlineEditSession } from './InlineEditSession'

/**
 * Centralized manager for inline edit sessions.
 *
 * Creates sessions eagerly when notes are discovered in view directives,
 * so that clicking into any embedded note is instant (no lazy creation).
 * Sessions survive across re-renders and are only removed when their
 * note disappears from the directive results.
 */
export class InlineSessionManager {
  private readonly sessions = new Map<string, InlineEditSession>()

  /**
   * Ensure sessions exist for the given notes, creating new ones as needed.
   * Existing sessions (including dirty ones) are preserved. Returns true
   * if any new sessions were created.
   *
   * [loadLines] resolves a note's tracked lines (root + descendants with
   * real noteIds) — typically backed by [NoteRepository.loadNoteLinesAwait],
   * which awaits the listener and falls back to a Firestore read so we
   * never initialize a session from synthesized null-id lines.
   */
  async ensureSessions(
    notes: Note[],
    loadLines: (noteId: string) => Promise<NoteLine[]>,
  ): Promise<boolean> {
    const toCreate = notes.filter((n) => !this.sessions.has(n.id))
    if (toCreate.length === 0) return false
    const resolved = await Promise.all(
      toCreate.map(async (note) => [note, await loadLines(note.id)] as const),
    )
    let created = false
    for (const [note, lines] of resolved) {
      if (this.sessions.has(note.id)) continue
      this.sessions.set(note.id, new InlineEditSession(note.id, lines))
      created = true
    }
    return created
  }

  /**
   * Remove sessions for notes no longer in view directives.
   * Returns any dirty sessions that were removed (caller may want to save them).
   */
  removeStale(activeNoteIds: Set<string>): InlineEditSession[] {
    const removed: InlineEditSession[] = []
    for (const [noteId, session] of this.sessions) {
      if (!activeNoteIds.has(noteId)) {
        if (session.isDirty) removed.push(session)
        this.sessions.delete(noteId)
      }
    }
    return removed
  }

  getSession(noteId: string): InlineEditSession | undefined {
    return this.sessions.get(noteId)
  }

  getAllSessions(): InlineEditSession[] {
    return [...this.sessions.values()]
  }

  getAllDirtySessions(): InlineEditSession[] {
    return [...this.sessions.values()].filter(s => s.isDirty)
  }

  /**
   * Sync external content changes into non-dirty sessions.
   * Call this when note content changes from Firestore.
   *
   * Uses `noteStore.getRawNoteById(noteId).content` as the comparison anchor
   * — the SAME rawNotes snapshot `getNoteLinesById` walks — rather than the
   * caller's `newContent`. The caller-supplied value typically comes from a
   * view directive evaluation off `notes.value`, which is rebuilt
   * asynchronously from rawNotes and can briefly disagree with what
   * `getNoteLinesById` returns. Mismatched comparison and reload sources
   * was the root cause of the content-drop incident — see
   * `docs/main-vs-inline-editor.md` and `docs/line-id-stability-catalog.md`.
   *
   * Skips while [isSaveInFlight] is true, mirroring the main editor's
   * `useEditor.ts:273` `savingRef.current` guard so a listener echo
   * mid-batch can't reload over the state the save is committing.
   */
  syncExternalChanges(noteId: string, isSaveInFlight: boolean = false): void {
    const session = this.sessions.get(noteId)
    if (!session || session.isDirty) return
    if (isSaveInFlight) return

    const storeNote = noteStore.getRawNoteById(noteId)
    if (!storeNote) {
      // The note vanished from rawNotes (mid-save echo gap, delete, etc.).
      // Skip the sync; the prior session state is closer to truth than
      // what we'd construct from a missing rawNote. A subsequent snapshot
      // that restores it will trigger another syncExternalChanges call.
      console.debug(
        `InlineSessionManager.syncExternalChanges(${noteId}): skipping — ` +
        `NoteStore has no rawNote (race with delete or mid-save echo gap).`,
      )
      return
    }
    if (storeNote.content === session.getOriginalContent()) return

    const storeLines = noteStore.getNoteLinesById(noteId)
    if (!storeLines) return

    session.editorState.initFromNoteLines(toEditorLines(storeLines), true)
    session.syncOriginalContent(storeNote.content)
    session.updateHiddenIndices()
  }

  has(noteId: string): boolean {
    return this.sessions.has(noteId)
  }

  clear(): void {
    this.sessions.clear()
  }
}
