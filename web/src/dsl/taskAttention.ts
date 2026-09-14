import { LocalDate, LocalDateTime, ZoneId } from '@js-joda/core'
import '@js-joda/timezone'
import { AttentionLevel, attentionLevelFromSerialized } from '@/data/AttentionLevel'
import { CLOSED_GLYPHS } from '@/data/checkbox'
import { prominenceAt, type Stage } from '@/data/AttentionSchedule'
import { extractTaskConfig } from './taskConfig'
import type { DslValue } from './runtime/DslValue'

/** Parsed once per text/zone change; clock ticks only evaluate the resulting primitives. */
export interface TaskAttention {
  anchorMs: number
  startMs: number | null
  override: AttentionLevel | null
  stages: Stage[]
  resolved: boolean
  recurring: boolean
}

export function compileTaskAttention(text: string, zoneId: string): TaskAttention {
  const config = extractTaskConfig(text)
  const zone = ZoneId.of(zoneId)
  const temporal = (value: DslValue | null) => {
    if (value?.kind === 'DateVal') return LocalDate.parse(value.value).atStartOfDay(zone)
    if (value?.kind === 'DateTimeVal') return LocalDateTime.parse(value.value).atZone(zone)
    return null
  }
  const due = temporal(config.attrs.due)
  const start = config.attrs.start
  // Calendar days retain local wall-clock time across DST; hours remain elapsed time.
  const startTime = start?.kind === 'DayTimeOffsetVal'
    ? due?.plusDays(start.days).plusNanos(start.timeMs * 1_000_000) ?? null
    : temporal(start)
  const override = config.attrs.prominence?.kind === 'StringVal'
    ? attentionLevelFromSerialized(config.attrs.prominence.value) ?? null : null
  const anchorMs = due?.toInstant().toEpochMilli() ?? 0
  // Compile every reveal point into the same curve boundary. Device stages remain unchanged.
  const stages = due ? config.stages : []
  if (due && !start && stages.length === 0 && !config.hasEscalation) {
    stages.push({ level: AttentionLevel.Normal, offsetMs: due.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli() - anchorMs })
  }
  const revealMs = startTime?.toInstant().toEpochMilli()
    ?? (stages.length ? Math.min(...stages.map(stage => anchorMs + stage.offsetMs)) : null)
  const reactivated = temporal(config.attrs.reactivatedAt ?? null)
  return {
    anchorMs,
    startMs: reactivated?.toInstant().toEpochMilli() ?? revealMs,
    override: reactivated ? AttentionLevel.Normal : override,
    stages,
    recurring: config.recurrence.kind !== 'none',
    resolved: CLOSED_GLYPHS.has(config.glyph ?? ''),
  }
}

export function taskProminence(config: TaskAttention, nowMs: number): AttentionLevel {
  return prominenceAt(nowMs, config.anchorMs, config.stages, config.startMs, config.resolved, config.override)
}

/** Document-order bands; a pending completion is held in its saved band by the display layer. */
export enum VisibilityBand { Future, Active, Hidden, Completed }

export function taskBand(config: TaskAttention, nowMs: number): VisibilityBand {
  if (config.resolved && !config.recurring) return VisibilityBand.Completed
  if (config.startMs != null && nowMs < config.startMs) return VisibilityBand.Future
  return taskProminence(config, nowMs) === AttentionLevel.Hidden ? VisibilityBand.Hidden : VisibilityBand.Active
}

/** Render-only marker; never becomes part of the editable prefix or persisted text. */
export function taskMarker(config: TaskAttention, nowMs: number): string {
  return config.recurring ? '↺' : taskBand(config, nowMs) === VisibilityBand.Future ? '⧖' : ''
}
