package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.NoteStore
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test

class TaskPasteVisibilityTest {
    @Before fun clearPendingCuts() {
        NoteStore.clearPendingCutsForTest()
    }

    @Test fun pastedPlacementRemainsDraftUntilSave() {
        val state = EditorState()
        state.initFromTabbedText("Note\n")
        val controller = EditorController(state)
        val version = state.attentionSaveVersion
        val id = state.lines[1].effectiveId
        controller.focusLine(id)
        val savedText = state.savedAttentionTexts[id]
        controller.paste("""☐ Deferred {.prominence: "hidden"}""")
        assertEquals(version, state.attentionSaveVersion)
        assertEquals(savedText, state.savedAttentionTexts[id])
        controller.focusLine(state.lines[0].effectiveId)
        assertEquals(version, state.attentionSaveVersion)

        state.markCurrentLinesSaved()

        assertTrue(state.attentionSaveVersion > version)
        assertEquals(state.lines.associate { it.effectiveId to it.text }, state.savedAttentionTexts)
    }

}
