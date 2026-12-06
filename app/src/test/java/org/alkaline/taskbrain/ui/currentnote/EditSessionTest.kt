package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.NoteLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shared session core the MAIN editor uses directly. The
 * inline-session tests exercise the same base via `InlineEditSession`; these pin
 * the base contract plus the shared `reloadFrom` external-reload body. Mirrors
 * web's `EditSession.test.ts` (minus the tab-switch-cache snapshot/adopt cases,
 * which are web-only — Android's tab cache doesn't carry editor baselines).
 */
class EditSessionTest {

    private fun buildSession(noteId: String = "n1"): EditSession {
        val editorState = EditorState()
        editorState.initFromNoteLines(
            listOf(
                NoteLine("root", "n1", parentBranchId = null),
                NoteLine("first", "c1", parentBranchId = "n1"),
                NoteLine("second", "c2", parentBranchId = "n1"),
            ),
            preserveCursor = false,
        )
        return EditSession(noteId, editorState, EditorController(editorState))
    }

    @Test
    fun `fresh load is not dirty, text edit makes it dirty, markSaved clears it`() {
        val session = buildSession()
        assertFalse(session.isDirty)

        val secondId = session.editorState.lines[2].effectiveId
        session.controller.updateLineContent(secondId, "second-edited", "second-edited".length)
        assertEquals("root\nfirst\nsecond-edited", session.text)
        assertTrue(session.isDirty)

        session.markSaved()
        assertFalse(session.isDirty)
    }

    @Test
    fun `structural-only edit (indent, no text change) marks it dirty`() {
        val session = buildSession()

        session.editorState.focusedLineIndex = 2
        session.controller.indent()
        assertEquals("root\nfirst\nsecond", session.text) // text unchanged
        assertTrue(session.isDirty) // parentBranchId changed
    }

    @Test
    fun `editing back to the original content flips dirty false (baseline comparison, not a flag)`() {
        val session = buildSession()
        val secondId = session.editorState.lines[2].effectiveId

        session.controller.updateLineContent(secondId, "second-edited", "second-edited".length)
        assertTrue(session.isDirty)

        // Restore the original text — an eager flag would stay dirty; the baseline
        // comparison correctly returns to clean.
        val stillSecondId = session.editorState.lines[2].effectiveId
        session.controller.updateLineContent(stillSecondId, "second", "second".length)
        assertEquals("root\nfirst\nsecond", session.text)
        assertFalse(session.isDirty)
    }

    @Test
    fun `reloadFrom re-anchors the baseline to the external state and clears dirty`() {
        val session = buildSession()
        val secondId = session.editorState.lines[2].effectiveId
        session.controller.updateLineContent(secondId, "local-edit", "local-edit".length)
        assertTrue(session.isDirty)

        // A remote change replaced 'second' with 'remote-second'. reloadFrom re-inits
        // the editor from the authoritative lines and re-anchors the baseline, so the
        // session is no longer dirty (the local edit is superseded).
        session.reloadFrom(
            listOf(
                NoteLine("root", "n1", parentBranchId = null),
                NoteLine("first", "c1", parentBranchId = "n1"),
                NoteLine("remote-second", "c2", parentBranchId = "n1"),
            ),
        )
        assertEquals("root\nfirst\nremote-second", session.text)
        assertFalse(session.isDirty)
    }

    // A save captures what it persists before its await; edits made while it is in flight must
    // stay dirty (they were not saved), and history staged during the window must survive.
    @Test fun `edits made while a save is in flight stay dirty`() {
        val session = buildSession()
        val secondId = session.editorState.lines[2].effectiveId
        session.controller.updateLineContent(secondId, "saved", 5)
        val snapshot = session.beginSave()
        session.controller.updateLineContent(secondId, "typed during save", 17)
        session.markSaved(snapshot)
        assertTrue(session.isDirty)
        assertEquals("saved", session.editorState.savedAttentionTexts[secondId])
    }
}
