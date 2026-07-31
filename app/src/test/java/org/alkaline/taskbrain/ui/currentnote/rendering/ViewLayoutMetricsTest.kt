package org.alkaline.taskbrain.ui.currentnote.rendering

import org.alkaline.taskbrain.testutil.testNote
import org.alkaline.taskbrain.ui.currentnote.InlineEditState
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the embedded-view gutter metric to **top-align** (matching how
 * ViewDirectiveContent renders and how the main-note gutter stacks lines),
 * NOT the old vertical-centering that shifted every box down when the summed
 * content height under-measured (e.g. wrapped lines).
 *
 * An empty [InlineEditState] drives `computeNoteViewHeight`'s fallback
 * (logicalLineCount × defaultLineHeight), which is enough to exercise the
 * layout math without a live Compose measurement.
 */
class ViewLayoutMetricsTest {

    private val emptyState = InlineEditState()

    @Test
    fun `topGap is the content top padding, not a centering offset`() {
        val notes = listOf(testNote("n1", "a\nb\nc"), testNote("n2", "x"))
        val default = 24f
        val sep = 12f
        val topPad = 4f
        val parentHeight = 300f

        val m = computeViewLayoutMetrics(notes, emptyState, parentHeight, sep, default, topPad)

        // Content: note1 = 3*24 = 72, note2 = 1*24 = 24, + separator 12 = 108.
        assertEquals(72f, m.noteHeights[0], 0.01f)
        assertEquals(24f, m.noteHeights[1], 0.01f)
        assertEquals(108f, m.totalViewHeight, 0.01f)

        // Top-aligned: topGap == the top padding (4), NOT centering (300-108)/2 = 96.
        assertEquals(topPad, m.topGap, 0.01f)
    }

    @Test
    fun `topGap + content + bottomGap equals the parent line height`() {
        // The gutter section must total the parent line's measured height so the
        // FOLLOWING line's boxes stay aligned. Slack lives at the bottom.
        val notes = listOf(testNote("n1", "a\nb"))
        val m = computeViewLayoutMetrics(notes, emptyState, 200f, 12f, 24f, 4f)

        assertEquals(48f, m.totalViewHeight, 0.01f) // 2 lines * 24, no separator
        assertEquals(148f, m.bottomGap, 0.01f)      // 200 - 4 - 48
        assertEquals(200f, m.topGap + m.totalViewHeight + m.bottomGap, 0.01f)
    }

    @Test
    fun `bottomGap floors at zero when content is taller than the parent line`() {
        val notes = listOf(testNote("n1", "a\nb\nc\nd\ne")) // 5*24 = 120 > 50
        val m = computeViewLayoutMetrics(notes, emptyState, 50f, 12f, 24f, 4f)
        assertEquals(0f, m.bottomGap, 0.01f)
    }
}
