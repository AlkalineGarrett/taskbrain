package org.alkaline.taskbrain.dsl

import org.alkaline.taskbrain.data.AttentionLevel
import org.alkaline.taskbrain.data.CLOSED_GLYPHS
import org.alkaline.taskbrain.data.Stage
import org.alkaline.taskbrain.data.prominenceAt
import org.alkaline.taskbrain.dsl.runtime.values.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Parsed once per text/zone change; clock ticks evaluate only these primitives. */
data class TaskAttention(
    val anchorMs: Long,
    val startMs: Long?,
    val override: AttentionLevel?,
    val stages: List<Stage>,
    val resolved: Boolean,
    val recurring: Boolean = false,
) {
    fun prominence(nowMs: Long): AttentionLevel =
        prominenceAt(nowMs, anchorMs, stages, startMs, resolved, override)

    fun band(nowMs: Long): VisibilityBand = when {
        resolved && !recurring -> VisibilityBand.Completed
        startMs != null && nowMs < startMs -> VisibilityBand.Future
        prominence(nowMs) == AttentionLevel.HIDDEN -> VisibilityBand.Hidden
        else -> VisibilityBand.Active
    }

    fun marker(nowMs: Long): String = when {
        recurring -> "↺"
        band(nowMs) == VisibilityBand.Future -> "⧖"
        else -> ""
    }

    companion object {
        fun compile(text: String, zoneId: String): TaskAttention {
            val config = TaskConfigExtractor.extractTaskConfig(text)
            val zone = ZoneId.of(zoneId)
            fun temporal(value: DslValue?): ZonedDateTime? = when (value) {
                is DateVal -> LocalDate.parse(value.value).atStartOfDay(zone)
                is DateTimeVal -> LocalDateTime.parse(value.value).atZone(zone)
                else -> null
            }
            val due = temporal(config.attrs.due)
            val start = config.attrs.start
            // Days retain local wall-clock time across DST; hours remain elapsed time.
            val startTime = if (start is DayTimeOffsetVal)
                due?.plusDays(start.days.toLong())?.plusNanos(start.timeMs * 1_000_000)
            else temporal(start)
            val override = (config.attrs.prominence as? StringVal)?.value?.let(AttentionLevel::fromSerialized)
            val anchorMs = due?.toInstant()?.toEpochMilli() ?: 0
            val stages = if (due != null) config.stages.toMutableList() else mutableListOf()
            if (due != null && start == null && stages.isEmpty() && !config.hasEscalation) {
                stages.add(Stage(AttentionLevel.NORMAL, due.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli() - anchorMs))
            }
            val revealMs = startTime?.toInstant()?.toEpochMilli()
                ?: stages.minOfOrNull { anchorMs + it.offsetMs }
            val reactivated = temporal(config.attrs.reactivatedAt)
            return TaskAttention(
                due?.toInstant()?.toEpochMilli() ?: 0,
                reactivated?.toInstant()?.toEpochMilli() ?: revealMs,
                if (reactivated != null) AttentionLevel.NORMAL else override,
                stages,
                config.glyph in CLOSED_GLYPHS,
                config.recurrence !is org.alkaline.taskbrain.data.Recurrence.None,
            )
        }
    }
}

enum class VisibilityBand { Future, Active, Hidden, Completed }
