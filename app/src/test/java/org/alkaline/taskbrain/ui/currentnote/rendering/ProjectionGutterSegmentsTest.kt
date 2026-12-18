package org.alkaline.taskbrain.ui.currentnote.rendering

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The gutter beside a slot's completed-occurrence rows: one striped box per row at its own height,
 * plain boxes for collapsed summaries, and a plain gap for whatever else the slot holds. The
 * segments always add up to the slot's measured height, so taps and alignment don't drift.
 */
class ProjectionGutterSegmentsTest {
    private val ghostA = ProjectionRow("occ:a", ghost = true)
    private val ghostB = ProjectionRow("occ:b", ghost = true)
    private val summary = ProjectionRow("summary:x", ghost = false)

    @Test fun `each completed row gets its own striped box, before any trailing remainder`() {
        // The remainder (an add-line row, an error) renders after the occurrence rows (EditorLineList).
        val segments = projectionGutterSegments(total = 80f, rows = listOf(ghostA, ghostB), heights = mapOf("occ:a" to 24f, "occ:b" to 48f))
        assertEquals(listOf(GutterSegment(24f, ghostA), GutterSegment(48f, ghostB), GutterSegment(8f, null)), segments)
    }

    @Test fun `a collapsed summary is a plain box`() {
        assertEquals(listOf(GutterSegment(24f, summary)), projectionGutterSegments(24f, listOf(summary), mapOf("summary:x" to 24f)))
    }

    @Test fun `rows not measured yet leave the whole height as a gap`() {
        assertEquals(listOf(GutterSegment(30f, null)), projectionGutterSegments(30f, listOf(ghostA), emptyMap()))
    }

    @Test fun `segments never exceed the measured total`() {
        val segments = projectionGutterSegments(total = 20f, rows = listOf(ghostA), heights = mapOf("occ:a" to 24f))
        assertEquals(20f, segments.sumOf { it.height.toDouble() }.toFloat(), 0.001f)
    }
}
