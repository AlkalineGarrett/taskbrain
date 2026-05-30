package org.alkaline.taskbrain.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NavigationTargetTest {

    private fun lookupOf(vararg notes: NoteBranch): (String) -> NoteBranch? {
        val map = notes.associateBy { it.id }
        return { id -> map[id] }
    }

    @Test
    fun `top-level note returns itself as root`() {
        val root = NoteBranch(id = "root", rootId = null)
        val target = resolveNavigationTarget("root", lookupOf(root))
        assertEquals(NavigationTarget(noteId = "root", targetBranchId = "root"), target)
    }

    @Test
    fun `descendant returns parent root`() {
        val root = NoteBranch(id = "root")
        val child = NoteBranch(id = "child", rootId = "root")
        val target = resolveNavigationTarget("child", lookupOf(root, child))
        assertEquals(NavigationTarget(noteId = "root", targetBranchId = "child"), target)
    }

    @Test
    fun `deep descendant returns top-level root`() {
        val root = NoteBranch(id = "root")
        val grandchild = NoteBranch(id = "gc", rootId = "root")
        val target = resolveNavigationTarget("gc", lookupOf(root, grandchild))
        assertEquals(NavigationTarget(noteId = "root", targetBranchId = "gc"), target)
    }

    @Test
    fun `unresolvable id raises with original noteId attached`() {
        val ex = assertThrows(InvalidNavigationTargetException::class.java) {
            resolveNavigationTarget("missing", lookupOf())
        }
        assertEquals("missing", ex.branchId)
        assert(ex.message!!.contains("Invalid note reference")) { ex.message ?: "" }
    }

    @Test
    fun `soft-deleted target raises`() {
        val deleted = NoteBranch(id = "d", state = NoteState.DELETED)
        val ex = assertThrows(InvalidNavigationTargetException::class.java) {
            resolveNavigationTarget("d", lookupOf(deleted))
        }
        assert(ex.message!!.contains("deleted note")) { ex.message ?: "" }
    }

    @Test
    fun `missing root raises`() {
        val child = NoteBranch(id = "child", rootId = "ghost")
        val ex = assertThrows(InvalidNavigationTargetException::class.java) {
            resolveNavigationTarget("child", lookupOf(child))
        }
        assert(ex.message!!.contains("Reference root missing")) { ex.message ?: "" }
    }

    @Test
    fun `soft-deleted root raises`() {
        val ghostRoot = NoteBranch(id = "ghost", state = NoteState.DELETED)
        val child = NoteBranch(id = "child", rootId = "ghost")
        val ex = assertThrows(InvalidNavigationTargetException::class.java) {
            resolveNavigationTarget("child", lookupOf(ghostRoot, child))
        }
        assert(ex.message!!.contains("Reference root deleted")) { ex.message ?: "" }
    }

    @Test
    fun `cut-delete state counts as not live`() {
        val cut = NoteBranch(id = "cut", state = NoteState.CUT_DELETE)
        assertThrows(InvalidNavigationTargetException::class.java) {
            resolveNavigationTarget("cut", lookupOf(cut))
        }
    }
}
