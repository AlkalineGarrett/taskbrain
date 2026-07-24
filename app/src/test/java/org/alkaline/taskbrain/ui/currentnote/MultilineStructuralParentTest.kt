package org.alkaline.taskbrain.ui.currentnote

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Phase 6: the multi-line boundary ops (surgical replace/delete-selection,
 * paste, directive append, undo-restore) change line count in bulk. Each must
 * leave `parentBranchId` positionally consistent. Surgical replace/delete keep
 * untouched lines' structural depth and take boundary/new lines' depth from the
 * resulting tabs; paste / directive / undo derive from the (tab-carrying)
 * payload. The oracle is enabled so `notifyChange` throws on any drift.
 *
 * Cross-platform mirror: web/src/__tests__/editor/multilineStructuralParent.test.ts.
 */
class MultilineStructuralParentTest {

    @After
    fun tearDown() {
        setStructuralParentOracle(false)
    }

    private fun parents(c: EditorController): List<String?> =
        c.state.lines.map { it.parentBranchId }

    @Test
    fun `surgical replace splitting a line reattaches its child to the after-half`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "P" to listOf("p"),
            "\tC" to listOf("c"),
        )
        setStructuralParentOracle(true)
        // Cursor at end of 'P' (no selection) so the insert splits line 1 in place.
        c.state.focusedLineIndex = 1
        c.state.clearSelection()
        c.state.lines[1].moveCursor(1)
        c.state.replaceSelectionInternal("X\nY")
        // 'P' → 'PX' / 'Y'; child C's nearest preceding shallower line is now 'Y'.
        assertEquals(listOf("Root", "PX", "Y", "\tC"), c.state.lines.map { it.text })
        assertEquals(c.state.lines[2].branchIds.first(), c.state.lines[3].parentBranchId)
        assertEquals(deriveParentBranchIds(c.state.lines), parents(c))
    }

    @Test
    fun `delete-selection removing a parent promotes its child positionally`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "P" to listOf("p"),
            "\tC" to listOf("c"),
        )
        setStructuralParentOracle(true)
        // Select the whole 'P' line including its trailing newline.
        c.state.setSelection(c.state.getLineStartOffset(1), c.state.getLineStartOffset(2))
        c.state.deleteSelectionInternal()
        // P removed; C survives (keeps its tab) and promotes to the root.
        assertEquals(listOf("Root", "\tC"), c.state.lines.map { it.text })
        assertEquals(listOf(null, "root"), parents(c))
    }

    @Test
    fun `multi-line paste keeps parentBranchId consistent with the tab layout`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"),
            "\tA1" to listOf("a1"),
        )
        setStructuralParentOracle(true)
        c.state.focusedLineIndex = 1
        c.state.clearSelection()
        c.state.lines[1].moveCursor(1)
        c.paste("\nB")
        assertEquals(deriveParentBranchIds(c.state.lines), parents(c))
    }

    @Test
    fun `directive append attaches the appended lines positionally`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"),
        )
        setStructuralParentOracle(true)
        c.state.appendContent("B\n\tB1")
        // B is a top-level sibling of the root; B1 nests under B.
        assertEquals(listOf("Root", "A", "B", "\tB1"), c.state.lines.map { it.text })
        assertEquals(deriveParentBranchIds(c.state.lines), parents(c))
        assertEquals("root", c.state.lines[2].parentBranchId)
        assertEquals(c.state.lines[2].branchIds.first(), c.state.lines[3].parentBranchId)
    }

    @Test
    fun `undo after a structural op restores consistent parents`() {
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("a"),
            "B" to listOf("b"),
        )
        setStructuralParentOracle(true)
        c.state.focusedLineIndex = 2
        c.state.clearSelection()
        c.indent() // B nests under A
        c.undo() // back to flat
        assertEquals(listOf("Root", "A", "B"), c.state.lines.map { it.text })
        assertEquals(listOf(null, "root", "root"), parents(c))
        assertEquals(deriveParentBranchIds(c.state.lines), parents(c))
    }
}
