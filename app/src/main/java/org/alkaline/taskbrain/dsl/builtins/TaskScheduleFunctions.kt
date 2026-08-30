package org.alkaline.taskbrain.dsl.builtins

import org.alkaline.taskbrain.dsl.runtime.ArgSchema
import org.alkaline.taskbrain.dsl.runtime.ArgType
import org.alkaline.taskbrain.dsl.runtime.BuiltinFunction
import org.alkaline.taskbrain.dsl.runtime.BuiltinRegistry
import org.alkaline.taskbrain.dsl.runtime.ExecutionException
import org.alkaline.taskbrain.dsl.runtime.NamedSpec
import org.alkaline.taskbrain.dsl.runtime.PositionalSpec
import org.alkaline.taskbrain.dsl.runtime.oneOf
import org.alkaline.taskbrain.dsl.runtime.values.DayTimeOffsetVal
import org.alkaline.taskbrain.dsl.runtime.values.DslValue
import org.alkaline.taskbrain.dsl.runtime.values.EscalateVal
import org.alkaline.taskbrain.dsl.runtime.values.RecurVal
import org.alkaline.taskbrain.dsl.runtime.values.StringVal
import org.alkaline.taskbrain.dsl.runtime.values.UndefinedVal

/**
 * The task-scheduling rule directives — `recur` and `escalate` (Phase 1 of
 * `docs/unified-schedule.md`). Both are **pure** here: they return a rule value
 * ([RecurVal] / [EscalateVal]) and fire nothing. Offset arguments are terse
 * strings interpreted in-builtin (the `schedule`/`daily_at` precedent) or an
 * explicit `day_time_offset(...)` value. Mirrors `web/.../TaskScheduleFunctions.ts`.
 */
object TaskScheduleFunctions {

    private val OFFSET_OR_STRING = oneOf(ArgType.DAY_TIME_OFFSET, ArgType.STRING)

    fun register(registry: BuiltinRegistry) {
        // recur("FREQ=DAILY") — calendar; recur(after: "3d") — completion-anchored.
        // One verb: the anchor source is an argument, never a second directive.
        registry.register(BuiltinFunction(
            name = "recur",
            schema = ArgSchema(
                positionals = listOf(
                    PositionalSpec("rrule", oneOf(ArgType.STRING, ArgType.UNDEFINED), default = UndefinedVal),
                ),
                named = listOf(NamedSpec("after", OFFSET_OR_STRING, optional = true)),
            ),
        ) { bound, _ ->
            val rruleArg = bound.positional[0]
            val afterArg = bound.nm<DslValue>("after")
            val hasRrule = rruleArg !is UndefinedVal
            val hasAfter = afterArg != null
            when {
                hasRrule && hasAfter ->
                    throw ExecutionException("'recur' takes either an rrule or after:, not both")
                hasRrule -> RecurVal((rruleArg as StringVal).value, null)
                hasAfter -> RecurVal(null, interpretOffset("recur", "after", afterArg!!))
                else -> throw ExecutionException("'recur' requires an rrule string or an after: offset")
            }
        })

        // escalate(top_n?, bleed?, alarm?) — each named device level is an offset from {.due}.
        // alarm: "0" = at due. At least one level required.
        registry.register(BuiltinFunction(
            name = "escalate",
            schema = ArgSchema(named = listOf(
                NamedSpec("top_n", OFFSET_OR_STRING, optional = true),
                NamedSpec("bleed", OFFSET_OR_STRING, optional = true),
                NamedSpec("alarm", OFFSET_OR_STRING, optional = true),
            )),
        ) { bound, _ ->
            val topN = bound.nm<DslValue>("top_n")?.let { interpretOffset("escalate", "top_n", it) }
            val bleed = bound.nm<DslValue>("bleed")?.let { interpretOffset("escalate", "bleed", it) }
            val alarm = bound.nm<DslValue>("alarm")?.let { interpretOffset("escalate", "alarm", it) }
            if (topN == null && bleed == null && alarm == null) {
                throw ExecutionException("'escalate' requires at least one of top_n, bleed, alarm")
            }
            EscalateVal(topN, bleed, alarm)
        })
    }

    /** A [DayTimeOffsetVal] passes through; a string is parsed in-builtin (terse form). */
    private fun interpretOffset(fn: String, label: String, v: DslValue): DayTimeOffsetVal = when (v) {
        is DayTimeOffsetVal -> v
        is StringVal -> DayTimeOffsetVal.parse(v.value)
            ?: throw ExecutionException(
                "'$fn' $label: could not parse offset '${v.value}'. Expected e.g. \"-2h\", \"-2d -3h\", or \"0\" (at due)."
            )
        else -> throw ExecutionException("'$fn' $label must be a day_time_offset or string")
    }
}
