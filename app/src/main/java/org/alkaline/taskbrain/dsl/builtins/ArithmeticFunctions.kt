package org.alkaline.taskbrain.dsl.builtins

import org.alkaline.taskbrain.dsl.runtime.ArgSchema
import org.alkaline.taskbrain.dsl.runtime.ArgType
import org.alkaline.taskbrain.dsl.runtime.BuiltinFunction
import org.alkaline.taskbrain.dsl.runtime.BuiltinRegistry
import org.alkaline.taskbrain.dsl.runtime.ExecutionException
import org.alkaline.taskbrain.dsl.runtime.PositionalSpec
import org.alkaline.taskbrain.dsl.runtime.values.NumberVal

object ArithmeticFunctions {

    private val binaryNumberSchema = ArgSchema(positionals = listOf(
        PositionalSpec("a", ArgType.NUMBER),
        PositionalSpec("b", ArgType.NUMBER),
    ))

    fun register(registry: BuiltinRegistry) {
        registry.register(BuiltinFunction("add", schema = binaryNumberSchema) { bound, _ ->
            val a = bound.pos<NumberVal>(0).value
            val b = bound.pos<NumberVal>(1).value
            NumberVal(a + b)
        })
        registry.register(BuiltinFunction("sub", schema = binaryNumberSchema) { bound, _ ->
            val a = bound.pos<NumberVal>(0).value
            val b = bound.pos<NumberVal>(1).value
            NumberVal(a - b)
        })
        registry.register(BuiltinFunction("mul", schema = binaryNumberSchema) { bound, _ ->
            val a = bound.pos<NumberVal>(0).value
            val b = bound.pos<NumberVal>(1).value
            NumberVal(a * b)
        })
        registry.register(BuiltinFunction("div", schema = binaryNumberSchema) { bound, _ ->
            val a = bound.pos<NumberVal>(0).value
            val b = bound.pos<NumberVal>(1).value
            if (b == 0.0) throw ExecutionException("Division by zero")
            NumberVal(a / b)
        })
        registry.register(BuiltinFunction("mod", schema = binaryNumberSchema) { bound, _ ->
            val a = bound.pos<NumberVal>(0).value
            val b = bound.pos<NumberVal>(1).value
            if (b == 0.0) throw ExecutionException("Modulo by zero")
            NumberVal(a % b)
        })
        registry.register(BuiltinFunction(
            "neg",
            schema = ArgSchema(positionals = listOf(PositionalSpec("a", ArgType.NUMBER))),
        ) { bound, _ -> NumberVal(-bound.pos<NumberVal>(0).value) })
    }
}
