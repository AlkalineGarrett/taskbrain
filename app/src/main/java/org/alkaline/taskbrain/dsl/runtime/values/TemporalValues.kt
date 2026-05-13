package org.alkaline.taskbrain.dsl.runtime.values

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

private val ISO_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
private val ISO_DATETIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

private inline fun <T> requireParseable(value: String, typeName: String, format: String, parser: (String) -> T): T = try {
    parser(value)
} catch (e: Exception) {
    throw IllegalArgumentException("$typeName must be ISO-8601 ($format), got '$value'", e)
}

/**
 * A date value stored as an ISO-8601 string ("YYYY-MM-DD").
 *
 * Matches the web `DateVal`'s shape so directive output is identical across platforms.
 * The constructor validates that the string is a parseable ISO local date.
 */
data class DateVal(val value: String) : DslValue() {
    private val parsed: LocalDate = requireParseable(value, "DateVal", "YYYY-MM-DD", LocalDate::parse)

    override val typeName: String = "date"
    override fun toDisplayString(): String = value
    override fun serializeValue(): Any = value

    fun toLocalDate(): LocalDate = parsed

    companion object {
        fun of(date: LocalDate): DateVal = DateVal(date.format(DateTimeFormatter.ISO_LOCAL_DATE))
    }
}

/**
 * A time value stored as an ISO-8601 string ("HH:mm:ss"). Always includes seconds.
 */
data class TimeVal(val value: String) : DslValue() {
    private val parsed: LocalTime = requireParseable(value, "TimeVal", "HH:mm:ss", LocalTime::parse)

    override val typeName: String = "time"
    override fun toDisplayString(): String = value
    override fun serializeValue(): Any = value

    fun toLocalTime(): LocalTime = parsed

    companion object {
        fun of(time: LocalTime): TimeVal = TimeVal(time.format(ISO_TIME_FORMAT))
    }
}

/**
 * A datetime value stored as an ISO-8601 string ("yyyy-MM-dd'T'HH:mm:ss"). Always includes seconds.
 */
data class DateTimeVal(val value: String) : DslValue() {
    private val parsed: LocalDateTime = requireParseable(value, "DateTimeVal", "yyyy-MM-dd'T'HH:mm:ss", LocalDateTime::parse)

    override val typeName: String = "datetime"
    override fun toDisplayString(): String = value
    override fun serializeValue(): Any = value

    fun toLocalDateTime(): LocalDateTime = parsed

    companion object {
        fun of(dateTime: LocalDateTime): DateTimeVal = DateTimeVal(dateTime.format(ISO_DATETIME_FORMAT))
    }
}
