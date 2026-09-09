import { DateTimeFormatter, Instant, LocalDateTime, ZoneId } from '@js-joda/core'
import '@js-joda/timezone'
import { extractTaskConfig } from './taskConfig'
import { findDirectives } from './directives/DirectiveFinder'
import { nextOccurrence } from '../data/RecurrenceEngine'
import type { DateTimeVal } from './runtime/DslValue'

/**
 * Pure text transforms for recurring-task bookkeeping.
 * They operate on a single task line's text — no editor state, no I/O — so they are shared
 * by the save-time completion stamp (`stampResolvedAt`, via `EditorController.prepareForSave`)
 * and the live reconcile that advances a finished occurrence to its next `.due`.
 *
 * Co-located with `taskConfig` (which they build on) in the `dsl` layer: this is
 * directive-text manipulation, and both the editor and the reconcile depend on `dsl`.
 * Mirrors Android `app/.../dsl/RecurrenceBookkeeping.kt`.
 */

/** The zone-less wall-clock format `parse_datetime` round-trips (`"YYYY-MM-DD HH:mm:ss"`). */
const WALL_CLOCK = DateTimeFormatter.ofPattern('yyyy-MM-dd HH:mm:ss')

/** epoch ms → the local wall-clock string in `zoneId` that `parse_datetime` accepts verbatim. */
export function wallClock(nowMs: number, zoneId: string): string {
  return LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), ZoneId.of(zoneId)).format(WALL_CLOCK)
}

/** Record an explicit recurring-task check immediately, so its timer does not depend on saving. */
export function recordRecurringCompletion(lineText: string, nowMs: number, zoneId: string): string | null {
  const config = extractTaskConfig(lineText)
  if (config.glyph !== '☑' || config.recurrence.kind === 'none') return null
  return stampResolvedAt(removeDirective(lineText, 'resolved_at'), nowMs, zoneId)
}

/** Next wall-clock deadline for a completed recurring line, or null if none is armed. */
export function nextCompletedOccurrenceAt(lineText: string, zoneId: string): number | null {
  if (!lineText.trimStart().startsWith('☑')) return null
  const config = extractTaskConfig(lineText)
  if (config.recurrence.kind === 'none') return null
  if (config.glyph !== '☑') return null
  const resolvedIso = (config.attrs.resolvedAt as DateTimeVal | null)?.value
  const dueIso = (config.attrs.due as DateTimeVal | null)?.value
  if (resolvedIso == null || dueIso == null) return null // stamp guarantees a due + resolved_at
  const dueMs = wallClockToMs(dueIso, zoneId)
  const nextDueMs =
    config.recurrence.kind === 'afterCompletion'
      ? wallClockToMs(resolvedIso, zoneId) + config.recurrence.intervalMs
      : nextOccurrence(config.recurrence, dueMs, zoneId)
  return nextDueMs
}

/**
 * If `lineText` is a completed (`☑`) task not yet carrying `{.resolved_at}`, return it with
 * `{.resolved_at: parse_datetime("<now>")}` stamped in — a completion audit record kept for
 * every checked task, recurring or not. A RECURRING line additionally gets a
 * `{.due: parse_datetime("<now>")}` when it had none, so the finished occurrence has an anchor
 * for the reconcile. Returns `null` when nothing should change (not completed via `☑`, or
 * already stamped) so the caller can skip the write.
 *
 * Idempotent: once `{.resolved_at}` is present a re-run is a no-op. `⊘`/`▣` (cancelled /
 * implied-complete) are deliberately NOT treated as completions — only an explicit `☑` check stamps.
 */
export function stampResolvedAt(lineText: string, nowMs: number, zoneId: string): string | null {
  const config = extractTaskConfig(lineText)
  if (config.glyph !== '☑') return null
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

/**
 * If `lineText` is a cancelled (`⊘`) task not yet carrying `{.canceled_at}`, return it with
 * `{.canceled_at: parse_datetime("<now>")}` stamped in — the cancellation audit record, parallel
 * to `resolved_at` for completion. No `{.due}` anchor: cancelling abandons the task, it does not
 * advance a recurring occurrence. Returns `null` when nothing should change. Idempotent once stamped.
 */
export function stampCanceledAt(lineText: string, nowMs: number, zoneId: string): string | null {
  const config = extractTaskConfig(lineText)
  if (config.glyph !== '⊘') return null
  if (config.attrs.canceledAt != null) return null
  return setTemporalDirective(lineText, 'canceled_at', wallClock(nowMs, zoneId))
}

/**
 * Set the occurrence-attribute directive `{.<key>: parse_datetime("<wallClock>")}` on
 * `lineText`: replace an existing `{.<key>: …}` in place (preserving surrounding text),
 * or append one with a leading space when absent.
 *
 * (reconcile) will need a `removeDirective(lineText, key)` counterpart to
 * clear `{.resolved_at}` when advancing a finished occurrence — add it with that caller,
 * not preemptively.
 */
export function setTemporalDirective(lineText: string, key: string, wallClock: string): string {
  const directive = `{.${key}: parse_datetime("${wallClock}")}`
  const existing = findDirectives(lineText).find((d) => matchesAttr(d.sourceText, key))
  if (existing) {
    return lineText.slice(0, existing.startOffset) + directive + lineText.slice(existing.endOffset)
  }
  return `${lineText} ${directive}`
}

/** True when `sourceText` (a full `{…}`) is the `.<key>` attribute assignment. */
function matchesAttr(sourceText: string, key: string): boolean {
  return new RegExp(`^\\{\\s*\\.${key}\\s*:`).test(sourceText)
}

/**
 * Remove the `{.<key>: …}` attribute directive from `lineText` (with its leading
 * separator space, so no double space or dangling trailing space is left). No-op
 * when the key is absent. The `removeDirective` counterpart `setTemporalDirective`
 * flagged — used by `reconcileCompletedOccurrence` to clear `{.resolved_at}`.
 */
export function removeDirective(lineText: string, key: string): string {
  const found = findDirectives(lineText).find((d) => matchesAttr(d.sourceText, key))
  if (!found) return lineText
  const start = found.startOffset > 0 && lineText[found.startOffset - 1] === ' ' ? found.startOffset - 1 : found.startOffset
  return lineText.slice(0, start) + lineText.slice(found.endOffset)
}

/**
 * The advance a finished occurrence makes on reconcile: the reset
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

/**
 * If `lineText` is a completed (`☑`) recurring line whose next occurrence has arrived
 * (`nowMs >= nextDue`), advance it: reset the glyph to `☐`, move `{.due}` to the next
 * occurrence, and drop `{.resolved_at}` — returning that new text plus the finished
 * occurrence's record. Returns `null` when there is nothing to advance (not a completed
 * recurring line, or the next occurrence has not yet arrived — it stays `☑`, resting).
 *
 * `nextDue` = `resolved_at + interval` for `after:` recurrence, or
 * `nextOccurrence(rrule, due)` for calendar recurrence. Advances exactly ONE occurrence
 * per call: a line long-completed-and-ignored resets to a single overdue `☐` task
 * (correct — an un-acted daily task is one overdue item, not a backlog of phantom rolls).
 */
export function reconcileCompletedOccurrence(lineText: string, nowMs: number, zoneId: string): OccurrenceRollover | null {
  const nextDueMs = nextCompletedOccurrenceAt(lineText, zoneId)
  if (nextDueMs == null || nowMs < nextDueMs) return null
  const config = extractTaskConfig(lineText)
  const dueIso = (config.attrs.due as DateTimeVal).value
  const resolvedIso = (config.attrs.resolvedAt as DateTimeVal).value
  const dueMs = wallClockToMs(dueIso, zoneId)
  let out = setTemporalDirective(lineText, 'due', wallClock(nextDueMs, zoneId))
  out = removeDirective(out, 'resolved_at')
  out = resetGlyphToUnchecked(out)
  return { newLineText: out, anchorMs: dueMs, glyph: '☑', dueIso, resolvedAtIso: resolvedIso }
}

/** Replace the leading `☑` glyph (after any tabs) with `☐`. No-op if the head isn't `☑`. */
function resetGlyphToUnchecked(lineText: string): string {
  let i = 0
  while (i < lineText.length && lineText[i] === '\t') i++
  if (i >= lineText.length || lineText[i] !== '☑') return lineText
  return lineText.slice(0, i) + '☐' + lineText.slice(i + 1)
}

/** A zone-less ISO wall-clock (`"YYYY-MM-DDTHH:mm:ss"`) resolved in `zoneId` → epoch ms. */
function wallClockToMs(iso: string, zoneId: string): number {
  return LocalDateTime.parse(iso).atZone(ZoneId.of(zoneId)).toInstant().toEpochMilli()
}
