package org.alkaline.taskbrain.data

/**
 * Rule-layer primitives for the unified schedule model (`docs/unified-schedule.md`)
 * plus the pure `levelAt` evaluator. Pure core used by recurring-task reconciliation.
 *
 * A [Stage] is one step of the escalation curve: at `anchor + offsetMs`, attention
 * rises to [Stage.level]. `offsetMs` is relative to the occurrence's anchor (its
 * due moment); negative = before due (e.g. `-7_200_000` = two hours before).
 *
 * **Escalation rises from NORMAL.** The base level of the curve is
 * [AttentionLevel.NORMAL] — a task with a schedule but no stages is a plain,
 * visible task. Stages only *raise* the level (rising-only; a stage whose level is
 * at or below NORMAL is a no-op). Below-normal states (`HIDDEN`, `DIMMED`) come
 * from the [startAfterMs] gate, a manual prominence override, or
 * completion — never from a stage. This is why "due with no reminder = normal"
 * falls out for free.
 *
 * Cross-platform mirror: web/src/data/AttentionSchedule.ts.
 */
data class Stage(val level: AttentionLevel, val offsetMs: Long)

/**
 * How an occurrence's anchor repeats. carries the type; the next-occurrence engine is later.
 */
sealed interface Recurrence {
    data object None : Recurrence
    /** Calendar-anchored, via an RRULE string (`FREQ=DAILY`, ...). */
    data class Rrule(val rule: String) : Recurrence
    /** Completion-anchored — the next anchor is `intervalMs` after resolution. */
    data class AfterCompletion(val intervalMs: Long) : Recurrence
}

/**
 * The escalation curve's value at [nowMs]: the highest [Stage.level] among stages
 * whose trigger time `anchorMs + offsetMs` has passed, floored at
 * [AttentionLevel.NORMAL]. Rising-only and order-independent.
 */
fun escalatedLevel(nowMs: Long, anchorMs: Long, stages: List<Stage>): AttentionLevel {
    var level = AttentionLevel.NORMAL
    for (stage in stages) {
        if (anchorMs + stage.offsetMs <= nowMs && stage.level > level) {
            level = stage.level
        }
    }
    return level
}

/**
 * The effective [AttentionLevel] at [nowMs] for an occurrence anchored at
 * [anchorMs], composing three clamps:
 *
 * 1. **gate** — before [startAfterMs] (if set), the occurrence is [AttentionLevel.HIDDEN].
 * 2. **escalate** — otherwise [escalatedLevel] over [stages].
 * 3. **resolution** — a [resolved] occurrence is clamped below the device band
 * (capped at NORMAL): a closed glyph stops escalation everywhere.
 *
 * The manual prominence override (occurrence-state) is intentionally not applied
 * here — prominenceAt applies it separately from device escalation. Pure and total.
 */
fun levelAt(
    nowMs: Long,
    anchorMs: Long,
    stages: List<Stage>,
    startAfterMs: Long?,
    resolved: Boolean,
): AttentionLevel {
    if (startAfterMs != null && nowMs < startAfterMs) return AttentionLevel.HIDDEN
    val level = escalatedLevel(nowMs, anchorMs, stages)
    return if (resolved && level > AttentionLevel.NORMAL) AttentionLevel.NORMAL else level
}

/** Render prominence: start gate, then occurrence override, then escalation capped at Normal. */
fun prominenceAt(
    nowMs: Long, anchorMs: Long, stages: List<Stage>, startAfterMs: Long?,
    resolved: Boolean, override: AttentionLevel?,
): AttentionLevel {
    if (startAfterMs != null && nowMs < startAfterMs) return AttentionLevel.HIDDEN
    if (override != null && override <= AttentionLevel.NORMAL) return override
    return minOf(AttentionLevel.NORMAL, levelAt(nowMs, anchorMs, stages, startAfterMs, resolved))
}
