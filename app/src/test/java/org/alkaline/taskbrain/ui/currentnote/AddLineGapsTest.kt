package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Test

/** Mirror of web `AddLineGaps.test.ts`. */
class AddLineGapsTest {
    private fun gaps(lineCount: Int, hosts: Set<Int>, depths: List<Int>) =
        addLineGaps(lineCount, hosts, depths).toSortedMap().toList()

    @Test
    fun `a note without views gets its top and bottom`() {
        assertEquals(listOf(0 to 0, 3 to 0), gaps(3, emptySet(), listOf(0, 0, 0)))
    }

    @Test
    fun `a view line gets both sides, one button where a side meets the top or bottom`() {
        assertEquals(listOf(0 to 0, 1 to 0, 2 to 1, 3 to 1, 4 to 0), gaps(4, setOf(0, 2), listOf(0, 0, 1, 0)))
        assertEquals(listOf(0 to 0, 1 to 0, 2 to 0), gaps(2, setOf(1), listOf(0, 0)))
    }

    @Test
    fun `after a view line with children, the new line is its first child`() {
        assertEquals(listOf(0 to 0, 1 to 0, 2 to 1, 4 to 0), gaps(4, setOf(1), listOf(0, 0, 1, 0)))
    }

    @Test
    fun `between two view lines there is one button, a sibling of the lower one`() {
        assertEquals(listOf(0 to 0, 1 to 1, 2 to 0, 3 to 0, 4 to 0), gaps(4, setOf(1, 2), listOf(0, 1, 0, 0)))
    }
}
