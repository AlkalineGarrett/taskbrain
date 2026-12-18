package org.alkaline.taskbrain.ui.currentnote.rendering

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GutterLineAtTest {
    // Line 0 at [0, 50), a 30px gap (e.g. a ghost row), line 1 at [80, 130).
    private val layouts = listOf(GutterLineLayout(0, 0f, 50f), GutterLineLayout(1, 80f, 50f))

    @Test
    fun `a tap on a box resolves to its line`() {
        assertEquals(0, gutterLineAt(25f, layouts))
        assertEquals(1, gutterLineAt(80f, layouts))
    }

    @Test
    fun `a tap in a gap between boxes resolves to no line`() {
        assertNull(gutterLineAt(50f, layouts))
        assertNull(gutterLineAt(65f, layouts))
        assertNull(gutterLineAt(130f, layouts))
    }
}
