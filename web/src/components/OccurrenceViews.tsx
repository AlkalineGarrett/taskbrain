import { useEffect, useState } from 'react'
import { CompletedPlaceholderRow } from './CompletedPlaceholderRow'
import type { EditorController } from '@/editor/EditorController'
import { occurrenceViewText } from '@/editor/OccurrenceView'
import { ViewDirectiveRenderer } from './ViewDirectiveRenderer'

/** Implicit history-backed views: the host editor contains only real document lines. */
export function OccurrenceViews({ controller, endIndex, shown, combinedSummary, temporarilyShown }: {
  controller: EditorController; endIndex: number; shown: boolean; combinedSummary: number | null; temporarilyShown: number | null
}) {
  const candidates = controller.state.occurrenceSlots.get(endIndex) ?? []
  const depths = controller.state.tabDepthsFromStructure()
  const groups = new Map<number, string[]>()
  for (const id of candidates) {
    const depth = depths[controller.state.lines.findIndex(l => l.effectiveId === id)] ?? 0
    groups.set(depth, [...(groups.get(depth) ?? []), id])
  }
  return <>{[...groups].sort(([a], [b]) => b - a).map(([depth, ids]) => <OccurrenceGroup key={depth}
    controller={controller} candidates={ids} depth={depth} shown={shown}
    combinedSummary={combinedSummary === depth} temporarilyShown={temporarilyShown === depth} />)}</>
}

function OccurrenceGroup({ controller, candidates, depth, shown, combinedSummary, temporarilyShown }: {
  controller: EditorController; candidates: string[]; depth: number; shown: boolean; combinedSummary: boolean; temporarilyShown: boolean
}) {
  const entries = candidates.flatMap(id => controller.state.occurrenceEntries.get(id) ?? [])
  const [revealed, setRevealed] = useState(false)
  useEffect(() => setRevealed(false), [controller.state.attentionSaveVersion])
  if (!shown && !revealed && !temporarilyShown) return combinedSummary || !entries.length ? null : <CompletedPlaceholderRow
    count={entries.length} scheduled={false} onReveal={() => setRevealed(true)} indentLevel={depth} isSelected={false} branchIdText=""
    onGutterDragStart={() => {}} onGutterDragUpdate={() => {}} />
  return <>
    {!shown && revealed && <div style={{ gridColumn: 'content', paddingLeft: `calc(${0.25 + depth * 0.6}rem + var(--embedded-content-inset, 0px))` }}><button type="button" onClick={() => setRevealed(false)}>Hide</button></div>}
    {entries.filter(entry => candidates.includes(entry.branchId)).map(entry => {
      const line = controller.state.lines.find(l => l.effectiveId === entry.branchId)
      if (!line) return null
      const checked = !controller.state.occurrenceReversals.has(entry.branchId)
      return <ViewDirectiveRenderer key={entry.branchId} occurrence={{
        branchId: entry.branchId, indentLevel: depth, text: occurrenceViewText(line.text, entry, checked), checked,
        onCheckedChange: next => {
          if (next) controller.state.occurrenceReversals.delete(entry.branchId)
          else controller.state.occurrenceReversals.set(entry.branchId, entry)
          controller.state.notifyChange()
        },
      }} />
    })}
  </>
}
