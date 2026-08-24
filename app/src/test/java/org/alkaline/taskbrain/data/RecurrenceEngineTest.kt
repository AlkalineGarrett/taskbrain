package org.alkaline.taskbrain.data

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Golden vectors — the SAME (recurrence, afterMs, zone) inputs and expected
 * outputs appear verbatim in web/src/__tests__/data/RecurrenceEngine.test.ts.
 * Identical results on both platforms prove the java.time / js-joda parity.
 * Weekday + DST facts were established from the system `date` (independent oracle).
 */
class RecurrenceEngineTest {

    private val LA = "America/Los_Angeles"
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test
    fun `daily preserves wall-clock across a DST spring-forward`() {
        // Mar 7 08:00 LA (PST, UTC-8) -> Mar 8 08:00 LA (PDT, UTC-7): a 23h jump, not 24h.
        val after = ms("2026-03-07T16:00:00Z")
        val next = RecurrenceEngine.nextOccurrence(Recurrence.Rrule("FREQ=DAILY"), after, LA)
        assertEquals(ms("2026-03-08T15:00:00Z"), next)
        assertEquals(23 * 3_600_000L, next!! - after) // DST-aware: 23h, not 24h
    }

    @Test
    fun `weekly BYDAY finds the next matching weekday`() {
        // Mon Mar 2 09:00 LA -> Wed Mar 4 09:00 LA (M/W/F).
        val next = RecurrenceEngine.nextOccurrence(
            Recurrence.Rrule("FREQ=WEEKLY;BYDAY=MO,WE,FR"), ms("2026-03-02T17:00:00Z"), LA,
        )
        assertEquals(ms("2026-03-04T17:00:00Z"), next)
    }

    @Test
    fun `monthly clamps an overflowing day to the month end`() {
        // Jan 31 09:00 LA -> Feb 28 09:00 LA (2026 is non-leap).
        val next = RecurrenceEngine.nextOccurrence(
            Recurrence.Rrule("FREQ=MONTHLY"), ms("2026-01-31T17:00:00Z"), LA,
        )
        assertEquals(ms("2026-02-28T17:00:00Z"), next)
    }

    @Test
    fun `after-completion adds the interval as a pure duration`() {
        val after = ms("2026-03-07T16:00:00Z")
        val interval = 3 * 24 * 3_600_000L
        assertEquals(after + interval, RecurrenceEngine.nextOccurrence(Recurrence.AfterCompletion(interval), after, LA))
    }

    @Test
    fun `none has no next occurrence`() {
        assertNull(RecurrenceEngine.nextOccurrence(Recurrence.None, 0, LA))
    }

    // --- reconcile: daily 8am LA in June (PDT throughout, so each day is exactly +24h) ---
    private val daily = Recurrence.Rrule("FREQ=DAILY")
    private val d0 = ms("2026-06-01T15:00:00Z") // Jun 1 08:00 LA
    private val d1 = ms("2026-06-02T15:00:00Z")
    private val d2 = ms("2026-06-03T15:00:00Z")
    private val d3 = ms("2026-06-04T15:00:00Z")
    private val jun3evening = ms("2026-06-04T03:00:00Z") // Jun 3 20:00 LA — d0,d1,d2 are due, d3 is not

    @Test
    fun `reconcile from scratch materializes every passed anchor and reports the next`() {
        val r = RecurrenceEngine.reconcile(daily, firstAnchorMs = d0, materializedThroughMs = null, nowMs = jun3evening, zoneId = LA)
        assertEquals(listOf(d0, d1, d2), r.dueAnchors)
        assertEquals(d2, r.materializedThroughMs)
        assertEquals(d3, r.nextAnchorMs)
    }

    @Test
    fun `reconcile is idempotent — re-running with the watermark yields nothing new`() {
        val r = RecurrenceEngine.reconcile(daily, firstAnchorMs = d0, materializedThroughMs = d2, nowMs = jun3evening, zoneId = LA)
        assertEquals(emptyList<Long>(), r.dueAnchors)
        assertEquals(d2, r.materializedThroughMs)
        assertEquals(d3, r.nextAnchorMs)
    }

    @Test
    fun `reconcile continues from an existing watermark`() {
        val r = RecurrenceEngine.reconcile(daily, firstAnchorMs = d0, materializedThroughMs = d0, nowMs = jun3evening, zoneId = LA)
        assertEquals(listOf(d1, d2), r.dueAnchors)
        assertEquals(d2, r.materializedThroughMs)
    }

    @Test
    fun `reconcile of a future first occurrence materializes nothing but schedules it`() {
        val future = ms("2026-06-10T15:00:00Z")
        val r = RecurrenceEngine.reconcile(daily, firstAnchorMs = future, materializedThroughMs = null, nowMs = jun3evening, zoneId = LA)
        assertEquals(emptyList<Long>(), r.dueAnchors)
        assertNull(r.materializedThroughMs)
        assertEquals(future, r.nextAnchorMs)
    }

    @Test
    fun `reconcile of a one-shot materializes only the first, no successor`() {
        val r = RecurrenceEngine.reconcile(Recurrence.None, firstAnchorMs = d0, materializedThroughMs = null, nowMs = jun3evening, zoneId = LA)
        assertEquals(listOf(d0), r.dueAnchors)
        assertEquals(d0, r.materializedThroughMs)
        assertNull(r.nextAnchorMs)
    }

    @Test
    fun `reconcile of after-completion does not time-walk successors`() {
        // Even though 2.5 intervals have elapsed, only the first occurrence materializes;
        // the next is spawned on completion, not by the clock.
        val oneDay = 24 * 3_600_000L
        val r = RecurrenceEngine.reconcile(Recurrence.AfterCompletion(oneDay), firstAnchorMs = d0, materializedThroughMs = null, nowMs = jun3evening, zoneId = LA)
        assertEquals(listOf(d0), r.dueAnchors)
        assertEquals(d0, r.materializedThroughMs)
        assertNull(r.nextAnchorMs)
    }
}
