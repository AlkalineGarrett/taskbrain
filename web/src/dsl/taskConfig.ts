import { AttentionLevel, attentionLevelFromSerialized, isRenderTier } from '../data/AttentionLevel'
import type { Recurrence, Stage } from '../data/AttentionSchedule'
import { findDirectives } from './directives/DirectiveFinder'
import type { Expression } from './language/Expression'
import { Lexer } from './language/Lexer'
import { Parser } from './language/Parser'
import { Environment } from './runtime/Environment'
import { Executor } from './runtime/Executor'
import type { DayTimeOffsetVal, DslValue, EscalateVal, RecurVal } from './runtime/DslValue'
import { toDisplayString } from './runtime/DslValue'

/**
 * The occurrence-state attributes read off a task line's text — the parsed
 * DSL values consumed by save-time stamping and recurrence reconciliation. `start` may be a DateVal,
 * DateTimeVal, or DayTimeOffsetVal; `prominence` a StringVal; `due`/`resolvedAt`
 * a DateTimeVal. Kept as DslValue so each consumer can interpret the typed value.
 */
export interface TaskAttrs {
  due: DslValue | null
  start: DslValue | null
  prominence: DslValue | null
  resolvedAt: DslValue | null
  canceledAt: DslValue | null
  reactivatedAt?: DslValue
}

/**
 * A task line's scheduling configuration, projected onto the types
 * (Recurrence / Stage) plus the raw occurrence attributes and the leading glyph.
 */
export interface TaskConfig {
  recurrence: Recurrence
  stages: Stage[]
  hasEscalation?: boolean
  attrs: TaskAttrs
  glyph: string | null
}

const TASK_GLYPHS = new Set(['☐', '☑', '▣', '⊘'])
const ATTR_KEYS = new Set(['due', 'start', 'prominence', 'resolved_at', 'canceled_at', 'reactivated_at'])

/**
 * Parse a task line's text into a TaskConfig.
 *
 * Pure and side-effect-free: it reuses the normal findDirectives → parseDirective
 * pipeline and executes only the pure rule directives (recur/escalate) and the
 * attribute value expressions (parse_datetime(…) etc.). It never routes an
 * assignment through setProperty (the inert no-op), so nothing mutates and nothing
 * fires. Unrelated or malformed directives are ignored, not errored on.
 *
 * Mirrors Android `TaskConfigExtractor.extractTaskConfig`; the day/time offset is
 * collapsed to flat milliseconds (`toTotalMs`) to fit the flat `offsetMs`
 * model — lossy across DST, revisited when the runner lands.
 */
export function extractTaskConfig(lineText: string): TaskConfig {
  const firstChar = lineText.trimStart().charAt(0)
  const glyph = TASK_GLYPHS.has(firstChar) ? firstChar : null

  // Fast path: the overwhelming majority of lines carry no directive. findDirectives
  // would return empty anyway, but only after we'd allocated an Executor + Environment
  // per line — and this runs per line on every save (via extractAttrs). Skip it.
  if (!lineText.includes('{')) {
    return { recurrence: { kind: 'none' }, stages: [], attrs: { due: null, start: null, prominence: null, resolvedAt: null, canceledAt: null }, glyph }
  }

  let recurrence: Recurrence = { kind: 'none' }
  let stages: Stage[] = []
  let hasEscalation = false
  let reactivatedAt: DslValue | undefined
  let due: DslValue | null = null
  let start: DslValue | null = null
  let prominence: DslValue | null = null
  let resolvedAt: DslValue | null = null
  let canceledAt: DslValue | null = null
  const executor = new Executor()
  const env = Environment.create()

  for (const found of findDirectives(lineText)) {
    const expr = parse(found.sourceText)
    if (!expr) continue
    if (expr.kind === 'CallExpr' && expr.name === 'recur') {
      const v = evalExpr(executor, env, expr)
      if (v && v.kind === 'RecurVal') recurrence = toRecurrence(v)
    } else if (expr.kind === 'CallExpr' && expr.name === 'escalate') {
      const v = evalExpr(executor, env, expr)
      if (v && v.kind === 'EscalateVal') { stages = toStages(v); hasEscalation = true }
    } else if (expr.kind === 'Assignment') {
      const target = expr.target
      if (target.kind === 'PropertyAccess' && target.target.kind === 'CurrentNoteRef' && ATTR_KEYS.has(target.property)) {
        const v = evalExpr(executor, env, expr.value)
        if (!v) continue
        switch (target.property) {
          case 'due': due = v; break
          case 'start': start = v; break
          case 'prominence': prominence = v; break
          case 'resolved_at': resolvedAt = v; break
          case 'canceled_at': canceledAt = v; break
          case 'reactivated_at': reactivatedAt = v; break
        }
      }
    }
  }

  return { recurrence, stages, hasEscalation, attrs: { due, start, prominence, resolvedAt, canceledAt, ...(reactivatedAt ? { reactivatedAt } : {}) }, glyph }
}

/**
 * The task-scheduling attribute values projected to a flat, Firestore-storable
 * map — the derived `NoteBranch.attrs` bag.
 * Temporal values become their ISO string (so `attrs.due` sorts / indexes); an
 * offset becomes its terse display form. Empty when the line has no attributes,
 * so the save layer can omit the field entirely. Only the four occurrence
 * *directive* attributes are projected — not the glyph, recurrence, or escalate.
 */
export function extractAttrs(lineText: string): Record<string, unknown> {
  const a = extractTaskConfig(lineText).attrs
  const out: Record<string, unknown> = {}
  if (a.due) out.due = flattenAttr(a.due)
  if (a.start) out.start = flattenAttr(a.start)
  if (a.prominence) out.prominence = flattenAttr(a.prominence)
  if (a.resolvedAt) out.resolved_at = flattenAttr(a.resolvedAt)
  if (a.canceledAt) out.canceled_at = flattenAttr(a.canceledAt)
  if (a.reactivatedAt) out.reactivated_at = flattenAttr(a.reactivatedAt)
  return out
}

/** DslValue → primitive: dates/times to their ISO string (sortable), else the display form. */
function flattenAttr(v: DslValue): unknown {
  switch (v.kind) {
    case 'DateTimeVal':
    case 'DateVal':
    case 'TimeVal':
    case 'StringVal':
    case 'NumberVal':
    case 'BooleanVal':
      return v.value
    default:
      return toDisplayString(v)
  }
}

function parse(sourceText: string): Expression | null {
  try {
    return new Parser(new Lexer(sourceText).tokenize(), sourceText).parseDirective().expression
  } catch {
    return null // not a well-formed directive — leave it alone
  }
}

function evalExpr(executor: Executor, env: Environment, expr: Expression): DslValue | null {
  try {
    // pure recur/escalate/parse_* — evaluate the sub-expression directly (no once/refresh validation needed).
    return executor.evaluate(expr, env)
  } catch {
    return null
  }
}

function toTotalMs(o: DayTimeOffsetVal): number {
  return o.days * 86_400_000 + o.timeMs
}

function toRecurrence(r: RecurVal): Recurrence {
  if (r.rrule !== null) return { kind: 'rrule', rule: r.rrule }
  if (r.after !== null) return { kind: 'afterCompletion', intervalMs: toTotalMs(r.after) }
  return { kind: 'none' }
}

function toStages(e: EscalateVal): Stage[] {
  const stages: Stage[] = []
  if (e.topN) stages.push({ level: AttentionLevel.DeviceTopN, offsetMs: toTotalMs(e.topN) })
  if (e.bleed) stages.push({ level: AttentionLevel.DeviceBleed, offsetMs: toTotalMs(e.bleed) })
  if (e.alarm) stages.push({ level: AttentionLevel.DeviceAlarm, offsetMs: toTotalMs(e.alarm) })
  return stages
}

/** Contextual scheduling diagnostics override cached success when a value cannot be used. */
export function taskAttributeDisplayError(source: string, line: string): string | null {
  const key = /^\{\s*\.(due|start|prominence|resolved_at|canceled_at|reactivated_at)\s*:/.exec(source)?.[1]
  if (!key) return null
  const attrs = extractTaskConfig(source).attrs
  const value = key === 'resolved_at' ? attrs.resolvedAt : key === 'canceled_at' ? attrs.canceledAt : key === 'reactivated_at' ? attrs.reactivatedAt : attrs[key as 'due' | 'start' | 'prominence']
  if (!value) return null // Existing parse/execution diagnostics handle malformed expressions.
  const temporal = (v: DslValue | null) => v?.kind === 'DateVal' || v?.kind === 'DateTimeVal'
  if (key === 'prominence') {
    const level = value.kind === 'StringVal' ? attentionLevelFromSerialized(value.value) : undefined
    return level != null && isRenderTier(level)
      ? null : 'Unrecognized prominence: use "hidden", "dimmed", or "normal".'
  }
  if (key === 'start' && value.kind === 'DayTimeOffsetVal') {
    return temporal(extractTaskConfig(line).attrs.due) ? null : 'relative .start also needs .due to be set'
  }
  return temporal(value) ? null : `Unrecognized ${key}: use a date or datetime${key === 'start' ? ', or a due-relative day/time offset' : ''}.`
}
