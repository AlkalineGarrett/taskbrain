import { AttentionLevel } from '@/data/AttentionLevel'
import { taskProminence, taskBand, VisibilityBand, type TaskAttention } from '@/dsl/taskAttention'
import { computeDisplayItemsFromHidden, type DisplayItem } from './CompletedLineUtils'
import { getIndentLevelFromText } from './IndentationUtils'

export interface AttentionDisplay {
  effectiveHidden: Set<number>
  fadedIndices: Set<number>
  displayItems: DisplayItem[]
}

/** Saved placement plus live deadlines and the contextual collapse cascade. */
export function applyTaskAttention(
  base: AttentionDisplay, texts: string[], configs: TaskAttention[], nowMs: number,
  collapse: (index: number, band: VisibilityBand) => boolean = () => false, isHopper = false,
): AttentionDisplay & { scheduledHidden: Set<number>; futureHidden: Set<number> } {
  const hidden = new Set(isHopper ? base.effectiveHidden : [])
  const faded = new Set(base.fadedIndices)
  const scheduled = new Set<number>(), future = new Set<number>()
  const band = new Map<number, 'scheduled' | 'future'>()
  let collapsedDepth: number | null = null, dimDepth: number | null = null
  let collapsedBand = VisibilityBand.Hidden
  texts.forEach((text, i) => {
    const depth = getIndentLevelFromText(text)
    if (collapsedDepth != null && depth <= collapsedDepth) collapsedDepth = null
    if (dimDepth != null && depth <= dimDepth) dimDepth = null
    const lineBand = taskBand(configs[i]!, nowMs)
    if (i > 0 && lineBand === VisibilityBand.Hidden && dimDepth == null) dimDepth = depth
    if (dimDepth != null || taskProminence(configs[i]!, nowMs) === AttentionLevel.Dimmed) faded.add(i)
    if (i > 0 && (collapsedDepth != null || (lineBand !== VisibilityBand.Active && collapse(i, lineBand)))) {
      if (collapsedDepth == null) { collapsedDepth = depth; collapsedBand = lineBand }
      hidden.add(i)
      if (collapsedBand !== VisibilityBand.Completed) { scheduled.add(i); band.set(i, collapsedBand === VisibilityBand.Future ? 'future' : 'scheduled') }
      if (collapsedBand === VisibilityBand.Future) future.add(i)
    }
  })
  const raw = computeDisplayItemsFromHidden(texts, hidden, band)
  const displayItems = isHopper ? [...raw.filter(item => item.type === 'visible' || item.scheduled), ...base.displayItems.filter(item => item.type === 'placeholder')] : raw
  return { effectiveHidden: hidden, fadedIndices: faded, displayItems, scheduledHidden: scheduled, futureHidden: future }
}
