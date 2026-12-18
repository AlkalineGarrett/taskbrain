import { compileTaskAttention, taskBand, VisibilityBand, type TaskAttention } from '@/dsl/taskAttention'
/**
 * Pure functions for computing visibility and sort order of "closed" lines —
 * task lines in a terminal state, i.e. checked OR cancelled (see
 * `data/checkbox` `isClosedLine`). Cancelled lines are treated uniformly with
 * completed ones: hidden together, collapsed together, and sorted to the bottom
 * together.
 *
 * All algorithms work on flat lists of tab-indented line texts.
 * Index 0 is the title line and is never hidden.
 *
 * Keep in sync with Android: CompletedLineUtils.kt
 */

import { getIndentLevelFromText } from './IndentationUtils'
import { structuralIndentLevels } from './deriveParentBranchIds'
import { isClosedLine } from '@/data/checkbox'

/**
 * these algorithms consume tab-indented text (depth = leading tabs), but
 * the editor's `LineState.text` is tab-free (depth lives in `parentBranchId`).
 * Rebuild the tab-indented view from the structural chain at the call boundary,
 * so this shared/mirrored module stays unchanged. The functions return indices
 * (or a permutation) that map straight back to the real lines.
 */
export function toTabIndentedTexts(
  lines: Array<{ text: string; branchIds: string[]; parentBranchId: string | null }>,
): string[] {
  const depths = structuralIndentLevels(lines)
  return lines.map((l, i) => '\t'.repeat(depths[i]!) + l.text)
}

/** Returns true if the line text is a closed task — checked OR cancelled (after
 *  tabs). Delegates to the shared `data/checkbox` `isClosedLine` convention
 *  (single source) so hiding/sorting treat cancelled uniformly with done. */
export function isClosedCheckbox(text: string): boolean {
  return isClosedLine(text)
}

/**
 * Computes which line indices should be hidden when showCompleted is false.
 * A checked line and its entire subtree (logical block) are hidden.
 * Index 0 (title line) is never hidden.
 */
export function computeHiddenIndices(lines: string[], showCompleted: boolean): Set<number> {
  if (showCompleted) return new Set()
  const hidden = new Set<number>()
  for (let i = 1; i < lines.length; i++) {
    if (hidden.has(i)) continue
    if (isClosedCheckbox(lines[i]!)) {
      const [start, end] = getLogicalBlockFromTexts(lines, i)
      for (let j = start; j <= end; j++) hidden.add(j)
    }
  }
  return hidden
}

// ── Display items ────────────────────────────────────────────────────

export interface VisibleLine {
  type: 'visible'
  realIndex: number
}

export interface CompletedPlaceholder {
  scheduled?: boolean
  future?: boolean
  type: 'placeholder'
  count: number
  indentLevel: number
  /** First real line index in the hidden block */
  startIndex: number
  /** Last real line index in the hidden block (inclusive) */
  endIndex: number
}

export type DisplayItem = VisibleLine | CompletedPlaceholder

/**
 * Computes display items from lines: either visible lines or placeholder summaries
 * for contiguous hidden blocks.
 */
export function computeDisplayItems(lines: string[], showCompleted: boolean): DisplayItem[] {
  if (showCompleted) return lines.map((_, i) => ({ type: 'visible', realIndex: i }))
  return computeDisplayItemsFromHidden(lines, computeHiddenIndices(lines, false))
}

/**
 * Computes display items from a pre-computed hidden set.
 * Useful when the caller needs to modify the hidden set (e.g. excluding recently-checked lines).
 */
export function computeDisplayItemsFromHidden(lines: string[], hidden: Set<number>, band: Map<number, 'scheduled' | 'future'> = new Map()): DisplayItem[] {
  if (hidden.size === 0) return lines.map((_, i) => ({ type: 'visible', realIndex: i }))
  const result: DisplayItem[] = []
  let i = 0
  while (i < lines.length) {
    if (!hidden.has(i)) {
      result.push({ type: 'visible', realIndex: i })
      i++
    } else {
      // A contiguous hidden run can span multiple sibling groups at different
      // indents — e.g. a bullet's completed children (indent 1) immediately
      // followed by the root's completed children (indent 0), with nothing
      // visible between them. Emit a separate placeholder each time the indent
      // drops below the current group's indent, so each sibling group gets its
      // own "(N completed)" summary at its own indent. Deeper lines are subsumed
      // into the current group (they're the collapsed subtrees of its items).
      while (i < lines.length && hidden.has(i)) {
        const startIndex = i
        const startBand = band.get(startIndex)
        const placeholderIndent = getIndentLevelFromText(lines[i]!)
        let count = 0
        while (
          i < lines.length &&
          hidden.has(i) &&
          band.get(i) === startBand &&
          getIndentLevelFromText(lines[i]!) >= placeholderIndent
        ) {
          if (getIndentLevelFromText(lines[i]!) === placeholderIndent) count++
          i++
        }
        result.push({ type: 'placeholder', count, indentLevel: placeholderIndent, startIndex, endIndex: i - 1, ...(startBand !== undefined ? { scheduled: true } : {}), ...(startBand === 'future' ? { future: true } : {}) })
      }
    }
  }
  return result
}

/**
 * Hopper display: the visible lines in document order, then a SINGLE trailing
 * "(N more)" placeholder for ALL hidden lines.
 *
 * Unlike the completed-collapse `computeDisplayItemsFromHidden`, a hopper must
 * NOT fragment into per-run placeholders. A hopper's hidden set is interspersed
 * with the visible next-N in document order (a checked sibling sitting between
 * two visible items before auto-move-on-save relocates it, completed items, the
 * beyond-N tail), so per-run placeholders produce confusing mid-list "(N more)"
 * rows that shift as the backing note re-derives/reorders. Consolidating to one
 * trailing summary decouples the hopper layout from that document-order churn.
 *
 * `count` is the number of hidden TOP-LEVEL items (lines at the shallowest
 * hidden indent); their deeper hidden descendants are subsumed, matching the
 * per-run count semantics.
 */
export function computeDisplayItemsForHopper(lines: string[], hidden: Set<number>): DisplayItem[] {
  const visible: DisplayItem[] = []
  const hiddenIdx: number[] = []
  for (let i = 0; i < lines.length; i++) {
    if (hidden.has(i)) hiddenIdx.push(i)
    else visible.push({ type: 'visible', realIndex: i })
  }
  if (hiddenIdx.length === 0) return visible
  const indents = hiddenIdx.map((i) => getIndentLevelFromText(lines[i]!))
  const minIndent = Math.min(...indents)
  const count = indents.filter((d) => d === minIndent).length
  return [
    ...visible,
    { type: 'placeholder', count, indentLevel: minIndent, startIndex: hiddenIdx[0]!, endIndex: hiddenIdx[hiddenIdx.length - 1]! },
  ]
}

// ── Sort completed to bottom ─────────────────────────────────────────

interface TreeNode {
  text: string
  originalIndex: number
  children: TreeNode[]
}

/**
 * Partitions sibling subtrees into FUTURE, ACTIVE, HIDDEN, and COMPLETED recursively.
 * Empty lines act as barriers; no band crosses them.
 * Index 0 (title) is never moved.
 */
export function sortCompletedToBottom(lineTexts: string[]): string[] {
  if (lineTexts.length <= 1) return lineTexts
  const roots = parseForest(lineTexts.slice(1))
  const sorted = partitionNodes(roots, Date.now(), Intl.DateTimeFormat().resolvedOptions().timeZone)
  return [lineTexts[0]!, ...flatten(sorted)]
}

/**
 * Returns the four-band index permutation, with future anchors sorted descending.
 * `result[i]` is the original line index that should appear at position `i` after sorting.
 */
export function sortCompletedToBottomIndexed(lineTexts: string[], nowMs = Date.now(), zoneId = Intl.DateTimeFormat().resolvedOptions().timeZone, configs?: TaskAttention[]): number[] {
  if (lineTexts.length <= 1) return lineTexts.map((_, i) => i)
  const roots = parseForest(lineTexts.slice(1))
  const sorted = partitionNodes(roots, nowMs, zoneId, configs)
  return [0, ...flattenIndices(sorted)]
}

/**
 * True when two tab-indented line lists hold the same lines once each is put in band display
 * order. The live band partition reorders a session for display without changing content, so
 * external-change syncs compare in this form; a reorder within a band, an edit, or a depth
 * change still differs.
 */
export function sameInBandOrder(a: string[], b: string[], nowMs = Date.now(), zoneId = Intl.DateTimeFormat().resolvedOptions().timeZone): boolean {
  if (a.length !== b.length) return false
  const pa = sortCompletedToBottomIndexed(a, nowMs, zoneId)
  const pb = sortCompletedToBottomIndexed(b, nowMs, zoneId)
  return pa.every((index, i) => a[index] === b[pb[i]!])
}

function parseForest(lines: string[]): TreeNode[] {
  const roots: TreeNode[] = []
  const stack: { depth: number; node: TreeNode }[] = []

  for (let index = 0; index < lines.length; index++) {
    const line = lines[index]!
    const depth = getIndentLevelFromText(line)
    const node: TreeNode = { text: line, originalIndex: index + 1, children: [] }

    while (stack.length > 0 && stack[stack.length - 1]!.depth >= depth) {
      stack.pop()
    }

    if (stack.length === 0) {
      roots.push(node)
    } else {
      stack[stack.length - 1]!.node.children.push(node)
    }

    // Only push non-empty lines onto the stack (empty lines can't have children)
    if (line.replace(/^\t+/, '') !== '') {
      stack.push({ depth, node })
    }
  }
  return roots
}

function isSpacer(node: TreeNode): boolean {
  return node.text.replace(/^\t+/, '') === ''
}

function partitionNodes(nodes: TreeNode[], nowMs: number, zoneId: string, configs?: TaskAttention[]): TreeNode[] {
  const sections: TreeNode[][] = []
  let currentSection: TreeNode[] = []

  for (const node of nodes) {
    if (isSpacer(node)) {
      if (currentSection.length > 0) {
        sections.push(currentSection)
        currentSection = []
      }
      sections.push([node])
    } else {
      currentSection.push(node)
    }
  }
  if (currentSection.length > 0) {
    sections.push(currentSection)
  }

  const result: TreeNode[] = []
  for (const section of sections) {
    if (section.length === 1 && isSpacer(section[0]!)) {
      result.push(section[0]!)
    } else {
      const recursed = section.map((node) => ({
        text: node.text,
        originalIndex: node.originalIndex,
        children: partitionNodes(node.children, nowMs, zoneId, configs),
      }))
      const classified = recursed.map(node => {
        const config = configs?.[node.originalIndex] ?? compileTaskAttention(node.text, zoneId)
        return { node, band: taskBand(config, nowMs), time: config.anchorMs || config.startMs || 0 }
      })
      classified.sort((a, b) => a.band - b.band
        || (a.band === VisibilityBand.Future ? b.time - a.time : 0))
      result.push(...classified.map(item => item.node))
    }
  }
  return result
}

function flatten(nodes: TreeNode[]): string[] {
  const result: string[] = []
  for (const node of nodes) {
    result.push(node.text)
    result.push(...flatten(node.children))
  }
  return result
}

function flattenIndices(nodes: TreeNode[]): number[] {
  const result: number[] = []
  for (const node of nodes) {
    result.push(node.originalIndex)
    result.push(...flattenIndices(node.children))
  }
  return result
}

// ── Visibility modifiers ────────────────────────────────────────────

/**
 * Computes the effective hidden set by excluding recently-checked lines
 * (and their subtrees) so they remain visible at reduced opacity.
 */
export function computeEffectiveHidden(
  hiddenIndices: Set<number>,
  recentlyChecked: Set<number>,
  lines: string[],
): Set<number> {
  if (recentlyChecked.size === 0) return hiddenIndices
  const result = new Set(hiddenIndices)
  for (const idx of recentlyChecked) {
    const [start, end] = getLogicalBlockFromTexts(lines, idx)
    for (let j = start; j <= end; j++) result.delete(j)
  }
  return result
}

/**
 * Computes which lines should render at reduced opacity: recently-checked lines
 * that would be hidden if not for the recently-checked exclusion.
 */
export function computeFadedIndices(
  hiddenIndices: Set<number>,
  recentlyChecked: Set<number>,
  lines: string[],
): Set<number> {
  if (recentlyChecked.size === 0) return new Set()
  const result = new Set<number>()
  for (const idx of recentlyChecked) {
    if (!hiddenIndices.has(idx)) continue
    const [start, end] = getLogicalBlockFromTexts(lines, idx)
    for (let j = start; j <= end; j++) result.add(j)
  }
  return result
}

/**
 * The complete "what to render when completed lines are collapsed" computation,
 * single-sourced so the main editor (`useCompletedLineDisplay`) and the embedded
 * editor (`ViewDirectiveRenderer`) render identically. Given the raw hidden set,
 * the recently-checked set, and the tab-indented line texts, it keeps just-checked
 * lines visible-but-faded until save and produces the collapsed display items.
 *
 * Hopper mode freezes its own window (a just-checked line is still in the visible
 * set until save), so it needs no recently-checked overlay — pass `isHopper` and
 * the raw hidden set is used verbatim with no faded lines.
 */
export function computeCompletedDisplay(
  rawHidden: Set<number>,
  recentlyChecked: Set<number>,
  lineTexts: string[],
  isHopper: boolean,
): { effectiveHidden: Set<number>; fadedIndices: Set<number>; displayItems: DisplayItem[] } {
  if (isHopper) {
    return {
      effectiveHidden: rawHidden,
      fadedIndices: new Set<number>(),
      displayItems: computeDisplayItemsForHopper(lineTexts, rawHidden),
    }
  }
  const effectiveHidden = computeEffectiveHidden(rawHidden, recentlyChecked, lineTexts)
  const fadedIndices = computeFadedIndices(rawHidden, recentlyChecked, lineTexts)
  const displayItems = computeDisplayItemsFromHidden(lineTexts, effectiveHidden)
  return { effectiveHidden, fadedIndices, displayItems }
}

/**
 * Row opacity for a rendered editor line, shared by the main editor and the
 * embedded (view-directive) editor so both dim identically:
 * - a recently-checked line kept visible until save renders at 0.4 (faded), and
 * - an already-closed (checked/cancelled) line that's still shown renders at 0.55.
 * Returns undefined for a normal line (no inline style).
 */
export function rowOpacityStyle(
  faded: boolean,
  lineText: string | undefined,
): { opacity: number } | undefined {
  if (faded) return { opacity: 0.4 }
  if (lineText != null && isClosedLine(lineText)) return { opacity: 0.55 }
  return undefined
}

/**
 * How dim a row's gutter box looks: as dim as the row itself. Faded and closed rows by their
 * opacity (rowOpacityStyle); future rows, greyed by text colour rather than opacity, too.
 * Android: CompletedLineUtils.gutterAlpha.
 */
export function rowGutterOpacity(faded: boolean, lineText: string | undefined, future: boolean): number {
  const opacity = rowOpacityStyle(faded, lineText)?.opacity ?? 1
  return future ? Math.min(opacity, 0.55) : opacity
}

// ── Focus helpers ────────────────────────────────────────────────────

/**
 * Returns the nearest visible (non-hidden) line index, preferring lines above.
 */
export function nearestVisibleLine(
  lines: string[],
  focusedIndex: number,
  hiddenSet: Set<number>,
): number {
  if (!hiddenSet.has(focusedIndex)) return focusedIndex
  for (let i = focusedIndex; i >= 0; i--) {
    if (!hiddenSet.has(i)) return i
  }
  for (let i = focusedIndex; i < lines.length; i++) {
    if (!hiddenSet.has(i)) return i
  }
  return 0
}

// ── Private helpers ──────────────────────────────────────────────────

export function getLogicalBlockFromTexts(lines: string[], startIndex: number): [number, number] {
  if (startIndex < 0 || startIndex >= lines.length) return [startIndex, startIndex]
  const startIndent = getIndentLevelFromText(lines[startIndex]!)
  let endIndex = startIndex
  for (let i = startIndex + 1; i < lines.length; i++) {
    if (getIndentLevelFromText(lines[i]!) <= startIndent) break
    endIndex = i
  }
  return [startIndex, endIndex]
}
