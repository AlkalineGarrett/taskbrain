import { toEditorLines, type NoteLine } from '@/data/Note'
import { hopperVisibleBranchIds, hopperNFromVisible } from '@/data/HopperSelection'
import type { DirectiveResult } from '@/dsl/directives/DirectiveResult'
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

  /**
   * The effective N for a hopper session — how many unchecked top-level items the
   * window shows. Recovered from the initial visible set (see
   * [hopperNFromVisible]) rather than threaded through the DSL value round-trip.
   * Drives [recomputeHopperVisibleIds] so a local checkbox toggle re-derives the
   * window from editor state alone. Undefined for non-hopper sessions.
   */
  private hopperN?: number

  /**
   * Directive results for THIS embedded note, keyed by `onceAwareKey(sourceText,
   * lineBranchId)` — the same key `segmentLine` looks them up by. Owned by the
   * session (mirrors Android's `InlineEditSession.directiveResults`) so an in-place
   * directive edit/refresh can override a single entry and re-render just this
   * section. Seeded from `ViewDirectiveRenderer`'s per-note computation via
   * [seedDirectiveResults]; overridden by [updateDirectiveResult].
   */
  directiveResults: Map<string, DirectiveResult> = new Map()

  /** The parent-computed source last seeded, compared by reference so a re-seed of
   *  the SAME object is a no-op (edit/refresh overrides survive re-renders) while a
   *  fresh computation (external change) replaces the baseline. */
  private lastResultsSource: Map<string, DirectiveResult> | null = null

  /**
   * Adopt the parent's freshly-computed results as the display baseline. No-op if
   * the same source object was already seeded — so a local edit/refresh override
   * (see [updateDirectiveResult]) isn't clobbered on every render; a genuinely new
   * source (the `{view}` re-executed after an external change) replaces it.
   */
  seedDirectiveResults(source: Map<string, DirectiveResult> | undefined): void {
    if (source === this.lastResultsSource) return
    this.lastResultsSource = source ?? null
    this.directiveResults = new Map(source ?? [])
  }

  /** Override a single directive's result after an in-place refresh. Replaces the
   *  map (new reference) so a memo keyed on it would invalidate. */
  updateDirectiveResult(key: string, result: DirectiveResult): void {
    this.directiveResults = new Map(this.directiveResults).set(key, result)
  }

  /** Re-key a directive's result after an in-place source-text EDIT (the hash key
   *  changes old→new). Same new-reference invariant as [updateDirectiveResult]. */
  renameDirectiveResult(oldKey: string, newKey: string, result: DirectiveResult): void {
    const next = new Map(this.directiveResults)
    next.delete(oldKey)
    next.set(newKey, result)
    this.directiveResults = next
  }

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
    if (hopperVisibleIds) this.hopperN = hopperNFromVisible(lines, hopperVisibleIds)
    this.undoManager.setBaseline(this.editorState.lines, this.editorState.focusedLineIndex)
    this.updateHiddenIndices()
  }

  /** Adopt a fresh visible set from an external (other-client) backing change,
   *  re-seeding [hopperN] so subsequent local re-derives track the new window. */
  setHopperVisibleIds(visibleIds: Set<string>, backingLines: NoteLine[]): void {
    this.hopperVisibleIds = visibleIds
    this.hopperN = hopperNFromVisible(backingLines, visibleIds)
  }

  /**
   * ADVANCE the hopper window: recompute [hopperVisibleIds] from THIS session's
   * current editor state (root + first-[hopperN]-unchecked subtrees). Call this at
   * SAVE, right after `sortCompletedToBottom` — the just-checked items drop out of
   * the window and the next unchecked ones rise, editor-authoritatively (no save →
   * store → directive re-eval round-trip). Do NOT call it on the toggle itself:
   * the window stays frozen while the user checks items, so a checked line holds
   * its slot (stays visible, no replacement pops in) until save. No-op for
   * non-hopper sessions. See the local-first principle and docs/hopper.md.
   */
  recomputeHopperVisibleIds(): void {
    if (this.hopperN == null) return
    const editorLines: NoteLine[] = this.editorState.lines.map((l) => ({
      content: l.text,
      branchId: l.branchIds[0] ?? '',
      parentBranchId: l.parentBranchId,
    }))
    this.hopperVisibleIds = hopperVisibleBranchIds(editorLines, this.hopperN)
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
      // The window is FROZEN here — it advances only at save (via
      // recomputeHopperVisibleIds), so checking a line keeps it visible in place
      // (it's still in the visible set) rather than popping the next item in.
      const vis = this.hopperVisibleIds
      const hidden = new Set<number>()
      this.editorState.lines.forEach((l, i) => {
        const id = l.branchIds[0] ?? ''
        // Visible if in the hopper set OR a freshly-inserted (not-yet-saved) line,
        // so a line typed in the hopper stays visible until save (Step 3d
        // insert-after); the post-save re-derive then folds it into the backing
        // note and the normal filter applies.
        if (!vis.has(id) && this.editorState.isSavedBranchId(id)) hidden.add(i)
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
