package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * After a save the screen reloads the editor from the save's own payload (toNoteLines). That
 * payload carries each line's parent as a positional index; reloading must read it, or every line
 * lands at the top level (seen on device: an indented note flattened after checking a task and
 * saving, until reopened — and the next save would have written the flattened structure).
 */
class SaveEchoReloadTest {
    @Test fun `reloading from the editor's own save payload keeps every line's parent`() {
        val state = EditorState()
        state.initFromTabbedText("Note\n☐ Top\n☐ Parent\n\t☐ Child\n\t\t☐ Grandchild\n☐ Last")
        val before = state.lines.map { it.text to it.parentBranchId }

        val payload = state.toNoteLines()
        val reloaded = EditorState().apply { initFromNoteLines(payload, preserveCursor = false) }

        assertEquals(before, reloaded.lines.map { it.text to it.parentBranchId })
    }
}
