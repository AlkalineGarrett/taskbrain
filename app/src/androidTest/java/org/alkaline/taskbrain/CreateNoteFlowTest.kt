package org.alkaline.taskbrain

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.alkaline.taskbrain.EmulatorTestSupport.seedMultiLineNote
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickText
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * UI smoke test against the Firebase Emulator Suite. Launches MainActivity,
 * creates a note via NoteRepository, then taps the "All notes" tab and
 * asserts the note's content renders in the list.
 *
 * Anonymous sign-in must complete BEFORE the activity launches so the
 * MainScreen LaunchedEffect picks the signed-in nav path on first
 * composition (avoids a navController.navigate-before-NavHost race).
 * Notification permission requests are suppressed in emulator mode (see
 * MainActivity.requestNotificationPermissionIfNeeded).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class CreateNoteFlowTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Test
    fun createdNoteAppearsInAllNotesView() {
        val unique = "emulator-smoke-${System.currentTimeMillis()}"
        seedMultiLineNote(unique)

        val allNotesLabel = composeTestRule.activity.getString(R.string.title_note_list)
        composeTestRule.waitAndClickText(allNotesLabel)

        composeTestRule.waitUntilAtLeastOneExists(hasText(unique), 10_000)
        composeTestRule.onNodeWithText(unique).assertIsDisplayed()
    }
}
