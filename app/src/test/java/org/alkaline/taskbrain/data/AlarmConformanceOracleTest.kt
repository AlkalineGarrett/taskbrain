package org.alkaline.taskbrain.data

import com.google.firebase.Timestamp
import org.alkaline.taskbrain.service.RRuleParser
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.util.Calendar
import java.util.Date
import java.util.TimeZone

/**
 * The Phase-5 conformance oracle (`docs/unified-schedule.md`): proves the unified
 * model reproduces the existing Android alarm stack's behavior via [AlarmScheduleMapping].
 * No live firing changes — this only validates the abstraction before Phase 6+ build on it.
 *
 * Two claims:
 *  1. **Escalation** — `levelAt` over the mapped stages == `Alarm.currentTriggeredStage`
 *     (mapped to a level) at every point on the curve, and the resolution clamp holds.
 *  2. **Recurrence** — `RecurrenceEngine.nextOccurrence` == `RRuleParser.nextOccurrence`
 *     for every alarm RRULE vector, and `AfterCompletion` == the relative-interval advance.
 */
class AlarmConformanceOracleTest {

    private val zone = ZoneId.systemDefault().id
    private val hour = 60 * 60 * 1000L

    // ─────────────────────── Escalation: levelAt ⟺ currentTriggeredStage ───────────────────────

    /** All three default stages enabled at their standard offsets: NOTIFICATION -2h, LOCK_SCREEN -30m, SOUND_ALARM 0. */
    private fun multiStageAlarm(dueMs: Long, status: AlarmStatus = AlarmStatus.PENDING) = Alarm(
        dueTime = Timestamp(Date(dueMs)),
        stages = listOf(
            AlarmStage(AlarmStageType.SOUND_ALARM, offsetMs = 0, enabled = true),
            AlarmStage(AlarmStageType.LOCK_SCREEN, offsetMs = 30 * 60 * 1000L, enabled = true),
            AlarmStage(AlarmStageType.NOTIFICATION, offsetMs = 2 * hour, enabled = true),
        ),
        status = status,
    )

    private fun oracleLevel(alarm: Alarm, nowMs: Long): AttentionLevel = levelAt(
        nowMs = nowMs,
        anchorMs = alarm.dueTime!!.toDate().time,
        stages = AlarmScheduleMapping.toStages(alarm),
        startAfterMs = null,
        resolved = AlarmScheduleMapping.isResolved(alarm.status),
    )

    /** The alarm stack's own answer: its active stage mapped to a level, or NORMAL when nothing has triggered. */
    private fun alarmLevel(alarm: Alarm, nowMs: Long): AttentionLevel =
        alarm.currentTriggeredStage(nowMs)?.let { AlarmScheduleMapping.stageLevel(it.type) } ?: AttentionLevel.NORMAL

    @Test
    fun `levelAt reproduces the alarm's active stage across the escalation curve`() {
        val due = 1_800_000_000_000L
        val alarm = multiStageAlarm(due)
        val points = listOf(
            due - 3 * hour to AttentionLevel.NORMAL,             // before any stage
            due - 2 * hour to AttentionLevel.DEVICE_TOP_N,       // NOTIFICATION fires
            due - hour to AttentionLevel.DEVICE_TOP_N,           // still NOTIFICATION
            due - 30 * 60 * 1000L to AttentionLevel.DEVICE_BLEED, // LOCK_SCREEN fires
            due - 1000L to AttentionLevel.DEVICE_BLEED,          // still LOCK_SCREEN
            due to AttentionLevel.DEVICE_ALARM,                  // SOUND_ALARM fires
            due + hour to AttentionLevel.DEVICE_ALARM,           // still SOUND_ALARM
        )
        for ((now, expected) in points) {
            // Oracle == hand-checked expected == the alarm stack's own decision.
            assertEquals("now=$now", expected, oracleLevel(alarm, now))
            assertEquals("now=$now vs alarm", alarmLevel(alarm, now), oracleLevel(alarm, now))
        }
    }

    @Test
    fun `a resolved alarm clamps below the device band`() {
        val due = 1_800_000_000_000L
        for (status in listOf(AlarmStatus.DONE, AlarmStatus.CANCELLED)) {
            // Even at/after due, a closed alarm shows no device escalation.
            assertEquals(AttentionLevel.NORMAL, oracleLevel(multiStageAlarm(due, status), due + hour))
        }
    }

    @Test
    fun `only enabled stages escalate — the default alarm sounds only at due`() {
        val due = 1_800_000_000_000L
        val alarm = Alarm(dueTime = Timestamp(Date(due))) // DEFAULT_STAGES: only SOUND_ALARM enabled
        assertEquals(AttentionLevel.NORMAL, oracleLevel(alarm, due - hour))
        assertEquals(AttentionLevel.DEVICE_ALARM, oracleLevel(alarm, due))
    }

    @Test
    fun `stage type maps to the matching device tier, preserving priority order`() {
        assertEquals(AttentionLevel.DEVICE_ALARM, AlarmScheduleMapping.stageLevel(AlarmStageType.SOUND_ALARM))
        assertEquals(AttentionLevel.DEVICE_BLEED, AlarmScheduleMapping.stageLevel(AlarmStageType.LOCK_SCREEN))
        assertEquals(AttentionLevel.DEVICE_TOP_N, AlarmScheduleMapping.stageLevel(AlarmStageType.NOTIFICATION))
        // The `escalatedLevel` (max level) ⟺ `currentTriggeredStage` (max priority) equivalence the
        // whole oracle rests on holds ONLY if priority order == level order. Enforce it, so a future
        // reorder of AlarmStageType.priority OR the AttentionLevel enum fails loudly here.
        assertEquals(
            AlarmStageType.entries.sortedBy { it.priority },
            AlarmStageType.entries.sortedBy { AlarmScheduleMapping.stageLevel(it) },
        )
    }

    @Test
    fun `absolute-time stage resolves to the local wall-clock time, tolerant of DST`() {
        val prevTz = TimeZone.getDefault()
        try {
            // LA springs forward on 2026-03-08. Take a due date on each side of the transition:
            // March 7 is PST, March 9 is PDT — an "08:00" stage must resolve to 08:00 LOCAL on both,
            // which a fixed ms-offset couldn't do (it would drift an hour across the boundary).
            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
            for (day in listOf(7, 9)) {
                val due = Calendar.getInstance().apply { clear(); set(2026, Calendar.MARCH, day, 12, 0, 0) }.time
                val alarm = Alarm(
                    dueTime = Timestamp(due),
                    stages = listOf(AlarmStage(AlarmStageType.SOUND_ALARM, absoluteTimeOfDay = TimeOfDay(8, 0), enabled = true)),
                )
                // The single resolved stage triggers at anchor + offset = the 08:00-local instant.
                val triggerMs = due.time + AlarmScheduleMapping.toStages(alarm).single().offsetMs
                val triggerCal = Calendar.getInstance().apply { timeInMillis = triggerMs }
                assertEquals("day $day hour", 8, triggerCal.get(Calendar.HOUR_OF_DAY))
                assertEquals("day $day date", day, triggerCal.get(Calendar.DAY_OF_MONTH))
                // levelAt over the resolved stage reproduces the alarm at that instant.
                assertEquals(alarmLevel(alarm, triggerMs), oracleLevel(alarm, triggerMs))
                assertEquals(AttentionLevel.DEVICE_ALARM, oracleLevel(alarm, triggerMs))
            }
        } finally {
            TimeZone.setDefault(prevTz)
        }
    }

    // ─────────────────────── Recurrence: RecurrenceEngine ⟺ RRuleParser ───────────────────────

    private fun cal(year: Int, month: Int, day: Int): Date =
        Calendar.getInstance().apply { clear(); set(year, month - 1, day, 9, 0, 0) }.time

    @Test
    fun `RecurrenceEngine reproduces RRuleParser for every alarm RRULE vector`() {
        val vectors = listOf(
            "FREQ=DAILY" to cal(2026, 3, 10),
            "FREQ=DAILY;INTERVAL=3" to cal(2026, 3, 10),
            "FREQ=WEEKLY" to cal(2026, 3, 10),
            "FREQ=MONTHLY" to cal(2026, 3, 10),
            "FREQ=MONTHLY" to cal(2026, 1, 31),          // month-end clamp (→ Feb 28)
            "FREQ=WEEKLY;BYDAY=MO,WE,FR" to cal(2026, 3, 10), // in-week (Tue → Wed)
            "FREQ=WEEKLY;BYDAY=MO,WE" to cal(2026, 3, 13),    // wrap to next week (Fri → Mon)
        )
        for ((rrule, after) in vectors) {
            val expected = RRuleParser.nextOccurrence(rrule, after)!!.time
            val actual = RecurrenceEngine.nextOccurrence(
                AlarmScheduleMapping.toRecurrence(RecurringAlarm(recurrenceType = RecurrenceType.FIXED, rrule = rrule)),
                after.time,
                zone,
            )
            assertEquals("rrule=$rrule after=$after", expected, actual)
        }
    }

    @Test
    fun `RELATIVE recurring maps to after-completion and advances by the interval`() {
        val intervalMs = 3 * 24 * hour // 3 days
        val recurrence = AlarmScheduleMapping.toRecurrence(
            RecurringAlarm(recurrenceType = RecurrenceType.RELATIVE, relativeIntervalMs = intervalMs),
        )
        assertEquals(Recurrence.AfterCompletion(intervalMs), recurrence)
        // The alarm stack's `lastCompletion + relativeIntervalMs` == the model's next after-completion anchor.
        val completionMs = 1_800_000_000_000L
        assertEquals(completionMs + intervalMs, RecurrenceEngine.nextOccurrence(recurrence, completionMs, zone))
    }
}
