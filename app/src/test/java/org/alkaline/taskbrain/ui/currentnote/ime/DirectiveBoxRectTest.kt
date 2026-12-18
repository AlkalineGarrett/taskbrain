package org.alkaline.taskbrain.ui.currentnote.ime

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A character's bounding box spans its whole (fixed-height) line, so padding the box vertically
 * pushed it outside the row, where the text field clipped its top and bottom edges (seen on device).
 */
class DirectiveBoxRectTest {
    private val line = Rect(left = 40f, top = 0f, right = 140f, bottom = 63f) // a 24sp row at 2.625x
    private val padding = 5.25f
    private val stroke = 2.625f

    @Test fun `the box stays inside the line with its whole stroke visible`() {
        val rect = directiveBoxRect(line, padding, stroke)
        assertTrue("top ${rect.top} inside the line", rect.top - stroke / 2 >= line.top)
        assertTrue("bottom ${rect.bottom} inside the line", rect.bottom + stroke / 2 <= line.bottom)
    }

    @Test fun `the box is still padded horizontally`() {
        val rect = directiveBoxRect(line, padding, stroke)
        assertEquals(line.left - padding, rect.left, 0.001f)
        assertEquals(line.right + padding, rect.right, 0.001f)
    }
}
