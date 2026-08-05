package org.alkaline.taskbrain.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteReconstructionTest {

    private fun note(
        id: String,
        content: String = "",
        children: List<String> = emptyList(),
        rootId: String? = null,
        parentId: String? = null,
        state: String? = null,
        deletionBatchId: String? = null,
    ) = NoteBranch(
        id = id,
        selfLine = content,
        children = children,
        rootId = rootId,
        parentId = parentId,
        state = state,
        deletionBatchId = deletionBatchId,
    )

    // --- rebuildAllNotes ---

    @Test
    fun `rebuildAll - single root with no children`() {
        val branches = mapOf("a" to note("a", "Alpha"))
        val result = rebuildAllNotes(branches)
        assertEquals(1, result.notes.size)
        assertEquals("Alpha", result.notes[0].text)
        assertTrue(result.notesNeedingFix.isEmpty())
    }

    @Test
    fun `rebuildAll - root with descendants reconstructs content`() {
        val root = note("r", "Root", children = listOf("c1", "c2"))
        val c1 = note("c1", "Child 1", rootId = "r", parentId = "r")
        val c2 = note("c2", "Child 2", rootId = "r", parentId = "r")
        val branches = mapOf("r" to root, "c1" to c1, "c2" to c2)

        val result = rebuildAllNotes(branches)
        assertEquals(1, result.notes.size)
        assertEquals("Root\nChild 1\nChild 2", result.notes[0].text)
        assertTrue(result.notesNeedingFix.isEmpty())
    }

    // Defensive strip-on-read guard (Phase 6 risk #7 / Open Decision H1):
    // depth comes from the tree; a legacy/buggy tab-prefixed selfLine must not
    // render double-tabbed. Saves already strip tabs, so this only matters for
    // corrupt/legacy data — but it's a cheap permanent guard.
    // Render-depth convention: root's direct children render flush (depth 0);
    // tabs begin at grandchildren. So a legacy tab on a direct child strips to
    // flush, and the double-tab risk shows at grandchild depth.
    @Test
    fun `rebuildAll - strips a legacy tab from a direct child selfLine`() {
        val root = note("r", "Root", children = listOf("c1"))
        val c1 = note("c1", "\tLegacy", rootId = "r", parentId = "r")
        val result = rebuildAllNotes(mapOf("r" to root, "c1" to c1))
        // Without the guard this would be "\tLegacy" (a spurious indent).
        assertEquals("Root\nLegacy", result.notes[0].text)
    }

    @Test
    fun `rebuildAll - strips a legacy tab from a grandchild selfLine (no double-tab)`() {
        val root = note("r", "Root", children = listOf("c1"))
        val c1 = note("c1", "Mid", rootId = "r", parentId = "r", children = listOf("g1"))
        // g1 renders at depth 1 (prefix "\t"); its selfLine erroneously carries a tab.
        val g1 = note("g1", "\tDeep", rootId = "r", parentId = "c1")
        val result = rebuildAllNotes(mapOf("r" to root, "c1" to c1, "g1" to g1))
        assertEquals("Root\nMid\n\tDeep", result.notes[0].text)
    }

    @Test
    fun `rebuildAll - strips a legacy tab from a stray child`() {
        val root = note("r", "Root", children = emptyList())
        // Stray: linked via parentId but absent from children; renders flush (depth 0).
        val stray = note("s1", "\tStray", rootId = "r", parentId = "r")
        val result = rebuildAllNotes(mapOf("r" to root, "s1" to stray))
        assertEquals("Root\nStray", result.notes[0].text)
    }

    @Test
    fun `rebuildAll - multiple roots`() {
        val branches = mapOf(
            "a" to note("a", "Alpha"),
            "b" to note("b", "Beta"),
        )
        val result = rebuildAllNotes(branches)
        assertEquals(2, result.notes.size)
        val ids = result.notes.map { it.id }.toSet()
        assertTrue(ids.contains("a"))
        assertTrue(ids.contains("b"))
    }

    @Test
    fun `rebuildAll - orphaned child excluded from top-level`() {
        val branches = mapOf(
            "c1" to note("c1", "Orphan", rootId = "missing", parentId = "missing"),
        )
        val result = rebuildAllNotes(branches)
        assertEquals(0, result.notes.size)
    }

    @Test
    fun `rebuildAll - deleted root still returned`() {
        val branches = mapOf(
            "a" to note("a", "Active"),
            "b" to note("b", "Deleted", state = "deleted"),
        )
        val result = rebuildAllNotes(branches)
        assertEquals(2, result.notes.size)
    }

    @Test
    fun `rebuildAll - empty map`() {
        val result = rebuildAllNotes(emptyMap())
        assertTrue(result.notes.isEmpty())
        assertTrue(result.notesNeedingFix.isEmpty())
    }

    @Test
    fun `rebuildAll - orphan refs in children are dropped and mark needsFix`() {
        // Parent refers to c1, c2, c3, but only c2 exists as a real child
        val root = note("r", "Root", children = listOf("c1", "c2", "c3"))
        val c2 = note("c2", "Only child", rootId = "r", parentId = "r")
        val branches = mapOf("r" to root, "c2" to c2)

        val result = rebuildAllNotes(branches)
        assertEquals(1, result.notes.size)
        assertEquals("Root\nOnly child", result.notes[0].text)
        assertEquals(setOf("r"), result.notesNeedingFix)
    }

    @Test
    fun `rebuildAll - stray child linked via parentId appended at end and marks needsFix`() {
        // Parent doesn't know about c2, but c2 has parentId = root
        val root = note("r", "Root", children = listOf("c1"))
        val c1 = note("c1", "Known", rootId = "r", parentId = "r")
        val c2 = note("c2", "Stray", rootId = "r", parentId = "r")
        val branches = mapOf("r" to root, "c1" to c1, "c2" to c2)

        val result = rebuildAllNotes(branches)
        assertEquals("Root\nKnown\nStray", result.notes[0].text)
        assertEquals(setOf("r"), result.notesNeedingFix)
    }

    @Test
    fun `rebuildAll - all declared children missing but strays present reconstructs from strays`() {
        // This is the user's scenario: children all orphaned, but parentId links exist
        val root = note("r", "Alarms (dupe)", children = listOf("orphan1", "orphan2"))
        val real1 = note("real1", "Real one", parentId = "r")
        val real2 = note("real2", "Real two", parentId = "r")
        val branches = mapOf("r" to root, "real1" to real1, "real2" to real2)

        val result = rebuildAllNotes(branches)
        assertEquals("Alarms (dupe)\nReal one\nReal two", result.notes[0].text)
        assertEquals(setOf("r"), result.notesNeedingFix)
    }

    @Test
    fun `rebuildAll - deleted child dropped and marks needsFix`() {
        val root = note("r", "Root", children = listOf("c1", "c2"))
        val c1 = note("c1", "Live", parentId = "r")
        val c2 = note("c2", "Deleted", parentId = "r", state = "deleted")
        val branches = mapOf("r" to root, "c1" to c1, "c2" to c2)

        val result = rebuildAllNotes(branches)
        assertEquals("Root\nLive", result.notes[0].text)
        assertEquals(setOf("r"), result.notesNeedingFix)
    }

    @Test
    fun `rebuildAll - cut-delete child dropped and marks needsFix`() {
        // cut-delete docs are parked awaiting paste; they must be filtered
        // out of reconstructed trees the same way soft-deleted docs are.
        // The doc is still in Firestore and may be reclaimed by a later paste,
        // but until then the parent should render as if the line is gone.
        val root = note("r", "Root", children = listOf("c1", "c2"))
        val c1 = note("c1", "Live", parentId = "r")
        val cutChild = note("c2", "Parked for paste", parentId = "r", state = "cut-delete")
        val branches = mapOf("r" to root, "c1" to c1, "c2" to cutChild)

        val result = rebuildAllNotes(branches)
        assertEquals("Root\nLive", result.notes[0].text)
        assertEquals(setOf("r"), result.notesNeedingFix)
    }

    @Test
    fun `rebuildAll - child with mismatched parentId dropped from ref list`() {
        // Parent claims c1, but c1's parentId points elsewhere
        val root = note("r", "Root", children = listOf("c1"))
        val c1 = note("c1", "Not mine", parentId = "someone-else")
        val branches = mapOf("r" to root, "c1" to c1)

        val result = rebuildAllNotes(branches)
        assertEquals("Root", result.notes[0].text)
        assertEquals(setOf("r"), result.notesNeedingFix)
    }

    @Test
    fun `rebuildAll - nested strays render at correct depth`() {
        val root = note("r", "Root", children = listOf("c1"))
        val c1 = note("c1", "Known", children = listOf(), parentId = "r")
        val grandchild = note("gc1", "Stray gc", parentId = "c1")
        val branches = mapOf("r" to root, "c1" to c1, "gc1" to grandchild)

        val result = rebuildAllNotes(branches)
        assertEquals("Root\nKnown\n\tStray gc", result.notes[0].text)
        assertEquals(setOf("r"), result.notesNeedingFix)
    }

    // --- rebuildAffectedNotes ---

    @Test
    fun `rebuildAffected - single root changed`() {
        val existing = listOf(note("a", "Old"), note("b", "Beta")).map { it.toNote() }
        val branches = mapOf(
            "a" to note("a", "New"),
            "b" to note("b", "Beta"),
        )
        val result = rebuildAffectedNotes(existing, setOf("a"), branches)
        assertEquals(2, result.notes.size)
        assertEquals("New", result.notes.find { it.id == "a" }!!.text)
        assertEquals("Beta", result.notes.find { it.id == "b" }!!.text)
    }

    @Test
    fun `rebuildAffected - root deleted`() {
        val existing = listOf(note("a", "Alpha"), note("b", "Beta")).map { it.toNote() }
        val branches = mapOf("b" to note("b", "Beta"))
        val result = rebuildAffectedNotes(existing, setOf("a"), branches)
        assertEquals(1, result.notes.size)
        assertEquals("b", result.notes[0].id)
    }

    @Test
    fun `rebuildAffected - new root added`() {
        val existing = listOf(note("a", "Alpha")).map { it.toNote() }
        val branches = mapOf(
            "a" to note("a", "Alpha"),
            "b" to note("b", "Beta"),
        )
        val result = rebuildAffectedNotes(existing, setOf("b"), branches)
        assertEquals(2, result.notes.size)
    }

    @Test
    fun `rebuildAffected - unaffected preserved by reference`() {
        val noteA = note("a", "Alpha").toNote()
        val noteB = note("b", "Beta").toNote()
        val existing = listOf(noteA, noteB)
        val branches = mapOf(
            "a" to note("a", "Changed"),
            "b" to note("b", "Beta"),
        )
        val result = rebuildAffectedNotes(existing, setOf("a"), branches)
        assertSame(noteB, result.notes.find { it.id == "b" })
    }

    @Test
    fun `rebuildAffected - no changes returns same list reference`() {
        val existing = listOf(note("a", "Alpha")).map { it.toNote() }
        val branches = mapOf("a" to note("a", "Alpha"))
        val result = rebuildAffectedNotes(existing, setOf("nonexistent"), branches)
        assertSame(existing, result.notes)
    }

    @Test
    fun `rebuildAffected - note becomes child removed from top-level`() {
        val existing = listOf(note("a", "Alpha"), note("b", "Beta")).map { it.toNote() }
        val branches = mapOf(
            "a" to note("a", "Alpha"),
            "b" to note("b", "Beta", parentId = "a"),
        )
        val result = rebuildAffectedNotes(existing, setOf("b"), branches)
        assertEquals(1, result.notes.size)
        assertEquals("a", result.notes[0].id)
    }

    @Test
    fun `rebuildAffected - fix applied marks notesNeedingFix`() {
        val existing = listOf(note("r", "Old")).map { it.toNote() }
        val root = note("r", "New", children = listOf("orphan"))
        val branches = mapOf("r" to root)
        val result = rebuildAffectedNotes(existing, setOf("r"), branches)
        assertEquals("New", result.notes.find { it.id == "r" }!!.text)
        assertEquals(setOf("r"), result.notesNeedingFix)
    }

    // --- reconstructNote ---

    private fun childrenByParent(branches: Map<String, NoteBranch>): Map<String, List<NoteBranch>> =
        indexChildrenByParent(branches)

    @Test
    fun `reconstructContent - no children or refs projects branch into Note with single line`() {
        val n = note("a", "Simple note")
        val raw = mapOf("a" to n)
        val (result, fixed) = reconstructNote(n, raw, childrenByParent(raw))
        assertEquals("a", result.id)
        assertEquals("Simple note", result.text)
        assertFalse(fixed)
    }

    @Test
    fun `reconstructContent - declared children in order`() {
        val root = note("r", "Root", children = listOf("c1", "c2"))
        val c1 = note("c1", "First", parentId = "r")
        val c2 = note("c2", "Second", parentId = "r")
        val raw = mapOf("r" to root, "c1" to c1, "c2" to c2)
        val (result, fixed) = reconstructNote(root, raw, childrenByParent(raw))
        assertEquals("Root\nFirst\nSecond", result.text)
        assertFalse(fixed)
    }

    @Test
    fun `reconstructContent - legacy empty-string entry in children is dropped as an orphan`() {
        // Pre-migration, "" was a spacer sentinel. Post-migration, all empty
        // lines are real docs — an "" entry is data corruption that the
        // orphan-drop path catches and flags via fixed = true.
        val root = note("r", "Root", children = listOf("c1", "", "c2"))
        val c1 = note("c1", "A", parentId = "r")
        val c2 = note("c2", "B", parentId = "r")
        val raw = mapOf("r" to root, "c1" to c1, "c2" to c2)
        val (result, fixed) = reconstructNote(root, raw, childrenByParent(raw))
        assertEquals("Root\nA\nB", result.text)
        assertTrue(fixed)
    }

    @Test
    fun `reconstructContent - orphan ref dropped sets fixed true`() {
        val root = note("r", "Root", children = listOf("missing"))
        val raw = mapOf("r" to root)
        val (_, fixed) = reconstructNote(root, raw, childrenByParent(raw))
        assertTrue(fixed)
    }

    @Test
    fun `reconstructContent - stray child appended sets fixed true`() {
        val root = note("r", "Root", children = emptyList())
        val stray = note("s", "Stray", parentId = "r")
        val raw = mapOf("r" to root, "s" to stray)
        val (result, fixed) = reconstructNote(root, raw, childrenByParent(raw))
        assertEquals("Root\nStray", result.text)
        assertTrue(fixed)
    }

    @Test
    fun `reconstructContent - preserves non-content fields`() {
        val root = note("r", "Root", children = listOf("c1"))
            .copy(path = "my/path", state = "active")
        val c1 = note("c1", "Child", parentId = "r")
        val raw = mapOf("r" to root, "c1" to c1)
        val (result, _) = reconstructNote(root, raw, childrenByParent(raw))
        assertEquals("my/path", result.path)
        assertEquals("active", result.state)
    }

    // --- reconstructNoteLines (used by NoteStore.getNoteLinesById + NoteRepository.loadNoteLines) ---

    @Test
    fun `reconstructNoteLines - returns per-line NoteLines with branchIds`() {
        val root = note("r", "Root", children = listOf("c1", "c2"))
        val c1 = note("c1", "First", parentId = "r")
        val c2 = note("c2", "Second", parentId = "r")
        val raw = mapOf("r" to root, "c1" to c1, "c2" to c2)
        val (lines, fixed) = reconstructNoteLines(root, raw, childrenByParent(raw))
        assertEquals(3, lines.size)
        assertEquals(NoteLine("Root", "r", parentBranchId = null), lines[0])
        assertEquals(NoteLine("First", "c1", parentBranchId = "r"), lines[1])
        assertEquals(NoteLine("Second", "c2", parentBranchId = "r"), lines[2])
        assertFalse(fixed)
    }

    @Test
    fun `reconstructNoteLines - drops declared child whose doc is missing from branches`() {
        // Simulates the partial-sync window: parent echoed with children
        // referencing a new child, but the child's doc hasn't arrived yet.
        val root = note("r", "Root", children = listOf("c1", "new_child", "c2"))
        val c1 = note("c1", "First", parentId = "r")
        val c2 = note("c2", "Second", parentId = "r")
        // new_child is absent from branches
        val raw = mapOf("r" to root, "c1" to c1, "c2" to c2)
        val (lines, fixed) = reconstructNoteLines(root, raw, childrenByParent(raw))
        assertEquals(listOf("Root", "First", "Second"), lines.map { it.content })
        assertTrue("fixed must be true when an orphan ref is dropped", fixed)
    }

    @Test
    fun `reconstructNoteLines - appends stray child (parentId but not in children) at end`() {
        val root = note("r", "Root", children = listOf("c1"))
        val c1 = note("c1", "Known", parentId = "r")
        val stray = note("s", "Stray", parentId = "r")
        val raw = mapOf("r" to root, "c1" to c1, "s" to stray)
        val (lines, fixed) = reconstructNoteLines(root, raw, childrenByParent(raw))
        assertEquals(listOf("Root", "Known", "Stray"), lines.map { it.content })
        assertEquals(listOf("r", "c1", "s"), lines.map { it.branchId })
        assertTrue(fixed)
    }

    @Test
    fun `reconstructNoteLines - nested children render at correct depth`() {
        val root = note("r", "Root", children = listOf("c1"))
        val c1 = note("c1", "Known", children = listOf("gc1"), parentId = "r")
        val gc1 = note("gc1", "GrandChild", parentId = "c1")
        val raw = mapOf("r" to root, "c1" to c1, "gc1" to gc1)
        val (lines, fixed) = reconstructNoteLines(root, raw, childrenByParent(raw))
        assertEquals(listOf("Root", "Known", "\tGrandChild"), lines.map { it.content })
        assertFalse(fixed)
    }

    @Test
    fun `reconstructNoteLines - matches reconstructNote output line-by-line`() {
        // Guard against drift between the two entrypoints: any note's lines from
        // reconstructNoteLines must produce the same content when joined as
        // reconstructNote.
        val root = note("r", "Root", children = listOf("c1", "missing_c", "c2"))
        val c1 = note("c1", "First", children = listOf("gc1"), parentId = "r")
        val c2 = note("c2", "Second", parentId = "r")
        val gc1 = note("gc1", "GC", parentId = "c1")
        val stray = note("s", "Stray", parentId = "r")
        val raw = mapOf("r" to root, "c1" to c1, "c2" to c2, "gc1" to gc1, "s" to stray)
        val cbp = childrenByParent(raw)

        val (lines, linesFixed) = reconstructNoteLines(root, raw, cbp)
        val (reconstructed, contentFixed) = reconstructNote(root, raw, cbp)

        assertEquals(reconstructed.text, lines.joinToString("\n") { it.content })
        assertEquals(linesFixed, contentFixed)
    }

    @Test
    fun `reconstructNoteLines - duplicate children ref placed once and flagged`() {
        // Two refs to the same child (data bug that would double-render under
        // naive walks) should render once and mark fixed.
        val root = note("r", "Root", children = listOf("c1", "c1"))
        val c1 = note("c1", "Once", parentId = "r")
        val raw = mapOf("r" to root, "c1" to c1)
        val (lines, fixed) = reconstructNoteLines(root, raw, childrenByParent(raw))
        assertEquals(listOf("Root", "Once"), lines.map { it.content })
        assertTrue(fixed)
    }

    @Test
    fun `reconstructNoteLines - cycle via children does not loop`() {
        // A refers to B; B refers back to A (cycle). The visited-set + parentId
        // check should prevent re-entry.
        val root = note("r", "Root", children = listOf("c1"))
        val c1 = note("c1", "First", children = listOf("r"), parentId = "r")
        val raw = mapOf("r" to root, "c1" to c1)
        val (lines, fixed) = reconstructNoteLines(root, raw, childrenByParent(raw))
        // c1 renders; c1's attempt to re-include r is rejected (mismatched
        // parentId on r) — flagged fixed.
        assertEquals(listOf("Root", "First"), lines.map { it.content })
        assertTrue(fixed)
    }

    @Test
    fun `reconstructNoteLines - orphan ref and stray child in same walk both applied`() {
        val root = note("r", "Root", children = listOf("c1", "missing"))
        val c1 = note("c1", "Declared", parentId = "r")
        val stray = note("s", "Stray", parentId = "r")
        val raw = mapOf("r" to root, "c1" to c1, "s" to stray)
        val (lines, fixed) = reconstructNoteLines(root, raw, childrenByParent(raw))
        assertEquals(listOf("Root", "Declared", "Stray"), lines.map { it.content })
        assertTrue(fixed)
    }

    @Test
    fun `reconstructNoteLines - deeply nested stray renders at correct depth`() {
        // Stray attached to a grand-grandchild (depth 3 under root).
        val root = note("r", "Root", children = listOf("a"))
        val a = note("a", "A", children = listOf("b"), parentId = "r")
        val b = note("b", "B", children = listOf("c"), parentId = "a")
        val c = note("c", "C", parentId = "b")
        val stray = note("s", "Stray", parentId = "c")
        val raw = mapOf("r" to root, "a" to a, "b" to b, "c" to c, "s" to stray)
        val (lines, fixed) = reconstructNoteLines(root, raw, childrenByParent(raw))
        assertEquals(
            listOf("Root", "A", "\tB", "\t\tC", "\t\t\tStray"),
            lines.map { it.content }
        )
        assertTrue(fixed)
    }

    // --- descendantIdsOf ---

    @Test
    fun `descendantIdsOf - returns empty set for note with no descendants`() {
        val branches = mapOf("root" to note("root", "Root"))
        assertEquals(emptySet<String>(), descendantIdsOf("root", branches))
    }

    @Test
    fun `descendantIdsOf - returns IDs of non-deleted descendants`() {
        val branches = mapOf(
            "root" to note("root", "Root"),
            "c1" to note("c1", "Child 1", rootId = "root"),
            "c2" to note("c2", "Child 2", rootId = "root"),
        )
        assertEquals(setOf("c1", "c2"), descendantIdsOf("root", branches))
    }

    @Test
    fun `descendantIdsOf - excludes deleted descendants`() {
        val branches = mapOf(
            "root" to note("root", "Root"),
            "c1" to note("c1", "Alive", rootId = "root"),
            "c2" to note("c2", "Deleted", rootId = "root", state = "deleted"),
        )
        assertEquals(setOf("c1"), descendantIdsOf("root", branches))
    }

    @Test
    fun `descendantIdsOf - does not include notes from other roots`() {
        val branches = mapOf(
            "root" to note("root", "Root"),
            "c1" to note("c1", "My child", rootId = "root"),
            "other" to note("other", "Other root"),
            "oc1" to note("oc1", "Other child", rootId = "other"),
        )
        assertEquals(setOf("c1"), descendantIdsOf("root", branches))
    }

    @Test
    fun `descendantIdsOf - does not include the root note itself`() {
        val branches = mapOf(
            "root" to note("root", "Root", rootId = null),
            "c1" to note("c1", "Child", rootId = "root"),
        )
        assertEquals(setOf("c1"), descendantIdsOf("root", branches))
    }

    @Test
    fun `descendantIdsOf - includes deeply nested descendants`() {
        val branches = mapOf(
            "root" to note("root", "Root"),
            "a" to note("a", "Level 1", rootId = "root", parentId = "root"),
            "b" to note("b", "Level 2", rootId = "root", parentId = "a"),
            "c" to note("c", "Level 3", rootId = "root", parentId = "b"),
        )
        assertEquals(setOf("a", "b", "c"), descendantIdsOf("root", branches))
    }

    @Test
    fun `descendantIdsOf - includeDeleted returns all descendants`() {
        val branches = mapOf(
            "root" to note("root", "Root"),
            "c1" to note("c1", "Alive", rootId = "root"),
            "c2" to note("c2", "Deleted", rootId = "root", state = "deleted"),
        )
        assertEquals(
            setOf("c1", "c2"),
            descendantIdsOf("root", branches, includeDeleted = true)
        )
    }

    // --- deletionBatchId-scoped reconstruction ---

    @Test
    fun `deleted parent renders same-batch deleted children`() {
        // After softDeleteNote: root + the 3 children that were live at delete
        // time all share the same deletionBatchId.
        val batchId = "whole-note_abc"
        val root = note(
            "r", "Root", children = listOf("c1", "c2", "c3"),
            state = "deleted", deletionBatchId = batchId,
        )
        val c1 = note("c1", "Live A", parentId = "r", state = "deleted", deletionBatchId = batchId)
        val c2 = note("c2", "Live B", parentId = "r", state = "deleted", deletionBatchId = batchId)
        val c3 = note("c3", "Live C", parentId = "r", state = "deleted", deletionBatchId = batchId)
        val raw = mapOf("r" to root, "c1" to c1, "c2" to c2, "c3" to c3)

        val children = indexChildrenByParent(raw, includeDeletedBatchId = batchId)
        val (lines, _) = reconstructNoteLines(root, raw, children)
        assertEquals(
            listOf("Root", "Live A", "Live B", "Live C"),
            lines.map { it.content },
        )
    }

    @Test
    fun `deleted parent excludes children from earlier delete batches`() {
        // Children removed during normal editing earlier (different batch);
        // root deleted later. Earlier-deleted children should NOT appear in
        // the deleted-note view — they weren't in the note when it was deleted.
        val rootBatch = "whole-note_root"
        val earlierBatch = "selection-delete_earlier"
        val root = note(
            "r", "Root", children = listOf("c1", "c2"),
            state = "deleted", deletionBatchId = rootBatch,
        )
        val current = note("c1", "Currently here", parentId = "r",
            state = "deleted", deletionBatchId = rootBatch)
        val earlier = note("c2", "Was here, then removed", parentId = "r",
            state = "deleted", deletionBatchId = earlierBatch)
        val raw = mapOf("r" to root, "c1" to current, "c2" to earlier)

        val children = indexChildrenByParent(raw, includeDeletedBatchId = rootBatch)
        val (lines, _) = reconstructNoteLines(root, raw, children)
        assertEquals(listOf("Root", "Currently here"), lines.map { it.content })
    }

    @Test
    fun `live parent still drops deleted children regardless of batchId`() {
        // The deleted-children-rendering relaxation must NOT apply when the
        // parent is live: a removed child still belongs in the recycle bin,
        // not the active note's view.
        val root = note("r", "Root", children = listOf("c1"))
        val c1 = note("c1", "Removed earlier", parentId = "r",
            state = "deleted", deletionBatchId = "anything_xxx")
        val raw = mapOf("r" to root, "c1" to c1)

        val children = indexChildrenByParent(raw)
        val (lines, _) = reconstructNoteLines(root, raw, children)
        assertEquals(listOf("Root"), lines.map { it.content })
    }

    @Test
    fun `legacy deleted parent without batchId drops all deleted children`() {
        // Pre-batchId deletes have null deletionBatchId. Conservative
        // fallback: render only live descendants (the old behavior). The
        // recovery screen still surfaces the orphans via time-clustering,
        // so nothing is lost — just not auto-rendered in the deleted view.
        val root = note(
            "r", "Root", children = listOf("c1"),
            state = "deleted", deletionBatchId = null,
        )
        val c1 = note("c1", "Legacy deleted", parentId = "r",
            state = "deleted", deletionBatchId = null)
        val raw = mapOf("r" to root, "c1" to c1)

        val children = indexChildrenByParent(raw, includeDeletedBatchId = null)
        val (lines, _) = reconstructNoteLines(root, raw, children)
        assertEquals(listOf("Root"), lines.map { it.content })
    }

    @Test
    fun `deleted parent renders same-batch deleted strays`() {
        // Strays = children linked via parentId but absent from
        // children. Must also be batchId-scoped when parent is deleted.
        val batchId = "whole-note_xyz"
        val root = note(
            "r", "Root", children = emptyList(),
            state = "deleted", deletionBatchId = batchId,
        )
        val sameBatchStray = note("s1", "Same batch stray", parentId = "r",
            state = "deleted", deletionBatchId = batchId)
        val otherBatchStray = note("s2", "Other batch stray", parentId = "r",
            state = "deleted", deletionBatchId = "other_xxx")
        val raw = mapOf("r" to root, "s1" to sameBatchStray, "s2" to otherBatchStray)

        val children = indexChildrenByParent(raw, includeDeletedBatchId = batchId)
        val (lines, _) = reconstructNoteLines(root, raw, children)
        assertEquals(listOf("Root", "Same batch stray"), lines.map { it.content })
    }
}
