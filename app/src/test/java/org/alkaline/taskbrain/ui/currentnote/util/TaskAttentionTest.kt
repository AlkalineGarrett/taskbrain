package org.alkaline.taskbrain.ui.currentnote.util

import org.alkaline.taskbrain.data.*
import org.alkaline.taskbrain.dsl.TaskAttention
import org.alkaline.taskbrain.dsl.VisibilityBand
import org.alkaline.taskbrain.ui.currentnote.TaskActivationState
import org.alkaline.taskbrain.dsl.RecurrenceBookkeeping
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class TaskAttentionTest {
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    @Test fun gateThenOverrideKeepsDeviceEscalationIndependent() {
        val stages = listOf(Stage(AttentionLevel.DEVICE_ALARM, 0))
        assertEquals(AttentionLevel.HIDDEN, prominenceAt(99, 0, stages, 100, false, AttentionLevel.NORMAL))
        for (override in listOf(AttentionLevel.HIDDEN, AttentionLevel.DIMMED, AttentionLevel.NORMAL)) {
            assertEquals(override, prominenceAt(100, 0, stages, 100, false, override))
            assertEquals(AttentionLevel.DEVICE_ALARM, levelAt(100, 0, stages, 100, false))
        }
        assertEquals(AttentionLevel.NORMAL, prominenceAt(100, 0, stages, null, false, null))
        assertEquals(AttentionLevel.NORMAL, prominenceAt(100, 0, stages, null, false, AttentionLevel.DEVICE_ALARM))
        assertEquals(AttentionLevel.NORMAL, levelAt(100, 0, stages, null, true))
    }

    @Test fun dateAndDatetimeResolveAtLocalMidnight() {
        val start = ms("2026-09-09T07:00:00Z")
        for (value in listOf("""parse_date("2026-09-09")""", """parse_datetime("2026-09-09 00:00:00")""")) {
            val config = TaskAttention.compile("☐ Task {.start: $value}", "America/Los_Angeles")
            assertEquals(start, config.startMs)
            assertEquals(AttentionLevel.HIDDEN, config.prominence(start - 1))
            assertEquals(AttentionLevel.NORMAL, config.prominence(start))
        }
    }

    @Test fun calendarDaysDifferFromElapsedHoursAcrossDstAndFollowDueEdits() {
        fun compile(offset: String, due: String = "2026-03-09 08:00:00") = TaskAttention.compile(
            """☐ Task {.due: parse_datetime("$due")} {.start: parse_day_time_offset("$offset")}""", "America/Los_Angeles")
        assertEquals(ms("2026-03-08T15:00:00Z"), compile("-1d").startMs)
        assertEquals(ms("2026-03-07T16:00:00Z"), compile("-2d").startMs)
        assertEquals(ms("2026-03-07T15:00:00Z"), compile("-48h").startMs)
        assertEquals(ms("2026-03-09T15:00:00Z"), compile("-1d", "2026-03-10 08:00:00").startMs)
    }

    @Test fun invalidOrUnanchoredAttributesStayVisible() {
        for (attr in listOf(""".start: "tomorrow"""", """.start: parse_day_time_offset("-1d")""",
            """.prominence: "unknown"""", """.prominence: "device_alarm"""")) {
            assertEquals(AttentionLevel.NORMAL, TaskAttention.compile("☐ Task {$attr}", "UTC").prominence(0))
        }
    }

    @Test fun rolloverClearsOverrideAndKeepsStartRule() {
        val text = """☑ Ping {recur(after: "1m")} {.due: parse_datetime("2026-01-01 00:00:00")} {.resolved_at: parse_datetime("2026-01-01 00:00:00")} {.prominence: "dimmed"} {.prominence: "hidden"} {.start: parse_day_time_offset("-10s")}"""
        assertNotNull(RecurrenceBookkeeping.advanceCompletedOccurrence(text, "UTC"))
        val result = RecurrenceBookkeeping.advanceCompletedOccurrence(text, "UTC")!!
        assertFalse(result.newLineText.contains(".prominence"))
        assertTrue(result.newLineText.contains(".start:"))
        assertTrue(result.newLineText.startsWith("☐ Ping"))
        assertEquals(AttentionLevel.NORMAL, TaskAttention.compile(result.newLineText, "UTC").prominence(ms("2026-01-01T00:01:00Z")))
    }

    @Test fun displayHidesSubtreePreservesTitleAndReleasesAtGate() {
        val texts = listOf("""Note {.prominence: "hidden"}""", """☐ Parent {.start: parse_datetime("2026-01-01 00:01:00")}""",
            "\t• Child", """☐ Dim {.prominence: "dimmed"}""", "☑ Done")
        val configs = texts.map { TaskAttention.compile(it, "UTC") }
        val base = CompletedLineUtils.computeCompletedDisplay(setOf(4), emptySet(), texts, false)
        val before = applyTaskAttention(base, texts, configs, ms("2026-01-01T00:00:00Z"), { _, _ -> true })
        assertEquals(setOf(1, 2, 4), before.effectiveHidden)
        assertTrue(3 in before.fadedIndices)
        assertTrue(before.displayItems.any { it is CompletedLineUtils.DisplayItem.CompletedPlaceholder && it.scheduled })
        assertEquals(setOf(4), applyTaskAttention(base, texts, configs, ms("2026-01-01T00:01:00Z"), { _, _ -> true }).effectiveHidden)
        assertEquals(emptySet<Int>(), applyTaskAttention(base, texts, configs, ms("2026-01-01T00:00:00Z"), { _, _ -> false }).effectiveHidden)
    }

    @Test fun mixedHiddenBlocksMatchGutterGrouping() {
        val texts = listOf("Note", "☑ Done", """☐ Hidden {.prominence: "hidden"}""")
        val base = CompletedLineUtils.computeCompletedDisplay(setOf(1), emptySet(), texts, false)
        val result = applyTaskAttention(base, texts, texts.map { TaskAttention.compile(it, "UTC") }, 0, { _, _ -> true })
        assertEquals(listOf(CompletedLineUtils.DisplayItem.VisibleLine(0),
            CompletedLineUtils.DisplayItem.CompletedPlaceholder(1, 0, 1),
            CompletedLineUtils.DisplayItem.CompletedPlaceholder(1, 0, 2, scheduled = true)), result.displayItems)
    }

    @Test fun bandClassifierAndDefaultCurve() {
        val now = ms("2026-09-13T12:00:00Z")
        fun band(text: String) = TaskAttention.compile(text, "UTC").band(now)
        assertEquals(VisibilityBand.Future, band("""☐ Later {.due: parse_date("2026-09-14")}"""))
        assertEquals(VisibilityBand.Active, band("""☐ Today {.due: parse_datetime("2026-09-13 23:00")}"""))
        assertEquals(VisibilityBand.Hidden, band("""☐ Hidden {.prominence: "hidden"}"""))
        assertEquals(VisibilityBand.Active, band("""☐ Dim {.prominence: "dimmed"}"""))
        assertEquals(VisibilityBand.Completed, band("☑ Done"))
        assertEquals(VisibilityBand.Future, band("""☐ Gated {.start: parse_date("2026-09-14")} {.prominence: "normal"}"""))
        assertEquals(VisibilityBand.Active, band("""☐ Early {.due: parse_date("2026-09-15")} {.start: parse_date("2026-09-12")}"""))
    }

    @Test fun tenInterleavedItemsPartitionStably() {
        val texts = listOf("Note", "☐ A", "☑ C1", """☐ H1 {.prominence: "hidden"}""",
            """☐ F1 {.due: parse_date("2026-09-14")}""", "☐ B", """☐ F3 {.due: parse_date("2026-09-16")}""",
            "⊘ C2", """☐ H2 {.prominence: "hidden"}""", """☐ F2 {.due: parse_date("2026-09-15")}""", "☐ C")
        assertEquals(listOf(0,6,9,4,1,5,10,3,8,2,7), CompletedLineUtils.sortCompletedToBottomIndexed(texts, ms("2026-09-13T12:00:00Z"), "UTC"))
    }

    @Test fun shownByDefaultAndDerivedGlyphs() {
        val now = ms("2026-09-13T12:00:00Z")
        val texts = listOf("Note", """☐ Future {.due: parse_date("2026-09-14")}""", """☐ Hidden {.prominence: "hidden"}""")
        val configs = texts.map { TaskAttention.compile(it, "UTC") }
        val base = CompletedLineUtils.computeCompletedDisplay(emptySet(), emptySet(), texts, false)
        assertTrue(applyTaskAttention(base, texts, configs, now, { _, _ -> false }).effectiveHidden.isEmpty())
        val collapsed = applyTaskAttention(base, texts, configs, now, { _, _ -> true })
        assertEquals(3, collapsed.displayItems.size)
        assertEquals("⧖", configs[1].marker(now))
        assertEquals("", configs[1].marker(now + 86400000))
        assertEquals("↺", TaskAttention.compile("""☐ Repeat {recur(after: "1d")}""", "UTC").marker(now))
    }

    @Test fun arrivalHighlightExpiresAndDoesNotMarkEnteringFuture() {
        val now = ms("2026-09-13T12:00:00Z")
        val configs = listOf(TaskAttention.compile("""☐ Future {.start: parse_datetime("2026-09-13 12:01")}""", "UTC"))
        val tracker = TaskActivationState()
        assertTrue(tracker.observe(listOf("id"), configs, now).isEmpty())
        assertEquals(setOf("id"), tracker.observe(listOf("id"), configs, now + 60000))
        assertTrue(tracker.observe(listOf("id"), configs, now + 65000).isEmpty())
        assertTrue(tracker.observe(listOf("id"), configs, now).isEmpty())
    }

    @Test fun arrivalsReorderWithoutRepositioningPendingCheckboxChanges() {
        val now = ms("2026-09-13T12:00:00Z")
        val texts = listOf("Note",
            """☐ Far {.due: parse_date("2026-09-16")} {.start: parse_datetime("2026-09-13 12:01")}""",
            """☐ Near {.due: parse_date("2026-09-14")}""", "☐ Active")
        val ids = listOf("root", "far", "near", "active")
        val tracker = org.alkaline.taskbrain.ui.currentnote.TaskBandOrderState()
        assertEquals(listOf(0,1,2,3), tracker.observe(ids, texts, now, "UTC", 1))
        assertEquals(listOf(0,2,1,3), tracker.observe(ids, texts, now + 60000, "UTC", 1))
        val checked = texts.mapIndexed { i, text -> if (i == 1) text.replace("☐", "☑") else text }
        assertNull(tracker.observe(ids, checked, now + 61000, "UTC", 1))
    }
    @Test fun historyProjectionSlotsRespectSiblingBoundariesAndSpacers() {
        val texts = listOf("Title", "☐ Parent", "\t☐ Child", "\t• Peer", "☐ Root peer", "", "☐ Next section")
        assertEquals(4, org.alkaline.taskbrain.ui.currentnote.occurrenceViewEnd(texts, 1))
        assertEquals(3, org.alkaline.taskbrain.ui.currentnote.occurrenceViewEnd(texts, 2))
        assertEquals(6, org.alkaline.taskbrain.ui.currentnote.occurrenceViewEnd(texts, 6))
    }

    @Test fun liveBandOrderPreservesFocusedIdentityAndDirtyBaseline() {
        val now = ms("2026-09-13T12:00:00Z")
        val state = org.alkaline.taskbrain.ui.currentnote.EditorState()
        state.initFromNoteLines(listOf(
            "Note" to listOf("id0"),
            """☐ Far {.due: parse_date("2026-09-16")} {.start: parse_datetime("2026-09-13 12:01")}""" to listOf("id1"),
            """☐ Near {.due: parse_date("2026-09-14")}""" to listOf("id2"),
            "☐ Active" to listOf("id3")), preserveCursor = false, parentBranchIds = listOf(null, "id0", "id0", "id0"))
        val controller = org.alkaline.taskbrain.ui.currentnote.EditorController(state)
        val session = org.alkaline.taskbrain.ui.currentnote.EditSession("id0", state, controller)
        val tracker = org.alkaline.taskbrain.ui.currentnote.TaskBandOrderState()
        fun reconcile(time: Long) {
            val ids = state.lines.map { it.effectiveId }
            tracker.observe(ids, CompletedLineUtils.toTabIndentedTexts(state.lines), time, "UTC", state.attentionSaveVersion)?.let { order ->
                controller.applyBandDisplayOrder(order.map { ids[it] }, time, "UTC")
            }
        }
        controller.setCursor("id3", 0)
        reconcile(now)
        assertFalse(session.isDirty)
        reconcile(now + 60_000)
        assertEquals(listOf("id0", "id2", "id1", "id3"), state.lines.map { it.effectiveId })
        assertEquals("id3", state.focusedLineId)
        assertFalse(session.isDirty)
        controller.toggleCheckboxOnLine("id1")
        reconcile(now + 60_001)
        assertEquals(listOf("id0", "id2", "id1", "id3"), state.lines.map { it.effectiveId })
        assertTrue(session.isDirty)
        controller.toggleCheckboxOnLine("id1")
        assertFalse(session.isDirty)
    }


    // Parity: web taskAttention.test.ts "due curve and arrival edge cases".
    @Test fun dateOnlyDueEqualsMidnightDatetimeDue() {
        val now = ms("2026-09-13T12:00:00Z")
        val dateOnly = TaskAttention.compile("""☐ A {.due: parse_date("2026-09-14")}""", "UTC")
        val midnight = TaskAttention.compile("""☐ B {.due: parse_datetime("2026-09-14 00:00")}""", "UTC")
        assertEquals(dateOnly.anchorMs, midnight.anchorMs)
        assertEquals(dateOnly.startMs, midnight.startMs)
        assertEquals(VisibilityBand.Future, dateOnly.band(now))
        assertEquals(VisibilityBand.Future, midnight.band(now))
    }

    @Test fun explicitFutureStartOverridesDueToday() {
        val now = ms("2026-09-13T12:00:00Z")
        assertEquals(VisibilityBand.Future, TaskAttention.compile("""☐ A {.due: parse_date("2026-09-13")} {.start: parse_datetime("2026-09-13 13:00")}""", "UTC").band(now))
    }

    @Test fun escalationCurveHoldsBackATaskDueLaterToday() {
        val now = ms("2026-09-13T12:00:00Z")
        val curve = TaskAttention.compile("""☐ A {.due: parse_datetime("2026-09-13 12:30")} {escalate(top_n: "-10m")}""", "UTC")
        assertEquals(VisibilityBand.Future, curve.band(now))
        assertEquals(VisibilityBand.Active, curve.band(now + 20 * 60_000))
        assertEquals(VisibilityBand.Active, TaskAttention.compile("""☐ A {.due: parse_datetime("2026-09-13 12:30")}""", "UTC").band(now))
    }

    @Test fun arrivalOnOpenHighlightsOnlyWhenStartPassedAfterLastSave() {
        val now = ms("2026-09-13T12:00:00Z")
        val configs = listOf(TaskAttention.compile("""☐ Future {.start: parse_datetime("2026-09-13 11:59")}""", "UTC"))
        assertEquals(setOf("id"), TaskActivationState().observe(listOf("id"), configs, now, now - 5 * 60_000))
        assertTrue(TaskActivationState().observe(listOf("id"), configs, now, now - 30_000).isEmpty())
        assertTrue(TaskActivationState().observe(listOf("id"), configs, now, null).isEmpty())
    }

    // Parity: web taskAttention.test.ts "applies a live band reorder by line id, and skips it if
    // the lines changed since it was computed".
    @Test fun liveBandReorderAppliesByIdAndSkipsWhenLinesChanged() {
        val state = org.alkaline.taskbrain.ui.currentnote.EditorState()
        state.initFromNoteLines(listOf("Note" to listOf("o0"), "☐ A" to listOf("o1"), "☐ B" to listOf("o2")),
            preserveCursor = false, parentBranchIds = listOf(null, "o0", "o0"))
        val controller = org.alkaline.taskbrain.ui.currentnote.EditorController(state)
        val idOrder = listOf("o0", "o2", "o1")
        val inserted = org.alkaline.taskbrain.ui.currentnote.LineState("☐ New").also { it.branchIds = listOf("o3"); it.parentBranchId = "o0" }
        state.lines.add(inserted)
        controller.applyBandDisplayOrder(idOrder, 0, "UTC")
        assertEquals(listOf("Note", "☐ A", "☐ B", "☐ New"), state.lines.map { it.text })
        state.lines.removeAt(3)
        controller.applyBandDisplayOrder(idOrder, 0, "UTC")
        assertEquals(listOf("Note", "☐ B", "☐ A"), state.lines.map { it.text })
    }
}
