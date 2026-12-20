package org.alkaline.taskbrain.dsl.runtime

import com.google.firebase.Timestamp
import org.alkaline.taskbrain.testutil.testNote
import org.alkaline.taskbrain.data.Note
import org.alkaline.taskbrain.data.NoteBranch
import org.alkaline.taskbrain.data.toNote
import org.alkaline.taskbrain.dsl.language.Lexer
import org.alkaline.taskbrain.dsl.language.Parser
import org.alkaline.taskbrain.dsl.runtime.values.DslValue
import org.alkaline.taskbrain.dsl.runtime.values.ListVal
import org.alkaline.taskbrain.dsl.runtime.values.NoteVal
import org.alkaline.taskbrain.dsl.runtime.values.NumberVal
import org.alkaline.taskbrain.testutil.MockNoteOperations
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.Date

/**
 * Tests for NoteBranch Mutation functionality.
 *
 * Tests cover:
 * - Variable assignment: {x: 5}
 * - Statement separation: {x: 5; y: 10; add(x, y)}
 * - Property assignment: {.path: "value"}
 * - Method calls: {.append("text")}
 * - new() function
 * - maybe_new() function
 */
class NoteMutationTest {

    private lateinit var executor: Executor
    private lateinit var mockOps: MockNoteOperations

    @Before
    fun setUp() {
        executor = Executor()
        mockOps = MockNoteOperations()
    }

    private fun execute(
        source: String,
        notes: List<Note>? = null,
        currentNote: Note? = null,
        noteOps: NoteOperations? = mockOps
    ): DslValue {
        val tokens = Lexer(source).tokenize()
        val directive = Parser(tokens, source).parseDirective()
        val env = Environment(NoteContext(
            notes = notes,
            currentNote = currentNote,
            noteOperations = noteOps
        ))
        return executor.execute(directive, env)
    }

    // region Sample notes

    private val testNote = NoteBranch(
        id = "test-note-1",
        userId = "user1",
        path = "journal/2026-01-25",
        selfLine = "Test content",
        createdAt = Timestamp(Date())
    )

    // endregion

    // region Variable assignment tests

    @Test
    fun `variable assignment returns assigned value`() {
        val result = execute("{x: 5}")

        assertTrue(result is NumberVal)
        assertEquals(5.0, (result as NumberVal).value, 0.0)
    }

    @Test
    fun `variable can be referenced after assignment`() {
        val result = execute("{x: 42; x}")

        assertTrue(result is NumberVal)
        assertEquals(42.0, (result as NumberVal).value, 0.0)
    }

    @Test
    fun `multiple variables can be defined and used`() {
        val result = execute("{x: 10; y: 20; add(x, y)}")

        assertTrue(result is NumberVal)
        assertEquals(30.0, (result as NumberVal).value, 0.0)
    }

    @Test
    fun `undefined variable throws error`() {
        try {
            execute("{undefinedVar}")
            fail("Expected ExecutionException")
        } catch (e: ExecutionException) {
            // Error message says "Unknown function or variable" when not found
            assertTrue(e.message?.contains("Unknown function or variable") == true)
        }
    }

    // endregion

    // region Statement separation tests

    @Test
    fun `semicolon separates statements`() {
        val result = execute("{1; 2; 3}")

        // Returns value of last statement
        assertTrue(result is NumberVal)
        assertEquals(3.0, (result as NumberVal).value, 0.0)
    }

    @Test
    fun `statements execute in order`() {
        val result = execute("{a: 1; a: add(a, 1); a: add(a, 1); a}")

        assertTrue(result is NumberVal)
        assertEquals(3.0, (result as NumberVal).value, 0.0)
    }

    @Test
    fun `single statement without semicolon works`() {
        val result = execute("{add(1, 2)}")

        assertTrue(result is NumberVal)
        assertEquals(3.0, (result as NumberVal).value, 0.0)
    }

    // endregion

    // region Property assignment tests

    @Test
    fun `assign path to current note`() {
        mockOps.addNote(testNote)

        execute("{.path: \"new/path\"}", currentNote = testNote.toNote())

        assertEquals(1, mockOps.updatedPaths.size)
        assertEquals(testNote.id to "new/path", mockOps.updatedPaths[0])
    }

    // Parity: web NoteMutation.test "an unchanged path or name writes nothing".
    // Mutating directives re-run once per session (no cross-session result store), so the
    // common re-run — the value is already set — must cost no query and no write.
    @Test
    fun `an unchanged path or name writes nothing`() {
        mockOps.addNote(testNote)

        execute("{.path: \"journal/2026-01-25\"}", currentNote = testNote.toNote())
        execute("{.name: \"Test content\"}", currentNote = testNote.toNote())

        assertEquals(emptyList<Pair<String, String>>(), mockOps.updatedPaths)
        assertEquals(emptyList<Pair<String, String>>(), mockOps.updatedContents)
    }

    @Test
    fun `assign name to current note`() {
        mockOps.addNote(testNote)

        execute("{.name: \"New Title\"}", currentNote = testNote.toNote())

        assertEquals(1, mockOps.updatedContents.size)
        assertEquals(testNote.id, mockOps.updatedContents[0].first)
        assertEquals("New Title", mockOps.updatedContents[0].second)
    }

    @Test
    fun `assign name preserves rest of content`() {
        val noteWithMultipleLines = testNote.copy(selfLine = "Old Title\nLine 2\nLine 3")
        mockOps.addNote(noteWithMultipleLines)

        execute("{.name: \"New Title\"}", currentNote = noteWithMultipleLines.toNote())

        assertEquals(1, mockOps.updatedContents.size)
        assertEquals("New Title\nLine 2\nLine 3", mockOps.updatedContents[0].second)
    }

    @Test
    fun `cannot assign to read-only property`() {
        mockOps.addNote(testNote)

        try {
            execute("{.id: \"new-id\"}", currentNote = testNote.toNote())
            fail("Expected ExecutionException")
        } catch (e: ExecutionException) {
            assertTrue(e.message?.contains("read-only") == true)
        }
    }

    @Test
    fun `property assignment without note operations throws error`() {
        try {
            execute("{.path: \"new/path\"}", currentNote = testNote.toNote(), noteOps = null)
            fail("Expected ExecutionException")
        } catch (e: ExecutionException) {
            assertTrue(e.message?.contains("note operations not available") == true)
        }
    }

    // endregion

    // region Method call tests

    @Test
    fun `append method adds text to note`() {
        mockOps.addNote(testNote)

        val result = execute("{.append(\"New line\")}", currentNote = testNote.toNote())

        assertTrue(result is NoteVal)
        assertEquals(1, mockOps.appendedTexts.size)
        assertEquals(testNote.id to "New line", mockOps.appendedTexts[0])
    }

    @Test
    fun `append returns updated note for chaining`() {
        mockOps.addNote(testNote)

        val result = execute("{.append(\"Line 1\"); .append(\"Line 2\")}", currentNote = testNote.toNote())

        assertTrue(result is NoteVal)
        assertEquals(2, mockOps.appendedTexts.size)
    }

    @Test
    fun `append with variable text`() {
        mockOps.addNote(testNote)

        execute("{msg: \"Hello\"; .append(msg)}", currentNote = testNote.toNote())

        assertEquals(1, mockOps.appendedTexts.size)
        assertEquals("Hello", mockOps.appendedTexts[0].second)
    }

    @Test
    fun `append to the live-editor current note does NOT persist via ops`() {
        // When the current note is open in a live editor (liveEditorForCurrentNote),
        // the editor owns the save. DSL append must NOT also persist it — that
        // duplicated/reordered the appended line and blocked the main thread on a
        // Firestore commit (ANR). The mutation is still registered (returned note
        // carries the appended text) so the editor can apply + save it.
        mockOps.addNote(testNote)
        val tokens = Lexer("{.append(\"New line\")}").tokenize()
        val directive = Parser(tokens, "{.append(\"New line\")}").parseDirective()
        val env = Environment(
            NoteContext(
                currentNote = testNote.toNote(),
                noteOperations = mockOps,
                liveEditorForCurrentNote = true,
            ),
        )

        val result = executor.execute(directive, env)

        assertEquals("ops must not be called for the live-editor current note", 0, mockOps.appendedTexts.size)
        assertTrue(result is NoteVal)
        assertTrue((result as NoteVal).note.text.contains("New line"))
    }

    @Test
    fun `append without note operations throws error`() {
        try {
            execute("{.append(\"text\")}", currentNote = testNote.toNote(), noteOps = null)
            fail("Expected ExecutionException")
        } catch (e: ExecutionException) {
            assertTrue(e.message?.contains("note operations not available") == true)
        }
    }

    @Test
    fun `unknown method throws error`() {
        mockOps.addNote(testNote)

        try {
            execute("{.unknownMethod()}", currentNote = testNote.toNote())
            fail("Expected ExecutionException")
        } catch (e: ExecutionException) {
            assertTrue(e.message?.contains("Unknown method") == true)
        }
    }

    // endregion

    // region new() function tests

    @Test
    fun `new creates note at path`() {
        val result = execute("{new(path: \"test/path\", content: \"Hello\")}")

        assertTrue(result is NoteVal)
        assertEquals(1, mockOps.createdNotes.size)
        assertEquals("test/path", mockOps.createdNotes[0].path)
        assertEquals("Hello", mockOps.createdNotes[0].selfLine)
    }

    @Test
    fun `new with empty content`() {
        val result = execute("{new(path: \"test/path\")}")

        assertTrue(result is NoteVal)
        assertEquals(1, mockOps.createdNotes.size)
        assertEquals("", mockOps.createdNotes[0].selfLine)
    }

    @Test
    fun `new throws error when path exists`() {
        mockOps.addNote(NoteBranch(id = "existing", path = "test/path", selfLine = ""))

        try {
            execute("{new(path: \"test/path\")}")
            fail("Expected ExecutionException")
        } catch (e: ExecutionException) {
            assertTrue(e.message?.contains("already exists") == true)
        }
    }

    @Test
    fun `new without a path creates a note deduping on the first line`() {
        val result = execute("{new(content: \"2026-08-13\")}")

        assertTrue(result is NoteVal)
        assertEquals(1, mockOps.createdNotes.size)
        assertEquals("2026-08-13", mockOps.createdNotes[0].selfLine)
        assertTrue(mockOps.createdNotes[0].path.isNullOrEmpty())
    }

    @Test
    fun `new without a path throws when a note with the same first line exists`() {
        val existing = NoteBranch(id = "existing", userId = "user1", selfLine = "2026-08-13").toNote()
        val holder = NoteBranch(id = "holder", userId = "user1", selfLine = "holder").toNote()
        try {
            execute("{new(content: \"2026-08-13\")}", notes = listOf(existing), currentNote = holder)
            fail("Expected ExecutionException")
        } catch (e: ExecutionException) {
            assertTrue(e.message?.contains("already exists") == true)
        }
        assertEquals(0, mockOps.createdNotes.size)
    }

    @Test
    fun `new without note operations throws error`() {
        try {
            execute("{new(path: \"test/path\")}", noteOps = null)
            fail("Expected ExecutionException")
        } catch (e: ExecutionException) {
            assertTrue(e.message?.contains("requires note operations") == true)
        }
    }

    // endregion

    // region maybe_new() function tests

    @Test
    fun `maybe_new returns existing note`() {
        val existingNote = NoteBranch(id = "existing", userId = "user1", path = "test/path", selfLine = "Existing content")
        mockOps.addNote(existingNote)

        val result = execute("{maybe_new(path: \"test/path\", maybe_content: \"New content\")}")

        assertTrue(result is NoteVal)
        assertEquals("existing", (result as NoteVal).note.id)
        assertEquals(0, mockOps.createdNotes.size)  // Should not create
    }

    @Test
    fun `maybe_new creates note when not exists`() {
        val result = execute("{maybe_new(path: \"test/path\", maybe_content: \"New content\")}")

        assertTrue(result is NoteVal)
        assertEquals(1, mockOps.createdNotes.size)
        assertEquals("test/path", mockOps.createdNotes[0].path)
        assertEquals("New content", mockOps.createdNotes[0].selfLine)
    }

    @Test
    fun `maybe_new without maybe_content creates empty note`() {
        val result = execute("{maybe_new(path: \"test/path\")}")

        assertTrue(result is NoteVal)
        assertEquals(1, mockOps.createdNotes.size)
        assertEquals("", mockOps.createdNotes[0].selfLine)
    }

    @Test
    fun `maybe_new without a path creates a note when no first line matches`() {
        val result = execute("{maybe_new(maybe_content: \"2026-08-13\")}")

        assertTrue(result is NoteVal)
        assertEquals(1, mockOps.createdNotes.size)
        assertEquals("2026-08-13", mockOps.createdNotes[0].selfLine)
        assertTrue(mockOps.createdNotes[0].path.isNullOrEmpty())
    }

    @Test
    fun `maybe_new without a path returns the existing note when a first line matches`() {
        val existing = NoteBranch(id = "existing", userId = "user1", selfLine = "2026-08-13").toNote()
        val holder = NoteBranch(id = "holder", userId = "user1", selfLine = "holder").toNote()

        val result = execute("{maybe_new(maybe_content: \"2026-08-13\")}", notes = listOf(existing), currentNote = holder)

        assertTrue(result is NoteVal)
        assertEquals("existing", (result as NoteVal).note.id)
        assertEquals(0, mockOps.createdNotes.size)  // no create
    }

    @Test
    fun `maybe_new without a path is a no-op when the current note is the first-line match`() {
        // A button sitting on today's note must not create a duplicate of the note
        // it lives on — the current note counts toward dedup.
        val current = NoteBranch(id = "current", userId = "user1", selfLine = "2026-08-13").toNote()

        val result = execute("{maybe_new(maybe_content: \"2026-08-13\")}", notes = listOf(current), currentNote = current)

        assertTrue(result is NoteVal)
        assertEquals("current", (result as NoteVal).note.id)
        assertEquals(0, mockOps.createdNotes.size)  // no create
    }

    @Test
    fun `maybe_new is idempotent`() {
        execute("{maybe_new(path: \"test/path\", maybe_content: \"First call\")}")
        execute("{maybe_new(path: \"test/path\", maybe_content: \"Second call\")}")

        assertEquals(1, mockOps.createdNotes.size)
        assertEquals("First call", mockOps.createdNotes[0].selfLine)
    }

    // endregion

    // region Combined functionality tests

    @Test
    fun `complex workflow with variables and mutations`() {
        mockOps.addNote(testNote)

        // Use a simpler workflow that doesn't depend on string() function
        val result = execute(
            "{msg: \"Test message\"; .append(msg)}",
            currentNote = testNote.toNote()
        )

        assertTrue(result is NoteVal)
        assertEquals(1, mockOps.appendedTexts.size)
        assertEquals("Test message", mockOps.appendedTexts[0].second)
    }

    @Test
    fun `find notes and access properties`() {
        val notes = listOf(
            testNote(id = "n1", userId = "u1", path = "2026-01-25", text = "Journal 1"),
            testNote(id = "n2", userId = "u1", path = "2026-01-26", text = "Journal 2")
        )

        val result = execute(
            "{find(path: \"2026-01-25\")}",
            notes = notes
        )

        assertTrue(result is ListVal)
        assertEquals(1, (result as ListVal).size)
    }

    // endregion
}
