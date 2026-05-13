package org.alkaline.taskbrain.dsl.runtime

import org.alkaline.taskbrain.dsl.runtime.values.BooleanVal
import org.alkaline.taskbrain.dsl.runtime.values.DslValue
import org.alkaline.taskbrain.dsl.runtime.values.StringVal

/**
 * Raw container for the positional and named arguments to a function call.
 *
 * Builtin functions don't see this directly — the executor binds them through
 * [bindArgs] (see [ArgSchema]) and the call body operates on a [BoundArgs].
 * This class is still used by value-method dispatch (see MethodHandler /
 * NoteMethodHandler), which is not schema-driven.
 */
data class Arguments(
    val positional: List<DslValue>,
    val named: Map<String, DslValue> = emptyMap()
) {
    operator fun get(index: Int): DslValue? = positional.getOrNull(index)
    operator fun get(name: String): DslValue? = named[name]

    fun require(index: Int, paramName: String = "argument $index"): DslValue =
        positional.getOrNull(index)
            ?: throw ExecutionException("Missing required $paramName")

    val size: Int get() = positional.size

    fun requireExactCount(count: Int, funcName: String) {
        if (size != count) {
            throw ExecutionException("'$funcName' requires $count arguments, got $size")
        }
    }

    fun requireString(index: Int, funcName: String, paramName: String = "argument ${index + 1}"): StringVal {
        val arg = positional.getOrNull(index)
            ?: throw ExecutionException("'$funcName' missing $paramName")
        return arg as? StringVal
            ?: throw ExecutionException("'$funcName' $paramName must be a string, got ${arg.typeName}")
    }

    fun requireBoolean(index: Int, funcName: String, paramName: String = "argument ${index + 1}"): BooleanVal {
        val arg = positional.getOrNull(index)
            ?: throw ExecutionException("'$funcName' missing $paramName")
        return arg as? BooleanVal
            ?: throw ExecutionException("'$funcName' $paramName must be a boolean, got ${arg.typeName}")
    }
}
