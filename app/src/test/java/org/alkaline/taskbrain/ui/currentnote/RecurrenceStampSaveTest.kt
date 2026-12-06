package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * Parity companion: web/src/__tests__/editor/recurrenceStampSave.test.ts.
 * Verifies prepareForSave's recurring-task completion stamp — the WIRING; the
 * pure transform is pinned in RecurrenceBookkeepingTest. epoch 0 / UTC = "1970-01-01 00:00:00".
 */
class RecurrenceStampSaveTest {

    private fun controllerWith(vararg lines: String): Pair<EditorController, EditorState> {
        val state = EditorState()
        val controller = EditorController(state)
        state.initFromTabbedText(lines.joinToString("\n"))
        state.focusedLineIndex = 0
        return controller to state
    }

    @Test
    fun `check and uncheck before save is a no-op`() {
        val (controller, state) = controllerWith("""☐ Ping {recur(after: "1m")}""")
        val id = state.lines[0].effectiveId
        val before = state.text
        controller.toggleCheckboxOnLine(id)
        assertFalse(state.text.contains(".resolved_at"))
        controller.toggleCheckboxOnLine(id)
        controller.prepareForSave(0, "UTC")
        assertEquals(before, state.text)
        assertTrue(state.historyChanges.isEmpty())
    }

    @Test
    fun `save advances immediately and keeps a retryable history intent`() {
        val (controller, state) = controllerWith("""☐ Ping {recur(after: "1m")}""")
        val id = state.lines[0].effectiveId
        controller.toggleCheckboxOnLine(id)
        controller.prepareForSave(0, "UTC")
        val after = state.text
        assertTrue(after.contains("1970-01-01 00:01:00"))
        assertTrue(after.startsWith("☐"))
        assertEquals(false, state.historyChanges[id]?.remove)
        controller.prepareForSave(30000, "UTC")
        assertEquals(after, state.text)
        assertEquals(1, state.historyChanges.size)
    }

    @Test
    fun `ghost reversal restores the occurrence without adding a host line`() {
        val (controller, state) = controllerWith("""☐ Ping {recur(after: "1d")} {.due: parse_datetime("2026-01-03 10:00")}""")
        val id = state.lines[0].effectiveId
        val entry = org.alkaline.taskbrain.data.LineHistoryEntry(id, utcMs(2026,1,2,10), "☑", "2026-01-02T10:00:00", "2026-01-02T11:00:00")
        val before = state.text
        state.occurrenceReversals[id] = entry
        state.occurrenceReversals.remove(id)
        assertEquals(before, state.text)
        state.occurrenceReversals[id] = entry
        controller.prepareForSave(utcMs(2026,1,2,12), "UTC")
        assertTrue(state.text.contains("2026-01-02 10:00:00"))
        assertTrue(state.text.contains("""{.reactivated_at: parse_datetime("2026-01-02 12:00:00")}"""))
        assertEquals(true, state.historyChanges[id]?.remove)
        assertEquals(1, state.lines.size)
    }

    @Test
    fun `a ghost unchecked then rechecked before save leaves the save a no-op`() {
        val (controller, state) = controllerWith("""☐ Ping {recur(after: "1d")} {.due: parse_datetime("2026-01-03 10:00")}""")
        val id = state.lines[0].effectiveId
        val entry = org.alkaline.taskbrain.data.LineHistoryEntry(id, utcMs(2026,1,2,10), "☑", "2026-01-02T10:00:00", "2026-01-02T11:00:00")
        val before = state.text
        state.occurrenceReversals[id] = entry
        state.occurrenceReversals.remove(id)
        controller.prepareForSave(utcMs(2026,1,2,12), "UTC")
        assertEquals(before, state.text)
        assertTrue(state.historyChanges.isEmpty())
    }

    @Test
    fun `stamps a completed recurring line at save time`() {
        val (controller, state) = controllerWith(
            "☑ Water plants {recur(after: \"3d\")} {.due: parse_datetime(\"2026-01-01 09:00\")}",
        )
        assertTrue(controller.stampResolutionOnClosedLines(0, "UTC"))
        assertTrue(state.lines[0].text.contains("{.resolved_at: parse_datetime(\"1970-01-01 00:00:00\")}"))
        assertTrue(state.lines[0].text.contains("{.due: parse_datetime(\"2026-01-01 09:00\")}")) // due untouched
    }

    @Test
    fun `stamps completed lines recurring or not, but leaves unchecked lines alone`() {
        val (controller, state) = controllerWith(
            "☑ File taxes {.due: parse_datetime(\"2026-04-15 17:00\")}", // non-recurring completed → audit stamp
            "☐ Water plants {recur(after: \"3d\")}",                      // recurring but unchecked → untouched
        )
        assertTrue(controller.stampResolutionOnClosedLines(0, "UTC"))
        assertTrue(state.lines[0].text.contains("{.resolved_at:"))
        assertFalse(state.lines[1].text.contains("resolved_at"))
    }

    @Test
    fun `stamps canceled_at on a cancelled line at save time`() {
        val (controller, state) = controllerWith("⊘ Abandoned")
        assertTrue(controller.stampResolutionOnClosedLines(0, "UTC"))
        assertTrue(state.lines[0].text.contains("{.canceled_at:"))
        assertFalse(state.lines[0].text.contains("resolved_at")) // cancel is not completion
    }

    @Test
    fun `is idempotent across repeated saves`() {
        val (controller, state) = controllerWith("☑ Water plants {recur(after: \"3d\")}")
        controller.stampResolutionOnClosedLines(0, "UTC")
        val afterFirst = state.lines[0].text
        assertFalse(controller.stampResolutionOnClosedLines(1000, "UTC")) // already stamped → no-op
        assertTrue(state.lines[0].text == afterFirst)
    }

    @Test
    fun `prepareForSave advances and carries history`() {
        val (controller, state) = controllerWith(
            "☑ Water plants {recur(after: \"3d\")} {.due: parse_datetime(\"2026-01-01 09:00\")}",
        )
        controller.prepareForSave()
        assertFalse(state.lines[0].text.contains("{.resolved_at:"))
        assertEquals(1, state.historyChanges.size)
    }

    private fun utcMs(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

    private val stamped =
        "☑ Water {recur(after: \"3d\")} {.due: parse_datetime(\"2026-01-01 09:00\")} {.resolved_at: parse_datetime(\"2026-01-01 10:00\")}"

    @Test
    fun `save advance resets the line and returns branchId plus rollover`() {
        val (controller, state) = controllerWith(stamped)
        state.lines[0].branchIds = listOf("seed0")
        val rollovers = controller.advanceRecurringOnSave(utcMs(2026, 1, 5), "UTC") // past nextDue Jan 4 10:00
        assertEquals(1, rollovers.size)
        assertEquals("seed0", rollovers[0].first)
        assertEquals(utcMs(2026, 1, 1, 9, 0), rollovers[0].second.anchorMs)
        assertTrue(state.lines[0].text.startsWith("☐ "))
        assertTrue(state.lines[0].text.contains("{.due: parse_datetime(\"2026-01-04 10:00:00\")}"))
        assertFalse(state.lines[0].text.contains("resolved_at"))
    }

    @Test
    fun `save advance is idempotent — a second advance after advancing does nothing`() {
        val (controller, state) = controllerWith(stamped)
        state.lines[0].branchIds = listOf("seed0")
        controller.advanceRecurringOnSave(utcMs(2026, 1, 5), "UTC")
        assertTrue(controller.advanceRecurringOnSave(utcMs(2026, 1, 6), "UTC").isEmpty())
    }

    @Test fun `reversal activates an early occurrence and preserves its authored start for the next one`() {
        val start = """{.start: parse_day_time_offset("-1h")}"""
        val (controller, state) = controllerWith("""☐ Ping {recur(after: "1d")} {.due: parse_datetime("2026-01-03 12:00")} $start""")
        val id = state.lines[0].effectiveId
        val now = utcMs(2026, 1, 1, 0)
        state.occurrenceReversals[id] = org.alkaline.taskbrain.data.LineHistoryEntry(id, utcMs(2026, 1, 2, 12), "☑", "2026-01-02T12:00:00", "2026-01-01T00:00:00")
        controller.prepareForSave(now, "UTC")
        assertTrue(state.text.contains(start))
        assertEquals(org.alkaline.taskbrain.dsl.VisibilityBand.Active, org.alkaline.taskbrain.dsl.TaskAttention.compile(state.text, "UTC").band(now))
        controller.toggleCheckboxOnLine(id)
        controller.prepareForSave(now, "UTC")
        assertTrue(state.text.contains(start))
        assertFalse(state.text.contains("reactivated_at"))
        assertEquals(org.alkaline.taskbrain.dsl.VisibilityBand.Future, org.alkaline.taskbrain.dsl.TaskAttention.compile(state.text, "UTC").band(now))
    }

    @Test fun `explicitly-closed recurring glyphs advance at save preserving the historical glyph`() {
        // Standalone ▣ is excluded — it no longer advances on its own (see the parent-cascade test).
        for (glyph in listOf("☑", "⊘")) {
            val (controller, state) = controllerWith("""$glyph Ping {recur(after: "1d")} {.due: parse_datetime("2026-01-02 12:00")}""")
            val id = state.lines[0].effectiveId
            controller.prepareForSave(utcMs(2026, 1, 1, 0), "UTC")
            assertTrue(state.text.contains("2026-01-03 12:00:00"))
            assertTrue(state.text.startsWith("☐"))
            assertEquals(glyph, state.historyChanges[id]?.entry?.glyph)
        }
    }

    @Test fun `advancing a parent rolls recurring implied descendants, reverts non-recurring ones, and leaves a standalone implied line alone`() {
        // Structure seeded from leading tabs: line 0 is the note title (non-task root); the
        // recurring parent and standalone line are top-level; the two ▣ children nest under
        // the parent. initFromTabbedText assigns seed0..seedN and stores tab-free text.
        val (controller, state) = controllerWith(
            "My note",
            """☑ Parent {recur(after: "1d")} {.due: parse_datetime("2026-01-02 12:00")}""",
            "\t" + """▣ Recurring child {recur(after: "1d")} {.due: parse_datetime("2026-01-02 12:00")}""",
            "\t" + """▣ Non-recurring child""",
            """▣ Standalone {recur(after: "1d")} {.due: parse_datetime("2026-01-02 12:00")}""",
        )
        controller.prepareForSave(utcMs(2026, 1, 1, 0), "UTC")
        fun line(needle: String) = state.lines.first { it.text.contains(needle) }

        // Parent (☑ recurring) advanced.
        val parent = line("Parent")
        assertTrue(parent.text.startsWith("☐"))
        assertTrue(parent.text.contains("2026-01-03 12:00:00"))
        assertEquals("☑", state.historyChanges["seed1"]?.entry?.glyph)

        // Recurring ▣ child advanced (→ ☐, due moved) and logged history.
        val recurChild = line("Recurring child")
        assertTrue(recurChild.text.startsWith("☐"))
        assertTrue(recurChild.text.contains("2026-01-03 12:00:00"))
        assertFalse(recurChild.text.contains("resolved_at"))
        assertEquals("▣", state.historyChanges["seed2"]?.entry?.glyph)

        // Non-recurring ▣ child reverted to ☐ (no history, no resolved_at).
        val nonRecurChild = line("Non-recurring child")
        assertTrue(nonRecurChild.text.startsWith("☐"))
        assertFalse(nonRecurChild.text.contains("resolved_at"))

        // Standalone recurring ▣ (no advancing parent) is left untouched.
        val standalone = line("Standalone")
        assertTrue(standalone.text.startsWith("▣"))
        assertTrue(standalone.text.contains("2026-01-02 12:00"))
        assertFalse(standalone.text.contains("resolved_at"))
    }

    @Test fun `restores a date-only historical due as a valid date directive`() {
        val (controller, state) = controllerWith("""☐ Ping {recur(after: "1d")} {.due: parse_date("2026-01-03")}""")
        val id = state.lines[0].effectiveId
        state.occurrenceReversals[id] = org.alkaline.taskbrain.data.LineHistoryEntry(id, utcMs(2026, 1, 2, 0), "☑", "2026-01-02", "2026-01-02T10:00:00")
        controller.prepareForSave(utcMs(2026, 1, 2, 12), "UTC")
        assertTrue(state.text.contains("""{.due: parse_date("2026-01-02")}"""))
        assertEquals(utcMs(2026, 1, 2, 0), org.alkaline.taskbrain.dsl.TaskAttention.compile(state.text, "UTC").anchorMs)
    }

}
