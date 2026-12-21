package org.alkaline.taskbrain.ui.currentnote

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A large view's fill waits out touches and scrolls, then a settle period, but never stalls when idle. */
@OptIn(ExperimentalCoroutinesApi::class)
class EditorInteractionTest {
    @Test fun `idle since long ago returns at once`() = runTest {
        val interaction = EditorInteraction { testScheduler.currentTime }
        val finger = MutableStateFlow(false)
        val observer = launch { interaction.observe(finger) }
        advanceTimeBy(EditorInteraction.SETTLE_MS + 1); runCurrent()
        val start = testScheduler.currentTime
        interaction.awaitIdle()
        assertEquals(start, testScheduler.currentTime)
        observer.cancel()
    }

    @Test fun `waits while a finger is down or a scroll runs, then the settle period`() = runTest {
        val interaction = EditorInteraction { testScheduler.currentTime }
        val finger = MutableStateFlow(false)
        val observer = launch { interaction.observe(finger) }
        runCurrent()
        finger.value = true; runCurrent()
        val waiting = async { interaction.awaitIdle() }
        advanceTimeBy(5_000); runCurrent()
        assertFalse("still touching", waiting.isCompleted)
        finger.value = false; interaction.scrolling.value = true; runCurrent()  // lift into a fling
        advanceTimeBy(1_000); runCurrent()
        assertFalse("still scrolling", waiting.isCompleted)
        interaction.scrolling.value = false; runCurrent()
        advanceTimeBy(EditorInteraction.SETTLE_MS - 1); runCurrent()
        assertFalse("not settled yet", waiting.isCompleted)
        advanceTimeBy(2); runCurrent()
        assertTrue(waiting.isCompleted)
        observer.cancel()
    }
}
