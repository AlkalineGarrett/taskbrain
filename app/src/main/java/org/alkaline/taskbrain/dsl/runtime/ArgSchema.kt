package org.alkaline.taskbrain.dsl.runtime

import org.alkaline.taskbrain.dsl.runtime.ArgType.Companion.ANY
import org.alkaline.taskbrain.dsl.runtime.values.DateTimeVal
import org.alkaline.taskbrain.dsl.runtime.values.DateVal
import org.alkaline.taskbrain.dsl.runtime.values.DslValue
import org.alkaline.taskbrain.dsl.runtime.values.ListVal
import org.alkaline.taskbrain.dsl.runtime.values.StringVal
import org.alkaline.taskbrain.dsl.runtime.values.TimeVal

/**
 * Declarative type specifier for a schema argument.
 *
 * Scalar variants map to a single DslValue kind. Two structured variants:
 *  - [ListOf]  — accepts a [ListVal] whose items are T. A bare T is
 *    auto-promoted to a one-item list (the scalar→list coercion rule).
 *  - [OneOf]   — accepts any of the listed types. No coercion is applied;
 *    the value passes through unchanged.
 *
 * [ANY] accepts every DslValue and is the typed equivalent of the old
 * `args.require(i, name)` callsite.
 */
sealed interface ArgType {
    enum class Kind {
        ANY, NUMBER, STRING, BOOLEAN,
        DATE, TIME, DATETIME, DAY_TIME_OFFSET,
        PATTERN, LAMBDA, NOTE,
        VIEW, LIST, UNDEFINED,
        BUTTON, SCHEDULE, ALARM,
    }

    data class Scalar(val kind: Kind) : ArgType
    data class ListOf(val items: ArgType) : ArgType
    data class OneOf(val options: List<ArgType>) : ArgType

    companion object {
        val ANY: ArgType = Scalar(Kind.ANY)
        val NUMBER: ArgType = Scalar(Kind.NUMBER)
        val STRING: ArgType = Scalar(Kind.STRING)
        val BOOLEAN: ArgType = Scalar(Kind.BOOLEAN)
        val DATE: ArgType = Scalar(Kind.DATE)
        val TIME: ArgType = Scalar(Kind.TIME)
        val DATETIME: ArgType = Scalar(Kind.DATETIME)
        val DAY_TIME_OFFSET: ArgType = Scalar(Kind.DAY_TIME_OFFSET)
        val PATTERN: ArgType = Scalar(Kind.PATTERN)
        val LAMBDA: ArgType = Scalar(Kind.LAMBDA)
        val NOTE: ArgType = Scalar(Kind.NOTE)
        val VIEW: ArgType = Scalar(Kind.VIEW)
        val LIST: ArgType = Scalar(Kind.LIST)
        val UNDEFINED: ArgType = Scalar(Kind.UNDEFINED)
        val BUTTON: ArgType = Scalar(Kind.BUTTON)
        val SCHEDULE: ArgType = Scalar(Kind.SCHEDULE)
        val ALARM: ArgType = Scalar(Kind.ALARM)
    }
}

fun listOfType(items: ArgType): ArgType = ArgType.ListOf(items)
fun oneOf(vararg options: ArgType): ArgType = ArgType.OneOf(options.toList())

data class PositionalSpec(
    val name: String,
    val type: ArgType,
    /** If non-null, the position is optional and this default is used when omitted. */
    val default: DslValue? = null,
)

data class NamedSpec(
    val name: String,
    val type: ArgType,
    /** If non-null, the arg is optional and this default is used when omitted. */
    val default: DslValue? = null,
    /** If true, the arg is optional and missing values are exposed as null. */
    val optional: Boolean = false,
)

data class RestSpec(val name: String? = null, val type: ArgType)

data class ArgSchema(
    /** Fixed-arity positional arguments. */
    val positionals: List<PositionalSpec> = emptyList(),
    /** Variadic tail: trailing positionals beyond [positionals.size] all match this type. */
    val rest: RestSpec? = null,
    /** Named arguments. */
    val named: List<NamedSpec> = emptyList(),
    /** When true, named args not in [named] pass through silently. Default: false (reject). */
    val allowUnknownNamed: Boolean = false,
)

/**
 * The validated, coerced, defaulted arguments produced by [bindArgs].
 *
 * [positional] is in declared order, with defaults filled in for omitted
 * optional positions. [rest] contains only the trailing variadic items
 * (empty if [ArgSchema.rest] is not declared).
 *
 * [named] maps name → value. For [NamedSpec.optional] args without a default,
 * the value is `null` when the caller omitted it.
 */
data class BoundArgs(
    val positional: List<DslValue>,
    val rest: List<DslValue>,
    val named: Map<String, DslValue?>,
) {
    /** Get a positional by index, casting to the schema-promised type. */
    inline fun <reified T : DslValue> pos(index: Int): T = positional[index] as T
    /** Get an optional named arg, casting to the schema-promised type. Returns null when omitted. */
    inline fun <reified T : DslValue> nm(name: String): T? = named[name] as T?
    /** Get a required named arg (declared without `optional`) — the schema guarantees non-null. */
    inline fun <reified T : DslValue> nmRequired(name: String): T = named[name] as T
}

/**
 * Apply a schema to raw arguments. Throws [ExecutionException] with a
 * uniform message format on any validation failure. The returned
 * [BoundArgs] is safe to consume; access via [BoundArgs.pos] /
 * [BoundArgs.nm] / [BoundArgs.nmRequired] is justified by the schema.
 *
 * Scalar→list coercion: when a position or named arg is declared as
 * [ArgType.ListOf]`(T)` and the caller passes a `T` (not a [ListVal]), the
 * binder wraps it as a one-item list before exposing it.
 */
fun bindArgs(funcName: String, args: Arguments, schema: ArgSchema): BoundArgs {
    val positionals = schema.positionals
    val declared = positionals.size
    val hasRest = schema.rest != null
    val given = args.positional.size

    // ---- Positional arity ----
    if (given < declared) {
        for (i in given until declared) {
            val spec = positionals[i]
            if (spec.default == null) {
                val word = if (declared == 1) "argument" else "arguments"
                throw ExecutionException(
                    "'$funcName' requires $declared positional $word, got $given (missing '${spec.name}')"
                )
            }
        }
    }
    if (!hasRest && given > declared) {
        val word = if (declared == 1) "argument" else "arguments"
        throw ExecutionException("'$funcName' takes $declared positional $word, got $given")
    }

    // ---- Positional values + coercion ----
    val boundPositional = ArrayList<DslValue>(declared)
    for (i in 0 until declared) {
        val spec = positionals[i]
        val raw = if (i < given) args.positional[i] else null
        boundPositional.add(
            if (raw == null) spec.default!!
            else coerceAndCheck(funcName, raw, spec.type, "argument '${spec.name}'")
        )
    }

    // ---- Rest ----
    val boundRest: List<DslValue> = if (hasRest && given > declared) {
        val restSpec = schema.rest!!
        val label = restSpec.name?.let { "argument '$it'" } ?: "rest argument"
        val list = ArrayList<DslValue>(given - declared)
        for (i in declared until given) {
            list.add(coerceAndCheck(funcName, args.positional[i], restSpec.type, label))
        }
        list
    } else emptyList()

    // ---- Named ----
    val declaredNamed = schema.named
    val givenNamed = args.named
    val boundNamed: Map<String, DslValue?> = if (declaredNamed.isEmpty() && givenNamed.isEmpty()) {
        emptyMap()
    } else {
        if (!schema.allowUnknownNamed && givenNamed.isNotEmpty()) {
            for (givenName in givenNamed.keys) {
                if (declaredNamed.none { it.name == givenName }) {
                    throw ExecutionException("'$funcName' does not accept named argument '$givenName'")
                }
            }
        }
        val m = HashMap<String, DslValue?>(declaredNamed.size)
        for (spec in declaredNamed) {
            val raw = givenNamed[spec.name]
            if (raw == null) {
                when {
                    spec.default != null -> m[spec.name] = spec.default
                    spec.optional -> m[spec.name] = null
                    else -> throw ExecutionException(
                        "'$funcName' missing required named argument '${spec.name}'"
                    )
                }
                continue
            }
            m[spec.name] = coerceAndCheck(funcName, raw, spec.type, "named argument '${spec.name}'")
        }
        m
    }

    return BoundArgs(boundPositional, boundRest, boundNamed)
}

/**
 * Apply scalar→list coercion if needed, then type-check. Returns the
 * (possibly coerced) value. Throws on type mismatch.
 */
private fun coerceAndCheck(funcName: String, raw: DslValue, type: ArgType, label: String): DslValue {
    if (type is ArgType.ListOf) {
        if (raw !is ListVal) {
            if (matchesType(raw, type.items)) {
                return ListVal(listOf(raw))
            }
            throw ExecutionException(typeError(funcName, label, type, raw))
        }
        // Already a list; validate item types.
        raw.items.forEachIndexed { i, item ->
            if (!matchesType(item, type.items)) {
                throw ExecutionException(
                    "'$funcName' $label list item at index $i must be ${describeType(type.items)}, got ${item.typeName}"
                )
            }
        }
        return raw
    }
    // A temporal value (date/time/datetime) passed where a string is expected
    // coerces to its string form — so `{maybe_new(maybe_content: date)}` and
    // `{new(path: date)}` work without an explicit `string(...)`. Numbers are NOT
    // coerced: a number where a string is expected (e.g. `parse_date(5)`) is a
    // likely mistake and stays a type error.
    if (type is ArgType.Scalar && type.kind == ArgType.Kind.STRING &&
        (raw is DateVal || raw is TimeVal || raw is DateTimeVal)) {
        return StringVal(raw.toDisplayString())
    }

    if (!matchesType(raw, type)) {
        throw ExecutionException(typeError(funcName, label, type, raw))
    }
    return raw
}

private fun matchesType(value: DslValue, type: ArgType): Boolean = when (type) {
    is ArgType.Scalar -> when (type.kind) {
        ArgType.Kind.ANY -> true
        else -> value.typeName == typeNameFor(type.kind)
    }
    is ArgType.ListOf -> value is ListVal
    is ArgType.OneOf -> type.options.any { matchesType(value, it) }
}

private fun typeNameFor(kind: ArgType.Kind): String = when (kind) {
    ArgType.Kind.ANY -> error("typeNameFor called with ANY")
    ArgType.Kind.NUMBER -> "number"
    ArgType.Kind.STRING -> "string"
    ArgType.Kind.BOOLEAN -> "boolean"
    ArgType.Kind.DATE -> "date"
    ArgType.Kind.TIME -> "time"
    ArgType.Kind.DATETIME -> "datetime"
    ArgType.Kind.DAY_TIME_OFFSET -> "day_time_offset"
    ArgType.Kind.PATTERN -> "pattern"
    ArgType.Kind.LAMBDA -> "lambda"
    ArgType.Kind.NOTE -> "note"
    ArgType.Kind.VIEW -> "view"
    ArgType.Kind.LIST -> "list"
    ArgType.Kind.UNDEFINED -> "undefined"
    ArgType.Kind.BUTTON -> "button"
    ArgType.Kind.SCHEDULE -> "schedule"
    ArgType.Kind.ALARM -> "alarm"
}

private fun describeType(type: ArgType): String = when (type) {
    is ArgType.Scalar -> when (type.kind) {
        ArgType.Kind.ANY -> "a value"
        else -> "a ${typeNameFor(type.kind)}"
    }
    is ArgType.ListOf -> "a list of ${describeType(type.items)}"
    is ArgType.OneOf -> type.options.joinToString(" or ") { describeType(it) }
}

private fun typeError(funcName: String, label: String, type: ArgType, got: DslValue): String =
    "'$funcName' $label must be ${describeType(type)}, got ${got.typeName}"
