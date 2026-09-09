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
    fun `checking starts recurrence without saving and rechecking resets the clock`() {
        val (controller, state) = controllerWith("""☐ Ping {recur(after: "1m")}""")
        val id = state.lines[0].effectiveId
        controller.toggleCheckboxOnLine(id, 0, "UTC")
        assertEquals(0, controller.reconcileOnLoad(59_999, "UTC").size)
        controller.toggleCheckboxOnLine(id, 10_000, "UTC")
        controller.toggleCheckboxOnLine(id, 30_000, "UTC")
        assertEquals(0, controller.reconcileOnLoad(60_000, "UTC").size)
        assertEquals(1, controller.reconcileOnLoad(90_000, "UTC").size)
        assertTrue(state.lines[0].text.startsWith("☐ Ping"))
        assertEquals(id, state.lines[0].effectiveId)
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
        val (controller, state) = controllerWith("⊘ Abandoned {recur(after: \"3d\")}")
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
    fun `prepareForSave runs the stamp (uses the device clock and zone)`() {
        val (controller, state) = controllerWith(
            "☑ Water plants {recur(after: \"3d\")} {.due: parse_datetime(\"2026-01-01 09:00\")}",
        )
        controller.prepareForSave()
        assertTrue(state.lines[0].text.contains("{.resolved_at:"))
    }

    // ─────────────────────────── reconcileOnLoad ───────────────────────────

    private fun utcMs(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

    private val stamped =
        "☑ Water {recur(after: \"3d\")} {.due: parse_datetime(\"2026-01-01 09:00\")} {.resolved_at: parse_datetime(\"2026-01-01 10:00\")}"

    @Test
    fun `reconcileOnLoad advances a due occurrence, resets the line, and returns branchId plus rollover`() {
        val (controller, state) = controllerWith(stamped)
        state.lines[0].branchIds = listOf("seed0")
        val rollovers = controller.reconcileOnLoad(utcMs(2026, 1, 5), "UTC") // past nextDue Jan 4 10:00
        assertEquals(1, rollovers.size)
        assertEquals("seed0", rollovers[0].first)
        assertEquals(utcMs(2026, 1, 1, 9, 0), rollovers[0].second.anchorMs)
        assertTrue(state.lines[0].text.startsWith("☐ "))
        assertTrue(state.lines[0].text.contains("{.due: parse_datetime(\"2026-01-04 10:00:00\")}"))
        assertFalse(state.lines[0].text.contains("resolved_at"))
    }

    @Test
    fun `reconcileOnLoad returns nothing and leaves lines untouched when nothing is due`() {
        val (controller, state) = controllerWith(stamped)
        state.lines[0].branchIds = listOf("seed0")
        val before = state.lines[0].text
        assertTrue(controller.reconcileOnLoad(utcMs(2026, 1, 2), "UTC").isEmpty()) // before Jan 4
        assertEquals(before, state.lines[0].text)
    }

    @Test
    fun `reconcileOnLoad is idempotent — a second reconcile after advancing does nothing`() {
        val (controller, state) = controllerWith(stamped)
        state.lines[0].branchIds = listOf("seed0")
        controller.reconcileOnLoad(utcMs(2026, 1, 5), "UTC")
        assertTrue(controller.reconcileOnLoad(utcMs(2026, 1, 6), "UTC").isEmpty())
    }

    @Test
    fun `reconcileOnLoad skips a line with no branchId`() {
        val (controller, state) = controllerWith(stamped)
        state.lines[0].branchIds = emptyList() // history is keyed by branchId — no id, no roll
        assertTrue(controller.reconcileOnLoad(utcMs(2026, 1, 5), "UTC").isEmpty())
    }
}
