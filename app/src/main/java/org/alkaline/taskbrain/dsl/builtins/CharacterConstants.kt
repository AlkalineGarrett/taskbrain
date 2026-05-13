package org.alkaline.taskbrain.dsl.builtins

import org.alkaline.taskbrain.dsl.runtime.ArgSchema
import org.alkaline.taskbrain.dsl.runtime.BuiltinFunction
import org.alkaline.taskbrain.dsl.runtime.BuiltinRegistry
import org.alkaline.taskbrain.dsl.runtime.values.StringVal

/**
 * Character constant functions for mobile-friendly string building.
 *
 * Since Mindl has no escape sequences in strings (to make typing on mobile
 * easier), special characters are inserted using these constant functions.
 */
object CharacterConstants {

    fun register(registry: BuiltinRegistry) {
        charConstants.forEach { registry.register(it) }
    }

    private fun charConstant(name: String, value: String) = BuiltinFunction(
        name = name,
        schema = ArgSchema(),
    ) { _, _ -> StringVal(value) }

    private val charConstants = listOf(
        charConstant("qt", "\""),
        charConstant("nl", "\n"),
        charConstant("tab", "\t"),
        charConstant("ret", "\r"),
    )
}
