package org.alkaline.taskbrain.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Zone-aware next-occurrence engine for the unified schedule model
 * (`docs/unified-schedule.md`). Phase 0 — pure, wired to nothing.
 *
 * **Timezone is fundamental, never UTC.** Recurrence is computed in an explicit
 * IANA [zoneId] (e.g. `"America/Los_Angeles"`), carried by a user-level timezone
 * setting — so "daily at 8am" keeps its wall-clock across DST and the day turns
 * over in the user's zone, not UTC. This uses `java.time` (minSdk 26); the web
 * mirror (web/src/data/RecurrenceEngine.ts) uses `@js-joda`, the same JSR-310
 * model, so results are identical (pinned by the golden-vector tests).
 *
 * Supported RRULE subset (matching the alarm stack's `RRuleParser`): `FREQ =
 * DAILY | WEEKLY | MONTHLY`, `INTERVAL` (default 1), `BYDAY` (weekday list).
 * Time-of-day is preserved from the anchor; MONTHLY clamps an overflowing day to
 * the month end. `AfterCompletion` adds the interval as a pure duration (ms).
 */
object RecurrenceEngine {

    /** The next occurrence strictly after [afterMs], in [zoneId]; null if there is none. */
    fun nextOccurrence(recurrence: Recurrence, afterMs: Long, zoneId: String): Long? = when (recurrence) {
        Recurrence.None -> null
        is Recurrence.AfterCompletion -> afterMs + recurrence.intervalMs
        is Recurrence.Rrule -> nextRrule(recurrence.rule, afterMs, ZoneId.of(zoneId))
    }

    /**
     * The outcome of [reconcile]: the anchors that came due, the advanced
     * watermark, and the next future anchor a scheduler should wake for.
     */
    data class ReconcileResult(
        val dueAnchors: List<Long>,
        val materializedThroughMs: Long?,
        val nextAnchorMs: Long?,
    )

    /** Safety backstop + natural chunk size: at most this many anchors per [reconcile] call. */
    const val MAX_PER_RECONCILE = 10_000

    /**
     * Idempotently materialize every occurrence whose anchor has passed since
     * [materializedThroughMs] (exclusive) up to [nowMs] (inclusive), advancing the
     * watermark. Re-running with the returned watermark yields no new anchors.
     *
     * Only **calendar** recurrence ([Recurrence.Rrule]) time-walks successors;
     * [Recurrence.None] and [Recurrence.AfterCompletion] materialize just the first
     * occurrence — an `AfterCompletion` successor is anchored on *resolution time*,
     * not the clock, so it is spawned by the completion event (Phase 6), not here.
     *
     * A backlog larger than [MAX_PER_RECONCILE] is returned in a chunk with the
     * watermark advanced to the last chunked anchor; call again to continue (the
     * Phase-10 work-budget horizon wraps this).
     */
    fun reconcile(
        recurrence: Recurrence,
        firstAnchorMs: Long,
        materializedThroughMs: Long?,
        nowMs: Long,
        zoneId: String,
    ): ReconcileResult {
        val due = mutableListOf<Long>()
        var watermark = materializedThroughMs

        // First occurrence — materialize if due and not yet materialized (all kinds).
        if (watermark == null && firstAnchorMs <= nowMs) {
            due.add(firstAnchorMs)
            watermark = firstAnchorMs
        }

        val nextAnchor: Long?
        if (recurrence is Recurrence.Rrule) {
            val zone = ZoneId.of(zoneId)
            val rule = parse(recurrence.rule) // parse once; the loop reuses it
            var anchor: Long? = if (watermark == null) firstAnchorMs else nextFromParsed(rule, watermark, zone)
            var guard = 0
            while (anchor != null && anchor <= nowMs && guard < MAX_PER_RECONCILE) {
                due.add(anchor)
                watermark = anchor
                anchor = nextFromParsed(rule, anchor, zone)
                guard++
            }
            nextAnchor = anchor
        } else {
            // None / AfterCompletion: only an unmaterialized future first occurrence is time-scheduled.
            nextAnchor = if (watermark == null && firstAnchorMs > nowMs) firstAnchorMs else null
        }

        return ReconcileResult(due, watermark, nextAnchor)
    }

    // ISO day-of-week values: MON=1 .. SUN=7 (matches java.time / js-joda DayOfWeek.value).
    private val DAY_VALUE = mapOf(
        "MO" to 1, "TU" to 2, "WE" to 3, "TH" to 4, "FR" to 5, "SA" to 6, "SU" to 7,
    )

    private data class Parsed(val freq: String, val interval: Int, val byDay: Set<Int>)

    private fun parse(rrule: String): Parsed {
        val parts = rrule.split(";").mapNotNull { part ->
            val kv = part.split("=", limit = 2)
            if (kv.size == 2) kv[0].trim().uppercase() to kv[1].trim() else null
        }.toMap()
        val freq = parts["FREQ"]?.uppercase() ?: error("RRULE missing FREQ: $rrule")
        val interval = parts["INTERVAL"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val byDay = parts["BYDAY"]?.split(",")?.mapNotNull { DAY_VALUE[it.trim().uppercase()] }?.toSet() ?: emptySet()
        return Parsed(freq, interval, byDay)
    }

    private fun nextRrule(rrule: String, afterMs: Long, zone: ZoneId): Long? =
        nextFromParsed(parse(rrule), afterMs, zone)

    private fun nextFromParsed(rule: Parsed, afterMs: Long, zone: ZoneId): Long? {
        val zdt = Instant.ofEpochMilli(afterMs).atZone(zone)
        val next: ZonedDateTime = when (rule.freq) {
            "DAILY" -> zdt.plusDays(rule.interval.toLong())
            "MONTHLY" -> zdt.plusMonths(rule.interval.toLong()) // JSR-310 clamps an invalid day to month end
            "WEEKLY" ->
                if (rule.byDay.isEmpty()) {
                    zdt.plusWeeks(rule.interval.toLong())
                } else {
                    val cand = nextByDay(zdt.toLocalDate(), rule.byDay, rule.interval) ?: return null
                    cand.atTime(zdt.toLocalTime()).atZone(zone)
                }
            else -> return null
        }
        return next.toInstant().toEpochMilli()
    }

    /** Soonest date strictly after [start] whose day-of-week is in [byDay] and whose week is [interval]-aligned. */
    private fun nextByDay(start: LocalDate, byDay: Set<Int>, interval: Int): LocalDate? {
        val maxScan = interval.toLong() * 7 + 7
        var d = 1L
        while (d <= maxScan) {
            val cand = start.plusDays(d)
            if (cand.dayOfWeek.value in byDay && weekAligned(start, cand, interval)) return cand
            d++
        }
        return null
    }

    private fun weekAligned(start: LocalDate, cand: LocalDate, interval: Int): Boolean {
        if (interval <= 1) return true
        val startMonday = start.toEpochDay() - (start.dayOfWeek.value - 1)
        val candMonday = cand.toEpochDay() - (cand.dayOfWeek.value - 1)
        return (((candMonday - startMonday) / 7) % interval) == 0L
    }
}
