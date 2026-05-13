package org.alkaline.taskbrain.dsl.builtins

import org.alkaline.taskbrain.dsl.language.Lexer
import org.alkaline.taskbrain.dsl.language.Parser
import org.alkaline.taskbrain.dsl.runtime.Environment
import org.alkaline.taskbrain.dsl.runtime.ExecutionException
import org.alkaline.taskbrain.dsl.runtime.Executor
import org.alkaline.taskbrain.dsl.runtime.values.DslValue
import org.alkaline.taskbrain.dsl.runtime.values.ScheduleFrequency
import org.alkaline.taskbrain.dsl.runtime.values.ScheduleVal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class AtFunctionTest {

    private fun execute(source: String, env: Environment = Environment()): DslValue {
        val tokens = Lexer(source).tokenize()
        val directive = Parser(tokens, source).parseDirective()
        val executor = Executor()
        return executor.execute(directive, env.withExecutor(executor))
    }

    @Test fun `at creates one-time schedule from datetime`() {
        val result = execute("[at(parse_datetime(\"2026-03-07 09:00\"))]")
        assertTrue(result is ScheduleVal)
        val sched = result as ScheduleVal
        assertEquals(ScheduleFrequency.ONCE, sched.frequency)
        assertEquals("2026-03-07T09:00:00", sched.atTime)
    }

    @Test fun `at works with datetime constructor`() {
        val env = Environment().withMockedTime(LocalDateTime.of(2026, 3, 7, 9, 0, 0))
        val result = execute("[once[at(datetime(date, time))]]", env)
        assertTrue(result is ScheduleVal)
        val sched = result as ScheduleVal
        assertEquals(ScheduleFrequency.ONCE, sched.frequency)
        assertEquals("2026-03-07T09:00:00", sched.atTime)
    }

    @Test fun `at displays one-time schedule`() {
        val result = execute("[at(parse_datetime(\"2026-03-07 09:00\"))]")
        assertEquals("[Schedule: once at 2026-03-07T09:00:00]", result.toDisplayString())
    }

    @Test fun `at throws for non-datetime argument`() {
        assertThrows(ExecutionException::class.java) { execute("[at(\"2026-03-07\")]") }
    }

    @Test fun `at throws for date argument`() {
        assertThrows(ExecutionException::class.java) { execute("[at(parse_date(\"2026-03-07\"))]") }
    }

    @Test fun `at works in schedule context`() {
        val result = execute("[schedule(at(parse_datetime(\"2026-03-07 09:00\")), [add(1, 2)])]")
        assertTrue(result is ScheduleVal)
        assertEquals(ScheduleFrequency.ONCE, (result as ScheduleVal).frequency)
    }
}
