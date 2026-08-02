package org.alkaline.taskbrain.ui.currentnote

import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import org.alkaline.taskbrain.data.MismatchSource
import org.alkaline.taskbrain.data.NoteBranch
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.data.StructuralMismatchStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * Regression for the ~1s transient STORED false positive observed on device
 * (2026-08-02, note UkqmojmuQ9r0U4Ut321C): an unindent's optimistic editor lines
 * were compared against the not-yet-synced stored `parentId`, recording a drift
 * that healed one second later when the save echoed.
 *
 * The fix: [EditorState.verifyStoredHierarchyAgainstTabs] compares the two STORED
 * representations (children-tree via [NoteStore.reconstructLinesFromCache] vs each
 * branch's stored `parentId`) — both from settled raw branches — and ignores the
 * editor's live lines. These tests drive the check through `initFromNoteLines`.
 *
 * Cross-platform mirror: web/src/__tests__/editor/storedCheckOptimisticWindow.test.ts.
 */
class StoredCheckOptimisticWindowTest {

    @Before
    fun setUp() {
        NoteStore.clear()
        StructuralMismatchStore.clear()
        setStructuralParentOracleLogging(true)
        mockkObject(NoteStore)
        every { NoteStore.isLoaded() } returns true
    }

    @After
    fun tearDown() {
        unmockkObject(NoteStore)
        setStructuralParentOracleLogging(false)
        StructuralMismatchStore.clear()
        NoteStore.clear()
    }

    @Test
    fun `does NOT record when the editor is ahead of an unsynced store`() {
        // Stored tree: F ('f') is nested under X ('x'); consistent by construction.
        NoteStore.applyDeltaForTest(
            listOf(
                NoteBranch(id = "root", selfLine = "R", children = listOf("x")),
                NoteBranch(id = "x", selfLine = "X", parentId = "root", rootId = "root", children = listOf("f")),
                NoteBranch(id = "f", selfLine = "F", parentId = "x", rootId = "root"),
            ),
        )

        // Editor lines reflect an OPTIMISTIC unindent of F to top-level (no tab) —
        // the save hasn't synced, so the store still nests F under X.
        val state = EditorState()
        state.initFromNoteLines(
            listOf(
                "R" to listOf("root"),
                "X" to listOf("x"),
                "F" to listOf("f"), // no tab: diverges from the stored tree
            ),
        )

        assertEquals(0, StructuralMismatchStore.distinctCount)
    }

    @Test
    fun `STILL records the genuine empty-line-parent gap`() {
        // Stored tree parents C directly onto an EMPTY branch e. Reconstruction is
        // parentId-authoritative (places C under e); the tab derivation refuses an
        // empty-line parent (reattaches C to root) — a real flip blocker.
        NoteStore.applyDeltaForTest(
            listOf(
                NoteBranch(id = "root", selfLine = "R", children = listOf("e")),
                NoteBranch(id = "e", selfLine = "", parentId = "root", rootId = "root", children = listOf("c")),
                NoteBranch(id = "c", selfLine = "C", parentId = "e", rootId = "root"),
            ),
        )

        val state = EditorState()
        state.initFromNoteLines(
            listOf(
                "R" to listOf("root"),
                "" to listOf("e"),
                "\tC" to listOf("c"),
            ),
        )

        assertEquals(1, StructuralMismatchStore.distinctCount)
        assertEquals(MismatchSource.STORED, StructuralMismatchStore.getAll().first().source)
    }
}
