package org.alkaline.taskbrain.dsl

import org.alkaline.taskbrain.data.toNote
import org.alkaline.taskbrain.data.AttentionLevel
import org.alkaline.taskbrain.data.Recurrence
import org.alkaline.taskbrain.data.Stage
import org.alkaline.taskbrain.dsl.TaskConfigExtractor.extractAttrs
import org.alkaline.taskbrain.dsl.TaskConfigExtractor.extractTaskConfig
import org.alkaline.taskbrain.dsl.runtime.values.DateTimeVal
import org.alkaline.taskbrain.dsl.runtime.values.DateVal
import org.alkaline.taskbrain.dsl.runtime.values.DayTimeOffsetVal
import org.alkaline.taskbrain.dsl.runtime.values.StringVal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parity companion: web/src/__tests__/dsl/taskConfig.test.ts asserts the SAME lines
 * produce the SAME recurrence/stages/attrs/glyph. The nine worked examples are the
 * DSL spec's feature matrix.
 */
class TaskConfigExtractorTest {

    @Test
    fun `deadline no nag — a bare due, no recur or stages`() {
        val c = extractTaskConfig("""☐ File taxes {.due: parse_datetime("2026-04-15 17:00")}""")
        assertEquals('☐', c.glyph)
        assertEquals(Recurrence.None, c.recurrence)
        assertEquals(emptyList<Stage>(), c.stages)
        assertEquals(DateTimeVal("2026-04-15T17:00:00"), c.attrs.due)
    }

    @Test
    fun `one-shot alarm — escalate alarm 0 is a single at-due stage, no recur`() {
        val c = extractTaskConfig("""☐ Call dentist {escalate(alarm: "0")} {.due: parse_datetime("2026-09-05 09:00")}""")
        assertEquals(Recurrence.None, c.recurrence)
        assertEquals(listOf(Stage(AttentionLevel.DEVICE_ALARM, 0L)), c.stages)
    }

    @Test
    fun `daily reminder — rrule plus a top_n stage two fixed hours before due`() {
        val c = extractTaskConfig("""☐ Take vitamins {recur("FREQ=DAILY")} {escalate(top_n: "-2h")} {.due: parse_datetime("2026-01-01 08:00")}""")
        assertEquals(Recurrence.Rrule("FREQ=DAILY"), c.recurrence)
        assertEquals(listOf(Stage(AttentionLevel.DEVICE_TOP_N, -2 * 3_600_000L)), c.stages)
    }

    @Test
    fun `deferred plain task — start is an absolute date, no recur or escalate`() {
        val c = extractTaskConfig("""☐ Start tax prep {.start: parse_date("2026-03-01")}""")
        assertEquals(Recurrence.None, c.recurrence)
        assertEquals(emptyList<Stage>(), c.stages)
        assertEquals(DateVal("2026-03-01"), c.attrs.start)
    }

    @Test
    fun `after-completion recurrence — recur after 3d folds to a 3-day interval`() {
        val c = extractTaskConfig("""☐ Water plants {recur(after: "3d")} {escalate(top_n: "-2h")} {.due: parse_datetime("2026-01-01 09:00")}""")
        assertEquals(Recurrence.AfterCompletion(3 * 86_400_000L), c.recurrence)
        assertEquals(listOf(Stage(AttentionLevel.DEVICE_TOP_N, -2 * 3_600_000L)), c.stages)
    }

    @Test
    fun `weekday alarm surfaced two days early — every layer at once`() {
        val c = extractTaskConfig(
            """☐ Standup prep {recur("FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR")} {escalate(bleed: "-30m", alarm: "0")} {.start: parse_day_time_offset("-2d")} {.due: parse_datetime("2026-01-05 09:00")}"""
        )
        assertEquals(Recurrence.Rrule("FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR"), c.recurrence)
        assertEquals(
            listOf(
                Stage(AttentionLevel.DEVICE_BLEED, -30 * 60_000L),
                Stage(AttentionLevel.DEVICE_ALARM, 0L),
            ),
            c.stages,
        )
        assertEquals(DayTimeOffsetVal(-2, 0L), c.attrs.start)
    }

    @Test
    fun `prominence override is captured as a raw string value`() {
        val c = extractTaskConfig("""☐ Dim me {.prominence: "hidden"}""")
        assertEquals(StringVal("hidden"), c.attrs.prominence)
    }

    @Test
    fun `plain text with no directives — all defaults, no glyph`() {
        val c = extractTaskConfig("just a normal line")
        assertNull(c.glyph)
        assertEquals(Recurrence.None, c.recurrence)
        assertEquals(emptyList<Stage>(), c.stages)
        assertNull(c.attrs.due)
        assertNull(c.attrs.start)
        assertNull(c.attrs.prominence)
        assertNull(c.attrs.resolvedAt)
        assertNull(c.attrs.canceledAt)
    }

    @Test
    fun `recognizes canceled_at (cancellation audit record) and flattens it`() {
        val c = extractTaskConfig("""⊘ Abandoned {.canceled_at: parse_datetime("2026-04-15 17:00")}""")
        assertEquals(DateTimeVal("2026-04-15T17:00:00"), c.attrs.canceledAt)
        assertEquals(
            mapOf("canceled_at" to "2026-04-15T17:00:00"),
            extractAttrs("""⊘ Abandoned {.canceled_at: parse_datetime("2026-04-15 17:00")}"""),
        )
    }

    @Test
    fun `ignores unrelated or malformed directives without throwing`() {
        val c = extractTaskConfig("""☑ Done {some_unknown_thing(} {recur("FREQ=DAILY")}""")
        assertEquals('☑', c.glyph)
        assertEquals(Recurrence.Rrule("FREQ=DAILY"), c.recurrence)
    }

    @Test
    fun `escalate maps device levels in ranked order regardless of arg order`() {
        val c = extractTaskConfig("""☐ x {escalate(alarm: "0", top_n: "-2h")}""")
        // toStages emits top_n, bleed, alarm in level order — not argument order.
        assertTrue(c.stages.map { it.level } == listOf(AttentionLevel.DEVICE_TOP_N, AttentionLevel.DEVICE_ALARM))
    }

    // ==================== extractAttrs (the derived NoteBranch.attrs bag) ====================

    @Test
    fun `extractAttrs flattens due to a sortable ISO string`() {
        assertEquals(
            mapOf("due" to "2026-04-15T17:00:00"),
            extractAttrs("""☐ File taxes {.due: parse_datetime("2026-04-15 17:00")}"""),
        )
    }

    @Test
    fun `extractAttrs flattens an absolute date start and a due-relative offset start`() {
        assertEquals(mapOf("start" to "2026-03-01"), extractAttrs("""☐ x {.start: parse_date("2026-03-01")}"""))
        assertEquals(mapOf("start" to "-2d"), extractAttrs("""☐ x {.start: parse_day_time_offset("-2d")}"""))
    }

    @Test
    fun `extractAttrs carries prominence and all four together`() {
        assertEquals(mapOf("prominence" to "hidden"), extractAttrs("""☐ x {.prominence: "hidden"}"""))
        assertEquals(
            mapOf("start" to "-2d", "due" to "2026-01-05T09:00:00", "prominence" to "hidden"),
            extractAttrs(
                """☐ Standup {recur("FREQ=DAILY")} {escalate(alarm: "0")} {.start: parse_day_time_offset("-2d")} {.due: parse_datetime("2026-01-05 09:00")} {.prominence: "hidden"}"""
            ),
        )
    }

    @Test
    fun `extractAttrs is empty for a line with no task attributes`() {
        assertEquals(emptyMap<String, Any>(), extractAttrs("just a normal line"))
        // recur/escalate are rules, NOT occurrence attributes — they stay out of the bag.
        assertEquals(emptyMap<String, Any>(), extractAttrs("""☐ Take vitamins {recur("FREQ=DAILY")} {escalate(top_n: "-2h")}"""))
    }
    @Test fun `reactivation is an inert occurrence attribute and is derived into attrs`() {
        org.alkaline.taskbrain.dsl.runtime.NotePropertyHandler.setProperty(
            org.alkaline.taskbrain.dsl.runtime.values.NoteVal(org.alkaline.taskbrain.data.NoteBranch().toNote()),
            "reactivated_at", DateTimeVal("2026-01-02T12:00:00"), org.alkaline.taskbrain.dsl.runtime.Environment())
        assertEquals(mapOf("reactivated_at" to "2026-01-02T12:00:00"), extractAttrs("""{.reactivated_at: parse_datetime("2026-01-02 12:00:00")}"""))
    }


    // Parity: web taskConfig.test 'task attributes evaluate without a current note'.
    @Test fun `task attributes evaluate without a current note (a completed occurrence row has none)`() {
        for (key in listOf("due", "resolved_at", "canceled_at", "start", "prominence", "reactivated_at")) {
            assertNull(key, org.alkaline.taskbrain.dsl.directives.DirectiveFinder.executeDirective(
                """{.$key: parse_datetime("2026-01-02 12:00")}""", emptyList(), null).result.error)
        }
        // Other note access still needs the note.
        assertTrue(org.alkaline.taskbrain.dsl.directives.DirectiveFinder.executeDirective(
            """{.name}""", emptyList(), null).result.error!!.contains("No current note"))
    }

    @Test fun `scheduling attribute diagnostics name the accepted values (exact text, parity with web)`() {
        fun error(directive: String, line: String = "☐ Task $directive") = TaskConfigExtractor.attributeDisplayError(directive, line)
        assertEquals("Unrecognized start: use a date or datetime, or a due-relative day/time offset.", error("""{.start: "tomorrow"}"""))
        assertEquals("Unrecognized due: use a date or datetime.", error("""{.due: "soon"}"""))
        assertEquals("Unrecognized prominence: use \"hidden\", \"dimmed\", or \"normal\".", error("""{.prominence: "unknown"}"""))
        assertEquals("relative .start also needs .due to be set", error("""{.start: parse_day_time_offset("-1d")}"""))
        assertNull(error("""{.start: parse_day_time_offset("-1d")}""", """☐ Task {.due: parse_date("2026-01-02")} {.start: parse_day_time_offset("-1d")}"""))
        assertNull(error("""{.prominence: "dimmed"}"""))
    }

    // Parity: web taskConfig.test 'task glyph detection matches the line-prefix convention'.
    @Test fun `task glyph detection matches the line-prefix convention`() {
        val cases = listOf("☑ done" to '☑', "\t\t⊘ x" to '⊘', "▣ y" to '▣', "☐ z" to '☐',
            "☑done" to null, "  ☑ x" to null, "• bullet" to null, "plain" to null)
        for ((text, glyph) in cases) {
            org.junit.Assert.assertEquals(text, glyph, TaskConfigExtractor.extractTaskConfig(text).glyph)
            org.junit.Assert.assertEquals(text, glyph, TaskConfigExtractor.extractTaskConfig("$text {.due: parse_date(\"2026-12-10\")}").glyph)
        }
    }
}
