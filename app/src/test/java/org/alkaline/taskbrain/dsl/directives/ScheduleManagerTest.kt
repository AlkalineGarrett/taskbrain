package org.alkaline.taskbrain.dsl.directives

import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.testutil.testNote
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Tests for [resolveDirectiveBranchIds] — the mapping that attaches each
 * schedule() directive to the branch (line) it sits on, instead of to the whole note.
 *
 * This pins the behavior the noteId→branchId fix introduced: before the fix every schedule
 * in a note was registered against `note.id` (the root). A schedule directive on a child line
 * must now attach to that child line's branchId, exactly like an alarm.
 */
class ScheduleManagerTest {

    private val scheduleDirective = "[schedule(daily, [new(\"x\")])]"

    @Test
    fun `schedule directive on a child line attaches to that line's branchId, not the root`() {
        val note = testNote(
            id = "root-1",
            text = "Title\ntask $scheduleDirective\nother",
            lines = listOf(
                NoteLine(content = "Title", branchId = "root-1"),
                NoteLine(content = "task $scheduleDirective", branchId = "child-A"),
                NoteLine(content = "other", branchId = "child-B"),
            ),
        )

        val resolved = resolveDirectiveBranchIds(note)

        assertEquals(1, resolved.size)
        // The fix: attaches to the child line's branch, NOT the root note id ("root-1").
        assertEquals("child-A", resolved[0].branchId)
        assertEquals(scheduleDirective, resolved[0].sourceText)
    }

    @Test
    fun `schedule directive on the first line attaches to the root branchId`() {
        val note = testNote(
            id = "root-1",
            text = "title $scheduleDirective\nbody",
            lines = listOf(
                NoteLine(content = "title $scheduleDirective", branchId = "root-1"),
                NoteLine(content = "body", branchId = "child-A"),
            ),
        )

        val resolved = resolveDirectiveBranchIds(note)

        assertEquals(1, resolved.size)
        assertEquals("root-1", resolved[0].branchId)
    }

    @Test
    fun `multiple schedule directives on different lines map to their own branchIds`() {
        val note = testNote(
            id = "root-1",
            text = "$scheduleDirective\nmiddle\n$scheduleDirective",
            lines = listOf(
                NoteLine(content = scheduleDirective, branchId = "child-A"),
                NoteLine(content = "middle", branchId = "child-B"),
                NoteLine(content = scheduleDirective, branchId = "child-C"),
            ),
        )

        val resolved = resolveDirectiveBranchIds(note)

        assertEquals(listOf("child-A", "child-C"), resolved.map { it.branchId })
    }

    @Test
    fun `falls back to the note's root id when per-line branch ids are unavailable`() {
        val note = testNote(
            id = "root-1",
            text = "Title\ntask $scheduleDirective",
            lines = null, // reconstruction healed — no per-line projection available
        )

        val resolved = resolveDirectiveBranchIds(note)

        assertEquals(1, resolved.size)
        assertEquals("root-1", resolved[0].branchId)
    }
}
