package org.alkaline.taskbrain.ui.currentnote.rendering

import org.alkaline.taskbrain.ui.currentnote.gestures.LineLayoutInfo
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Locks [computeGutterRows] — the single source of truth for gutter row layout
 * shared by the main-note and embedded-note gutters, display and hit-test alike
 * (GutterLineBoxes, GutterContent, computeGutterLineLayouts,
 * HangingIndentEditor.resolveViewLineAtY). A regression here is a regression in
 * all four at once, which is exactly why they were unified onto this function.
 */
class GutterRowsTest {

    private fun layouts(vararg heights: Float): List<LineLayoutInfo> =
        heights.mapIndexed { i, h -> LineLayoutInfo(i, 0f, h, null) }

    private fun texts(vararg t: String): List<String> = t.toList()

    @Test
    fun `visible lines map one row each at their measured height`() {
        val rows = computeGutterRows(texts("a", "b", "c"), layouts(30f, 40f, 50f), emptySet(), defaultLineHeight = 24f)
        assertEquals(3, rows.size)
        assertEquals(listOf(0, 1, 2), rows.map { it.startIndex })
        assertEquals(listOf(30f, 40f, 50f), rows.map { it.height })
        assertEquals(listOf(false, false, false), rows.map { it.isHidden })
    }

    @Test
    fun `an unmeasured line falls back to the default height`() {
        val rows = computeGutterRows(texts("a", "b"), layouts(0f, 40f), emptySet(), defaultLineHeight = 24f)
        assertEquals(listOf(24f, 40f), rows.map { it.height })
    }

    @Test
    fun `a same-indent hidden run collapses to ONE placeholder row`() {
        // Lines: 0 visible, 1..3 hidden at the same indent (one sibling group), 4 visible.
        val rows = computeGutterRows(
            lineTexts = texts("A", "\tx", "\ty", "\tz", "B"),
            lineLayouts = layouts(30f, 26f, 0f, 0f, 45f),
            hiddenIndices = setOf(1, 2, 3),
            defaultLineHeight = 24f,
        )
        assertEquals(3, rows.size) // visible(0), hidden-block(1..3), visible(4)
        assertEquals(listOf(0, 1, 4), rows.map { it.startIndex })
        assertEquals(listOf(1, 4, 5), rows.map { it.endExclusive })
        assertEquals(listOf(30f, 26f, 45f), rows.map { it.height }) // block height = placeholder height at index 1
        assertEquals(listOf(false, true, false), rows.map { it.isHidden })
    }

    @Test
    fun `rows match the content's indent-aware collapse - a hidden run at dropping indents yields TWO placeholder rows`() {
        // THE root-cause case: one contiguous hidden run spanning a deeper sibling
        // group (indent 1) then a shallower one (indent 0). The rendered content emits
        // TWO placeholders; the gutter must produce TWO rows too, or it drifts by one
        // row. Sourcing rows from computeDisplayItemsFromHidden guarantees they agree.
        val rows = computeGutterRows(
            lineTexts = texts("root", "\tchildA", "\tchildB", "rootChild1", "rootChild2"),
            lineLayouts = layouts(30f, 0f, 0f, 0f, 0f),
            hiddenIndices = setOf(1, 2, 3, 4), // contiguous, but indents drop 1,1,0,0
            defaultLineHeight = 24f,
        )
        assertEquals(3, rows.size) // visible(0), placeholder(indent1 @1), placeholder(indent0 @3)
        assertEquals(listOf(0, 1, 3), rows.map { it.startIndex })
        assertEquals(listOf(false, true, true), rows.map { it.isHidden })
    }
}
