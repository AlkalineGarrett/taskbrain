import { structuralSignature, signaturesEqual, type Note } from '@/data/Note'
import { noteStore } from '@/data/NoteStore'
import { InlineEditSession } from './InlineEditSession'
import { wireFlattenGuardEditOp } from './flattenGuardEditOp'

/** Wire the shared flatten-guard live-op detection onto a new embedded session. */
function wireFlattenGuard(session: InlineEditSession): InlineEditSession {
  wireFlattenGuardEditOp(session.editorState, () => session.noteId)
  return session
}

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
        if (note.synthesized) {
          // Hopper (Phase 7 Step 3): an EDITABLE session over the FULL backing
          // note, filtered to the synthesized note's visible line ids. Editing/
          // saving hits the whole note, so the filtered-out siblings can't be
          // clobbered. The backing may be a root (hopper(note(...))) or a CHILD
          // subtree (hopper(branch(...))) — getSubtreeNote handles both; fall back
          // to the loaded lines only if the store is cold. Skip if neither yields
          // a tree (healed) — no editable session over a partial tree.
          const fullLines = noteStore.getSubtreeNote(note.id)?.lines ?? loaded.lines
          if (!fullLines) return
          const visibleIds = new Set((note.lines ?? []).map((l) => l.branchId))
          this.sessions.set(note.id, wireFlattenGuard(new InlineEditSession(note.id, fullLines, visibleIds)))
        } else {
          // A non-synthesized backing may still be a CHILD subtree
          // (view(branch(...))): loadNote is root-only, so prefer the subtree
          // reconstruction and fall back to the loaded lines.
          const fullLines = noteStore.getSubtreeNote(note.id)?.lines ?? loaded.lines ?? []
          this.sessions.set(note.id, wireFlattenGuard(new InlineEditSession(note.id, fullLines)))
        }
        created = true
        onSessionReady?.(note.id)
      }),
    )
    return created
  }

  getSession(noteId: string): InlineEditSession | undefined {
    return this.sessions.get(noteId)
  }

  getAllSessions(): InlineEditSession[] {
    return [...this.sessions.values()]
  }

  /**
   * All dirty sessions — the save/evict seam. Deliberately no per-view-set-change
   * eviction method (Android's `removeStaleSessionsExcept`): on web a view-set change
   * unmounts the dropped note's `ViewNoteSection`, and `useSaveCoordinator` flushes
   * every dirty session through this on note-switch / unmount / beforeunload. So React
   * unmount + this flush ARE the web mirror of Android's explicit evict-save (see
   * `DirectiveResultsState.removeStaleSessionsExcept`, whose own comment says so, and
   * `docs/main-vs-inline-editor.md`). A dead `removeStale()` couldn't be wired
   * correctly anyway — one `ViewDirectiveRenderer` only knows its OWN view's notes,
   * but all share this manager, so evicting by one renderer's set would drop others'.
   */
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
    // Hopper sessions hold the FULL backing note but are anchored to the
    // synthesized SUBSET content, so the normal text-diff reload would fight the
    // filter. Their re-derive (updating the visible set after a backing change)
    // is handled separately — see [syncHopperFilter]. TODO(3b): wire that.
    if (session.hopperVisibleIds) return

    // Skip only when the editor already matches the incoming reconstructed
    // content in BOTH text AND structure. Compare the editor's TAB-BEARING form
    // (depth re-encoded from parentBranchId) against `newContent` (= Note.text,
    // also tab-bearing and reflecting optimistic updates). The old
    // `stripDepthTabs(newContent) === savedBaseline` compared TAB-FREE text, so
    // a REMOTE indent/unindent — which changes the tabs but not the tab-free
    // text — was wrongly skipped, leaving the embedded editor stale and lighting
    // up the Save button as if the edit were local.
    // NOTE (note-types.md Anti-pattern 5): intentionally a tab-bearing string
    // compare, NOT structuralSignature. `newContent` is Note.text (reflects
    // optimistic writes) while the reload below uses getNote().lines (which LAGS
    // text, D6) — comparing the lagging lines could reload stale structure.
    // Catches indents; residual miss is a same-depth reparent (rare).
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

    // Single external-reload body shared with the main editor
    // (EditSession.reloadFrom): drops the pending-soft-delete tracker, re-inits
    // the editor tab-free, re-anchors the baseline to the tab-free editor shape
    // (NOT the tab-bearing newContent, else isDirty flips permanently true), and
    // refreshes the 3-way-merge base to the just-loaded remote state (without
    // which a later local delete could resurrect a remotely-added child).
    session.reloadFrom(storeLines)
    session.updateHiddenIndices()
  }

  /**
   * Re-derive a HOPPER session after a backing-note change (Phase 7 Step 3b — the
   * "next rises" loop). The directive re-evaluation yields a fresh synthesized
   * note whose visible set changed (e.g. a just-checked item drops out); this
   * reloads the FULL backing note into the session and swaps in the new visible
   * set + hidden indices. Skipped while the session has unsaved edits or a save
   * is in flight, so it can't stomp an in-progress edit (mirrors
   * [syncExternalChanges]'s guards). No-op for non-hopper sessions.
   */
  syncHopperFilter(noteId: string, newVisibleIds: Set<string>, isSaveInFlight: boolean = false): void {
    const session = this.sessions.get(noteId)
    if (!session || !session.hopperVisibleIds) return
    if (session.isDirty || isSaveInFlight) return

    // getSubtreeNote resolves both a root backing and a CHILD backing
    // (hopper(branch(...))); getNote alone is root-only.
    const storeLines = noteStore.getSubtreeNote(noteId)?.lines
    if (!storeLines) return

    // Nothing to do when the full note content AND the visible set both already
    // match — avoids a reload on every directive re-eval echo. Structural compare
    // (note-types.md Anti-pattern 5): (tab-free text, parentBranchId) per line;
    // both compare and reload use the same storeLines, so no D6 divergence.
    const sameContent = signaturesEqual(structuralSignature(storeLines), session.editorState.structuralSignature())
    const sameVisible = newVisibleIds.size === session.hopperVisibleIds.size &&
      [...newVisibleIds].every((id) => session.hopperVisibleIds!.has(id))
    if (sameContent && sameVisible) return

    session.setHopperVisibleIds(newVisibleIds, storeLines)
    session.reloadFrom(storeLines)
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
