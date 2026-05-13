package org.alkaline.taskbrain.dsl.builtins

import org.alkaline.taskbrain.dsl.runtime.ArgSchema
import org.alkaline.taskbrain.dsl.runtime.BuiltinFunction
import org.alkaline.taskbrain.dsl.runtime.BuiltinRegistry
import org.alkaline.taskbrain.dsl.runtime.values.StringVal

object SortConstants {

    const val ASCENDING = "ascending"
    const val DESCENDING = "descending"

    fun register(registry: BuiltinRegistry) {
        registry.register(BuiltinFunction("ascending", schema = ArgSchema()) { _, _ -> StringVal(ASCENDING) })
        registry.register(BuiltinFunction("descending", schema = ArgSchema()) { _, _ -> StringVal(DESCENDING) })
    }
}
