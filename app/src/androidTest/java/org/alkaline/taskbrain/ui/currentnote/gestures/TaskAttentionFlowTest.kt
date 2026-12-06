package org.alkaline.taskbrain.ui.currentnote.gestures

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.alkaline.taskbrain.dsl.RecurrenceBookkeeping
import org.alkaline.taskbrain.ui.currentnote.EditorController
import org.alkaline.taskbrain.ui.currentnote.EditorState
import org.alkaline.taskbrain.ui.currentnote.rendering.HangingIndentEditor
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneId

/**
 * Real editor checks for visibility bands with default collapse settings (no Firestore:
 * FUTURE and COMPLETED expanded, HIDDEN collapsed). Clock-driven placement must never
 * rewrite task text or dirty the session.
 */
@RunWith(AndroidJUnit4::class)
class TaskAttentionFlowTest {
    @get:Rule val rule = createComposeRule()

    private fun render(vararg tasks: String): EditorController {
        val lines = listOf("Note") + tasks
        val state = EditorState()
        state.initFromNoteLines(
            lines.mapIndexed { i, text -> text to listOf(if (i == 0) "root" else "t$i") },
            preserveCursor = false,
            parentBranchIds = lines.indices.map { if (it == 0) null else "root" },
        )
        val controller = EditorController(state)
        rule.setContent {
            Box(Modifier.fillMaxWidth()) {
                HangingIndentEditor(text = lines.joinToString("\n"), onTextChange = {}, state = state, controller = controller)
            }
        }
        rule.waitForIdle()
        return controller
    }

    private fun EditorController.texts() = state.lines.map { it.text }

    // FUTURE sorts by due when present, so the arriving line (later due, earlier start) sits
    // above another FUTURE line and visibly moves below it on arrival.
    @Test fun futureTaskMovesIntoActiveAtItsStartWithoutRewritingText() {
        val deadline = RecurrenceBookkeeping.wallClock(System.currentTimeMillis() + 8_000, ZoneId.systemDefault().id)
        val arriving = """☐ Arriving {.due: parse_date("2099-12-31")} {.start: parse_datetime("$deadline")}"""
        val far = """☐ Far {.start: parse_datetime("2099-01-01 09:00")}"""
        val controller = render(arriving, far, "☐ Active")
        assertEquals(listOf("Note", arriving, far, "☐ Active"), controller.texts())
        rule.waitUntil(15_000) { controller.texts() == listOf("Note", far, arriving, "☐ Active") }
        assertTrue(controller.hiddenIndices.isEmpty())
    }

    @Test fun hiddenTaskCollapsesToSummaryByDefaultWithoutEditingIt() {
        val hidden = """☐ Hidden {.prominence: "hidden"}"""
        val controller = render("☐ Active", hidden)
        rule.onNodeWithText("(1 hidden)").assertExists()
        assertTrue(2 in controller.hiddenIndices)
        assertEquals(hidden, controller.state.lines[2].text)
    }

    // A collapsed summary replaces lines, so it must be exactly one line tall: any extra height
    // shifts every row below whenever a band is toggled. Row height = distance to the next row.
    @Test fun collapsedSummaryRowIsExactlyOneLineTall() {
        render("☐ Active", "☐ Second", "Plain", """☐ Hidden {.prominence: "hidden"}""", "☑ Done", "☑ Last")
        fun top(text: String) = rule.onNodeWithText(text, substring = true).fetchSemanticsNode().boundsInRoot.top
        val lineHeight = top("Second") - top("Active")
        assertEquals("line without a prefix", lineHeight, top("(1 hidden)") - top("Plain"), 0.5f)
        assertEquals("collapsed summary", lineHeight, top("Done") - top("(1 hidden)"), 0.5f)
        // "Done" is the first line of the expanded COMPLETED band, so it carries the caret.
        assertEquals("expanded first line", lineHeight, top("Last") - top("Done"), 0.5f)
    }
}
