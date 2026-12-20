package org.alkaline.taskbrain.ui.currentnote

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.alkaline.taskbrain.data.NoteBranch
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.data.toNote
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * Regression: an older client persisted "Unknown property 'start'" for `{.start: …}` to the (since
 * removed) Firestore directive-results store, and every client served it. Loading a note now
 * evaluates its task attributes locally, without error.
 */
class TaskAttributeDirectiveLoadTest {
    private val source = """{.start: parse_datetime("2099-01-01 09:00")}"""
    private val note = NoteBranch(id = "note_1", userId = "u", selfLine = "Band visuals").toNote()
    private lateinit var manager: NoteDirectiveManager

    @Before fun setUp() {
        mockkObject(NoteStore)
        every { NoteStore.notes } returns MutableStateFlow(listOf(note))
        every { NoteStore.getNote(any()) } returns note
        coEvery { NoteStore.ensureLoaded() } returns Unit
        manager = NoteDirectiveManager(
            scope = CoroutineScope(Dispatchers.Unconfined),
            repository = mockk(relaxed = true),
            noteOperationsProvider = { null },
            getCurrentNoteId = { "note_1" },
        )
    }

    @After fun tearDown() = unmockkObject(NoteStore)

    @Test fun `task attributes load without error`() = runBlocking {
        val content = "Band visuals\n☐ Future task $source"
        manager.loadDirectiveResults(content, "note_1")
        val result = manager.computeDirectiveResults(content, "note_1").values.single()
        assertNull(result.error)
    }
}
