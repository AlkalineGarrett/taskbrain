package org.alkaline.taskbrain.ui.currentnote.components

import androidx.compose.runtime.mutableStateOf
import com.google.firebase.Timestamp
import org.alkaline.taskbrain.data.*
import org.junit.Assert.*
import org.junit.Test

class AlarmConfigStateTest {
    private val instanceDue = Timestamp(100, 0)
    private val templateDue = Timestamp(200, 0)
    private val instanceStages = Alarm.DEFAULT_STAGES
    private val templateStages = Alarm.DEFAULT_STAGES.map { it.copy(enabled = false) }
    private val alarm = Alarm(id = "instance", recurringAlarmId = "template")
    private val template = RecurringAlarm(id = "template")
    private val enabledConfig = RecurrenceConfig(enabled = true, customInterval = 3)

    private fun state(
        existing: Alarm? = alarm,
        recurring: RecurringAlarm? = template,
        mode: AlarmDialogMode = AlarmDialogMode.INSTANCE,
        config: RecurrenceConfig = enabledConfig,
    ) = AlarmConfigState(
        mutableStateOf(mode), mutableStateOf(instanceDue), mutableStateOf(instanceStages),
        mutableStateOf(templateDue), mutableStateOf(templateStages), mutableStateOf(config),
        mutableStateOf(false), mutableStateOf(true), existing, recurring,
    )

    private data class Save(val route: String, val id: String?, val due: Timestamp?, val stages: List<AlarmStage>, val config: RecurrenceConfig? = null, val propagate: Boolean? = null)
    private fun save(state: AlarmConfigState, optionalCallbacks: Boolean = true): List<Save> {
        val results = mutableListOf<Save>()
        state.dispatchSave(
            onSave = { due, stages -> results += Save("single", null, due, stages) },
            onSaveInstance = if (optionalCallbacks) { a, due, stages, propagate -> results += Save("instance", a.id, due, stages, propagate = propagate) } else null,
            onSaveRecurrenceTemplate = if (optionalCallbacks) { id, due, stages, config, propagate -> results += Save("template", id, due, stages, config, propagate) } else null,
            onSaveRecurring = if (optionalCallbacks) { due, stages, config -> results += Save("create", null, due, stages, config) } else null,
            onEndRecurrence = { results += Save("end", null, null, emptyList()) },
        )
        return results
    }

    @Test fun `switching modes preserves independent due times stages and propagation choices`() {
        val s = state()
        s.setActiveDueTime(Timestamp(300, 0))
        val changed = instanceStages[0].copy(enabled = false)
        s.updateActiveStage(0, changed)
        s.setCrossPropChecked(true)
        s.mode = AlarmDialogMode.RECURRENCE
        assertEquals(templateDue, s.activeDueTime)
        assertEquals(templateStages, s.activeStages)
        assertTrue(s.crossPropChecked)
        s.setActiveDueTime(null)
        s.setCrossPropChecked(false)
        s.mode = AlarmDialogMode.INSTANCE
        assertEquals(Timestamp(300, 0), s.activeDueTime)
        assertEquals(changed, s.activeStages[0])
        assertTrue(s.crossPropChecked)
        s.mode = AlarmDialogMode.RECURRENCE
        assertFalse(s.hasDueTime)
        assertFalse(s.crossPropChecked)
    }

    @Test fun `completed and cancelled alarm forms reject edits in both modes`() {
        for (status in listOf(AlarmStatus.DONE, AlarmStatus.CANCELLED)) {
            for (mode in AlarmDialogMode.values()) {
                val s = state(existing = alarm.copy(status = status), mode = mode)
                val due = s.activeDueTime
                val stages = s.activeStages
                assertFalse(s.formEnabled)
                s.setActiveDueTime(null)
                s.updateActiveStage(0, stages[0].copy(enabled = !stages[0].enabled))
                s.updateRecurrenceConfig(RecurrenceConfig())
                assertEquals(due, s.activeDueTime)
                assertEquals(stages, s.activeStages)
                assertEquals(enabledConfig, s.recurrenceConfig)
            }
        }
    }

    @Test fun `new and pending alarms accept edits`() {
        for (existing in listOf(null, alarm.copy(status = AlarmStatus.PENDING))) {
            val s = state(existing = existing)
            assertTrue(s.formEnabled)
            s.setActiveDueTime(null)
            s.updateRecurrenceConfig(RecurrenceConfig())
            assertFalse(s.hasDueTime)
            assertFalse(s.recurrenceConfig.enabled)
        }
    }

    @Test fun `instance save carries only instance data and its propagation choice`() {
        val s = state()
        s.setCrossPropChecked(true)
        assertEquals(listOf(Save("instance", "instance", instanceDue, instanceStages, propagate = true)), save(s))
    }

    @Test fun `template save carries template data and its propagation choice`() {
        val s = state(mode = AlarmDialogMode.RECURRENCE)
        s.setCrossPropChecked(false)
        s.updateActiveStage(0, templateStages[0].copy(enabled = true))
        assertEquals(listOf(Save("template", "template", templateDue, s.activeStages, enabledConfig, false)), save(s))
    }

    @Test fun `new recurrence uses instance fields with configured recurrence`() {
        val s = state(existing = null, recurring = null)
        assertEquals(listOf(Save("create", null, instanceDue, instanceStages, enabledConfig)), save(s))
    }

    @Test fun `disabling recurrence saves ordinary alarm before ending recurrence`() {
        val s = state(recurring = null, config = RecurrenceConfig())
        assertEquals(listOf(Save("single", null, instanceDue, instanceStages), Save("end", null, null, emptyList())), save(s))
    }

    @Test fun `missing optional callbacks falls back to ordinary save without ending enabled recurrence`() {
        assertEquals(listOf(Save("single", null, instanceDue, instanceStages)), save(state(), optionalCallbacks = false))
    }
}
