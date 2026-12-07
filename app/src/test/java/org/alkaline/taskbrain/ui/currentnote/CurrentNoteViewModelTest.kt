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
    private val prefs = mockk<SharedPreferences>(relaxed = true)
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
        every { prefs.getString("last_viewed_note_id", null) } returns "saved-note"
        every { auth.currentUser } returns null
    }

    @After fun tearDown() {
        store.clear()
        unmockkObject(NoteStore)
        Dispatchers.resetMain()
    }

    private val repository = mockk<org.alkaline.taskbrain.data.NoteRepository>(relaxed = true)

    private fun viewModel(): CurrentNoteViewModel {
        val vm = CurrentNoteViewModel(
            application = mockk<Application>(), repository = repository,
            statsRepository = mockk(), alarmRepository = mockk(),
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

    @Test fun `authenticated startup uses injected client and persists user identity`() {
        every { auth.currentUser } returns mockk { every { uid } returns "user" }
        viewModel()
        verify(exactly = 1) { NoteStore.start(firestore, "user") }
        verify { prefs.edit().putString("last_uid", "user").apply() }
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

    // The fallback exists for the remembered last-viewed note of a previous account.
    @Test fun `a denied load of the remembered last-viewed note falls back to a new note`() {
        denyLoadOf("saved-note")
        val vm = viewModel()
        every { prefs.getString("last_viewed_note_id", null) } returnsMany listOf("saved-note", null)
        vm.loadContent(null)
        dispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 1) { repository.createNote() }
        assertEquals("fresh-note", vm.getCurrentNoteId())
    }
}
