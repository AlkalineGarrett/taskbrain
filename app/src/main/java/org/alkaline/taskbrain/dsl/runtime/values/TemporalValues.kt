package org.alkaline.taskbrain.dsl.runtime.values

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.Period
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
    // The form typed in parse_datetime("2026-12-18 13:31:56"). Pinned in dsl-conformance.
    override fun toDisplayString(): String = value.replace('T', ' ')
    override fun serializeValue(): Any = value

    fun toLocalDateTime(): LocalDateTime = parsed

    companion object {
        fun of(dateTime: LocalDateTime): DateTimeVal = DateTimeVal(dateTime.format(ISO_DATETIME_FORMAT))
    }
}

/**
 * A signed offset with two parts, mirroring [DateTimeVal]'s date+time. There is
 * ONE offset type (not a day/time pair), parallel to the single [DateTimeVal]:
 *
 *  - [days] — the CALENDAR part, applied as a [Period] (DST-safe: "2 days before"
 *    keeps its wall-clock across a DST boundary). A `w` term folds to `days * 7`.
 *  - [timeMs] — the FIXED part, applied as a [Duration] (exact milliseconds).
 *
 * One value can carry both. In a terse string the unit suffix routes each term
 * to a *part*, not to a different type: `d`/`w` → the day-part, `h`/`m`/`s` → the
 * time-part (see [parse]). Mirrors the web `DayTimeOffsetVal`; serialized shape
 * `{ days, timeMs }` is identical across platforms.
 */
data class DayTimeOffsetVal(val days: Int, val timeMs: Long) : DslValue() {
    override val typeName: String = "day_time_offset"
    override fun toDisplayString(): String = format(days, timeMs)
    override fun serializeValue(): Any = toInner()

    /**
     * The inner serialized shape `{ days, timeMs }` — the one place that pins it, so a
     * value that embeds an offset (e.g. [RecurVal], [EscalateVal]) can pack it without
     * calling the protected [serializeValue]. [fromInner] is the inverse.
     */
    fun toInner(): Map<String, Any?> = mapOf("days" to days, "timeMs" to timeMs)

    /** The calendar day-part as a DST-safe [Period]. */
    fun toPeriod(): Period = Period.ofDays(days)

    /** The fixed time-part as an exact [Duration]. */
    fun toDuration(): Duration = Duration.ofMillis(timeMs)

    /**
     * Collapse both parts to milliseconds, treating the day-part as 24h days.
     * Lossy across DST — use only where the target carries a flat ms offset (the
     * `Stage.offsetMs` / `AfterCompletion.intervalMs`), never for calendar math.
     */
    fun toTotalMs(): Long = days.toLong() * 86_400_000L + timeMs

    companion object {
        private val TERM = Regex("""([+-]?\d+)\s*([dwhms])""")
        private val ZERO = Regex("""[+-]?0+""")

        /** Reconstruct from the [toInner] shape (`{ days, timeMs }`), or null. */
        fun fromInner(raw: Any?): DayTimeOffsetVal? {
            @Suppress("UNCHECKED_CAST")
            val m = raw as? Map<String, Any?> ?: return null
            return DayTimeOffsetVal((m["days"] as Number).toInt(), (m["timeMs"] as Number).toLong())
        }

        /**
         * Parse `"-2d"`, `"-2h"`, `"-2d -3h"`, `"90m"` → value; `null` if the string
         * has no valid terms or any non-whitespace gap/leftover. Suffix routes each
         * term: `d`/`w` → day-part (`w` = ×7 days), `h`/`m`/`s` → time-part.
         */
        fun parse(input: String): DayTimeOffsetVal? {
            val s = input.trim()
            if (s.isEmpty()) return null
            if (s.matches(ZERO)) return DayTimeOffsetVal(0, 0L) // bare "0" = at-anchor, unit-free
            var days = 0
            var timeMs = 0L
            var consumed = 0
            var any = false
            for (m in TERM.findAll(s)) {
                if (s.substring(consumed, m.range.first).isNotBlank()) return null // non-ws gap between terms
                val n = m.groupValues[1].toInt()
                when (m.groupValues[2]) {
                    "d" -> days += n
                    "w" -> days += n * 7
                    "h" -> timeMs += n.toLong() * 3_600_000L
                    "m" -> timeMs += n.toLong() * 60_000L
                    "s" -> timeMs += n.toLong() * 1_000L
                }
                consumed = m.range.last + 1
                any = true
            }
            if (!any || s.substring(consumed).isNotBlank()) return null
            return DayTimeOffsetVal(days, timeMs)
        }

        private fun format(days: Int, timeMs: Long): String {
            if (days == 0 && timeMs == 0L) return "0"
            val parts = mutableListOf<String>()
            if (days != 0) parts.add("${days}d")
            var rem = timeMs / 1000
            val h = rem / 3600; rem %= 3600
            val mnt = rem / 60; val sec = rem % 60
            if (h != 0L) parts.add("${h}h")
            if (mnt != 0L) parts.add("${mnt}m")
            if (sec != 0L) parts.add("${sec}s")
            return parts.joinToString(" ")
        }
    }
}
