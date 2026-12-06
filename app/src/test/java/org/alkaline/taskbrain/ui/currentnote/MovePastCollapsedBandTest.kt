package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parity: web taskAttention.test.ts "moves a visible sibling up past a collapsed HIDDEN group as one unit". */
class MovePastCollapsedBandTest {
    @Test fun `moves a visible sibling up past a collapsed HIDDEN group as one unit`() {
        val state = EditorState()
        val controller = EditorController(state)
        state.initFromTabbedText(listOf(
            "Edit test", "☐ First active", "☐ Last active", """☐ Hidden parent {.prominence: "hidden"}""",
            "\t☐ Hidden child", "\t☐ Child with error {1 + 1}", "☑ Done line",
        ).joinToString("\n"))
        controller.hiddenIndices = setOf(3, 4, 5)
        state.scheduledHiddenLineIds = (3..5).map { state.lines[it].effectiveId }.toSet()
        state.focusedLineIndex = 6
        assertTrue(controller.moveUp())
        assertEquals(listOf(
            "Edit test", "☐ First active", "☐ Last active", "☑ Done line", """☐ Hidden parent {.prominence: "hidden"}""",
            "\t☐ Hidden child", "\t☐ Child with error {1 + 1}",
        ), CompletedLineUtils.toTabIndentedTexts(state.lines))
    }
}
