import { LineState } from './LineState'
import {
  type EditorSelection,
  SELECTION_NONE,
  hasSelection as hasSel,
  selMin,
} from './EditorSelection'
import * as SC from './SelectionCoordinates'
import * as IU from './IndentationUtils'
import { performSimilarityMatching } from './ContentSimilarity'
import { newSentinelBranchId } from '@/data/BranchIdSentinel'
import * as MTF from './MoveTargetFinder'
import * as ME from './MoveExecutor'
import {
  tabDepth,
  deriveParentBranchIds,
  deriveParentsFromDepths,
  structuralDepths,
  assertParentBranchIdsConsistent,
  isStructuralParentOracleEnabled,
  isStructuralParentOracleLoggingEnabled,
  findParentBranchIdViolations,
} from './deriveParentBranchIds'
import { structuralMismatchStore } from '@/data/StructuralMismatchStore'
import { structuralCoverageStore } from '@/data/StructuralCoverageStore'
import { compareStoredHierarchyToTabs } from '@/data/StoredHierarchyCheck'
import { noteStore } from '@/data/NoteStore'

const DOUBLE_SPACE_THRESHOLD_MS = 250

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

  getLineSelection(lineIndex: number): [number, number] | null {
    return SC.getLineSelection(this.lines, lineIndex, this.selection)
  }

  setSelection(start: number, end: number): void {
    this.selection = { start, end }
    const cursorPos = selMin(this.selection)
    const [lineIndex, localOffset] = this.getLineAndLocalOffset(cursorPos)
    this.focusedLineIndex = lineIndex
    this.lines[lineIndex]?.updateFull(this.lines[lineIndex]!.text, localOffset)
    this.notifySelectionChange()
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
    const [selStart, selEnd] = this.getEffectiveSelectionRange()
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

    // Phase 6: every line UNTOUCHED by this op keeps its structural depth
    // (identity-keyed, flip-safe). The boundary lines (a, b) and any newly
    // inserted line take their depth from the resulting text's leading tabs —
    // paste/replace is a legitimate tab→structure boundary (like clipboard
    // export). Re-deriving positionally at the end reparents any line below the
    // edited range onto its new nearest-shallower neighbour.
    const preDepths = this.tabDepthsFromStructure()
    const structuralDepthByLine = new Map<LineState, number>()
    this.lines.forEach((l, i) => { if (l !== a && l !== b) structuralDepthByLine.set(l, preDepths[i]!) })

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
        // Stamp a sentinel on each newly introduced LineState so the save layer
        // can attribute fresh-doc allocations to the surgical-replace path.
        const newLast = new LineState(last + suffix, last.length, [newSentinelBranchId('surgical')])
        const mid = middle.map(t => new LineState(t, undefined, [newSentinelBranchId('surgical')]))
        this.lines.splice(lineA + 1, 0, ...mid, newLast)
        this.focusedLineIndex = lineA + 1 + middle.length
      } else {
        // Multi-line selection: reuse lineB as the trailing line so we retain its
        // branchIds for the suffix that survived the selection.
        b.updateFull(last + suffix, last.length)
        const mid = middle.map(t => new LineState(t, undefined, [newSentinelBranchId('surgical')]))
        this.lines.splice(lineA + 1, lineB - lineA - 1, ...mid)
        this.focusedLineIndex = lineA + 1 + middle.length
      }
    }

    this.reassignParentsFromDepths(
      this.lines.map((l) => structuralDepthByLine.get(l) ?? tabDepth(l.text)),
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

  selectAll(): void {
    const fullText = this.text
    if (fullText.length > 0) {
      this.setSelection(0, fullText.length)
    }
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
    return structuralDepths(this.lines).map((d, i) => (i === 0 ? 0 : Math.max(0, d - 1)))
  }

  /**
   * Phase 6: after a structural edit has mutated `this.lines`, reassign every
   * line's `parentBranchId` positionally from `newDepths` — the post-edit
   * tab-convention depth of each line, aligned index-for-index to the new
   * `this.lines`. The caller computes `newDepths` flip-safely from the pre-edit
   * structural depths (`tabDepthsFromStructure`) ± the op's splice/permutation,
   * so no site reads tabs. `deriveParentsFromDepths` is the shared positional
   * arbiter, so pointer maintenance can never drift from the tab derivation the
   * oracle checks against.
   */
  reassignParentsFromDepths(newDepths: number[], coverageLabel?: string): void {
    const parents = deriveParentsFromDepths(this.lines, newDepths)
    this.lines.forEach((l, i) => {
      if (l.parentBranchId !== parents[i]) l.parentBranchId = parents[i]!
    })
    // Phase 6 coverage: this is the single choke every pointer-op reparent flows
    // through, so labelling it here records which op ran without the callers
    // needing the store. Gated on the same flag as the oracle (dev/debug only).
    if (coverageLabel && isStructuralParentOracleLoggingEnabled()) {
      structuralCoverageStore.record(coverageLabel, this.parentId)
    }
  }

  /**
   * Phase 6: re-derive `parentBranchId` from the current tab layout. Reserved
   * for the paste/clipboard boundary, which is inherently tab-driven — it parses
   * indentation out of the clipboard payload, and the retained before/after
   * lines' tab depth equals their structural depth during dual-write, so this
   * stays oracle-consistent. (At the flip, paste keeps reading depth from the
   * clipboard payload; retained lines keep their pointers.)
   */
  reassignParentsFromTabs(coverageLabel?: string): void {
    this.reassignParentsFromDepths(this.lines.map((l) => tabDepth(l.text)), coverageLabel)
  }

  indentInternal(hiddenIndices: Set<number> = new Set()): void {
    const linesToIndent = this.getSelectedLineIndices(hiddenIndices)
    if (linesToIndent.length === 0) return

    // Decision #1 (Phase 6): a line indents only under an existing previous
    // sibling. If the block's first line has none, the whole op is a no-op —
    // no tab, no reparent — dropping today's structurally-meaningless tab.
    // Sibling test is by PARENT (not depth), so the note root — which shares
    // tab-depth 0 with top-level lines — is never mistaken for a sibling.
    //
    // SAFETY (dual-write): this is the ONE place where a structural parent
    // decides something user-visible and savable (whether a tab is written), so
    // it reads the AUTHORITATIVE representation — the tab derivation — not the
    // stored `parentBranchId`. That keeps the scaffolding inert: a drifted
    // pointer cannot silently drop a real indent or fabricate a spurious one.
    // Identical to the pointer form whenever the oracle is green; pinned by
    // `structuralScaffoldingInertness.test.ts`. Switch to the pointer chain at
    // the flip, together with every other reader.
    if (!this.canIndentLines(linesToIndent)) return

    const hadSelection = this.hasSelection
    const oldSelStart = this.selection.start
    const oldSelEnd = this.selection.end
    // Capture endpoint line/column on the ORIGINAL text (before the tabs are added
    // below) so the post-mutation selection adjustment maps correctly.
    const [startLine, startLocal] = this.getLineAndLocalOffset(oldSelStart)
    const [endLine, endLocal] = this.getLineAndLocalOffset(oldSelEnd)

    // Structural reparent: bump each selected line's depth and re-derive parents
    // positionally. deriveParentsFromDepths is the same algorithm the tabs feed,
    // so the result matches the tab derivation the oracle checks against.
    const newDepths = this.lines.map((l) => tabDepth(l.text))
    for (const i of linesToIndent) newDepths[i] = newDepths[i]! + 1
    this.reassignParentsFromDepths(newDepths, 'indent')

    // Dual-write the tab representation (retired at the flip).
    for (const lineIndex of linesToIndent) {
      this.lines[lineIndex]?.indent()
    }

    // Adjust selection to account for added tabs. A tab added at a line's start
    // shifts an endpoint right only if it lands STRICTLY before it — the line is
    // before the endpoint's line, or the same line with the endpoint past column
    // 0. A column-0 endpoint (a whole-line selection boundary) keeps its position,
    // so the selection neither leaks onto the previous line nor drops the new tab.
    if (hadSelection) {
      const tabsBeforeStart = linesToIndent.filter((i) => i < startLine || (i === startLine && startLocal > 0)).length
      const tabsBeforeEnd = linesToIndent.filter((i) => i < endLine || (i === endLine && endLocal > 0)).length
      this.selection = {
        start: oldSelStart + tabsBeforeStart,
        end: oldSelEnd + tabsBeforeEnd,
      }
    }

    this.requestFocusUpdate()
    this.notifyChange()
  }

  unindentInternal(hiddenIndices: Set<number> = new Set()): void {
    const linesToUnindent = this.getSelectedLineIndices(hiddenIndices)
    const hadSelection = this.hasSelection
    const oldSelStart = this.selection.start
    const oldSelEnd = this.selection.end
    const [startLine, startLocal] = hadSelection ? this.getLineAndLocalOffset(oldSelStart) : [0, 0]
    const [endLine, endLocal] = hadSelection ? this.getLineAndLocalOffset(oldSelEnd) : [0, 0]

    // Structural reparent: drop each selected line's depth by one (lines already
    // at depth 0 are unaffected) and re-derive parents positionally, mirroring
    // the tab derivation the oracle checks against.
    //
    // NOTE: do NOT skip this when every selected structural depth is 0 — the root
    // line is pinned to structural depth 0 even when its text carries a leading
    // tab, so `unindent()` below can still have real work to do.
    const newDepths = this.lines.map((l) => tabDepth(l.text))
    for (const i of linesToUnindent) newDepths[i] = Math.max(0, newDepths[i]! - 1)
    this.reassignParentsFromDepths(newDepths, 'unindent')

    const unindentedLines: number[] = []
    for (const lineIndex of linesToUnindent) {
      if (this.lines[lineIndex]?.unindent()) {
        unindentedLines.push(lineIndex)
      }
    }

    if (unindentedLines.length > 0) {
      // Adjust selection to account for removed tabs. A tab removed at a line's
      // start shifts an endpoint left only if it was STRICTLY before it — the line
      // is before the endpoint's line, or the same line with the endpoint past
      // column 0. A column-0 endpoint (a whole-line selection boundary) keeps its
      // position, so the selection doesn't creep back over the previous line's
      // newline.
      if (hadSelection) {
        const tabsRemovedBeforeStart = unindentedLines.filter((i) => i < startLine || (i === startLine && startLocal > 0)).length
        const tabsRemovedBeforeEnd = unindentedLines.filter((i) => i < endLine || (i === endLine && endLocal > 0)).length
        this.selection = {
          start: Math.max(0, oldSelStart - tabsRemovedBeforeStart),
          end: Math.max(0, oldSelEnd - tabsRemovedBeforeEnd),
        }
      }

      this.requestFocusUpdate()
      this.notifyChange()
    }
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
    const tabParents = deriveParentBranchIds(this.lines)
    const topParent = tabParents[top]
    return this.lines
      .slice(0, top)
      .some((l, i) => tabParents[i] === topParent && tabDepth(l.text) < l.text.length)
  }

  /** Whether the indent command would change indentation (for command-bar enablement). */
  canIndent(hiddenIndices: Set<number> = new Set()): boolean {
    return this.canIndentLines(this.getSelectedLineIndices(hiddenIndices))
  }

  /** Whether the unindent command would remove a tab from any selected line. */
  canUnindent(hiddenIndices: Set<number> = new Set()): boolean {
    return this.getSelectedLineIndices(hiddenIndices).some((i) => this.lines[i]?.text.startsWith('\t') ?? false)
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

    const deltas: { lineIndex: number; delta: number }[] = []
    for (const lineIndex of lineIndices) {
      const line = this.lines[lineIndex]
      if (!line) continue
      const lenBefore = line.text.length
      toggle(line)
      deltas.push({ lineIndex, delta: line.text.length - lenBefore })
    }

    if (hadSelection) {
      const [startLine] = this.getLineAndLocalOffset(oldSelStart)
      const [endLine] = this.getLineAndLocalOffset(oldSelEnd)
      let startAdjust = 0
      let endAdjust = 0
      for (const { lineIndex, delta } of deltas) {
        if (lineIndex <= startLine) startAdjust += delta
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
    // Capture branchIds before move
    const oldBranchIds = this.lines.map((l) => l.branchIds)
    const result = ME.calculateMove(
      this.lines, sourceFirst, sourceLast, targetIndex,
      this.focusedLineIndex, selectionForCalc,
    )
    if (!result) return null

    // Reorder branchIds in parallel with text. Phase 3 D2: per the audit a
    // missing oldBranchIds[oldIdx] entry is a permutation bug in calculateMove,
    // not a legitimate state we should paper over by stamping a fresh
    // sentinel — that would silently re-allocate a Firestore doc for a line
    // that already has one. Fail loud (per `feedback_surface_errors`) so the
    // upstream bug is surfaced.
    const reorderedBranchIds = result.newLineOrder.map((oldIdx) => {
      const ids = oldBranchIds[oldIdx]
      if (ids === undefined) {
        throw new Error(
          `moveLinesInternal: calculateMove returned a permutation referencing ` +
          `oldIdx=${oldIdx} but oldBranchIds has only ${oldBranchIds.length} entries. ` +
          `newLineOrder=${JSON.stringify(result.newLineOrder)}`,
        )
      }
      return ids
    })
    // Re-derive parentBranchId from the destination text layout (decision F:
    // recompute parent from destination). Each line carried its own leading tabs
    // through the permutation, so the resulting tab layout IS the new structure —
    // seed from it rather than the pre-move structural depths, which diverge from
    // the text across a gap and drift the pointers (same failure as indent/move).
    this.lines = result.newLines.map((t, i) => new LineState(t, undefined, reorderedBranchIds[i]))
    this.reassignParentsFromTabs(coverageLabel)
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
   * @deprecated Lossy — reconciles branchIds by content match and silently drops any
   * line whose text doesn't exactly (or by LCS similarity) match an old line. Only
   * retained because the agent-result rewrite path has no structured alternative.
   * Do NOT reintroduce for editing operations (cut/paste/select-replace) — use
   * `replaceRangeSurgical` via `deleteSelectionInternal`/`replaceSelectionInternal`.
   */
  updateFromText(newText: string): void {
    const oldLines = this.lines
    const newLineTexts = newText.split('\n')

    // Build content-to-old-indices map for exact matching
    const contentToOldIndices = new Map<string, number[]>()
    oldLines.forEach((line, index) => {
      const indices = contentToOldIndices.get(line.text)
      if (indices) indices.push(index)
      else contentToOldIndices.set(line.text, [index])
    })

    const matchedBranchIds: (string[] | null)[] = new Array(newLineTexts.length).fill(null) as (string[] | null)[]
    const oldConsumed = new Array(oldLines.length).fill(false) as boolean[]

    // Phase 1: Exact content match
    newLineTexts.forEach((text, index) => {
      const indices = contentToOldIndices.get(text)
      if (indices && indices.length > 0) {
        const oldIdx = indices.shift()!
        matchedBranchIds[index] = oldLines[oldIdx]!.branchIds
        oldConsumed[oldIdx] = true
      }
    })

    // Phase 2: Similarity-based matching for modifications and splits.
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

    // Phase 6: agent-rewrite is a text→structure boundary (the agent emits text
    // with tabs); re-derive parentBranchId from the rebuilt tab layout. Runs
    // after the line-0 parentId fixup so children resolve against the real head.
    this.reassignParentsFromTabs('agent-rewrite')
  }

  /**
   * Initializes editor lines with branchIds from loaded note data.
   * @param preserveCursor If true, restores cursor to the same line (by noteId)
   *   and position. Used for external change reloads.
   */
  initFromNoteLines(noteLines: Array<{ text: string; branchIds: string[] }>, preserveCursor = false): void {
    const prevLineIndex = this.focusedLineIndex
    const prevBranchId = this.lines[prevLineIndex]?.branchIds[0]
    const prevCursorPos = this.lines[prevLineIndex]?.cursorPosition ?? 0

    this.lines = noteLines.map((nl) => new LineState(nl.text, undefined, nl.branchIds))
    this.parentId = noteLines[0]?.branchIds[0] ?? ''
    // Phase 6: seed structural parent pointers from the loaded tab depth.
    // (Scaffold gate 1 — populated here but not yet read; tabs remain the
    // live representation until the render/save flip.)
    this.reassignParentsFromTabs('load-seed')
    this.verifyStoredHierarchyAgainstTabs()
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

  /** Updates branchIds on existing lines without disturbing editor state. */
  updateBranchIds(lineBranchIds: string[][]): void {
    for (let i = 0; i < this.lines.length && i < lineBranchIds.length; i++) {
      this.lines[i]!.branchIds = lineBranchIds[i]!
    }
    // Phase 6: heads may have changed; parentBranchId references heads, and the
    // tab structure is unchanged, so re-derive so pointers track the new heads.
    this.reassignParentsFromTabs()
  }

  /**
   * Replaces sentinel head ids with their newly-allocated real ids, looked up
   * by sentinel id rather than by line index. Robust to mid-save edits that
   * insert / delete / reorder lines between save-prepare and apply — index-
   * keyed assignment (the old approach) would land the new ids on the wrong
   * lines. See `docs/line-id-stability-catalog.md` Gap B (D6).
   *
   * A line whose head sentinel isn't in the map is left untouched — it was
   * added between prepare and apply and will be picked up by the next save.
   */
  replaceSentinelIds(sentinelToReal: Map<string, string>): void {
    if (sentinelToReal.size === 0) return
    for (const line of this.lines) {
      const head = line.branchIds[0]
      if (head == null) continue
      const realId = sentinelToReal.get(head)
      if (realId !== undefined) {
        line.branchIds = [realId]
      }
    }
    // Phase 6: a child's parentBranchId references its parent's head — remap any
    // that pointed at a now-renamed sentinel so pointers stay consistent.
    for (const line of this.lines) {
      if (line.parentBranchId == null) continue
      const realId = sentinelToReal.get(line.parentBranchId)
      if (realId !== undefined) line.parentBranchId = realId
    }
    // `focusedLineId` is long-lived; if it was a sentinel just allocated a real
    // id, follow it so focus doesn't silently jump after the first save.
    const realFocus = sentinelToReal.get(this.focusedLineId)
    if (realFocus !== undefined) this.focusedLineId = realFocus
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

  /**
   * Phase 6 verification (diagnostic only, read-only, never throws).
   *
   * Because the seed above derives pointers *from* tabs, the dual-write oracle
   * compares the tab derivation against itself here and can never fail. The one
   * genuinely independent source is the hierarchy stored in Firestore
   * (`NoteBranch.parentId`) — which is also what the editor will read after the
   * flip. Comparing them on every note load answers the real question: *would
   * switching readers to the structural pointer change the tree we persist?*
   *
   * A hit means the stored tree and the rendered tabs disagree for this note —
   * e.g. a branch parented onto an empty line, which the tab derivation refuses
   * to reproduce. That is a flip blocker for that note, not a live-data bug:
   * tabs remain authoritative until the flip.
   */
  private verifyStoredHierarchyAgainstTabs(): void {
    if (!isStructuralParentOracleLoggingEnabled()) return
    try {
      // Coverage: count every run (not just hits) so the soak shows how many
      // distinct notes actually got the stored-vs-tab check — the breadth that
      // gates the flip.
      structuralCoverageStore.record('stored-check', this.parentId)
      // Compare the two STORED representations (children-tree vs each branch's
      // stored parentId), both from settled raw branches — NOT the editor's live
      // `lines`, which can reflect an optimistic edit whose save hasn't synced yet
      // (that produced a ~1s transient false positive: stored parentId lags the
      // just-unindented editor). Gate on isLoaded so a mid-load partial tree
      // doesn't reconstruct a spuriously-healed result.
      if (!noteStore.isLoaded()) return
      const cached = noteStore.reconstructLinesFromCache(this.parentId)
      if (cached == null) return
      const cachedLines = cached.map((nl) => ({ text: nl.content, branchIds: [nl.branchId] }))
      const mismatches = compareStoredHierarchyToTabs(
        cachedLines,
        (branchId) => noteStore.getBranch(branchId)?.parentId,
      )
      if (mismatches.length === 0) return
      structuralMismatchStore.record(
        this.parentId,
        mismatches.map((m) => ({
          index: m.index,
          text: cachedLines[m.index]?.text ?? '',
          expected: m.tabParentId,
          actual: m.storedParentId,
        })),
        'stored',
      )
    } catch (e) {
      // eslint-disable-next-line no-console
      console.error('[structural-parent-oracle] stored-hierarchy check failed (ignored):', e)
    }
  }

  notifyChange(): void {
    // Phase 6 dual-write oracle. Tests enable the throwing variant (fail fast);
    // dev/debug builds enable the log-only variant (real-data diagnostic that
    // never crashes an in-progress edit — tabs are still authoritative).
    // SAFETY: diagnostics must never prevent the app from learning about an
    // edit. `onTextChange` is what marks the note dirty and schedules the save —
    // if a diagnostic threw before it, the user's edit would be silently lost.
    // The `finally` guarantees the notification always fires; the throwing
    // oracle (tests only) still propagates, just after the app has been told.
    try {
      if (isStructuralParentOracleEnabled()) {
        assertParentBranchIdsConsistent(this.lines)
      } else if (isStructuralParentOracleLoggingEnabled()) {
        // The real-data diagnostic runs on live edits: contain it completely so
        // a bug in violation-finding or persistence can't disturb the editor.
        try {
          // Coverage: count every run so the soak shows the pointer check is
          // live and how many distinct notes were edited under it.
          structuralCoverageStore.record('pointer-check', this.parentId)
          const violations = findParentBranchIdViolations(this.lines)
          if (violations.length > 0) {
            structuralMismatchStore.record(this.parentId, violations, 'pointer')
          }
        } catch (e) {
          // eslint-disable-next-line no-console
          console.error('[structural-parent-oracle] diagnostic failed (ignored):', e)
        }
      }
    } finally {
      this.onTextChange?.(this.text)
    }
  }

  notifySelectionChange(): void {
    this.onSelectionChange?.()
  }
}
