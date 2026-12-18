import { LineState } from './LineState'
import { EditorState } from './EditorState'
import { CommandType, UndoManager, type UndoSnapshot } from './UndoManager'
import * as LP from './LinePrefixes'
import { isCheckedLine, isClosedLine, isExplicitlyClosedLine } from '@/data/checkbox'
import { removeDirective, setTemporalDirective, wallClock, stampResolvedAt, stampCanceledAt, advanceCompletedOccurrence, advanceImpliedDescendant, type OccurrenceRollover } from '@/dsl/recurrenceBookkeeping'
import { parseClipboardContent } from './ClipboardParser'
import { sortCompletedToBottomIndexed, toTabIndentedTexts } from './CompletedLineUtils'
import { executePaste } from './PasteHandler'
import { splitBranchIds } from './ContentSimilarity'
import { tabDepth, findStructuralPointerAnomalies, structuralIndentLevels } from './deriveParentBranchIds'
import { noteStore } from '@/data/NoteStore'
import { DeletionSource } from '@/data/DeletionSource'
import { allocateBranchId } from '@/data/BranchId'

export enum OperationType {
  COMMAND_BULLET = 'COMMAND_BULLET',
  COMMAND_CHECKBOX = 'COMMAND_CHECKBOX',
  COMMAND_INDENT = 'COMMAND_INDENT',
  PASTE = 'PASTE',
  CUT = 'CUT',
  DELETE_SELECTION = 'DELETE_SELECTION',
  CHECKBOX_TOGGLE = 'CHECKBOX_TOGGLE',
  ALARM_SYMBOL = 'ALARM_SYMBOL',
  MOVE_LINES = 'MOVE_LINES',
  RECYCLE = 'RECYCLE',
  DIRECTIVE_EDIT = 'DIRECTIVE_EDIT',
  SORT_COMPLETED = 'SORT_COMPLETED',
}

export interface MoveButtonState {
  isEnabled: boolean
  isWarning: boolean
}

// Shared across all EditorController instances so cut in one embedded note
// can recover branchIds when pasted into a different embedded note.
let sharedCutLines: LineState[] = []

/** Snapshot of the current line selection's text + branchIds, for use as
 *  cutLines/movedLines in PasteHandler.recoverCutBranchIds. */
function snapshotSelectedLineStates(state: EditorState): LineState[] {
  const [first, last] = state.getSelectedLineRange()
  return state.lines.slice(first, last + 1)
    .map(l => new LineState(l.text, undefined, [...l.branchIds]))
}

/** Park each cut line's real noteId in NoteStore's reclaim buffer so the
 *  source-note save excludes them from soft-delete. Content key is
 *  tab-stripped so paste at any indent level can match. */
function parkCutIdsForReclaim(cutLines: LineState[]): void {
  for (const line of cutLines) {
    const id = line.branchIds[0]
    // Only park an id that maps to a persisted doc — a never-saved line has
    // nothing to reclaim across a save.
    if (id != null && noteStore.getBranch(id) != null) {
      noteStore.recordCut(id, line.text.replace(/^\t+/, ''))
    }
  }
}

/** After a paste with `cutLines`, drop reclaim entries for any id recovered
 *  in-memory (so a duplicate-content paste doesn't double-claim it), and
 *  cross-save reclaim any pasted line whose fresh id has no doc yet. */
function reclaimRecoveredCutIds(cutLines: LineState[], pastedLines: LineState[]): void {
  for (const cl of cutLines) {
    const id = cl.branchIds[0]
    if (id != null && noteStore.getBranch(id) != null) noteStore.clearPendingCut(id)
  }
  for (const line of pastedLines) {
    const head = line.branchIds[0]
    if (head != null && noteStore.getBranch(head) == null) {
      const stripped = line.text.replace(/^\t+/, '')
      const reclaimed = noteStore.tryReclaim(stripped)
      if (reclaimed != null) line.branchIds = [reclaimed]
    }
  }
}

/** Commit a PasteResult to an EditorState: swap lines, park cursor, clear
 *  selection, fire focus + change notifications. */
function applyPasteResultToState(state: EditorState, result: { lines: LineState[]; cursorLineIndex: number; cursorPosition: number }): void {
  // paste is the one tab→structure boundary that survives the flip —
  // the clipboard payload carries indentation as leading tabs, so freshly-pasted
  // lines arrive tab-prefixed while lines retained from the editor are tab-free.
  // Capture each retained line's pre-paste depth by head id (its identity is
  // unchanged through the paste), so we can give retained lines their existing
  // depth and pasted lines the depth their tabs encode — then strip the tabs so
  // no tab ever lands in `LineState.text`.
  const preDepths = state.tabDepthsFromStructure()
  const depthByHead = new Map<string, number>()
  state.lines.forEach((l, i) => {
    const h = l.branchIds[0]
    if (h != null && !depthByHead.has(h)) depthByHead.set(h, preDepths[i]!)
  })

  const depths = result.lines.map((l) => {
    const tabs = tabDepth(l.text)
    if (tabs > 0) return tabs // freshly pasted line — depth from its tabs
    const h = l.branchIds[0]
    return (h != null ? depthByHead.get(h) : undefined) ?? 0
  })
  // The reported cursor position is measured on the (still-tabbed) cursor line;
  // shift it left by that line's tab count when we strip.
  const cursorTabs = tabDepth(result.lines[result.cursorLineIndex]?.text ?? '')
  // Strip leading tabs from pasted lines.
  result.lines.forEach((l) => {
    const tabs = tabDepth(l.text)
    if (tabs > 0) l.updateFull(l.text.slice(tabs), Math.max(0, l.cursorPosition - tabs))
  })

  state.lines = result.lines
  state.focusedLineIndex = result.cursorLineIndex
  state.lines[result.cursorLineIndex]?.updateFull(
    state.lines[result.cursorLineIndex]!.text,
    Math.max(0, Math.min(result.cursorPosition - cursorTabs, state.lines[result.cursorLineIndex]!.text.length)),
  )
  state.reassignParentsFromDepths(depths, 'paste')
  state.clearSelection()
  state.requestFocusUpdate()
  state.notifyChange()
}

export class EditorController {
  readonly state: EditorState
  readonly undoManager: UndoManager
  /**
   * Hidden lines (completed lines when showCompleted=false), stored by stable
   * line identity so the set survives reorders. `hiddenIndices` is a positional
   * shim — the UI keeps assigning/reading indices while identity is the truth.
   */
  hiddenLineIds: Set<string> = new Set()
  get hiddenIndices(): Set<number> {
    const out = new Set<number>()
    this.state.lines.forEach((l, i) => { if (this.hiddenLineIds.has(l.effectiveId)) out.add(i) })
    return out
  }
  set hiddenIndices(indices: Set<number>) {
    this.hiddenLineIds = new Set([...indices].map((i) => this.state.lines[i]?.effectiveId).filter((id): id is string => id != null))
  }

  /** Deferred groups are move targets even though their text rows are collapsed. */
  private get moveHiddenIndices(): Set<number> {
    return new Set([...this.hiddenIndices].filter(i => !this.state.scheduledHiddenLineIds.has(this.state.lines[i]!.effectiveId)))
  }

  /**
   * Hopper boundary. When true, line 0 (the note's label) is a
   * FIXED boundary: it can't be moved, and no line can move above it. Required
   * because a hopper session edits the FULL backing note and `planSave` pins line
   * 0 to the note id — so moving a task to index 0 would make it the root and
   * demote the note's title (data corruption). Set by the hopper `InlineEditSession`.
   */
  protectTopLine = false

  /** Whether a move [moveUp] from the current selection/block would cross the
   *  protected top boundary (move the label, or land a line at index 0). */
  private moveCrossesTopBoundary(moveUp: boolean): boolean {
    if (!this.protectTopLine) return false
    const s = this.state
    const [rangeFirst] = s.hasSelection ? s.getSelectedLineRange() : s.getLogicalBlock(s.focusedLineIndex)
    if (rangeFirst === 0) return true // the label itself is immovable
    return s.getMoveTarget(moveUp, this.moveHiddenIndices) === 0 // can't land at the label's slot
  }

  /**
   * Lines recently toggled from unchecked to checked (visible at reduced opacity
   * until save), stored by identity so a check-then-move fades the right line.
   * `recentlyCheckedIndices` is a read-only positional shim for render consumers.
   */
  readonly recentlyCheckedLineIds: Set<string> = new Set()
  get recentlyCheckedIndices(): Set<number> {
    const out = new Set<number>()
    this.state.lines.forEach((l, i) => { if (this.recentlyCheckedLineIds.has(l.effectiveId)) out.add(i) })
    return out
  }

  /**
   * Per-line deletion source for the next save. Every line-removal site
   * in the editor records its source here before mutating state; the save
   * layer (`NoteRepository.saveNote`) reads this map to stamp
   * source-tagged `deletionBatchId`s onto docs in its `toDelete` set.
   *
   * Stale entries (a tagged id that ends up surviving — e.g., a moved
   * selection that re-attaches at the drop target) are harmless: the
   * save only consults the map for ids it's already decided to delete.
   *
   * Mirrors `EditorController.pendingSoftDeletes` on Android.
   */
  private readonly pendingSoftDeletes = new Map<string, DeletionSource>()

  constructor(state: EditorState, undoManager?: UndoManager) {
    this.state = state
    this.undoManager = undoManager ?? new UndoManager()
  }

  /** Consume and clear the tracker. Called by the save layer at save time. */
  consumePendingSoftDeletes(): Map<string, DeletionSource> {
    const out = new Map(this.pendingSoftDeletes)
    this.pendingSoftDeletes.clear()
    return out
  }

  /** Discard any tracked entries — used when the editor is re-initialized for a new note. */
  resetPendingSoftDeletes(): void {
    this.pendingSoftDeletes.clear()
  }

  private recordRemoval(branchIds: Iterable<string>, source: DeletionSource): void {
    // Records a deletion SOURCE tag per id. The actual delete set is computed at
    // save time (existing descendants − survivors), which already excludes a
    // never-saved line (id minted but no doc yet), so tagging every removed id
    // here is harmless — an untagged, undeleted id is simply never looked up.
    for (const id of branchIds) {
      this.pendingSoftDeletes.set(id, source)
    }
  }

  private recordRemovalForRange(
    rangeStart: number,
    rangeEnd: number,
    source: DeletionSource,
  ): void {
    const last = Math.min(rangeEnd, this.state.lines.length - 1)
    if (rangeStart < 0 || last < rangeStart) return
    for (let i = rangeStart; i <= last; i++) {
      this.recordRemoval(this.state.lines[i]!.branchIds, source)
    }
  }

  /**
   * Walks from `fromIndex` in `direction` (-1 = up, 1 = down), skipping any
   * lines in [hiddenIndices]. Returns the first visible line index, or null
   * if the walk runs off the edge. Callers typically pass `lineIndex ± 1` to
   * find the visible neighbor of a given line.
   */
  findVisibleNeighbor(fromIndex: number, direction: -1 | 1): number | null {
    const max = this.state.lines.length
    let target = fromIndex
    while (target >= 0 && target < max) {
      if (!this.hiddenLineIds.has(this.state.lines[target]!.effectiveId)) return target
      target += direction
    }
    return null
  }

  // --- Undo/Redo ---

  get canUndo(): boolean { return this.undoManager.canUndo }
  get canRedo(): boolean { return this.undoManager.canRedo }

  commitUndoState(continueEditing = false): void {
    this.undoManager.commitPendingUndoState(this.state.lines, this.state.focusedLineIndex)
    if (continueEditing) {
      this.undoManager.beginEditingLine(
        this.state.lines, this.state.focusedLineIndex, this.state.focusedLineId,
      )
    }
  }

  undo(): UndoSnapshot | null {
    const snapshot = this.undoManager.undo(this.state.lines, this.state.focusedLineIndex)
    if (!snapshot) return null
    this.restoreFromSnapshot(snapshot)
    this.undoManager.beginEditingLine(
      this.state.lines, this.state.focusedLineIndex, this.state.focusedLineId,
    )
    return snapshot
  }

  redo(): UndoSnapshot | null {
    const snapshot = this.undoManager.redo(this.state.lines, this.state.focusedLineIndex)
    if (!snapshot) return null
    this.restoreFromSnapshot(snapshot)
    this.undoManager.beginEditingLine(
      this.state.lines, this.state.focusedLineIndex, this.state.focusedLineId,
    )
    return snapshot
  }

  private restoreFromSnapshot(snapshot: UndoSnapshot): void {
    // D3: snapshot corruption (lineContents and lineBranchIds disagreeing
    // on length) silently turned missing branchIds into empty arrays, dropping
    // line identity on undo. Per `feedback_surface_errors`, fail loud instead.
    if (
      snapshot.lineContents.length !== snapshot.lineBranchIds.length ||
      snapshot.lineContents.length !== snapshot.lineParentBranchIds.length
    ) {
      throw new Error(
        `restoreFromSnapshot: undo snapshot is corrupt — ` +
        `lineContents.length=${snapshot.lineContents.length} ` +
        `lineBranchIds.length=${snapshot.lineBranchIds.length} ` +
        `lineParentBranchIds.length=${snapshot.lineParentBranchIds.length}. ` +
        `Lines would lose their identity or structure.`,
      )
    }
    this.state.lines = snapshot.lineContents.map((t, i) => {
      const line = new LineState(t, undefined, snapshot.lineBranchIds[i]!)
      line.parentBranchId = snapshot.lineParentBranchIds[i] ?? null
      return line
    })
    // restore structural parents directly from the snapshot. A restored
    // pointer that no longer resolves to a preceding line after structural edits is repaired positionally — the current
    // depths, re-derived through the shared arbiter, reattach it validly.
    if (findStructuralPointerAnomalies(this.state.lines).length > 0) {
      this.state.reassignParentsFromDepths(this.state.tabDepthsFromStructure(), 'undo-restore')
    }
    // Prefer the stable focused-line id; fall back to the clamped snapshot
    // position when the id doesn't resolve (a tempId-only line gets a fresh
    // tempId on rebuild above, so its captured id won't be found).
    this.state.focusedLineIndex = this.indexOf(snapshot.focusedLineId)
      ?? Math.max(0, Math.min(snapshot.focusedLineIndex, this.state.lines.length - 1))
    const line = this.state.lines[this.state.focusedLineIndex]
    if (line) {
      line.updateFull(line.text, Math.max(0, Math.min(snapshot.cursorPosition, line.text.length)))
    }
    this.state.clearSelection()
    this.state.requestFocusUpdate()
    this.state.notifyChange()
  }

  resetUndoHistory(): void {
    this.undoManager.reset()
  }

  // --- Operation Executor ---

  private executeOperation<T>(type: OperationType, action: () => T): T {
    this.handlePreOperation(type)
    const result = action()
    this.handlePostOperation(type)
    return result
  }

  private handlePreOperation(type: OperationType): void {
    const s = this.state
    const um = this.undoManager
    switch (type) {
      case OperationType.COMMAND_BULLET:
      case OperationType.COMMAND_CHECKBOX:
      case OperationType.CHECKBOX_TOGGLE:
        um.recordCommand(s.lines, s.focusedLineIndex, this.commandTypeFor(type))
        break
      case OperationType.COMMAND_INDENT:
        um.recordCommand(s.lines, s.focusedLineIndex, CommandType.INDENT)
        break
      case OperationType.PASTE:
      case OperationType.CUT:
      case OperationType.DELETE_SELECTION:
        um.captureStateBeforeChange(s.lines, s.focusedLineIndex)
        break
      case OperationType.ALARM_SYMBOL:
      case OperationType.DIRECTIVE_EDIT:
      case OperationType.SORT_COMPLETED:
        um.commitPendingUndoState(s.lines, s.focusedLineIndex)
        um.captureStateBeforeChange(s.lines, s.focusedLineIndex)
        break
      case OperationType.RECYCLE:
        um.captureStateBeforeChange(s.lines, s.focusedLineIndex)
        break
      case OperationType.MOVE_LINES:
        break // has its own undo handling
    }
  }

  private handlePostOperation(type: OperationType): void {
    const s = this.state
    const um = this.undoManager
    switch (type) {
      case OperationType.COMMAND_BULLET:
      case OperationType.COMMAND_CHECKBOX:
      case OperationType.CHECKBOX_TOGGLE:
        um.commitAfterCommand(s.lines, s.focusedLineIndex, this.commandTypeFor(type))
        break
      case OperationType.CUT:
      case OperationType.DELETE_SELECTION:
      case OperationType.DIRECTIVE_EDIT:
      case OperationType.SORT_COMPLETED:
      case OperationType.PASTE:
        // The op's undo point was already pushed in the pre-op (captureStateBeforeChange). Re-arm the pending
// snapshot so the NEXT keystroke is captured as its own undo entry.
        um.beginEditingLine(s.lines, s.focusedLineIndex, s.focusedLineId)
        break
      case OperationType.COMMAND_INDENT:
        // Indent/unindent captured a pending snapshot but never pushed or marked —
        // so canUndo stayed false after a single indent. Mark it uncommitted so the
        // undo button lights up immediately (consecutive indents still group).
        um.markContentChanged()
        break
      case OperationType.ALARM_SYMBOL:
      case OperationType.MOVE_LINES:
        break
      case OperationType.RECYCLE:
        um.beginEditingLine(s.lines, s.focusedLineIndex, s.focusedLineId)
        break
    }
  }

  private commandTypeFor(type: OperationType): CommandType {
    switch (type) {
      case OperationType.COMMAND_BULLET: return CommandType.BULLET
      case OperationType.COMMAND_CHECKBOX:
      case OperationType.CHECKBOX_TOGGLE: return CommandType.CHECKBOX
      case OperationType.COMMAND_INDENT: return CommandType.INDENT
      default: return CommandType.OTHER
    }
  }

  // --- Command Operations ---

  toggleBullet(): void {
    this.executeOperation(OperationType.COMMAND_BULLET, () => {
      this.state.toggleBulletInternal()
    })
  }

  toggleCheckbox(): void {
    const [startLine, endLine] = this.state.getSelectedLineRange()
    // Capture each line's before-state so the command-bar toggle drives the SAME implication
    // cascade as a gutter tap (docs/unified-schedule.md) — no perplexing inconsistency between
    // the two ways to check a box. The command-bar cycle only ever produces ☐/☑/plain (never
    // ⊘/▣), so "closed after" == "checked after".
    const before = new Map<number, { wasUnchecked: boolean; wasClosed: boolean }>()
    for (let i = startLine; i <= endLine; i++) {
      const line = this.state.lines[i]
      before.set(i, {
        wasUnchecked: (line?.prefix ?? '').includes(LP.CHECKBOX_UNCHECKED),
        wasClosed: isClosedLine(line?.text ?? ''),
      })
    }
    const implied: number[] = []
    const reverted: number[] = []
    this.executeOperation(OperationType.COMMAND_CHECKBOX, () => {
      this.state.toggleCheckboxInternal()
      for (const [i, b] of before) {
        const line = this.state.lines[i]
        const nowChecked = line ? isCheckedLine(line.text) : false
        if (b.wasUnchecked && nowChecked) implied.push(...this.cascadeImpliedToDescendants(i)) // ☐→☑ closes it
        else if (b.wasClosed && !nowChecked) reverted.push(...this.cascadeRevertImpliedToDescendants(i)) // closed→open
      }
    })
    for (const [lineIndex, b] of before) this.trackRecentlyChecked(lineIndex, b.wasUnchecked)
    for (const i of implied) this.trackRecentlyClosed(i)
    for (const i of reverted) this.untrackRecentlyClosed(i)
  }

  indent(): void {
    this.executeOperation(OperationType.COMMAND_INDENT, () => {
      this.state.indentInternal(this.hiddenIndices)
    })
  }

  unindent(): void {
    this.executeOperation(OperationType.COMMAND_INDENT, () => {
      this.state.unindentInternal(this.hiddenIndices)
    })
  }

  paste(plainText: string, html?: string | null): void {
    this.executeOperation(OperationType.PASTE, () => {
      const parsed = parseClipboardContent(plainText, html ?? null)
      const cutLines = sharedCutLines
      sharedCutLines = []
      // Pre-record selection lines so executePaste's "replace the selection"
      // semantics tag any genuinely-removed ids. Lines that the new paste
      // re-claims (same id reappears) survive — the stale tag is harmless.
      if (this.state.hasSelection) {
        const [first, last] = this.state.getSelectedLineRange()
        this.recordRemovalForRange(first, last, DeletionSource.PASTE_REPLACE)
      }
      const result = executePaste(
        this.state.lines,
        this.state.focusedLineIndex,
        this.state.selection,
        parsed,
        cutLines.length > 0 ? cutLines : undefined,
      )
      reclaimRecoveredCutIds(cutLines, result.lines)
      applyPasteResultToState(this.state, result)
    })
  }

  /**
   * Read the system clipboard and paste. Used by both cmd+v and the paste
   * button — cmd+v can't always rely on the native paste event firing
   * (clipboard-manager extensions and macOS shortcuts can suppress it), so
   * we read explicitly via the async clipboard API.
   */
  async pasteFromClipboard(): Promise<void> {
    try {
      const items = await navigator.clipboard.read()
      for (const item of items) {
        const text = item.types.includes('text/plain')
          ? await (await item.getType('text/plain')).text()
          : ''
        const html = item.types.includes('text/html')
          ? await (await item.getType('text/html')).text()
          : null
        if (text || html) {
          this.paste(text, html)
          return
        }
      }
    } catch {
      // read() unavailable or denied — fall through to readText()
    }
    const text = await navigator.clipboard.readText()
    if (text) this.paste(text, null)
  }

  cutSelection(): string | null {
    if (!this.state.hasSelection) return null
    return this.executeOperation(OperationType.CUT, () => {
      sharedCutLines = snapshotSelectedLineStates(this.state)
      // Park cut ids in the reclaim buffer so the source-note save skips
      // soft-delete. A paste in this session recovers identity by content
      // match; unmatched cuts get cut-delete on save and stay reclaimable
      // until a later paste claims them.
      parkCutIdsForReclaim(sharedCutLines)

      const clipText = this.getSelectedTextWithPrefix(true)
      if (clipText.length > 0) {
        void navigator.clipboard.writeText(clipText)
        this.state.deleteSelectionInternal()
      }
      return clipText.length > 0 ? clipText : null
    })
  }

  // Callers retain their own undo boundary: explicit delete is a command,
  // while keyboard deletion participates in the current editing operation.
  private deleteSelectedContent(): void {
    const [first, last] = this.state.getSelectedLineRange()
    this.recordRemovalForRange(first, last, DeletionSource.SELECTION_DELETE)
    this.state.deleteSelectionInternal()
  }

  deleteSelectionWithUndo(): void {
    if (!this.state.hasSelection) return
    this.executeOperation(OperationType.DELETE_SELECTION, () => {
      this.deleteSelectedContent()
    })
  }

  insertAtEndOfCurrentLine(text: string): void {
    this.executeOperation(OperationType.ALARM_SYMBOL, () => {
      this.state.insertAtEndOfCurrentLineInternal(text)
    })
  }

  confirmDirectiveEdit(lineId: string, startOffset: number, endOffset: number, newText: string): void {
    const lineIndex = this.indexOf(lineId)
    if (lineIndex == null) return
    this.executeOperation(OperationType.DIRECTIVE_EDIT, () => {
      const line = this.state.lines[lineIndex]
      if (!line) return
      const content = line.content
      if (startOffset < 0 || endOffset > content.length || startOffset > endOffset) return

      const newContent = content.substring(0, startOffset) + newText + content.substring(endOffset)
      line.updateContent(newContent, line.contentCursorPosition)
      this.state.notifyChange()
    })
  }

  // --- Move Lines ---

  /** Command-bar enablement for the indent / unindent buttons. */
  getIndentState(): MoveButtonState {
    return { isEnabled: this.state.canIndent(this.hiddenIndices), isWarning: false }
  }

  getUnindentState(): MoveButtonState {
    return { isEnabled: this.state.canUnindent(this.hiddenIndices), isWarning: false }
  }

  getMoveUpState(): MoveButtonState {
    return {
      isEnabled: !this.moveCrossesTopBoundary(true) && this.state.getMoveTarget(true, this.moveHiddenIndices) != null,
      isWarning: this.state.wouldOrphanChildren(),
    }
  }

  getMoveDownState(): MoveButtonState {
    return {
      isEnabled: !this.moveCrossesTopBoundary(false) && this.state.getMoveTarget(false, this.moveHiddenIndices) != null,
      isWarning: this.state.wouldOrphanChildren(),
    }
  }

  moveUp(): boolean {
    return this.performMove(true)
  }

  moveDown(): boolean {
    return this.performMove(false)
  }

  private performMove(moveUp: boolean): boolean {
    // Hopper boundary: never move the label or land a line above it (would demote
    // the note's title on save). Also guards gestures, not just the command bar.
    if (this.moveCrossesTopBoundary(moveUp)) return false
    const s = this.state
    let rangeFirst: number, rangeLast: number
    if (s.hasSelection) {
      ;[rangeFirst, rangeLast] = s.getSelectedLineRange()
    } else {
      ;[rangeFirst, rangeLast] = s.getLogicalBlock(s.focusedLineIndex)
    }
    const target = s.getMoveTarget(moveUp, this.moveHiddenIndices)
    if (target == null) return false

    this.undoManager.recordMoveCommand(s.lines, s.focusedLineIndex, [rangeFirst, rangeLast])
    const newRange = s.moveLinesInternal(rangeFirst, rangeLast, target)
    if (newRange) {
      this.undoManager.updateMoveRange(newRange)
      this.undoManager.markContentChanged()
      s.requestScrollIntoView()
    }
    return newRange != null
  }

  getRecycleState(): MoveButtonState {
    return {
      isEnabled: this.state.getRecyclePlan() != null,
      isWarning: false,
    }
  }

  /**
   * Move the focused line's logical block (or eligible selection) past the
   * contiguous same-state same-indent siblings that follow. Returns false
   * when there's nothing to leapfrog. Each call is its own undo entry —
   * consecutive recycles are deliberately not grouped (see docs/undo-redo-architecture.md).
   *
   * Focus stays at the original line *index* (the position the cursor was
   * in), not on the moved line. Recycle's UX is "defer this task and bring
   * up the next one" — chasing the deferred line to the bottom would make
   * the button immediately disable itself and prevent the user from
   * recycling further items at the same cursor position. This deliberately
   * diverges from move-up / move-down's focus-follows-the-line semantics.
   */
  recycle(): boolean {
    const s = this.state
    const plan = s.getRecyclePlan()
    if (plan == null) return false

    let moved = false
    this.executeOperation(OperationType.RECYCLE, () => {
      const newRange = s.moveLinesInternal(plan.rangeFirst, plan.rangeLast, plan.target, 'recycle')
      if (newRange) {
        moved = true
        s.clearSelection()
        s.focusedLineIndex = plan.rangeFirst
        const line = s.lines[plan.rangeFirst]
        if (line) line.updateFull(line.text, line.text.length)
        s.requestScrollIntoView()
      }
    })
    return moved
  }

  /**
   * The line transforms that must run at EVERY save, on the MAIN controller AND every
   * dirty embedded session's controller — the single home for this class so a new save
   * transform is added once and both surfaces + all save paths inherit it (see
   * docs/main-vs-inline-editor.md). `commitUndoState` stays main-only (global undo).
   * Applies occurrence reversals, resolution stamps, recurrence advance, and band ordering.
   */
  prepareForSave(nowMs = Date.now(), zoneId = Intl.DateTimeFormat().resolvedOptions().timeZone): void {
    // Save transforms rewrite lines (stamps, advances) and reorder them; keep the selection on
    // its lines rather than letting its global offsets land on other text.
    this.state.preservingSelection(() => this.applySaveTransforms(nowMs, zoneId))
  }

  private applySaveTransforms(nowMs: number, zoneId: string): void {
    for (const [id, entry] of this.state.occurrenceReversals) {
      const line = this.state.lines.find(l => l.effectiveId === id)
      if (!line) continue
      let text = removeDirective(removeDirective(line.text, 'resolved_at'), 'canceled_at')
      if (entry.due) text = setTemporalDirective(text, 'due', entry.due.replace('T', ' '))
      // Reversal explicitly reactivates the restored occurrence.
      text = setTemporalDirective(text, 'reactivated_at', wallClock(nowMs, zoneId))
      line.updateFull(LP.addPrefix(text, LP.CHECKBOX_UNCHECKED), 0)
      this.state.historyChanges.set(id, { entry, remove: true })
    }
    this.state.occurrenceReversals.clear()
    this.stampResolutionOnClosedLines(nowMs, zoneId)
    for (const [id, rollover] of this.advanceRecurringOnSave(nowMs, zoneId)) {
      this.state.historyChanges.set(id, { entry: { branchId: id, anchorMs: rollover.anchorMs,
        glyph: rollover.glyph, due: rollover.dueIso, resolvedAt: rollover.resolvedAtIso }, remove: false })
    }
    this.sortCompletedToBottom(nowMs, zoneId)
  }

  /** Stamp resolution audits at save. Recurring terminal glyphs get a due anchor and resolved_at; plain cancellations get canceled_at. This is idempotent and I/O-free. */
  stampResolutionOnClosedLines(nowMs: number, zoneId: string): boolean {
    let changed = false
    for (const line of this.state.lines) {
      // Dispatch on the closing glyph so each line is parsed at most once (the stamp
      // fns each re-parse internally); open/plain lines skip both entirely.
      const stamped = isClosedLine(line.text)
        ? stampResolvedAt(line.text, nowMs, zoneId) ?? stampCanceledAt(line.text, nowMs, zoneId)
        : null
      if (stamped == null) continue
      line.updateFull(stamped, Math.min(line.cursorPosition, stamped.length))
      changed = true
    }
    return changed
  }

  /** Reorder existing line objects for a clock transition, without a content write or undo step. */
  applyBandDisplayOrder(idOrder: readonly string[], nowMs: number, zone: string): void {
    // The order was computed from the lines at an earlier render; apply it by line id, and skip
    // it if the lines have changed since (a positional permutation would drop or misplace lines).
    const current = this.state.lines.map((l) => l.effectiveId)
    const index = new Map(current.map((id, i) => [id, i]))
    if (idOrder.length !== current.length || index.size !== current.length || idOrder.some((id) => !index.has(id))) return
    const permutation = idOrder.map((id) => index.get(id)!)
    if (permutation.every((value, i) => value === i)) return
    this.state.permuteLines(permutation)
    this.state.onBandDisplayOrderChanged?.(nowMs, zone)
    this.state.requestSilentUpdate()
  }


  advanceRecurringOnSave(nowMs: number, zoneId: string): Array<[string, OccurrenceRollover]> {
    const rollovers: Array<[string, OccurrenceRollover]> = []
    // Only explicitly-closed (☑/⊘) lines advance on their own; a standalone ▣ never advances
    // independently. When a parent advances, its governed ▣ descendants advance with it.
    for (let i = 0; i < this.state.lines.length; i++) {
      const line = this.state.lines[i]!
      if (!isExplicitlyClosedLine(line.text)) continue
      const rollover = advanceCompletedOccurrence(line.text, zoneId)
      if (rollover == null) continue
      const branchId = line.branchIds[0]
      if (branchId == null) continue
      line.updateFull(rollover.newLineText, Math.min(line.cursorPosition, rollover.newLineText.length))
      rollovers.push([branchId, rollover])
      this.advanceImpliedDescendants(i, nowMs, zoneId, rollovers)
    }
    if (rollovers.length > 0) this.state.notifyChange()
    return rollovers
  }

  /**
   * When the parent at `parentIndex` advances, cascade to its governed ▣ descendants:
   * a recurring ▣ rolls to its next occurrence (logging history via a pushed rollover);
   * a non-recurring ▣ reverts to ☐ (no history). Uses `cascadeOverGovernedDescendants`,
   * which already skips explicitly-closed (☑/⊘) subtrees and recurses through ▣/☐, so
   * one call covers all governed ▣ descendants at all depths.
   */
  private advanceImpliedDescendants(parentIndex: number, nowMs: number, zoneId: string, rollovers: Array<[string, OccurrenceRollover]>): void {
    this.cascadeOverGovernedDescendants(parentIndex, (d) => {
      if (!d.prefix.includes(LP.CHECKBOX_IMPLIED)) return false
      const rollover = advanceImpliedDescendant(d.text, nowMs, zoneId)
      if (rollover != null) {
        d.updateFull(rollover.newLineText, Math.min(d.cursorPosition, rollover.newLineText.length))
        const branchId = d.branchIds[0]
        if (branchId != null) rollovers.push([branchId, rollover])
      } else {
        d.setCheckedState(false) // non-recurring ▣ → revert to ☐
      }
      return true
    })
  }

  /**
   * Partitions each sibling group into FUTURE, ACTIVE, HIDDEN, and COMPLETED at save.
   * Called at save time so undo restores the pre-sort order.
   * @returns true if any reordering occurred
   */
  sortCompletedToBottom(nowMs = Date.now(), zoneId = Intl.DateTimeFormat().resolvedOptions().timeZone): boolean {
    this.recentlyCheckedLineIds.clear()
    const currentTexts = this.state.lines.map((l) => l.text)
    // Sort using the tab-indented (depth-aware) view, but apply the permutation
    // to the tab-free texts so no tab lands back in `LineState.text`.
    const permutation = sortCompletedToBottomIndexed(toTabIndentedTexts(this.state.lines), nowMs, zoneId)
    const sorted = permutation.map((origIdx) => currentTexts[origIdx]!)
    if (sorted.every((t, i) => t === currentTexts[i])) return false
    // permuteLines moves the line objects (moving content between them made a click on one
    // checkbox toggle another, B2) and keeps the selection on its lines. Depth travels with the
    // line, so permute the pre-sort structural depths the same way.
    const oldDepths = this.state.tabDepthsFromStructure()
    this.executeOperation(OperationType.SORT_COMPLETED, () => {
      this.state.permuteLines(permutation)
      this.state.reassignParentsFromDepths(permutation.map((origIdx) => oldDepths[origIdx] ?? 0), 'sort-completed')
      this.state.notifyChange()
    })
    return true
  }

  /**
   * Returns the selected text, prepending the first line's prefix when selection starts at content boundary.
   *
   * `normalizeIndentToRoot`: strip the block's common indentation so its shallowest
   * line sits at level 0. External-clipboard callers (copy/cut) pass true so a paste
   * into another app lands at the target's indentation, not the note's absolute depth.
   * Internal move callers keep it false — they hand the text straight to paste, which
   * re-anchors relative to the destination, so normalization there would be a no-op.
   */
  private getSelectedTextWithPrefix(normalizeIndentToRoot = false): string {
    const text = this.state.getSelectedText()
    if (text.length === 0) return text

    const [selStart, selEnd] = this.state.getEffectiveSelectionRange()
    const [startLine, startLocal] = this.state.getLineAndLocalOffset(selStart)
    const [endLine, endLocal] = this.state.getLineAndLocalOffset(selEnd)

    // Single-line selection: prepend prefix only when selection starts exactly at
    // the content boundary (full content from the start is selected). Partial
    // in-line selections are returned as-is — no depth tabs for an inline copy.
    if (startLine === endLine) {
      const firstLine = this.state.lines[startLine]
      if (firstLine) {
        const prefix = firstLine.prefix
        if (prefix.length > 0 && startLocal === prefix.length) return prefix + text
      }
      return text
    }

    // Multi-line selection: re-add each line's structural-depth tabs (depth left `LineState.text`) so the
// clipboard carries hierarchy for external
    // paste and internal re-paste. A line whose start is inside the selection gets
    // its depth tabs; a partially-selected first line does not. When normalizing,
    // subtract the block's shallowest depth (minDepth) from every line — minDepth
    // spans all selected content lines (a partially-selected first line counts toward
    // it even though it emits no tabs). The trailing boundary line (endLocal === 0)
    // is not content: `lastContentLine` excludes it from both the min scan and the
    // emit loop, and a bare terminator is appended afterward.
    const depths = this.state.tabDepthsFromStructure()
    const lastContentLine = endLocal === 0 && endLine > startLine ? endLine - 1 : endLine
    let minDepth = 0
    if (normalizeIndentToRoot) {
      minDepth = depths[startLine] ?? 0
      for (let i = startLine + 1; i <= lastContentLine; i++) minDepth = Math.min(minDepth, depths[i] ?? 0)
    }
    const parts: string[] = []
    for (let i = startLine; i <= lastContentLine; i++) {
      const line = this.state.lines[i]!
      const from = i === startLine ? startLocal : 0
      const to = i === endLine ? endLocal : line.text.length
      const tabs = from === 0 ? '\t'.repeat(Math.max(0, (depths[i] ?? 0) - minDepth)) : ''
      parts.push(tabs + line.text.slice(from, to))
    }
    // Trailing boundary: the selection ends at the very start of `endLine`, so that
    // line is only a boundary, not content. Emit a bare terminator so the clip ends
    // in a clean "\n" rather than a stray whitespace line paste treats as content.
    if (endLocal === 0 && endLine > startLine) parts.push('')
    return parts.join('\n')
  }

  moveSelectionTo(targetGlobalOffset: number): void {
    if (!this.state.hasSelection) return
    const [selStart, selEnd] = this.state.getEffectiveSelectionRange()
    // No-op if dropping inside the selection
    if (targetGlobalOffset >= selStart && targetGlobalOffset <= selEnd) return

    this.undoManager.captureStateBeforeChange(this.state.lines, this.state.focusedLineIndex)

    // Most cuts re-attach via executePaste's reuse, so they won't end up
    // in toDelete; tagging them is a safety net for edge cases where a
    // moved id ends up genuinely removed.
    const [moveFirst, moveLast] = this.state.getSelectedLineRange()
    this.recordRemovalForRange(moveFirst, moveLast, DeletionSource.MOVE)

    const clipText = this.getSelectedTextWithPrefix()
    const movedLines = snapshotSelectedLineStates(this.state)
    this.state.deleteSelectionInternal()

    // Adjust target offset for removed text
    const adjustedTarget = targetGlobalOffset > selEnd
      ? targetGlobalOffset - (selEnd - selStart)
      : targetGlobalOffset

    const [lineIndex, localOffset] = this.state.getLineAndLocalOffset(adjustedTarget)
    this.state.focusedLineIndex = lineIndex
    this.state.lines[lineIndex]?.updateFull(this.state.lines[lineIndex]!.text, localOffset)

    const parsed = parseClipboardContent(clipText, null)
    const result = executePaste(
      this.state.lines,
      this.state.focusedLineIndex,
      this.state.selection,
      parsed,
      movedLines,
    )
    applyPasteResultToState(this.state, result)
    this.undoManager.beginEditingLine(this.state.lines, this.state.focusedLineIndex, this.state.focusedLineId)
  }

  /**
   * Move the current selection from this editor into another editor at the
   * given target offset. Behaves like cut+paste between two notes: the moved
   * lines retain their original branchIds via PasteHandler.recoverCutBranchIds,
   * and source's save is taught (via NoteStore.recordCut) not to soft-delete
   * those ids. Two undo entries are recorded — one per editor — coordinated
   * by UnifiedUndoManager so the user reverts with two presses (or one when
   * wrapped in `withGroup`).
   */
  moveSelectionAcrossEditors(target: EditorController, targetGlobalOffset: number): void {
    if (target === this) {
      this.moveSelectionTo(targetGlobalOffset)
      return
    }
    if (!this.state.hasSelection) return

    const clipText = this.getSelectedTextWithPrefix()
    if (clipText.length === 0) return

    const movedLines = snapshotSelectedLineStates(this.state)
    parkCutIdsForReclaim(movedLines)

    this.undoManager.captureStateBeforeChange(this.state.lines, this.state.focusedLineIndex)
    this.state.deleteSelectionInternal()
    this.state.requestFocusUpdate()
    this.state.notifyChange()

    target.undoManager.captureStateBeforeChange(target.state.lines, target.state.focusedLineIndex)
    const [tLineIndex, tLocalOffset] = target.state.getLineAndLocalOffset(targetGlobalOffset)
    target.state.focusedLineIndex = tLineIndex
    target.state.lines[tLineIndex]?.updateFull(target.state.lines[tLineIndex]!.text, tLocalOffset)

    const parsed = parseClipboardContent(clipText, null)
    const result = executePaste(
      target.state.lines,
      target.state.focusedLineIndex,
      target.state.selection,
      parsed,
      movedLines,
    )
    reclaimRecoveredCutIds(movedLines, result.lines)
    applyPasteResultToState(target.state, result)
    target.undoManager.beginEditingLine(target.state.lines, target.state.focusedLineIndex, target.state.focusedLineId)
  }

  copySelection(): void {
    const text = this.getSelectedTextWithPrefix(true)
    if (text.length > 0) {
      void navigator.clipboard.writeText(text)
    }
  }

  clearSelection(): void {
    const selectionStart = Math.min(this.state.selection.start, this.state.selection.end)
    this.state.clearSelection()
    this.setCursorFromGlobalOffset(selectionStart)
  }

  /**
   * "Select children": grow the current selection to be subtree-complete — pull
   * every selected line's descendants in. One-shot, grow-down only
   * (`min(selected) .. max{ getLogicalBlock(i)[1] }`); a no-op when already
   * complete. Hidden (completed) descendants are included — getLogicalBlock walks
   * the full line list, matching move-line's block. Mirror of Android.
   */
  selectChildren(): void {
    const [first, last] = this.state.getSelectedLineRange()
    const newLast = this.subtreeCompleteLast(first, last)
    if (newLast > last) this.state.selectLineRange(first, newLast)
  }

  /** Whether selectChildren would grow the selection — the menu-item enablement. */
  canSelectChildren(): boolean {
    const [first, last] = this.state.getSelectedLineRange()
    return this.subtreeCompleteLast(first, last) > last
  }

  private subtreeCompleteLast(first: number, last: number): number {
    let result = last
    for (let i = first; i <= last; i++) result = Math.max(result, this.state.getLogicalBlock(i)[1])
    return result
  }

  // --- Text Input ---

  insertText(lineIndex: number, text: string): void {
    if (text.includes('\n')) {
      const parts = text.split('\n')
      parts.forEach((part, index) => {
        if (index > 0) {
          this.splitLineAt(lineIndex + index - 1)
        }
        if (part.length > 0) {
          this.insertTextAtCursor(lineIndex + index, part)
        }
      })
      return
    }

    if (this.state.hasSelection) {
      this.state.replaceSelectionInternal(text)
      return
    }

    this.insertTextAtCursor(lineIndex, text)
  }

  private insertTextAtCursor(lineIndex: number, text: string): void {
    const line = this.state.lines[lineIndex]
    if (!line) return
    const cursor = line.cursorPosition
    const newText = line.text.substring(0, cursor) + text + line.text.substring(cursor)
    line.updateFull(newText, cursor + text.length)
    this.state.requestFocusUpdate()
    this.state.notifyChange()
  }

  deleteBackward(lineId: string): void {
    const lineIndex = this.indexOf(lineId)
    if (lineIndex == null) return
    if (this.state.hasSelection) {
      this.deleteSelectedContent()
      this.undoManager.markContentChanged()
      return
    }

    const line = this.state.lines[lineIndex]
    if (!line) return
    const cursor = line.cursorPosition

    if (cursor <= line.prefix.length) {
      if (lineIndex <= 0) return
      const target = this.findVisibleNeighbor(lineIndex - 1, -1)
      if (target === null) return
      const previousLine = this.state.lines[target]
      if (!previousLine) return

      const currentHasContent = line.content.length > 0
      const previousHasContent = previousLine.content.length > 0

      if (previousHasContent) {
        // Previous line has content: merge current content into it
        this.recordRemoval(line.branchIds, DeletionSource.BACKSPACE_MERGE)
        this.mergeToPreviousLine(lineIndex, target)
      } else if (currentHasContent) {
        // Current has content, previous is empty: delete previous line, keep current
        this.recordRemoval(previousLine.branchIds, DeletionSource.BACKSPACE_MERGE)
        this.deleteLineAndMergeIds(line, previousLine, target, target)
      } else {
        // Neither has content: keep previous, delete current
        this.recordRemoval(line.branchIds, DeletionSource.BACKSPACE_MERGE)
        this.deleteLineAndMergeIds(previousLine, line, lineIndex, target)
      }
      return
    }

    const newText = line.text.substring(0, cursor - 1) + line.text.substring(cursor)
    line.updateFull(newText, cursor - 1)
    this.state.requestFocusUpdate()
    this.state.notifyChange()
    this.undoManager.markContentChanged()
  }

  deleteForward(lineId: string): void {
    const lineIndex = this.indexOf(lineId)
    if (lineIndex == null) return
    if (this.state.hasSelection) {
      this.deleteSelectedContent()
      this.undoManager.markContentChanged()
      return
    }

    const line = this.state.lines[lineIndex]
    if (!line) return
    const cursor = line.cursorPosition

    if (cursor >= line.text.length) {
      const target = this.findVisibleNeighbor(lineIndex + 1, 1)
      if (target === null) return
      const nextLine = this.state.lines[target]
      if (!nextLine) return

      const currentHasContent = line.content.length > 0
      const nextHasContent = nextLine.content.length > 0

      if (currentHasContent) {
        // Current line has content: merge next content into it
        this.recordRemoval(nextLine.branchIds, DeletionSource.DELETE_MERGE)
        this.mergeNextLine(lineIndex, target)
      } else if (nextHasContent) {
        // Next has content, current is empty: delete current, keep next (preserves next's prefix)
        this.recordRemoval(line.branchIds, DeletionSource.DELETE_MERGE)
        this.deleteLineAndMergeIds(nextLine, line, lineIndex, lineIndex)
      } else {
        // Neither has content: keep current, delete next
        this.recordRemoval(nextLine.branchIds, DeletionSource.DELETE_MERGE)
        this.deleteLineAndMergeIds(line, nextLine, target, lineIndex)
      }
      return
    }

    const newText = line.text.substring(0, cursor) + line.text.substring(cursor + 1)
    line.updateFull(newText, cursor)
    this.state.requestFocusUpdate()
    this.state.notifyChange()
    this.undoManager.markContentChanged()
  }

  // --- Line Operations ---

  private getNewLinePrefix(currentPrefix: string, preserveChecked: boolean): string {
    // A new line after a checked or cancelled task starts as an actionable
    // unchecked task — never born checked/cancelled.
    return preserveChecked ? currentPrefix : LP.demoteToUnchecked(currentPrefix)
  }

  private createNewLineWithPrefix(
    lineIndex: number,
    newLineContent: string,
    currentPrefix: string,
    branchIds: string[] = [],
    preserveChecked: boolean,
    preDepths: number[],
    inheritedPrefix?: string,
    inheritedDepth?: number,
  ): void {
    // `preDepths` is required and MUST be captured by the caller before any
    // branchId reassignment — split arbitration can move the original id onto the
    // after-half, transiently dangling a child's pointer, so a later structural
    // read would miscompute its depth.
    const depths = preDepths
    const srcDepth = depths[lineIndex] ?? 0

    // When the source line has a first child, the caller passes that child's prefix
    // and depth: the new line inherits them so Enter on a parent starts a new
    // sibling of its children rather than a sibling of the parent. With no child,
    // the new line continues at the source line's own prefix and depth.
    const basePrefix = inheritedPrefix ?? currentPrefix
    const insertDepth = inheritedDepth ?? srcDepth

    const newLinePrefix = this.getNewLinePrefix(basePrefix, preserveChecked)
    const newLineText = newLinePrefix + newLineContent
    const newLineCursor = newLinePrefix.length
    this.state.lines.splice(lineIndex + 1, 0, new LineState(newLineText, newLineCursor, branchIds))
    this.state.reassignParentsFromDepths(
      [...depths.slice(0, lineIndex + 1), insertDepth, ...depths.slice(lineIndex + 1)],
      'split',
    )
    this.state.focusedLineIndex = lineIndex + 1
    this.state.requestFocusUpdate()
    this.state.notifyChange()
  }

  splitLine(lineId: string): void {
    const lineIndex = this.indexOf(lineId)
    if (lineIndex != null) this.splitLineAt(lineIndex)
  }

  /**
   * Inserts an empty line before `lines[index]` (`index === lines.length` appends) at
   * tab-convention `depth`, and focuses it. Backs the "+" buttons, which reach gaps the user
   * can't put a cursor next to: a pure-view line hides its own row, so nothing is clickable
   * beside it.
   *
   * `index === 0` keeps the root branch (the noteId) on top so references to the note still
   * resolve: line 0 is emptied in place and its old text moves to a new branch as line 1.
   */
  insertEmptyLine(index: number, depth: number): void {
    if (index < 0 || index > this.state.lines.length) return
    this.undoManager.prepareForStructuralChange(this.state.lines, this.state.focusedLineIndex)
    this.state.clearSelection()
    const depths = this.state.tabDepthsFromStructure()
    const root = index === 0 ? this.state.lines[0] : undefined
    if (root) {
      this.state.lines.splice(1, 0, new LineState(root.text, 0, [allocateBranchId()]))
      root.updateFull('', 0)
      this.state.reassignParentsFromDepths([0, 0, ...depths.slice(1)], 'insert')
    } else {
      this.state.lines.splice(index, 0, new LineState('', 0, [allocateBranchId()]))
      this.state.reassignParentsFromDepths([...depths.slice(0, index), depth, ...depths.slice(index)], 'insert')
    }
    this.state.focusedLineIndex = index
    this.state.requestFocusUpdate()
    this.state.notifyChange()
    this.undoManager.continueAfterStructuralChange(this.state.focusedLineId)
  }

  private splitLineAt(lineIndex: number): void {
    this.undoManager.prepareForStructuralChange(this.state.lines, this.state.focusedLineIndex)
    this.state.clearSelection()
    const line = this.state.lines[lineIndex]
    if (!line) return
    const cursor = line.cursorPosition
    const prefix = line.prefix

    if (cursor < prefix.length) {
      // Cursor inside prefix: text-level split with no prefix continuation on
      // the new line. Whole content goes to the after-line.
      const beforeText = line.text.substring(0, cursor)
      const afterText = line.text.substring(cursor)
      // Capture depths BEFORE splitBranchIds: arbitration can move the original
      // id to the after-half, which transiently dangles any child's pointer and
      // would make a post-split structural read miscompute the child's depth.
      const depths = this.state.tabDepthsFromStructure()
      const srcDepth = depths[lineIndex] ?? 0
      const [currentBranchIds, newBranchIds] = splitBranchIds(
        line.branchIds, 0, afterText.length, false, afterText.length > 0, line.branchIdContentLengths,
      )
      line.updateFull(beforeText, beforeText.length)
      line.branchIds = currentBranchIds
      this.state.lines.splice(lineIndex + 1, 0, new LineState(afterText, 0, newBranchIds))
      this.state.reassignParentsFromDepths(
        [...depths.slice(0, lineIndex + 1), srcDepth, ...depths.slice(lineIndex + 1)],
        'split',
      )
      this.state.focusedLineIndex = lineIndex + 1
      this.state.requestFocusUpdate()
      this.state.notifyChange()
    } else {
      const beforeContent = line.text.substring(prefix.length, cursor)
      const afterContent = line.text.substring(cursor)
      // Whichever side of the split is empty gets unchecked.
      // Mid-line split: both stay checked.
      // Cursor at end: new line is empty → uncheck new line.
      // Cursor at start of content: current line is empty → uncheck current, keep new checked.
      this.splitLineByContent(lineIndex, line, beforeContent, afterContent, afterContent.length > 0)
      if (
        beforeContent.length === 0 &&
        (prefix.includes(LP.CHECKBOX_CHECKED) || prefix.includes(LP.CHECKBOX_CANCELLED))
      ) {
        const uncheckedText = LP.demoteToUnchecked(line.text)
        line.updateFull(uncheckedText, uncheckedText.length)
      }
    }

    this.undoManager.continueAfterStructuralChange(this.state.focusedLineId)
  }

  /**
   * Splits a line at a content boundary: writes [beforeContent] to the existing line
   * (preserving prefix), inserts a new line below with [afterContent] and a continued
   * prefix (per [preserveCheckedAfter]), and distributes branchIds across the split.
   * splitBranchIds allocates a real branch ID for any half without an inherited ID,
     * including empty halves created by Enter at an edge.
   *
   * Caller must wrap with prepareForStructuralChange / continueAfterStructuralChange
   * + clearSelection.
   */
  private splitLineByContent(
    lineIndex: number,
    line: LineState,
    beforeContent: string,
    afterContent: string,
    preserveCheckedAfter: boolean,
  ): void {
    // Capture depths BEFORE splitBranchIds — arbitration can move the original
    // id to the after-half, transiently dangling a child's pointer so a
    // post-split structural read would miscompute the child's depth.
    const preDepths = this.state.tabDepthsFromStructure()
    // Detect a first child BEFORE arbitration too: the immediately-following line
    // whose structural parent is this line's head. When present, the new line will
    // inherit its prefix + depth. (parentBranchId still points at the pre-split head
    // here; after arbitration it may name the after-half.)
    //
    // EXCEPT beginning-of-line Enter (empty before-half): that always duplicates
    // THIS line's own prefix + depth — pushing the content down a blank sibling —
    // and must NOT adopt the first child's, unlike an end-of-line or mid-line split.
    const srcHead = line.branchIds[0]
    const nextLine = this.state.lines[lineIndex + 1]
    const firstChild = beforeContent.length > 0 && srcHead != null && nextLine != null && nextLine.parentBranchId === srcHead
      ? nextLine
      : null
    const inheritedPrefix = firstChild?.prefix
    const inheritedDepth = firstChild != null ? (preDepths[lineIndex + 1] ?? 0) : undefined
    const [currentBranchIds, newBranchIds] = splitBranchIds(
      line.branchIds,
      beforeContent.length, afterContent.length,
      beforeContent.length > 0, afterContent.length > 0,
      line.branchIdContentLengths,
    )
    line.updateContent(beforeContent, beforeContent.length)
    line.branchIds = currentBranchIds
    this.createNewLineWithPrefix(
      lineIndex, afterContent, line.prefix, newBranchIds, preserveCheckedAfter, preDepths,
      inheritedPrefix, inheritedDepth,
    )
  }

  /**
   * Deletes a line and transfers its branchIds to the surviving line.
   * Used by deleteBackward when one or both lines have no content.
   */
  private deleteLineAndMergeIds(
    survivor: LineState, other: LineState,
    removeIndex: number, focusIndex: number,
  ): void {
    this.undoManager.captureStateBeforeChange(this.state.lines, this.state.focusedLineIndex)
    this.state.clearSelection()
    // capture depths before the removal; the survivor keeps its own
    // depth and any child of the removed line reattaches positionally to the
    // nearest surviving shallower line (decision: merge-with-children promotes).
    const depths = this.state.tabDepthsFromStructure()
    const merged = mergeBranchIds(survivor, other, this.state.savedBranchIds)
    survivor.branchIds = merged.branchIds
    survivor.branchIdContentLengths = merged.contentLengths
    this.state.lines.splice(removeIndex, 1)
    this.state.reassignParentsFromDepths(depths.filter((_, i) => i !== removeIndex), 'merge')
    this.state.focusedLineIndex = focusIndex
    this.state.requestFocusUpdate()
    this.state.notifyChange()
    this.undoManager.beginEditingLine(
      this.state.lines, this.state.focusedLineIndex, this.state.focusedLineId,
    )
  }

  mergeToPreviousLine(lineIndex: number, targetIndex?: number): void {
    const prevIdx = targetIndex ?? lineIndex - 1
    if (prevIdx < 0) return
    this.undoManager.captureStateBeforeChange(this.state.lines, this.state.focusedLineIndex)
    this.state.clearSelection()
    const currentLine = this.state.lines[lineIndex]
    const previousLine = this.state.lines[prevIdx]
    if (!currentLine || !previousLine) return

    const depths = this.state.tabDepthsFromStructure()
    const merged = mergeBranchIds(previousLine, currentLine, this.state.savedBranchIds)
    const previousLength = previousLine.text.length
    previousLine.updateFull(previousLine.text + currentLine.content, previousLength)
    previousLine.branchIds = merged.branchIds
    previousLine.branchIdContentLengths = merged.contentLengths
    this.state.lines.splice(lineIndex, 1)
    this.state.reassignParentsFromDepths(depths.filter((_, i) => i !== lineIndex), 'merge')
    this.state.focusedLineIndex = prevIdx
    this.state.requestFocusUpdate()
    this.state.notifyChange()

    this.undoManager.beginEditingLine(
      this.state.lines, this.state.focusedLineIndex, this.state.focusedLineId,
    )
  }

  mergeNextLine(lineIndex: number, targetIndex?: number): void {
    const nextIdx = targetIndex ?? lineIndex + 1
    if (nextIdx >= this.state.lines.length) return
    this.undoManager.captureStateBeforeChange(this.state.lines, this.state.focusedLineIndex)
    this.state.clearSelection()
    const currentLine = this.state.lines[lineIndex]
    const nextLine = this.state.lines[nextIdx]
    if (!currentLine || !nextLine) return

    const depths = this.state.tabDepthsFromStructure()
    const merged = mergeBranchIds(currentLine, nextLine, this.state.savedBranchIds)
    const currentLength = currentLine.text.length
    currentLine.updateFull(currentLine.text + nextLine.content, currentLength)
    currentLine.branchIds = merged.branchIds
    currentLine.branchIdContentLengths = merged.contentLengths
    this.state.lines.splice(nextIdx, 1)
    this.state.reassignParentsFromDepths(depths.filter((_, i) => i !== nextIdx), 'merge')
    this.state.requestFocusUpdate()
    this.state.notifyChange()

    this.undoManager.beginEditingLine(
      this.state.lines, this.state.focusedLineIndex, this.state.focusedLineId,
    )
  }

  // --- Cursor Operations ---

  setCursor(lineId: string, position: number): void {
    const lineIndex = this.indexOf(lineId)
    if (lineIndex == null) return
    const line = this.state.lines[lineIndex]!
    if (lineIndex !== this.state.focusedLineIndex) {
      this.undoManager.commitPendingUndoState(this.state.lines, this.state.focusedLineIndex)
      this.state.focusedLineIndex = lineIndex
      this.undoManager.beginEditingLine(this.state.lines, this.state.focusedLineIndex, this.state.lines[lineIndex]?.effectiveId ?? "")
    } else {
      this.state.focusedLineIndex = lineIndex
    }
    const clampedPos = Math.max(0, Math.min(position, line.text.length))
    line.updateFull(line.text, clampedPos)
    this.state.clearSelection()
    this.state.selectionAnchor = this.state.getLineStartOffset(lineIndex) + clampedPos
    this.state.requestFocusUpdate()
  }

  setCursorFromGlobalOffset(globalOffset: number): void {
    this.state.clearSelection()
    const [lineIndex, localOffset] = this.state.getLineAndLocalOffset(globalOffset)
    if (lineIndex !== this.state.focusedLineIndex) {
      this.undoManager.commitPendingUndoState(this.state.lines, this.state.focusedLineIndex)
      this.state.focusedLineIndex = lineIndex
      this.undoManager.beginEditingLine(this.state.lines, this.state.focusedLineIndex, this.state.lines[lineIndex]?.effectiveId ?? "")
    } else {
      this.state.focusedLineIndex = lineIndex
    }
    const line = this.state.lines[lineIndex]
    if (line) line.updateFull(line.text, localOffset)
    this.state.selectionAnchor = globalOffset
    this.state.requestFocusUpdate()
  }

  // --- Content Update (for direct input) ---

  updateLineContent(lineId: string, newContent: string, contentCursor: number): void {
    const lineIndex = this.indexOf(lineId)
    if (lineIndex == null) return
    const line = this.state.lines[lineIndex]!

    if (newContent.includes('\n')) {
      this.splitLineOnNewline(lineIndex, line, newContent)
      return
    }

    if (line.content === newContent) {
      // No-op IME sync (e.g. finishComposingText echoing same text): update cursor
      // only — skip prefix conversion, selection clear, and undo marking.
      line.updateContent(newContent, contentCursor)
      this.state.notifyChange()
      return
    }

    this.state.clearSelection()
    this.applyContent(line, newContent, contentCursor)
    this.state.notifyChange()
    this.undoManager.markContentChanged()
  }

  private splitLineOnNewline(lineIndex: number, line: LineState, newContent: string): void {
    this.undoManager.prepareForStructuralChange(this.state.lines, this.state.focusedLineIndex)
    this.state.clearSelection()

    const nlIndex = newContent.indexOf('\n')
    const beforeNewline = newContent.substring(0, nlIndex)
    const afterNewline = newContent.substring(nlIndex + 1)
    this.splitLineByContent(lineIndex, line, beforeNewline, afterNewline, afterNewline.length > 0)

    // Continue pending state on new line so Enter + subsequent typing group as one undo.
    this.undoManager.continueAfterStructuralChange(this.state.focusedLineId)
  }

  private applyContent(line: LineState, newContent: string, contentCursor: number): void {
    const converted = convertSourcePrefix(newContent, line.prefix)
    if (converted) {
      // updateFull avoids double-counting the prefix: convertSourcePrefix returns
      // text starting with a display prefix, which updateContent would treat as
      // additional content on top of the existing prefix.
      const newText = line.prefix + converted.text
      const newCursor = line.prefix.length + converted.cursor
      line.updateFull(newText, newCursor)
    } else {
      line.updateContent(newContent, contentCursor)
    }
  }

  // --- Focus ---

  /**
   * Resolve a stable line identity (`LineState.effectiveId`) to its current
   * index, or null if absent. First match wins (deterministic under the
   * transient merge-then-split id collision). The bridge that lets id-based
   * public APIs delegate to the positional array machinery.
   */
  indexOf(lineId: string): number | null {
    const i = this.state.lines.findIndex((l) => l.effectiveId === lineId)
    return i >= 0 ? i : null
  }

  focusLine(lineId: string): void {
    const lineIndex = this.indexOf(lineId)
    if (lineIndex == null) return
    if (lineIndex !== this.state.focusedLineIndex) {
      this.undoManager.commitPendingUndoState(this.state.lines, this.state.focusedLineIndex)
      this.state.focusedLineIndex = lineIndex
      this.undoManager.beginEditingLine(this.state.lines, this.state.focusedLineIndex, this.state.lines[lineIndex]?.effectiveId ?? "")
    } else {
      this.state.focusedLineIndex = lineIndex
    }
    this.state.selectionAnchor = this.state.getLineStartOffset(lineIndex)
    this.state.requestFocusUpdate()
  }

  // --- Selection ---

  hasSelection(): boolean { return this.state.hasSelection }

  /** See [EditorState.setSelection]: ([anchor], [caret]) are the fixed and moving
   *  ends; [coverageEnd] optionally widens the visible range. Collapses to a caret
   *  when the two ends coincide and nothing widens the coverage. */
  setSelection(anchor: number, caret: number, coverageEnd?: number): void {
    if (anchor === caret && coverageEnd === undefined) {
      this.setCursorFromGlobalOffset(anchor)
    } else {
      this.state.setSelection(anchor, caret, coverageEnd)
    }
  }

  setSelectionInLine(lineId: string, contentStart: number, contentEnd: number): void {
    const lineIndex = this.indexOf(lineId)
    if (lineIndex == null) return
    const line = this.state.lines[lineIndex]!
    const lineStartOffset = this.state.getLineStartOffset(lineIndex)
    const prefixLen = line.prefix.length
    const globalStart = lineStartOffset + prefixLen + contentStart
    const globalEnd = lineStartOffset + prefixLen + contentEnd
    this.state.setSelection(globalStart, globalEnd)
  }

  extendSelectionTo(globalOffset: number): void {
    this.state.extendSelectionTo(globalOffset)
  }

  handleSpaceWithSelection(): boolean {
    if (!this.state.hasSelection) return false
    this.undoManager.recordCommand(this.state.lines, this.state.focusedLineIndex, CommandType.INDENT)
    return this.state.handleSpaceWithSelectionInternal()
  }

  /** Updates recentlyCheckedIndices after a checkbox toggle. */
  private trackRecentlyChecked(lineIndex: number, wasUnchecked: boolean): void {
    const line = this.state.lines[lineIndex]
    if (!line) return
    const isNowChecked = line.prefix.includes(LP.CHECKBOX_CHECKED)
    if (wasUnchecked && isNowChecked) {
      this.recentlyCheckedLineIds.add(line.effectiveId)
    } else {
      this.recentlyCheckedLineIds.delete(line.effectiveId)
    }
  }

  // --- Line Prefix Operations ---

  toggleCheckboxOnLine(lineId: string): void {
    const lineIndex = this.indexOf(lineId)
    if (lineIndex == null) return
    const line = this.state.lines[lineIndex]!
    const wasUnchecked = line.prefix.includes(LP.CHECKBOX_UNCHECKED)
    this.undoManager.recordCommand(this.state.lines, this.state.focusedLineIndex, CommandType.CHECKBOX)
    line.toggleCheckboxState()
    // #3/#5: when a multi-line selection is active and this box is inside it,
    // force every other same-level task line in the selection to this box's
    // resulting state (overrides cancelled — D2).
    const nowChecked = isCheckedLine(line.text)
    const propagated = this.applySameLevelCheckedToSelection(lineIndex, nowChecked)
    const roots = [lineIndex, ...propagated]
    // Implication cascade + its inverse. CLOSING a parent (☐→☑) implies-completes its still-☐
    // governed descendants (▣, the "implication box"); OPENING one (any closed state → ☐, i.e.
    // uncheck / uncancel / reactivate-implied) reverts exactly those ▣ back to ☐, so it round-trips.
    // Explicitly-closed (☑/⊘) descendants and their subtrees are never touched. In a multi-line
    // selection each same-level sibling cascades over its own (disjoint) block. Cancel/uncancel apply
    // the same rule from their own handlers. See docs/unified-schedule.md.
    const implied = wasUnchecked && nowChecked ? roots.flatMap((i) => this.cascadeImpliedToDescendants(i)) : []
    const reverted = !wasUnchecked && !nowChecked ? roots.flatMap((i) => this.cascadeRevertImpliedToDescendants(i)) : []
    this.undoManager.commitAfterCommand(this.state.lines, this.state.focusedLineIndex, CommandType.CHECKBOX)
    this.state.requestFocusUpdate()
    this.state.notifyChange()
    this.trackRecentlyChecked(lineIndex, wasUnchecked)
    if (nowChecked) {
      // Closing: the newly-closed siblings + implied children fade before hiding.
      for (const i of [...propagated, ...implied]) this.trackRecentlyClosed(i)
    } else {
      // Opening: siblings + reverted children are active again — clear any lingering fade.
      for (const i of [...propagated, ...reverted]) this.untrackRecentlyClosed(i)
    }
  }

  /**
   * #3/#5: if a multi-line selection is active and [anchorIndex] falls inside it,
   * set every OTHER task line in the selection at the anchor's structural level
   * to [checked] (overriding a cancelled state). Same-level only — parents,
   * children, other-level and non-task lines are untouched. Returns the indices
   * that were changed (for fade tracking); empty when no propagation applies.
   */
  private applySameLevelCheckedToSelection(anchorIndex: number, checked: boolean): number[] {
    const targets = this.sameLevelTaskTargets(anchorIndex)
    const changed: number[] = []
    for (const i of targets) {
      if (i === anchorIndex) continue
      this.state.lines[i]!.setCheckedState(checked)
      changed.push(i)
    }
    return changed
  }

  /**
   * The descendants of parentIndex that the parent-clear cascade governs: every line in the
   * parent's logical block EXCEPT the subtree of an explicitly-closed (☑/⊘) child — a checked
   * or cancelled child OWNS its own subtree, so the cascade neither implies-completes INTO it
   * (on check) nor reverts OUT of it (on uncheck; that's the bug this guards). Open (☐),
   * implied (▣), and non-task lines are transparent — the walk descends through them. Applies
   * `flip` to each governed line and collects the indices it reports as changed.
   */
  private cascadeOverGovernedDescendants(parentIndex: number, flip: (d: LineState) => boolean): number[] {
    const [, last] = this.state.getLogicalBlock(parentIndex)
    const changed: number[] = []
    let i = parentIndex + 1
    while (i <= last) {
      const d = this.state.lines[i]
      if (!d) break
      if (isExplicitlyClosedLine(d.text)) {
        i = this.state.getLogicalBlock(i)[1] + 1 // skip this closed child's whole subtree
        continue
      }
      if (flip(d)) changed.push(i)
      i++
    }
    return changed
  }

  /** Parent-clear cascade: checking a parent implies-completes its still-☐ governed descendants (▣). */
  private cascadeImpliedToDescendants(parentIndex: number): number[] {
    return this.cascadeOverGovernedDescendants(parentIndex, (d) => {
      if (d.prefix.includes(LP.CHECKBOX_UNCHECKED)) { d.setImplied(); return true }
      return false
    })
  }

  /** Inverse: un-checking a parent reverts its implied-complete (▣) governed descendants back to ☐. */
  private cascadeRevertImpliedToDescendants(parentIndex: number): number[] {
    return this.cascadeOverGovernedDescendants(parentIndex, (d) => {
      if (d.prefix.includes(LP.CHECKBOX_IMPLIED)) { d.setCheckedState(false); return true }
      return false
    })
  }

  /**
   * #2/#4: cancel task lines. If a multi-line selection is active and [anchorId]
   * is inside it, cancels every task line in the selection at the anchor's level;
   * otherwise cancels just the anchor line. No-op if the anchor is not a task line.
   */
  cancelTasks(anchorId: string): void {
    const anchorIndex = this.indexOf(anchorId)
    if (anchorIndex == null) return
    const targets = this.sameLevelTaskTargets(anchorIndex)
    if (targets.length === 0) return
    this.undoManager.recordCommand(this.state.lines, this.state.focusedLineIndex, CommandType.CHECKBOX)
    for (const i of targets) this.state.lines[i]!.setCancelled()
    // Cancelling a parent closes it, so it implies-completes its still-☐ governed
    // descendants (▣) — same cascade as checking. See docs/unified-schedule.md.
    const implied = targets.flatMap((i) => this.cascadeImpliedToDescendants(i))
    this.undoManager.commitAfterCommand(this.state.lines, this.state.focusedLineIndex, CommandType.CHECKBOX)
    this.state.requestFocusUpdate()
    this.state.notifyChange()
    for (const i of [...targets, ...implied]) this.trackRecentlyClosed(i)
  }

  /** Set the clicked line's glyph, including the normal task descendant cascades. */
  setLineGlyph(lineId: string, prefix: string): void {
    if (prefix !== '' && !LP.LINE_PREFIXES.includes(prefix)) return
    const index = this.indexOf(lineId)
    if (index == null) return
    const line = this.state.lines[index]!
    const previous = LP.getPrefix(line.text) ?? ''
    if (previous === prefix) return
    this.undoManager.recordCommand(this.state.lines, this.state.focusedLineIndex, CommandType.CHECKBOX)
    let text = LP.addPrefix(line.text, prefix)
    line.updateFull(text, Math.max(0, line.cursorPosition + prefix.length - previous.length))
    const closed = isClosedLine(line.text)
    const descendants = closed ? this.cascadeImpliedToDescendants(index) : this.cascadeRevertImpliedToDescendants(index)
    this.undoManager.commitAfterCommand(this.state.lines, this.state.focusedLineIndex, CommandType.CHECKBOX)
    this.state.notifyChange()
    for (const i of [index, ...descendants]) {
      if (closed) this.trackRecentlyClosed(i)
      else this.untrackRecentlyClosed(i)
    }
  }

  /** Reactivate a single task line to unchecked. */
  uncancelLine(lineId: string): void {
    const lineIndex = this.indexOf(lineId)
    if (lineIndex == null) return
    const line = this.state.lines[lineIndex]!
    if (!LP.hasCheckbox(line.text)) return
    this.undoManager.recordCommand(this.state.lines, this.state.focusedLineIndex, CommandType.CHECKBOX)
    line.setCheckedState(false)
    // Un-cancelling opens the parent, so it reverts its implied-complete (▣) governed
    // descendants back to ☐ — same cascade as un-checking.
    const reverted = this.cascadeRevertImpliedToDescendants(lineIndex)
    this.undoManager.commitAfterCommand(this.state.lines, this.state.focusedLineIndex, CommandType.CHECKBOX)
    this.state.requestFocusUpdate()
    this.state.notifyChange()
    for (const i of reverted) this.untrackRecentlyClosed(i)
  }

  /**
   * The task-line indices a same-level bulk op targets, anchored at [anchorIndex]:
   * the same-level task lines within an active multi-line selection that contains
   * the anchor, or just [anchorIndex] alone. Empty if the anchor is not a task line.
   */
  private sameLevelTaskTargets(anchorIndex: number): number[] {
    const anchor = this.state.lines[anchorIndex]
    if (!anchor || !LP.hasCheckbox(anchor.text)) return []
    if (!this.state.hasSelection) return [anchorIndex]
    const [start, end] = this.state.getSelectedLineRange()
    if (end <= start || anchorIndex < start || anchorIndex > end) return [anchorIndex]
    // Compute structural levels once — getIndentLevel rebuilds the whole array
    // per call, so calling it per line would be O(lines * selection).
    const levels = structuralIndentLevels(this.state.lines)
    const anchorLevel = levels[anchorIndex] ?? 0
    const out: number[] = []
    for (let i = start; i <= end; i++) {
      const l = this.state.lines[i]!
      if (LP.hasCheckbox(l.text) && (levels[i] ?? 0) === anchorLevel) out.push(i)
    }
    return out
  }

  /** Mark a line as recently-closed so it fades (like a just-checked line) before hiding. */
  private trackRecentlyClosed(lineIndex: number): void {
    const line = this.state.lines[lineIndex]
    if (line) this.recentlyCheckedLineIds.add(line.effectiveId)
  }

  /** Inverse of {@link trackRecentlyClosed}: a line reopened, so it should no longer fade. */
  private untrackRecentlyClosed(lineIndex: number): void {
    const id = this.state.lines[lineIndex]?.effectiveId
    if (id) this.recentlyCheckedLineIds.delete(id)
  }

  // --- Read Access ---

  getLineText(lineIndex: number): string { return this.state.lines[lineIndex]?.text ?? '' }
  getLineContent(lineIndex: number): string { return this.state.lines[lineIndex]?.content ?? '' }
  getContentCursor(lineIndex: number): number { return this.state.lines[lineIndex]?.contentCursorPosition ?? 0 }
  getLineCursor(lineIndex: number): number { return this.state.lines[lineIndex]?.cursorPosition ?? 0 }
  isValidLine(lineIndex: number): boolean { return lineIndex >= 0 && lineIndex < this.state.lines.length }
}

interface MergedBranchIds {
  branchIds: string[]
  contentLengths: number[]
}

/**
 * Combines branchIds from two lines being merged, in text order (lineA first),
 * and records per-noteId content lengths for correct distribution on re-split.
 */
function mergeBranchIds(lineA: LineState, lineB: LineState, savedIds: Set<string>): MergedBranchIds {
  const combined = [...new Set([...lineA.branchIds, ...lineB.branchIds])]
  const contentLengths = [...buildMergedContentLengths(lineA), ...buildMergedContentLengths(lineB)]
  // A freshly-allocated (not-yet-saved) id is a "needs a fresh doc" marker. If
  // the merge brings in a saved id (one that owns a Firestore doc) alongside
  // unsaved ones, the saved id wins and the unsaved ones are dropped — the
  // merged line keeps the existing doc as its head instead of orphaning it.
  const hasSaved = combined.some(id => savedIds.has(id))
  if (!hasSaved) return { branchIds: combined, contentLengths }
  const alignedLengths = contentLengths.length === combined.length
    ? combined
        .map((id, i): [string, number] => [id, contentLengths[i]!])
        .filter(([id]) => savedIds.has(id))
        .map(([, len]) => len)
    : contentLengths
  return { branchIds: combined.filter(id => savedIds.has(id)), contentLengths: alignedLengths }
}

/**
 * Extracts per-noteId content lengths from a line.
 * If the line already has content-length metadata (from a prior merge), uses that.
 * Otherwise creates a single entry spanning the full content.
 */
function buildMergedContentLengths(line: LineState): number[] {
  if (line.branchIdContentLengths.length > 0 && line.branchIdContentLengths.length === line.branchIds.length) {
    return line.branchIdContentLengths
  }
  return line.branchIds.length > 0 ? [line.content.length] : []
}

/**
 * Converts source prefixes typed by the user into display prefixes.
 * "* " → "• ", "[] " → "☐ ", "[x] " → "☑ "
 * All require a trailing space to trigger conversion.
 * Only converts when the line's existing prefix has no bullet/checkbox (just tabs or empty).
 * Returns the converted content with absolute content cursor, or null if no conversion.
 */
function convertSourcePrefix(content: string, existingPrefix: string): { text: string; cursor: number } | null {
  // Only convert if the existing prefix is tabs-only (no bullet/checkbox already present)
  if (/[^\t]/.test(existingPrefix)) return null

  for (const [source, glyph] of LP.SOURCE_PREFIX_TO_GLYPH) {
    if (content.startsWith(source)) {
      const rest = content.substring(source.length)
      return { text: glyph + rest, cursor: glyph.length + rest.length }
    }
  }
  return null
}
