package org.alkaline.taskbrain.ui.currentnote

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.alkaline.taskbrain.data.NoteBranch
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.data.RecentTab
import org.alkaline.taskbrain.data.RecentTabsRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

/**
 * Regression test for the RecentTabsViewModel init-order crash.
 *
 * The `init` block launches a collector on `repository.cachedTabs` that calls
 * [RecentTabsViewModel.refreshDisplayTexts]. Because viewModelScope dispatches
 * on `Dispatchers.Main.immediate` and a StateFlow replays its current value the
 * instant it's collected, that collector runs *synchronously while the
 * constructor is still executing the init block*. If a cached tab is already
 * fresh (fresh displayText == stored displayText), refreshDisplayTexts takes the
 * else branch and calls `pendingDisplayTextCorrections.remove(...)`. When that
 * field was declared *after* the init block it was still null at that point, so
 * the coroutine threw an NPE.
 *
 * That NPE is thrown inside a `launch{}`, so it is NOT rethrown into the
 * constructor — it goes to the thread's uncaught-exception handler. In the real
 * app that handler is Android's, which kills the process (observed as an
 * `E/AndroidRuntime` FATAL that aborted the instrumentation suite). This test
 * reproduces that by installing a capturing uncaught-exception handler and using
 * the real [Dispatchers.Unconfined] as Main so the collector runs inline during
 * construction. Pre-fix the handler captures the NPE; post-fix it captures
 * nothing and the refreshed tabs land in [RecentTabsViewModel.tabs].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecentTabsViewModelInitOrderTest {

    @get:Rule
    val instantExecutorRule = InstantTaskExecutorRule()

    @Before
    fun setUp() {
        // Real Unconfined (not a TestDispatcher) so viewModelScope's
        // Main.immediate runs the init-block collector inline during
        // construction — the exact timing that triggers the crash.
        Dispatchers.setMain(Dispatchers.Unconfined)
        NoteStore.clear()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        NoteStore.clear()
        unmockkAll()
    }

    @Test
    fun `construction with an already-fresh cached tab does not crash the init collector`() {
        // NoteStore has the note, and the tab's displayText already matches the
        // note's first line — so refreshDisplayTexts hits the else branch that
        // touches pendingDisplayTextCorrections during construction.
        NoteStore.applyDeltaForTest(listOf(NoteBranch(id = "n1", selfLine = "Buy milk", rootId = "n1")))
        // Precondition: the note must reconstruct, or refreshDisplayTexts would
        // early-return (getNote == null) and never reach the crash path.
        assertEquals("Buy milk", NoteStore.getNote("n1")?.text)

        val freshTab = RecentTab(noteId = "n1", displayText = "Buy milk")
        val repo = mockk<RecentTabsRepository>(relaxed = true)
        val cached: StateFlow<List<RecentTab>> = MutableStateFlow(listOf(freshTab))
        every { repo.cachedTabs } returns cached

        // The init collector's NPE surfaces on the (current) thread's
        // uncaught-exception handler, not as a thrown constructor exception —
        // capture it the way Android's global handler would see it.
        val caught = AtomicReference<Throwable?>()
        val thread = Thread.currentThread()
        val previous = thread.uncaughtExceptionHandler
        thread.setUncaughtExceptionHandler { _, e -> caught.set(e) }
        val vm = try {
            RecentTabsViewModel(repo)
        } finally {
            thread.uncaughtExceptionHandler = previous
        }

        assertNull(
            "init-block collector crashed (field used before initialization): ${caught.get()}",
            caught.get(),
        )
        // Positive proof the collector actually ran and completed the refresh.
        assertEquals(listOf(freshTab), vm.tabs.value)
    }
}
