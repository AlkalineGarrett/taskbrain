package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.NoteStore
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test

class TaskPasteVisibilityTest {
    @Before fun clearPendingCuts() {
        NoteStore.clearPendingCutsForTest()
    }

    @Test fun pasteHoldsUntilSaveIncludingAnExistingBranch() {
        val state = EditorState()
        state.initFromTabbedText("Note\n")
        val controller = EditorController(state)
        val id = state.lines[1].effectiveId
        controller.focusLine(id)
        controller.paste("""☐ Deferred {.prominence: "hidden"}""")
        assertTrue(state.attentionHoldIds.isNotEmpty())
        controller.focusLine(state.lines[0].effectiveId)
        assertTrue(state.attentionHoldIds.isNotEmpty())
        val version = state.attentionSaveVersion
        state.markCurrentLinesSaved()
        assertTrue(state.attentionHoldIds.isEmpty())
        assertTrue(state.attentionSaveVersion > version)
    }

}
