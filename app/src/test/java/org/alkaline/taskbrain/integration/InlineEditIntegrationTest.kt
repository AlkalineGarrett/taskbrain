package org.alkaline.taskbrain.integration

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.alkaline.taskbrain.data.NoteRepository
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.dsl.directives.DirectiveResultRepository
import org.alkaline.taskbrain.testutil.SlowTest
import org.alkaline.taskbrain.ui.currentnote.NoteDirectiveManager
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.experimental.categories.Category

/** Exercises session lifetime across the asynchronous persistence boundary. */
@OptIn(ExperimentalCoroutinesApi::class)
@Category(SlowTest::class)
class InlineEditIntegrationTest {
    @Before
    fun setUp() = NoteStore.clear()

    @After
    fun tearDown() = NoteStore.clear()

    @Test
    fun `session remains active during save and ends before success notification`() = runTest {
        val repository = mockk<NoteRepository>()
        val saved = CompletableDeferred<Result<Unit>>()
        coEvery { repository.saveNoteFromText("viewed", "edited") } coAnswers { saved.await() }
        val manager = NoteDirectiveManager(
            scope = this,
            repository = repository,
            directiveResultRepository = mockk<DirectiveResultRepository>(),
            noteOperationsProvider = { null },
            getCurrentNoteId = { "host" },
        )
        manager.startInlineEditSession("viewed")
        var notified = false
        manager.saveInlineNoteContent("viewed", "edited", onSuccess = {
            assertFalse("Session must be closed when the caller refreshes the view", manager.isInlineEditSessionActive())
            notified = true
        })
        runCurrent()
        coVerify(exactly = 1) { repository.saveNoteFromText("viewed", "edited") }
        assertTrue(manager.isInlineEditSessionActive())
        assertFalse(notified)

        saved.complete(Result.success(Unit))
        runCurrent()
        assertTrue(notified)
        assertFalse(manager.isInlineEditSessionActive())
    }

    @Test
    fun `failed save retains the edit session and can be retried`() = runTest {
        val repository = mockk<NoteRepository>()
        val failure = IllegalStateException("write failed")
        coEvery { repository.saveNoteFromText("viewed", "edited") } returnsMany listOf(
            Result.failure(failure), Result.success(Unit),
        )
        val manager = NoteDirectiveManager(
            scope = this,
            repository = repository,
            directiveResultRepository = mockk<DirectiveResultRepository>(),
            noteOperationsProvider = { null },
            getCurrentNoteId = { "host" },
        )
        manager.startInlineEditSession("viewed")
        var reported: Throwable? = null
        var succeeded = false
        manager.saveInlineNoteContent("viewed", "edited",
            onSuccess = { succeeded = true }, onFailure = { reported = it })
        runCurrent()
        assertSame(failure, reported)
        assertFalse(succeeded)
        assertTrue("Keep the editor mounted so the user can retry", manager.isInlineEditSessionActive())

        manager.saveInlineNoteContent("viewed", "edited", onSuccess = { succeeded = true })
        runCurrent()
        assertTrue(succeeded)
        assertFalse(manager.isInlineEditSessionActive())
        coVerify(exactly = 2) { repository.saveNoteFromText("viewed", "edited") }
    }
}
