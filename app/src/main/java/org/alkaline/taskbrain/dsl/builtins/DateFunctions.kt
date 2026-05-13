package org.alkaline.taskbrain.dsl.builtins

import org.alkaline.taskbrain.dsl.runtime.ArgSchema
import org.alkaline.taskbrain.dsl.runtime.ArgType
import org.alkaline.taskbrain.dsl.runtime.BuiltinFunction
import org.alkaline.taskbrain.dsl.runtime.BuiltinRegistry
import org.alkaline.taskbrain.dsl.runtime.ExecutionException
import org.alkaline.taskbrain.dsl.runtime.PositionalSpec
import org.alkaline.taskbrain.dsl.runtime.oneOf
import org.alkaline.taskbrain.dsl.runtime.values.BooleanVal
import org.alkaline.taskbrain.dsl.runtime.values.DateTimeVal
import org.alkaline.taskbrain.dsl.runtime.values.DateVal
import org.alkaline.taskbrain.dsl.runtime.values.NumberVal
import org.alkaline.taskbrain.dsl.runtime.values.StringVal
import org.alkaline.taskbrain.dsl.runtime.values.TimeVal
import org.alkaline.taskbrain.dsl.runtime.values.UndefinedVal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

object DateFunctions {

    fun register(registry: BuiltinRegistry) {
        registry.register(BuiltinFunction(
            name = "date",
            isDynamic = true,
            schema = ArgSchema(),
        ) { _, env ->
            DateVal.of(env.getMockedTime()?.toLocalDate() ?: LocalDate.now())
        })

        // datetime() — current datetime; datetime(date, time) — compose from a date and time.
        registry.register(BuiltinFunction(
            name = "datetime",
            isDynamic = true,
            schema = ArgSchema(positionals = listOf(
                PositionalSpec("date", oneOf(ArgType.DATE, ArgType.UNDEFINED), default = UndefinedVal),
                PositionalSpec("time", oneOf(ArgType.TIME, ArgType.UNDEFINED), default = UndefinedVal),
            )),
        ) { bound, env ->
            val dateGiven = bound.positional[0] !is UndefinedVal
            val timeGiven = bound.positional[1] !is UndefinedVal
            when {
                !dateGiven && !timeGiven ->
                    DateTimeVal.of(env.getMockedTime() ?: LocalDateTime.now())
                dateGiven && timeGiven ->
                    DateTimeVal.of(bound.pos<DateVal>(0).toLocalDate()
                        .atTime(bound.pos<TimeVal>(1).toLocalTime()))
                else -> throw ExecutionException("'datetime' takes 0 or 2 arguments")
            }
        })

        registry.register(BuiltinFunction(
            name = "time",
            isDynamic = true,
            schema = ArgSchema(),
        ) { _, env ->
            TimeVal.of(env.getMockedTime()?.toLocalTime() ?: LocalTime.now())
        })

        registry.register(BuiltinFunction(
            name = "parse_date",
            schema = ArgSchema(positionals = listOf(PositionalSpec("string", ArgType.STRING))),
        ) { bound, _ ->
            val str = bound.pos<StringVal>(0).value
            try {
                DateVal.of(LocalDate.parse(str))
            } catch (e: DateTimeParseException) {
                throw ExecutionException("'parse_date' failed to parse date: '$str'")
            }
        })

        // Accepts "YYYY-MM-DD HH:mm", "YYYY-MM-DD HH:mm:ss", or "YYYY-MM-DDTHH:mm:ss".
        registry.register(BuiltinFunction(
            name = "parse_datetime",
            schema = ArgSchema(positionals = listOf(PositionalSpec("string", ArgType.STRING))),
        ) { bound, _ ->
            val str = bound.pos<StringVal>(0).value
            val match = PARSE_DATETIME_REGEX.matchEntire(str)
                ?: throw ExecutionException(
                    "'parse_datetime' failed to parse: '$str'. Expected format: \"YYYY-MM-DD HH:mm\" or \"YYYY-MM-DDTHH:mm:ss\""
                )
            val datePart = match.groupValues[1]
            val timePart = match.groupValues[2].let { if (it.length == 5) "$it:00" else it }
            DateTimeVal("${datePart}T$timePart")
        })

        registry.register(BuiltinFunction(
            name = "add_days",
            schema = ArgSchema(positionals = listOf(
                PositionalSpec("date", ArgType.DATE),
                PositionalSpec("days", ArgType.NUMBER),
            )),
        ) { bound, _ ->
            val date = bound.pos<DateVal>(0).toLocalDate()
            val n = bound.pos<NumberVal>(1).value.toLong()
            DateVal.of(date.plusDays(n))
        })

        registry.register(BuiltinFunction(
            name = "diff_days",
            schema = ArgSchema(positionals = listOf(
                PositionalSpec("date1", ArgType.DATE),
                PositionalSpec("date2", ArgType.DATE),
            )),
        ) { bound, _ ->
            val d1 = bound.pos<DateVal>(0).toLocalDate()
            val d2 = bound.pos<DateVal>(1).toLocalDate()
            NumberVal(ChronoUnit.DAYS.between(d2, d1).toDouble())
        })

        registry.register(BuiltinFunction(
            name = "before",
            schema = ArgSchema(positionals = listOf(
                PositionalSpec("date1", ArgType.DATE),
                PositionalSpec("date2", ArgType.DATE),
            )),
        ) { bound, _ ->
            BooleanVal(bound.pos<DateVal>(0).toLocalDate().isBefore(bound.pos<DateVal>(1).toLocalDate()))
        })

        registry.register(BuiltinFunction(
            name = "after",
            schema = ArgSchema(positionals = listOf(
                PositionalSpec("date1", ArgType.DATE),
                PositionalSpec("date2", ArgType.DATE),
            )),
        ) { bound, _ ->
            BooleanVal(bound.pos<DateVal>(0).toLocalDate().isAfter(bound.pos<DateVal>(1).toLocalDate()))
        })
    }

    private val PARSE_DATETIME_REGEX = Regex("""^(\d{4}-\d{2}-\d{2})[T ](\d{2}:\d{2}(?::\d{2})?)$""")
}
