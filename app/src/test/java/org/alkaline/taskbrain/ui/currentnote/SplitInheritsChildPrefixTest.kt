package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Enter on a line that HAS a first child creates the new line at the first child's
 * prefix and depth (a new sibling of the children), instead of continuing the
 * focused line's own prefix/depth. A line with no children keeps the old behavior.
 *
 * Applies uniformly (end-of-line and mid-line split); generalizes to a prefix-less
 * parent (a plain header over bulleted items yields a child bullet). The first line
 * of every fixture is the note root; depth is expressed as leading tabs and derived
 * into structural parents by [controllerWithTabs].
 *
 * Cross-platform mirror: web/src/__tests__/editor/splitInheritsChildPrefix.test.ts.
 */
class SplitInheritsChildPrefixTest {

    private fun splitAtEnd(c: EditorController, lineIndex: Int) {
        c.state.focusedLineIndex = lineIndex
        c.state.lines[lineIndex].moveCursor(c.state.lines[lineIndex].text.length)
        c.splitLine(c.state.lines[lineIndex].effectiveId)
    }

    @Test
    fun `Enter on a bulleted parent inserts a child bullet at the child's depth`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "• Parent" to listOf("p"),
            "\t• child" to listOf("c"),
        )
        splitAtEnd(c, 1)
        assertEquals(listOf("Root", "• Parent", "• ", "• child"), c.state.lines.map { it.text })
        // New line and the pre-existing child are both children of Parent.
        assertEquals(listOf(null, "root", "p", "p"), parents(c))
    }

    @Test
    fun `Enter on a prefix-less header with bulleted children yields a child bullet`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "Groceries" to listOf("g"),
            "\t• milk" to listOf("m"),
        )
        splitAtEnd(c, 1)
        assertEquals(listOf("Root", "Groceries", "• ", "• milk"), c.state.lines.map { it.text })
        assertEquals(listOf(null, "root", "g", "g"), parents(c))
    }

    @Test
    fun `inherited checkbox child prefix is demoted to unchecked on the new line`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "☐ Parent" to listOf("p"),
            "\t☑ done" to listOf("c"),
        )
        splitAtEnd(c, 1)
        // First child is a CHECKED box; the new line starts unchecked and actionable.
        assertEquals(listOf("Root", "☐ Parent", "☐ ", "☑ done"), c.state.lines.map { it.text })
        assertEquals(listOf(null, "root", "p", "p"), parents(c))
    }

    @Test
    fun `Enter at the beginning of a line duplicates its own prefix, ignoring children`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "• Parent" to listOf("p"),
            "\t• child" to listOf("c"),
        )
        // Cursor at the very start of content (right after "• ").
        c.state.focusedLineIndex = 1
        c.state.lines[1].moveCursor(c.state.lines[1].prefix.length)
        c.splitLine(c.state.lines[1].effectiveId)
        // A blank sibling appears above; "Parent" keeps its OWN prefix + depth (level 0),
        // not the child's; the child stays under the content line.
        assertEquals(listOf("Root", "• ", "• Parent", "• child"), c.state.lines.map { it.text })
        assertEquals(listOf(null, "root", "root", "p"), parents(c))
    }

    @Test
    fun `Enter at the beginning of a checked line duplicates the checkbox, ignoring children`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "☑ Parent" to listOf("p"),
            "\t• child" to listOf("c"),
        )
        c.state.focusedLineIndex = 1
        c.state.lines[1].moveCursor(c.state.lines[1].prefix.length)
        c.splitLine(c.state.lines[1].effectiveId)
        // The pushed-down content keeps its own checked box; the blank line above is
        // demoted to unchecked. Neither adopts the child's bullet.
        assertEquals(listOf("Root", "☐ ", "☑ Parent", "• child"), c.state.lines.map { it.text })
        assertEquals(listOf(null, "root", "root", "p"), parents(c))
    }

    @Test
    fun `Enter on a childless line keeps its own prefix and depth`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "• A" to listOf("a"),
            "• B" to listOf("b"),
        )
        // A and B are siblings under root; A has no child of its own.
        splitAtEnd(c, 1)
        assertEquals(listOf("Root", "• A", "• ", "• B"), c.state.lines.map { it.text })
        // New line stays a sibling of A (child of root), not a child of A.
        assertEquals(listOf(null, "root", "root", "root"), parents(c))
    }

    @Test
    fun `mid-line split of a parent demotes the tail to the child's depth`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "• Parent" to listOf("p"),
            "\t• child" to listOf("c"),
        )
        // Cursor after "• Par" (prefix "• " = 2, + "Par" = 5).
        c.state.focusedLineIndex = 1
        c.state.lines[1].moveCursor(5)
        c.splitLine(c.state.lines[1].effectiveId)
        assertEquals(listOf("Root", "• Par", "• ent", "• child"), c.state.lines.map { it.text })
        // Both the demoted tail and the original child hang off the before-half.
        val parentHead = c.state.lines[1].branchIds.first()
        assertEquals("root", c.state.lines[1].parentBranchId)
        assertEquals(parentHead, c.state.lines[2].parentBranchId)
        assertEquals(parentHead, c.state.lines[3].parentBranchId)
    }

    @Test
    fun `deeper grandchild subtree keeps its structure after the child-level insert`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "• Parent" to listOf("p"),
            "\t• child" to listOf("c"),
            "\t\t• grandchild" to listOf("g"),
        )
        splitAtEnd(c, 1)
        assertEquals(
            listOf("Root", "• Parent", "• ", "• child", "• grandchild"),
            c.state.lines.map { it.text },
        )
        // New line child-of-Parent; child still child-of-Parent; grandchild child-of-child.
        assertEquals(listOf(null, "root", "p", "p", "c"), parents(c))
    }
}
