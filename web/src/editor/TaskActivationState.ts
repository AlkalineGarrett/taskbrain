import { sortCompletedToBottomIndexed } from './CompletedLineUtils'
import { compileTaskAttention } from '@/dsl/taskAttention'
import { taskBand, VisibilityBand, type TaskAttention } from '@/dsl/taskAttention'

/** Local, identity-based arrival highlights; edits and save-time moves do not trigger them. */
export class TaskActivationState {
  private previous = new Map<string, { start: number | null; band: VisibilityBand }>()
  private until = new Map<string, number>()
  observe(ids: string[], configs: TaskAttention[], now: number, savedAt: number | null = null): Set<string> {
    const live = new Set(ids)
    for (const id of this.previous.keys()) if (!live.has(id)) this.previous.delete(id)
    ids.forEach((id, i) => {
      const config = configs[i]!
      const band = taskBand(config, now)
      const before = this.previous.get(id)
      if (band === VisibilityBand.Active && ((before?.band === VisibilityBand.Future && before.start === config.startMs)
        || (!before && savedAt != null && config.startMs != null && savedAt < config.startMs && config.startMs <= now))) {
        this.until.set(id, now + 5000)
      }
      this.previous.set(id, { start: config.startMs, band })
    })
    for (const [id, at] of this.until) if (at <= now || !live.has(id)) this.until.delete(id)
    return new Set(this.until.keys())
  }
}

/** Saved band membership freezes user changes until save; only clock arrivals rearrange the live editor. */
export class TaskBandOrderState {
  private saved = new Map<string, TaskAttention>()
  private bands = new Map<string, VisibilityBand>()
  private version: number | null = null
  observe(ids: string[], texts: string[], now: number, zone: string, saveVersion: number, initialConfigs?: TaskAttention[]): number[] | null {
    const fresh = this.version !== saveVersion
    if (fresh) {
      this.saved = new Map(ids.map((id, i) => [id, initialConfigs?.[i] ?? compileTaskAttention(texts[i]!, zone)]))
      this.version = saveVersion
    }
    const configs = ids.map(id => this.saved.get(id) ?? compileTaskAttention('', zone))
    const current = new Map(ids.map((id, i) => [id, taskBand(configs[i]!, now)]))
    const arrival = ids.some(id => this.bands.get(id) === VisibilityBand.Future && current.get(id) === VisibilityBand.Active)
    this.bands = current
    return fresh || arrival ? sortCompletedToBottomIndexed(texts, now, zone, configs) : null
  }
}
