package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Stage 1 of the index→line-ID refactor: focus is stored as [EditorState.focusedLineId]
 * (a stable `effectiveId`), so it follows its line across a reorder instead of
 * staying pinned to an array position.
 *
 * Cross-platform mirror: web/src/__tests__/editor/focusFollowsLineById.test.ts.
 */
class FocusFollowsLineByIdTest {

    private fun build(): EditorController =
        controllerWith(
            "root" to listOf("root"),
            "A" to listOf("a"),
            "B" to listOf("b"),
            "C" to listOf("c"),
        )

    @Test
    fun `focus follows the moved line, not the line now at the old index`() {
        val c = build()
        c.state.focusedLineIndex = 2
        assertEquals("b", c.state.currentLine!!.effectiveId)

        c.state.moveLinesInternal(2..2, 1) // B moves up to index 1

        assertEquals("b", c.state.currentLine!!.effectiveId) // followed the line
        assertEquals(1, c.state.focusedLineIndex)            // to its new position
        assertEquals("b", c.state.focusedLineId)
    }

    @Test
    fun `focusedLineIndex shim round-trips through focusedLineId`() {
        val c = controllerWith(
            "root" to listOf("root"),
            "A" to listOf("a"),
            "B" to listOf("b"),
        )
        c.state.focusedLineIndex = 2
        assertEquals("b", c.state.focusedLineId)
        c.state.focusedLineId = "a"
        assertEquals(1, c.state.focusedLineIndex)
        c.state.focusedLineId = "nope" // absent id resolves to 0, never out of range
        assertEquals(0, c.state.focusedLineIndex)
    }

    @Test
    fun `clamps an out-of-range focusedLineIndex to the last line, not line 0`() {
        val c = controllerWith(
            "root" to listOf("root"),
            "A" to listOf("a"),
            "B" to listOf("b"),
        )
        c.state.focusedLineIndex = 99 // overshoot the end
        assertEquals(2, c.state.focusedLineIndex) // clamped to last, not 0
        assertEquals("b", c.state.currentLine!!.effectiveId)
        c.state.focusedLineIndex = -5
        assertEquals(0, c.state.focusedLineIndex)
    }
}
