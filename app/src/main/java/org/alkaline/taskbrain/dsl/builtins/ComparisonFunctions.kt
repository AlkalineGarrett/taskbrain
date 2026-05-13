package org.alkaline.taskbrain.dsl.builtins

import org.alkaline.taskbrain.dsl.runtime.ArgSchema
import org.alkaline.taskbrain.dsl.runtime.ArgType
import org.alkaline.taskbrain.dsl.runtime.BuiltinFunction
import org.alkaline.taskbrain.dsl.runtime.BuiltinRegistry
import org.alkaline.taskbrain.dsl.runtime.ExecutionException
import org.alkaline.taskbrain.dsl.runtime.PositionalSpec
import org.alkaline.taskbrain.dsl.runtime.values.BooleanVal
import org.alkaline.taskbrain.dsl.runtime.values.DateTimeVal
import org.alkaline.taskbrain.dsl.runtime.values.DateVal
import org.alkaline.taskbrain.dsl.runtime.values.DslValue
import org.alkaline.taskbrain.dsl.runtime.values.NumberVal
import org.alkaline.taskbrain.dsl.runtime.values.StringVal
import org.alkaline.taskbrain.dsl.runtime.values.TimeVal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Comparison and logical builtin functions.
 *
 * Supports comparing numbers, strings, dates, times, and datetimes.
 * Also provides logical operators for boolean operations.
 */
object ComparisonFunctions {

    private val twoAny = ArgSchema(positionals = listOf(
        PositionalSpec("a", ArgType.ANY),
        PositionalSpec("b", ArgType.ANY),
    ))

    private val twoBool = ArgSchema(positionals = listOf(
        PositionalSpec("a", ArgType.BOOLEAN),
        PositionalSpec("b", ArgType.BOOLEAN),
    ))

    fun register(registry: BuiltinRegistry) {
        registry.register(BuiltinFunction(
            name = "if",
            schema = ArgSchema(positionals = listOf(
                PositionalSpec("condition", ArgType.BOOLEAN),
                PositionalSpec("then", ArgType.ANY),
                PositionalSpec("else", ArgType.ANY),
            )),
        ) { bound, _ ->
            if (bound.pos<BooleanVal>(0).value) bound.positional[1] else bound.positional[2]
        })
        registry.register(BuiltinFunction("eq", schema = twoAny) { b, _ ->
            BooleanVal(compareValues(b.positional[0], b.positional[1]) == 0)
        })
        registry.register(BuiltinFunction("ne", schema = twoAny) { b, _ ->
            BooleanVal(compareValues(b.positional[0], b.positional[1]) != 0)
        })
        registry.register(BuiltinFunction("gt", schema = twoAny) { b, _ ->
            BooleanVal(compareValues(b.positional[0], b.positional[1]) > 0)
        })
        registry.register(BuiltinFunction("lt", schema = twoAny) { b, _ ->
            BooleanVal(compareValues(b.positional[0], b.positional[1]) < 0)
        })
        registry.register(BuiltinFunction("gte", schema = twoAny) { b, _ ->
            BooleanVal(compareValues(b.positional[0], b.positional[1]) >= 0)
        })
        registry.register(BuiltinFunction("lte", schema = twoAny) { b, _ ->
            BooleanVal(compareValues(b.positional[0], b.positional[1]) <= 0)
        })
        registry.register(BuiltinFunction("and", schema = twoBool) { b, _ ->
            BooleanVal(b.pos<BooleanVal>(0).value && b.pos<BooleanVal>(1).value)
        })
        registry.register(BuiltinFunction("or", schema = twoBool) { b, _ ->
            BooleanVal(b.pos<BooleanVal>(0).value || b.pos<BooleanVal>(1).value)
        })
        registry.register(BuiltinFunction(
            "not",
            schema = ArgSchema(positionals = listOf(PositionalSpec("a", ArgType.BOOLEAN))),
        ) { b, _ -> BooleanVal(!b.pos<BooleanVal>(0).value) })
    }

    /**
     * Compare two DslValues and return:
     * - negative if a < b
     * - zero if a == b
     * - positive if a > b
     *
     * Handles mixed types by coercing strings to temporal types when appropriate.
     */
    fun compareValues(a: DslValue, b: DslValue): Int {
        val (normA, normB) = normalizeForComparison(a, b)

        return when {
            normA is NumberVal && normB is NumberVal ->
                normA.value.compareTo(normB.value)
            normA is StringVal && normB is StringVal ->
                normA.value.compareTo(normB.value)
            normA is BooleanVal && normB is BooleanVal ->
                normA.value.compareTo(normB.value)
            normA is DateVal && normB is DateVal ->
                normA.value.compareTo(normB.value)
            normA is TimeVal && normB is TimeVal ->
                normA.value.compareTo(normB.value)
            normA is DateTimeVal && normB is DateTimeVal ->
                normA.value.compareTo(normB.value)
            else -> throw ExecutionException("Cannot compare ${a.typeName} with ${b.typeName}")
        }
    }

    private fun normalizeForComparison(a: DslValue, b: DslValue): Pair<DslValue, DslValue> = when {
        a is DateVal && b is StringVal -> a to parseAsDate(b.value)
        a is StringVal && b is DateVal -> parseAsDate(a.value) to b
        a is TimeVal && b is StringVal -> a to parseAsTime(b.value)
        a is StringVal && b is TimeVal -> parseAsTime(a.value) to b
        a is DateTimeVal && b is StringVal -> a to parseAsDateTime(b.value)
        a is StringVal && b is DateTimeVal -> parseAsDateTime(a.value) to b
        else -> a to b
    }

    private fun parseAsDate(str: String): DateVal = try {
        DateVal.of(LocalDate.parse(str))
    } catch (e: Exception) {
        throw ExecutionException("Cannot parse '$str' as a date")
    }

    private fun parseAsTime(str: String): TimeVal = try {
        TimeVal.of(LocalTime.parse(str))
    } catch (e: Exception) {
        throw ExecutionException("Cannot parse '$str' as a time")
    }

    private fun parseAsDateTime(str: String): DateTimeVal = try {
        DateTimeVal.of(LocalDateTime.parse(str))
    } catch (e: Exception) {
        throw ExecutionException("Cannot parse '$str' as a datetime")
    }
}
