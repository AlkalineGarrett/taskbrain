package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.dsl.TaskAttention
import org.alkaline.taskbrain.dsl.TaskConfigExtractor
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils
import org.alkaline.taskbrain.ui.currentnote.util.applyTaskAttention
import org.junit.Assert.*
import org.junit.Test

class TaskRevealStateTest {
    private val ids = listOf("root", "parent", "child", "peer")
    private val texts = listOf("Note", "☐ Parent", "\t☐ Child", "☐ Peer")

    @Test fun typingDoesNotCloseRevealUntilGroupBlurOrSave() {
        val reveal = TaskRevealState()
        reveal.observe(ids, texts, "parent", 0, emptySet())
        reveal.show(ids, texts, 1, 2)
        val edited = texts.mapIndexed { i, t -> if (i == 1) "$t edited" else t }
        assertEquals(setOf(1), reveal.observe(ids, edited, "parent", 0, emptySet()))
        assertEquals(setOf(1), reveal.observe(ids, edited, "child", 0, emptySet()))
        assertEquals(emptySet<Int>(), reveal.observe(ids, edited, "peer", 0, emptySet()))
        reveal.show(ids, edited, 1, 2)
        assertEquals(emptySet<Int>(), reveal.observe(ids, edited, "child", 1, emptySet()))
    }

    @Test fun revealedParentsIncludeAndDimNewChildren() {
        val lines = listOf("Note", """☐ Parent {.prominence: "hidden"}""", "\t☐ Child", "\t☐ New", "☐ Peer")
        val result = applyTaskAttention(CompletedLineUtils.computeCompletedDisplay(emptySet(), emptySet(), lines, false),
            lines, lines.map { TaskAttention.compile(it, "UTC") }, 0, setOf(1))
        assertEquals(emptySet<Int>(), result.effectiveHidden)
        assertEquals(setOf(1, 2, 3), result.fadedIndices)
    }

    @Test fun deferredLineIsTheAdjacentMoveTarget() {
        val state = EditorState()
        state.initFromTabbedText("Note\n☐ 1\n☐ 2\n☐ Deferred\n☐ Visible sibling\n☑ Completed")
        val controller = EditorController(state)
        controller.hiddenIndices = setOf(3, 5)
        state.scheduledHiddenLineIds = setOf(state.lines[3].effectiveId)
        controller.focusLine(state.lines[4].effectiveId)
        controller.moveUp()
        assertEquals(listOf("Note", "☐ 1", "☐ 2", "☐ Visible sibling", "☐ Deferred", "☑ Completed"), state.lines.map { it.text })
    }

    @Test fun unusableAttributesHaveActionableDiagnostics() {
        for (source in listOf("""{.start: "tomorrow"}""", """{.prominence: "unknown"}""",
            """{.prominence: "device_alarm"}""", """{.start: parse_day_time_offset("-1d")}""")) {
            val expected = if (source.contains("parse_day_time_offset")) "relative .start also needs .due to be set" else "Unrecognized"
            assertTrue(TaskConfigExtractor.attributeDisplayError(source, source)?.contains(expected) == true)
        }
        assertNull(TaskConfigExtractor.attributeDisplayError("""{.start: parse_day_time_offset("-1d")}""",
            """{.due: parse_date("2026-09-15")}"""))
    }
}
