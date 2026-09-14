package org.alkaline.taskbrain.ui.currentnote.gestures

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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

/** Real editor checks: deadline visibility and reveal must not rewrite schedule text. */
@RunWith(AndroidJUnit4::class)
class TaskAttentionFlowTest {
    @get:Rule val rule = createComposeRule()

    private fun render(task: String): EditorController {
        val text = "Note\n$task"
        val state = EditorState()
        state.initFromNoteLines(
            listOf("Note" to listOf("root"), task to listOf("task")),
            preserveCursor = false,
            parentBranchIds = listOf(null, "root"),
        )
        val controller = EditorController(state)
        rule.setContent {
            Box(Modifier.fillMaxWidth()) {
                HangingIndentEditor(text = text, onTextChange = {}, state = state, controller = controller)
            }
        }
        rule.waitForIdle()
        rule.runOnIdle { state.showFuture = false; state.showHidden = false }
        rule.waitForIdle()
        return controller
    }

    @Test fun startGateReleasesInTheOpenEditor() {
        val deadline = RecurrenceBookkeeping.wallClock(System.currentTimeMillis() + 8_000, ZoneId.systemDefault().id)
        val task = """☐ Future {.start: parse_datetime("$deadline")}"""
        val controller = render(task)
        rule.onNodeWithText("1 future · Show").assertExists()
        assertTrue(1 in controller.hiddenIndices)
        rule.waitUntil(15_000) { 1 !in controller.hiddenIndices }
        assertEquals(task, controller.state.lines[1].text)
    }

    @Test fun hiddenOverrideCanBeRevealedWithoutEditingTheTask() {
        val task = """☐ Hidden {.prominence: "hidden"}"""
        val controller = render(task)
        rule.onNodeWithText("1 hidden · Show").performClick()
        rule.waitForIdle()
        assertFalse(1 in controller.hiddenIndices)
        assertEquals(task, controller.state.lines[1].text)
    }
}
