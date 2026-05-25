import { toEditorLines, type NoteBranch, type NoteLine } from '@/data/Note'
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
   * real branchIds) — typically backed by [NoteRepository.loadNoteLinesAwait],
   * which awaits the listener and falls back to a Firestore read so we
   * never initialize a session from synthesized null-id lines.
   */
  async ensureSessions(
    notes: NoteBranch[],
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
   * CRITICAL — read this before touching the comparison or the sync write.
   *
   * The [newContent] argument is the comparison anchor and must be the FULL
   * reconstructed multi-line content of the note — typically the directive
   * evaluation's `note.content` (sourced from `notes.value`, the
   * reconstructed list that reflects [NoteStore.updateContentIfChanged]'s
   * optimistic save-time updates). After a successful save's `markSaved`
   * sets `session.originalContent = editorState.text`, the next directive
   * re-evaluation re-emits the same multi-line content as [newContent];
   * the equality check below short-circuits and the editor state is
   * preserved.
   *
   * DO NOT switch the comparison or the sync write to
   * `noteStore.getRawNoteById(id).content`. Per the foundational invariant
   * in CLAUDE.md, a raw note's `content` field is the FIRST LINE ONLY (the
   * Firestore-stored parent doc's content; additional lines are separate
   * child docs joined by reconstruction). And raw notes do NOT reflect
   * optimistic content updates — those only touch the reconstructed list.
   * Either mismatch (shape OR staleness) makes the session permanently
   * dirty and triggers a reload that drops in-progress edits the next
   * time isDirty momentarily flips false. This was the regression
   * introduced in commit 581c5a1; see this file's regression tests in
   * `web/src/__tests__/editor/InlineSessionManager.test.ts` and the
   * content-shape asymmetry tests in `NoteStore.test.ts` for the
   * invariants that pin this contract.
   *
   * The delta-pull race the 581c5a1 commit was trying to fix
   * (caller-supplied `newContent` disagreeing with rawNotes mid-pull) is
   * covered by [noteStore.getNoteLinesById] returning undefined on partial
   * reconstruction — we skip the reload in that case below.
   *
   * Skips while [isSaveInFlight] is true, mirroring the main editor's
   * `useEditor.ts` `savingRef.current` guard so a listener echo mid-batch
   * can't reload over the state the save is committing.
   */
  syncExternalChanges(noteId: string, newContent: string, isSaveInFlight: boolean = false): void {
    const session = this.sessions.get(noteId)
    if (!session || session.isDirty) return
    if (isSaveInFlight) return
    if (newContent === session.getOriginalContent()) return

    const storeLines = noteStore.getNoteLinesById(noteId)
    if (!storeLines) {
      // The note vanished from NoteStore, OR reconstruction had to heal
      // (orphan drop, mid-pull race). Skip the sync; a later snapshot will
      // trigger another attempt once the tree is whole.
      console.debug(
        `InlineSessionManager.syncExternalChanges(${noteId}): skipping — ` +
        `NoteStore returned no structured lines (race with delete, ` +
        `mid-save echo gap, or partial-tree reconstruction).`,
      )
      return
    }

    session.editorState.initFromNoteLines(toEditorLines(storeLines), true)
    session.syncOriginalContent(newContent)
    session.updateHiddenIndices()
  }

  has(noteId: string): boolean {
    return this.sessions.has(noteId)
  }

  clear(): void {
    this.sessions.clear()
  }
}
