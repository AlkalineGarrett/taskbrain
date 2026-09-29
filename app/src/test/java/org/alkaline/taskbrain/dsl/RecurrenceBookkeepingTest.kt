package org.alkaline.taskbrain.dsl

import org.alkaline.taskbrain.dsl.runtime.values.DateTimeVal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * Parity companion: web/src/__tests__/dsl/recurrenceBookkeeping.test.ts asserts the SAME
 * lines + epoch produce the SAME stamped text.
 *
 * epoch 0 pins the format deterministically without timezone arithmetic:
 *   UTC → "1970-01-01 00:00:00", America/Los_Angeles (PST, UTC-8) → "1969-12-31 16:00:00".
 */
class RecurrenceBookkeepingTest {

    private fun resolvedIso(text: String): String? =
        (TaskConfigExtractor.extractTaskConfig(text).attrs.resolvedAt as? DateTimeVal)?.value

    private fun dueIso(text: String): String? =
        (TaskConfigExtractor.extractTaskConfig(text).attrs.due as? DateTimeVal)?.value

    private fun canceledIso(text: String): String? =
        (TaskConfigExtractor.extractTaskConfig(text).attrs.canceledAt as? DateTimeVal)?.value

    // ─────────────────────────── wallClock ───────────────────────────

    @Test
    fun `wallClock formats epoch 0 as a parse_datetime-ready wall-clock in the given zone`() {
        assertEquals("1970-01-01 00:00:00", RecurrenceBookkeeping.wallClock(0, "UTC"))
        assertEquals("1969-12-31 16:00:00", RecurrenceBookkeeping.wallClock(0, "America/Los_Angeles"))
    }

    // ─────────────────────────── stampResolvedAt ───────────────────────────

    @Test
    fun `stamps resolved_at on a completed recurring line, keeping the existing due`() {
        val line = "☑ Water plants {recur(after: \"3d\")} {.due: parse_datetime(\"2026-01-01 09:00\")}"
        val out = RecurrenceBookkeeping.stampResolvedAt(line, 0, "UTC")!!
        assertEquals("1970-01-01T00:00:00", resolvedIso(out))
        assertEquals("2026-01-01T09:00:00", dueIso(out)) // due untouched
    }

    @Test
    fun `works for calendar rrule recurrence too`() {
        val line = "☑ Standup {recur(\"FREQ=DAILY\")} {.due: parse_datetime(\"2026-01-01 09:00\")}"
        assertEquals("1970-01-01T00:00:00", resolvedIso(RecurrenceBookkeeping.stampResolvedAt(line, 0, "UTC")!!))
    }

    @Test
    fun `inserts a due equal to now when the recurring line had none`() {
        val line = "☑ Water plants {recur(after: \"3d\")}"
        val out = RecurrenceBookkeeping.stampResolvedAt(line, 0, "UTC")!!
        assertEquals("1970-01-01T00:00:00", dueIso(out))
        assertEquals("1970-01-01T00:00:00", resolvedIso(out))
    }

    @Test
    fun `stamps a non-recurring completed task as an audit record, without inserting a due`() {
        val out = RecurrenceBookkeeping.stampResolvedAt("☑ File taxes {.due: parse_datetime(\"2026-04-15 17:00\")}", 0, "UTC")!!
        assertEquals("1970-01-01T00:00:00", resolvedIso(out))
        assertEquals("2026-04-15T17:00:00", dueIso(out)) // due untouched — no occurrence anchor for a plain task
    }

    @Test
    fun `a non-recurring completed task with no due gets resolved_at but no due`() {
        val out = RecurrenceBookkeeping.stampResolvedAt("☑ File taxes", 0, "UTC")!!
        assertEquals("1970-01-01T00:00:00", resolvedIso(out))
        assertNull(dueIso(out))
    }

    @Test
    fun `returns null for an unchecked recurring line`() {
        assertNull(RecurrenceBookkeeping.stampResolvedAt("☐ Water plants {recur(after: \"3d\")}", 0, "UTC"))
    }

    @Test
    fun `stamps a recurring cancelled occurrence but NOT a standalone implied one`() {
        assertNotNull(RecurrenceBookkeeping.stampResolvedAt("⊘ Water plants {recur(after: \"3d\")}", 0, "UTC"))
        // A ▣ never gains resolved_at on its own — it advances only when its parent advances.
        assertNull(RecurrenceBookkeeping.stampResolvedAt("▣ Water plants {recur(after: \"3d\")}", 0, "UTC"))
    }

    @Test
    fun `is idempotent — already-stamped line returns null`() {
        val line = "☑ Water plants {recur(after: \"3d\")} {.resolved_at: parse_datetime(\"1970-01-01 00:00:00\")}"
        assertNull(RecurrenceBookkeeping.stampResolvedAt(line, 0, "UTC"))
    }

    // ─────────────────────────── stampCanceledAt ───────────────────────────

    @Test
    fun `stamps canceled_at on a cancelled task, without a due anchor`() {
        val out = RecurrenceBookkeeping.stampCanceledAt("⊘ Water plants {recur(after: \"3d\")}", 0, "UTC")!!
        assertEquals("1970-01-01T00:00:00", canceledIso(out))
        assertNull(dueIso(out)) // cancel never advances → no occurrence anchor
    }

    @Test
    fun `stampCanceledAt returns null for a non-cancelled line`() {
        assertNull(RecurrenceBookkeeping.stampCanceledAt("☑ Water plants {recur(after: \"3d\")}", 0, "UTC"))
        assertNull(RecurrenceBookkeeping.stampCanceledAt("☐ Water plants {recur(after: \"3d\")}", 0, "UTC"))
        assertNull(RecurrenceBookkeeping.stampCanceledAt("▣ Water plants {recur(after: \"3d\")}", 0, "UTC"))
    }

    @Test
    fun `stampCanceledAt is idempotent`() {
        assertNull(RecurrenceBookkeeping.stampCanceledAt("⊘ Abandoned {.canceled_at: parse_datetime(\"1970-01-01 00:00:00\")}", 0, "UTC"))
    }

    // ─────────────────────────── setTemporalDirective ───────────────────────────

    @Test
    fun `appends a new directive with a leading space`() {
        assertEquals(
            "☑ Task {.resolved_at: parse_datetime(\"1970-01-01 00:00:00\")}",
            RecurrenceBookkeeping.setTemporalDirective("☑ Task", "resolved_at", "1970-01-01 00:00:00"),
        )
    }

    @Test
    fun `replaces an existing directive in place, preserving surrounding text`() {
        val line = "☑ Task {.due: parse_datetime(\"2020-01-01 00:00\")} trailing"
        assertEquals(
            "☑ Task {.due: parse_datetime(\"2030-06-15 12:00:00\")} trailing",
            RecurrenceBookkeeping.setTemporalDirective(line, "due", "2030-06-15 12:00:00"),
        )
    }

    // ─────────────────────────── removeDirective ───────────────────────────

    @Test
    fun `removeDirective removes a directive with its leading separator space`() {
        val line = "☑ Task {.due: parse_datetime(\"2026-01-01 09:00\")} {.resolved_at: parse_datetime(\"2026-01-01 10:00\")}"
        assertEquals("☑ Task {.due: parse_datetime(\"2026-01-01 09:00\")}", RecurrenceBookkeeping.removeDirective(line, "resolved_at"))
    }

    @Test
    fun `removeDirective is a no-op when the key is absent`() {
        val line = "☑ Task {.due: parse_datetime(\"2026-01-01 09:00\")}"
        assertEquals(line, RecurrenceBookkeeping.removeDirective(line, "resolved_at"))
    }

    // ─────────────────────────── advanceCompletedOccurrence ───────────────────────────

    private fun utcMs(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

    private val after =
        "☑ Water {recur(after: \"3d\")} {.due: parse_datetime(\"2026-01-01 09:00\")} {.resolved_at: parse_datetime(\"2026-01-01 10:00\")}"

    @Test
    fun `advances an after line to resolved_at plus interval once that time arrives`() {
        val now = utcMs(2026, 1, 5) // past nextDue = Jan 1 10:00 + 3d = Jan 4 10:00
        val r = RecurrenceBookkeeping.advanceCompletedOccurrence(after, now, "UTC")!!
        assertTrue(r.newLineText.startsWith("☐ "))
        assertTrue(r.newLineText.contains("{.due: parse_datetime(\"2026-01-04 10:00:00\")}"))
        assertFalse(r.newLineText.contains("resolved_at"))
        assertEquals(utcMs(2026, 1, 1, 9, 0), r.anchorMs) // finished occurrence's due
        assertEquals("2026-01-01T09:00:00", r.dueIso)
        assertEquals("2026-01-01T10:00:00", r.resolvedAtIso)
    }

    @Test
    fun `save advances before the next occurrence is due`() {
        assertNotNull(RecurrenceBookkeeping.advanceCompletedOccurrence(after, utcMs(2026, 1, 2), "UTC"))
    }

    @Test
    fun `advances a calendar rrule line to the next occurrence of the rule`() {
        val line = "☑ Standup {recur(\"FREQ=DAILY\")} {.due: parse_datetime(\"2026-01-01 09:00\")} {.resolved_at: parse_datetime(\"2026-01-01 09:30\")}"
        val r = RecurrenceBookkeeping.advanceCompletedOccurrence(line, utcMs(2026, 1, 3), "UTC")!!
        assertTrue(r.newLineText.contains("{.due: parse_datetime(\"2026-01-02 09:00:00\")}"))
        assertTrue(r.newLineText.startsWith("☐ "))
        assertEquals(utcMs(2026, 1, 1, 9, 0), r.anchorMs)
    }

    @Test
    fun `returns null for a non-completed or non-recurring line`() {
        assertNull(RecurrenceBookkeeping.advanceCompletedOccurrence(after.replaceFirst("☑", "☐"), utcMs(2026, 1, 5), "UTC"))
        assertNull(RecurrenceBookkeeping.advanceCompletedOccurrence("☑ File taxes {.due: parse_datetime(\"2026-01-01 09:00\")}", utcMs(2026, 1, 5), "UTC"))
    }

    @Test
    fun `returns null when a completed recurring line was never stamped`() {
        val line = "☑ Water {recur(after: \"3d\")} {.due: parse_datetime(\"2026-01-01 09:00\")}"
        assertNull(RecurrenceBookkeeping.advanceCompletedOccurrence(line, utcMs(2030, 1, 1), "UTC"))
    }
}
