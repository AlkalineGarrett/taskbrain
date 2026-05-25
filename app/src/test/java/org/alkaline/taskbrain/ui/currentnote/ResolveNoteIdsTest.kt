package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.BranchIdSentinel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the resolveNoteIds package-level function.
 * Verifies save-time deduplication of branchIds after splits, merges, and pastes.
 */
class ResolveNoteIdsTest {

    @Test
    fun `unique branchIds pass through unchanged`() {
        val result = resolveNoteIds(
            contentLines = listOf("Line A", "Line B", "Line C"),
            lineNoteIds = listOf(listOf("id1"), listOf("id2"), listOf("id3"))
        )

        assertEquals("id1", result[0].branchId)
        assertEquals("id2", result[1].branchId)
        assertEquals("id3", result[2].branchId)
    }

    @Test
    fun `lines without branchIds get null`() {
        val result = resolveNoteIds(
            contentLines = listOf("Line A", "New line", "Line C"),
            lineNoteIds = listOf(listOf("id1"), emptyList(), listOf("id3"))
        )

        assertEquals("id1", result[0].branchId)
        assertTrue("expected sentinel: result[1].noteId", BranchIdSentinel.isSentinel(result[1].branchId))
        assertEquals("id3", result[2].branchId)
    }

    @Test
    fun `duplicate branchIds resolved by longest content`() {
        // After a split: "Hello World" -> "Hello" + " World"
        // Both claim "id1", but " World" has more content (excluding prefix)
        val result = resolveNoteIds(
            contentLines = listOf("He", "Hello World"),
            lineNoteIds = listOf(listOf("id1"), listOf("id1"))
        )

        assertTrue("expected sentinel: result[0].noteId", BranchIdSentinel.isSentinel(result[0].branchId)) // shorter content loses
        assertEquals("id1", result[1].branchId) // longer content wins
    }

    @Test
    fun `duplicate branchIds with prefix - content length excludes prefix`() {
        // Tab-indented line has less actual content but more total chars
        val result = resolveNoteIds(
            contentLines = listOf("\tShort", "Much longer content here"),
            lineNoteIds = listOf(listOf("id1"), listOf("id1"))
        )

        // "\tShort" has content "Short" (5 chars)
        // "Much longer content here" has content "Much longer content here" (24 chars)
        assertTrue("expected sentinel: result[0].noteId", BranchIdSentinel.isSentinel(result[0].branchId))
        assertEquals("id1", result[1].branchId)
    }

    @Test
    fun `merge branchIds - first (primary) noteId is used`() {
        // After merging lines with branchIds ["idA", "idB"], primary is "idA"
        val result = resolveNoteIds(
            contentLines = listOf("Merged content"),
            lineNoteIds = listOf(listOf("idA", "idB"))
        )

        assertEquals("idA", result[0].branchId)
    }

    @Test
    fun `merge branchIds deduplicated when same primary appears on multiple lines`() {
        // Line 0 merged from ["idA", "idB"], line 1 also claims "idA"
        // Line 0 has longer content, so it wins "idA"
        val result = resolveNoteIds(
            contentLines = listOf("Long merged content", "Short"),
            lineNoteIds = listOf(listOf("idA", "idB"), listOf("idA"))
        )

        assertEquals("idA", result[0].branchId) // longer content wins
        assertTrue("expected sentinel: result[1].noteId", BranchIdSentinel.isSentinel(result[1].branchId)) // lost the claim
    }

    @Test
    fun `empty contentLines and lineNoteIds returns empty`() {
        val result = resolveNoteIds(emptyList(), emptyList())
        assertEquals(0, result.size)
    }

    @Test
    fun `lineNoteIds shorter than contentLines - extra lines get null`() {
        val result = resolveNoteIds(
            contentLines = listOf("Line A", "Line B", "Line C"),
            lineNoteIds = listOf(listOf("id1"))
        )

        assertEquals("id1", result[0].branchId)
        assertTrue("expected sentinel: result[1].noteId", BranchIdSentinel.isSentinel(result[1].branchId))
        assertTrue("expected sentinel: result[2].noteId", BranchIdSentinel.isSentinel(result[2].branchId))
    }

    @Test
    fun `content preserved in output NoteLines`() {
        val result = resolveNoteIds(
            contentLines = listOf("\t- Item 1", "Plain text"),
            lineNoteIds = listOf(listOf("id1"), listOf("id2"))
        )

        assertEquals("\t- Item 1", result[0].content)
        assertEquals("Plain text", result[1].content)
    }

    @Test
    fun `all lines with empty branchIds all get null`() {
        val result = resolveNoteIds(
            contentLines = listOf("A", "B", "C"),
            lineNoteIds = listOf(emptyList(), emptyList(), emptyList())
        )

        assertTrue("expected sentinel: result[0].noteId", BranchIdSentinel.isSentinel(result[0].branchId))
        assertTrue("expected sentinel: result[1].noteId", BranchIdSentinel.isSentinel(result[1].branchId))
        assertTrue("expected sentinel: result[2].noteId", BranchIdSentinel.isSentinel(result[2].branchId))
    }

    @Test
    fun `equal content length - one wins deterministically`() {
        // When two lines claim the same noteId with identical content length,
        // maxByOrNull picks one deterministically (first with max value)
        val result = resolveNoteIds(
            contentLines = listOf("ABCD", "EFGH"),
            lineNoteIds = listOf(listOf("id1"), listOf("id1"))
        )

        // Both have 4 chars content. Exactly one should win
        val winners = result.filter { it.branchId == "id1" }
        assertEquals(1, winners.size)
    }
}
