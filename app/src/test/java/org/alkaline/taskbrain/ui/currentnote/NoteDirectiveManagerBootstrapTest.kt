package org.alkaline.taskbrain.ui.currentnote

import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import org.alkaline.taskbrain.data.Note
import org.alkaline.taskbrain.data.NoteBranch
import org.alkaline.taskbrain.data.NoteRepository
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.data.toNote
import org.alkaline.taskbrain.dsl.directives.DirectiveResult
import org.alkaline.taskbrain.dsl.directives.DirectiveResultRepository
import org.alkaline.taskbrain.dsl.runtime.values.ViewVal
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The cold-start bootstrap contract: while the note store isn't loaded (so
 * `find()`-based directives can't execute), [NoteDirectiveManager.computeDirectiveResults]
 * must serve a persisted `[view]` result primed from the on-disk snapshot — this
 * is what paints the embedded view before the ~1.4s hydrate. Without a primed
 * result, a view directive resolves to nothing (the pre-existing behavior).
 */
class NoteDirectiveManagerBootstrapTest {

    private val viewSource = "[view(find())]"
    private lateinit var manager: NoteDirectiveManager

    @Before
    fun setUp() {
        mockkObject(NoteStore)
        // Store not loaded: notes empty (so computeDirectiveResults takes the
        // notes == null branch) and no current note.
        every { NoteStore.notes } returns MutableStateFlow(emptyList<Note>())
        every { NoteStore.getNote(any()) } returns null

        manager = NoteDirectiveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = mockk(relaxed = true),
            directiveResultRepository = mockk<DirectiveResultRepository>(relaxed = true),
            noteOperationsProvider = null,
            getCurrentNoteId = { "note_1" },
        )
    }

    @After
    fun tearDown() = unmockkObject(NoteStore)

    private fun viewResult(): DirectiveResult {
        val embedded = NoteBranch(
            id = "embed_1",
            userId = "u",
            path = "inbox/task",
            selfLine = "Embedded first line",
        ).toNote()
        return DirectiveResult.success(ViewVal(listOf(embedded), listOf("Embedded rendered")))
    }

    @Test
    fun `serves a primed view result while the store is not loaded`() {
        manager.primeBootstrapResults(
            "note_1",
            mapOf(DirectiveResult.hashDirective(viewSource) to viewResult()),
        )

        val results = manager.computeDirectiveResults(viewSource, "note_1")

        val view = results[DirectiveResult.hashDirective(viewSource)]?.toValue() as? ViewVal
        assertTrue("expected the primed view to be served, got $results", view != null)
        assertEquals("Embedded first line", view!!.notes.single().text)
    }

    @Test
    fun `without a primed result a view directive resolves to nothing pre-hydrate`() {
        val results = manager.computeDirectiveResults(viewSource, "note_1")
        assertNull(results[DirectiveResult.hashDirective(viewSource)])
    }

    @Test
    fun `priming another note does not leak into this note`() {
        manager.primeBootstrapResults(
            "other_note",
            mapOf(DirectiveResult.hashDirective(viewSource) to viewResult()),
        )

        val results = manager.computeDirectiveResults(viewSource, "note_1")
        assertNull(results[DirectiveResult.hashDirective(viewSource)])
    }
}
