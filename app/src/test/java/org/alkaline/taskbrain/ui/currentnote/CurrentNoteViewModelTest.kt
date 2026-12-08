package org.alkaline.taskbrain.ui.currentnote

import android.app.Application
import android.content.SharedPreferences
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.ViewModelStore
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import io.mockk.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.alkaline.taskbrain.data.NoteStore
import org.junit.*
import org.junit.Assert.*

@OptIn(ExperimentalCoroutinesApi::class)
class CurrentNoteViewModelTest {
    @get:Rule val instantExecutor = InstantTaskExecutorRule()
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    private val prefs = FakeSharedPreferences()
    private val auth = mockk<FirebaseAuth>()
    private val firestore = mockk<FirebaseFirestore>()
    private val needsFix = MutableStateFlow(emptySet<String>())

    @Before fun setUp() {
        Dispatchers.setMain(dispatcher)
        mockkObject(NoteStore)
        every { NoteStore.start(any(), any()) } just Runs
        every { NoteStore.setPersistCallback(any()) } just Runs
        every { NoteStore.notesNeedingFix } returns needsFix
        every { NoteStore.changedNoteIds } returns MutableSharedFlow()
        prefs.edit().putString("last_uid", "account").putString("last_viewed_note_id:account", "saved-note").apply()
        every { auth.currentUser } returns null
    }

    @After fun tearDown() {
        store.clear()
        unmockkObject(NoteStore)
        Dispatchers.resetMain()
    }

    private val repository = mockk<org.alkaline.taskbrain.data.NoteRepository>(relaxed = true)
    private val stats = mockk<org.alkaline.taskbrain.data.NoteStatsRepository>(relaxed = true)

    private fun viewModel(): CurrentNoteViewModel {
        val vm = CurrentNoteViewModel(
            application = mockk<Application>(), repository = repository,
            statsRepository = stats, alarmRepository = mockk(),
            alarmScheduler = mockk(), alarmStateManager = mockk(),
            sharedPreferences = prefs, agent = mockk(),
            directiveResultRepository = mockk(relaxed = true),
            noteOperationsProvider = { null }, recurringAlarmRepository = mockk(),
            templateManager = mockk(), auth = auth, firestore = firestore,
        )
        store.put("test", vm)
        return vm
    }

    @Test fun `restores identity before collecting repair status without Firebase initialization`() {
        val vm = viewModel()
        assertEquals("saved-note", vm.getCurrentNoteId())
        assertEquals(CurrentNote("saved-note", resolvedByViewModel = true), vm.currentNote.value)
        needsFix.value = setOf("saved-note")
        dispatcher.scheduler.runCurrent()
        assertEquals(true, vm.noteNeedsFix.value)
        needsFix.value = setOf("another-note")
        dispatcher.scheduler.runCurrent()
        assertEquals(false, vm.noteNeedsFix.value)
        verify(exactly = 0) { NoteStore.start(any(), any()) }
    }

    @Test fun `creation focus is consumed only by the matching note and only once`() {
        val vm = viewModel()
        vm.markCreatedForFocus("new")
        assertFalse(vm.consumeCreatedFocus("other"))
        assertTrue(vm.consumeCreatedFocus("new"))
        assertFalse(vm.consumeCreatedFocus("new"))
    }

    private fun denyLoadOf(noteId: String) {
        every { NoteStore.isLoaded() } returns true
        coEvery { NoteStore.ensureLoaded() } just Runs
        every { NoteStore.getNote(any()) } returns null
        // Any other note this test happens to open (e.g. the fallback's fresh note) fails plainly.
        coEvery { repository.loadNote(any()) } returns Result.failure(IllegalStateException("not loaded in this test"))
        coEvery { repository.loadNote(noteId) } returns Result.failure(
            com.google.firebase.firestore.FirebaseFirestoreException("denied", com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED))
        coEvery { repository.createNote() } returns Result.success("fresh-note")
    }

    // A denied read of the note the screen asked for must not switch to another note: the screen
    // keeps asking for its note, and the two alternated forever (80,000 denied reads in one test).
    @Test fun `a denied load of an explicitly requested note is an error, not a switch to a new note`() {
        denyLoadOf("wanted")
        val vm = viewModel()
        vm.loadContent("wanted")
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals("wanted", vm.getCurrentNoteId())
        assertTrue(vm.loadStatus.value is LoadStatus.Error)
        coVerify(exactly = 0) { repository.createNote() }
    }

    private fun note(id: String, createdSec: Long) = org.alkaline.taskbrain.data.Note(
        id = id, userId = "account", parentId = null, rootId = null, path = "", text = id, lines = null, state = null,
        showCompleted = true, tags = emptyList(), onceCache = emptyMap(),
        createdAt = com.google.firebase.Timestamp(createdSec, 0), updatedAt = null, deletionBatchId = null)

    // An unreadable remembered note falls back to the account's most recently viewed existing
    // note, not a new empty one.
    @Test fun `a denied remembered note falls back to the most recently viewed existing note`() {
        denyLoadOf("saved-note")
        every { NoteStore.notes } returns MutableStateFlow(listOf(note("older", 1), note("viewed", 2), note("newest", 3)))
        coEvery { stats.loadAllNoteStats() } returns Result.success(mapOf(
            "viewed" to org.alkaline.taskbrain.data.NoteStats(lastAccessedAt = com.google.firebase.Timestamp(100, 0))))
        val vm = viewModel()
        vm.loadContent(null)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals("viewed", vm.getCurrentNoteId())
        coVerify(exactly = 0) { repository.createNote() }
    }

    @Test fun `a new note is created only when the account has none`() {
        denyLoadOf("saved-note")
        every { NoteStore.notes } returns MutableStateFlow(emptyList())
        coEvery { stats.loadAllNoteStats() } returns Result.success(emptyMap())
        val vm = viewModel()
        vm.loadContent(null)
        dispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 1) { repository.createNote() }
        assertEquals("fresh-note", vm.getCurrentNoteId())
    }

    @Test fun `the old device-wide value moves only to the account that wrote it`() {
        prefs.edit().clear().putString("last_uid", "first-account").putString("last_viewed_note_id", "old-note").apply()
        every { auth.currentUser } returns mockk { every { uid } returns "second-account" }
        val vm = viewModel()
        assertEquals("", vm.getCurrentNoteId())
        assertNull(prefs.getString("last_viewed_note_id", null))
        assertEquals("old-note", prefs.getString("last_viewed_note_id:first-account", null))
    }

    // The remembered note is per account: another account signing in on this device must not
    // open (and be denied) the previous account's note.
    @Test fun `an account never picks up another account's remembered note`() {
        prefs.edit().putString("last_uid", "first-account").putString("last_viewed_note_id:first-account", "saved-note").apply()
        every { auth.currentUser } returns mockk { every { uid } returns "second-account" }
        val vm = viewModel()
        assertNotEquals("saved-note", vm.getCurrentNoteId())
    }

    // A cold-start load of every note can take well over 5s on a real phone (~11s measured on the
    // developer's device). The fallback must wait for it, not report a load error.
    @Test fun `the fallback waits for a slow first load instead of reporting an error`() {
        denyLoadOf("saved-note")
        coEvery { NoteStore.ensureLoaded() } coAnswers { kotlinx.coroutines.delay(12_000) }
        every { NoteStore.notes } returns MutableStateFlow(listOf(note("existing", 1)))
        coEvery { stats.loadAllNoteStats() } returns Result.success(emptyMap())
        val vm = viewModel()
        vm.loadContent(null)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals("existing", vm.getCurrentNoteId())
        coVerify(exactly = 0) { repository.createNote() }
    }
}
