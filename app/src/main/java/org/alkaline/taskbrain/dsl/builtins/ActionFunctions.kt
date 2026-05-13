package org.alkaline.taskbrain.dsl.builtins

import org.alkaline.taskbrain.dsl.language.StringLiteral
import org.alkaline.taskbrain.dsl.runtime.ArgSchema
import org.alkaline.taskbrain.dsl.runtime.ArgType
import org.alkaline.taskbrain.dsl.runtime.BuiltinFunction
import org.alkaline.taskbrain.dsl.runtime.BuiltinRegistry
import org.alkaline.taskbrain.dsl.runtime.Environment
import org.alkaline.taskbrain.dsl.runtime.ExecutionException
import org.alkaline.taskbrain.dsl.runtime.NamedSpec
import org.alkaline.taskbrain.dsl.runtime.PositionalSpec
import org.alkaline.taskbrain.dsl.runtime.oneOf
import org.alkaline.taskbrain.dsl.runtime.values.AlarmVal
import org.alkaline.taskbrain.dsl.runtime.values.BooleanVal
import org.alkaline.taskbrain.dsl.runtime.values.ButtonVal
import org.alkaline.taskbrain.dsl.runtime.values.LambdaVal
import org.alkaline.taskbrain.dsl.runtime.values.ScheduleFrequency
import org.alkaline.taskbrain.dsl.runtime.values.ScheduleVal
import org.alkaline.taskbrain.dsl.runtime.values.StringVal

object ActionFunctions {

    fun register(registry: BuiltinRegistry) {
        registry.register(BuiltinFunction(
            name = "button",
            schema = ArgSchema(positionals = listOf(
                PositionalSpec("label", ArgType.STRING),
                PositionalSpec("action", ArgType.LAMBDA),
            )),
        ) { b, _ ->
            ButtonVal(b.pos<StringVal>(0).value, b.pos<LambdaVal>(1))
        })

        registry.register(BuiltinFunction(
            name = "alarm",
            schema = ArgSchema(positionals = listOf(PositionalSpec("id", ArgType.STRING))),
        ) { b, _ -> AlarmVal(b.pos<StringVal>(0).value) })

        registry.register(BuiltinFunction(
            name = "recurringAlarm",
            schema = ArgSchema(positionals = listOf(PositionalSpec("id", ArgType.STRING))),
        ) { b, _ -> AlarmVal(b.pos<StringVal>(0).value) })

        registry.register(BuiltinFunction(
            name = "schedule",
            schema = ArgSchema(positionals = listOf(
                PositionalSpec("frequency", oneOf(ArgType.SCHEDULE, ArgType.STRING)),
                PositionalSpec("action", ArgType.LAMBDA),
            )),
        ) { b, _ ->
            val frequencyArg = b.positional[0]
            val action = b.pos<LambdaVal>(1)

            val (frequency, atTime, precise) = when (frequencyArg) {
                is ScheduleVal -> Triple(frequencyArg.frequency, frequencyArg.atTime, frequencyArg.precise)
                is StringVal -> {
                    val freq = ScheduleFrequency.fromIdentifier(frequencyArg.value)
                        ?: throw ExecutionException(
                            "Unknown schedule frequency '${frequencyArg.value}'. " +
                                "Valid options: ${ScheduleFrequency.entries.joinToString { it.identifier }}, " +
                                "or use daily_at(\"HH:mm\"), weekly_at(\"HH:mm\")"
                        )
                    Triple(freq, null, false)
                }
                else -> error("unreachable: schema enforces schedule or string")
            }
            ScheduleVal(frequency, action, atTime, precise)
        })

        ScheduleConstants.register(registry)
    }
}

object ScheduleConstants {

    fun register(registry: BuiltinRegistry) {
        registry.register(BuiltinFunction("daily", schema = ArgSchema()) { _, _ ->
            StringVal(ScheduleFrequency.DAILY.identifier)
        })
        registry.register(BuiltinFunction("hourly", schema = ArgSchema()) { _, _ ->
            StringVal(ScheduleFrequency.HOURLY.identifier)
        })
        registry.register(BuiltinFunction("weekly", schema = ArgSchema()) { _, _ ->
            StringVal(ScheduleFrequency.WEEKLY.identifier)
        })

        registry.register(BuiltinFunction(
            name = "daily_at",
            schema = ArgSchema(
                positionals = listOf(PositionalSpec("time", ArgType.STRING)),
                named = listOf(NamedSpec("precise", ArgType.BOOLEAN, default = BooleanVal(false))),
            ),
        ) { b, _ ->
            val timeStr = b.pos<StringVal>(0).value
            validateTimeFormat(timeStr, "daily_at")
            val precise = b.nmRequired<BooleanVal>("precise").value
            ScheduleVal(ScheduleFrequency.DAILY, createPlaceholderLambda(), timeStr, precise)
        })

        registry.register(BuiltinFunction(
            name = "weekly_at",
            schema = ArgSchema(
                positionals = listOf(PositionalSpec("time", ArgType.STRING)),
                named = listOf(NamedSpec("precise", ArgType.BOOLEAN, default = BooleanVal(false))),
            ),
        ) { b, _ ->
            val timeStr = b.pos<StringVal>(0).value
            validateTimeFormat(timeStr, "weekly_at")
            val precise = b.nmRequired<BooleanVal>("precise").value
            ScheduleVal(ScheduleFrequency.WEEKLY, createPlaceholderLambda(), timeStr, precise)
        })
    }

    private fun validateTimeFormat(time: String, funcName: String) {
        val regex = Regex("""^([01]?\d|2[0-3]):([0-5]\d)$""")
        if (!regex.matches(time)) {
            throw ExecutionException(
                "$funcName() time must be in HH:mm format (24-hour), got \"$time\". " +
                    "Examples: \"09:00\", \"14:30\", \"00:00\""
            )
        }
    }

    private fun createPlaceholderLambda(): LambdaVal = LambdaVal(
        params = emptyList(),
        body = StringLiteral("placeholder", 0),
        capturedEnv = Environment(),
    )
}
