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

    private fun texts(c: EditorController) = c.state.lines.map { it.text }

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
        assertEquals(listOf("Root", "A", "\tB", "C"), texts(c)) // C untouched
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
        assertEquals(listOf("Root", "A", "\tB", "\tC", "D"), texts(c)) // D untouched
    }

    @Test
    fun `unindent then re-indent of a whole-line selection affects only that line`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"),
            "\tB" to listOf("b"), // B indented under A
            "C" to listOf("c"),
        )
        c.state.selectLineRange(2..2) // whole line B
        c.state.unindentInternal()
        assertEquals(listOf("Root", "A", "B", "C"), texts(c))
        // The selection must still cover exactly B — re-indent touches only B.
        c.state.indentInternal()
        assertEquals(listOf("Root", "A", "\tB", "C"), texts(c))
    }

    @Test
    fun `unindenting the 2nd child twice does not unindent the first child`() {
        val c = controllerWith(
            "Parent" to listOf("p"),
            "\tA" to listOf("a"),
            "\tB" to listOf("b"),
        )
        c.state.selectLineRange(2..2) // whole line B
        c.state.unindentInternal() // B → base
        assertEquals(listOf("Parent", "\tA", "B"), texts(c))
        c.state.unindentInternal() // B already at base — no-op, NOT unindent A
        assertEquals(listOf("Parent", "\tA", "B"), texts(c))
    }

    @Test
    fun `canUnindent reflects whether the selected line has a tab`() {
        val c = controllerWith(
            "Parent" to listOf("p"),
            "\tA" to listOf("a"),
            "\tB" to listOf("b"),
        )
        c.state.selectLineRange(2..2)
        assertEquals(true, c.state.canUnindent())
        c.state.unindentInternal()
        assertEquals(false, c.state.canUnindent()) // B now at base
    }

    @Test
    fun `canIndent is false for a first child with no previous sibling`() {
        val c = controllerWith(
            "Parent" to listOf("p"),
            "A" to listOf("a"),
            "B" to listOf("b"),
        )
        c.state.selectLineRange(1..1)
        assertEquals(false, c.state.canIndent()) // A has no sibling above
        c.state.selectLineRange(2..2)
        assertEquals(true, c.state.canIndent()) // B can indent under A
    }
}
