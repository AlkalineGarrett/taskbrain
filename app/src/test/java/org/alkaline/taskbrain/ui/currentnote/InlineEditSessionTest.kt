package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.toNote
import org.alkaline.taskbrain.ui.currentnote.util.LinePrefixes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InlineEditSessionTest {

    private fun createSession(noteId: String = "note1", content: String = "Line 1\nLine 2"): InlineEditSession {
        val editorState = EditorState()
        editorState.initFromText(content)
        val controller = EditorController(editorState)
        return InlineEditSession(
            noteId = noteId,
            savedBaseline = content,
            editorState = editorState,
            controller = controller
        )
    }

    // --- isDirty ---

    @Test
    fun `new session is not dirty`() {
        val session = createSession()
        assertFalse(session.isDirty)
    }

    @Test
    fun `session is dirty after modifying editor content`() {
        val session = createSession(content = "Original")
        session.controller.updateLineContent(session.controller.state.lines[0].effectiveId, "Modified", 8)
        assertTrue(session.isDirty)
    }

    @Test
    fun `structural indent with no text change marks the session dirty`() {
        // Root with two top-level siblings (depth-1 = indent 0, so no tabs).
        val editorState = EditorState()
        editorState.initFromNoteLines(
            listOf(
                NoteLine("root", "n1", parentBranchId = null),
                NoteLine("first", "c1", parentBranchId = "n1"),
                NoteLine("second", "c2", parentBranchId = "n1"),
            ),
            preserveCursor = false,
        )
        val controller = EditorController(editorState)
        val session = InlineEditSession(
            noteId = "n1",
            savedBaseline = editorState.text,
            editorState = editorState,
            controller = controller,
        )
        assertFalse(session.isDirty)

        // Indent c2 under c1 — the flip makes this change parentBranchId only,
        // leaving the text identical.
        editorState.focusedLineIndex = 2
        controller.indent()
        assertEquals("root\nfirst\nsecond", editorState.text) // text unchanged

        // The structure changed, so the session MUST be dirty. If isDirty only
        // compared text it would stay false — the edit would be undoable but
        // never saved (silent data loss on note-switch).
        assertTrue(
            "structural reparent must mark the embedded session dirty",
            session.isDirty,
        )
    }

    @Test
    fun `session is not dirty when editor content matches original`() {
        val session = createSession(content = "Hello")
        session.controller.updateLineContent(session.controller.state.lines[0].effectiveId, "Changed", 7)
        assertTrue(session.isDirty)
        // Restore original
        session.controller.updateLineContent(session.controller.state.lines[0].effectiveId, "Hello", 5)
        assertFalse(session.isDirty)
    }

    // --- markSaved ---

    @Test
    fun `markSaved resets dirty state`() {
        val session = createSession(content = "Original")
        session.controller.updateLineContent(session.controller.state.lines[0].effectiveId, "Edited", 6)
        assertTrue(session.isDirty)

        session.markSaved()
        assertFalse(session.isDirty)
    }

    @Test
    fun `markSaved updates savedBaseline to current text`() {
        val session = createSession(content = "Before")
        session.controller.updateLineContent(session.controller.state.lines[0].effectiveId, "After", 5)
        session.markSaved()

        assertEquals("After", session.savedBaseline)
    }

    @Test
    fun `editing after markSaved makes session dirty again`() {
        val session = createSession(content = "V1")
        session.controller.updateLineContent(session.controller.state.lines[0].effectiveId, "V2", 2)
        session.markSaved()
        assertFalse(session.isDirty)

        session.controller.updateLineContent(session.controller.state.lines[0].effectiveId, "V3", 2)
        assertTrue(session.isDirty)
    }

    // --- text ---

    @Test
    fun `text reflects editor state`() {
        val session = createSession(content = "Line 1\nLine 2")
        assertEquals("Line 1\nLine 2", session.text)
    }

    @Test
    fun `text updates after edit`() {
        val session = createSession(content = "Hello")
        session.controller.updateLineContent(session.controller.state.lines[0].effectiveId, "World", 5)
        assertEquals("World", session.text)
    }

    // --- Directive expand/collapse ---

    @Test
    fun `no directive expanded initially`() {
        val session = createSession()
        assertNull(session.expandedDirectiveKey)
        assertNull(session.expandedDirectiveSourceText)
    }

    @Test
    fun `toggleDirectiveExpanded expands directive`() {
        val session = createSession()
        session.toggleDirectiveExpanded("0:5", "[find()]")
        assertEquals("0:5", session.expandedDirectiveKey)
        assertEquals("[find()]", session.expandedDirectiveSourceText)
    }

    @Test
    fun `toggleDirectiveExpanded collapses already expanded directive`() {
        val session = createSession()
        session.toggleDirectiveExpanded("0:5", "[find()]")
        session.toggleDirectiveExpanded("0:5", "[find()]")
        assertNull(session.expandedDirectiveKey)
    }

    @Test
    fun `toggleDirectiveExpanded switches to different directive`() {
        val session = createSession()
        session.toggleDirectiveExpanded("0:5", "[find()]")
        session.toggleDirectiveExpanded("1:0", "[view()]")
        assertEquals("1:0", session.expandedDirectiveKey)
        assertEquals("[view()]", session.expandedDirectiveSourceText)
    }

    @Test
    fun `isDirectiveExpanded returns correct state`() {
        val session = createSession()
        assertFalse(session.isDirectiveExpanded("0:5"))
        session.toggleDirectiveExpanded("0:5", "[find()]")
        assertTrue(session.isDirectiveExpanded("0:5"))
        assertFalse(session.isDirectiveExpanded("1:0"))
    }

    @Test
    fun `collapseDirective sets isCollapsingDirective flag`() {
        val session = createSession()
        session.toggleDirectiveExpanded("0:5", "[find()]")
        session.collapseDirective()
        assertTrue(session.isCollapsingDirective)
        assertNull(session.expandedDirectiveKey)
    }

    @Test
    fun `clearCollapsingFlag resets the flag`() {
        val session = createSession()
        session.collapseDirective()
        assertTrue(session.isCollapsingDirective)
        session.clearCollapsingFlag()
        assertFalse(session.isCollapsingDirective)
    }

    // --- sortCompletedToBottom via controller ---

    @Test
    fun `sort via controller reorders checked lines and permutes branchIds`() {
        val session = createSession(
            content = "Title\n${LinePrefixes.CHECKBOX_CHECKED}done\n${LinePrefixes.CHECKBOX_UNCHECKED}todo"
        )
        session.editorState.lines[0].branchIds = listOf("title-id")
        session.editorState.lines[1].branchIds = listOf("done-id")
        session.editorState.lines[2].branchIds = listOf("todo-id")

        val changed = session.controller.sortCompletedToBottom()

        assertTrue(changed)
        assertEquals("${LinePrefixes.CHECKBOX_UNCHECKED}todo", session.editorState.lines[1].text)
        assertEquals(listOf("todo-id"), session.editorState.lines[1].branchIds)
        assertEquals("${LinePrefixes.CHECKBOX_CHECKED}done", session.editorState.lines[2].text)
        assertEquals(listOf("done-id"), session.editorState.lines[2].branchIds)
    }

    @Test
    fun `sort then text reflects sorted order`() {
        val session = createSession(
            content = "Title\n${LinePrefixes.CHECKBOX_CHECKED}done\n${LinePrefixes.CHECKBOX_UNCHECKED}todo"
        )

        session.controller.sortCompletedToBottom()

        assertEquals(
            "Title\n${LinePrefixes.CHECKBOX_UNCHECKED}todo\n${LinePrefixes.CHECKBOX_CHECKED}done",
            session.text
        )
    }

    @Test
    fun `sort makes session dirty when order changes`() {
        val original = "Title\n${LinePrefixes.CHECKBOX_CHECKED}done\n${LinePrefixes.CHECKBOX_UNCHECKED}todo"
        val session = createSession(content = original)
        assertFalse(session.isDirty)

        session.controller.sortCompletedToBottom()

        assertTrue(session.isDirty)
    }

    // --- branchId resolution for alarm creation ---

    @Test
    fun `line branchIds are accessible for alarm branchId resolution`() {
        val session = createSession(content = "Parent\n\tChild line")
        session.editorState.lines[0].branchIds = listOf("parent-id")
        session.editorState.lines[1].branchIds = listOf("child-id")

        // Simulates resolveInlineNoteId logic
        val noteIdForLine1 = session.editorState.lines[1].branchIds.firstOrNull()
        assertEquals("child-id", noteIdForLine1)
    }

    @Test
    fun `line with empty branchIds falls back to session noteId`() {
        val session = createSession(noteId = "fallback-note", content = "Line without noteId")
        assertTrue(session.editorState.lines[0].branchIds.isEmpty())

        // Simulates resolveInlineNoteId fallback
        val noteId = session.editorState.lines[0].branchIds.firstOrNull() ?: session.noteId
        assertEquals("fallback-note", noteId)
    }
}

class InlineEditStateTest {

    @Test
    fun `initially has no active session`() {
        val state = InlineEditState()
        assertFalse(state.isActive)
        assertNull(state.activeSession)
        assertNull(state.activeSession)
    }

    @Test
    fun `startSession creates active session`() {
        val state = InlineEditState()
        val session = state.startSession("note1", listOf(NoteLine("Content", "note1")))
        assertTrue(state.isActive)
        assertEquals(session, state.activeSession)
        assertEquals("note1", session.noteId)
        assertEquals("Content", session.savedBaseline)
    }

    @Test
    fun `endSession returns and clears the session`() {
        val state = InlineEditState()
        val session = state.startSession("note1", listOf(NoteLine("Content", "note1")))
        val ended = state.endSession()
        assertEquals(session, ended)
        assertFalse(state.isActive)
        assertNull(state.activeSession)
    }

    @Test
    fun `endSession returns null when no session active`() {
        val state = InlineEditState()
        assertNull(state.endSession())
    }

    @Test
    fun `isEditingNote returns true for active note`() {
        val state = InlineEditState()
        state.startSession("note1", listOf(NoteLine("Content", "note1")))
        assertTrue(state.isEditingNote("note1"))
        assertFalse(state.isEditingNote("note2"))
    }

    @Test
    fun `startSession replaces previous session`() {
        val state = InlineEditState()
        state.startSession("note1", listOf(NoteLine("First", "note1")))
        val second = state.startSession("note2", listOf(NoteLine("Second", "note2")))
        assertEquals(second, state.activeSession)
        assertTrue(state.isEditingNote("note2"))
        assertFalse(state.isEditingNote("note1"))
    }

    // --- activateExistingSession ---

    @Test
    fun `activateExistingSession registers session as active`() {
        val inlineState = InlineEditState()
        val editorState = EditorState()
        editorState.initFromText("Hello\nWorld")
        val controller = EditorController(editorState)
        val session = InlineEditSession(
            noteId = "note1",
            savedBaseline = "Hello\nWorld",
            editorState = editorState,
            controller = controller
        )

        inlineState.activateExistingSession(session)

        assertTrue(inlineState.isActive)
        assertEquals(session, inlineState.activeSession)
        assertEquals("note1", inlineState.activeSession?.noteId)
    }

    @Test
    fun `activateExistingSession reuses same EditorState`() {
        val inlineState = InlineEditState()
        val editorState = EditorState()
        editorState.initFromText("Content")
        val controller = EditorController(editorState)
        val session = InlineEditSession(
            noteId = "note1",
            savedBaseline = "Content",
            editorState = editorState,
            controller = controller
        )

        // Modify state before activation
        controller.updateLineContent(controller.state.lines[0].effectiveId, "Modified", 8)

        inlineState.activateExistingSession(session)

        // Active session should have the same (modified) state
        assertEquals("Modified", inlineState.activeSession?.editorState?.lines?.get(0)?.text)
    }

    // --- viewLineLayouts and viewGutterStates ---

    @Test
    fun `viewLineLayouts persists across session changes`() {
        val inlineState = InlineEditState()

        // Store layouts
        val layouts = listOf(
            org.alkaline.taskbrain.ui.currentnote.gestures.LineLayoutInfo(0f, 57f, null),
            org.alkaline.taskbrain.ui.currentnote.gestures.LineLayoutInfo(57f, 57f, null)
        )
        inlineState.viewLineLayouts["note1"] = layouts

        // Start and end a session — layouts should survive
        inlineState.startSession("note1", listOf(NoteLine("Content", "note1")))
        inlineState.endSession()

        assertEquals(2, inlineState.viewLineLayouts["note1"]?.size)
        assertEquals(57f, inlineState.viewLineLayouts["note1"]?.get(0)?.height)
    }

    @Test
    fun `viewGutterStates persists across session changes`() {
        val inlineState = InlineEditState()
        val gutterState = org.alkaline.taskbrain.ui.currentnote.selection.GutterSelectionState()
        inlineState.viewGutterStates["note1"] = gutterState

        inlineState.startSession("note1", listOf(NoteLine("Content", "note1")))
        inlineState.endSession()

        assertEquals(gutterState, inlineState.viewGutterStates["note1"])
    }

    // ── 581c5a1 regression: session-creation `savedBaseline` shape ──
    //
    // Regression: ensureSessionsForNotes set `savedBaseline = note.text`
    // (the parent doc's first-line-only Firestore field) instead of the full
    // joined-lines content. Every multi-line view-rendered note became
    // permanently dirty, then the next save's markSaved → mid-save reload
    // could blow away in-progress edits.
    //
    // These tests assert the invariant: a freshly-created session is NEVER
    // dirty if no user edits have happened, regardless of what the input
    // Note's `content` field happens to hold.

    @Test
    fun `ensureSessionsForNotes creates non-dirty session for multi-line note`() = kotlinx.coroutines.test.runTest {
        val inlineState = InlineEditState()
        // NoteBranch.content is the first line only (Firestore field semantics).
        // Lines are the full reconstructed tree.
        val note = org.alkaline.taskbrain.data.NoteBranch(
            id = "n1", selfLine = "Parent",
        )
        val lines = listOf(
            NoteLine("Parent", "n1"),
            NoteLine("Child 1", "c1"),
            NoteLine("Child 2", "c2"),
        )
        val loaded = note.toNote().copy(lines = lines, text = lines.joinToString("\n") { it.content })
        inlineState.ensureSessionsForNotes(listOf(note.toNote())) { _ -> loaded }
        val session = inlineState.viewSessions["n1"]!!
        assertFalse(
            "Freshly-created session must NOT be dirty (regression: " +
                "savedBaseline captured first-line-only NoteBranch.selfLine)",
            session.isDirty,
        )
        assertEquals("Parent\nChild 1\nChild 2", session.savedBaseline)
    }

    @Test
    fun `builds a hopper session over the FULL backing note, filtered to visible lines`() =
        kotlinx.coroutines.test.runTest {
            // Phase 7 Step 3 (SAFETY-CRITICAL): a synthesized (hopper) note gets an
            // EDITABLE session, but over the whole backing note; only the visible
            // lines show. So a save writes the FULL note and can NEVER soft-delete
            // the filtered-out siblings.
            val inlineState = InlineEditState()
            val fullNote = org.alkaline.taskbrain.data.NoteBranch(id = "n1", selfLine = "Tasks")
                .toNote().copy(
                    text = "Tasks\n☐ A\n☑ B\n☐ C",
                    lines = listOf(
                        NoteLine("Tasks", "n1", parentBranchId = null),
                        NoteLine("☐ A", "a", parentBranchId = "n1"),
                        NoteLine("☑ B", "b", parentBranchId = "n1"),
                        NoteLine("☐ C", "c", parentBranchId = "n1"),
                    ),
                )
            // The ViewVal's synthesized note: the SUBSET (label + unchecked A, C).
            val synth = org.alkaline.taskbrain.data.NoteBranch(id = "n1", selfLine = "Tasks")
                .toNote().copy(
                    text = "Tasks\n☐ A\n☐ C",
                    lines = listOf(
                        NoteLine("Tasks", "n1", parentBranchId = null),
                        NoteLine("☐ A", "a", parentBranchId = "n1"),
                        NoteLine("☐ C", "c", parentBranchId = "n1"),
                    ),
                    synthesized = true,
                )
            // loadNote returns the FULL backing note.
            inlineState.ensureSessionsForNotes(listOf(synth)) { _ -> fullNote }
            val session = inlineState.viewSessions["n1"]!!
            assertEquals(setOf("n1", "a", "c"), session.hopperVisibleIds)
            // The session holds ALL FOUR backing lines (not the 3-line subset)...
            assertEquals(
                listOf("n1", "a", "b", "c"),
                session.editorState.lines.map { it.branchIds.firstOrNull() },
            )
            // ...so the checked, filtered-out sibling B is STILL in the save payload.
            assertEquals(listOf("n1", "a", "b", "c"), session.getTrackedLines().map { it.branchId })
            assertFalse(session.isDirty)
        }

    @Test
    fun `hopper boundary the label is fixed so no move can demote the title`() =
        kotlinx.coroutines.test.runTest {
            val inlineState = InlineEditState()
            val fullNote = org.alkaline.taskbrain.data.NoteBranch(id = "n1", selfLine = "Tasks")
                .toNote().copy(
                    text = "Tasks\n☐ A\n☐ C",
                    lines = listOf(
                        NoteLine("Tasks", "n1", parentBranchId = null),
                        NoteLine("☐ A", "a", parentBranchId = "n1"),
                        NoteLine("☐ C", "c", parentBranchId = "n1"),
                    ),
                )
            val synth = fullNote.copy(synthesized = true)
            inlineState.ensureSessionsForNotes(listOf(synth)) { _ -> fullNote }
            val session = inlineState.viewSessions["n1"]!!
            assertTrue(session.controller.protectTopLine)

            // Move-up of the first task (index 1) is BLOCKED — it would land at
            // index 0 (above the label) and become the note's root on save.
            session.editorState.focusedLineIndex = 1
            assertFalse(session.controller.getMoveUpState().isEnabled)
            assertFalse(session.controller.moveUp())
            assertEquals("n1", session.editorState.lines[0].branchIds.firstOrNull())

            // The label (index 0) can't be moved down either.
            session.editorState.focusedLineIndex = 0
            assertFalse(session.controller.getMoveDownState().isEnabled)
            assertFalse(session.controller.moveDown())
            assertEquals("n1", session.editorState.lines[0].branchIds.firstOrNull())

            // A move between visible tasks (C up past A, below the label) is allowed.
            session.editorState.focusedLineIndex = 2
            assertTrue(session.controller.getMoveUpState().isEnabled)
        }

    @Test
    fun `ensureSessionsForNotes session not dirty even when note content disagrees with lines`() = kotlinx.coroutines.test.runTest {
        // This is the actual production scenario: a `find(...)` directive
        // returns NoteBranch objects whose `content` field is the raw parent doc
        // (first line). The session must initialize from `lines`, not from
        // `note.content`, so isDirty stays false.
        val inlineState = InlineEditState()
        val note = org.alkaline.taskbrain.data.NoteBranch(
            id = "n1", selfLine = "2026-05-24",
        )
        val lines = listOf(
            NoteLine("2026-05-24", "n1"),
            NoteLine("buy milk", "c1"),
            NoteLine("walk dog", "c2"),
            NoteLine("file taxes", "c3"),
        )
        val loaded = note.toNote().copy(lines = lines, text = lines.joinToString("\n") { it.content })
        inlineState.ensureSessionsForNotes(listOf(note.toNote())) { _ -> loaded }
        val session = inlineState.viewSessions["n1"]!!
        assertFalse(session.isDirty)
    }

    @Test
    fun `ensureSessionsForNotes session not dirty for single-line note too`() = kotlinx.coroutines.test.runTest {
        val inlineState = InlineEditState()
        val note = org.alkaline.taskbrain.data.NoteBranch(id = "n1", selfLine = "hello")
        val lines = listOf(NoteLine("hello", "n1"))
        val loaded = note.toNote().copy(lines = lines, text = "hello")
        inlineState.ensureSessionsForNotes(listOf(note.toNote())) { _ -> loaded }
        assertFalse(inlineState.viewSessions["n1"]!!.isDirty)
    }

    // ── ensureSessionsFromStore: synchronous fast path ──
    //
    // Purpose: eliminate the placeholder→editor layout shift by creating the
    // session on the FIRST composition when NoteStore already has the note's
    // full reconstructed lines. These tests pin the synchronous contract, the
    // partial-tree fall-through (null lines → skip, no session, no dirty), and
    // idempotency vs an already-created session.

    private fun noteWithId(id: String): org.alkaline.taskbrain.data.Note =
        org.alkaline.taskbrain.data.NoteBranch(id = id, selfLine = "x").toNote()

    @Test
    fun `ensureSessionsFromStore creates non-dirty session synchronously when store has lines`() {
        val inlineState = InlineEditState()
        val lines = listOf(
            NoteLine("Parent", "n1"),
            NoteLine("Child 1", "c1"),
            NoteLine("Child 2", "c2"),
        )
        val created = inlineState.ensureSessionsFromStore(listOf(noteWithId("n1"))) { note ->
            if (note.id == "n1") lines else null
        }

        assertEquals(listOf("n1"), created)
        val session = inlineState.viewSessions["n1"]!!
        assertFalse("Freshly-created sync session must NOT be dirty", session.isDirty)
        assertEquals("Parent\nChild 1\nChild 2", session.savedBaseline)
        assertEquals("Parent\nChild 1\nChild 2", session.text)
    }

    @Test
    fun `ensureSessionsFromStore skips notes whose lines are null (partial-tree fall-through)`() {
        val inlineState = InlineEditState()
        // n1 has lines available; n2 is unhydrated / healed (null) and must
        // be left for the async loadNoteAwait path.
        val created = inlineState.ensureSessionsFromStore(
            listOf(noteWithId("n1"), noteWithId("n2"))
        ) { note -> if (note.id == "n1") listOf(NoteLine("only", "n1")) else null }

        assertEquals(listOf("n1"), created)
        assertTrue(inlineState.viewSessions.containsKey("n1"))
        assertFalse("null lines must NOT synthesize a session", inlineState.viewSessions.containsKey("n2"))
    }

    @Test
    fun `ensureSessionsFromStore falls back to the note's own snapshot lines on cold start`() {
        val inlineState = InlineEditState()
        // Cold start: the store has no reconstruction yet, but the note carries
        // its own lines restored from the on-disk snapshot (via ViewVal).
        // Realistic reconstruction output: the child line's content is TAB-PREFIXED
        // (reconstruction re-prefixes tabs for the joined external form). Post-flip the
        // editor strips those tabs (depth lives in parentBranchId), so the session's
        // baseline must be the TAB-FREE editor form — otherwise isDirty would be true
        // for every multi-level note and trigger 30+ no-op saves (the 581c5a1 mode).
        val coldNote = noteWithId("n1").copy(
            lines = listOf(
                NoteLine("Parent", "n1", parentBranchId = null),
                NoteLine("\tChild", "c1", parentBranchId = "n1"),
            ),
        )
        val created = inlineState.ensureSessionsFromStore(listOf(coldNote)) { note ->
            // Simulate the real lambda: store empty (null), fall back to note.lines.
            null ?: note.lines
        }

        assertEquals(listOf("n1"), created)
        val session = inlineState.viewSessions["n1"]!!
        assertFalse("a freshly-loaded multi-level session must not be dirty", session.isDirty)
        assertEquals("Parent\nChild", session.savedBaseline)
        assertEquals("Parent\nChild", session.editorState.text) // tab-free
        assertEquals("Child under Parent", "n1", session.editorState.lines[1].parentBranchId)
    }

    @Test
    fun `ensureSessionsFromStore does not recreate an existing session`() {
        val inlineState = InlineEditState()
        val first = inlineState.ensureSessionsFromStore(listOf(noteWithId("n1"))) { _ ->
            listOf(NoteLine("v1", "n1"))
        }
        assertEquals(listOf("n1"), first)
        val original = inlineState.viewSessions["n1"]

        // A second pass (e.g. recomposition) must skip the already-created session.
        val second = inlineState.ensureSessionsFromStore(listOf(noteWithId("n1"))) { _ ->
            listOf(NoteLine("v2-should-be-ignored", "n1"))
        }
        assertTrue("Already-present session must be skipped", second.isEmpty())
        assertEquals("Existing session must be preserved untouched", original, inlineState.viewSessions["n1"])
        assertEquals("v1", inlineState.viewSessions["n1"]!!.savedBaseline)
    }
}
