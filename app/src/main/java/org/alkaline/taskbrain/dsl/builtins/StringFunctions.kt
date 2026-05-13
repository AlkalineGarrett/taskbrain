package org.alkaline.taskbrain.dsl.builtins

import org.alkaline.taskbrain.dsl.runtime.ArgSchema
import org.alkaline.taskbrain.dsl.runtime.ArgType
import org.alkaline.taskbrain.dsl.runtime.BuiltinFunction
import org.alkaline.taskbrain.dsl.runtime.BuiltinRegistry
import org.alkaline.taskbrain.dsl.runtime.ExecutionException
import org.alkaline.taskbrain.dsl.runtime.PositionalSpec
import org.alkaline.taskbrain.dsl.runtime.RestSpec
import org.alkaline.taskbrain.dsl.runtime.values.LambdaVal
import org.alkaline.taskbrain.dsl.runtime.values.StringVal
import org.alkaline.taskbrain.dsl.runtime.values.UndefinedVal

/**
 * String / general-purpose builtins.
 *
 * - `string(...)` — concatenate display strings of any number of args.
 * - `maybe(x)`    — return `""` if `x` is undefined, otherwise return `x` as-is.
 * - `run(x)`      — invoke `x` if it is a lambda; otherwise return `x`.
 */
object StringFunctions {

    fun register(registry: BuiltinRegistry) {
        registry.register(BuiltinFunction(
            name = "string",
            schema = ArgSchema(rest = RestSpec("parts", ArgType.ANY)),
        ) { bound, _ -> StringVal(bound.rest.joinToString("") { it.toDisplayString() }) })

        registry.register(BuiltinFunction(
            name = "maybe",
            schema = ArgSchema(positionals = listOf(PositionalSpec("value", ArgType.ANY))),
        ) { bound, _ ->
            val v = bound.positional[0]
            if (v is UndefinedVal) StringVal("") else v
        })

        registry.register(BuiltinFunction(
            name = "run",
            schema = ArgSchema(positionals = listOf(PositionalSpec("deferred", ArgType.ANY))),
        ) { bound, env ->
            val v = bound.positional[0]
            if (v !is LambdaVal) v
            else {
                val executor = env.getExecutor()
                    ?: throw ExecutionException("'run' requires an executor context")
                val fillerArgs = if (v.params.isEmpty()) emptyList() else v.params.map { UndefinedVal }
                executor.invokeLambda(v, fillerArgs)
            }
        })
    }
}
