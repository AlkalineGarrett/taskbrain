package org.alkaline.taskbrain.dsl.directives

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import org.alkaline.taskbrain.dsl.runtime.NoteContext
import org.alkaline.taskbrain.dsl.runtime.NoteOperations
import org.alkaline.taskbrain.dsl.runtime.values.NumberVal
import org.alkaline.taskbrain.dsl.runtime.values.StringVal
import org.alkaline.taskbrain.testutil.testNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledDirectiveExecutorTest {
    @Test fun `invokes the scheduled action and returns its result`() {
        val value = executeScheduledDirective("{schedule(daily, {add(2, 3)})}", NoteContext())
        assertEquals(5.0, (value as NumberVal).value, 0.0)
    }

    @Test fun `action resolves the owning note from the captured context`() {
        val owner = testNote(id = "owner", text = "Owner title\nChild")
        val value = executeScheduledDirective("{schedule(daily, {.name})}", NoteContext(currentNote = owner))
        assertEquals("Owner title", (value as StringVal).value)
    }

    @Test fun `action performs its mutation exactly once using the supplied operations`() {
        val owner = testNote(id = "owner", text = "Task")
        val operations = mockk<NoteOperations>()
        coEvery { operations.appendToNote("owner", "done") } returns owner
        executeScheduledDirective(
            "{schedule(daily, {.append(\"done\")})}",
            NoteContext(currentNote = owner, noteOperations = operations),
        )
        coVerify(exactly = 1) { operations.appendToNote("owner", "done") }
    }

    @Test fun `non-schedule results retain the caller-visible error`() {
        val error = assertThrows(IllegalStateException::class.java) {
            executeScheduledDirective("{42}", NoteContext())
        }
        assertEquals("Directive did not produce ScheduleVal: NumberVal", error.message)
    }

    @Test fun `action failures propagate so callers cannot record a successful execution`() {
        val error = assertThrows(Exception::class.java) {
            executeScheduledDirective("{schedule(daily, {unknown_function()})}", NoteContext())
        }
        assertTrue(error.message.orEmpty().contains("unknown_function"))
    }
}
