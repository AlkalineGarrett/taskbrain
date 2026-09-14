package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.LinePrefixes
import org.junit.Assert.*
import org.junit.Test

class LineGlyphTest {
    @Test fun allTransitionsPreserveContentCursorAndIdentity() {
        for (from in LinePrefixes.LINE_PREFIXES + "") for (to in LinePrefixes.LINE_PREFIXES + "") {
            val state = EditorState()
            state.initFromTabbedText(from + "日本語 task")
            val line = state.lines[0]
            val id = line.effectiveId
            line.updateFull(line.text, from.length + 2)
            val controller = EditorController(state)
            controller.setLineGlyph(id, to)
            assertEquals(to + "日本語 task", line.text)
            assertEquals(to.length + 2, line.cursorPosition)
            assertEquals(id, line.effectiveId)
            val snapshot = controller.undo()
            if (from == to) assertNull(snapshot)
            else assertEquals(from + "日本語 task", state.lines[0].text)
        }
    }

    @Test fun choosingCheckedStartsRecurrence() {
        val state = EditorState()
        state.initFromTabbedText("""• Ping {recur(after: "1m")}""")
        val controller = EditorController(state)
        controller.setLineGlyph(state.lines[0].effectiveId, LinePrefixes.CHECKBOX_CHECKED, 0, "UTC")
        assertEquals(0, controller.reconcileOnLoad(59_999, "UTC").size)
        assertEquals(0, controller.reconcileOnLoad(60_000, "UTC").size)
        controller.prepareForSave(0, "UTC")
        assertEquals(1, controller.state.historyChanges.size)
    }

    @Test fun switchingToBulletReopensImpliedChildren() {
        val state = EditorState()
        state.initFromTabbedText("Note\n☐ Parent\n\t☐ Child\n\t☑ Explicit")
        val controller = EditorController(state)
        val id = state.lines[1].effectiveId
        controller.setLineGlyph(id, LinePrefixes.CHECKBOX_CANCELLED)
        assertEquals("▣ Child", state.lines[2].text)
        controller.setLineGlyph(id, LinePrefixes.BULLET)
        assertEquals("☐ Child", state.lines[2].text)
        assertEquals("☑ Explicit", state.lines[3].text)
    }
}
