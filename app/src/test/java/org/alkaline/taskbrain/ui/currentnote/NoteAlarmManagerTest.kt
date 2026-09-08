package org.alkaline.taskbrain.ui.currentnote

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.google.firebase.Timestamp
import io.mockk.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.alkaline.taskbrain.data.*
import org.alkaline.taskbrain.service.*
import org.alkaline.taskbrain.ui.currentnote.components.RecurrenceConfig
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NoteAlarmManagerTest {
    @get:Rule val instantExecutor = InstantTaskExecutorRule()
    private val repository = mockk<AlarmRepository>()
    private val stateManager = mockk<AlarmStateManager>()
    private val recurringRepository = mockk<RecurringAlarmRepository>()
    private val templateManager = mockk<RecurrenceTemplateManager>()
    private val alarm = Alarm(id = "alarm", branchId = "line", lineContent = "task")
    private val due = Timestamp(200, 0)
    private val stages = Alarm.DEFAULT_STAGES
    private val scheduled = AlarmScheduleResult("alarm", listOf(AlarmType.NOTIFY), emptyList(), false, true)
    private var lines = emptyList<NoteLine>()
    private fun manager(scope: CoroutineScope) = NoteAlarmManager(
        mockk<Application>(), scope, repository, mockk<AlarmScheduler>(), stateManager,
        recurringRepository, templateManager, { "note" }, { lines },
    )

    @Test fun `delete stays pending until persistence finishes and calls completion only on success`() = runTest {
        val gate = CompletableDeferred<Result<Unit>>()
        coEvery { stateManager.delete("alarm") } coAnswers { gate.await() }
        val manager = manager(this)
        var completed = false
        manager.deleteAlarmPermanently("alarm") { completed = true }
        assertEquals(true, manager.isAlarmOperationPending.value)
        runCurrent()
        assertFalse(completed)
        assertEquals(true, manager.isAlarmOperationPending.value)
        gate.complete(Result.success(Unit))
        runCurrent()
        assertTrue(completed)
        assertEquals(false, manager.isAlarmOperationPending.value)
        assertNull(manager.alarmError.value)
        coVerify(exactly = 1) { stateManager.delete("alarm") }
    }

    @Test fun `delete failure clears pending state exposes error and does not notify success`() = runTest {
        val error = IllegalStateException("delete failed")
        coEvery { stateManager.delete("alarm") } returns Result.failure(error)
        val manager = manager(this)
        var completed = false
        manager.deleteAlarmPermanently("alarm") { completed = true }
        runCurrent()
        assertFalse(completed)
        assertEquals(false, manager.isAlarmOperationPending.value)
        assertSame(error, manager.alarmError.value)
        manager.clearAlarmError()
        assertNull(manager.alarmError.value)
    }

    @Test fun `update exposes scheduling failure separately from persistence failure`() = runTest {
        val unscheduled = scheduled.copy(scheduledTriggers = emptyList(), noTriggersConfigured = true)
        coEvery { stateManager.update(alarm, due, stages) } returns Result.success(unscheduled)
        val manager = manager(this)
        manager.updateAlarm(alarm, due, stages)
        runCurrent()
        assertEquals(unscheduled.message, manager.schedulingWarning.value)
        assertNull(manager.alarmError.value)
        manager.clearSchedulingWarning()
        assertNull(manager.schedulingWarning.value)
        val error = IllegalStateException("write failed")
        coEvery { stateManager.update(alarm, due, stages) } returns Result.failure(error)
        manager.updateAlarm(alarm, due, stages)
        runCurrent()
        assertSame(error, manager.alarmError.value)
        assertNull(manager.schedulingWarning.value)
    }

    @Test fun `recurring update without template id delegates to ordinary update`() = runTest {
        coEvery { stateManager.update(alarm, due, stages) } returns Result.success(scheduled)
        val manager = manager(this)
        manager.updateRecurringAlarm(alarm, due, stages, RecurrenceConfig(enabled = true))
        runCurrent()
        coVerify(exactly = 1) { stateManager.update(alarm, due, stages) }
        coVerify(exactly = 0) { recurringRepository.get(any()) }
        assertNull(manager.alarmError.value)
    }

    @Test fun `missing recurrence template stops before changing the instance`() = runTest {
        coEvery { recurringRepository.get("template") } returns Result.success(null)
        val manager = manager(this)
        manager.updateRecurringAlarm(alarm.copy(recurringAlarmId = "template"), due, stages, RecurrenceConfig(enabled = true))
        runCurrent()
        assertEquals("Recurring alarm template not found", manager.alarmError.value?.message)
        coVerify(exactly = 0) { stateManager.update(any(), any(), any()) }
        coVerify(exactly = 0) { recurringRepository.update(any()) }
    }

    @Test fun `template update preserves identity progress and paused status before updating instance`() = runTest {
        val recurring = alarm.copy(recurringAlarmId = "template")
        val original = RecurringAlarm(id = "template", userId = "owner", completionCount = 7,
            lastCompletionDate = Timestamp(50, 0), currentAlarmId = "active", createdAt = Timestamp(10, 0),
            status = RecurringAlarmStatus.PAUSED)
        coEvery { recurringRepository.get("template") } returns Result.success(original)
        val written = slot<RecurringAlarm>()
        coEvery { recurringRepository.update(capture(written)) } returns Result.success(Unit)
        coEvery { stateManager.update(recurring, due, stages) } returns Result.success(scheduled)
        val manager = manager(this)
        manager.updateRecurringAlarm(recurring, due, stages, RecurrenceConfig(enabled = true))
        runCurrent()
        assertEquals(original.id, written.captured.id)
        assertEquals(original.userId, written.captured.userId)
        assertEquals(original.completionCount, written.captured.completionCount)
        assertEquals(original.lastCompletionDate, written.captured.lastCompletionDate)
        assertEquals(original.currentAlarmId, written.captured.currentAlarmId)
        assertEquals(original.createdAt, written.captured.createdAt)
        assertEquals(RecurringAlarmStatus.PAUSED, written.captured.status)
        assertEquals("line", written.captured.branchId)
        coVerifyOrder {
            recurringRepository.update(any())
            stateManager.update(recurring, due, stages)
        }
    }

    @Test fun `disabling recurrence ends the template and a failed template write leaves instance untouched`() = runTest {
        val error = IllegalStateException("template write failed")
        coEvery { recurringRepository.get("template") } returns Result.success(RecurringAlarm(id = "template"))
        val written = slot<RecurringAlarm>()
        coEvery { recurringRepository.update(capture(written)) } returns Result.failure(error)
        val manager = manager(this)
        manager.updateRecurringAlarm(alarm.copy(recurringAlarmId = "template"), due, stages, RecurrenceConfig(enabled = false))
        runCurrent()
        assertEquals(RecurringAlarmStatus.ENDED, written.captured.status)
        assertSame(error, manager.alarmError.value)
        coVerify(exactly = 0) { stateManager.update(any(), any(), any()) }
    }

    @Test fun `instance write failure after template success is surfaced`() = runTest {
        val error = IllegalStateException("instance write failed")
        val recurring = alarm.copy(recurringAlarmId = "template")
        coEvery { recurringRepository.get("template") } returns Result.success(RecurringAlarm(id = "template"))
        coEvery { recurringRepository.update(any()) } returns Result.success(Unit)
        coEvery { stateManager.update(recurring, due, stages) } returns Result.failure(error)
        val manager = manager(this)
        manager.updateRecurringAlarm(recurring, due, stages, RecurrenceConfig(enabled = true))
        runCurrent()
        assertSame(error, manager.alarmError.value)
    }

    @Test fun `alarm loading combines direct and embedded references and drops missing recurring instances`() = runTest {
        lines = listOf(NoteLine(branchId = "line", content = "{alarm(\"direct\")}"))
        val direct = alarm.copy(id = "direct")
        val embedded = alarm.copy(id = "embedded")
        coEvery { repository.getAlarmsByIds(match { it.toSet() == setOf("direct", "embedded") }) } returns Result.success(mapOf("direct" to direct, "embedded" to embedded))
        val currentInstance = alarm.copy(dueTime = Timestamp(100, 0))
        coEvery { repository.getInstancesForRecurring("template") } returns Result.success(listOf(currentInstance))
        coEvery { repository.getInstancesForRecurring("missing") } returns Result.success(emptyList())
        val manager = manager(this)
        val content = listOf("{alarm(\"embedded\")} {recurringAlarm(\"template\")} {recurringAlarm(\"missing\")}")
        manager.loadAlarmStatesForContent(content)
        runCurrent()
        assertEquals(mapOf("direct" to direct, "embedded" to embedded), manager.alarmCache.value)
        assertEquals(mapOf("template" to currentInstance), manager.recurringAlarmCache.value)
        manager.loadAlarmStatesForContent(content)
        runCurrent()
        coVerify(exactly = 1) { repository.getAlarmsByIds(any()) }
        lines = emptyList()
        manager.loadAlarmStatesForContent(emptyList())
        assertEquals(emptyMap<String, Alarm>(), manager.alarmCache.value)
        assertEquals(emptyMap<String, Alarm>(), manager.recurringAlarmCache.value)
    }

    @Test fun `instance-list read failure is distinguishable from an empty successful result`() = runTest {
        val error = IllegalStateException("read failed")
        coEvery { repository.getInstancesForRecurring("template") } returns Result.failure(error)
        val manager = manager(this)
        assertTrue(manager.getInstancesForRecurring("template").isEmpty())
        assertSame(error, manager.alarmError.value)
    }
}
