import type { Note, NoteLine } from "@/data/Note"
import { Timestamp } from 'firebase/firestore'
import type { Expression, PatternElement, CharClassType, Quantifier } from '../language/Expression'

// Forward reference types to avoid circular imports
export type { Environment } from './Environment'

/**
 * Runtime values in the DSL.
 * Each variant represents a different type of value that can result from evaluation.
 * Uses discriminated union (TypeScript equivalent of Kotlin sealed class).
 */
export type DslValue =
  | UndefinedVal
  | NumberVal
  | StringVal
  | BooleanVal
  | DateVal
  | TimeVal
  | DateTimeVal
  | DayTimeOffsetVal
  | PatternVal
  | NoteVal
  | ListVal
  | ViewVal
  | LinkVal
  | LambdaVal
  | ButtonVal
  | ScheduleVal
  | AlarmVal
  | RecurVal
  | EscalateVal

// ---- Primitive values ----

export interface UndefinedVal {
  readonly kind: 'UndefinedVal'
}

export const UNDEFINED: UndefinedVal = { kind: 'UndefinedVal' }

export interface NumberVal {
  readonly kind: 'NumberVal'
  readonly value: number
}

export function numberVal(value: number): NumberVal {
  return { kind: 'NumberVal', value }
}

export interface StringVal {
  readonly kind: 'StringVal'
  readonly value: string
}

export function stringVal(value: string): StringVal {
  return { kind: 'StringVal', value }
}

export interface BooleanVal {
  readonly kind: 'BooleanVal'
  readonly value: boolean
}

export function booleanVal(value: boolean): BooleanVal {
  return { kind: 'BooleanVal', value }
}

// ---- Temporal values ----

/**
 * Date value (year, month, day only).
 * Uses ISO 8601 string internally for simplicity (YYYY-MM-DD).
 */
export interface DateVal {
  readonly kind: 'DateVal'
  readonly value: string // ISO date: YYYY-MM-DD
}

export function dateVal(isoDate: string): DateVal {
  return { kind: 'DateVal', value: isoDate }
}

/**
 * Time value (hour, minute, second only).
 * Uses ISO 8601 string internally (HH:mm:ss).
 */
export interface TimeVal {
  readonly kind: 'TimeVal'
  readonly value: string // ISO time: HH:mm:ss
}

export function timeVal(isoTime: string): TimeVal {
  return { kind: 'TimeVal', value: isoTime }
}

/**
 * DateTime value (date + time).
 * Uses ISO 8601 string internally (YYYY-MM-DDTHH:mm:ss).
 */
export interface DateTimeVal {
  readonly kind: 'DateTimeVal'
  readonly value: string // ISO datetime: YYYY-MM-DDTHH:mm:ss
}

export function dateTimeVal(isoDateTime: string): DateTimeVal {
  return { kind: 'DateTimeVal', value: isoDateTime }
}

/**
 * A signed offset with two parts, mirroring DateTimeVal's date+time. There is
 * ONE offset type (not a day/time pair), parallel to the single DateTimeVal:
 *  - `days` — the CALENDAR part, applied as a Period (DST-safe: "2 days before"
 *    keeps its wall-clock across a DST boundary). A `w` term folds to `days * 7`.
 *  - `timeMs` — the FIXED part, applied as a Duration (exact milliseconds).
 * In a terse string the suffix routes each term to a *part*: `d`/`w` → day-part,
 * `h`/`m`/`s` → time-part (see `parseDayTimeOffset`). Mirrors Android
 * `DayTimeOffsetVal`; serialized shape `{ days, timeMs }` is identical across platforms.
 */
export interface DayTimeOffsetVal {
  readonly kind: 'DayTimeOffsetVal'
  readonly days: number // calendar part (Period); `w` folds to days*7
  readonly timeMs: number // fixed part (Duration), milliseconds
}

export function dayTimeOffsetVal(days: number, timeMs: number): DayTimeOffsetVal {
  return { kind: 'DayTimeOffsetVal', days, timeMs }
}

const OFFSET_TERM = /([+-]?\d+)\s*([dwhms])/g

/**
 * Parse "-2d", "-2h", "-2d -3h", "90m" → value; null if the string has no valid
 * terms or any non-whitespace gap/leftover. Suffix routes each term: d/w →
 * day-part (w = ×7 days), h/m/s → time-part. Mirrors Android `DayTimeOffsetVal.parse`.
 */
export function parseDayTimeOffset(input: string): DayTimeOffsetVal | null {
  const s = input.trim()
  if (s.length === 0) return null
  if (/^[+-]?0+$/.test(s)) return dayTimeOffsetVal(0, 0) // bare "0" = at-anchor, unit-free
  let days = 0
  let timeMs = 0
  let consumed = 0
  let any = false
  OFFSET_TERM.lastIndex = 0
  let m: RegExpExecArray | null
  while ((m = OFFSET_TERM.exec(s)) !== null) {
    if (s.slice(consumed, m.index).trim() !== '') return null // non-ws gap between terms
    const n = parseInt(m[1]!, 10)
    switch (m[2]) {
      case 'd': days += n; break
      case 'w': days += n * 7; break
      case 'h': timeMs += n * 3_600_000; break
      case 'm': timeMs += n * 60_000; break
      case 's': timeMs += n * 1_000; break
    }
    consumed = m.index + m[0].length
    any = true
  }
  if (!any || s.slice(consumed).trim() !== '') return null
  return dayTimeOffsetVal(days, timeMs)
}

// ---- Complex values ----

export interface PatternVal {
  readonly kind: 'PatternVal'
  readonly elements: PatternElement[]
  readonly compiledRegex: RegExp
}

export function patternVal(elements: PatternElement[], compiledRegex: RegExp): PatternVal {
  return { kind: 'PatternVal', elements, compiledRegex }
}

export interface NoteVal {
  readonly kind: 'NoteVal'
  readonly note: Note
}

export function noteVal(note: Note): NoteVal {
  return { kind: 'NoteVal', note }
}

export interface ListVal {
  readonly kind: 'ListVal'
  readonly items: DslValue[]
}

export function listVal(items: DslValue[]): ListVal {
  return { kind: 'ListVal', items }
}

export interface ViewVal {
  readonly kind: 'ViewVal'
  readonly notes: Note[]
  readonly renderedContents: string[] | null
}

export function viewVal(notes: Note[], renderedContents: string[] | null = null): ViewVal {
  return { kind: 'ViewVal', notes, renderedContents }
}

export interface LinkVal {
  readonly kind: 'LinkVal'
  /** Target branch id, possibly a descendant. The renderer resolves the
   *  top-level ancestor and scroll target at click time. Persisted on disk
   *  under the legacy key "noteId" — see docs/note-types.md (Legacy on-disk
   *  field names). */
  readonly branchId: string
  /** First line of the target note. Empty when the target has no
   *  first-line content; renderers fall back to displaying the id. */
  readonly label: string
}

export function linkVal(branchId: string, label: string): LinkVal {
  return { kind: 'LinkVal', branchId, label }
}

export interface LambdaVal {
  readonly kind: 'LambdaVal'
  readonly params: string[]
  readonly body: Expression
  readonly capturedEnv: unknown // Environment (avoid circular import)
}

export function lambdaVal(params: string[], body: Expression, capturedEnv: unknown): LambdaVal {
  return { kind: 'LambdaVal', params, body, capturedEnv }
}

// ---- Action values ----

export enum ScheduleFrequency {
  DAILY = 'daily',
  HOURLY = 'hourly',
  WEEKLY = 'weekly',
  ONCE = 'once',
}

export function scheduleFrequencyFromId(id: string): ScheduleFrequency | null {
  const values = Object.values(ScheduleFrequency) as string[]
  return values.includes(id) ? (id as ScheduleFrequency) : null
}

export interface ButtonVal {
  readonly kind: 'ButtonVal'
  readonly label: string
  readonly action: LambdaVal
}

export function buttonVal(label: string, action: LambdaVal): ButtonVal {
  return { kind: 'ButtonVal', label, action }
}

export interface ScheduleVal {
  readonly kind: 'ScheduleVal'
  readonly frequency: ScheduleFrequency
  readonly action: LambdaVal
  readonly atTime: string | null
  readonly precise: boolean
}

export function scheduleVal(
  frequency: ScheduleFrequency,
  action: LambdaVal,
  atTime: string | null = null,
  precise: boolean = false,
): ScheduleVal {
  return { kind: 'ScheduleVal', frequency, action, atTime, precise }
}

export interface AlarmVal {
  readonly kind: 'AlarmVal'
  readonly alarmId: string
}

export function alarmVal(alarmId: string): AlarmVal {
  return { kind: 'AlarmVal', alarmId }
}

// ---- Task-scheduling rule values (Phase 1, docs/unified-schedule.md) ----
// Inert here: recur/escalate return these and fire nothing; a future runner
// consumes them. Mirror Android RecurVal/EscalateVal; serialized shapes match.

/** The parsed `{recur(...)}` rule. Exactly one of `rrule` / `after` is non-null. */
export interface RecurVal {
  readonly kind: 'RecurVal'
  readonly rrule: string | null // calendar RRULE
  readonly after: DayTimeOffsetVal | null // completion-anchored offset
}

export function recurVal(rrule: string | null, after: DayTimeOffsetVal | null): RecurVal {
  return { kind: 'RecurVal', rrule, after }
}

/** The parsed `{escalate(...)}` curve — each named device level an offset from `{.due}`. */
export interface EscalateVal {
  readonly kind: 'EscalateVal'
  readonly topN: DayTimeOffsetVal | null
  readonly bleed: DayTimeOffsetVal | null
  readonly alarm: DayTimeOffsetVal | null
}

export function escalateVal(
  topN: DayTimeOffsetVal | null,
  bleed: DayTimeOffsetVal | null,
  alarm: DayTimeOffsetVal | null,
): EscalateVal {
  return { kind: 'EscalateVal', topN, bleed, alarm }
}

// ---- Display ----

export function toDisplayString(val: DslValue): string {
  switch (val.kind) {
    case 'UndefinedVal':
      return 'undefined'
    case 'NumberVal':
      return Number.isInteger(val.value) ? val.value.toFixed(0) : String(val.value)
    case 'StringVal':
      return val.value
    case 'BooleanVal':
      return val.value ? 'true' : 'false'
    case 'DateVal':
      return val.value
    case 'TimeVal':
      return val.value
    case 'DateTimeVal': {
      // Display as "2026-01-25, 14:30:00" instead of "2026-01-25T14:30:00"
      const [date, time] = val.value.split('T')
      return `${date}, ${time}`
    }
    case 'DayTimeOffsetVal':
      return formatDayTimeOffset(val)
    case 'PatternVal':
      return `pattern(${val.compiledRegex.source})`
    case 'NoteVal': {
      const note = val.note
      if (note.path.length > 0) return note.path
      if (note.text.length > 0) return note.text.split('\n')[0] ?? note.id
      return note.id
    }
    case 'ListVal': {
      if (val.items.length === 0) return '[]'
      return `[${val.items.map(toDisplayString).join(', ')}]`
    }
    case 'ViewVal': {
      const contents = val.renderedContents ?? val.notes.map((n) => n.text)
      if (contents.length === 0) return '[empty view]'
      if (contents.length === 1) return contents[0]!
      return contents.join('\n---\n')
    }
    case 'LinkVal':
      return val.label.length > 0 ? val.label : val.branchId
    case 'LambdaVal':
      return `<lambda(${val.params.join()})>`
    case 'ButtonVal':
      return `[Button: ${val.label}]`
    case 'ScheduleVal': {
      const timeStr = val.atTime ? ` at ${val.atTime}` : ''
      const preciseStr = val.precise ? ' (precise)' : ''
      return `[Schedule: ${val.frequency}${timeStr}${preciseStr}]`
    }
    case 'AlarmVal':
      return '⏰'
    case 'RecurVal':
      return val.rrule !== null ? `recur(${val.rrule})` : `recur(after ${val.after ? formatDayTimeOffset(val.after) : ''})`
    case 'EscalateVal': {
      const parts: string[] = []
      if (val.topN) parts.push(`top_n=${formatDayTimeOffset(val.topN)}`)
      if (val.bleed) parts.push(`bleed=${formatDayTimeOffset(val.bleed)}`)
      if (val.alarm) parts.push(`alarm=${formatDayTimeOffset(val.alarm)}`)
      return `escalate(${parts.join(', ')})`
    }
  }
}

/** Canonical display like "-2d -3h" (or "0"). Cosmetic — round-trip fidelity rests on serialize. */
function formatDayTimeOffset(val: DayTimeOffsetVal): string {
  if (val.days === 0 && val.timeMs === 0) return '0'
  const parts: string[] = []
  if (val.days !== 0) parts.push(`${val.days}d`)
  const totalSec = Math.trunc(val.timeMs / 1000)
  const h = Math.trunc(totalSec / 3600)
  const mnt = Math.trunc((totalSec % 3600) / 60)
  const sec = totalSec % 60
  if (h !== 0) parts.push(`${h}h`)
  if (mnt !== 0) parts.push(`${mnt}m`)
  if (sec !== 0) parts.push(`${sec}s`)
  return parts.join(' ')
}

// ---- Type name ----

export function typeName(val: DslValue): string {
  switch (val.kind) {
    case 'UndefinedVal': return 'undefined'
    case 'NumberVal': return 'number'
    case 'StringVal': return 'string'
    case 'BooleanVal': return 'boolean'
    case 'DateVal': return 'date'
    case 'TimeVal': return 'time'
    case 'DateTimeVal': return 'datetime'
    case 'DayTimeOffsetVal': return 'day_time_offset'
    case 'PatternVal': return 'pattern'
    case 'NoteVal': return 'note'
    case 'ListVal': return 'list'
    case 'ViewVal': return 'view'
    case 'LinkVal': return 'link'
    case 'LambdaVal': return 'lambda'
    case 'ButtonVal': return 'button'
    case 'ScheduleVal': return 'schedule'
    case 'AlarmVal': return 'alarm'
    case 'RecurVal': return 'recur'
    case 'EscalateVal': return 'escalate'
  }
}

// ---- Serialization ----

export function serializeValue(val: DslValue): Record<string, unknown> {
  return { type: typeName(val), value: serializeInner(val) }
}

function serializeInner(val: DslValue): unknown {
  switch (val.kind) {
    case 'UndefinedVal': return null
    case 'NumberVal': return val.value
    case 'StringVal': return val.value
    case 'BooleanVal': return val.value
    case 'DateVal': return val.value
    case 'TimeVal': return val.value
    case 'DateTimeVal': return val.value
    case 'DayTimeOffsetVal': return { days: val.days, timeMs: val.timeMs }
    case 'PatternVal': return val.compiledRegex.source
    case 'NoteVal': return {
      id: val.note.id,
      userId: val.note.userId,
      path: val.note.path,
      content: val.note.text,
      createdAt: val.note.createdAt?.toDate().getTime() ?? null,
      updatedAt: val.note.updatedAt?.toDate().getTime() ?? null,
    }
    case 'ListVal': return val.items.map(serializeValue)
    case 'ViewVal': return {
      notes: val.notes.map((note) => ({
        id: note.id,
        userId: note.userId,
        path: note.path,
        content: note.text,
        // Per-line branchIds so an embedded note is as identity-complete as the
        // main note: an inline-edit session can be built without waiting for the
        // hydrate to resolve line ids. Only ids are stored; each line's content
        // is recovered by splitting `content` (text == join of the per-line
        // contents). Null when reconstruction healed (lines == null). Mirrors
        // Android ViewVal.serializeValue — keep the two in lockstep, this is
        // shared Firestore directive-result data.
        lineBranchIds: note.lines?.map((l) => l.branchId) ?? null,
        // Runtime marker (hopper etc.): must survive the cache round-trip so a
        // cold-started view still renders the note read-only. Mirrors Android.
        synthesized: note.synthesized ?? false,
        createdAt: note.createdAt?.toDate().getTime() ?? null,
        updatedAt: note.updatedAt?.toDate().getTime() ?? null,
      })),
      renderedContents: val.renderedContents,
    }
    // On-disk key stays "noteId" for data compatibility; the value is a branchId.
    case 'LinkVal': return { noteId: val.branchId, label: val.label }
    case 'LambdaVal':
      throw new Error('Lambdas cannot be serialized')
    case 'ButtonVal': return { label: val.label }
    case 'ScheduleVal': return {
      frequency: val.frequency,
      atTime: val.atTime,
      precise: val.precise,
    }
    case 'AlarmVal': return { alarmId: val.alarmId }
    case 'RecurVal': return {
      rrule: val.rrule,
      after: val.after ? serializeInner(val.after) : null,
    }
    case 'EscalateVal': return {
      top_n: val.topN ? serializeInner(val.topN) : null,
      bleed: val.bleed ? serializeInner(val.bleed) : null,
      alarm: val.alarm ? serializeInner(val.alarm) : null,
    }
  }
}

/** Reconstruct a DayTimeOffsetVal from its serialized inner map (`{ days, timeMs }`), or null. */
function offsetFromInner(raw: unknown): DayTimeOffsetVal | null {
  if (raw === null || raw === undefined) return null
  const m = raw as Record<string, unknown>
  return dayTimeOffsetVal(m.days as number, m.timeMs as number)
}

export function deserializeValue(map: Record<string, unknown>): DslValue {
  const type = map.type as string
  if (!type) throw new Error("Missing 'type' field in serialized DslValue")
  const value = map.value

  switch (type) {
    case 'undefined': return UNDEFINED
    case 'number': return numberVal(value as number)
    case 'string': return stringVal(value as string)
    case 'boolean': return booleanVal(value as boolean)
    case 'date': return dateVal(value as string)
    case 'time': return timeVal(value as string)
    case 'datetime': return dateTimeVal(value as string)
    case 'day_time_offset': {
      const v = offsetFromInner(value)
      if (!v) throw new Error(`Invalid day_time_offset value: ${JSON.stringify(value)}`)
      return v
    }
    case 'pattern': return patternVal([], new RegExp(value as string))
    case 'note': return deserializeNoteVal(value as Record<string, unknown>)
    case 'list': return listVal((value as Record<string, unknown>[]).map(deserializeValue))
    case 'view': return deserializeViewVal(value as Record<string, unknown>)
    // On-disk key stays "noteId"; the value is a branchId.
    case 'link': return linkVal(
      (value as Record<string, unknown>).noteId as string ?? '',
      (value as Record<string, unknown>).label as string ?? '',
    )
    case 'button': return deserializeButtonVal(value as Record<string, unknown>)
    case 'schedule': return deserializeScheduleVal(value as Record<string, unknown>)
    case 'alarm': return alarmVal((value as Record<string, unknown>).alarmId as string)
    case 'recur': {
      const m = value as Record<string, unknown>
      return recurVal((m.rrule as string | null) ?? null, offsetFromInner(m.after))
    }
    case 'escalate': {
      const m = value as Record<string, unknown>
      return escalateVal(offsetFromInner(m.top_n), offsetFromInner(m.bleed), offsetFromInner(m.alarm))
    }
    default: throw new Error(`Unknown DslValue type: ${type}`)
  }
}

function deserializeNoteVal(map: Record<string, unknown>): NoteVal {
  // Timestamp imported at module level
  const note: Note = {
    id: (map.id as string) ?? '',
    userId: (map.userId as string) ?? '',
    parentId: null,
    path: (map.path as string) ?? '',
    text: (map.content as string) ?? '',
    lines: null,
    createdAt: map.createdAt != null ? Timestamp.fromMillis(map.createdAt as number) : null,
    updatedAt: map.updatedAt != null ? Timestamp.fromMillis(map.updatedAt as number) : null,
    tags: [],
    state: null,
    rootId: null,
    showCompleted: true,
    onceCache: {},
    deletionBatchId: null,
  }
  return noteVal(note)
}

function deserializeViewVal(map: Record<string, unknown>): ViewVal {
  // Timestamp imported at module level
  const notesData = (map.notes as Record<string, unknown>[]) ?? []
  const notes: Note[] = notesData.map((noteMap) => {
    const content = (noteMap.content as string) ?? ''
    // Restore per-line identity when present (new payloads). Recover each line's
    // content by splitting `content` — inverse of the serializer's
    // `text == join('\n', lines[].content)`. Absent on legacy payloads, or a
    // count mismatch (defensive), → lines stays null and the reader falls
    // through to loadNoteAwait. Mirrors Android ViewVal.deserialize.
    const lineBranchIds = noteMap.lineBranchIds as string[] | undefined
    const lineContents = content.split('\n')
    const lines: NoteLine[] | null =
      lineBranchIds != null && lineBranchIds.length === lineContents.length
        ? lineContents.map((c, i) => ({ content: c, branchId: lineBranchIds[i] ?? '' }))
        : null
    return {
      id: (noteMap.id as string) ?? '',
      userId: (noteMap.userId as string) ?? '',
      parentId: null,
      path: (noteMap.path as string) ?? '',
      text: content,
      lines,
      createdAt: noteMap.createdAt != null ? Timestamp.fromMillis(noteMap.createdAt as number) : null,
      updatedAt: noteMap.updatedAt != null ? Timestamp.fromMillis(noteMap.updatedAt as number) : null,
      tags: [],
      state: null,
      rootId: null,
      showCompleted: true,
      onceCache: {},
      deletionBatchId: null,
      synthesized: (noteMap.synthesized as boolean) ?? false,
    }
  })
  const renderedContents = (map.renderedContents as string[]) ?? null
  return viewVal(notes, renderedContents)
}

function deserializeButtonVal(map: Record<string, unknown>): ButtonVal {
  const label = (map.label as string) ?? 'Button'
  const placeholder = lambdaVal([], { kind: 'StringLiteral', value: 'Placeholder', position: 0 }, null)
  return buttonVal(label, placeholder)
}

function deserializeScheduleVal(map: Record<string, unknown>): ScheduleVal {
  const frequencyId = (map.frequency as string) ?? 'daily'
  const frequency = scheduleFrequencyFromId(frequencyId) ?? ScheduleFrequency.DAILY
  const atTime = (map.atTime as string) ?? null
  const precise = (map.precise as boolean) ?? false
  const placeholder = lambdaVal([], { kind: 'StringLiteral', value: 'Placeholder', position: 0 }, null)
  return scheduleVal(frequency, placeholder, atTime, precise)
}

// ---- Pattern compilation ----

export function compilePattern(elements: PatternElement[]): PatternVal {
  const regexPattern = elements.map(elementToRegex).join('')
  return patternVal(elements, new RegExp(`^${regexPattern}$`))
}

function elementToRegex(element: PatternElement): string {
  switch (element.kind) {
    case 'CharClass': return charClassToRegex(element.type)
    case 'PatternLiteral': return escapeRegex(element.value)
    case 'Quantified': return elementToRegex(element.element) + quantifierToRegex(element.quantifier)
    default: throw new Error(`Unknown pattern element kind`)
  }
}

function charClassToRegex(type: CharClassType): string {
  switch (type) {
    case 'DIGIT': return '\\d'
    case 'LETTER': return '[a-zA-Z]'
    case 'SPACE': return '\\s'
    case 'PUNCT': return '[\\p{P}]'
    case 'ANY': return '.'
    default: throw new Error(`Unknown char class type: ${type}`)
  }
}

function quantifierToRegex(q: Quantifier): string {
  switch (q.kind) {
    case 'Exact': return `{${q.n}}`
    case 'Any': return '*'
    case 'Range': return q.max == null ? `{${q.min},}` : `{${q.min},${q.max}}`
    default: throw new Error(`Unknown quantifier kind`)
  }
}

function escapeRegex(str: string): string {
  return str.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
}
