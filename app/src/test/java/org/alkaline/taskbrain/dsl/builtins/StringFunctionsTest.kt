package org.alkaline.taskbrain.dsl.builtins

import org.alkaline.taskbrain.dsl.language.Lexer
import org.alkaline.taskbrain.dsl.language.Parser
import org.alkaline.taskbrain.dsl.runtime.Environment
import org.alkaline.taskbrain.dsl.runtime.ExecutionException
import org.alkaline.taskbrain.dsl.runtime.Executor
import org.alkaline.taskbrain.dsl.runtime.values.DslValue
import org.alkaline.taskbrain.dsl.runtime.values.NumberVal
import org.alkaline.taskbrain.dsl.runtime.values.StringVal
import org.alkaline.taskbrain.dsl.runtime.values.UndefinedVal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StringFunctionsTest {

    private fun execute(source: String, env: Environment = Environment()): DslValue {
        val tokens = Lexer(source).tokenize()
        val directive = Parser(tokens, source).parseDirective()
        val executor = Executor()
        return executor.execute(directive, env.withExecutor(executor))
    }

    private fun display(source: String, env: Environment = Environment()): String =
        execute(source, env).toDisplayString()

    // region string()

    @Test fun `string concatenates string literals`() {
        assertEquals("HelloWorld", display("{string(\"Hello\" \"World\")}"))
    }

    @Test fun `string concatenates strings with spaces in them`() {
        assertEquals("Hello World", display("{string(\"Hello \" \"World\")}"))
    }

    @Test fun `string concatenates mixed types`() {
        assertEquals("Count: 42", display("{string(\"Count: \" 42)}"))
    }

    @Test fun `string with single argument`() {
        assertEquals("Hello", display("{string(\"Hello\")}"))
    }

    @Test fun `string with no arguments`() {
        assertEquals("", display("{string()}"))
    }

    @Test fun `string concatenates with commas between args`() {
        assertEquals("abc", display("{string(\"a\", \"b\", \"c\")}"))
    }

    @Test fun `string handles variables`() {
        val env = Environment()
        env.define("name", StringVal("Alice"))
        assertEquals("Hello Alice", display("{string(\"Hello \" name)}", env))
    }

    @Test fun `string evaluates nested calls`() {
        assertEquals("Result: 3", display("{string(\"Result: \" add(1, 2))}"))
    }

    // endregion

    // region maybe()

    @Test fun `maybe returns value when not undefined`() {
        assertEquals("hello", display("{maybe(\"hello\")}"))
    }

    @Test fun `maybe returns empty string for undefined`() {
        val env = Environment()
        env.define("x", UndefinedVal)
        assertEquals("", display("{maybe(x)}", env))
    }

    @Test fun `maybe preserves non-string values`() {
        val result = execute("{maybe(42)}")
        assertTrue(result is NumberVal)
        assertEquals(42.0, (result as NumberVal).value, 0.0)
    }

    @Test fun `maybe throws with no arguments`() {
        assertThrows(ExecutionException::class.java) { execute("{maybe()}") }
    }

    @Test fun `maybe throws with too many arguments`() {
        assertThrows(ExecutionException::class.java) { execute("{maybe(\"a\", \"b\")}") }
    }

    // endregion

    // region run()

    @Test fun `run returns non-lambda value as-is`() {
        assertEquals("42", display("{run(42)}"))
    }

    @Test fun `run invokes zero-param lambda`() {
        assertEquals("3", display("{run({add(1, 2)})}"))
    }

    @Test fun `run throws with no arguments`() {
        assertThrows(ExecutionException::class.java) { execute("{run()}") }
    }

    @Test fun `run throws with too many arguments`() {
        assertThrows(ExecutionException::class.java) { execute("{run(\"a\", \"b\")}") }
    }

    // endregion
}
