import { toEditorLines, type NoteLine } from '@/data/Note'
import { isSentinelBranchId } from '@/data/BranchIdSentinel'
import { EditorState } from './EditorState'
import { EditorController } from './EditorController'
import { UndoManager } from './UndoManager'
import { computeHiddenIndices, toTabIndentedTexts } from './CompletedLineUtils'
import { EditSession } from './EditSession'

/**
 * Encapsulates a self-contained editing session for a view (embedded) note.
 * Each session has its own EditorState, EditorController, and UndoManager,
 * isolated from the parent note's editor.
 *
 * The session bookkeeping (saved baseline, `childrenBases`, dirty detection,
 * save payload, created-id remap, external reload) lives on the shared
 * [EditSession] base — the same core the main editor now uses, so the two
 * surfaces can't drift. This subclass adds the embedded-only ergonomics:
 * hidden-line computation (the parent's `showCompleted` overrides the embedded
 * note's own setting).
 *
 * Caller must pre-resolve [lines] (typically via
 * `NoteRepository.loadNoteAwait`) so the session is always initialized
 * from structurally-valid lines — never from synthesized null-id lines.
 */
export class InlineEditSession extends EditSession {
  readonly undoManager: UndoManager
  /**
   * Hopper mode (Phase 7 Step 3). When set, this session's [editorState] holds
   * the FULL backing note, but only the lines whose head branchId is in this set
   * — the label + the first-N-unchecked children and their subtrees — are
   * VISIBLE; every other line is hidden. Editing/saving therefore operates on the
   * whole note (a normal full-note save), so the filtered-out siblings can never
   * be clobbered. Undefined for a normal (non-hopper) embedded session.
   */
  hopperVisibleIds?: Set<string>

  constructor(noteId: string, lines: NoteLine[], hopperVisibleIds?: Set<string>) {
    // Build the editor state/controller as locals BEFORE super(...) — legal in
    // TS as long as `this` isn't touched. Route through toEditorLines (same as
    // the main editor and the resync in InlineSessionManager) so the embedded
    // editor is TAB-FREE with a structural parentBranchId chain. Hand-rolling
    // `{ text: l.content }` kept reconstruction's depth tabs in the text and
    // dropped parentBranchId, so embedded notes drew indentation from visible
    // tab characters instead of the structural CSS indent (deeper than main).
    const editorState = new EditorState()
    editorState.initFromNoteLines(toEditorLines(lines))
    const undoManager = new UndoManager()
    const controller = new EditorController(editorState, undoManager)

    // super captures savedBaseline/savedBaselineParents/childrenBases from the
    // now-initialized editorState — a freshly-loaded session is not dirty.
    super(noteId, editorState, controller)

    this.undoManager = undoManager
    this.hopperVisibleIds = hopperVisibleIds
    this.undoManager.setBaseline(this.editorState.lines, this.editorState.focusedLineIndex)
    this.updateHiddenIndices()
  }

  /** Recompute hidden indices. When this session is rendered inside a parent
   * editor's view directive, the parent's `showCompleted` overrides the embedded
   * note's own setting. Pass `undefined` (the standalone case) to leave nothing
   * hidden — every line is real and should participate in move operations. */
  updateHiddenIndices(parentShowCompleted?: boolean): void {
    // Hopper mode: hide every line NOT in the visible set (the label + first-N-
    // unchecked subtrees). Supersedes the showCompleted filter — the hopper
    // already excludes checked items.
    if (this.hopperVisibleIds) {
      const vis = this.hopperVisibleIds
      const hidden = new Set<number>()
      this.editorState.lines.forEach((l, i) => {
        const id = l.branchIds[0] ?? ''
        // Visible if in the hopper set OR a freshly-inserted (sentinel) line, so a
        // line typed in the hopper stays visible until save (Step 3d insert-after);
        // the post-save re-derive then folds it into the backing note and the
        // normal filter applies.
        if (!vis.has(id) && !isSentinelBranchId(id)) hidden.add(i)
      })
      this.controller.hiddenIndices = hidden
      // Line 0 (the label) is a fixed boundary — see EditorController.protectTopLine.
      this.controller.protectTopLine = true
      return
    }
    if (parentShowCompleted === false) {
      this.controller.hiddenIndices = computeHiddenIndices(toTabIndentedTexts(this.editorState.lines), false)
    } else {
      this.controller.hiddenIndices = new Set<number>()
    }
  }
}
