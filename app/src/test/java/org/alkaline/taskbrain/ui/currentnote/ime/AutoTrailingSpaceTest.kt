package org.alkaline.taskbrain.ui.currentnote.ime

import org.alkaline.taskbrain.ui.currentnote.EditorController
import org.alkaline.taskbrain.ui.currentnote.EditorState
import org.alkaline.taskbrain.ui.currentnote.LineState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the IME auto-inserted-trailing-space trimming (autocomplete junk space).
 *
 * On-device trace (GBoard, 2026-08-13) established the delivery shapes this relies on:
 *  - autocorrect-on-space:  `commitText("The ")`  — multi-char chunk, ends in space, no selection
 *  - suggestion-strip tap:  setSelection(typo) → `commitText("ic ")` — chunk, with selection
 *  - a user-typed space:    `commitText(" ")`     — bare single space
 *  - Enter (this keyboard): `commitText("\n")`
 *
 * Rule: an auto-space is a `commitText` whose text is >=2 chars and ends in a
 * single space; it is trimmed on Enter, on ANY save (`prepareForSave`), OR on
 * clicking away from the line (`finalizeAutoTrailingSpaceForLine`, via blur), and
 * cleared by any further edit. A bare `commitText(" ")` (real user space) is never
 * trimmed.
 */
class AutoTrailingSpaceTest {

    private fun setup(initialText: String, lineIndex: Int = 0): Triple<EditorState, EditorController, LineImeState> {
        val state = EditorState()
        state.initFromNoteLines(
            listOf(initialText to listOf("PARENT_REAL")),
            preserveCursor = false,
        )
        val controller = EditorController(state)
        val ime = LineImeState(state.lines[lineIndex].tempId, controller)
        ime.syncFromController()
        return Triple(state, controller, ime)
    }

    private fun EditorState.contentOf(i: Int) = lines[i].content
    private fun EditorState.flagOf(i: Int) = lines[i].autoInsertedTrailingSpace

    @Test
    fun `autocorrect chunk ending in space sets the flag`() {
        val (state, _, ime) = setup("")
        ime.commitText("The ", 1) // teh -> The, with the autocorrect trailing space
        assertEquals("The ", state.contentOf(0))
        assertTrue("auto-space chunk should flag the line", state.flagOf(0))
    }

    @Test
    fun `a bare user-typed space does not set the flag`() {
        val (state, _, ime) = setup("")
        ime.commitText("word", 1)
        ime.commitText(" ", 1) // user presses space bar
        assertEquals("word ", state.contentOf(0))
        assertFalse("a real user space must not be flagged", state.flagOf(0))
    }

    @Test
    fun `Enter trims a pending auto-space off the line being split`() {
        val (state, _, ime) = setup("")
        ime.commitText("The ", 1)
        ime.commitText("\n", 1) // Enter
        assertEquals("The", state.contentOf(0))
        assertEquals("", state.contentOf(1))
    }

    @Test
    fun `Enter keeps a genuine user-typed trailing space`() {
        val (state, _, ime) = setup("")
        ime.commitText("rabgdgy", 1)
        ime.commitText(" ", 1) // manual space after a nonsense word
        ime.commitText("\n", 1)
        assertEquals("rabgdgy ", state.contentOf(0))
        assertEquals("", state.contentOf(1))
    }

    @Test
    fun `typing after an auto-space clears the flag so it is not trimmed`() {
        val (state, controller, ime) = setup("")
        ime.commitText("The ", 1)
        assertTrue(state.flagOf(0))
        ime.commitText("a", 1) // keeps typing on the same line (start of next word)
        assertFalse("a subsequent edit invalidates the pending auto-space", state.flagOf(0))
        assertFalse(controller.finalizeAutoTrailingSpaces())
        assertEquals("The a", state.contentOf(0))
    }

    @Test
    fun `explicit Save finalize trims a pending auto-space`() {
        val (state, controller, ime) = setup("")
        ime.commitText("The ", 1)
        val changed = controller.finalizeAutoTrailingSpaces()
        assertTrue(changed)
        assertEquals("The", state.contentOf(0))
        assertFalse(state.flagOf(0))
    }

    @Test
    fun `prepareForSave trims a pending auto-space (bundled with sort)`() {
        // prepareForSave is the single home for save-time line transforms, applied on
        // EVERY save path to the main AND every embedded session controller. It must
        // include the auto-space finalize (the embedded-note bug this bundle prevents).
        val (state, controller, ime) = setup("")
        ime.commitText("The ", 1)
        controller.prepareForSave()
        assertEquals("The", state.contentOf(0))
        assertFalse(state.flagOf(0))
    }

    @Test
    fun `clicking away (blur) trims the pending auto-space on that line`() {
        // finalizeAutoTrailingSpaceForLine is the blur/click-away commit point, called
        // from the shared EditorLineItem when a line loses focus. New behavior (the old
        // rule left the space on navigate-away): tapping to another line commits it.
        val (state, controller, ime) = setup("")
        ime.commitText("The ", 1)
        assertTrue(state.flagOf(0))
        val changed = controller.finalizeAutoTrailingSpaceForLine(state.lines[0].tempId)
        assertTrue("blur must trim the pending auto-space", changed)
        assertEquals("The", state.contentOf(0))
        assertFalse(state.flagOf(0))
    }

    @Test
    fun `blur does not touch a genuine user-typed trailing space`() {
        val (state, controller, ime) = setup("")
        ime.commitText("word", 1)
        ime.commitText(" ", 1) // real user space — never flagged
        val changed = controller.finalizeAutoTrailingSpaceForLine(state.lines[0].tempId)
        assertFalse("no pending flag → blur is a no-op", changed)
        assertEquals("word ", state.contentOf(0))
    }

    @Test
    fun `suggestion-tap chunk delivered over a selection is flagged and trims`() {
        val (state, controller, ime) = setup("agnostci")
        // GBoard selects the typo, then commits the correction+space.
        ime.setSelection(6, 8) // select "ci"
        ime.commitText("ic ", 1)
        assertEquals("agnostic ", state.contentOf(0))
        assertTrue(state.flagOf(0))
        assertTrue(controller.finalizeAutoTrailingSpaces())
        assertEquals("agnostic", state.contentOf(0))
    }

    @Test
    fun `finishComposingText between the chunk and Save preserves the flag`() {
        val (state, controller, ime) = setup("")
        ime.commitText("screen ", 1)
        ime.finishComposingText() // IME fires this right after a suggestion tap
        assertTrue("flag must survive finishComposingText", state.flagOf(0))
        assertTrue(controller.finalizeAutoTrailingSpaces())
        assertEquals("screen", state.contentOf(0))
    }

    @Test
    fun `navigating away without Enter or Save leaves the auto-space in place`() {
        val (state, controller, ime) = setup("")
        ime.commitText("The ", 1)
        // No Enter, no finalize (scroll / click-away don't call either).
        assertEquals("The ", state.contentOf(0))
        assertTrue(state.flagOf(0))
        // Sanity: only finalize/Enter mutate content.
        assertEquals("The ", controller.getLineContent(0))
    }

    @Test
    fun `a mid-line autocomplete is not flagged`() {
        val (state, controller, ime) = setup("ab")
        controller.setCursorByLineId(state.lines[0].tempId, 1) // between a and b
        ime.syncFromController()
        ime.commitText("XY ", 1) // chunk ending in space, but lands mid-line
        assertEquals("aXY b", state.contentOf(0))
        assertFalse("space is not the line's trailing char, so no flag", state.flagOf(0))
    }

    @Test
    fun `a deletion clears a pending auto-space`() {
        val (state, _, ime) = setup("")
        ime.commitText("The ", 1)
        assertTrue(state.flagOf(0))
        ime.deleteSurroundingText(1, 0) // backspace the trailing space
        assertFalse(state.flagOf(0))
        assertEquals("The", state.contentOf(0))
    }

    // Guards LineState's default so the flag never leaks into persistence.
    @Test
    fun `flag defaults to false on a fresh line`() {
        val line = LineState("x", branchIds = listOf("B"))
        assertFalse(line.autoInsertedTrailingSpace)
    }
}
