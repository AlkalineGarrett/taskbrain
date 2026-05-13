package org.alkaline.taskbrain.dsl.builtins

import org.alkaline.taskbrain.dsl.language.Lexer
import org.alkaline.taskbrain.dsl.language.Parser
import org.alkaline.taskbrain.dsl.runtime.Environment
import org.alkaline.taskbrain.dsl.runtime.ExecutionException
import org.alkaline.taskbrain.dsl.runtime.Executor
import org.alkaline.taskbrain.dsl.runtime.values.BooleanVal
import org.alkaline.taskbrain.dsl.runtime.values.DateTimeVal
import org.alkaline.taskbrain.dsl.runtime.values.DateVal
import org.alkaline.taskbrain.dsl.runtime.values.DslValue
import org.alkaline.taskbrain.dsl.runtime.values.NumberVal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class DateFunctionsExtendedTest {

    private fun execute(source: String, env: Environment = Environment()): DslValue {
        val tokens = Lexer(source).tokenize()
        val directive = Parser(tokens, source).parseDirective()
        val executor = Executor()
        return executor.execute(directive, env.withExecutor(executor))
    }

    // region add_days

    @Test fun `add_days adds positive days`() {
        val result = execute("[add_days(parse_date(\"2024-01-15\"), 5)]")
        assertTrue(result is DateVal)
        assertEquals("2024-01-20", (result as DateVal).value)
    }

    @Test fun `add_days subtracts days with negative number`() {
        val result = execute("[add_days(parse_date(\"2024-01-15\"), sub(0, 5))]")
        assertTrue(result is DateVal)
        assertEquals("2024-01-10", (result as DateVal).value)
    }

    @Test fun `add_days handles month boundary`() {
        val result = execute("[add_days(parse_date(\"2024-01-30\"), 3)]")
        assertEquals("2024-02-02", (result as DateVal).value)
    }

    @Test fun `add_days handles year boundary`() {
        val result = execute("[add_days(parse_date(\"2024-12-30\"), 5)]")
        assertEquals("2025-01-04", (result as DateVal).value)
    }

    @Test fun `add_days throws for non-date first arg`() {
        assertThrows(ExecutionException::class.java) { execute("[add_days(\"2024-01-15\", 5)]") }
    }

    @Test fun `add_days throws for non-number second arg`() {
        assertThrows(ExecutionException::class.java) { execute("[add_days(parse_date(\"2024-01-15\"), \"5\")]") }
    }

    // endregion

    // region diff_days

    @Test fun `diff_days returns positive difference`() {
        val result = execute("[diff_days(parse_date(\"2024-01-20\"), parse_date(\"2024-01-15\"))]")
        assertTrue(result is NumberVal)
        assertEquals(5.0, (result as NumberVal).value, 0.0)
    }

    @Test fun `diff_days returns negative difference`() {
        val result = execute("[diff_days(parse_date(\"2024-01-15\"), parse_date(\"2024-01-20\"))]")
        assertEquals(-5.0, (result as NumberVal).value, 0.0)
    }

    @Test fun `diff_days returns 0 for same date`() {
        val result = execute("[diff_days(parse_date(\"2024-01-15\"), parse_date(\"2024-01-15\"))]")
        assertEquals(0.0, (result as NumberVal).value, 0.0)
    }

    @Test fun `diff_days throws for non-date args`() {
        assertThrows(ExecutionException::class.java) { execute("[diff_days(\"2024-01-15\", \"2024-01-20\")]") }
    }

    // endregion

    // region before

    @Test fun `before returns true when first date is earlier`() {
        val result = execute("[before(parse_date(\"2024-01-15\"), parse_date(\"2024-01-20\"))]")
        assertTrue(result is BooleanVal)
        assertEquals(true, (result as BooleanVal).value)
    }

    @Test fun `before returns false when first date is later`() {
        val result = execute("[before(parse_date(\"2024-01-20\"), parse_date(\"2024-01-15\"))]")
        assertEquals(false, (result as BooleanVal).value)
    }

    @Test fun `before returns false for same date`() {
        val result = execute("[before(parse_date(\"2024-01-15\"), parse_date(\"2024-01-15\"))]")
        assertEquals(false, (result as BooleanVal).value)
    }

    @Test fun `before throws for non-date args`() {
        assertThrows(ExecutionException::class.java) { execute("[before(\"2024-01-15\", \"2024-01-20\")]") }
    }

    // endregion

    // region after

    @Test fun `after returns true when first date is later`() {
        val result = execute("[after(parse_date(\"2024-01-20\"), parse_date(\"2024-01-15\"))]")
        assertEquals(true, (result as BooleanVal).value)
    }

    @Test fun `after returns false when first date is earlier`() {
        val result = execute("[after(parse_date(\"2024-01-15\"), parse_date(\"2024-01-20\"))]")
        assertEquals(false, (result as BooleanVal).value)
    }

    @Test fun `after returns false for same date`() {
        val result = execute("[after(parse_date(\"2024-01-15\"), parse_date(\"2024-01-15\"))]")
        assertEquals(false, (result as BooleanVal).value)
    }

    // endregion

    // region datetime(date, time) constructor

    @Test fun `datetime combines date and time into datetime`() {
        val env = Environment().withMockedTime(LocalDateTime.of(2025, 6, 15, 10, 30, 45))
        val result = execute("[once[datetime(date, time)]]", env)
        assertTrue(result is DateTimeVal)
        assertEquals("2025-06-15T10:30:45", (result as DateTimeVal).value)
    }

    @Test fun `datetime throws for non-date first arg`() {
        assertThrows(ExecutionException::class.java) { execute("[datetime(\"2024-01-15\", time)]") }
    }

    @Test fun `datetime throws for non-time second arg`() {
        val env = Environment().withMockedTime(LocalDateTime.of(2025, 1, 1, 0, 0, 0))
        assertThrows(ExecutionException::class.java) {
            execute("[once[datetime(date, \"10:00\")]]", env)
        }
    }

    @Test fun `datetime throws for wrong argument count`() {
        val env = Environment().withMockedTime(LocalDateTime.of(2025, 1, 1, 0, 0, 0))
        assertThrows(ExecutionException::class.java) {
            execute("[once[datetime(date)]]", env)
        }
    }

    // endregion

    // region parse_datetime

    @Test fun `parse_datetime parses ISO datetime with T separator`() {
        val result = execute("[parse_datetime(\"2024-01-15T14:30:00\")]")
        assertTrue(result is DateTimeVal)
        assertEquals("2024-01-15T14:30:00", (result as DateTimeVal).value)
    }

    @Test fun `parse_datetime parses datetime with space separator`() {
        val result = execute("[parse_datetime(\"2024-01-15 14:30\")]")
        assertEquals("2024-01-15T14:30:00", (result as DateTimeVal).value)
    }

    @Test fun `parse_datetime parses datetime with seconds`() {
        val result = execute("[parse_datetime(\"2024-01-15 14:30:45\")]")
        assertEquals("2024-01-15T14:30:45", (result as DateTimeVal).value)
    }

    @Test fun `parse_datetime throws for invalid format`() {
        assertThrows(ExecutionException::class.java) { execute("[parse_datetime(\"not a date\")]") }
    }

    @Test fun `parse_datetime throws for date-only string`() {
        assertThrows(ExecutionException::class.java) { execute("[parse_datetime(\"2024-01-15\")]") }
    }

    @Test fun `parse_datetime throws for non-string argument`() {
        assertThrows(ExecutionException::class.java) { execute("[parse_datetime(42)]") }
    }

    // endregion
}
