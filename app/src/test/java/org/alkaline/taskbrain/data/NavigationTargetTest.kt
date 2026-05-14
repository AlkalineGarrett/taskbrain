package org.alkaline.taskbrain.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NavigationTargetTest {

    private fun lookupOf(vararg notes: Note): (String) -> Note? {
        val map = notes.associateBy { it.id }
        return { id -> map[id] }
    }

    @Test
    fun `top-level note returns itself as root`() {
        val root = Note(id = "root", rootNoteId = null)
        val target = resolveNavigationTarget("root", lookupOf(root))
        assertEquals(NavigationTarget(rootId = "root", targetId = "root"), target)
    }

    @Test
    fun `descendant returns parent root`() {
        val root = Note(id = "root")
        val child = Note(id = "child", rootNoteId = "root")
        val target = resolveNavigationTarget("child", lookupOf(root, child))
        assertEquals(NavigationTarget(rootId = "root", targetId = "child"), target)
    }

    @Test
    fun `deep descendant returns top-level root`() {
        val root = Note(id = "root")
        val grandchild = Note(id = "gc", rootNoteId = "root")
        val target = resolveNavigationTarget("gc", lookupOf(root, grandchild))
        assertEquals(NavigationTarget(rootId = "root", targetId = "gc"), target)
    }

    @Test
    fun `unresolvable id raises with original noteId attached`() {
        val ex = assertThrows(InvalidNavigationTargetException::class.java) {
            resolveNavigationTarget("missing", lookupOf())
        }
        assertEquals("missing", ex.noteId)
        assert(ex.message!!.contains("Invalid note reference")) { ex.message ?: "" }
    }

    @Test
    fun `soft-deleted target raises`() {
        val deleted = Note(id = "d", state = NoteState.DELETED)
        val ex = assertThrows(InvalidNavigationTargetException::class.java) {
            resolveNavigationTarget("d", lookupOf(deleted))
        }
        assert(ex.message!!.contains("deleted note")) { ex.message ?: "" }
    }

    @Test
    fun `missing root raises`() {
        val child = Note(id = "child", rootNoteId = "ghost")
        val ex = assertThrows(InvalidNavigationTargetException::class.java) {
            resolveNavigationTarget("child", lookupOf(child))
        }
        assert(ex.message!!.contains("Reference root missing")) { ex.message ?: "" }
    }

    @Test
    fun `soft-deleted root raises`() {
        val ghostRoot = Note(id = "ghost", state = NoteState.DELETED)
        val child = Note(id = "child", rootNoteId = "ghost")
        val ex = assertThrows(InvalidNavigationTargetException::class.java) {
            resolveNavigationTarget("child", lookupOf(ghostRoot, child))
        }
        assert(ex.message!!.contains("Reference root deleted")) { ex.message ?: "" }
    }

    @Test
    fun `cut-delete state counts as not live`() {
        val cut = Note(id = "cut", state = NoteState.CUT_DELETE)
        assertThrows(InvalidNavigationTargetException::class.java) {
            resolveNavigationTarget("cut", lookupOf(cut))
        }
    }
}
