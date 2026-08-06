import { toEditorLines, type NoteLine } from '@/data/Note'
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

  constructor(noteId: string, lines: NoteLine[]) {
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
    this.undoManager.setBaseline(this.editorState.lines, this.editorState.focusedLineIndex)
    this.updateHiddenIndices()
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
}
