import { AttentionLevel } from './AttentionLevel'

/**
 * Rule-layer primitives for the unified schedule model (`docs/unified-schedule.md`)
 * plus the pure `levelAt` evaluator. Pure core used by recurring-task reconciliation.
 *
 * A `Stage` is one step of the escalation curve: at `anchor + offsetMs`, attention
 * rises to `level`. `offsetMs` is relative to the occurrence's anchor (its due
 * moment); negative = before due (e.g. `-7_200_000` = two hours before).
 *
 * **Escalation rises from Normal.** The base level of the curve is
 * `AttentionLevel.Normal` — a task with a schedule but no stages is a plain,
 * visible task. Stages only *raise* the level (rising-only; a stage whose level is
 * at or below Normal is a no-op). Below-normal states (`Hidden`, `Dimmed`) come
 * from the `startAfterMs` gate, a manual prominence override, or
 * completion — never from a stage. This is why "due with no reminder = normal"
 * falls out for free.
 *
 * Cross-platform mirror: app/src/main/java/org/alkaline/taskbrain/data/AttentionSchedule.kt.
 */
export interface Stage {
  level: AttentionLevel
  /** Relative to the anchor (due); negative = before due. */
  offsetMs: number
}

/**
 * How an occurrence's anchor repeats. carries the type; the next-occurrence engine is later.
 */
export type Recurrence =
  | { kind: 'none' }
  | { kind: 'rrule'; rule: string }
  | { kind: 'afterCompletion'; intervalMs: number }

/**
 * The escalation curve's value at `nowMs`: the highest stage level among stages
 * whose trigger time `anchorMs + offsetMs` has passed, floored at
 * `AttentionLevel.Normal`. Rising-only and order-independent.
 */
export function escalatedLevel(nowMs: number, anchorMs: number, stages: Stage[]): AttentionLevel {
  let level = AttentionLevel.Normal
  for (const stage of stages) {
    if (anchorMs + stage.offsetMs <= nowMs && stage.level > level) {
      level = stage.level
    }
  }
  return level
}

/**
 * The effective `AttentionLevel` at `nowMs` for an occurrence anchored at
 * `anchorMs`, composing three clamps:
 *
 * 1. **gate** — before `startAfterMs` (if set), the occurrence is `Hidden`.
 * 2. **escalate** — otherwise `escalatedLevel` over `stages`.
 * 3. **resolution** — a `resolved` occurrence is clamped below the device band
 * (capped at Normal): a closed glyph stops escalation everywhere.
 *
 * The manual prominence override (occurrence-state) is intentionally not applied
 * here — prominenceAt applies it separately from device escalation. Pure and total.
 */
export function levelAt(
  nowMs: number,
  anchorMs: number,
  stages: Stage[],
  startAfterMs: number | null,
  resolved: boolean,
): AttentionLevel {
  if (startAfterMs != null && nowMs < startAfterMs) return AttentionLevel.Hidden
  const level = escalatedLevel(nowMs, anchorMs, stages)
  return resolved && level > AttentionLevel.Normal ? AttentionLevel.Normal : level
}

/** Render prominence: start gate, then occurrence override, then escalation capped at Normal. */
export function prominenceAt(
  nowMs: number, anchorMs: number, stages: Stage[], startAfterMs: number | null,
  resolved: boolean, override: AttentionLevel | null,
): AttentionLevel {
  if (startAfterMs != null && nowMs < startAfterMs) return AttentionLevel.Hidden
  if (override != null && override <= AttentionLevel.Normal) return override
  return Math.min(AttentionLevel.Normal, levelAt(nowMs, anchorMs, stages, startAfterMs, resolved))
}
