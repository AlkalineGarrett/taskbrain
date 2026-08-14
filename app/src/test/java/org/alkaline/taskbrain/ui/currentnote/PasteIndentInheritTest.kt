package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pasting a single line onto a destination line must land at the DESTINATION's
 * structural depth, not depth 0. Post-flip the editor text is tab-free (depth lives
 * in `parentBranchId`), so the paste's relative-indent shift must anchor on the
 * destination's structural depth — not the (always-zero) tab count of its text.
 *
 * Regression: pasting a level-1 checkbox line onto a level-1 checkbox line
 * unindented it to level 0.
 *
 * Cross-platform mirror: web/src/__tests__/editor/pasteIndentInherit.test.ts.
 */
class PasteIndentInheritTest {

    private fun pasteAtEndOf(c: EditorController, lineIndex: Int, clip: String) {
        c.state.focusedLineIndex = lineIndex
        c.state.clearSelection()
        c.state.lines[lineIndex].moveCursor(c.state.lines[lineIndex].text.length)
        c.paste(clip)
    }

    @Test
    fun `paste a checkbox line onto a level-1 checkbox line stays at level 1`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "☐ parent" to listOf("p"),
            "\t☐ target" to listOf("t"),
        )
        pasteAtEndOf(c, 2, "☐ item")
        assertEquals(listOf("Root", "☐ parent", "☐ target", "☐ item"), c.state.lines.map { it.text })
        // Pasted line sits at the destination's depth: a child of "☐ parent" (p).
        assertEquals(listOf(null, "root", "p", "p"), parents(c))
    }

    @Test
    fun `paste a checkbox line onto a top-level checkbox line stays at level 0`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "☐ target" to listOf("t"),
        )
        pasteAtEndOf(c, 1, "☐ item")
        assertEquals(listOf("Root", "☐ target", "☐ item"), c.state.lines.map { it.text })
        assertEquals(listOf(null, "root", "root"), parents(c))
    }

    @Test
    fun `paste onto a level-2 line stays at level 2`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "• a" to listOf("a"),
            "\t• b" to listOf("b"),
            "\t\t• c" to listOf("c"),
        )
        pasteAtEndOf(c, 3, "• item")
        assertEquals(listOf("Root", "• a", "• b", "• c", "• item"), c.state.lines.map { it.text })
        // "• c" and the pasted "• item" are both level-2 children of "• b" (b).
        assertEquals(listOf(null, "root", "a", "b", "b"), parents(c))
    }

    @Test
    fun `multi-line paste preserves relative indent anchored at the destination depth`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "• a" to listOf("a"),
            "\t• dest" to listOf("d"),
        )
        // Clipboard carries a parent + child (tab-encoded), copied from elsewhere.
        pasteAtEndOf(c, 2, "• x\n\t• y")
        assertEquals(listOf("Root", "• a", "• dest", "• x", "• y"), c.state.lines.map { it.text })
        // "• x" lands at the destination's depth (level 1, child of a); "• y" nests under x.
        val xHead = c.state.lines[3].branchIds.first()
        assertEquals("a", c.state.lines[3].parentBranchId)
        assertEquals(xHead, c.state.lines[4].parentBranchId)
    }
}
