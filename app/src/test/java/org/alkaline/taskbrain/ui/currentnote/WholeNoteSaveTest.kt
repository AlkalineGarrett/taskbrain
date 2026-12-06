package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.LinePrefixes
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * Whole-note save: `prepareForSave` stamps closed lines, advances recurring occurrences,
 * cascades to implied descendants, and partitions every sibling group into bands — asserted
 * together on full notes. Parity: web/src/__tests__/editor/wholeNoteSave.test.ts.
 * Save times are 2026-01-01 10:00 UTC plus seconds per step.
 */
class WholeNoteSaveTest {
    private fun at(seconds: Int) = ZonedDateTime.of(2026, 1, 1, 10, 0, seconds, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
    private fun stamp(seconds: Int) = "2026-01-01 10:00:%02d".format(seconds)
    private fun lines(vararg l: String) = l.joinToString("\n")

    private fun editor(text: String): Pair<EditorController, EditorState> {
        val state = EditorState()
        val controller = EditorController(state)
        state.initFromTabbedText(text)
        state.focusedLineIndex = 0
        return controller to state
    }
    private fun EditorState.tabbed() = CompletedLineUtils.toTabIndentedTexts(lines).joinToString("\n")
    private fun EditorState.id(prefix: String) = lines.first { it.text.drop(2).startsWith(prefix) }.effectiveId
    private fun save(source: String, seconds: Int): String {
        val (controller, state) = editor(source)
        controller.prepareForSave(at(seconds), "UTC")
        return state.tabbed()
    }

    @Test fun `partitions bands in a flat note and stamps closed lines`() {
        val saved = save(lines(
            "Bands",
            "☐ Active A",
            """☐ Hidden A {.prominence: "hidden"}""",
            """☐ Future soon {.due: parse_date("2099-10-01")}""",
            "☑ Done A",
            "☐ Active B",
            """☐ Future far {.due: parse_date("2099-11-01")}""",
            """☐ Hidden B {.prominence: "hidden"}""",
            "⊘ Done B",
            """☐ Dim {.prominence: "dimmed"}""",
            """☐ Future middle {.due: parse_date("2099-10-15")}""",
        ), 0)
        assertEquals(lines(
            "Bands",
            """☐ Future far {.due: parse_date("2099-11-01")}""",
            """☐ Future middle {.due: parse_date("2099-10-15")}""",
            """☐ Future soon {.due: parse_date("2099-10-01")}""",
            "☐ Active A",
            "☐ Active B",
            """☐ Dim {.prominence: "dimmed"}""",
            """☐ Hidden A {.prominence: "hidden"}""",
            """☐ Hidden B {.prominence: "hidden"}""",
            """☑ Done A {.resolved_at: parse_datetime("${stamp(0)}")}""",
            """⊘ Done B {.canceled_at: parse_datetime("${stamp(0)}")}""",
        ), saved)

        // A newly hidden line leads HIDDEN; a line whose hidden override is removed trails ACTIVE.
        val hidden = save(saved.replace("☐ Active B", """☐ Active B {.prominence: "hidden"}"""), 7)
        val unhidden = save(hidden.replace("""☐ Hidden B {.prominence: "hidden"}""", "☐ Hidden B"), 14)
        assertEquals(lines(
            "Bands",
            """☐ Future far {.due: parse_date("2099-11-01")}""",
            """☐ Future middle {.due: parse_date("2099-10-15")}""",
            """☐ Future soon {.due: parse_date("2099-10-01")}""",
            "☐ Active A",
            """☐ Dim {.prominence: "dimmed"}""",
            "☐ Hidden B",
            """☐ Active B {.prominence: "hidden"}""",
            """☐ Hidden A {.prominence: "hidden"}""",
            """☑ Done A {.resolved_at: parse_datetime("${stamp(0)}")}""",
            """⊘ Done B {.canceled_at: parse_datetime("${stamp(0)}")}""",
        ), unhidden)
    }

    @Test fun `sorts only within each sibling group and keeps children with their parents`() {
        assertEquals(lines(
            "Bands under parent",
            "☐ Parent",
            "\t" + """☐ Future far {.due: parse_date("2099-11-01")}""",
            "\t" + """☐ Future middle {.due: parse_date("2099-10-15")}""",
            "\t" + """☐ Future soon {.due: parse_date("2099-10-01")}""",
            "\t☐ Active A",
            "\t☐ Active B",
            "\t\t☐ Active B child",
            "\t" + """☐ Dim {.prominence: "dimmed"}""",
            "\t" + """☐ Hidden A {.prominence: "hidden"}""",
            "\t\t☐ Hidden A child",
            "\t" + """☐ Hidden B {.prominence: "hidden"}""",
            "\t" + """☑ Done A {.resolved_at: parse_datetime("${stamp(0)}")}""",
            "\t" + """⊘ Done B {.canceled_at: parse_datetime("${stamp(0)}")}""",
            "☐ Root sibling",
        ), save(lines(
            "Bands under parent",
            "☐ Parent",
            "\t☐ Active A",
            "\t" + """☐ Hidden A {.prominence: "hidden"}""",
            "\t\t☐ Hidden A child",
            "\t" + """☐ Future soon {.due: parse_date("2099-10-01")}""",
            "\t☑ Done A",
            "\t☐ Active B",
            "\t\t☐ Active B child",
            "\t" + """☐ Future far {.due: parse_date("2099-11-01")}""",
            "\t" + """☐ Hidden B {.prominence: "hidden"}""",
            "\t⊘ Done B",
            "\t" + """☐ Dim {.prominence: "dimmed"}""",
            "\t" + """☐ Future middle {.due: parse_date("2099-10-15")}""",
            "☐ Root sibling",
        ), 0))
    }

    @Test fun `never moves a line across a blank spacer`() {
        assertEquals(lines(
            "Bands with spacer",
            """☐ Future soon {.due: parse_date("2099-10-01")}""",
            "☐ Active A",
            """☑ Done A {.resolved_at: parse_datetime("${stamp(0)}")}""",
            "",
            """☐ Future far {.due: parse_date("2099-11-01")}""",
            "☐ Active B",
            """☑ Done B {.resolved_at: parse_datetime("${stamp(0)}")}""",
        ), save(lines(
            "Bands with spacer",
            "☐ Active A",
            """☐ Future soon {.due: parse_date("2099-10-01")}""",
            "☑ Done A",
            "",
            "☐ Active B",
            "☑ Done B",
            """☐ Future far {.due: parse_date("2099-11-01")}""",
        ), 0))
    }

    @Test fun `places a newly hidden line, pasted lines, and a new child at save`() {
        val first = save(lines(
            "Edit test",
            "☐ First active",
            "☐ Last active",
            """☐ Hidden parent {.prominence: "hidden"}""",
            "\t☐ Hidden child",
            "\t☐ Child with error {1 + 1}",
            "☑ Done line",
        ), 0)
        val edited = save(first
            .replace("☐ First active", """☐ First active {.prominence: "hidden"}""")
            .replace("\t☐ Hidden child", "\t☐ Hidden child\n\t☐ New child"), 7)
        assertEquals(lines(
            "Edit test",
            "☐ Last active",
            """☐ First active {.prominence: "hidden"}""",
            """☐ Hidden parent {.prominence: "hidden"}""",
            "\t☐ Hidden child",
            "\t☐ New child",
            "\t☐ Child with error {1 + 1}",
            """☑ Done line {.resolved_at: parse_datetime("${stamp(0)}")}""",
        ), edited)
        val pasted = save(edited.replace("☐ Last active",
            "☐ Last active\n" + """☐ Pasted hidden {.prominence: "hidden"}""" + "\n" +
                """☐ Pasted future {.start: parse_datetime("2099-01-01 09:00")}""" + "\n☑ Pasted done"), 14)
        assertEquals(lines(
            "Edit test",
            """☐ Pasted future {.start: parse_datetime("2099-01-01 09:00")}""",
            "☐ Last active",
            """☐ Pasted hidden {.prominence: "hidden"}""",
            """☐ First active {.prominence: "hidden"}""",
            """☐ Hidden parent {.prominence: "hidden"}""",
            "\t☐ Hidden child",
            "\t☐ New child",
            "\t☐ Child with error {1 + 1}",
            """☑ Pasted done {.resolved_at: parse_datetime("${stamp(14)}")}""",
            """☑ Done line {.resolved_at: parse_datetime("${stamp(0)}")}""",
        ), pasted)
    }

    // B2 ("tapping one box toggles a sibling"): the save-time sort used to move text and ids
    // between line objects, so anything holding a line object silently pointed at a different
    // line after the save. Each object must stay its own line.
    @Test fun `keeps each line object bound to its own line through the save-time sort`() {
        val (controller, state) = editor(lines("Note", "☐ Active", "☑ Done", "☐ Later"))
        val before = state.lines.associateBy { it.effectiveId }
        controller.prepareForSave(at(0), "UTC")
        assertEquals(listOf("☐ Active", "☐ Later"), state.lines.drop(1).take(2).map { it.text })
        for (line in state.lines) org.junit.Assert.assertSame(before[line.effectiveId], line)
    }

    @Test fun `keeps a selection on the same text when a save reorders lines`() {
        val (controller, state) = editor(lines("Note", "☑ Done", "☐ Keep me", "☐ Other"))
        val start = state.text.indexOf("Keep me")
        state.setSelection(start, start + "Keep me".length)
        controller.prepareForSave(at(0), "UTC")
        assertEquals("Keep me", state.getSelectedText())
    }

    private val daily = """{recur("FREQ=DAILY")} {.due: parse_datetime("2026-01-01 09:00")}"""
    private val saveOnlyFixture get() = lines(
        "Save-only test",
        """☐ Future one-shot {.start: parse_datetime("2099-01-01 09:00")}""",
        "☐ One-shot",
        "☐ Daily $daily",
        "☐ Parent",
        "\t☐ Child A",
        "\t" + """☑ Child B {.resolved_at: parse_datetime("${stamp(0)}")}""",
        "☐ Cancel me",
        "☐ Daily cancel $daily",
        "☐ Daily parent $daily",
        "\t☐ Daily child $daily",
    )
    private val toggled = listOf("Future one-shot", "One-shot", "Daily {", "Parent", "Daily parent")

    @Test fun `changes only glyphs before save, and an unchecked round trip saves nothing`() {
        val (controller, state) = editor(saveOnlyFixture)
        toggled.forEach { controller.toggleCheckboxOnLine(state.id(it)) }
        assertEquals(lines(
            "Save-only test",
            """☑ Future one-shot {.start: parse_datetime("2099-01-01 09:00")}""",
            "☑ One-shot",
            "☑ Daily $daily",
            "☑ Parent",
            "\t▣ Child A",
            "\t" + """☑ Child B {.resolved_at: parse_datetime("${stamp(0)}")}""",
            "☐ Cancel me",
            "☐ Daily cancel $daily",
            "☑ Daily parent $daily",
            "\t▣ Daily child $daily",
        ), state.tabbed())
        assertEquals(0, state.historyChanges.size)

        toggled.forEach { controller.toggleCheckboxOnLine(state.id(it)) }
        controller.prepareForSave(at(7), "UTC")
        assertEquals(saveOnlyFixture, state.tabbed())
        assertEquals(0, state.historyChanges.size)
    }

    @Test fun `stamps, advances, cascades and records each terminal glyph at save`() {
        val (controller, state) = editor(saveOnlyFixture)
        toggled.forEach { controller.toggleCheckboxOnLine(state.id(it)) }
        controller.setLineGlyph(state.id("Cancel me"), LinePrefixes.CHECKBOX_CANCELLED)
        controller.setLineGlyph(state.id("Daily cancel"), LinePrefixes.CHECKBOX_CANCELLED)
        controller.prepareForSave(at(14), "UTC")
        val next = """{recur("FREQ=DAILY")} {.due: parse_datetime("2026-01-02 09:00:00")}"""
        assertEquals(lines(
            "Save-only test",
            "☐ Daily $next",
            "☐ Daily cancel $next",
            "☐ Daily parent $next",
            "\t☐ Daily child $next",
            """☑ Future one-shot {.start: parse_datetime("2099-01-01 09:00")} {.resolved_at: parse_datetime("${stamp(14)}")}""",
            """☑ One-shot {.resolved_at: parse_datetime("${stamp(14)}")}""",
            """☑ Parent {.resolved_at: parse_datetime("${stamp(14)}")}""",
            "\t▣ Child A",
            "\t" + """☑ Child B {.resolved_at: parse_datetime("${stamp(0)}")}""",
            """⊘ Cancel me {.canceled_at: parse_datetime("${stamp(14)}")}""",
        ), state.tabbed())
        val recorded = state.historyChanges.values.associate { change ->
            state.lines.first { it.branchIds.firstOrNull() == change.entry.branchId }.text.drop(2).substringBefore(" {") to change.entry.glyph
        }
        assertEquals(mapOf("Daily" to "☑", "Daily cancel" to "⊘", "Daily parent" to "☑", "Daily child" to "▣"), recorded)
    }
}
