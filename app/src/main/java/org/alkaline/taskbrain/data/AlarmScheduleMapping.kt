package org.alkaline.taskbrain.data

/**
 * Pure mapping from Android alarm data to the unified attention/recurrence model.
 * The conformance oracle checks equivalent stage times and recurrence advancement.
 * The active alarm driver still uses the separate alarm stack.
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
