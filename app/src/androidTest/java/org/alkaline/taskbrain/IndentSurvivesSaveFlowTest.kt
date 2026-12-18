package org.alkaline.taskbrain

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.alkaline.taskbrain.EmulatorTestSupport.seedMultiLineNote
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickContentDescription
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickText
import org.alkaline.taskbrain.EmulatorTestSupport.waitForNoteInStore
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Indented lines keep their indentation through a save that changes another line. On device the
 * children of a task lost their indentation after checking a top-level task and saving, until
 * the note was reopened (the stored structure was intact; the editor's was not).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class IndentSurvivesSaveFlowTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Test
    fun childrenStayIndentedAfterSavingAChangeToAnotherLine() {
        val ts = System.currentTimeMillis()
        val title = "indent-title-$ts"
        val task = "toplevel-$ts"
        val child = "child-$ts"
        val seedId = seedMultiLineNote("$title\n☐ $task {recur(after: \"1d\")}\n☐ Parent-$ts\n\t☐ $child")
        composeTestRule.waitForNoteInStore(seedId, timeoutMillis = 15_000)

        val activity = composeTestRule.activity
        composeTestRule.waitAndClickText(activity.getString(R.string.title_note_list))
        composeTestRule.waitAndClickText(title)
        composeTestRule.waitUntilAtLeastOneExists(hasText(child, substring = true), 10_000)
        fun childLeft() = composeTestRule.onNodeWithText(child, substring = true).fetchSemanticsNode().boundsInRoot.left
        val indentedLeft = childLeft()

        // Check the recurring top-level task (tap its ☐↺ checkbox) and save — the device repro.
        composeTestRule.onNodeWithText("☐↺", substring = true).performClick()
        composeTestRule.waitAndClickText(activity.getString(R.string.action_save))
        composeTestRule.waitUntilAtLeastOneExists(hasText(activity.getString(R.string.status_saved)), 10_000)
        // The save really advanced the recurring task (otherwise this test proves nothing).
        composeTestRule.waitUntil(15_000) {
            org.alkaline.taskbrain.data.NoteStore.getNote(seedId)?.text?.contains("$task {recur(after: \"1d\")} {.due:") == true
        }
        composeTestRule.waitForIdle()
        Thread.sleep(1_500) // let the save's echo and any reload land
        composeTestRule.waitForIdle()

        assertEquals("child's left edge after save", indentedLeft, childLeft(), 0.5f)
    }
}
