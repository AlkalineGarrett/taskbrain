package org.alkaline.taskbrain.dsl.runtime

import org.alkaline.taskbrain.dsl.runtime.values.BooleanVal
import org.alkaline.taskbrain.dsl.runtime.values.DateVal
import org.alkaline.taskbrain.dsl.runtime.values.ListVal
import org.alkaline.taskbrain.dsl.runtime.values.NumberVal
import org.alkaline.taskbrain.dsl.runtime.values.StringVal
import org.alkaline.taskbrain.dsl.runtime.values.UndefinedVal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ArgSchemaTest {

    private fun argsOf(vararg positional: org.alkaline.taskbrain.dsl.runtime.values.DslValue): Arguments =
        Arguments(positional.toList())

    private fun argsWith(
        positional: List<org.alkaline.taskbrain.dsl.runtime.values.DslValue> = emptyList(),
        named: Map<String, org.alkaline.taskbrain.dsl.runtime.values.DslValue> = emptyMap(),
    ): Arguments = Arguments(positional, named)

    @Test
    fun `accepts exact positional count`() {
        val schema = ArgSchema(positionals = listOf(
            PositionalSpec("a", ArgType.NUMBER),
            PositionalSpec("b", ArgType.NUMBER),
        ))
        val bound = bindArgs("add", argsOf(NumberVal(1.0), NumberVal(2.0)), schema)
        assertEquals(listOf<org.alkaline.taskbrain.dsl.runtime.values.DslValue>(NumberVal(1.0), NumberVal(2.0)), bound.positional)
    }

    @Test
    fun `reports missing required positional by name`() {
        val schema = ArgSchema(positionals = listOf(
            PositionalSpec("a", ArgType.NUMBER),
            PositionalSpec("b", ArgType.NUMBER),
        ))
        val ex = assertThrows(ExecutionException::class.java) {
            bindArgs("add", argsOf(NumberVal(1.0)), schema)
        }
        assertTrue(ex.message!!, ex.message!!.contains("requires 2 positional arguments, got 1 (missing 'b')"))
    }

    @Test
    fun `rejects extra positionals when no rest declared`() {
        val schema = ArgSchema(positionals = listOf(PositionalSpec("a", ArgType.NUMBER)))
        val ex = assertThrows(ExecutionException::class.java) {
            bindArgs("neg", argsOf(NumberVal(1.0), NumberVal(2.0)), schema)
        }
        assertTrue(ex.message!!, ex.message!!.contains("takes 1 positional argument, got 2"))
    }

    @Test
    fun `applies default for omitted optional positional`() {
        val schema = ArgSchema(positionals = listOf(
            PositionalSpec("a", ArgType.NUMBER),
            PositionalSpec("b", ArgType.NUMBER, default = NumberVal(10.0)),
        ))
        val bound = bindArgs("f", argsOf(NumberVal(1.0)), schema)
        assertEquals(listOf<org.alkaline.taskbrain.dsl.runtime.values.DslValue>(NumberVal(1.0), NumberVal(10.0)), bound.positional)
    }

    @Test
    fun `reports wrong type with type name`() {
        val schema = ArgSchema(positionals = listOf(PositionalSpec("days", ArgType.NUMBER)))
        val ex = assertThrows(ExecutionException::class.java) {
            bindArgs("add_days", argsOf(StringVal("x")), schema)
        }
        assertTrue(ex.message!!, ex.message!!.contains("argument 'days' must be a number, got string"))
    }

    @Test
    fun `accepts any kind for ANY`() {
        val schema = ArgSchema(positionals = listOf(PositionalSpec("v", ArgType.ANY)))
        assertEquals(StringVal("x"), bindArgs("f", argsOf(StringVal("x")), schema).positional[0])
        assertEquals(UndefinedVal, bindArgs("f", argsOf(UndefinedVal), schema).positional[0])
    }

    @Test
    fun `accepts union member`() {
        val schema = ArgSchema(positionals = listOf(
            PositionalSpec("v", oneOf(ArgType.NUMBER, ArgType.STRING)),
        ))
        assertEquals(StringVal("x"), bindArgs("f", argsOf(StringVal("x")), schema).positional[0])
        assertEquals(NumberVal(1.0), bindArgs("f", argsOf(NumberVal(1.0)), schema).positional[0])
    }

    @Test
    fun `rejects non-union value`() {
        val schema = ArgSchema(positionals = listOf(
            PositionalSpec("v", oneOf(ArgType.NUMBER, ArgType.STRING)),
        ))
        val ex = assertThrows(ExecutionException::class.java) {
            bindArgs("f", argsOf(BooleanVal(true)), schema)
        }
        assertTrue(ex.message!!, ex.message!!.contains("must be a number or a string, got boolean"))
    }

    @Test
    fun `wraps a scalar T as a one-item list of T`() {
        val schema = ArgSchema(positionals = listOf(
            PositionalSpec("items", listOfType(ArgType.NUMBER)),
        ))
        val bound = bindArgs("f", argsOf(NumberVal(42.0)), schema)
        val list = bound.positional[0] as ListVal
        assertEquals(listOf<org.alkaline.taskbrain.dsl.runtime.values.DslValue>(NumberVal(42.0)), list.items)
    }

    @Test
    fun `passes a list of T through unchanged`() {
        val schema = ArgSchema(positionals = listOf(
            PositionalSpec("items", listOfType(ArgType.NUMBER)),
        ))
        val input = ListVal(listOf(NumberVal(1.0), NumberVal(2.0)))
        val bound = bindArgs("f", argsOf(input), schema)
        assertEquals(input, bound.positional[0])
    }

    @Test
    fun `rejects scalar of wrong type for list of T`() {
        val schema = ArgSchema(positionals = listOf(
            PositionalSpec("items", listOfType(ArgType.NUMBER)),
        ))
        val ex = assertThrows(ExecutionException::class.java) {
            bindArgs("f", argsOf(StringVal("x")), schema)
        }
        assertTrue(ex.message!!, ex.message!!.contains("must be a list of a number, got string"))
    }

    @Test
    fun `rejects list with wrong item type`() {
        val schema = ArgSchema(positionals = listOf(
            PositionalSpec("items", listOfType(ArgType.NUMBER)),
        ))
        val ex = assertThrows(ExecutionException::class.java) {
            bindArgs("f", argsOf(ListVal(listOf(NumberVal(1.0), StringVal("x")))), schema)
        }
        assertTrue(ex.message!!, ex.message!!.contains("list item at index 1 must be a number, got string"))
    }

    @Test
    fun `rest collects trailing positionals`() {
        val schema = ArgSchema(rest = RestSpec("parts", ArgType.ANY))
        val bound = bindArgs("string", argsOf(StringVal("a"), NumberVal(1.0)), schema)
        assertEquals(listOf<org.alkaline.taskbrain.dsl.runtime.values.DslValue>(StringVal("a"), NumberVal(1.0)), bound.rest)
        assertEquals(emptyList<org.alkaline.taskbrain.dsl.runtime.values.DslValue>(), bound.positional)
    }

    @Test
    fun `rest type-checks each item`() {
        val schema = ArgSchema(rest = RestSpec("nums", ArgType.NUMBER))
        val ex = assertThrows(ExecutionException::class.java) {
            bindArgs("sum", argsOf(NumberVal(1.0), StringVal("x")), schema)
        }
        assertTrue(ex.message!!, ex.message!!.contains("'nums' must be a number, got string"))
    }

    @Test
    fun `rest empty when no extra args`() {
        val schema = ArgSchema(
            positionals = listOf(PositionalSpec("a", ArgType.NUMBER)),
            rest = RestSpec("tail", ArgType.NUMBER),
        )
        val bound = bindArgs("f", argsOf(NumberVal(1.0)), schema)
        assertEquals(emptyList<org.alkaline.taskbrain.dsl.runtime.values.DslValue>(), bound.rest)
    }

    @Test
    fun `binds named arg with declared type`() {
        val schema = ArgSchema(named = listOf(NamedSpec("path", ArgType.STRING)))
        val bound = bindArgs("new", argsWith(named = mapOf("path" to StringVal("a/b"))), schema)
        assertEquals(StringVal("a/b"), bound.named["path"])
    }

    @Test
    fun `applies named default when omitted`() {
        val schema = ArgSchema(named = listOf(
            NamedSpec("order", ArgType.STRING, default = StringVal("ascending"))
        ))
        val bound = bindArgs("sort", argsWith(), schema)
        assertEquals(StringVal("ascending"), bound.named["order"])
    }

    @Test
    fun `null for optional named arg without default`() {
        val schema = ArgSchema(named = listOf(NamedSpec("where", ArgType.LAMBDA, optional = true)))
        val bound = bindArgs("find", argsWith(), schema)
        assertTrue("where" in bound.named)
        assertNull(bound.named["where"])
    }

    @Test
    fun `coerces a date passed where a string is expected`() {
        val schema = ArgSchema(named = listOf(NamedSpec("maybe_content", ArgType.STRING)))
        val bound = bindArgs("maybe_new", argsWith(named = mapOf("maybe_content" to DateVal("2026-08-13"))), schema)
        assertEquals(StringVal("2026-08-13"), bound.named["maybe_content"])
    }

    @Test
    fun `does NOT coerce a number where a string is expected`() {
        val schema = ArgSchema(named = listOf(NamedSpec("content", ArgType.STRING)))
        val ex = assertThrows(ExecutionException::class.java) {
            bindArgs("new", argsWith(named = mapOf("content" to NumberVal(42.0))), schema)
        }
        assertTrue(ex.message!!, ex.message!!.contains("must be a string"))
    }

    @Test
    fun `still rejects a boolean where a string is expected`() {
        val schema = ArgSchema(named = listOf(NamedSpec("content", ArgType.STRING)))
        val ex = assertThrows(ExecutionException::class.java) {
            bindArgs("new", argsWith(named = mapOf("content" to BooleanVal(true))), schema)
        }
        assertTrue(ex.message!!, ex.message!!.contains("must be a string"))
    }

    @Test
    fun `reports missing required named`() {
        val schema = ArgSchema(named = listOf(NamedSpec("path", ArgType.STRING)))
        val ex = assertThrows(ExecutionException::class.java) {
            bindArgs("new", argsWith(), schema)
        }
        assertTrue(ex.message!!, ex.message!!.contains("missing required named argument 'path'"))
    }

    @Test
    fun `rejects unknown named by default`() {
        val schema = ArgSchema(named = listOf(NamedSpec("path", ArgType.STRING)))
        val ex = assertThrows(ExecutionException::class.java) {
            bindArgs("new", argsWith(named = mapOf("path" to StringVal("p"), "foo" to NumberVal(1.0))), schema)
        }
        assertTrue(ex.message!!, ex.message!!.contains("does not accept named argument 'foo'"))
    }

    @Test
    fun `allows unknown named when allowUnknownNamed`() {
        val schema = ArgSchema(
            named = listOf(NamedSpec("path", ArgType.STRING)),
            allowUnknownNamed = true,
        )
        val bound = bindArgs(
            "f",
            argsWith(named = mapOf("path" to StringVal("p"), "foo" to NumberVal(1.0))),
            schema,
        )
        assertEquals(StringVal("p"), bound.named["path"])
        assertTrue("foo" !in bound.named)
    }

    @Test
    fun `type-checks named arg`() {
        val schema = ArgSchema(named = listOf(NamedSpec("days", ArgType.NUMBER)))
        val ex = assertThrows(ExecutionException::class.java) {
            bindArgs("f", argsWith(named = mapOf("days" to StringVal("x"))), schema)
        }
        assertTrue(ex.message!!, ex.message!!.contains("named argument 'days' must be a number, got string"))
    }

    @Test
    fun `scalar-to-list coerces for named list of T`() {
        val schema = ArgSchema(named = listOf(NamedSpec("items", listOfType(ArgType.STRING))))
        val bound = bindArgs("f", argsWith(named = mapOf("items" to StringVal("one"))), schema)
        val list = bound.named["items"] as ListVal
        assertEquals(listOf<org.alkaline.taskbrain.dsl.runtime.values.DslValue>(StringVal("one")), list.items)
    }
}
