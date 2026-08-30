import type { BuiltinFunction } from '../runtime/BuiltinRegistry'
import type { DslValue, DayTimeOffsetVal, StringVal } from '../runtime/DslValue'
import { UNDEFINED, escalateVal, parseDayTimeOffset, recurVal } from '../runtime/DslValue'
import { ExecutionException } from '../runtime/ExecutionException'
import type { ArgType } from '../runtime/ArgSchema'

/**
 * The task-scheduling rule directives — `recur` and `escalate` (Phase 1 of
 * docs/unified-schedule.md). Both are pure here: they return a rule value
 * (RecurVal / EscalateVal) and fire nothing. Offset arguments are terse strings
 * interpreted in-builtin (the schedule/daily_at precedent) or an explicit
 * `day_time_offset(...)` value. Mirrors Android `TaskScheduleFunctions.kt`.
 */

const OFFSET_OR_STRING: ArgType = { union: ['day_time_offset', 'string'] }

/** A DayTimeOffsetVal passes through; a string is parsed in-builtin (terse form). */
function interpretOffset(fn: string, label: string, v: DslValue): DayTimeOffsetVal {
  if (v.kind === 'DayTimeOffsetVal') return v
  if (v.kind === 'StringVal') {
    const parsed = parseDayTimeOffset(v.value)
    if (!parsed) {
      throw new ExecutionException(
        `'${fn}' ${label}: could not parse offset '${v.value}'. Expected e.g. "-2h", "-2d -3h", or "0" (at due).`,
      )
    }
    return parsed
  }
  throw new ExecutionException(`'${fn}' ${label} must be a day_time_offset or string`)
}

export function getTaskScheduleFunctions(): BuiltinFunction[] {
  return [
    // recur("FREQ=DAILY") — calendar; recur(after: "3d") — completion-anchored.
    // One verb: the anchor source is an argument, never a second directive.
    {
      name: 'recur',
      schema: {
        positionals: [{ name: 'rrule', type: { union: ['string', 'undefined'] }, default: UNDEFINED }],
        named: [{ name: 'after', type: OFFSET_OR_STRING, optional: true }],
      },
      call: (bound) => {
        const rruleArg = bound.positional[0]!
        const afterArg = bound.nm<DslValue>('after')
        const hasRrule = rruleArg.kind !== 'UndefinedVal'
        const hasAfter = afterArg !== null
        if (hasRrule && hasAfter) {
          throw new ExecutionException("'recur' takes either an rrule or after:, not both")
        }
        if (hasRrule) return recurVal((rruleArg as StringVal).value, null)
        if (hasAfter) return recurVal(null, interpretOffset('recur', 'after', afterArg!))
        throw new ExecutionException("'recur' requires an rrule string or an after: offset")
      },
    },
    // escalate(top_n?, bleed?, alarm?) — each named device level an offset from {.due}.
    // alarm: "0" = at due. At least one level required.
    {
      name: 'escalate',
      schema: {
        named: [
          { name: 'top_n', type: OFFSET_OR_STRING, optional: true },
          { name: 'bleed', type: OFFSET_OR_STRING, optional: true },
          { name: 'alarm', type: OFFSET_OR_STRING, optional: true },
        ],
      },
      call: (bound) => {
        const topNArg = bound.nm<DslValue>('top_n')
        const bleedArg = bound.nm<DslValue>('bleed')
        const alarmArg = bound.nm<DslValue>('alarm')
        const topN = topNArg ? interpretOffset('escalate', 'top_n', topNArg) : null
        const bleed = bleedArg ? interpretOffset('escalate', 'bleed', bleedArg) : null
        const alarm = alarmArg ? interpretOffset('escalate', 'alarm', alarmArg) : null
        if (topN === null && bleed === null && alarm === null) {
          throw new ExecutionException("'escalate' requires at least one of top_n, bleed, alarm")
        }
        return escalateVal(topN, bleed, alarm)
      },
    },
  ]
}
