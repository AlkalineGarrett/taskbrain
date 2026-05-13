package org.alkaline.taskbrain.dsl.builtins

import org.alkaline.taskbrain.dsl.runtime.ArgSchema
import org.alkaline.taskbrain.dsl.runtime.ArgType
import org.alkaline.taskbrain.dsl.runtime.BuiltinFunction
import org.alkaline.taskbrain.dsl.runtime.BuiltinRegistry
import org.alkaline.taskbrain.dsl.runtime.ExecutionException
import org.alkaline.taskbrain.dsl.runtime.PositionalSpec
import org.alkaline.taskbrain.dsl.runtime.values.DateTimeVal
import org.alkaline.taskbrain.dsl.runtime.values.DateVal
import org.alkaline.taskbrain.dsl.runtime.values.StringVal
import org.alkaline.taskbrain.dsl.runtime.values.TimeVal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeParseException

object DateFunctions {

    fun register(registry: BuiltinRegistry) {
        registry.register(BuiltinFunction(
            name = "date",
            isDynamic = true,
            schema = ArgSchema(),
        ) { _, env ->
            val mockedTime = env.getMockedTime()
            DateVal.of(mockedTime?.toLocalDate() ?: LocalDate.now())
        })
        registry.register(BuiltinFunction(
            name = "datetime",
            isDynamic = true,
            schema = ArgSchema(),
        ) { _, env ->
            val mockedTime = env.getMockedTime()
            DateTimeVal.of(mockedTime ?: LocalDateTime.now())
        })
        registry.register(BuiltinFunction(
            name = "time",
            isDynamic = true,
            schema = ArgSchema(),
        ) { _, env ->
            val mockedTime = env.getMockedTime()
            TimeVal.of(mockedTime?.toLocalTime() ?: LocalTime.now())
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
    }
}
