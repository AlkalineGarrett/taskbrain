import { toEditorLines, type Note } from '@/data/Note'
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
   * In-flight loads keyed by noteId. A session is only recorded in [sessions]
   * after its load resolves, so without this, concurrent ensureSessions calls
   * (React StrictMode's double-invoke, or several directive-generation bumps
   * in quick succession on a view that matches many notes) each see an empty
   * [sessions] map and re-issue the same loads — multiplying the per-note cost
   * (including any expensive orphan-fallback Firestore reads) by the number of
   * overlapping calls. Sharing the promise collapses them to one load per note.
   */
  private readonly pendingLoads = new Map<string, Promise<Note>>()

  /**
   * Ensure sessions exist for the given notes, creating new ones as needed.
   * Existing sessions (including dirty ones) are preserved. Returns true
   * if any new sessions were created.
   *
   * [loadNote] resolves a note's tracked lines (root + descendants with
   * real branchIds) — typically backed by [NoteRepository.loadNoteAwait],
   * which awaits the listener and falls back to a Firestore read so we
   * never initialize a session from synthesized null-id lines. Concurrent
   * calls for the same note share a single [loadNote] invocation (see
   * [pendingLoads]).
   */
  async ensureSessions(
    notes: Note[],
    loadNote: (noteId: string) => Promise<Note>,
    onSessionReady?: (noteId: string) => void,
  ): Promise<boolean> {
    const toCreate = notes.filter((n) => !this.sessions.has(n.id))
    if (toCreate.length === 0) return false
    let created = false
    // Publish each session the instant its load resolves — do NOT batch behind
    // Promise.all. Most view notes resolve from the in-memory store in a
    // microtask; a single slow one (e.g. an orphan-bearing note that pays the
    // Firestore fallback) must not gate the other dozens from rendering.
    // onSessionReady lets the caller re-render as sessions arrive (coalesced).
    await Promise.all(
      toCreate.map(async (note) => {
        let load = this.pendingLoads.get(note.id)
        if (!load) {
          load = loadNote(note.id)
          this.pendingLoads.set(note.id, load)
          void load.finally(() => this.pendingLoads.delete(note.id))
        }
        const loaded = await load
        if (this.sessions.has(note.id)) return
        this.sessions.set(note.id, new InlineEditSession(note.id, loaded.lines ?? []))
        created = true
        onSessionReady?.(note.id)
      }),
    )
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
   * evaluation's `note.text` (sourced from `notes.value`, the
   * reconstructed list that reflects [NoteStore.updateNoteText]'s
   * optimistic save-time updates). After a successful save's `markSaved`
   * sets `session.savedBaseline = editorState.text`, the next directive
   * re-evaluation re-emits the same multi-line content as [newContent];
   * the equality check below short-circuits and the editor state is
   * preserved.
   *
   * DO NOT switch the comparison or the sync write to
   * `noteStore.getBranch(id).selfLine`. Per the foundational invariant
   * in CLAUDE.md, a raw branch's `selfLine` field is the FIRST LINE ONLY (the
   * Firestore-stored parent doc's content; additional lines are separate
   * child docs joined by reconstruction). And raw branches do NOT reflect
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
   * covered by `noteStore.getNote(id)?.lines` being null on partial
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

    // Skip only when the editor already matches the incoming reconstructed
    // content in BOTH text AND structure. Compare the editor's TAB-BEARING form
    // (depth re-encoded from parentBranchId) against `newContent` (= Note.text,
    // also tab-bearing and reflecting optimistic updates). The old
    // `stripDepthTabs(newContent) === savedBaseline` compared TAB-FREE text, so
    // a REMOTE indent/unindent — which changes the tabs but not the tab-free
    // text — was wrongly skipped, leaving the embedded editor stale and lighting
    // up the Save button as if the edit were local.
    if (newContent === session.editorState.toTabBearingText()) return

    const storeLines = noteStore.getNote(noteId)?.lines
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

    const target = toEditorLines(storeLines)

    // An external reload supersedes any locally-recorded removals; drop the
    // tracker so stale deletion-source tags don't carry into the next save
    // (mirrors the main editor's useEditor reload, resetPendingSoftDeletes).
    session.controller.resetPendingSoftDeletes()
    session.editorState.initFromNoteLines(target, true)
    // Baseline must be the tab-free editor shape (what getText() now returns),
    // not the tab-bearing newContent — else isDirty flips permanently true.
    session.resetBaseline(session.getText())
    // Refresh the 3-way-merge base to the just-loaded remote state (mirrors the
    // main editor's captureLocalBase). Without this the base stays at session
    // start, so a later local delete/move merges against stale children and can
    // resurrect a remotely-added child (planSave mergeContainedNotes).
    session.refreshChildrenBase(noteStore.snapshotChildrenBases(noteId))
    session.updateHiddenIndices()
  }

  has(noteId: string): boolean {
    return this.sessions.has(noteId)
  }

  clear(): void {
    this.sessions.clear()
    this.pendingLoads.clear()
  }
}
