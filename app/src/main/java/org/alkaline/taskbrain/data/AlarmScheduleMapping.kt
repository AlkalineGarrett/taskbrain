package org.alkaline.taskbrain.data

/**
 * Phase 5 (reroot-first validation, `docs/unified-schedule.md`): a **pure mapping**
 * from the existing alarm data shapes onto the unified-schedule model. Data-shape
 * only — nothing is rerouted onto this yet (that is Phase 8). Its purpose is the
 * conformance oracle (`AlarmConformanceOracleTest`): proving `levelAt` / the
 * `RecurrenceEngine` over the mapped representation reproduce the alarm stack's own
 * stage-firing offsets and recurrence advancement, before Phase 6+ build on the model.
 *
 * **Model-expressibility findings** (the "cheap to change the model now" gate — the
 * abstraction holds):
 *  - `AlarmStage.absoluteTimeOfDay` (a stage that fires at a fixed wall-clock time, e.g.
 *    "notify at 08:00", rather than a due-relative offset) IS expressible by the flat
 *    `Stage.offsetMs` model — it is resolved **per occurrence** to a concrete
 *    anchor-relative offset via the alarm's own DST-aware [AlarmStage.resolveTime]
 *    (which sets `HOUR:MINUTE` in local time on the occurrence's due date, so "08:00"
 *    stays 08:00 wall-clock across a DST transition). The offset a recurring absolute-time
 *    stage produces therefore differs per occurrence — correct, because each date's DST
 *    differs. [toStages] resolves every stage this way; no wall-clock field on `Stage`.
 *  - Snooze / `notifiedStageType` are **delivery-level** (Phase 7 / Phase 9), not
 *    escalation — deliberately outside the escalation oracle's scope.
 */
object AlarmScheduleMapping {

    /**
     * Alarm stage type → unified device tier. The alarm priority order
     * (`SOUND_ALARM > LOCK_SCREEN > NOTIFICATION`) matches the [AttentionLevel] order
     * (`DEVICE_ALARM > DEVICE_BLEED > DEVICE_TOP_N`), which is what makes
     * `escalatedLevel` (max triggered level) reproduce `Alarm.currentTriggeredStage`
     * (max-priority triggered stage).
     */
    fun stageLevel(type: AlarmStageType): AttentionLevel = when (type) {
        AlarmStageType.SOUND_ALARM -> AttentionLevel.DEVICE_ALARM
        AlarmStageType.LOCK_SCREEN -> AttentionLevel.DEVICE_BLEED
        AlarmStageType.NOTIFICATION -> AttentionLevel.DEVICE_TOP_N
    }

    /**
     * The alarm's ENABLED stages as unified [Stage]s, each resolved against this
     * occurrence's [Alarm.dueTime] to a concrete anchor-relative offset via the DST-aware
     * [AlarmStage.resolveTime]: `offsetMs = resolveTime(due) - due`. For an offset-based
     * stage that is just `-offsetMs` (the alarm's "before due"); for an absolute-time
     * stage it is the signed distance from due to that local wall-clock instant. Empty
     * when the alarm has no due (nothing to anchor against).
     */
    fun toStages(alarm: Alarm): List<Stage> {
        val due = alarm.dueTime ?: return emptyList()
        val dueMs = due.toDate().time
        return alarm.enabledStages.map { Stage(stageLevel(it.type), it.resolveTime(due).toDate().time - dueMs) }
    }

    /** A resolved alarm (`DONE` or `CANCELLED`) clamps escalation below the device band (`levelAt`'s `resolved`). */
    fun isResolved(status: AlarmStatus): Boolean =
        status == AlarmStatus.DONE || status == AlarmStatus.CANCELLED

    /** A recurring-alarm template → unified [Recurrence]: `FIXED`→[Recurrence.Rrule], `RELATIVE`→[Recurrence.AfterCompletion]. */
    fun toRecurrence(recurring: RecurringAlarm): Recurrence = when (recurring.recurrenceType) {
        RecurrenceType.FIXED -> recurring.rrule?.let { Recurrence.Rrule(it) } ?: Recurrence.None
        RecurrenceType.RELATIVE -> recurring.relativeIntervalMs?.let { Recurrence.AfterCompletion(it) } ?: Recurrence.None
    }
}
