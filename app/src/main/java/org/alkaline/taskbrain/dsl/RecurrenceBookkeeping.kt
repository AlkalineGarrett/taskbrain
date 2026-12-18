package org.alkaline.taskbrain.dsl

import org.alkaline.taskbrain.data.CANCELLED_GLYPH
import org.alkaline.taskbrain.data.CHECKED_GLYPH
import org.alkaline.taskbrain.data.CLOSED_GLYPHS
import org.alkaline.taskbrain.data.Recurrence
import org.alkaline.taskbrain.data.RecurrenceEngine
import org.alkaline.taskbrain.dsl.directives.DirectiveFinder
import org.alkaline.taskbrain.dsl.runtime.values.DateTimeVal
import org.alkaline.taskbrain.dsl.runtime.values.DateVal
import java.time.LocalDate
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Pure text transforms for recurring-task bookkeeping.
 * They operate on a single task line's text — no editor state, no I/O — so they are shared
 * by the save-time completion stamp ([stampResolvedAt], via `EditorController.prepareForSave`)
 * and the save transform that advances a finished occurrence to its next `.due`.
 *
 * Co-located with [TaskConfigExtractor] (which they build on) in the `dsl` layer: this is
 * directive-text manipulation, and the editor depends on `dsl`.
 * Mirrors web `web/src/dsl/recurrenceBookkeeping.ts`.
 */
object RecurrenceBookkeeping {

    /** The zone-less wall-clock format `parse_datetime` round-trips (`"YYYY-MM-DD HH:mm:ss"`). */
    private val WALL_CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /** epoch ms → the local wall-clock string in [zoneId] that `parse_datetime` accepts verbatim. */
    fun wallClock(nowMs: Long, zoneId: String): String =
        Instant.ofEpochMilli(nowMs).atZone(ZoneId.of(zoneId)).format(WALL_CLOCK)

    /** Next due anchor for a stamped terminal recurring occurrence, or null if it cannot advance. */
    fun nextCompletedOccurrenceAt(lineText: String, zoneId: String): Long? {
        if (!org.alkaline.taskbrain.data.isClosedLine(lineText)) return null
        val config = TaskConfigExtractor.extractTaskConfig(lineText)
        if (config.recurrence == Recurrence.None) return null
        if (config.glyph !in CLOSED_GLYPHS) return null
        val resolvedIso = (config.attrs.resolvedAt as? DateTimeVal)?.value ?: return null
        val dueIso = when (val due = config.attrs.due) { is DateTimeVal -> due.value; is DateVal -> due.value; else -> return null } // stamp guarantees a due
        val dueMs = wallClockToMs(dueIso, zoneId)
        val nextDueMs = when (val r = config.recurrence) {
            is Recurrence.AfterCompletion -> maxOf(dueMs, wallClockToMs(resolvedIso, zoneId)) + r.intervalMs
            is Recurrence.Rrule -> RecurrenceEngine.nextOccurrence(r, dueMs, zoneId) ?: return null
            Recurrence.None -> return null
        }
        return nextDueMs
    }

    /** Stamp the save-time resolution audit. Any checked task, or a recurring cancelled task, qualifies; recurring tasks also need a due anchor. A standalone `▣` is deliberately excluded — it never gains `resolved_at`, so it never advances on its own (it advances only when its parent advances, via [advanceImpliedDescendant]). Idempotent once resolved_at exists. */
    fun stampResolvedAt(lineText: String, nowMs: Long, zoneId: String): String? {
        val config = TaskConfigExtractor.extractTaskConfig(lineText)
        if (config.glyph != CHECKED_GLYPH && !(config.recurrence != Recurrence.None && config.glyph == CANCELLED_GLYPH)) return null
        if (config.attrs.resolvedAt != null) return null
        val stamp = wallClock(nowMs, zoneId)
        // Recurring lines need a {.due} occurrence anchor (insert if missing); a plain completed
        // task just gets the resolved_at audit record.
        val withDue = if (config.recurrence != Recurrence.None && config.attrs.due == null) {
            setTemporalDirective(lineText, "due", stamp)
        } else lineText
        return setTemporalDirective(withDue, "resolved_at", stamp)
    }

    /** Stamp the cancellation audit for a plain cancelled task. Recurring terminal tasks use stampResolvedAt and advance at save. */
    fun stampCanceledAt(lineText: String, nowMs: Long, zoneId: String): String? {
        val config = TaskConfigExtractor.extractTaskConfig(lineText)
        if (config.glyph != CANCELLED_GLYPH) return null
        if (config.attrs.canceledAt != null) return null
        return setTemporalDirective(lineText, "canceled_at", wallClock(nowMs, zoneId))
    }

    /** Replace an occurrence timestamp directive in place, or append it when absent. */
    fun setTemporalDirective(lineText: String, key: String, wallClock: String): String {
        val parser = if (Regex("""\d{4}-\d{2}-\d{2}""").matches(wallClock)) "parse_date" else "parse_datetime"
        val directive = "{.$key: $parser(\"$wallClock\")}"
        val existing = DirectiveFinder.findDirectives(lineText).lastOrNull { matchesAttr(it.sourceText, key) }
        return if (existing != null) {
            lineText.substring(0, existing.startOffset) + directive + lineText.substring(existing.endOffset)
        } else {
            "$lineText $directive"
        }
    }

    /** True when [sourceText] (a full `{…}`) is the `.<key>` attribute assignment. */
    private fun matchesAttr(sourceText: String, key: String): Boolean =
        Regex("^\\{\\s*\\.$key\\s*:").containsMatchIn(sourceText)

    /** Remove every assignment of an occurrence attribute, including its separator space. */
    fun removeDirective(lineText: String, key: String): String {
        var out = lineText
        val found = DirectiveFinder.findDirectives(lineText).filter { matchesAttr(it.sourceText, key) }
        for (directive in found.asReversed()) {
            val start = if (directive.startOffset > 0 && out[directive.startOffset - 1] == ' ') directive.startOffset - 1 else directive.startOffset
            out = out.substring(0, start) + out.substring(directive.endOffset)
        }
        return out
    }

    /**
     * The advance a finished occurrence makes on save: the reset
     * line text plus the finished occurrence's history record fields (the caller adds the
     * branchId to build a `LineHistoryEntry`).
     */
    data class OccurrenceRollover(
        val newLineText: String,
        /** The finished occurrence's `.due` instant (epoch ms) — the history anchor. */
        val anchorMs: Long,
        val glyph: String,
        val dueIso: String,
        val resolvedAtIso: String,
    )

    /** Advance a stamped terminal recurring occurrence at save: preserve its history fields, move due forward, and clear occurrence overrides. No time-arrival guard; opening never calls this transform. */
    fun advanceCompletedOccurrence(lineText: String, zoneId: String): OccurrenceRollover? {
        val nextDueMs = nextCompletedOccurrenceAt(lineText, zoneId) ?: return null
        val config = TaskConfigExtractor.extractTaskConfig(lineText)
        val dueIso = when (val due = config.attrs.due) { is DateTimeVal -> due.value; is DateVal -> due.value; else -> return null }
        val resolvedIso = (config.attrs.resolvedAt as DateTimeVal).value
        val dueMs = wallClockToMs(dueIso, zoneId)
        var out = setTemporalDirective(lineText, "due", wallClock(nextDueMs, zoneId))
        for (attribute in TaskAttribute.entries) if (attribute.perOccurrence) out = removeDirective(out, attribute.key)
        out = resetGlyphToUnchecked(out)
        return OccurrenceRollover(out, anchorMs = dueMs, glyph = config.glyph.toString(), dueIso = dueIso, resolvedAtIso = resolvedIso)
    }

    /**
     * Advance a `▣` descendant whose parent just advanced: finalize its implied completion now,
     * then roll. If the line is not recurring, returns null (a non-recurring `▣` descendant is
     * reverted to `☐` by the caller instead). Otherwise stamps it as resolved *now* — a `.due`
     * anchor if it has none, then `resolved_at` — and rolls it via [advanceCompletedOccurrence]
     * (which advances even a `▣`, since the `▣` gating lives in [stampResolvedAt], not here).
     */
    fun advanceImpliedDescendant(lineText: String, nowMs: Long, zoneId: String): OccurrenceRollover? {
        val config = TaskConfigExtractor.extractTaskConfig(lineText)
        if (config.recurrence == Recurrence.None) return null
        val stamp = wallClock(nowMs, zoneId)
        var stampedText = if (config.attrs.due == null) setTemporalDirective(lineText, "due", stamp) else lineText
        stampedText = setTemporalDirective(stampedText, "resolved_at", stamp)
        return advanceCompletedOccurrence(stampedText, zoneId)
    }

    /** Reset a closed glyph prefix (after any tabs) to unchecked. No-op if the line isn't closed. */
    private fun resetGlyphToUnchecked(lineText: String): String =
        org.alkaline.taskbrain.data.CLOSED_PREFIX_PATTERN.replace(lineText) { m ->
            m.value.replace(m.groupValues[1], org.alkaline.taskbrain.data.UNCHECKED_GLYPH.toString())
        }

    /** A zone-less ISO wall-clock (`"YYYY-MM-DDTHH:mm:ss"`) resolved in [zoneId] → epoch ms. */
    private fun wallClockToMs(iso: String, zoneId: String): Long =
        (if (iso.length == 10) LocalDate.parse(iso).atStartOfDay(ZoneId.of(zoneId)) else LocalDateTime.parse(iso).atZone(ZoneId.of(zoneId))).toInstant().toEpochMilli()
}
