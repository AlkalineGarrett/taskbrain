package org.alkaline.taskbrain.ui.currentnote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisplayedNoteIdTest {
    // The screen asks for note A while the ViewModel had redirected to B. When the ViewModel then
    // echoes the screen's own request, adopting it fed the request back into the screen, and the
    // two copies swapped every frame (a load loop of ~80,000 denied reads in one test run).
    @Test fun `the screen ignores the ViewModel echoing a note the screen requested`() {
        assertNull(adoptViewModelNote(initialNoteId = null, displayed = "B", viewModelNote = CurrentNote("A", resolvedByViewModel = false)))
    }

    @Test fun `the screen adopts a note the ViewModel resolved itself`() {
        assertEquals("B", adoptViewModelNote(initialNoteId = null, displayed = "A", viewModelNote = CurrentNote("B", resolvedByViewModel = true)))
    }

    @Test fun `with no note yet, the screen adopts whatever the ViewModel shows`() {
        assertEquals("A", adoptViewModelNote(initialNoteId = null, displayed = null, viewModelNote = CurrentNote("A", resolvedByViewModel = false)))
    }

    @Test fun `a screen opened on a specific note never adopts`() {
        assertNull(adoptViewModelNote(initialNoteId = "X", displayed = "X", viewModelNote = CurrentNote("B", resolvedByViewModel = true)))
    }
}
