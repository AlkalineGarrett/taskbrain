import { bandAncestors, bandAncestorsById } from '@/editor/BandCollapse'
import { CompletedPlaceholderRow } from './CompletedPlaceholderRow'
import type { EditorController } from '@/editor/EditorController'
import { occurrenceViewText } from '@/editor/OccurrenceView'
import { ViewDirectiveRenderer } from './ViewDirectiveRenderer'

/** Implicit history-backed views: the host editor contains only real document lines. */
export function OccurrenceViews({ controller, endIndex, combinedSummary }: {
  controller: EditorController; endIndex: number; combinedSummary: number | null
}) {
  const candidates = controller.state.occurrenceSlots.get(endIndex) ?? []
  // Nearly every line has no occurrences: skip the whole-note work below for those.
  if (candidates.length === 0) return null
  const depths = controller.state.tabDepthsFromStructure()
  const idToIndex = new Map<string, number>()
  controller.state.lines.forEach((l, i) => { if (!idToIndex.has(l.effectiveId)) idToIndex.set(l.effectiveId, i) })
  const groups = new Map<number, string[]>()
  for (const id of candidates) {
    const depth = depths[idToIndex.get(id) ?? -1] ?? 0
    groups.set(depth, [...(groups.get(depth) ?? []), id])
  }
  return <>{[...groups].sort(([a], [b]) => b - a).map(([depth, ids]) => <OccurrenceGroup key={depth}
    controller={controller} candidates={ids} depth={depth}
    combinedSummary={combinedSummary === depth} />)}</>
}

function OccurrenceGroup({ controller, candidates, depth, combinedSummary }: {
  controller: EditorController; candidates: string[]; depth: number; combinedSummary: boolean
}) {
  const entries = candidates.flatMap(id => controller.state.occurrenceEntries.get(id) ?? [])
  const index = controller.state.lines.findIndex(line => line.effectiveId === candidates[0])
  const state = controller.state
  const byId = bandAncestorsById(state.lines)
  const parent = bandAncestors(state.lines, index, state.parentId, state.displayAncestors, byId)[0]
  const sharedHeader = [...state.bandHeaders].some(([i, header]) => header.band === 'completed' && bandAncestors(state.lines, i, state.parentId, state.displayAncestors, byId)[0] === parent)
  const collapsed = controller.state.isBandCollapsed(index, 'completed')
  if (!entries.length) return null
  const toggle = () => controller.state.setBandCollapsed(index, !collapsed, 'completed')
  if (collapsed) return combinedSummary ? null : <CompletedPlaceholderRow
    count={entries.length} scheduled={false} onToggle={toggle} indentLevel={depth} isSelected={false} branchIdText=""
    onGutterDragStart={() => {}} onGutterDragUpdate={() => {}} />
  return <>
    {entries.filter(entry => candidates.includes(entry.branchId)).map(entry => {
      const line = byId.get(entry.branchId)
      if (!line) return null
      const checked = !controller.state.occurrenceReversals.has(entry.branchId)
      return <ViewDirectiveRenderer key={entry.branchId} occurrence={{
        onCollapse: !sharedHeader && entry === entries[0] ? toggle : undefined,
        hostNoteId: controller.state.parentId, branchId: entry.branchId, indentLevel: depth, text: occurrenceViewText(line.text, entry, checked), checked,
        onCheckedChange: next => {
          if (next) controller.state.occurrenceReversals.delete(entry.branchId)
          else controller.state.occurrenceReversals.set(entry.branchId, entry)
          controller.state.notifyChange()
        },
      }} />
    })}
  </>
}
