package org.alkaline.taskbrain.ui.currentnote

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.alkaline.taskbrain.dsl.RecurrenceBookkeeping
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WallClockDeadlineTest {
    private val completed = """☑ Ping {recur(after: "1m")} {.due: parse_datetime("2026-01-01 00:00:00")} {.resolved_at: parse_datetime("2026-01-01 00:00:00")}"""
    private val start = java.time.Instant.parse("2026-01-01T00:00:00Z").toEpochMilli()

    @Test fun `rolls at deadline without navigation`() = runTest {
        var text = completed
        val at = RecurrenceBookkeeping.nextCompletedOccurrenceAt(text, "UTC")!!
        launch {
            awaitWallClockDeadline(at) { start + testScheduler.currentTime }
            text = RecurrenceBookkeeping.advanceCompletedOccurrence(text, start + testScheduler.currentTime, "UTC")!!.newLineText
        }
        advanceTimeBy(59_999)
        runCurrent()
        assertEquals(completed, text)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(text.startsWith("☐ Ping"))
        assertFalse(text.contains(".resolved_at"))
        assertTrue(text.contains("2026-01-01 00:01:00"))
        assertNull(RecurrenceBookkeeping.nextCompletedOccurrenceAt(text, "UTC"))
    }

    @Test fun `leaving cancels and resume catches up immediately`() = runTest {
        var fired = 0
        val job = launch {
            awaitWallClockDeadline(start + 60_000) { start + testScheduler.currentTime }
            fired++
        }
        runCurrent()
        job.cancel()
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(0, fired)
        awaitWallClockDeadline(start + 60_000) { start + testScheduler.currentTime }
        fired++
        assertEquals(1, fired)
    }

    // A recurring line with a due but no resolved_at yet: stampResolvedAt decides which glyphs
    // qualify to resolve (and thus can later advance). ☑ and a recurring ⊘ do; a standalone ▣
    // does NOT (it advances only when its parent advances); an unstamped ☐ has no next occurrence.
    private val unstamped = """☑ Ping {recur(after: "1m")} {.due: parse_datetime("2026-01-01 00:00:00")}"""

    @Test fun `stampResolvedAt qualifies checked and recurring-cancelled, excludes implied`() {
        assertNotNull(RecurrenceBookkeeping.stampResolvedAt(unstamped, start, "UTC"))
        assertNotNull(RecurrenceBookkeeping.stampResolvedAt(unstamped.replace("☑", "⊘"), start, "UTC"))
        assertNull(RecurrenceBookkeeping.stampResolvedAt(unstamped.replace("☑", "▣"), start, "UTC"))
        assertNull(RecurrenceBookkeeping.nextCompletedOccurrenceAt(unstamped.replace("☑", "☐"), "UTC"))
    }
}
