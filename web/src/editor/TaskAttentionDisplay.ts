import { AttentionLevel } from '@/data/AttentionLevel'
import { taskProminence, taskBand, VisibilityBand, type TaskAttention } from '@/dsl/taskAttention'
import { computeDisplayItemsFromHidden, type DisplayItem } from './CompletedLineUtils'

export interface AttentionDisplay {
  effectiveHidden: Set<number>
  fadedIndices: Set<number>
  displayItems: DisplayItem[]
}

/** Apply scheduled visibility after completed/hopper filtering, preserving their placeholders. */
export function applyTaskAttention(
  base: AttentionDisplay, texts: string[], configs: TaskAttention[], nowMs: number, revealed: Set<number>, isHopper = false, showFuture = true, showHidden = true, showActive = true,
): AttentionDisplay & { scheduledHidden: Set<number>; futureHidden: Set<number>; revealedScheduled: Set<number> } {
  const hidden = new Set(base.effectiveHidden)
  const faded = new Set(base.fadedIndices)
  const scheduled = new Set<number>()
  const active = new Set<number>()
  const future = new Set<number>()
  const revealedScheduled = new Set<number>()
  let revealedDepth: number | null = null
  let hiddenDepth: number | null = null
  let completedRevealDepth: number | null = null
  let dimDepth: number | null = null
  let hiddenBand = VisibilityBand.Hidden
  texts.forEach((text, i) => {
    const depth = text.length - text.replace(/^\t+/, '').length
    if (hiddenDepth != null && depth <= hiddenDepth) hiddenDepth = null
    if (revealedDepth != null && depth <= revealedDepth) revealedDepth = null
    if (completedRevealDepth != null && depth <= completedRevealDepth) completedRevealDepth = null
    if (!isHopper && i > 0 && base.effectiveHidden.has(i) && revealed.has(i)) completedRevealDepth = depth
    if (completedRevealDepth != null) { hidden.delete(i); faded.add(i); revealedScheduled.add(i) }
    const level = taskProminence(configs[i]!, nowMs)
    const band = taskBand(configs[i]!, nowMs)
    if (dimDepth != null && depth <= dimDepth) dimDepth = null
    if (i > 0 && band === VisibilityBand.Hidden && dimDepth == null) dimDepth = depth
    if (dimDepth != null) faded.add(i)
    const collapsed = band === VisibilityBand.Future ? !showFuture : (band === VisibilityBand.Hidden && !showHidden) || (band === VisibilityBand.Active && !showActive)
    if (i > 0 && (hiddenDepth != null || collapsed)) {
      if (hiddenDepth == null) { hiddenDepth = depth; hiddenBand = band }
      if (hiddenBand === VisibilityBand.Future) future.add(i)
      if (hiddenBand === VisibilityBand.Active) active.add(i)
      if (revealed.has(i) && revealedDepth == null) revealedDepth = depth
      if (revealedDepth != null) { faded.add(i); revealedScheduled.add(i) }
      else if (!base.effectiveHidden.has(i)) { scheduled.add(i); hidden.add(i) }
    }
    if (level === AttentionLevel.Dimmed || band === VisibilityBand.Hidden) faded.add(i)
  })
  // Completed groups and deferred groups have distinct reveal behavior.
  const items = isHopper
    ? [...computeDisplayItemsFromHidden(texts, hidden, scheduled, future, active).filter(item => item.type === 'visible' || item.scheduled),
        ...base.displayItems.filter(item => item.type === 'placeholder')]
    : computeDisplayItemsFromHidden(texts, hidden, scheduled, future, active)
  return { effectiveHidden: hidden, fadedIndices: faded, displayItems: items, scheduledHidden: scheduled, futureHidden: future, revealedScheduled }
}
