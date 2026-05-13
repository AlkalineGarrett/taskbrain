import type { DateVal, NumberVal, StringVal, TimeVal } from '../runtime/DslValue'
import { booleanVal, dateVal, dateTimeVal, numberVal, timeVal } from '../runtime/DslValue'
import type { BuiltinFunction } from '../runtime/BuiltinRegistry'
import { ExecutionException } from '../runtime/ExecutionException'

function pad2(n: number): string {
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
        const t1 = parseIsoDate(bound.pos<DateVal>(0).value).getTime()
        const t2 = parseIsoDate(bound.pos<DateVal>(1).value).getTime()
        return numberVal(Math.round((t1 - t2) / (1000 * 60 * 60 * 24)))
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
