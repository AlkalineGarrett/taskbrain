import type { NoteLine } from '@/data/Note'

/**
 * The constructor now requires pre-resolved structurally-valid lines; this helper produces them with
 * synthetic non-null descendant ids so tests don't depend on the removed null-synth path.
 */
export function linesFromContent(noteId: string, content: string): NoteLine[] {
  return content.split('\n').map((c, i) => ({
    content: c,
    branchId: i === 0 ? noteId : `${noteId}-l${i}`,
  }))
}
