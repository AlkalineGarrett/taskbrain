import type { LineState } from './LineState'
import { structuralIndentLevels } from './deriveParentBranchIds'

/**
 * Indent level from leading tabs in a raw text string. Retained for external
 * tab-bearing text (clipboard import, `saveNoteFromText`) — NOT for editor line
 * depth, which is now structural (see `getIndentLevel`).
 */
export function getIndentLevelFromText(text: string): number {
  if (text.length === 0) return 0
  let count = 0
  while (count < text.length && text[count] === '\t') count++
  return count
}

/**
 * Outline indent level of an editor line, from its structural `parentBranchId`
 * chain (post-flip — tabs no longer live in `text`). Root and top-level are 0.
 */
export function getIndentLevel(lines: LineState[], lineIndex: number): number {
  if (lineIndex < 0 || lineIndex >= lines.length) return 0
  return structuralIndentLevels(lines)[lineIndex] ?? 0
}

export function getLogicalBlock(lines: LineState[], startIndex: number): [number, number] {
  if (startIndex < 0 || startIndex >= lines.length) return [startIndex, startIndex]
  const startIndent = getIndentLevel(lines, startIndex)
  let endIndex = startIndex
  for (let i = startIndex + 1; i < lines.length; i++) {
    if (getIndentLevel(lines, i) <= startIndent) break
    endIndex = i
  }
  return [startIndex, endIndex]
}
