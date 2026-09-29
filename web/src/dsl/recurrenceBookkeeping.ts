import { DateTimeFormatter, Instant, LocalDate, LocalDateTime, ZoneId } from '@js-joda/core'
import '@js-joda/timezone'
import { CLOSED_GLYPHS } from '../data/checkbox'
import { extractTaskConfig } from './taskConfig'
import { findDirectives } from './directives/DirectiveFinder'
import { nextOccurrence } from '../data/RecurrenceEngine'
import type { DateTimeVal, DateVal } from './runtime/DslValue'

/**
 * Pure text transforms for recurring-task bookkeeping.
 * They operate on a single task line's text — no editor state, no I/O — so they are shared
 * by the save-time completion stamp (`stampResolvedAt`, via `EditorController.prepareForSave`)
 * and the save transform that advances a finished occurrence to its next `.due`.
 *
 * Co-located with `taskConfig` (which they build on) in the `dsl` layer: this is
 * directive-text manipulation, and the editor depends on `dsl`.
 * Mirrors Android `app/.../dsl/RecurrenceBookkeeping.kt`.
 */

/** The zone-less wall-clock format `parse_datetime` round-trips (`"YYYY-MM-DD HH:mm:ss"`). */
const WALL_CLOCK = DateTimeFormatter.ofPattern('yyyy-MM-dd HH:mm:ss')

/** epoch ms → the local wall-clock string in `zoneId` that `parse_datetime` accepts verbatim. */
export function wallClock(nowMs: number, zoneId: string): string {
  return LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), ZoneId.of(zoneId)).format(WALL_CLOCK)
}

/** Next due anchor for a stamped terminal recurring occurrence, or null if it cannot advance. */
export function nextCompletedOccurrenceAt(lineText: string, zoneId: string): number | null {
  if (!CLOSED_GLYPHS.has(lineText.trimStart().charAt(0))) return null
  const config = extractTaskConfig(lineText)
  if (config.recurrence.kind === 'none') return null
  if (!CLOSED_GLYPHS.has(config.glyph ?? '')) return null
  const resolvedIso = config.attrs.resolvedAt?.kind === 'DateTimeVal' ? config.attrs.resolvedAt.value : null
  const dueIso = config.attrs.due?.kind === 'DateTimeVal' || config.attrs.due?.kind === 'DateVal' ? config.attrs.due.value : null
  if (resolvedIso == null || dueIso == null) return null // stamp guarantees a due + resolved_at
  const dueMs = wallClockToMs(dueIso, zoneId)
  const nextDueMs =
    config.recurrence.kind === 'afterCompletion'
      ? Math.max(dueMs, wallClockToMs(resolvedIso, zoneId)) + config.recurrence.intervalMs
      : nextOccurrence(config.recurrence, dueMs, zoneId)
  return nextDueMs
}

/** Stamp the save-time resolution audit. Any checked task, or a recurring cancelled task, qualifies; recurring tasks also need a due anchor. A standalone `▣` is deliberately excluded — it never gains `resolved_at`, so it never advances on its own (it advances only when its parent advances, via `advanceImpliedDescendant`). Idempotent once resolved_at exists. */
export function stampResolvedAt(lineText: string, nowMs: number, zoneId: string): string | null {
  const config = extractTaskConfig(lineText)
  if (config.glyph !== '☑' && !(config.recurrence.kind !== 'none' && config.glyph === '⊘')) return null
  if (config.attrs.resolvedAt != null) return null
  const stamp = wallClock(nowMs, zoneId)
  // Recurring lines need a {.due} occurrence anchor (insert if missing); a plain completed task
  // just gets the resolved_at audit record.
  const withDue =
    config.recurrence.kind !== 'none' && config.attrs.due == null
      ? setTemporalDirective(lineText, 'due', stamp)
      : lineText
  return setTemporalDirective(withDue, 'resolved_at', stamp)
}

/** Stamp the cancellation audit for a plain cancelled task. Recurring terminal tasks use stampResolvedAt and advance at save. */
export function stampCanceledAt(lineText: string, nowMs: number, zoneId: string): string | null {
  const config = extractTaskConfig(lineText)
  if (config.glyph !== '⊘') return null
  if (config.attrs.canceledAt != null) return null
  return setTemporalDirective(lineText, 'canceled_at', wallClock(nowMs, zoneId))
}

/** Replace an occurrence timestamp directive in place, or append it when absent. */
export function setTemporalDirective(lineText: string, key: string, wallClock: string): string {
  const parser = /^\d{4}-\d{2}-\d{2}$/u.test(wallClock) ? 'parse_date' : 'parse_datetime'
  const directive = `{.${key}: ${parser}("${wallClock}")}`
  const existing = findDirectives(lineText).filter(d => matchesAttr(d.sourceText, key)).at(-1)
  if (existing) {
    return lineText.slice(0, existing.startOffset) + directive + lineText.slice(existing.endOffset)
  }
  return `${lineText} ${directive}`
}

/** True when `sourceText` (a full `{…}`) is the `.<key>` attribute assignment. */
function matchesAttr(sourceText: string, key: string): boolean {
  return new RegExp(`^\\{\\s*\\.${key}\\s*:`).test(sourceText)
}

/** Remove every assignment of an occurrence attribute, including its separator space. */
export function removeDirective(lineText: string, key: string): string {
  const found = findDirectives(lineText).filter(d => matchesAttr(d.sourceText, key))
  for (const directive of found.reverse()) {
    const start = directive.startOffset > 0 && lineText[directive.startOffset - 1] === ' ' ? directive.startOffset - 1 : directive.startOffset
    lineText = lineText.slice(0, start) + lineText.slice(directive.endOffset)
  }
  return lineText
}

/**
 * The advance a finished occurrence makes on save: the reset
 * line text plus the finished occurrence's history record fields (the caller adds the
 * branchId to build a `LineHistoryEntry`).
 */
export interface OccurrenceRollover {
  newLineText: string
  /** The finished occurrence's `.due` instant (epoch ms) — the history anchor. */
  anchorMs: number
  glyph: string
  dueIso: string
  resolvedAtIso: string
}

/** Advance a stamped terminal recurring occurrence at save: preserve its history fields, move due forward, and clear occurrence overrides. No time-arrival guard; opening never calls this transform. */
export function advanceCompletedOccurrence(lineText: string, _nowMs: number, zoneId: string): OccurrenceRollover | null {
  const nextDueMs = nextCompletedOccurrenceAt(lineText, zoneId)
  if (nextDueMs == null) return null
  const config = extractTaskConfig(lineText)
  const dueIso = (config.attrs.due as DateTimeVal | DateVal).value
  const resolvedIso = (config.attrs.resolvedAt as DateTimeVal).value
  const dueMs = wallClockToMs(dueIso, zoneId)
  let out = setTemporalDirective(lineText, 'due', wallClock(nextDueMs, zoneId))
  out = removeDirective(out, 'resolved_at')
  out = removeDirective(out, 'canceled_at')
  out = removeDirective(out, 'reactivated_at')
  out = removeDirective(out, 'prominence')
  out = resetGlyphToUnchecked(out)
  return { newLineText: out, anchorMs: dueMs, glyph: config.glyph!, dueIso, resolvedAtIso: resolvedIso }
}

/**
 * Advance a `▣` descendant whose parent just advanced: finalize its implied completion now,
 * then roll. If the line is not recurring, returns null (a non-recurring `▣` descendant is
 * reverted to `☐` by the caller instead). Otherwise stamps it as resolved *now* — a `.due`
 * anchor if it has none, then `resolved_at` — and rolls it via `advanceCompletedOccurrence`
 * (which advances even a `▣`, since the `▣` gating lives in `stampResolvedAt`, not here).
 */
export function advanceImpliedDescendant(lineText: string, nowMs: number, zoneId: string): OccurrenceRollover | null {
  const config = extractTaskConfig(lineText)
  if (config.recurrence.kind === 'none') return null
  const stamp = wallClock(nowMs, zoneId)
  let stampedText = config.attrs.due == null ? setTemporalDirective(lineText, 'due', stamp) : lineText
  stampedText = setTemporalDirective(stampedText, 'resolved_at', stamp)
  return advanceCompletedOccurrence(stampedText, nowMs, zoneId)
}

/** Reset a terminal recurring glyph to unchecked, preserving indentation. */
function resetGlyphToUnchecked(lineText: string): string {
  let i = 0
  while (i < lineText.length && lineText[i] === '\t') i++
  if (i >= lineText.length || !CLOSED_GLYPHS.has(lineText[i]!)) return lineText
  return lineText.slice(0, i) + '☐' + lineText.slice(i + 1)
}

/** A zone-less ISO wall-clock (`"YYYY-MM-DDTHH:mm:ss"`) resolved in `zoneId` → epoch ms. */
function wallClockToMs(iso: string, zoneId: string): number {
  return (iso.length === 10 ? LocalDate.parse(iso).atStartOfDay(ZoneId.of(zoneId)) : LocalDateTime.parse(iso).atZone(ZoneId.of(zoneId))).toInstant().toEpochMilli()
}
