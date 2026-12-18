package org.alkaline.taskbrain.ui.currentnote.selection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The prefix area draws render-only markers (⧖ future, ↺ recurring) after the glyph, inside the
 * line's own prefix, so the selection highlight must be placed on that displayed text.
 */
class DisplayPrefixSelectionTest {
    private val display = "☐⧖↺ " // the glyph, two markers, then the prefix's space
    private fun highlighted(lineSelection: IntRange) =
        lineSelectionToDisplayPrefixSelection(lineSelection, prefixLength = 2, markerLength = 2)
            ?.let { display.substring(it.first, it.last + 1) }

    @Test fun `a whole-line selection highlights the markers and the checkbox`() {
        assertEquals("☐⧖↺ ", highlighted(0 until 10))
    }

    @Test fun `a selection starting after the glyph highlights only the rest of the prefix`() {
        assertEquals(" ", highlighted(1 until 10))
    }

    @Test fun `a selection inside the content touches no prefix`() {
        assertNull(highlighted(4 until 10))
    }

    @Test fun `without markers the prefix is highlighted as before`() {
        assertEquals(0 until 2, lineSelectionToDisplayPrefixSelection(0 until 10, prefixLength = 2, markerLength = 0))
    }
}
