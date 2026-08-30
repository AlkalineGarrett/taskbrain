import { AttentionLevel } from '../data/AttentionLevel'
import type { Recurrence, Stage } from '../data/AttentionSchedule'
import { findDirectives } from './directives/DirectiveFinder'
import type { Directive, Expression } from './language/Expression'
import { Lexer } from './language/Lexer'
import { Parser } from './language/Parser'
import { Executor } from './runtime/Executor'
import type { DayTimeOffsetVal, DslValue, EscalateVal, RecurVal } from './runtime/DslValue'

/**
 * The four occurrence-state attributes read off a task line's text — the parsed
 * DSL values, not yet interpreted (Phase 1 is inert). `start` may be a DateVal,
 * DateTimeVal, or DayTimeOffsetVal; `prominence` a StringVal; `due`/`resolvedAt`
 * a DateTimeVal. Kept as DslValue so no meaning is baked in early.
 */
export interface TaskAttrs {
  due: DslValue | null
  start: DslValue | null
  prominence: DslValue | null
  resolvedAt: DslValue | null
}

/**
 * A task line's scheduling configuration, projected onto the Phase-0 types
 * (Recurrence / Stage) plus the raw occurrence attributes and the leading glyph.
 */
export interface TaskConfig {
  recurrence: Recurrence
  stages: Stage[]
  attrs: TaskAttrs
  glyph: string | null
}

const TASK_GLYPHS = new Set(['☐', '☑', '⊡', '⊘'])
const ATTR_KEYS = new Set(['due', 'start', 'prominence', 'resolved_at'])

/**
 * Parse a task line's text into a TaskConfig (Phase 1 of docs/unified-schedule.md).
 *
 * Pure and side-effect-free: it reuses the normal findDirectives → parseDirective
 * pipeline and executes only the pure rule directives (recur/escalate) and the
 * attribute value expressions (parse_datetime(…) etc.). It never routes an
 * assignment through setProperty (the inert no-op), so nothing mutates and nothing
 * fires. Unrelated or malformed directives are ignored, not errored on.
 *
 * Mirrors Android `TaskConfigExtractor.extractTaskConfig`; the day/time offset is
 * collapsed to flat milliseconds (`toTotalMs`) to fit the Phase-0 flat `offsetMs`
 * model — lossy across DST, revisited when the runner lands.
 */
export function extractTaskConfig(lineText: string): TaskConfig {
  const firstChar = lineText.trimStart().charAt(0)
  const glyph = TASK_GLYPHS.has(firstChar) ? firstChar : null

  let recurrence: Recurrence = { kind: 'none' }
  let stages: Stage[] = []
  let due: DslValue | null = null
  let start: DslValue | null = null
  let prominence: DslValue | null = null
  let resolvedAt: DslValue | null = null
  const executor = new Executor()

  for (const found of findDirectives(lineText)) {
    const directive = parse(found.sourceText)
    if (!directive) continue
    const expr = directive.expression
    if (expr.kind === 'CallExpr' && expr.name === 'recur') {
      const v = evalDirective(executor, directive)
      if (v && v.kind === 'RecurVal') recurrence = toRecurrence(v)
    } else if (expr.kind === 'CallExpr' && expr.name === 'escalate') {
      const v = evalDirective(executor, directive)
      if (v && v.kind === 'EscalateVal') stages = toStages(v)
    } else if (expr.kind === 'Assignment') {
      const target = expr.target
      if (target.kind === 'PropertyAccess' && target.target.kind === 'CurrentNoteRef' && ATTR_KEYS.has(target.property)) {
        const v = evalDirective(executor, wrap(expr.value, found.sourceText))
        if (!v) continue
        switch (target.property) {
          case 'due': due = v; break
          case 'start': start = v; break
          case 'prominence': prominence = v; break
          case 'resolved_at': resolvedAt = v; break
        }
      }
    }
  }

  return { recurrence, stages, attrs: { due, start, prominence, resolvedAt }, glyph }
}

function parse(sourceText: string): Directive | null {
  try {
    return new Parser(new Lexer(sourceText).tokenize(), sourceText).parseDirective()
  } catch {
    return null // not a well-formed directive — leave it alone
  }
}

function wrap(expression: Expression, sourceText: string): Directive {
  return { expression, sourceText, startPosition: 0 }
}

function evalDirective(executor: Executor, directive: Directive): DslValue | null {
  try {
    // recur/escalate/parse_* are synchronous builtins, so execute returns a DslValue directly.
    return executor.execute(directive)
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
