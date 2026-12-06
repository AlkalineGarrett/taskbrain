package org.alkaline.taskbrain

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.alkaline.taskbrain.EmulatorTestSupport.seedMultiLineNote
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickContentDescription
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickText
import org.alkaline.taskbrain.EmulatorTestSupport.waitForNoteInStore
import org.alkaline.taskbrain.data.LinePrefixes
import org.alkaline.taskbrain.data.NoteStore
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end coverage of the cancelled task state (⊘). Cross-platform mirror of
 * web/e2e/CancelledTaskFlow.spec.ts. Exercises the RUNTIME chain unit tests
 * can't: Firestore persistence + reconstruction + the real Compose editor.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class CancelledTaskFlowTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    /**
     * A cancelled line hides and re-shows with "Collapse completed" exactly like a
     * checked line — collapsing into the same "(N completed)" placeholder. Mirrors
     * CollapseCompletedMenuTest but seeded with the ⊘ (cancelled) glyph.
     */
    @Test
    fun cancelledLineHidesAndReturnsWithCollapseCompleted() {
        val ts = System.currentTimeMillis()
        val title = "cancelled-title-$ts"
        val cancelledTail = "cancelled-$ts"
        val seedId = seedMultiLineNote("$title\n${LinePrefixes.CHECKBOX_CANCELLED}$cancelledTail")
        composeTestRule.waitForNoteInStore(seedId, timeoutMillis = 15_000)

        val activity = composeTestRule.activity
        val allNotesLabel = activity.getString(R.string.title_note_list)
        val moreOptionsLabel = activity.getString(R.string.action_more_options)
        val collapseCompletedLabel = activity.getString(R.string.collapse_band, activity.getString(R.string.band_completed))
        val placeholder = activity.getString(R.string.completed_band_count, 1)

        composeTestRule.waitAndClickText(allNotesLabel)
        composeTestRule.waitAndClickText(title)
        composeTestRule.waitUntilAtLeastOneExists(hasText(cancelledTail), 10_000)

        composeTestRule.waitUntilAtLeastOneExists(hasContentDescription(moreOptionsLabel), 5_000)
        composeTestRule.onAllNodesWithContentDescription(moreOptionsLabel)[0].performClick()
        composeTestRule.waitAndClickText(collapseCompletedLabel, timeoutMillis = 5_000)

        // Cancelled line hidden, "(1 completed)" placeholder shown (uniform with checked).
        composeTestRule.waitUntil(timeoutMillis = 10_000) {
            composeTestRule.onAllNodesWithText(cancelledTail).fetchSemanticsNodes().isEmpty() &&
                composeTestRule.onAllNodesWithText(placeholder).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText(placeholder).assertIsDisplayed()

        // Toggle back — cancelled line returns.
        composeTestRule.onAllNodesWithContentDescription(moreOptionsLabel)[0].performClick()
        composeTestRule.waitAndClickText(collapseCompletedLabel, timeoutMillis = 5_000)
        composeTestRule.waitUntilAtLeastOneExists(hasText(cancelledTail), 10_000)
        composeTestRule.onNodeWithText(cancelledTail).assertIsDisplayed()
    }

    /**
     * The command bar's "Mark task(s) cancelled" action cancels the focused task
     * and the ⊘ prefix persists through save to Firestore (asserted via the
     * reconstructed note text, which reflects the emulator round-trip).
     */
    @Test
    fun markCancelledFromCommandBarPersistsGlyph() {
        val ts = System.currentTimeMillis()
        val title = "mark-title-$ts"
        val tail = "task-$ts"
        val seedId = seedMultiLineNote("$title\n${LinePrefixes.CHECKBOX_UNCHECKED}$tail")
        composeTestRule.waitForNoteInStore(seedId, timeoutMillis = 15_000)

        val activity = composeTestRule.activity
        val allNotesLabel = activity.getString(R.string.title_note_list)
        val moreActionsLabel = activity.getString(R.string.command_more_actions)
        val markCancelledLabel = activity.getString(R.string.command_mark_cancelled)
        val saveLabel = activity.getString(R.string.action_save)
        val savedLabel = activity.getString(R.string.status_saved)

        composeTestRule.waitAndClickText(allNotesLabel)
        composeTestRule.waitAndClickText(title)

        // Focus the task line (tap its content), then open the command-bar overflow.
        composeTestRule.waitAndClickText(tail)
        composeTestRule.waitUntilAtLeastOneExists(hasContentDescription(moreActionsLabel), 5_000)
        composeTestRule.onAllNodesWithContentDescription(moreActionsLabel)[0].performClick()
        composeTestRule.waitAndClickContentDescription(markCancelledLabel, timeoutMillis = 5_000)

        // Save and wait for the save to complete.
        composeTestRule.waitAndClickText(saveLabel)
        composeTestRule.waitUntilAtLeastOneExists(hasText(savedLabel), 10_000)

        // The persisted, reconstructed note carries the cancelled glyph.
        composeTestRule.waitUntil(timeoutMillis = 15_000) {
            NoteStore.getNote(seedId)?.text?.contains("${LinePrefixes.CHECKBOX_CANCELLED}$tail") == true
        }
    }

    /**
     * A cancelled task is excluded from a hopper just like a checked one: with
     * n=2 the hopper takes the first two OPEN tasks (A, C) and skips the cancelled
     * B. Mirrors HopperFlowTest with a cancelled middle task.
     */
    @Test
    fun hopperExcludesCancelledTask() {
        val ts = System.currentTimeMillis()
        val taskA = "taskA-$ts"
        val taskB = "taskB-$ts"
        val taskC = "taskC-$ts"
        val un = LinePrefixes.CHECKBOX_UNCHECKED
        val cancelled = LinePrefixes.CHECKBOX_CANCELLED

        val workId = seedMultiLineNote("Work-$ts\n$un$taskA\n$cancelled$taskB\n$un$taskC")
        composeTestRule.waitForNoteInStore(workId, timeoutMillis = 15_000)

        val todayTitle = "today-$ts"
        val todayId = seedMultiLineNote("$todayTitle\n{view(hopper(note(id: \"$workId\"), n: 2))}")
        composeTestRule.waitForNoteInStore(todayId, timeoutMillis = 15_000)

        val activity = composeTestRule.activity
        val allNotesLabel = activity.getString(R.string.title_note_list)

        composeTestRule.waitAndClickText(allNotesLabel)
        composeTestRule.waitAndClickText(todayTitle)

        // A and C show; the cancelled B is skipped by the next-N filter.
        composeTestRule.waitUntilAtLeastOneExists(hasText(taskA, substring = true), 10_000)
        composeTestRule.waitUntilAtLeastOneExists(hasText(taskC, substring = true), 10_000)
        assertTrue(
            "Cancelled task B should be excluded from the hopper",
            composeTestRule.onAllNodesWithText(taskB, substring = true).fetchSemanticsNodes().isEmpty(),
        )
    }
}
