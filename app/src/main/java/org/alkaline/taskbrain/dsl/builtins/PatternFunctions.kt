package org.alkaline.taskbrain.dsl.builtins

import org.alkaline.taskbrain.dsl.runtime.ArgSchema
import org.alkaline.taskbrain.dsl.runtime.ArgType
import org.alkaline.taskbrain.dsl.runtime.BuiltinFunction
import org.alkaline.taskbrain.dsl.runtime.BuiltinRegistry
import org.alkaline.taskbrain.dsl.runtime.PositionalSpec
import org.alkaline.taskbrain.dsl.runtime.values.BooleanVal
import org.alkaline.taskbrain.dsl.runtime.values.PatternVal
import org.alkaline.taskbrain.dsl.runtime.values.StringVal

object PatternFunctions {

    fun register(registry: BuiltinRegistry) {
        registry.register(BuiltinFunction(
            name = "matches",
            schema = ArgSchema(positionals = listOf(
                PositionalSpec("string", ArgType.STRING),
                PositionalSpec("pattern", ArgType.PATTERN),
            )),
        ) { bound, _ ->
            BooleanVal(bound.pos<PatternVal>(1).matches(bound.pos<StringVal>(0).value))
        })
    }
}
