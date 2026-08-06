import { toEditorLines, type NoteLine } from '@/data/Note'
import { noteStore } from '@/data/NoteStore'
import { isSentinelBranchId } from '@/data/BranchIdSentinel'
import { EditorState } from './EditorState'
import { EditorController } from './EditorController'
import { UndoManager } from './UndoManager'
import { computeHiddenIndices, toTabIndentedTexts } from './CompletedLineUtils'

/**
 * Encapsulates a self-contained editing session for a view note.
 * Each session has its own EditorState, EditorController, and UndoManager,
 * isolated from the parent note's editor.
 *
 * Caller must pre-resolve [lines] (typically via
 * `NoteRepository.loadNoteAwait`) so the session is always initialized
 * from structurally-valid lines — never from synthesized null-id lines.
 */
export class InlineEditSession {
  readonly noteId: string
  readonly editorState: EditorState
  readonly controller: EditorController
  readonly undoManager: UndoManager
  /**
   * The full joined-lines content this session was initialized from /
   * last synced to. Compared against `editorState.text` to compute `isDirty`.
   *
   * **Shape contract**: this MUST be the exact same shape as `editorState.text`
   * — i.e. the TAB-FREE editor form (post-flip the editor encodes depth in
   * `parentBranchId`, not tabs). When syncing against the reconstructed
   * `noteStore.getNote(id).text` (which re-prefixes depth tabs), strip those
   * tabs first (see `InlineSessionManager.syncExternalChanges`). NEVER set this
   * to `noteStore.getBranch(id).selfLine`, the first-line-only Firestore field —
   * that asymmetry was the 581c5a1 regression. See `InlineSessionManager.test.ts`.
   */
  private savedBaseline: string
  /**
   * The `parentBranchId` chain at the saved/synced baseline, parallel to
   * `savedBaseline`'s lines. Post-flip, structural edits (indent / unindent /
   * move) change depth via `parentBranchId` and leave the text untouched, so
   * `savedBaseline` (text) alone can't detect them — comparing this too is what
   * makes a reparent register as an unsaved edit instead of an undoable-but-lost
   * one.
   */
  private savedBaselineParents: (string | null)[] = []
  /**
   * `children` snapshots captured at session start, keyed by id for
   * the root and every live descendant. Anchors the 3-way merge in
   * NoteRepository.planSave at every depth. Refreshed after each save via
   * [refreshChildrenBase].
   */
  private childrenBases: Map<string, string[]>

  constructor(noteId: string, lines: NoteLine[]) {
    this.noteId = noteId
    this.childrenBases = noteStore.snapshotChildrenBases(noteId)
    this.editorState = new EditorState()
    this.undoManager = new UndoManager()
    this.controller = new EditorController(this.editorState, this.undoManager)

    // Route through toEditorLines (same as the main editor and the resync in
    // InlineSessionManager) so the embedded editor is TAB-FREE with a structural
    // parentBranchId chain. Hand-rolling `{ text: l.content }` here kept the
    // reconstruction's depth tabs in the text and dropped parentBranchId, so
    // embedded notes drew indentation from visible tab characters (tab-width)
    // instead of the structural CSS indent — rendering deeper than the main
    // editor for the same depth. savedBaseline must be the same tab-free shape
    // as editorState.text, or isDirty is permanently true (the 581c5a1 class).
    this.editorState.initFromNoteLines(toEditorLines(lines))
    this.savedBaseline = this.getText()
    this.savedBaselineParents = this.currentParents()
    this.undoManager.setBaseline(this.editorState.lines, this.editorState.focusedLineIndex)

    this.updateHiddenIndices()
  }

  getChildrenBases(): Map<string, string[]> {
    return this.childrenBases
  }

  /**
   * Refresh from the just-committed save's own post-write state. Reading
   * from `noteStore.snapshotLocalBases` here would race the Firestore
   * listener echo: rawNotes may not yet reflect the save, leaving a stale
   * base that causes the next save's 3-way merge to re-add removed items.
   */
  refreshChildrenBase(postSaveChildren: Map<string, string[]>): void {
    this.childrenBases = postSaveChildren
  }

  /** Recompute hidden indices. When this session is rendered inside a parent
   * editor's view directive, the parent's `showCompleted` overrides the embedded
   * note's own setting. Pass `undefined` (the standalone case) to leave nothing
   * hidden — every line is real and should participate in move operations. */
  updateHiddenIndices(parentShowCompleted?: boolean): void {
    if (parentShowCompleted === false) {
      this.controller.hiddenIndices = computeHiddenIndices(toTabIndentedTexts(this.editorState.lines), false)
    } else {
      this.controller.hiddenIndices = new Set<number>()
    }
  }

  get isDirty(): boolean {
    if (this.getText() !== this.savedBaseline) return true
    // Structural edits (indent/unindent/move) change parentBranchId, not text.
    const cur = this.currentParents()
    const base = this.savedBaselineParents
    if (cur.length !== base.length) return true
    return cur.some((p, i) => p !== base[i])
  }

  /** The current parentBranchId chain, parallel to getText()'s lines. */
  private currentParents(): (string | null)[] {
    return this.editorState.lines.map((l) => l.parentBranchId)
  }

  /** Snapshot of the content last loaded/saved — used by external-change
   *  reload logic to decide whether the session is in sync with NoteStore. */
  getSavedBaseline(): string {
    return this.savedBaseline
  }

  /** Update the baseline content after a successful save.
   *  Accepts optional pre-computed content to avoid redundant getText() calls. */
  markSaved(savedContent?: string): void {
    this.savedBaseline = savedContent ?? this.getText()
    this.savedBaselineParents = this.currentParents()
  }

  /** Update the baseline content after an external change was applied to the EditorState. */
  resetBaseline(text: string): void {
    this.savedBaseline = text
    this.savedBaselineParents = this.currentParents()
  }

  /** Returns the serialized content. Empty lines round-trip as their own
   * docs now, so no trailing-empty stripping is needed. */
  getText(): string {
    return this.editorState.lines.map((l) => l.text).join('\n')
  }

  /**
   * Per-line head branchIds, parallel to `getText()`'s lines. The head id
   * is what `matchLinesToIds` Phase 0 uses to detect foreign-tree paste
   * lines (carrying the source session's real id) and preserve them
   * through save instead of re-allocating a fresh doc.
   */
  getEditorBranchIds(): (string | null)[] {
    return this.editorState.lines.map((l) => l.branchIds[0] ?? null)
  }

  /**
   * Builds tracked lines (content + noteId) from editor state, ready for
   * saveNote. Mirrors the main editor's save path in useEditor.
   */
  /**
   * Save payload for this inline session — delegates to the shared
   * [EditorState.toTrackedLines] so it can never drift from the main editor's
   * payload construction. Pins line 0 to this session's [noteId].
   */
  getTrackedLines(): NoteLine[] {
    return this.editorState.toTrackedLines(this.noteId)
  }

  /**
   * Replaces sentinel placeholders with the real Firestore ids the save
   * just allocated, looked up by sentinel id (not by line index) so a
   * mid-save line insert/delete doesn't land the real id on the wrong
   * line. See `docs/line-id-stability-catalog.md` Gap B (D6) and the main
   * editor's `useEditor.applyResult` for the same pattern.
   */
  applyCreatedIds(trackedLines: NoteLine[], createdBranchIds: Map<number, string>): void {
    if (createdBranchIds.size === 0) return
    const sentinelToReal = new Map<string, string>()
    for (const [lineIndex, realId] of createdBranchIds) {
      const tracked = trackedLines[lineIndex]
      if (tracked && isSentinelBranchId(tracked.branchId)) {
        sentinelToReal.set(tracked.branchId, realId)
      }
    }
    this.editorState.replaceSentinelIds(sentinelToReal)
  }
}
