import { LineState } from './LineState'
import {
  type EditorSelection,
  SELECTION_NONE,
  hasSelection as hasSel,
} from './EditorSelection'
import * as SC from './SelectionCoordinates'
import * as IU from './IndentationUtils'
import { performSimilarityMatching } from './ContentSimilarity'
import { allocateBranchId } from '@/data/BranchId'
import type { NoteLine, StructuralSignature } from '@/data/Note'
import { resolveBranchIds } from './resolveBranchIds'
import * as MTF from './MoveTargetFinder'
import * as ME from './MoveExecutor'
import {
  tabDepth,
  deriveParentsFromDepths,
  structuralIndentLevels,
  structuralParentIndices,
} from './deriveParentBranchIds'

const DOUBLE_SPACE_THRESHOLD_MS = 250


/** The saved-line record a save captures before its await; see EditSession.beginSave. */
export interface SavedLinesSnapshot {
  readonly lineTexts: ReadonlyMap<string, string>
  readonly branchIds: readonly string[]
  readonly historyChanges: ReadonlyMap<string, NonNullable<NoteLine['historyChange']>>
  readonly occurrenceReversals: ReadonlyMap<string, import('@/data/LineHistoryRepository').LineHistoryEntry>
}

export class EditorState {
  lines: LineState[] = [new LineState('')]
  /**
   * Stable identity of the focused line (`LineState.effectiveId`). Source of
   * truth for focus so it survives reorders. `focusedLineIndex` below is a
   * position shim over this — internal callers that produce an index (move,
   * paste, surgical) set the shim, which stores the line's id.
   */
  focusedLineId = ''
  parentId: string = ''
  /**
   * Branch ids the editor knows have a Firestore doc — the ids it loaded, plus
   * the ids it has saved. A branch id NOT in this set is freshly allocated and
   * not yet persisted. This is the store-independent "is this line/id saved?"
   * signal (see `isSavedBranchId`): identity logic (merge head-selection, hopper
   * visibility, cut-reclaim) consults it without a NoteStore lookup, so it works
   * under unit tests that only call `initFromNoteLines`. Populated at load and on
   * save; every id created by an edit is simply absent until its next save.
   */
  savedBranchIds: Set<string> = new Set()
  historyChanges = new Map<string, NonNullable<NoteLine['historyChange']>>()
  occurrenceReversals = new Map<string, import('@/data/LineHistoryRepository').LineHistoryEntry>()
  displayContextId = ''
  displayAncestors: readonly string[] = []
  bandHeaders = new Map<number, { band: import('@/data/DisplaySettingsStore').CollapsibleBand; count: number }>()
  setBandCollapsed: (index: number, collapsed: boolean, band?: import('@/data/DisplaySettingsStore').CollapsibleBand) => void = () => {}
  isBandCollapsed: (index: number, band: import('@/data/DisplaySettingsStore').CollapsibleBand) => boolean = () => false
  futureLineIds = new Set<string>()
  recentlyActivatedIds = new Set<string>()
  onBandDisplayOrderChanged: ((nowMs: number, zone: string) => void) | null = null
  occurrenceEntries = new Map<string, import('@/data/LineHistoryRepository').LineHistoryEntry>()
  occurrenceError: string | null = null
  occurrenceSlots = new Map<number, string[]>()
  taskMarkers = new Map<string, string>()
  /** Persisted placement survives an embedded editor unmounting while it has drafts. */
  savedAttentionTexts = new Map<string, string>()
  attentionSaveVersion = 0
  scheduledHiddenLineIds = new Set<string>()
  selection: EditorSelection = SELECTION_NONE
  /** Anchor point for shift+click/arrow selection. Global character offset. */
  selectionAnchor = -1

  onTextChange: ((text: string) => void) | null = null
  /** Called when selection changes (without text changing). Triggers re-render without marking dirty. */
  onSelectionChange: (() => void) | null = null

  private lastSpaceIndentTime = 0
  private _stateVersion = 0
  private _scrollIntoViewVersion = 0

  get stateVersion(): number {
    return this._stateVersion
  }

  get scrollIntoViewVersion(): number {
    return this._scrollIntoViewVersion
  }

  requestSilentUpdate(): void {
    this._stateVersion++
    this.onSelectionChange?.()
  }

  requestFocusUpdate(): void {
    this._stateVersion++
    this.onSelectionChange?.()
  }

  requestScrollIntoView(): void {
    this._scrollIntoViewVersion++
    this.onSelectionChange?.()
  }

  get text(): string {
    return this.lines.map((l) => l.text).join('\n')
  }

  /**
   * Position shim over `focusedLineId`. Reads resolve the id to its current
   * index (0 if absent); writes store that line's `effectiveId`. Kept so the
   * many internal sites that compute a focus *position* (move/paste/surgical)
   * work unchanged while identity is the stored truth.
   */
  get focusedLineIndex(): number {
    const i = this.lines.findIndex((l) => l.effectiveId === this.focusedLineId)
    return i >= 0 ? i : 0
  }
  set focusedLineIndex(i: number) {
    // Clamp out-of-range writes to the last line rather than silently landing
    // on line 0 (a focus jump to the top). Internal callers that compute a
    // focus position from a mutating `lines` can momentarily overshoot the end.
    const clamped = Math.max(0, Math.min(i, this.lines.length - 1))
    this.focusedLineId = this.lines[clamped]?.effectiveId ?? ''
  }

  get currentLine(): LineState | null {
    return this.lines[this.focusedLineIndex] ?? null
  }

  get hasSelection(): boolean {
    return hasSel(this.selection)
  }

  getLineStartOffset(lineIndex: number): number {
    return SC.getLineStartOffset(this.lines, lineIndex)
  }

  getLineAndLocalOffset(globalOffset: number): [number, number] {
    return SC.getLineAndLocalOffset(this.lines, globalOffset)
  }

  /**
   * Global offset of the start of line [lineIndex]'s CONTENT (i.e. after its prefix).
   * The single source for content↔global conversion on a line: a content-space offset
   * `c` maps to the global offset `getContentStartOffset(lineIndex) + c`. Use this
   * instead of hand-rolling `getLineStartOffset(i) + prefix.length` (which drifts if a
   * caller forgets the prefix).
   */
  getContentStartOffset(lineIndex: number): number {
    return this.getLineStartOffset(lineIndex) + (this.lines[lineIndex]?.prefix.length ?? 0)
  }

  getLineSelection(lineIndex: number): [number, number] | null {
    return SC.getLineSelection(this.lines, lineIndex, this.selection)
  }

  /**
   * Selects [anchor]..[caret] (global offsets, in any order). The CARET is the moving end — where the visible cursor sits and where a subsequent shift+arrow extends from — and [anchor] is the fixed end it pivots around. Callers pass the ends in (fixed, moving) order: a left→right / top→bottom selection is `setSelection(lo, hi)` so the caret lands on the right/bottom; swap the args for the reverse direction. [coverageEnd] widens the stored range's end (e.g. +1 to keep an otherwise-degenerate empty-line selection visible) WITHOUT moving the caret.
   */
  setSelection(anchor: number, caret: number, coverageEnd?: number): void {
    this.selection = { start: Math.min(anchor, caret), end: coverageEnd ?? Math.max(anchor, caret) }
    this.selectionAnchor = anchor
    const [lineIndex, localOffset] = this.getLineAndLocalOffset(caret)
    this.focusedLineIndex = lineIndex
    this.lines[lineIndex]?.updateFull(this.lines[lineIndex]!.text, localOffset)
    this.requestFocusUpdate()
  }

  /**
   * The single primitive for reordering lines: moves the line OBJECTS (each keeps its own text,
   * ids, cursor and merge history, so anything holding a line still means that line) and keeps
   * the selection on the same lines. Global-offset selection would otherwise cover different text
   * after a reorder. If the selected lines are no longer contiguous and in order, the selection is
   * cleared. Focus is id-based and needs nothing.
   */
  permuteLines(order: readonly number[]): void {
    if (order.length !== this.lines.length) {
      throw new Error(`permuteLines: order has ${order.length} entries for ${this.lines.length} lines`)
    }
    const restoreSelection = this.captureSelectionByLine()
    const original = this.lines
    this.lines = order.map((i) => original[i]!)
    restoreSelection()
  }

  /**
   * Run [fn] (which may rewrite or reorder lines) and keep the selection on the same lines and
   * local offsets afterwards. Global-offset selection otherwise shifts onto other text whenever a
   * line above it changes length (save-time stamps) or moves.
   */
  preservingSelection<T>(fn: () => T): T {
    const restore = this.captureSelectionByLine()
    const result = fn()
    restore()
    return result
  }

  /** Snapshot the selection as (line object, local offset) pairs; the returned function re-applies it. */
  private captureSelectionByLine(): () => void {
    if (!this.hasSelection) return () => {}
    const at = (offset: number) => {
      const [index, local] = this.getLineAndLocalOffset(offset)
      return { line: this.lines[index]!, local }
    }
    const start = at(this.selection.start)
    const end = at(this.selection.end)
    const anchor = this.selectionAnchor >= 0 ? at(this.selectionAnchor) : null
    const covered = this.lines.slice(this.lines.indexOf(start.line), this.lines.indexOf(end.line) + 1)
    return () => {
      const indices = covered.map((line) => this.lines.indexOf(line))
      if (indices.some((index, k) => k > 0 && index !== indices[k - 1]! + 1)) {
        this.clearSelection()
        return
      }
      if (indices.some((index) => index < 0)) {
        this.clearSelection()
        return
      }
      const back = (p: { line: LineState; local: number }) =>
        this.getLineStartOffset(this.lines.indexOf(p.line)) + Math.min(p.local, p.line.text.length)
      this.selection = { start: back(start), end: back(end) }
      if (anchor) this.selectionAnchor = back(anchor)
    }
  }

  clearSelection(): void {
    const hadSelection = hasSel(this.selection)
    this.selection = SELECTION_NONE
    if (hadSelection) this.notifySelectionChange()
  }

  getEffectiveSelectionRange(): [number, number] {
    return SC.getEffectiveSelectionRange(this.text, this.selection)
  }

  getSelectedText(): string {
    if (!this.hasSelection) return ''
    const fullText = this.text
    const [selStart, selEnd] = this.getEffectiveSelectionRange()
    return fullText.substring(selStart, selEnd)
  }

  deleteSelectionInternal(): number {
    if (!this.hasSelection) return -1
    const fullText = this.text
    let [selStart, selEnd] = this.getEffectiveSelectionRange()
    // A full-line selection reaching the document end has no trailing newline for
    // getEffectiveSelectionRange to swallow, so a plain removal would collapse the
    // last line(s) to an empty line. Swallow the LEADING newline instead so the
    // line(s) vanish outright. Skipped for a whole-document selection (selStart === 0):
    // no preceding line, so one empty line is correctly retained.
    if (selEnd === fullText.length && selStart > 0 && fullText[selStart - 1] === '\n') {
      selStart -= 1
    }
    const [lineA, offsetA] = this.getLineAndLocalOffset(selStart)
    const [lineB, offsetB] = this.getLineAndLocalOffset(selEnd)
    this.replaceRangeSurgical(lineA, offsetA, lineB, offsetB, '')
    this.clearSelection()
    this.requestFocusUpdate()
    this.notifyChange()
    return selStart
  }

  replaceSelectionInternal(replacement: string): number {
    let selStart: number
    let selEnd: number
    if (this.hasSelection) {
      [selStart, selEnd] = this.getEffectiveSelectionRange()
    } else {
      const currentLine = this.lines[this.focusedLineIndex]
      if (!currentLine) return 0
      selStart = this.getLineStartOffset(this.focusedLineIndex) + currentLine.cursorPosition
      selEnd = selStart
    }
    const [lineA, offsetA] = this.getLineAndLocalOffset(selStart)
    const [lineB, offsetB] = this.getLineAndLocalOffset(selEnd)
    this.replaceRangeSurgical(lineA, offsetA, lineB, offsetB, replacement)
    const newCursorPos = selStart + replacement.length
    this.removeEmptyLineAtCursor(newCursorPos)
    this.clearSelection()
    this.requestFocusUpdate()
    this.notifyChange()
    return newCursorPos
  }

  /**
   * Surgically replaces the range `[lineA:offsetA, lineB:offsetB)` with
   * `replacement` (which may contain newlines), preserving branchIds on the
   * edge lines (lineA and lineB). Middle lines whose content is entirely
   * deleted are removed along with their branchIds; newly introduced middle
   * lines from a multi-line replacement start with empty branchIds.
   *
   * Replaces the legacy roundtrip through `updateFromText` which reconciled
   * branchIds by content match and silently dropped them on non-exact matches
   * (the root cause of cut/paste-induced noteId wipes).
   */
  private replaceRangeSurgical(
    lineA: number,
    offsetA: number,
    lineB: number,
    offsetB: number,
    replacement: string,
  ): void {
    const a = this.lines[lineA]
    const b = this.lines[lineB]
    if (!a || !b) return

    // every line UNTOUCHED by this op keeps its structural depth
    // (identity-keyed). The boundary line `a` keeps its depth; any
    // newly inserted line (typed/pasted replacement) continues at `a`'s depth.
    // Re-deriving positionally at the end reparents any line below the edited
    // range onto its new nearest-shallower neighbour.
    const preDepths = this.tabDepthsFromStructure()
    const aDepth = preDepths[lineA] ?? 0
    const structuralDepthByLine = new Map<LineState, number>()
    this.lines.forEach((l, i) => { if (l !== a && l !== b) structuralDepthByLine.set(l, preDepths[i]!) })
    if (b) structuralDepthByLine.set(b, preDepths[lineB] ?? aDepth)

    const prefix = a.text.substring(0, offsetA)
    const suffix = b.text.substring(offsetB)
    const parts = replacement.split('\n')

    if (parts.length === 1) {
      // No newlines in replacement: collapse to a single line.
      // If lineA's full content was consumed by the selection (offsetA == 0)
      // and the replacement's first part is empty, the surviving text comes
      // entirely from lineB's suffix — so lineB's branchIds should carry, not
      // lineA's. Otherwise keep lineA's branchIds (the dominant case for
      // partial edits inside a line or spanning a partial prefix of A).
      const newText = prefix + parts[0]! + suffix
      const takeLineBIds = lineA !== lineB && offsetA === 0 && parts[0]! === ''
      if (takeLineBIds) {
        a.updateFull(newText, 0)
        a.branchIds = b.branchIds
      } else {
        a.updateFull(newText, offsetA + parts[0]!.length)
      }
      if (lineA !== lineB) this.lines.splice(lineA + 1, lineB - lineA)
      this.focusedLineIndex = lineA
    } else {
      // Replacement crosses line boundaries.
      const first = parts[0]!
      const last = parts[parts.length - 1]!
      const middle = parts.slice(1, -1)
      a.updateFull(prefix + first, offsetA + first.length)

      if (lineA === lineB) {
        // One line split into multiple: everything after offsetA becomes new lines.
        // Each newly introduced LineState gets a fresh real doc id.
        const newLast = new LineState(last + suffix, last.length, [allocateBranchId()])
        const mid = middle.map(t => new LineState(t, undefined, [allocateBranchId()]))
        this.lines.splice(lineA + 1, 0, ...mid, newLast)
        this.focusedLineIndex = lineA + 1 + middle.length
      } else {
        // Multi-line selection: reuse lineB as the trailing line so we retain its
        // branchIds for the suffix that survived the selection.
        b.updateFull(last + suffix, last.length)
        const mid = middle.map(t => new LineState(t, undefined, [allocateBranchId()]))
        this.lines.splice(lineA + 1, lineB - lineA - 1, ...mid)
        this.focusedLineIndex = lineA + 1 + middle.length
      }
    }

    this.reassignParentsFromDepths(
      this.lines.map((l) => structuralDepthByLine.get(l) ?? aDepth),
      'surgical-edit',
    )
  }

  /** Extends selection from anchor to the given global offset. Sets anchor from cursor if not yet set. */
  extendSelectionTo(globalOffset: number): void {
    if (this.selectionAnchor < 0) {
      this.selectionAnchor = this.getLineStartOffset(this.focusedLineIndex) +
        (this.lines[this.focusedLineIndex]?.cursorPosition ?? 0)
    }
    if (this.selectionAnchor === globalOffset) {
      this.clearSelection()
    } else {
      this.selection = { start: this.selectionAnchor, end: globalOffset }
    }
    const [lineIndex, localOffset] = this.getLineAndLocalOffset(globalOffset)
    this.focusedLineIndex = lineIndex
    this.lines[lineIndex]?.updateFull(this.lines[lineIndex]!.text, localOffset)
    this.requestFocusUpdate()
  }

  /** Gets the current cursor position as a global character offset. */
  getCursorGlobalOffset(): number {
    return this.getLineStartOffset(this.focusedLineIndex) +
      (this.lines[this.focusedLineIndex]?.cursorPosition ?? 0)
  }

  /**
   * The selection's MOVING end — the endpoint opposite the anchor, i.e. where a
   * shift+arrow should extend from and where a plain arrow's caret conceptually
   * lives. Prefer this over the per-line `cursorPosition` for selection ops: a
   * mouse drag can leave the caret desynced from the selection's moving end (the
   * native textarea reports its start), but the anchor + selection endpoints stay
   * correct. Falls back to the caret when there is no selection.
   */
  selectionMovingEnd(): number {
    if (!this.hasSelection) return this.getCursorGlobalOffset()
    const lo = Math.min(this.selection.start, this.selection.end)
    const hi = Math.max(this.selection.start, this.selection.end)
    return Math.abs(this.selectionAnchor - lo) <= Math.abs(this.selectionAnchor - hi) ? hi : lo
  }

  selectAll(): void {
    const fullText = this.text
    if (fullText.length > 0) {
      this.setSelection(0, fullText.length)
    }
  }

  /**
   * Full-line selection from the start of line [first] through the end of line
   * [last] (including the trailing newline when not the last line), matching what
   * a gutter drag produces. No-op if the range is out of bounds. Mirror of Android
   * `EditorState.selectLineRange`.
   */
  selectLineRange(first: number, last: number): void {
    if (first < 0 || last >= this.lines.length || last < first) return
    const selStart = this.getLineStartOffset(first)
    const selEnd =
      last < this.lines.length - 1
        ? this.getLineStartOffset(last + 1)
        : this.getLineStartOffset(last) + this.lines[last]!.text.length
    if (selEnd > selStart) this.setSelection(selStart, selEnd)
  }

  /**
   * Directional full-line selection for a gutter drag from [fromLine] (drag start)
   * to [toLine] (current). The caret follows the drag end so shift+arrow extends
   * from the right place: dragging DOWN puts the caret at the end of the last line;
   * dragging UP puts it at the start of the first line; a single line counts as
   * "down" (caret at its end). Anchor is the opposite edge. Mirrors what a text
   * drag-select leaves behind, but for whole lines.
   */
  selectLinesFromGutter(fromLine: number, toLine: number): void {
    const maxLine = this.lines.length - 1
    const first = Math.max(0, Math.min(fromLine, toLine))
    const last = Math.min(maxLine, Math.max(fromLine, toLine))
    if (first > last) return
    const topEdge = this.getLineStartOffset(first)
    const lastLine = this.lines[last]!
    const bottomEdge = this.getLineStartOffset(last) + lastLine.text.length
    // An empty non-final line has no chars for getEffectiveSelectionRange to swallow
    // a trailing newline against, so widen the coverage by 1 to keep it visible —
    // without letting the caret land past the newline.
    const coverageEnd = lastLine.text.length === 0 && last < maxLine ? bottomEdge + 1 : undefined
    const downward = toLine >= fromLine
    const anchor = downward ? topEdge : bottomEdge
    const caret = downward ? bottomEdge : topEdge
    this.setSelection(anchor, caret, coverageEnd)
  }

  handleSpaceWithSelectionInternal(): boolean {
    if (!this.hasSelection) return false

    const now = Date.now()
    const timeSinceLastIndent = now - this.lastSpaceIndentTime

    if (timeSinceLastIndent <= DOUBLE_SPACE_THRESHOLD_MS && this.lastSpaceIndentTime > 0) {
      this.unindentInternal()
      this.unindentInternal()
      this.lastSpaceIndentTime = 0
    } else {
      this.indentInternal()
      this.lastSpaceIndentTime = now
    }

    return true
  }

  /**
   * Tab-convention depth per line (root and top-level both 0), derived from the
   * structural `parentBranchId` chain rather than the tabs — so this stays
   * correct after tabs are retired. `structuralDepths` counts the root as an
   * ancestor; tab-depth doesn't, hence the -1 for non-root lines.
   */
  tabDepthsFromStructure(): number[] {
    return structuralIndentLevels(this.lines)
  }

  /**
   * after a structural edit has mutated `this.lines`, reassign every
   * line's `parentBranchId` positionally from `newDepths` — the post-edit
   * tab-convention depth of each line, aligned index-for-index to the new
   * `this.lines`. The caller computes `newDepths` from the pre-edit structural
   * depths (`tabDepthsFromStructure`) ± the op's splice/permutation, so no site
   * reads tabs. `deriveParentsFromDepths` is the single shared positional arbiter
   * for pointer maintenance, so every structural op maintains `parentBranchId`
   * the same way.
   */
  /**
   * Optional hook invoked after a structural op reassigns line parents, with the
   * per-line parentBranchId list BEFORE and AFTER. The flatten guard uses it to catch
   * a live editor op (indent/unindent/paste) that collapses a nested note to the top
   * level — before any save. Set by the surface that knows the noteId.
   */
  onParentsReassigned: ((before: Array<string | null>, after: Array<string | null>) => void) | null = null

  reassignParentsFromDepths(newDepths: number[], _label?: string): void {
    const before = this.onParentsReassigned != null ? this.lines.map((l) => l.parentBranchId) : null
    const parents = deriveParentsFromDepths(this.lines, newDepths)
    this.lines.forEach((l, i) => {
      if (l.parentBranchId !== parents[i]) l.parentBranchId = parents[i]!
    })
    if (before != null) this.onParentsReassigned?.(before, parents)
  }

  indentInternal(hiddenIndices: Set<number> = new Set()): void {
    const linesToIndent = this.getSelectedLineIndices(hiddenIndices)
    if (linesToIndent.length === 0) return

    // Decision #1 : a line indents only under an existing content-bearing previous sibling with the SAME
// structural parent. If the block's first line has none, the whole op is a no-op (no reparent). The sibling
// test is by parent (not depth), so the note root — which shares tab-convention depth 0 with top-level lines
// — is never mistaken for a sibling.
    if (!this.canIndentLines(linesToIndent)) return

    // Structural reparent: bump each selected line's depth and re-derive parents
    // positionally from the pointer chain. Depth lives in `parentBranchId`, not
    // tabs, so indent changes no text — cursor and selection offsets are
    // unaffected and need no adjustment.
    const newDepths = this.tabDepthsFromStructure()
    for (const i of linesToIndent) newDepths[i] = newDepths[i]! + 1
    this.reassignParentsFromDepths(newDepths, 'indent')

    this.requestFocusUpdate()
    this.notifyChange()
  }

  unindentInternal(hiddenIndices: Set<number> = new Set()): void {
    const linesToUnindent = this.getSelectedLineIndices(hiddenIndices)

    // Structural reparent: drop each selected line's depth by one. A line already
    // at depth 0 (root or top-level) has nothing to unindent — if none of the
    // selected lines change, the op is a no-op. Depth lives in `parentBranchId`,
    // not tabs, so unindent changes no text; cursor/selection offsets are
    // unaffected and need no adjustment.
    const newDepths = this.tabDepthsFromStructure()
    let changed = false
    for (const i of linesToUnindent) {
      if (newDepths[i]! > 0) {
        newDepths[i] = newDepths[i]! - 1
        changed = true
      }
    }
    if (!changed) return

    this.reassignParentsFromDepths(newDepths, 'unindent')
    this.requestFocusUpdate()
    this.notifyChange()
  }

  /**
   * Whether `indentInternal` would change anything for [linesToIndent]: the
   * block's first line must have a content-bearing previous sibling under the
   * same parent (Decision #1 — otherwise indent is a no-op). Shared by
   * `indentInternal` and the command-bar enablement so they can't drift.
   */
  private canIndentLines(linesToIndent: number[]): boolean {
    if (linesToIndent.length === 0) return false
    const top = linesToIndent[0]!
    // A line can indent only under an existing content-bearing previous sibling (same structural parent).
    const parents = this.lines.map((l) => l.parentBranchId)
    const topParent = parents[top]
    return this.lines
      .slice(0, top)
      .some((l, i) => parents[i] === topParent && l.text.length > 0)
  }

  /** Whether the indent command would change indentation (for command-bar enablement). */
  canIndent(hiddenIndices: Set<number> = new Set()): boolean {
    return this.canIndentLines(this.getSelectedLineIndices(hiddenIndices))
  }

  /** Whether the unindent command would reduce depth on any selected line. */
  canUnindent(hiddenIndices: Set<number> = new Set()): boolean {
    const depths = this.tabDepthsFromStructure()
    return this.getSelectedLineIndices(hiddenIndices).some((i) => (depths[i] ?? 0) > 0)
  }

  private getSelectedLineIndices(hiddenIndices: Set<number> = new Set()): number[] {
    if (!this.hasSelection) return [this.focusedLineIndex]
    // Delegate to getSelectedLineRange so the trailing-newline boundary is handled
    // consistently: a whole-line selection spans [lineStart, nextLineStart], so
    // selection.max sits at the next line's offset 0 — that line is NOT part of the
    // selection and must be excluded (else indent/unindent leaks onto the following
    // line).
    const [startLine, endLine] = this.getSelectedLineRange()
    const result: number[] = []
    for (let i = startLine; i <= endLine; i++) {
      if (!hiddenIndices.has(i)) result.push(i)
    }
    return result
  }

  toggleBulletInternal(): void {
    this.togglePrefixOnSelectedLines((line) => line.toggleBullet())
  }

  toggleCheckboxInternal(): void {
    this.togglePrefixOnSelectedLines((line) => line.toggleCheckbox())
  }

  private togglePrefixOnSelectedLines(toggle: (line: LineState) => void): void {
    const lineIndices = this.getSelectedLineIndices()
    const hadSelection = this.hasSelection
    const oldSelStart = this.selection.start
    const oldSelEnd = this.selection.end

    const [startLine, startLocal] = this.getLineAndLocalOffset(oldSelStart)
    const [endLine] = this.getLineAndLocalOffset(oldSelEnd)

    const deltas: { lineIndex: number; delta: number }[] = []
    for (const lineIndex of lineIndices) {
      const line = this.lines[lineIndex]
      if (!line) continue
      const lenBefore = line.text.length
      toggle(line)
      deltas.push({ lineIndex, delta: line.text.length - lenBefore })
    }

    if (hadSelection) {
      let startAdjust = 0
      let endAdjust = 0
      for (const { lineIndex, delta } of deltas) {
        // A prefix change happens at the line's start. It only shifts the
        // selection START when the start is AFTER the line's beginning
        // (startLocal > 0). When the start sits at the line boundary
        // (whole-line / gutter selection) the new/removed prefix falls inside
        // the selection, so the start must stay put — otherwise it slides onto
        // the previous line.
        if (lineIndex < startLine || (lineIndex === startLine && startLocal > 0)) startAdjust += delta
        if (lineIndex <= endLine) endAdjust += delta
      }
      this.selection = {
        start: Math.max(0, oldSelStart + startAdjust),
        end: Math.max(0, oldSelEnd + endAdjust),
      }
    }

    this.requestFocusUpdate()
    this.notifyChange()
  }

  // --- Move Lines ---

  getIndentLevel(lineIndex: number): number {
    return IU.getIndentLevel(this.lines, lineIndex)
  }

  getLogicalBlock(startIndex: number): [number, number] {
    return IU.getLogicalBlock(this.lines, startIndex)
  }

  getSelectedLineRange(): [number, number] {
    return SC.getSelectedLineRange(this.lines, this.selection, this.focusedLineIndex)
  }

  getMoveTarget(moveUp: boolean, hiddenIndices: Set<number> = new Set()): number | null {
    return MTF.getMoveTarget(
      this.lines, this.hasSelection, this.selection, this.focusedLineIndex, moveUp, hiddenIndices,
    )
  }

  wouldOrphanChildren(): boolean {
    return MTF.wouldOrphanChildren(
      this.lines, this.hasSelection, this.selection, this.focusedLineIndex,
    )
  }

  getRecyclePlan(): MTF.RecyclePlan | null {
    return MTF.getRecyclePlan(
      this.lines, this.hasSelection, this.selection, this.focusedLineIndex,
    )
  }

  moveLinesInternal(
    sourceFirst: number,
    sourceLast: number,
    targetIndex: number,
    coverageLabel = 'move',
  ): [number, number] | null {
    const selectionForCalc = this.hasSelection ? this.selection : null
    // Capture structural depth before the move; it is permuted onto the new order below.
    const oldDepths = this.tabDepthsFromStructure()
    const result = ME.calculateMove(
      this.lines, sourceFirst, sourceLast, targetIndex,
      this.focusedLineIndex, selectionForCalc,
    )
    if (!result) return null

    // Move the line OBJECTS (permuteLines), so each line keeps its ids, cursor and merge history
    // and anything holding a line still means that line. D2: an out-of-range entry in
    // newLineOrder is a calculateMove bug; fail loud rather than allocate a fresh doc id.
    const outOfRange = result.newLineOrder.find((oldIdx) => oldIdx < 0 || oldIdx >= this.lines.length)
    if (outOfRange !== undefined || result.newLineOrder.length !== this.lines.length) {
      throw new Error(
        `moveLinesInternal: calculateMove returned a permutation referencing oldIdx=${outOfRange} ` +
        `for ${this.lines.length} lines. newLineOrder=${JSON.stringify(result.newLineOrder)}`,
      )
    }
    this.permuteLines(result.newLineOrder)
    // calculateMove's texts are the permuted texts; apply any it changed without replacing objects.
    this.lines.forEach((line, i) => {
      const text = result.newLines[i]!
      if (line.text !== text) line.updateFull(text, line.cursorPosition)
    })
    // Re-derive parentBranchId from the destination (decision F): depth travels with the line.
    const newDepths = result.newLineOrder.map((oldIdx) => oldDepths[oldIdx] ?? 0)
    this.reassignParentsFromDepths(newDepths, coverageLabel)
    this.focusedLineIndex = result.newFocusedLineIndex
    if (result.newSelection) {
      this.selection = result.newSelection
    }

    this.requestFocusUpdate()
    this.notifyChange()
    return result.newRange
  }

  insertAtEndOfCurrentLineInternal(textToInsert: string): void {
    const line = this.currentLine
    if (!line) return
    const lineText = line.text
    const prefix = lineText.length > 0 && !/\s$/.test(lineText) ? ' ' : ''
    const newLineText = lineText + prefix + textToInsert
    line.updateFull(newLineText, line.cursorPosition)
    this.notifyChange()
  }

  /**
   * Replaces all editor content from a plain-text blob (the agent-rewrite / import boundary). The text is an
   * EXTERNAL representation: leading tabs encode depth.
   *
   * @deprecated Lossy — reconciles branchIds by content match and silently drops
   * any line whose stripped content doesn't match an old line. Do NOT use for
   * editing operations (cut/paste/select-replace) — use `replaceRangeSurgical`.
   */
  updateFromText(newText: string): void {
    const oldLines = this.lines
    const rawLines = newText.split('\n')
    const depths = rawLines.map((t) => tabDepth(t))
    const newLineTexts = rawLines.map((t, i) => t.slice(depths[i]!))

    const contentToOldIndices = new Map<string, number[]>()
    oldLines.forEach((line, index) => {
      const indices = contentToOldIndices.get(line.text)
      if (indices) indices.push(index)
      else contentToOldIndices.set(line.text, [index])
    })

    const matchedBranchIds: (string[] | null)[] = new Array(newLineTexts.length).fill(null) as (string[] | null)[]
    const oldConsumed = new Array(oldLines.length).fill(false) as boolean[]

    // exact content match (tab-free both sides)
    newLineTexts.forEach((text, index) => {
      const indices = contentToOldIndices.get(text)
      if (indices && indices.length > 0) {
        const oldIdx = indices.shift()!
        matchedBranchIds[index] = oldLines[oldIdx]!.branchIds
        oldConsumed[oldIdx] = true
      }
    })

    // similarity-based matching for modifications and splits.
    performSimilarityMatching(
      new Set(newLineTexts.map((_, i) => i).filter((i) => matchedBranchIds[i] == null)),
      oldLines.map((_, i) => i).filter((i) => !oldConsumed[i]),
      (idx) => oldLines[idx]!.text,
      (idx) => newLineTexts[idx]!,
      (oldIdx, newIdx) => {
        matchedBranchIds[newIdx] = oldLines[oldIdx]!.branchIds
        oldConsumed[oldIdx] = true
      },
    )

    this.lines = newLineTexts.map((t, i) => new LineState(t, undefined, matchedBranchIds[i] ?? []))
    this.focusedLineIndex = Math.max(0, Math.min(this.focusedLineIndex, this.lines.length - 1))

    if (this.parentId && this.lines.length > 0) {
      const first = this.lines[0]!
      if (!first.branchIds.includes(this.parentId)) {
        first.branchIds = [this.parentId, ...first.branchIds]
      } else if (first.branchIds[0] !== this.parentId) {
        first.branchIds = [this.parentId, ...first.branchIds.filter(id => id !== this.parentId)]
      }
    }

    // Re-derive parentBranchId from the parsed depths (runs after the line-0
    // parentId fixup so children resolve against the real head).
    this.reassignParentsFromDepths(depths, 'agent-rewrite')
  }

  /**
   * The editor's content in the TAB-BEARING shape reconstruction produces for
   * `Note.text` — depth re-encoded as leading tabs from the structural
   * `parentBranchId` chain. This is the correct anchor for the remote-change
   * absorption paths (main editor reload + inline `syncExternalChanges`) to
   * decide whether a reload is needed:
   *  - it captures BOTH text and structure (a remote indent/unindent changes the
   *    tabs, so a text-only check that missed it is fixed), and
   *  - it matches the tab-bearing shape of `Note.text`.
   * This remains a lossy structural projection: same-depth reparenting may leave
   * it unchanged. Use structuralSignature when parent identity matters.
   */
  toTabBearingText(): string {
    const levels = structuralIndentLevels(this.lines)
    return this.lines.map((l, i) => '\t'.repeat(levels[i] ?? 0) + l.text).join('\n')
  }

  /**
   * The editor's structural signature — per line (tab-free text, parentBranchId).
   * The editor side of the change-detection compare; pairs with the identically
   * shaped `NoteLine` `structuralSignature()` so a store-vs-editor equality check
   * goes through one abstraction on both sides. See docs/note-types.md Anti-pattern 5.
   */
  structuralSignature(): StructuralSignature {
    return this.lines.map((l) => [l.text, l.parentBranchId] as const)
  }

  /**
   * The editor's lines as TAB-BEARING `NoteLine`s (content depth-encoded like
   * reconstruction), for the optimistic post-save push into the store
   * (`NoteStore.pushSavedLines`) so readers see the final `.lines` without the
   * Firestore-echo round-trip. Line 0 is pinned to [rootId] (its own doc id),
   * mirroring `toTrackedLines`. Every line carries a real doc id from creation
   * (see `allocateBranchId`), so this normally returns a full list; the null path
   * is a bug safety-net for a line that somehow lost its id.
   */
  toSavedLines(rootId: string): NoteLine[] | null {
    if (this.lines.some((l) => !l.branchIds[0])) return null
    const levels = structuralIndentLevels(this.lines)
    return this.lines.map((l, i) => ({
      content: '\t'.repeat(levels[i] ?? 0) + l.text,
      branchId: i === 0 ? rootId : l.branchIds[0]!,
      parentBranchId: l.parentBranchId,
    }))
  }

  /**
   * The single save-payload builder for BOTH the main editor and embedded
   * (inline) sessions — do not fork this. Threads the structural parent
   * (positional index) from the live `parentBranchId` chain onto each NoteLine
   * so `planSave` writes each doc's parent from the pointer, then pins line 0 to
   * [rootId] (the note's own id). Keeping this shared is what prevents the two
   * save paths from drifting on how structure is persisted.
   */
  toTrackedLines(rootId: string): NoteLine[] {
    const contentLines = this.lines.map((l) => l.text)
    const branchIds = this.lines.map((l) => l.branchIds)
    const tracked = resolveBranchIds(contentLines, branchIds, structuralParentIndices(this.lines)).map(line => {
      const change = this.historyChanges.get(line.branchId)
      return change ? { ...line, historyChange: change } : line
    })
    if (tracked.length > 0 && tracked[0]!.branchId !== rootId) {
      return [{ ...tracked[0]!, branchId: rootId }, ...tracked.slice(1)]
    }
    return tracked
  }

  /**
   * Initializes editor lines with branchIds from loaded note data.
   * @param preserveCursor If true, restores cursor to the same line (by noteId)
   *   and position. Used for external change reloads.
   */
  initFromNoteLines(
    noteLines: Array<{ text: string; branchIds: string[]; parentBranchId?: string | null }>,
    preserveCursor = false,
  ): void {
    const prevLineIndex = this.focusedLineIndex
    const prevBranchId = this.lines[prevLineIndex]?.branchIds[0]
    const prevCursorPos = this.lines[prevLineIndex]?.cursorPosition ?? 0

    // (the flip): text is tab-free; depth comes from `parentBranchId`,
    // seeded directly from the reconstructed tree (the stored `parentId`) rather
    // than round-tripping through tabs.
    this.lines = noteLines.map((nl) => {
      const line = new LineState(nl.text, undefined, nl.branchIds)
      line.parentBranchId = nl.parentBranchId ?? null
      return line
    })
    this.parentId = noteLines[0]?.branchIds[0] ?? ''
    // These lines came from the store, so every id they carry is persisted.
    this.historyChanges.clear()
    this.occurrenceReversals.clear()
    this.savedAttentionTexts = new Map(this.lines.map(line => [line.effectiveId, line.text]))
    this.attentionSaveVersion++
    this.savedBranchIds = new Set(noteLines.flatMap((nl) => nl.branchIds))
    this.clearSelection()

    if (preserveCursor && prevBranchId) {
      const restoredIndex = this.lines.findIndex((l) => l.branchIds[0] === prevBranchId)
      if (restoredIndex >= 0) {
        this.focusedLineIndex = restoredIndex
        this.lines[restoredIndex]!.cursorPosition = Math.min(prevCursorPos, this.lines[restoredIndex]!.text.length)
      } else {
        this.focusedLineIndex = Math.min(prevLineIndex, this.lines.length - 1)
      }
    } else {
      this.focusedLineIndex = 0
    }
  }


  isSavedBranchId(id: string | null | undefined): boolean {
    return id != null && this.savedBranchIds.has(id)
  }

  /**
   * Mark every id currently on a line as persisted — called after a successful
   * save, when all current lines have just been written. (A line inserted during
   * the async save window is also marked; it re-saves harmlessly next time.)
   */
  markCurrentLinesSaved(): void {
    this.markLinesSaved(this.captureSavedLines())
  }

  /** What a save of the current lines persists; see EditSession.beginSave. */
  captureSavedLines(): SavedLinesSnapshot {
    return {
      lineTexts: new Map(this.lines.map(line => [line.effectiveId, line.text])),
      branchIds: this.lines.flatMap(line => line.branchIds),
      historyChanges: new Map(this.historyChanges),
      occurrenceReversals: new Map(this.occurrenceReversals),
    }
  }

  /**
   * Record what a save persisted (captured before its await): only the history changes and
   * reversals that were in it are consumed, so ones staged while the save was in flight survive
   * for the next save.
   */
  markLinesSaved(saved: SavedLinesSnapshot): void {
    for (const [id, change] of saved.historyChanges) {
      if (this.historyChanges.get(id) === change) this.historyChanges.delete(id)
    }
    for (const [id, entry] of saved.occurrenceReversals) {
      if (this.occurrenceReversals.get(id) === entry) this.occurrenceReversals.delete(id)
    }
    this.savedAttentionTexts = new Map(saved.lineTexts)
    this.attentionSaveVersion++
    for (const id of saved.branchIds) this.savedBranchIds.add(id)
  }

  /** Updates branchIds on existing lines without disturbing editor state. */
  updateBranchIds(lineBranchIds: string[][]): void {
    // Capture positional depth BEFORE the heads change — `parentBranchId` points
    // at parent heads, so re-deriving from the (unchanged) depths against the new
    // heads keeps children pointing at their parents' new ids.
    const depths = this.tabDepthsFromStructure()
    for (let i = 0; i < this.lines.length && i < lineBranchIds.length; i++) {
      this.lines[i]!.branchIds = lineBranchIds[i]!
    }
    this.reassignParentsFromDepths(depths)
  }


  private removeEmptyLineAtCursor(cursorPosition: number): void {
    if (this.lines.length <= 1) return
    const [lineIndex] = this.getLineAndLocalOffset(cursorPosition)
    if (lineIndex >= this.lines.length - 1) return
    const line = this.lines[lineIndex]!
    if (line.text === '' || line.content === '') {
      this.lines.splice(lineIndex, 1)
    }
  }

  notifyChange(): void {
    this.onTextChange?.(this.text)
  }

  notifySelectionChange(): void {
    this.onSelectionChange?.()
  }
}
