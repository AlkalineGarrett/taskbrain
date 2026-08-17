package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Robustness net for the tab / structural-depth boundary. Post-flip, editor text is
 * tab-free and hierarchy lives in `parentBranchId`; the recurring bug class is an op
 * handling depth in the wrong representation (reading tabs off a tab-free line,
 * comparing tab-convention depth where a pointer was needed, emitting stray tabs).
 *
 * Two invariants are swept after each op:
 *  - TAB-FREE: no `LineState.text` ever contains a '\t' (tabs live only at the
 *    clipboard / render boundary, never in editor text).
 *  - CONSISTENT: `findStructuralPointerAnomalies` is empty (no dangling / forward parent).
 *
 * Plus depth-PRESERVATION matrices: split and paste land content at the intended
 * depth across depths 0..2 — the property the paste-unindent and split-inherit bugs
 * violated (and which a pure structural-consistency check would NOT catch, since
 * those produced valid trees at the wrong depth).
 *
 * Cross-platform mirror: web/src/__tests__/editor/tabDepthRobustness.test.ts.
 */
class TabDepthRobustnessTest {

    private fun assertTabFreeAndConsistent(c: EditorController, label: String) {
        c.state.lines.forEachIndexed { i, l ->
            assertTrue(
                "$label: line $i text must be tab-free but was '${l.text}'",
                !l.text.contains('\t'),
            )
        }
        val anomalies = findStructuralPointerAnomalies(c.state.lines)
        assertTrue("$label: structural pointer anomalies: $anomalies", anomalies.isEmpty())
    }

    /** Fixture whose LAST line ("• target", id "t") sits at structural depth [depth]. */
    private fun targetAtDepth(depth: Int): EditorController {
        val entries = mutableListOf("Root" to listOf("root"))
        for (k in 0 until depth) entries.add("\t".repeat(k) + "• p$k" to listOf("p$k"))
        entries.add("\t".repeat(depth) + "• target" to listOf("t"))
        return controllerWithTabs(*entries.toTypedArray())
    }

    private fun depthOf(c: EditorController, index: Int): Int =
        structuralIndentLevels(c.state.lines)[index]

    @Test
    fun `split of a childless line keeps the new line at the same depth`() {
        for (depth in 0..2) {
            val c = targetAtDepth(depth)
            val ti = c.state.lines.lastIndex
            c.state.focusedLineIndex = ti
            c.state.clearSelection()
            c.state.lines[ti].moveCursor(c.state.lines[ti].text.length)
            c.splitLine(c.state.lines[ti].effectiveId)
            assertEquals("depth $depth: new line depth", depth, depthOf(c, ti + 1))
            assertTabFreeAndConsistent(c, "split depth=$depth")
        }
    }

    @Test
    fun `single-line paste lands at the destination depth`() {
        for (depth in 0..2) {
            val c = targetAtDepth(depth)
            val ti = c.state.lines.lastIndex
            c.state.focusedLineIndex = ti
            c.state.clearSelection()
            c.state.lines[ti].moveCursor(c.state.lines[ti].text.length)
            c.paste("• pasted")
            assertEquals("depth $depth: pasted line depth", depth, depthOf(c, ti + 1))
            assertTabFreeAndConsistent(c, "paste depth=$depth")
        }
    }

    @Test
    fun `indent then unindent restores depth and stays consistent`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "• a" to listOf("a"),
            "• b" to listOf("b"),
        )
        c.state.focusedLineIndex = 2
        c.state.clearSelection()
        val before = depthOf(c, 2)
        c.indent()
        assertEquals(before + 1, depthOf(c, 2))
        assertTabFreeAndConsistent(c, "after indent")
        c.unindent()
        assertEquals(before, depthOf(c, 2))
        assertTabFreeAndConsistent(c, "after unindent")
    }

    @Test
    fun `structural depth reflects nesting, not the tab-free text`() {
        // Genuinely nested tree (a1 under a) whose editor text is tab-free. Pre-3576f9f
        // this depth was derived from the leading tabs of the (now tab-free) text → all
        // zeros → the whole note flattened on the next structural op. That is the
        // mechanism that flattened the real "🐙to do taskbrain" note.
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "• a" to listOf("a"),
            "\t• a1" to listOf("a1"),
            "• b" to listOf("b"),
        )
        assertEquals(listOf(0, 0, 1, 0), structuralIndentLevels(c.state.lines))
        assertEquals(listOf(0, 0, 1, 0), c.state.tabDepthsFromStructure())
    }

    @Test
    fun `a structural op preserves an unrelated line's existing nesting`() {
        // Indent 'b'. The already-nested 'a1' must KEEP depth 1. A wholesale flatten
        // (the historical bug) still leaves a valid, tab-free, anomaly-free tree — so
        // the tab-free + consistency sweeps PASS on it. Only depth-preservation of the
        // UNTOUCHED subtree catches it; that is the gap this test closes.
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "• a" to listOf("a"),
            "\t• a1" to listOf("a1"),
            "• b" to listOf("b"),
        )
        val a1 = c.state.lines.indexOfFirst { it.text.contains("a1") }
        c.state.focusedLineIndex = c.state.lines.indexOfFirst { it.text.endsWith("b") }
        c.state.clearSelection()
        c.indent()
        assertEquals("a1 must stay nested after an unrelated indent", 1, depthOf(c, a1))
        assertTabFreeAndConsistent(c, "after unrelated indent")
    }

    @Test
    fun `move up keeps the tree tab-free and consistent`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "• a" to listOf("a"),
            "\t• a1" to listOf("a1"),
            "• b" to listOf("b"),
        )
        c.state.focusedLineIndex = 3
        c.state.clearSelection()
        c.moveUp()
        assertTabFreeAndConsistent(c, "after moveUp")
    }

    @Test
    fun `backspace-merge keeps the tree tab-free and consistent`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "• a" to listOf("a"),
            "\t• a1" to listOf("a1"),
            "• b" to listOf("b"),
        )
        c.mergeToPreviousLine(c.state.lines.indexOfFirst { it.text.contains("a1") })
        assertTabFreeAndConsistent(c, "after backspace-merge")
    }

    @Test
    fun `gutter cut leaves the source tab-free and consistent`() {
        val c = controllerWithTabs(
            "Root" to listOf("root"),
            "parent" to listOf("p"),
            "\tchild" to listOf("c"),
        )
        c.state.focusedLineIndex = 1
        c.state.selectLineRange(1..1)
        c.state.deleteSelectionInternal()
        assertTabFreeAndConsistent(c, "after gutter cut")
    }
}
