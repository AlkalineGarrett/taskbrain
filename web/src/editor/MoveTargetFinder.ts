import type { LineState } from './LineState'
import type { EditorSelection } from './EditorSelection'
import * as SC from './SelectionCoordinates'
import * as IU from './IndentationUtils'
import * as LP from './LinePrefixes'

export function findMoveUpTarget(lines: LineState[], rangeFirst: number, rangeLast: number, hiddenIndices: Set<number> = new Set()): number | null {
  void rangeLast
  if (rangeFirst <= 0) return null
  const firstIndent = IU.getIndentLevel(lines, rangeFirst)
  let target = rangeFirst - 1

  // Skip hidden lines and deeper lines (children of a previous group)
  while (target > 0 && (hiddenIndices.has(target) || IU.getIndentLevel(lines, target) > firstIndent)) {
    target--
  }
  // If target itself is hidden, no valid move
  if (hiddenIndices.has(target)) return null

  // Also skip past any contiguous hidden block immediately above the target.
  // Completed items are sorted to the bottom of their section, so they sit
  // between the visible lines and the section separator. The hidden block
  // and the separator should be treated as one unit for move purposes.
  // Only skip if the block's shallowest indent <= the target's indent
  // (don't jump across indent boundaries).
  const targetIndent = IU.getIndentLevel(lines, target)
  let probe = target
  let shallowest = Infinity
  while (probe > 0 && hiddenIndices.has(probe - 1)) {
    probe--
    shallowest = Math.min(shallowest, IU.getIndentLevel(lines, probe))
  }
  if (shallowest <= targetIndent || shallowest <= firstIndent) {
    target = probe
  }

  return target
}

export function findMoveDownTarget(lines: LineState[], rangeFirst: number, rangeLast: number, hiddenIndices: Set<number> = new Set()): number | null {
  // Find first non-hidden line after the range
  let target = rangeLast + 1
  while (target <= lines.length - 1 && hiddenIndices.has(target)) {
    target++
  }
  if (target > lines.length - 1) return null

  const firstIndent = IU.getIndentLevel(lines, rangeFirst)
  const targetIndent = IU.getIndentLevel(lines, target)

  // Expand through the target's logical block (deeper-indented children) only
  // when the target is a sibling (same indent) or deeper. When the target is
  // shallower than the mover, the mover slots in right after the target —
  // symmetric with move-up, which doesn't expand blocks either.
  if (targetIndent >= firstIndent) {
    while (target < lines.length - 1) {
      const next = target + 1
      if (IU.getIndentLevel(lines, next) > targetIndent) {
        target++
      } else {
        break
      }
    }
  }

  return target + 1
}

export function getMoveTarget(
  lines: LineState[],
  hasSel: boolean,
  selection: EditorSelection,
  focusedLineIndex: number,
  moveUp: boolean,
  hiddenIndices: Set<number> = new Set(),
): number | null {
  let rangeFirst: number, rangeLast: number
  if (hasSel) {
    ;[rangeFirst, rangeLast] = SC.getSelectedLineRange(lines, selection, focusedLineIndex)
  } else {
    ;[rangeFirst, rangeLast] = IU.getLogicalBlock(lines, focusedLineIndex)
  }

  if (hasSel) {
    let shallowest = Infinity
    for (let i = rangeFirst; i <= rangeLast; i++) {
      shallowest = Math.min(shallowest, IU.getIndentLevel(lines, i))
    }
    const firstIndent = IU.getIndentLevel(lines, rangeFirst)
    if (firstIndent > shallowest) {
      if (moveUp) {
        return rangeFirst > 0 ? rangeFirst - 1 : null
      }
      return rangeLast < lines.length - 1 ? rangeLast + 2 : null
    }
  }

  return moveUp
    ? findMoveUpTarget(lines, rangeFirst, rangeLast, hiddenIndices)
    : findMoveDownTarget(lines, rangeFirst, rangeLast, hiddenIndices)
}

export function wouldOrphanChildren(
  lines: LineState[],
  hasSel: boolean,
  selection: EditorSelection,
  focusedLineIndex: number,
): boolean {
  if (!hasSel) return false
  const [selFirst, selLast] = SC.getSelectedLineRange(lines, selection, focusedLineIndex)

  let shallowest = Infinity
  for (let i = selFirst; i <= selLast; i++) {
    shallowest = Math.min(shallowest, IU.getIndentLevel(lines, i))
  }
  const firstIndent = IU.getIndentLevel(lines, selFirst)
  if (firstIndent > shallowest) return true

  const [, blockLast] = IU.getLogicalBlock(lines, selFirst)
  return selLast < blockLast
}

/**
 * Classifies a line for recycle's same-state walk.
 * - `checked` / `cancelled` / `implied`: ☑ / ⊘ / ⊡ prefix — all closed states, so
 *   recycle is disabled (sortCompletedToBottom handles closed lines).
 * - `unchecked`: ☐ prefix — primary recycle target.
 * - `empty`: zero-length text — terminates any same-state run.
 * - `plain`: anything else (bullets, plain text) — still recyclable among other plain siblings.
 */
export type RecycleState = 'unchecked' | 'checked' | 'cancelled' | 'implied' | 'plain' | 'empty'

export function lineRecycleState(text: string): RecycleState {
  if (text.length === 0) return 'empty'
  const afterTabs = text.replace(/^\t+/, '')
  if (afterTabs.startsWith(LP.CHECKBOX_UNCHECKED)) return 'unchecked'
  if (afterTabs.startsWith(LP.CHECKBOX_CHECKED)) return 'checked'
  if (afterTabs.startsWith(LP.CHECKBOX_CANCELLED)) return 'cancelled'
  if (afterTabs.startsWith(LP.CHECKBOX_IMPLIED)) return 'implied'
  return 'plain'
}

/** Closed source states are non-recyclable (sortCompletedToBottom owns them). */
function isNonRecyclableSource(s: RecycleState): boolean {
  return s === 'checked' || s === 'cancelled' || s === 'implied' || s === 'empty'
}

/**
 * Finds the insertion target for recycling `[rangeFirst..rangeLast]` — walks
 * forward past each contiguous same-indent, same-state sibling (skipping that
 * sibling's full subtree, mirroring `findMoveDownTarget`'s block expansion).
 * Stops at the first sibling with a different state, different indent, empty,
 * or end-of-document. Returns null when nothing to leapfrog.
 *
 * Caller must have validated that the source range itself is eligible (no
 * checked / empty source, no mixed-state top-level lines). See `getRecycleTarget`.
 */
export function findRecycleTarget(
  lines: LineState[],
  rangeFirst: number,
  rangeLast: number,
): number | null {
  if (rangeFirst < 0 || rangeLast >= lines.length || rangeFirst > rangeLast) return null
  const sourceIndent = IU.getIndentLevel(lines, rangeFirst)
  const sourceState = lineRecycleState(lines[rangeFirst]!.text)
  if (isNonRecyclableSource(sourceState)) return null

  let target = rangeLast + 1
  while (target < lines.length) {
    const indent = IU.getIndentLevel(lines, target)
    if (indent !== sourceIndent) break
    const state = lineRecycleState(lines[target]!.text)
    if (state !== sourceState) break
    // Eligible sibling — leapfrog its full subtree.
    target++
    while (target < lines.length && IU.getIndentLevel(lines, target) > sourceIndent) {
      target++
    }
  }

  if (target === rangeLast + 1) return null
  return target
}

export interface RecyclePlan {
  rangeFirst: number
  rangeLast: number
  target: number
}

/**
 * Validates the current focus/selection and returns the recycle plan (source
 * range + insertion target), or null when recycle should be disabled. Single
 * source of truth for both enablement (`getRecycleState`) and execution
 * (`recycle`) — returning the range avoids the controller having to recompute
 * it before calling `moveLinesInternal`.
 *
 * Rules:
 * - No selection: act on the focused line's logical block.
 * - With selection: must not orphan children (`wouldOrphanChildren`), and
 *   every top-level line in the range (at the source indent) must share the
 *   same state — mixed states / checked top-levels disable.
 * - Source must not be checked or empty.
 * - At least one eligible sibling must follow (handled by `findRecycleTarget`).
 */
export function getRecyclePlan(
  lines: LineState[],
  hasSel: boolean,
  selection: EditorSelection,
  focusedLineIndex: number,
): RecyclePlan | null {
  let rangeFirst: number, rangeLast: number
  if (hasSel) {
    ;[rangeFirst, rangeLast] = SC.getSelectedLineRange(lines, selection, focusedLineIndex)
    if (wouldOrphanChildren(lines, hasSel, selection, focusedLineIndex)) return null
  } else {
    ;[rangeFirst, rangeLast] = IU.getLogicalBlock(lines, focusedLineIndex)
  }
  if (rangeFirst < 0 || rangeLast >= lines.length) return null

  const sourceIndent = IU.getIndentLevel(lines, rangeFirst)
  const sourceState = lineRecycleState(lines[rangeFirst]!.text)
  if (isNonRecyclableSource(sourceState)) return null

  // Every top-level line in the range must match the source state.
  for (let i = rangeFirst; i <= rangeLast; i++) {
    if (IU.getIndentLevel(lines, i) !== sourceIndent) continue
    if (lineRecycleState(lines[i]!.text) !== sourceState) return null
  }

  const target = findRecycleTarget(lines, rangeFirst, rangeLast)
  if (target == null) return null
  return { rangeFirst, rangeLast, target }
}
