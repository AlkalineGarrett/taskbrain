package org.alkaline.taskbrain.ui.currentnote.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parity: web CompletedLineUtils.test 'rowGutterOpacity'. */
class GutterAlphaTest {
    @Test fun `the gutter box dims for every row that looks dimmed`() {
        assertEquals(1f, CompletedLineUtils.gutterAlpha(faded = false, lineText = "☐ Active", future = false))
        assertEquals(0.4f, CompletedLineUtils.gutterAlpha(faded = true, lineText = "☐ Dimmed or hidden", future = false))
        assertEquals(0.55f, CompletedLineUtils.gutterAlpha(faded = false, lineText = "☑ Done", future = false))
        assertTrue(CompletedLineUtils.gutterAlpha(faded = false, lineText = "☐ Future", future = true) < 1f)
    }
}
