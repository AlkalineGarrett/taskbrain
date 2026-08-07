package org.alkaline.taskbrain

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.alkaline.taskbrain.EmulatorTestSupport.seedMultiLineNote
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickText
import org.alkaline.taskbrain.EmulatorTestSupport.waitForNoteInStore
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.ui.currentnote.util.LinePrefixes
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end hopper loop (Phase 7). Cross-platform mirror of
 * web/e2e/HopperFlow.spec.ts. Seeds a context note with three unchecked tasks
 * and a "Today" note with `[view(hopper(note(id: <ctx>)))]`. Opening Today
 * renders the hopper: only the first unchecked task shows. Tapping its checkbox
 * and saving re-derives the hopper — the checked task drops, the next rises.
 *
 * This is the RUNTIME chain the unit tests can't reach (builtin → view →
 * editable filtered session → check → full-note save → directive re-eval →
 * re-derive), and it lives in Compose so only instrumentation can drive it.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class HopperFlowTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Test
    fun hopperShowsNextUnchecked_andReDerivesAfterChecking() {
        val ts = System.currentTimeMillis()
        val taskA = "taskA-$ts"
        val taskB = "taskB-$ts"
        val taskC = "taskC-$ts"
        val un = LinePrefixes.CHECKBOX_UNCHECKED // "☐ "

        val workId = seedMultiLineNote("Work-$ts\n$un$taskA\n$un$taskB\n$un$taskC")
        composeTestRule.waitForNoteInStore(workId, timeoutMillis = 15_000)

        val todayTitle = "today-$ts"
        val todayId = seedMultiLineNote("$todayTitle\n[view(hopper(note(id: \"$workId\")))]")
        composeTestRule.waitForNoteInStore(todayId, timeoutMillis = 15_000)

        val activity = composeTestRule.activity
        val allNotesLabel = activity.getString(R.string.title_note_list)
        val saveLabel = activity.getString(R.string.action_save)
        val savedLabel = activity.getString(R.string.status_saved)

        // Open Today — the view directive renders the hopper inline.
        composeTestRule.waitAndClickText(allNotesLabel)
        composeTestRule.waitAndClickText(todayTitle)

        // The hopper shows the FIRST unchecked task only; B and C are beyond N=1
        // and hidden by the filter.
        composeTestRule.waitUntilAtLeastOneExists(hasText(taskA, substring = true), 10_000)
        assertTrue(
            "Task B should be hidden (beyond N=1)",
            composeTestRule.onAllNodesWithText(taskB, substring = true).fetchSemanticsNodes().isEmpty(),
        )

        // Tap the top task's checkbox (the only unchecked "☐ " prefix on screen).
        composeTestRule.onAllNodesWithText(un)[0].performClick()
        composeTestRule.waitForIdle()

        // Checking an embedded hopper line flips the Save button active; save it.
        composeTestRule.waitAndClickText(saveLabel)
        composeTestRule.waitUntilAtLeastOneExists(hasText(savedLabel), 10_000)

        // Re-derive: task A (now checked) drops out; task B rises.
        composeTestRule.waitUntil(timeoutMillis = 15_000) {
            composeTestRule.onAllNodesWithText(taskA, substring = true).fetchSemanticsNodes().isEmpty() &&
                composeTestRule.onAllNodesWithText(taskB, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /**
     * Same loop but the hopper targets a CHILD sub-note via `branch(id:)`: a root
     * "Work" contains a sub-note "ProjX" whose OWN children are the tasks. This
     * exercises child-branch resolution → editable SUBTREE session → check → save
     * (descendants keep the original rootId; no tree corruption) → re-derive off
     * the subtree → next rises.
     */
    @Test
    fun hopperOnChildSubNoteViaBranch_reDerivesAfterChecking() {
        val ts = System.currentTimeMillis()
        val projx = "ProjX-$ts"
        val taskA = "taskA-$ts"
        val taskB = "taskB-$ts"
        val taskC = "taskC-$ts"
        val un = LinePrefixes.CHECKBOX_UNCHECKED // "☐ "

        // ProjX is a plain sub-note label; taskA/B/C are ITS checkbox children.
        val workId = seedMultiLineNote("Work-$ts\n$projx\n\t$un$taskA\n\t$un$taskB\n\t$un$taskC")
        composeTestRule.waitForNoteInStore(workId, timeoutMillis = 15_000)

        // Resolve ProjX's real branchId from the reconstructed root note.
        var projxId: String? = null
        composeTestRule.waitUntil(timeoutMillis = 15_000) {
            projxId = NoteStore.getNote(workId)?.lines?.firstOrNull { it.content.contains(projx) }?.branchId
            projxId != null
        }
        assertNotNull("ProjX branchId should resolve", projxId)

        val todayTitle = "today-$ts"
        val todayId = seedMultiLineNote("$todayTitle\n[view(hopper(branch(id: \"$projxId\")))]")
        composeTestRule.waitForNoteInStore(todayId, timeoutMillis = 15_000)

        val activity = composeTestRule.activity
        val allNotesLabel = activity.getString(R.string.title_note_list)
        val saveLabel = activity.getString(R.string.action_save)
        val savedLabel = activity.getString(R.string.status_saved)

        composeTestRule.waitAndClickText(allNotesLabel)
        composeTestRule.waitAndClickText(todayTitle)

        // The hopper shows the sub-note label + its FIRST unchecked task only.
        composeTestRule.waitUntilAtLeastOneExists(hasText(taskA, substring = true), 10_000)
        assertTrue(
            "Task B should be hidden (beyond N=1)",
            composeTestRule.onAllNodesWithText(taskB, substring = true).fetchSemanticsNodes().isEmpty(),
        )

        composeTestRule.onAllNodesWithText(un)[0].performClick()
        composeTestRule.waitForIdle()

        composeTestRule.waitAndClickText(saveLabel)
        composeTestRule.waitUntilAtLeastOneExists(hasText(savedLabel), 10_000)

        // Re-derive off the child subtree: task A drops out; task B rises.
        composeTestRule.waitUntil(timeoutMillis = 15_000) {
            composeTestRule.onAllNodesWithText(taskA, substring = true).fetchSemanticsNodes().isEmpty() &&
                composeTestRule.onAllNodesWithText(taskB, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
