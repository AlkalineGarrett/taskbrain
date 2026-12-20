package org.alkaline.taskbrain

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.alkaline.taskbrain.EmulatorTestSupport.seedMultiLineNote
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickText
import org.alkaline.taskbrain.EmulatorTestSupport.waitForNoteInStore
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Holding a finger on a line's text selects (a word) and opens the selection menu. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class LongPressSelectFlowTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Test
    fun longPressOnTextSelects() {
        val ts = System.currentTimeMillis()
        val title = "longpress-$ts"
        val line = "hello world $ts"
        val seedId = seedMultiLineNote("$title\n$line")
        composeTestRule.waitForNoteInStore(seedId, timeoutMillis = 15_000)
        val activity = composeTestRule.activity
        composeTestRule.waitAndClickText(activity.getString(R.string.title_note_list))
        composeTestRule.waitAndClickText(title)
        composeTestRule.waitUntilAtLeastOneExists(hasText(line, substring = true), 10_000)
        composeTestRule.waitForIdle()

        composeTestRule.onAllNodesWithText(line, substring = true)[0].performTouchInput { longClick(centerLeft.copy(x = 40f)) }
        composeTestRule.waitUntilAtLeastOneExists(hasText(activity.getString(R.string.action_copy)), 5_000)
    }
}
