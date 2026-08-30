import type { DateVal, NumberVal, StringVal, TimeVal } from '../runtime/DslValue'
import { booleanVal, dateVal, dateTimeVal, dayTimeOffsetVal, numberVal, parseDayTimeOffset, timeVal } from '../runtime/DslValue'
import type { BuiltinFunction } from '../runtime/BuiltinRegistry'
import { ExecutionException } from '../runtime/ExecutionException'

export function pad2(n: number): string {
  return String(n).padStart(2, '0')
}

function currentDate(env: { getMockedTime(): Date | undefined }): string {
  const d = env.getMockedTime() ?? new Date()
  return `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}`
}

function currentTime(env: { getMockedTime(): Date | undefined }): string {
  const d = env.getMockedTime() ?? new Date()
  return `${pad2(d.getHours())}:${pad2(d.getMinutes())}:${pad2(d.getSeconds())}`
}

function currentDateTime(env: { getMockedTime(): Date | undefined }): string {
  const d = env.getMockedTime() ?? new Date()
  return `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}T${pad2(d.getHours())}:${pad2(d.getMinutes())}:${pad2(d.getSeconds())}`
}

function parseIsoDate(value: string): Date {
  const parts = value.split('-')
  if (parts.length !== 3) throw new ExecutionException(`Invalid date format: '${value}'`)
  return new Date(parseInt(parts[0]!), parseInt(parts[1]!) - 1, parseInt(parts[2]!))
}

/**
 * Convert an ISO date string to a UTC millisecond timestamp.
 * Used by date-arithmetic builtins to avoid local-timezone DST drift:
 * subtracting two local-midnight timestamps loses (or gains) an hour
 * across spring-forward / fall-back, which can corrupt day-count math.
 * UTC has no DST, so `(ms1 - ms2) / 86_400_000` is always exact.
 */
export function parseIsoDateUtcMs(value: string): number {
  const parts = value.split('-')
  if (parts.length !== 3) throw new ExecutionException(`Invalid date format: '${value}'`)
  return Date.UTC(parseInt(parts[0]!), parseInt(parts[1]!) - 1, parseInt(parts[2]!))
}

export function getDateFunctions(): BuiltinFunction[] {
  return [
    {
      name: 'date',
      isDynamic: true,
      schema: {},
      call: (_bound, env) => dateVal(currentDate(env)),
    },
    {
      // datetime() — current datetime (dynamic, 0 args).
      // datetime(date, time) — compose from a date and time (static, 2 args).
      // The binder can't express 0-or-2, so the two positions are declared
      // optional and the body distinguishes the modes.
      name: 'datetime',
      isDynamic: true,
      schema: {
        positionals: [
          { name: 'date', type: { union: ['date', 'undefined'] }, default: { kind: 'UndefinedVal' } },
          { name: 'time', type: { union: ['time', 'undefined'] }, default: { kind: 'UndefinedVal' } },
        ],
      },
      call: (bound, env) => {
        const dateGiven = bound.positional[0]!.kind !== 'UndefinedVal'
        const timeGiven = bound.positional[1]!.kind !== 'UndefinedVal'
        if (!dateGiven && !timeGiven) return dateTimeVal(currentDateTime(env))
        if (dateGiven && timeGiven) {
          return dateTimeVal(`${bound.pos<DateVal>(0).value}T${bound.pos<TimeVal>(1).value}`)
        }
        throw new ExecutionException(`'datetime' takes 0 or 2 arguments, got 1`)
      },
    },
    {
      name: 'time',
      isDynamic: true,
      schema: {},
      call: (_bound, env) => timeVal(currentTime(env)),
    },
    {
      name: 'parse_date',
      schema: { positionals: [{ name: 'string', type: 'string' }] },
      call: (bound) => {
        const str = bound.pos<StringVal>(0).value
        if (!/^\d{4}-\d{2}-\d{2}$/.test(str)) {
          throw new ExecutionException(`'parse_date' failed to parse date: '${str}'`)
        }
        return dateVal(str)
      },
    },
    {
      name: 'parse_datetime',
      schema: { positionals: [{ name: 'string', type: 'string' }] },
      call: (bound) => {
        const str = bound.pos<StringVal>(0).value
        // Accept "YYYY-MM-DD HH:mm", "YYYY-MM-DD HH:mm:ss", or "YYYY-MM-DDTHH:mm:ss"
        const match = str.match(/^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2}(?::\d{2})?)$/)
        if (!match) {
          throw new ExecutionException(`'parse_datetime' failed to parse: '${str}'. Expected format: "YYYY-MM-DD HH:mm" or "YYYY-MM-DDTHH:mm:ss"`)
        }
        const timePart = match[2]!.length === 5 ? `${match[2]}:00` : match[2]!
        return dateTimeVal(`${match[1]}T${timePart}`)
      },
    },
    // day_time_offset(days?, hours?, minutes?, seconds?) — build an offset from parts,
    // mirroring datetime(date, time). days → calendar part; hours/minutes/seconds → fixed part.
    {
      name: 'day_time_offset',
      schema: {
        named: [
          { name: 'days', type: 'number', default: numberVal(0) },
          { name: 'hours', type: 'number', default: numberVal(0) },
          { name: 'minutes', type: 'number', default: numberVal(0) },
          { name: 'seconds', type: 'number', default: numberVal(0) },
        ],
      },
      call: (bound) => {
        const days = bound.nm<NumberVal>('days')!.value
        const hours = bound.nm<NumberVal>('hours')!.value
        const minutes = bound.nm<NumberVal>('minutes')!.value
        const seconds = bound.nm<NumberVal>('seconds')!.value
        return dayTimeOffsetVal(days, ((hours * 60 + minutes) * 60 + seconds) * 1000)
      },
    },
    // parse_day_time_offset("-2d -3h") — the explicit escape hatch (parallel to parse_datetime).
    {
      name: 'parse_day_time_offset',
      schema: { positionals: [{ name: 'string', type: 'string' }] },
      call: (bound) => {
        const str = bound.pos<StringVal>(0).value
        const parsed = parseDayTimeOffset(str)
        if (!parsed) {
          throw new ExecutionException(
            `'parse_day_time_offset' failed to parse: '${str}'. Expected terms like "-2d", "-2h", "-2d -3h" ` +
              `(d/w = calendar days/weeks, h/m/s = fixed time).`,
          )
        }
        return parsed
      },
    },
    {
      name: 'add_days',
      schema: {
        positionals: [
          { name: 'date', type: 'date' },
          { name: 'days', type: 'number' },
        ],
      },
      call: (bound) => {
        const d = parseIsoDate(bound.pos<DateVal>(0).value)
        d.setDate(d.getDate() + bound.pos<NumberVal>(1).value)
        return dateVal(`${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}`)
      },
    },
    {
      name: 'diff_days',
      schema: {
        positionals: [
          { name: 'date1', type: 'date' },
          { name: 'date2', type: 'date' },
        ],
      },
      call: (bound) => {
        const t1 = parseIsoDateUtcMs(bound.pos<DateVal>(0).value)
        const t2 = parseIsoDateUtcMs(bound.pos<DateVal>(1).value)
        return numberVal((t1 - t2) / 86_400_000)
      },
    },
    {
      name: 'before',
      schema: {
        positionals: [
          { name: 'date1', type: 'date' },
          { name: 'date2', type: 'date' },
        ],
      },
      call: (bound) => booleanVal(bound.pos<DateVal>(0).value < bound.pos<DateVal>(1).value),
    },
    {
      name: 'after',
      schema: {
        positionals: [
          { name: 'date1', type: 'date' },
          { name: 'date2', type: 'date' },
        ],
      },
      call: (bound) => booleanVal(bound.pos<DateVal>(0).value > bound.pos<DateVal>(1).value),
    },
  ]
}
