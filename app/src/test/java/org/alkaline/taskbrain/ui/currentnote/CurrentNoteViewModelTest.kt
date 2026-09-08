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

    private fun viewModel(): CurrentNoteViewModel {
        val vm = CurrentNoteViewModel(
            application = mockk<Application>(), repository = mockk(relaxed = true),
            statsRepository = mockk(), alarmRepository = mockk(),
            alarmScheduler = mockk(), alarmStateManager = mockk(),
            sharedPreferences = prefs, agent = mockk(),
            directiveResultRepository = mockk(relaxed = true), lineHistoryRepository = mockk(),
            noteOperationsProvider = { null }, recurringAlarmRepository = mockk(),
            templateManager = mockk(), auth = auth, firestore = firestore,
        )
        store.put("test", vm)
        return vm
    }

    @Test fun `restores identity before collecting repair status without Firebase initialization`() {
        val vm = viewModel()
        assertEquals("saved-note", vm.getCurrentNoteId())
        assertEquals("saved-note", vm.currentNoteIdLiveData.value)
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
}
