package org.alkaline.taskbrain.ui.currentnote

import androidx.compose.ui.platform.ClipboardManager
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Cutting a whole line whose FOLLOWING line is indented must not leave the next
 * line's depth-tabs in the clipboard. Those stray tabs parse as an indent>0 empty
 * line (not a line-terminator), so pasting the cut line elsewhere inserted a
 * spurious empty line. The boundary line (selection ends at its start) contributes
 * only the trailing newline, no tabs.
 *
 * Cross-platform mirror: web/src/__tests__/editor/cutPasteNoExtraLine.test.ts.
 */
class CutPasteNoExtraLineTest {

    @Test
    fun `cutting a line above an indented line yields a clean line-terminated clip`() {
        val c = controllerWithTabs(
            "Title" to listOf("root"),
            "parent" to listOf("p"),
            "\tchild" to listOf("c"),
        )
        c.state.focusedLineIndex = 1
        c.state.selectLineRange(1..1)
        val clip = c.cutSelection(mockk(relaxed = true))
        assertEquals("parent\n", clip)
    }

    @Test
    fun `pasting that cut line elsewhere adds no extra empty line`() {
        val src = controllerWithTabs(
            "Title" to listOf("root"),
            "parent" to listOf("p"),
            "\tchild" to listOf("c"),
        )
        src.state.focusedLineIndex = 1
        src.state.selectLineRange(1..1)
        val clip = src.cutSelection(mockk<ClipboardManager>(relaxed = true))!!

        val dest = controllerWithTabs(
            "DestTitle" to listOf("droot"),
            "here" to listOf("h"),
        )
        dest.state.focusedLineIndex = 1
        dest.state.lines[1].moveCursor("here".length)
        dest.paste(clip)

        // Line-terminated paste inserts the complete line before the cursor line —
        // exactly one new line, and critically NO trailing blank line.
        assertEquals(listOf("DestTitle", "parent", "here"), dest.state.lines.map { it.text })
    }
}
