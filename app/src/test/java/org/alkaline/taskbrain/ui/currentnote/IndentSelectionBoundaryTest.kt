package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A whole-line gutter selection (`selectLineRange`) spans `[lineStart, nextLineStart]`
 * — it includes the trailing newline, so `selection.max` sits at the *next* line's
 * offset 0. Indent/unindent must still affect only the genuinely-selected lines:
 *
 * 1. Indenting a whole-line selection must NOT indent the following line (the one
 *    whose offset-0 the selection.max touches).
 * 2. Unindenting must NOT pull the selection back over the preceding line's newline
 *    (which would make the next indent/unindent affect the preceding line too).
 *
 * These reproduce the reported bug: unindent+re-indent of one selected line touching
 * three lines.
 */
class IndentSelectionBoundaryTest {

    // Post-flip, indent/unindent change no text — they only reparent
    // (parentBranchId). Depth is read structurally, so assertions that used to
    // check leading tabs in text now check getIndentLevel per line. Text is always
    // tab-free.
    private fun texts(c: EditorController) = c.state.lines.map { it.text }
    private fun depths(c: EditorController) = c.state.lines.indices.map { c.state.getIndentLevel(it) }

    @Test
    fun `indenting a whole-line selection does not indent the following line`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"),
            "B" to listOf("b"),
            "C" to listOf("c"),
        )
        c.state.selectLineRange(2..2) // whole line B (includes its trailing newline)
        c.state.indentInternal()
        // B indents under A (depth 1); C is untouched (still depth 0). Text unchanged.
        assertEquals(listOf("Root", "A", "B", "C"), texts(c))
        assertEquals(listOf(0, 0, 1, 0), depths(c))
        assertEquals("a", c.state.lines[2].parentBranchId)
    }

    @Test
    fun `indenting a multi-line whole selection does not indent the line after the block`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"),
            "B" to listOf("b"),
            "C" to listOf("c"),
            "D" to listOf("d"),
        )
        c.state.selectLineRange(2..3) // whole lines B and C
        c.state.indentInternal()
        // B and C indent under A; D untouched (still top-level). indentInternal
        // normalizes every line's pointer — top-level lines point at the root head.
        assertEquals(listOf(0, 0, 1, 1, 0), depths(c))
        assertEquals("a", c.state.lines[2].parentBranchId)
        assertEquals("a", c.state.lines[3].parentBranchId)
        assertEquals("root", c.state.lines[4].parentBranchId) // D still top-level
    }

    @Test
    fun `unindent then re-indent of a whole-line selection affects only that line`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"),
            "B" to listOf("b"),
            "C" to listOf("c"),
        )
        // B indented under A (depth expressed structurally, not via tabs).
        c.state.lines[1].parentBranchId = "root"
        c.state.lines[2].parentBranchId = "a"
        c.state.lines[3].parentBranchId = "root"
        assertEquals(listOf(0, 0, 1, 0), depths(c))
        c.state.selectLineRange(2..2) // whole line B
        c.state.unindentInternal()
        assertEquals(listOf(0, 0, 0, 0), depths(c)) // B back to top-level
        assertEquals("root", c.state.lines[2].parentBranchId)
        // The selection must still cover exactly B — re-indent touches only B.
        c.state.selectLineRange(2..2)
        c.state.indentInternal()
        assertEquals(listOf(0, 0, 1, 0), depths(c)) // B under A again; C untouched
        assertEquals("a", c.state.lines[2].parentBranchId)
    }

    @Test
    fun `unindenting the 2nd child twice does not unindent the first child`() {
        // Genuinely-indented children need a top-level parent, so Parent is itself a
        // top-level line (a child of the note root) and A/B are its indent-1 children.
        val c = controllerWith(
            "Root" to listOf("root"),
            "Parent" to listOf("p"),
            "A" to listOf("a"),
            "B" to listOf("b"),
        )
        c.state.lines[1].parentBranchId = "root"
        c.state.lines[2].parentBranchId = "p" // first child
        c.state.lines[3].parentBranchId = "p" // second child (selected)
        assertEquals(listOf(0, 0, 1, 1), depths(c))
        c.state.selectLineRange(3..3) // whole line B
        c.state.unindentInternal() // B → up one level (out from under Parent)
        assertEquals(listOf(0, 0, 1, 0), depths(c)) // A still indented under Parent
        c.state.unindentInternal() // B already shallower than A — must NOT unindent A
        assertEquals(listOf(0, 0, 1, 0), depths(c))
        assertEquals("p", c.state.lines[2].parentBranchId) // A untouched
    }

    @Test
    fun `canUnindent reflects whether the selected line has a tab`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "Parent" to listOf("p"),
            "A" to listOf("a"),
            "B" to listOf("b"),
        )
        c.state.lines[1].parentBranchId = "root"
        c.state.lines[2].parentBranchId = "p"
        c.state.lines[3].parentBranchId = "p"
        c.state.selectLineRange(3..3)
        assertEquals(true, c.state.canUnindent()) // B is indented (depth 1)
        c.state.unindentInternal()
        assertEquals(false, c.state.canUnindent()) // B now at depth 0 — nothing left to unindent
    }

    @Test
    fun `canIndent is false for a first child with no previous sibling`() {
        // A/B point at the root head so the root line itself isn't mistaken for a
        // previous sibling (both would otherwise read parentBranchId null).
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"), // first top-level child, no previous sibling
            "B" to listOf("b"),
        )
        c.state.lines[1].parentBranchId = "root"
        c.state.lines[2].parentBranchId = "root"
        c.state.selectLineRange(1..1)
        assertEquals(false, c.state.canIndent()) // A has no sibling above
        c.state.selectLineRange(2..2)
        assertEquals(true, c.state.canIndent()) // B can indent under A
    }
}
