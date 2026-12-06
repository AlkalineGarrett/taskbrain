package org.alkaline.taskbrain

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.alkaline.taskbrain.EmulatorTestSupport.assertTextShown
import org.alkaline.taskbrain.EmulatorTestSupport.seedMultiLineNote
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickText
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Seeds a note via NoteRepository, taps its row in All-notes, and verifies
 * the editor opens with the seeded text rendered.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class OpenNoteFromListTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Test
    fun tappingNoteRowOpensEditorWithContent() {
        val unique = "open-from-list-${System.currentTimeMillis()}"
        seedMultiLineNote(unique)

        val allNotesLabel = composeTestRule.activity.getString(R.string.title_note_list)
        composeTestRule.waitAndClickText(allNotesLabel)
        composeTestRule.waitAndClickText(unique)

        // After the row tap the editor renders the title as line 0 (it also shows in the
        // recent-tabs bar, so match any displayed node) and its gutter is present.
        composeTestRule.waitUntilAtLeastOneExists(hasTestTag("editor-gutter"), 10_000)
        composeTestRule.assertTextShown(unique)
    }
}
