package org.alkaline.taskbrain.dsl.directives

import org.alkaline.taskbrain.dsl.runtime.values.NumberVal
import org.alkaline.taskbrain.dsl.runtime.values.StringVal
import org.alkaline.taskbrain.dsl.runtime.values.ViewVal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectiveResultTest {

    // region Success factory

    @Test
    fun `success creates result with serialized value`() {
        val result = DirectiveResult.success(NumberVal(42.0))

        assertNotNull(result.result)
        assertNull(result.error)
        assertTrue(result.collapsed)
    }

    @Test
    fun `success respects collapsed parameter`() {
        val expanded = DirectiveResult.success(NumberVal(42.0), collapsed = false)
        assertFalse(expanded.collapsed)
    }

    @Test
    fun `success serializes number correctly`() {
        val result = DirectiveResult.success(NumberVal(42.0))
        val value = result.toValue()

        assertTrue(value is NumberVal)
        assertEquals(42.0, (value as NumberVal).value, 0.0)
    }

    @Test
    fun `success serializes string correctly`() {
        val result = DirectiveResult.success(StringVal("hello"))
        val value = result.toValue()

        assertTrue(value is StringVal)
        assertEquals("hello", (value as StringVal).value)
    }

    // endregion

    // region Failure factory

    @Test
    fun `failure creates result with error message`() {
        val result = DirectiveResult.failure("Something went wrong")

        assertNull(result.result)
        assertEquals("Something went wrong", result.error)
        assertTrue(result.collapsed)
    }

    @Test
    fun `failure respects collapsed parameter`() {
        val expanded = DirectiveResult.failure("error", collapsed = false)
        assertFalse(expanded.collapsed)
    }

    @Test
    fun `failure toValue returns null`() {
        val result = DirectiveResult.failure("error")
        assertNull(result.toValue())
    }

    // endregion

    // region toValue

    @Test
    fun `toValue returns null for null result`() {
        val result = DirectiveResult(result = null)
        assertNull(result.toValue())
    }

    @Test
    fun `toValue returns null for invalid serialized data`() {
        val result = DirectiveResult(result = mapOf("type" to "unknown", "value" to "x"))
        assertNull(result.toValue())
    }

    @Test
    fun `toValue deserializes number`() {
        val result = DirectiveResult(result = mapOf("type" to "number", "value" to 42.0))
        val value = result.toValue()

        assertTrue(value is NumberVal)
        assertEquals(42.0, (value as NumberVal).value, 0.0)
    }

    @Test
    fun `toValue deserializes string`() {
        val result = DirectiveResult(result = mapOf("type" to "string", "value" to "hello"))
        val value = result.toValue()

        assertTrue(value is StringVal)
        assertEquals("hello", (value as StringVal).value)
    }

    // endregion

    // region shouldShowGenericEditRow

    // Regression: a BROKEN view directive (invalid note id → execution error, no
    // ViewVal) used to be indistinguishable from a healthy view to the main
    // editor's edit-row gate, which detected "view" off the source text and
    // suppressed the generic edit row. The rich ViewDirectiveInlineContent only
    // renders for a healthy ViewVal, so the broken view showed the red error
    // overlay with NO edit row — tapping it expanded to a blank, uneditable gap
    // and you couldn't fix the bad id. It must show the generic edit row.
    @Test
    fun `broken view directive when expanded shows the generic edit row`() {
        val broken = DirectiveResult.failure("Invalid note: xaohhpvcpJWuWIWOcDdu", collapsed = false)
        assertTrue(broken.shouldShowGenericEditRow())
    }

    @Test
    fun `healthy expanded view directive suppresses the generic edit row`() {
        // It hosts its own edit row inside ViewDirectiveInlineContent.
        val healthyView = DirectiveResult.success(ViewVal(emptyList()), collapsed = false)
        assertFalse(healthyView.shouldShowGenericEditRow())
    }

    @Test
    fun `expanded computed directive shows the generic edit row`() {
        val computed = DirectiveResult.success(NumberVal(42.0), collapsed = false)
        assertTrue(computed.shouldShowGenericEditRow())
    }

    @Test
    fun `collapsed directive never shows the generic edit row`() {
        assertFalse(DirectiveResult.success(ViewVal(emptyList())).shouldShowGenericEditRow())
        assertFalse(DirectiveResult.failure("Invalid note: bad").shouldShowGenericEditRow())
        assertFalse(DirectiveResult.success(NumberVal(42.0)).shouldShowGenericEditRow())
    }

    // endregion

    // region invalid-reference display cleanup

    // A broken view/hopper over an unresolvable id surfaces "Invalid note: <id>"
    // (or, once DirectiveFinder wraps it, "Execution error: Invalid note: <id>").
    // The overlay/edit row must show a clean "[invalid note]", not the raw id.

    @Test
    fun `toDisplayString cleans an invalid-note reference to the friendly label`() {
        val dr = DirectiveResult.failure("Invalid note: abc123")
        assertEquals(DirectiveResult.INVALID_NOTE_DISPLAY, dr.toDisplayString())
    }

    @Test
    fun `toDisplayString cleans an invalid-branch reference too`() {
        val dr = DirectiveResult.failure("Invalid branch: child-xyz")
        assertEquals(DirectiveResult.INVALID_NOTE_DISPLAY, dr.toDisplayString())
    }

    @Test
    fun `toDisplayString cleans the doubly-prefixed wrapped invalid-note error`() {
        val dr = DirectiveResult.failure("Execution error: Invalid note: abc123")
        assertEquals(DirectiveResult.INVALID_NOTE_DISPLAY, dr.toDisplayString())
    }

    @Test
    fun `toDisplayString passes other errors through with the Error prefix`() {
        val dr = DirectiveResult.failure("bad input")
        assertEquals("Error: bad input", dr.toDisplayString())
    }

    @Test
    fun `displayError returns the friendly label for an unresolvable reference`() {
        assertEquals(DirectiveResult.INVALID_NOTE_DISPLAY, DirectiveResult.failure("Invalid note: z").displayError)
    }

    @Test
    fun `displayError passes other errors through unchanged`() {
        assertEquals("bad input", DirectiveResult.failure("bad input").displayError)
    }

    @Test
    fun `displayError is null when there is no error`() {
        assertNull(DirectiveResult.success(NumberVal(1.0)).displayError)
    }

    @Test
    fun `isInvalidReferenceError matches note and branch but not unrelated errors`() {
        assertTrue(DirectiveResult.isInvalidReferenceError("Invalid note: x"))
        assertTrue(DirectiveResult.isInvalidReferenceError("Invalid branch: y"))
        assertTrue(DirectiveResult.isInvalidReferenceError("Execution error: Invalid note: x"))
        assertFalse(DirectiveResult.isInvalidReferenceError("Circular view dependency: a"))
    }

    // endregion

    // region hashDirective

    @Test
    fun `hashDirective produces consistent hash`() {
        val hash1 = DirectiveResult.hashDirective("{42}")
        val hash2 = DirectiveResult.hashDirective("{42}")

        assertEquals(hash1, hash2)
    }

    @Test
    fun `hashDirective produces different hashes for different input`() {
        val hash1 = DirectiveResult.hashDirective("{42}")
        val hash2 = DirectiveResult.hashDirective("{43}")

        assertNotEquals(hash1, hash2)
    }

    @Test
    fun `hashDirective produces 16 character hex string`() {
        val hash = DirectiveResult.hashDirective("{42}")

        assertEquals(16, hash.length)
        assertTrue(hash.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `hashDirective handles empty string`() {
        val hash = DirectiveResult.hashDirective("")
        assertEquals(16, hash.length)
    }

    @Test
    fun `hashDirective handles unicode`() {
        val hash = DirectiveResult.hashDirective("{\"日本語\"}")
        assertEquals(16, hash.length)
    }

    @Test
    fun `hashDirective matches web implementation`() {
        // Known FNV-1a 64-bit values verified against TypeScript implementation
        assertEquals("a430d84680aabd0b", DirectiveResult.hashDirective("hello"))
        assertEquals("11cfc5a73ae59ce5", DirectiveResult.hashDirective("[test]"))
    }

    // endregion

    // region Data class defaults

    @Test
    fun `default constructor sets collapsed to true`() {
        val result = DirectiveResult()
        assertTrue(result.collapsed)
    }

    @Test
    fun `default constructor sets null values`() {
        val result = DirectiveResult()
        assertNull(result.result)
        assertNull(result.executedAt)
        assertNull(result.error)
    }

    // endregion
}
