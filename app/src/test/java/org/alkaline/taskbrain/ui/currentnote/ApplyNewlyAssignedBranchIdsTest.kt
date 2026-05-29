package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.BranchIdSentinel
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The post-save id-update must replace sentinel heads with the freshly-
 * allocated real id, looked up by sentinel id (not by line index — see
 * `docs/line-id-stability-catalog.md` Gap B / D6). Real ids are never
 * overwritten because the map only contains sentinel keys.
 */
class ApplyNewlyAssignedNoteIdsTest {

    @Test
    fun `replaces sentinel head with real id`() {
        val state = EditorState()
        val sentinel = BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)
        state.initFromNoteLines(
            listOf(
                "root" to listOf("REAL_ROOT"),
                "• child" to listOf(sentinel),
            ),
            preserveCursor = false,
        )
        val controller = EditorController(state)

        controller.applyNewlyAssignedBranchIds(mapOf(sentinel to "REAL_CHILD_ID"))

        assertEquals(listOf("REAL_CHILD_ID"), state.lines[1].branchIds)
    }

    @Test
    fun `finds the sentinel even when its line has shifted index (Gap B regression)`() {
        // Mid-save: a new line inserts above the line carrying the sentinel.
        // Index-keyed apply would clobber the wrong line; sentinel-keyed
        // finds the right one regardless of position.
        val state = EditorState()
        val originalSentinel = BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)
        val insertedSentinel = BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)
        state.initFromNoteLines(
            listOf(
                "root" to listOf("REAL_ROOT"),
                "" to listOf(insertedSentinel),
                "child" to listOf(originalSentinel),
            ),
            preserveCursor = false,
        )
        val controller = EditorController(state)

        controller.applyNewlyAssignedBranchIds(mapOf(originalSentinel to "REAL_CHILD_ID"))

        assertEquals(listOf(insertedSentinel), state.lines[1].branchIds)
        assertEquals(listOf("REAL_CHILD_ID"), state.lines[2].branchIds)
    }

    @Test
    fun `leaves a real id alone`() {
        val state = EditorState()
        state.initFromNoteLines(
            listOf(
                "root" to listOf("REAL_ROOT"),
                "• child" to listOf("ALREADY_REAL"),
            ),
            preserveCursor = false,
        )
        val controller = EditorController(state)

        // The save planner won't put a real id in createdBranchIds, so this map
        // would never contain "ALREADY_REAL" as a key. Verify defensively.
        controller.applyNewlyAssignedBranchIds(mapOf("@typed_some_sentinel" to "WOULD_BE_NEW"))

        assertEquals(listOf("ALREADY_REAL"), state.lines[1].branchIds)
    }
}
