import type { LineHistoryEntry } from '@/data/LineHistoryRepository'
import { removeDirective, setTemporalDirective } from '@/dsl/recurrenceBookkeeping'
import { addPrefix, CHECKBOX_CHECKED, CHECKBOX_UNCHECKED } from './LinePrefixes'

/** A history projection reads current prose, substituting only occurrence timestamps and glyph. */
export function occurrenceViewText(currentText: string, entry: LineHistoryEntry, checked = true): string {
  let text = removeDirective(removeDirective(currentText, 'due'), 'resolved_at')
  if (entry.due) text = setTemporalDirective(text, 'due', entry.due.replace('T', ' '))
  if (entry.resolvedAt) text = setTemporalDirective(text, 'resolved_at', entry.resolvedAt.replace('T', ' '))
  return addPrefix(text, checked ? (entry.glyph ? entry.glyph + ' ' : CHECKBOX_CHECKED) : CHECKBOX_UNCHECKED)
}

/** Projection slots live at the end of their sibling group, outside the host's editable lines. */
export function occurrenceViewEnd(texts: string[], index: number): number {
  const depth = texts[index]!.match(/^	*/u)![0].length
  let end = index
  while (end + 1 < texts.length && texts[end + 1]!.trim().length > 0 && texts[end + 1]!.match(/^	*/u)![0].length >= depth) end++
  return end
}
