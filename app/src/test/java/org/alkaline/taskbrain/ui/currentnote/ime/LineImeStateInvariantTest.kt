package org.alkaline.taskbrain.ui.currentnote.ime

import org.alkaline.taskbrain.isAllocatedBranchId
import org.alkaline.taskbrain.data.LinePrefixes
import org.alkaline.taskbrain.ui.currentnote.EditorController
import org.alkaline.taskbrain.ui.currentnote.EditorState
import org.alkaline.taskbrain.ui.currentnote.LineState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pin: the IME-buffer-vs-controller divergence bug class.
 *
 * The phantom-lines bug investigated 2026-05-07 had this shape: after
 * [LineImeState.commitText] inserts `"\n"`, the controller splits the
 * line — but the IME's [EditingBuffer] still holds `"...prefix\n"`.
 * Each subsequent `commitText("X")` extends the buffer to
 * `"...prefix\nX"`, syncs it to the controller via
 * [EditorController.updateLineContent], and the `\n` triggers ANOTHER
 * split. One phantom line per character.
 *
 * These tests pin the invariant the architectural refactor must
 * uphold: **after any LineImeState IME operation finishes, the
 * buffer's text equals the controller's line content for that
 * lineIndex**.
 *
 * Currently failing tests are marked with the stage that fixes them.
 *
 * Bug cited: 2026-05-07 production save silently dropped descendants
 * with `sentinel origins={typed=2, split=23}`.
 */
class LineImeStateInvariantTest {

    private fun setup(initialText: String, lineIndex: Int = 0): Triple<EditorState, EditorController, LineImeState> {
        val state = EditorState()
        state.initFromNoteLines(
            listOf(initialText to listOf("PARENT_REAL")),
            preserveCursor = false,
        )
        val controller = EditorController(state)
        val lineId = state.lines[lineIndex].tempId
        val ime = LineImeState(lineId, controller)
        ime.syncFromController()
        return Triple(state, controller, ime)
    }

    /**
     * Stage 2 contract: after a structural mutation, the LineImeState
     * stays bound to the LineState it was created for. In the unit
     * test, "the LineImeState we created" is bound to line 0's
     * tempId. After commitText("\n"), the controller splits into
     * [line 0 = "hello world", line 1 = ""]; line 0 still has the
     * same tempId. Subsequent typing on this LineImeState extends
     * line 0, not line 1. (In real Compose, the OS InputConnection
     * follows the focus transition to a new LineImeState bound to
     * line 1 — but that's a Compose-level concern; this test pins
     * the per-LineImeState contract.)
     */
    /**
     * System-keyboard paste (as opposed to TaskBrain's own paste button) delivers
     * the clipboard text straight to [LineImeState.commitText], bypassing
     * ClipboardParser. Pasting a copied checkbox line onto a checkbox line must NOT
     * drop a second, non-functional glyph into content — commitText must route a
     * glyph-prefixed commit through the structured paste path.
     */
    @Test
    fun `system paste of a checkbox line onto a checkbox line does not duplicate the glyph`() {
        val (state, controller, ime) = setup("☐ task", 0)
        // Cursor at end of content ("☐ task|").
        controller.setCursorByLineId(state.lines[0].tempId, 4)
        ime.syncFromController()

        ime.commitText("☐ task2", 1)

        assertEquals(listOf("☐ task", "☐ task2"), state.lines.map { it.text })
        assertNoGlyphInContent(state)
    }

    @Test
    fun `system paste of a spaced checkbox onto an empty checkbox line does not duplicate the glyph`() {
        val (state, controller, ime) = setup("☐ ", 0)
        controller.setCursorByLineId(state.lines[0].tempId, 0) // content empty, cursor at end
        ime.syncFromController()

        ime.commitText("   ☐ hello", 1)

        assertEquals(listOf("☐ hello"), state.lines.map { it.text })
        assertNoGlyphInContent(state)
    }

    private fun assertNoGlyphInContent(state: EditorState) {
        for (line in state.lines) {
            val content = line.text.drop(LineState.extractPrefix(line.text).length)
            assertFalse(
                "checkbox glyph leaked into content: '${line.text}'",
                LinePrefixes.CHECKBOX_PREFIXES.any { content.contains(it.trimEnd()) },
            )
        }
    }

    @Test
    fun `LineImeState stays bound to its line across a split`() {
        val (state, _, ime) = setup("hello world", 0)
        ime.commitText("\n", 1)
        ime.commitText("X", 1)
        ime.commitText("Y", 1)
        ime.commitText("Z", 1)

        assertEquals(2, state.lines.size)
        assertEquals("hello worldXYZ", state.lines[0].text)
        assertEquals("", state.lines[1].text)
    }

    /**
     * Stage 1 invariant: after every IME call returns, the buffer's
     * text must equal what the controller has for [lineIndex]. If the
     * controller split the line, the buffer should now hold only the
     * before-newline portion (which is still at [lineIndex]).
     */
    @Test
    fun `buffer text equals controller line content after commitText newline`() {
        val (_, controller, ime) = setup("abc", 0)
        ime.commitText("\n", 1)
        // After the split, controller's line 0 contains "abc" (before-newline).
        // Invariant: buffer.text should also be "abc".
        assertEquals(
            "buffer drifted from controller's line[0]",
            controller.getLineContent(0), ime.text,
        )
    }

    /**
     * Stage 1 invariant: same property for every IME call shape we use.
     */
    @Test
    fun `buffer text equals controller line content after each IME op`() {
        val (_, controller, ime) = setup("hello", 0)

        ime.commitText("X", 1)
        assertEquals(controller.getLineContent(0), ime.text)

        ime.setComposingText("yz", 1)
        assertEquals(controller.getLineContent(0), ime.text)

        ime.finishComposingText()
        assertEquals(controller.getLineContent(0), ime.text)

        ime.deleteSurroundingText(1, 0)
        assertEquals(controller.getLineContent(0), ime.text)
    }

    /**
     * Production-bug surface (Stage 1 fix target). Sending a newline
     * then 23 characters via the SAME LineImeState (because in tests
     * sendStringSync bypasses Compose focus transitions, and in
     * production the IME may race the focus transition) must not
     * cascade into 23 splits. Stage 1's buffer-resync after every
     * IME op closes this: subsequent chars don't carry the stale
     * `\n` forward, so updateLineContent just appends to the line
     * the LineImeState is connected to.
     *
     * Where the chars LAND (line 0 vs line 1) is a separate question
     * answered by Stage 2's lineId binding + Stage 4's operation
     * routing. Here we only assert "no phantom-line storm."
     */
    @Test
    fun `typing 23 chars after newline does not cascade into 23 splits`() {
        val (state, _, ime) = setup("seed line", 0)
        ime.commitText("\n", 1)
        val text = "AfterEnter1778186338914"
        for (ch in text) ime.commitText(ch.toString(), 1)

        // Exactly one split happened (the \n). Without Stage 1's
        // resync, there'd be 24 lines.
        assertEquals("expected exactly seed + 1 new line", 2, state.lines.size)
    }

    /**
     * If the buffer drifts, future syncs must not trip the
     * stamp-sentinel-on-empty guard either. Mirror the production
     * report's count of sentinel ids: must be 0 (only the new line)
     * instead of dozens.
     */
    /**
     * The save-shape view of the same fix: at most 1 sentinel id
     * (the new empty line from Enter) makes it into the tracked
     * shape, regardless of how many characters were typed. Mirrors
     * the production sentinel-storm metric (production save report
     * had `split=23` ids when only one split should have happened).
     */
    @Test
    fun `tracked save shape after newline-then-typing has at most 1 sentinel`() {
        val (state, _, ime) = setup("seed line", 0)
        ime.commitText("\n", 1)
        for (ch in "abcdef") ime.commitText(ch.toString(), 1)

        val tracked = state.toNoteLines()
        // [0] is the parent (real id forced by toNoteLines).
        // The remaining lines should hold at most one sentinel — the
        // new line from the Enter. Pre-Stage-1, this could be 7+
        // (one per character).
        assertEquals("expected 2 tracked lines", 2, tracked.size)
        // Exactly one freshly-allocated id — the single new line from Enter —
        // regardless of how many characters were typed after it.
        val newLineCount = tracked.count { isAllocatedBranchId(it.branchId) }
        assertEquals("expected exactly 1 new-line id (the new line)",
            1, newLineCount)
    }

    /**
     * Boundary case: composition that spans across a newline insertion.
     * IME may setComposingText, then commit with an embedded newline.
     * Buffer should reconcile with whichever lines the controller now
     * has.
     */
    @Test
    fun `setComposingText with newline-bearing commit reconciles`() {
        val (state, _, ime) = setup("hello", 0)
        ime.setComposingText("foo", 1)
        // Compose state has "hellofoo" — composition over "foo".
        assertTrue("buffer holds composed text", ime.text.contains("foo"))

        // Commit text containing a newline — the IME might do this on
        // autocorrect with phrase replacements.
        ime.commitText("bar\nbaz", 1)

        // After the dust settles, line 0 holds "hellobar" and a new
        // line holds "baz". Buffer for line 0 reflects line 0's text.
        assertEquals(2, state.lines.size)
        assertTrue(state.lines[0].text.endsWith("bar"))
        assertEquals("baz", state.lines[1].text)
    }

    /**
     * GBoard's Android 14+ suggestion-tap path is:
     *   beginBatchEdit
     *   finishComposingText
     *   setSelection(0, 8)         -- select the typo
     *   commitText("childish ", 1) -- replace selection with suggestion
     *   endBatchEdit
     *
     * Pre-fix, [setSelection] dropped range selections (only handled the
     * cursor-positioning case where start == end). The subsequent
     * commitText then saw composingRange=null and hasSelection=false, so
     * it inserted the suggestion at the cursor instead of replacing the
     * typo: "vhjaskdh" + "childish " => "vhjaskdhchildish ".
     */
    @Test
    fun `GBoard suggestion-tap replaces selected typo with suggestion`() {
        val (state, _, ime) = setup("vhjaskdh", 0)

        ime.beginBatchEdit()
        ime.finishComposingText()
        ime.setSelection(0, 8)
        ime.commitText("childish ", 1)
        ime.endBatchEdit()

        assertEquals(
            "expected the typo to be replaced, not appended to",
            "childish ", state.lines[0].text,
        )
    }

    /**
     * Same scenario as the GBoard suggestion-tap, but extending the assertion to
     * undo: the suggestion-tap is one user-visible action, so a single undo
     * must take the line back to the typo state. Pre-fix this routed through
     * a no-undo selection replacement, leaving nothing to undo.
     */
    @Test
    fun `undo after GBoard suggestion-tap restores the typo`() {
        val (state, controller, ime) = setup("vhjaskdh", 0)

        ime.beginBatchEdit()
        ime.finishComposingText()
        ime.setSelection(0, 8)
        ime.commitText("childish ", 1)
        ime.endBatchEdit()

        controller.undo()

        assertEquals(
            "undo should restore the pre-replacement content as a single step",
            "vhjaskdh", state.lines[0].text,
        )
    }
}
