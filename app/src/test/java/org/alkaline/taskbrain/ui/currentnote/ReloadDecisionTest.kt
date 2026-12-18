package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The editor's own save payload must not count as a change (seen on device: every save on a note
 * with nested bands rebuilt the editor, dropping focus). The payload is tab-free, so its band order
 * must come from its structure, not from leading tabs.
 */
class ReloadDecisionTest {
    private fun editor(text: String) = EditorState().apply { initFromTabbedText(text) }

    private val nested = listOf(
        "Note",
        "☐ Active",
        "☐ Parent",
        "\t☐ Child future {.due: parse_date(\"2099-01-01\")}",
        "\t☐ Child active",
        "☑ Done",
    ).joinToString("\n")

    @Test fun `the editor's own save payload is not a change, even with nested bands`() {
        val state = editor(nested)
        assertFalse(loadedDiffersFromEditor(state.toNoteLines(), state))
    }

    @Test fun `a real content change still counts`() {
        val state = editor(nested)
        val changed = state.toNoteLines().mapIndexed { i, l -> if (i == 1) l.copy(content = "☐ Edited elsewhere") else l }
        assertTrue(loadedDiffersFromEditor(changed, state))
    }
}
