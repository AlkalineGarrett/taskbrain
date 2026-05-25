package org.alkaline.taskbrain.dsl.builtins

import org.alkaline.taskbrain.dsl.runtime.ArgSchema
import org.alkaline.taskbrain.dsl.runtime.ArgType
import org.alkaline.taskbrain.dsl.runtime.BuiltinFunction
import org.alkaline.taskbrain.dsl.runtime.BuiltinRegistry
import org.alkaline.taskbrain.dsl.runtime.Environment
import org.alkaline.taskbrain.dsl.runtime.ExecutionException
import org.alkaline.taskbrain.dsl.runtime.NamedSpec
import org.alkaline.taskbrain.dsl.runtime.PositionalSpec
import org.alkaline.taskbrain.dsl.runtime.RestSpec
import org.alkaline.taskbrain.dsl.runtime.listOfType
import org.alkaline.taskbrain.dsl.runtime.values.BooleanVal
import org.alkaline.taskbrain.dsl.runtime.values.DateTimeVal
import org.alkaline.taskbrain.dsl.runtime.values.DateVal
import org.alkaline.taskbrain.dsl.runtime.values.DslValue
import org.alkaline.taskbrain.dsl.runtime.values.LambdaVal
import org.alkaline.taskbrain.dsl.runtime.values.ListVal
import org.alkaline.taskbrain.dsl.runtime.values.NoteVal
import org.alkaline.taskbrain.dsl.runtime.values.NumberVal
import org.alkaline.taskbrain.dsl.runtime.values.StringVal
import org.alkaline.taskbrain.dsl.runtime.values.TimeVal
import org.alkaline.taskbrain.dsl.runtime.values.UndefinedVal

/**
 * List-related builtin functions: list(), sort(), first()
 */
object ListFunctions {

    fun register(registry: BuiltinRegistry) {
        registry.register(BuiltinFunction(
            name = "list",
            schema = ArgSchema(rest = RestSpec("items", ArgType.ANY)),
        ) { bound, _ -> ListVal(bound.rest.toList()) })

        registry.register(BuiltinFunction(
            name = "sort",
            schema = ArgSchema(
                positionals = listOf(PositionalSpec("list", listOfType(ArgType.ANY))),
                named = listOf(
                    NamedSpec("key", ArgType.LAMBDA, optional = true),
                    NamedSpec("order", ArgType.STRING, default = StringVal(SortConstants.ASCENDING)),
                ),
            ),
        ) { bound, env ->
            val list = bound.pos<ListVal>(0)
            val keyLambda = bound.nm<LambdaVal>("key")
            val order = bound.nmRequired<StringVal>("order").value.lowercase()
            val isDescending = when (order) {
                SortConstants.ASCENDING -> false
                SortConstants.DESCENDING -> true
                else -> throw ExecutionException(
                    "'sort' order must be 'ascending' or 'descending', got '$order'"
                )
            }
            val sorted = sortList(list.items, keyLambda, env)
            ListVal(if (isDescending) sorted.reversed() else sorted)
        })

        registry.register(BuiltinFunction(
            name = "first",
            schema = ArgSchema(positionals = listOf(
                PositionalSpec("list", listOfType(ArgType.ANY)),
            )),
        ) { bound, _ ->
            bound.pos<ListVal>(0).items.firstOrNull() ?: UndefinedVal
        })
    }

    private fun sortList(
        items: List<DslValue>,
        keyLambda: LambdaVal?,
        env: Environment
    ): List<DslValue> {
        if (items.isEmpty()) return items
        return if (keyLambda != null) {
            val executor = env.getExecutor()
                ?: throw ExecutionException("'sort' key: requires an executor in the environment")
            items.map { it to executor.invokeLambda(keyLambda, listOf(it)) }
                .sortedWith { (_, k1), (_, k2) -> compareValues(k1, k2) }
                .map { it.first }
        } else {
            items.sortedWith { a, b -> compareValues(a, b) }
        }
    }

    /**
     * Compare two DslValues for sorting with type precedence.
     */
    internal fun compareValues(a: DslValue, b: DslValue): Int {
        if (a is UndefinedVal && b is UndefinedVal) return 0
        if (a is UndefinedVal) return -1
        if (b is UndefinedVal) return 1
        return when {
            a is NumberVal && b is NumberVal -> a.value.compareTo(b.value)
            a is StringVal && b is StringVal -> a.value.compareTo(b.value)
            a is BooleanVal && b is BooleanVal -> a.value.compareTo(b.value)
            a is DateVal && b is DateVal -> a.value.compareTo(b.value)
            a is TimeVal && b is TimeVal -> a.value.compareTo(b.value)
            a is DateTimeVal && b is DateTimeVal -> a.value.compareTo(b.value)
            a is NoteVal && b is NoteVal -> compareNotes(a, b)
            a is ListVal && b is ListVal -> compareLists(a, b)
            else -> typePrecedence(a).compareTo(typePrecedence(b))
        }
    }

    private fun compareNotes(a: NoteVal, b: NoteVal): Int {
        val pathCompare = a.note.path.compareTo(b.note.path)
        if (pathCompare != 0) return pathCompare
        val nameA = a.note.selfLine.lines().firstOrNull() ?: ""
        val nameB = b.note.selfLine.lines().firstOrNull() ?: ""
        val nameCompare = nameA.compareTo(nameB)
        if (nameCompare != 0) return nameCompare
        return a.note.id.compareTo(b.note.id)
    }

    private fun compareLists(a: ListVal, b: ListVal): Int {
        val sizeCompare = a.size.compareTo(b.size)
        if (sizeCompare != 0) return sizeCompare
        for (i in 0 until a.size) {
            val elemCompare = compareValues(a.items[i], b.items[i])
            if (elemCompare != 0) return elemCompare
        }
        return 0
    }

    private fun typePrecedence(value: DslValue): Int = when (value) {
        is UndefinedVal -> 0
        is BooleanVal -> 1
        is NumberVal -> 2
        is StringVal -> 3
        is DateVal -> 4
        is TimeVal -> 5
        is DateTimeVal -> 6
        is NoteVal -> 7
        is ListVal -> 8
        else -> 9
    }
}
