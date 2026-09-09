package org.alkaline.taskbrain.dsl

import org.alkaline.taskbrain.data.Recurrence
import org.alkaline.taskbrain.data.RecurrenceEngine
import org.alkaline.taskbrain.dsl.directives.DirectiveFinder
import org.alkaline.taskbrain.dsl.runtime.values.DateTimeVal
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Pure text transforms for recurring-task bookkeeping.
 * They operate on a single task line's text — no editor state, no I/O — so they are shared
 * by the save-time completion stamp ([stampResolvedAt], via `EditorController.prepareForSave`)
 * and the live reconcile that advances a finished occurrence to its next `.due`.
 *
 * Co-located with [TaskConfigExtractor] (which they build on) in the `dsl` layer: this is
 * directive-text manipulation, and both the editor and the reconcile depend on `dsl`.
 * Mirrors web `web/src/dsl/recurrenceBookkeeping.ts`.
 */
object RecurrenceBookkeeping {

    /** The zone-less wall-clock format `parse_datetime` round-trips (`"YYYY-MM-DD HH:mm:ss"`). */
    private val WALL_CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /** epoch ms → the local wall-clock string in [zoneId] that `parse_datetime` accepts verbatim. */
    fun wallClock(nowMs: Long, zoneId: String): String =
        Instant.ofEpochMilli(nowMs).atZone(ZoneId.of(zoneId)).format(WALL_CLOCK)

    /** Record an explicit recurring-task check immediately, without waiting for save. */
    fun recordRecurringCompletion(lineText: String, nowMs: Long, zoneId: String): String? {
        val config = TaskConfigExtractor.extractTaskConfig(lineText)
        if (config.glyph != '☑' || config.recurrence == Recurrence.None) return null
        return stampResolvedAt(removeDirective(lineText, "resolved_at"), nowMs, zoneId)
    }

    /** Next wall-clock deadline for a completed recurring line, or null if none is armed. */
    fun nextCompletedOccurrenceAt(lineText: String, zoneId: String): Long? {
        if (!lineText.trimStart().startsWith("☑")) return null
        val config = TaskConfigExtractor.extractTaskConfig(lineText)
        if (config.recurrence == Recurrence.None) return null
        if (config.glyph != '☑') return null
        val resolvedIso = (config.attrs.resolvedAt as? DateTimeVal)?.value ?: return null
        val dueIso = (config.attrs.due as? DateTimeVal)?.value ?: return null // stamp guarantees a due
        val dueMs = wallClockToMs(dueIso, zoneId)
        val nextDueMs = when (val r = config.recurrence) {
            is Recurrence.AfterCompletion -> wallClockToMs(resolvedIso, zoneId) + r.intervalMs
            is Recurrence.Rrule -> RecurrenceEngine.nextOccurrence(r, dueMs, zoneId) ?: return null
            Recurrence.None -> return null
        }
        return nextDueMs
    }

    /**
     * If [lineText] is a completed (`☑`) task not yet carrying `{.resolved_at}`, return it with
     * `{.resolved_at: parse_datetime("<now>")}` stamped in — a completion audit record kept for
     * every checked task, recurring or not. A RECURRING line additionally gets a
     * `{.due: parse_datetime("<now>")}` when it had none, so the finished occurrence has an
     * anchor for the reconcile. Returns `null` when nothing should change (not completed via
     * `☑`, or already stamped) so the caller can skip the write.
     *
     * Idempotent: once `{.resolved_at}` is present a re-run is a no-op. `⊘`/`▣` (cancelled /
     * implied-complete) are deliberately NOT treated as completions — only an explicit `☑`
     * check stamps.
     */
    fun stampResolvedAt(lineText: String, nowMs: Long, zoneId: String): String? {
        val config = TaskConfigExtractor.extractTaskConfig(lineText)
        if (config.glyph != '☑') return null
        if (config.attrs.resolvedAt != null) return null
        val stamp = wallClock(nowMs, zoneId)
        // Recurring lines need a {.due} occurrence anchor (insert if missing); a plain completed
        // task just gets the resolved_at audit record.
        val withDue = if (config.recurrence != Recurrence.None && config.attrs.due == null) {
            setTemporalDirective(lineText, "due", stamp)
        } else lineText
        return setTemporalDirective(withDue, "resolved_at", stamp)
    }

    /**
     * If [lineText] is a cancelled (`⊘`) task not yet carrying `{.canceled_at}`, return it with
     * `{.canceled_at: parse_datetime("<now>")}` stamped in — the cancellation audit record,
     * parallel to `resolved_at` for completion. No `{.due}` anchor: cancelling abandons the task,
     * it does not advance a recurring occurrence. Returns `null` when nothing should change.
     * Idempotent once stamped.
     */
    fun stampCanceledAt(lineText: String, nowMs: Long, zoneId: String): String? {
        val config = TaskConfigExtractor.extractTaskConfig(lineText)
        if (config.glyph != '⊘') return null
        if (config.attrs.canceledAt != null) return null
        return setTemporalDirective(lineText, "canceled_at", wallClock(nowMs, zoneId))
    }

    /**
     * Set the occurrence-attribute directive `{.<key>: parse_datetime("<wallClock>")}` on
     * [lineText]: replace an existing `{.<key>: …}` in place (preserving surrounding text),
     * or append one with a leading space when absent.
     *
     * (reconcile) will need a `removeDirective(lineText, key)` counterpart to
     * clear `{.resolved_at}` when advancing a finished occurrence — add it with that caller,
     * not preemptively.
     */
    fun setTemporalDirective(lineText: String, key: String, wallClock: String): String {
        val directive = "{.$key: parse_datetime(\"$wallClock\")}"
        val existing = DirectiveFinder.findDirectives(lineText).firstOrNull { matchesAttr(it.sourceText, key) }
        return if (existing != null) {
            lineText.substring(0, existing.startOffset) + directive + lineText.substring(existing.endOffset)
        } else {
            "$lineText $directive"
        }
    }

    /** True when [sourceText] (a full `{…}`) is the `.<key>` attribute assignment. */
    private fun matchesAttr(sourceText: String, key: String): Boolean =
        Regex("^\\{\\s*\\.$key\\s*:").containsMatchIn(sourceText)

    /**
     * Remove the `{.<key>: …}` attribute directive from [lineText] (with its leading
     * separator space, so no double space or dangling trailing space is left). No-op
     * when the key is absent. The `removeDirective` counterpart [setTemporalDirective]
     * flagged — used by [reconcileCompletedOccurrence] to clear `{.resolved_at}`.
     */
    fun removeDirective(lineText: String, key: String): String {
        val found = DirectiveFinder.findDirectives(lineText).firstOrNull { matchesAttr(it.sourceText, key) } ?: return lineText
        val start = if (found.startOffset > 0 && lineText[found.startOffset - 1] == ' ') found.startOffset - 1 else found.startOffset
        return lineText.substring(0, start) + lineText.substring(found.endOffset)
    }

    /**
     * The advance a finished occurrence makes on reconcile: the reset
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

    /**
     * If [lineText] is a completed (`☑`) recurring line whose next occurrence has arrived
     * (`nowMs >= nextDue`), advance it: reset the glyph to `☐`, move `{.due}` to the next
     * occurrence, and drop `{.resolved_at}` — returning that new text plus the finished
     * occurrence's record. Returns `null` when there is nothing to advance (not a completed
     * recurring line, or the next occurrence has not yet arrived — it stays `☑`, resting).
     *
     * `nextDue` = `resolved_at + interval` for `after:` recurrence, or
     * `nextOccurrence(rrule, due)` for calendar recurrence. Advances exactly ONE occurrence
     * per call: a line long-completed-and-ignored resets to a single overdue `☐` task
     * (correct — an un-acted daily task is one overdue item, not a backlog of phantom rolls).
     */
    fun reconcileCompletedOccurrence(lineText: String, nowMs: Long, zoneId: String): OccurrenceRollover? {
        val nextDueMs = nextCompletedOccurrenceAt(lineText, zoneId) ?: return null
        if (nowMs < nextDueMs) return null
        val config = TaskConfigExtractor.extractTaskConfig(lineText)
        val dueIso = (config.attrs.due as DateTimeVal).value
        val resolvedIso = (config.attrs.resolvedAt as DateTimeVal).value
        val dueMs = wallClockToMs(dueIso, zoneId)
        var out = setTemporalDirective(lineText, "due", wallClock(nextDueMs, zoneId))
        out = removeDirective(out, "resolved_at")
        out = resetGlyphToUnchecked(out)
        return OccurrenceRollover(out, anchorMs = dueMs, glyph = "☑", dueIso = dueIso, resolvedAtIso = resolvedIso)
    }

    /** Replace the leading `☑` glyph (after any tabs) with `☐`. No-op if the head isn't `☑`. */
    private fun resetGlyphToUnchecked(lineText: String): String {
        val i = lineText.indexOfFirst { it != '\t' }
        if (i < 0 || lineText[i] != '☑') return lineText
        return lineText.substring(0, i) + '☐' + lineText.substring(i + 1)
    }

    /** A zone-less ISO wall-clock (`"YYYY-MM-DDTHH:mm:ss"`) resolved in [zoneId] → epoch ms. */
    private fun wallClockToMs(iso: String, zoneId: String): Long =
        LocalDateTime.parse(iso).atZone(ZoneId.of(zoneId)).toInstant().toEpochMilli()
}
