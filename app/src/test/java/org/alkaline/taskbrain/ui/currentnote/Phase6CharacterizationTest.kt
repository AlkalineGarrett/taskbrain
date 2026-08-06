package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.BranchIdSentinel
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.ui.currentnote.util.IndentationUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Phase 6 characterization (editor layer). Post-flip (Phase 6 complete 2026-08-06)
 * regression pins for the editor operations the hierarchical-storage refactor
 * rewrote: depth now lives in `parentBranchId`, and `LineState.text` is tab-free.
 * Asserts on the editor's resulting `LineState`s (text + branchIds), the
 * structural indent level (`IndentationUtils.getIndentLevel`), and soft-delete
 * tracking.
 *
 * Note the backspace-merge case feeds a line whose literal text is `\tA1` and
 * checks it survives an untouched-line merge verbatim — that's opaque content,
 * not depth encoding. The paste case asserts tab-free content + structural indent
 * levels, the post-flip representation.
 *
 * Cross-platform mirror: web/src/__tests__/editor/Phase6Characterization.test.ts.
 * The save-layer reparent invariant (delete-promotion, move-across-parent) is
 * pinned by the emulator tests NonLeafDeleteBehaviorTest / MoveAcrossParentSaveTest.
 */
class Phase6CharacterizationTest {

    @Before
    fun setUp() {
        // NoteStore is a singleton; clear pending cuts so a prior test class
        // can't leak content-matched reclaims into the paste test.
        NoteStore.clearPendingCutsForTest()
    }

    // ==================== backspace-merge of a line that has a child ====================

    @Test
    fun `backspace-merging a parent line soft-deletes it and leaves the child at its original indent`() {
        // Root (flush) / A (flush top-level item) / A1 (one tab, nested under A).
        val c = controllerWith(
            "Root" to listOf("root"),
            "A" to listOf("A"),
            "\tA1" to listOf("A1"),
        )
        // Cursor at the start of line A, then backspace → merge A into Root.
        c.state.focusedLineIndex = 1
        c.state.lines[1].updateFull("A", 0)
        c.deleteBackward(c.state.lines[1].effectiveId)

        // Two lines remain: Root absorbed A's content; the child A1 is untouched.
        assertEquals(2, c.state.lines.size)
        assertEquals("RootA", c.state.lines[0].text)
        assertEquals("root", c.state.lines[0].branchIds[0])
        // The child keeps its tab — the editor does NOT slurp it and does NOT
        // re-indent it. On save it reparents to Root (promotion); see the
        // emulator save-layer tests.
        assertEquals("\tA1", c.state.lines[1].text)
        assertEquals("A1", c.state.lines[1].branchIds[0])

        // The merged-away line's id ("A") must be accounted for — tracked for
        // soft-delete or carried as survivor merge-history, never silently lost.
        val survivorTrailing = c.state.lines[0].branchIds.drop(1)
        val pending = c.consumePendingSoftDeletes()
        assertTrue(
            "merged-out id 'A' should be in survivor trailing or pendingSoftDeletes",
            "A" in survivorTrailing || "A" in pending.keys,
        )
    }

    // ==================== multi-depth paste import ====================

    @Test
    fun `pasting a tab-indented block assigns increasing depth anchored at the destination`() {
        // Root + an empty top-level line to paste onto.
        val c = controllerWith(
            "Root" to listOf("root"),
            "" to listOf("empty"),
        )
        c.state.focusedLineIndex = 1
        c.state.lines[1].updateFull("", 0)

        // External clipboard: a 3-level outline (tabs encode depth).
        c.paste("Item A\n\tItem B\n\t\tItem C")

        // Root is untouched; the three pasted lines land at depths 0/1/2. Post-flip,
        // text is tab-free — the imported indentation lives in parentBranchId, so
        // assert the structural indent levels rather than tabs in text.
        assertEquals(
            listOf("Root", "Item A", "Item B", "Item C"),
            c.state.lines.map { it.text },
        )
        assertEquals(
            listOf(0, 0, 1, 2),
            c.state.lines.indices.map { IndentationUtils.getIndentLevel(c.state.lines, it) },
        )

        // Root keeps its real id; pasted lines get fresh sentinels (no id reuse).
        assertEquals("root", c.state.lines[0].branchIds[0])
        assertTrue(BranchIdSentinel.isRealBranchId(c.state.lines[0].branchIds[0]))
        for (i in 1 until c.state.lines.size) {
            assertTrue(
                "pasted line $i should carry a sentinel branchId",
                BranchIdSentinel.isSentinel(c.state.lines[i].branchIds[0]),
            )
        }
    }
}
