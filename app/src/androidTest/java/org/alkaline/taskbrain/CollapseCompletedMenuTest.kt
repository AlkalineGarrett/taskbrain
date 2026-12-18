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
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickText
import org.alkaline.taskbrain.EmulatorTestSupport.waitForNoteInStore
import org.alkaline.taskbrain.data.LinePrefixes
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Toggles "Collapse completed" (the note's context default) on the StatusBar
 * overflow menu and verifies a checked checkbox line is replaced by an
 * "(N completed)" placeholder when collapsed, and reappears when expanded.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class CollapseCompletedMenuTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Test
    fun collapseCompletedHidesAndReturnsCheckedLine() {
        val ts = System.currentTimeMillis()
        val title = "show-completed-title-$ts"
        // The editor renders the "☑ " checkbox prefix as a separate Text
        // composable from the rest of the line, so we look for the unique
        // tail rather than the whole line.
        val checkedTail = "done-$ts"
        val seedId = seedMultiLineNote("$title\n${LinePrefixes.CHECKBOX_CHECKED}$checkedTail")
        composeTestRule.waitForNoteInStore(seedId, timeoutMillis = 15_000)

        val activity = composeTestRule.activity
        val allNotesLabel = activity.getString(R.string.title_note_list)
        val moreOptionsLabel = activity.getString(R.string.action_more_options)
        val collapseCompletedLabel = activity.getString(R.string.collapse_band, activity.getString(R.string.band_completed))
        val placeholder = activity.getString(R.string.completed_band_count, 1)

        composeTestRule.waitAndClickText(allNotesLabel)
        composeTestRule.waitAndClickText(title)
        composeTestRule.waitUntilAtLeastOneExists(hasText(checkedTail), 10_000)

        // Only "More options" on the CurrentNote screen is the StatusBar
        // overflow, so index 0 is unambiguous.
        composeTestRule.waitUntilAtLeastOneExists(hasContentDescription(moreOptionsLabel), 5_000)
        composeTestRule.onAllNodesWithContentDescription(moreOptionsLabel)[0].performClick()
        composeTestRule.waitAndClickText(collapseCompletedLabel, timeoutMillis = 5_000)

        composeTestRule.waitUntil(timeoutMillis = 10_000) {
            composeTestRule.onAllNodesWithText(checkedTail).fetchSemanticsNodes().isEmpty() &&
                composeTestRule.onAllNodesWithText(placeholder).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText(placeholder).assertIsDisplayed()

        composeTestRule.onAllNodesWithContentDescription(moreOptionsLabel)[0].performClick()
        composeTestRule.waitAndClickText(collapseCompletedLabel, timeoutMillis = 5_000)
        composeTestRule.waitUntilAtLeastOneExists(hasText(checkedTail), 10_000)
        composeTestRule.onNodeWithText(checkedTail).assertIsDisplayed()
    }

    /**
     * Each band's menu item sets the note-wide default, at the top level and under a parent.
     * Mirrors web BandCollapse.spec "note menu sets each band note-wide".
     */
    @Test
    fun menuSetsEachBandNoteWide() {
        val ts = System.currentTimeMillis()
        val title = "bands-$ts"
        val future = "{.start: parse_datetime(\"2099-01-01 09:00\")}"
        val seedId = seedMultiLineNote(listOf(
            title,
            "☐ Future-$ts $future",
            "☐ Active-$ts",
            "☐ Parent-$ts",
            "\t☐ ChildFuture-$ts $future",
            "\t☐ ChildHidden-$ts {.prominence: \"hidden\"}",
            "\t☑ ChildDone-$ts",
            "☐ Hidden-$ts {.prominence: \"hidden\"}",
            "☑ Done-$ts",
        ).joinToString("\n"))
        composeTestRule.waitForNoteInStore(seedId, timeoutMillis = 15_000)
        val activity = composeTestRule.activity
        val more = activity.getString(R.string.action_more_options)
        fun toggle(band: Int) {
            composeTestRule.onAllNodesWithContentDescription(more)[0].performClick()
            composeTestRule.waitAndClickText(activity.getString(R.string.collapse_band, activity.getString(band)), timeoutMillis = 5_000)
        }
        fun shown(text: String) = composeTestRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        fun waitShown(text: String, expected: Boolean) = composeTestRule.waitUntil(10_000) { shown(text) == expected }

        composeTestRule.waitAndClickText(activity.getString(R.string.title_note_list))
        composeTestRule.waitAndClickText(title)
        waitShown("Active-$ts", true)
        // Built-in defaults: future and completed expanded, hidden collapsed.
        waitShown("Future-$ts", true); waitShown("ChildFuture-$ts", true); waitShown("Done-$ts", true)
        waitShown("Hidden-$ts", false); waitShown("ChildHidden-$ts", false)

        toggle(R.string.band_future)
        waitShown("Future-$ts", false); waitShown("ChildFuture-$ts", false)
        toggle(R.string.band_completed)
        waitShown("Done-$ts", false); waitShown("ChildDone-$ts", false)
        toggle(R.string.band_hidden)
        waitShown("Hidden-$ts", true); waitShown("ChildHidden-$ts", true)
        waitShown("Active-$ts", true)
    }

    /** After a top-level chevron is used, the menu still changes the top-level band. */
    @Test
    fun menuStillWorksAfterATopLevelChevron() {
        val ts = System.currentTimeMillis()
        val title = "chevron-menu-$ts"
        val seedId = seedMultiLineNote("$title\n☐ Active-$ts\n☑ Done-$ts")
        composeTestRule.waitForNoteInStore(seedId, timeoutMillis = 15_000)
        val activity = composeTestRule.activity
        val more = activity.getString(R.string.action_more_options)
        val collapseCompleted = activity.getString(R.string.collapse_band, activity.getString(R.string.band_completed))
        fun shown(text: String) = composeTestRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        fun waitShown(text: String, expected: Boolean) = composeTestRule.waitUntil(10_000) { shown(text) == expected }
        fun menu() {
            composeTestRule.onAllNodesWithContentDescription(more)[0].performClick()
            composeTestRule.waitAndClickText(collapseCompleted, timeoutMillis = 5_000)
        }

        composeTestRule.waitAndClickText(activity.getString(R.string.title_note_list))
        composeTestRule.waitAndClickText(title)
        waitShown("Done-$ts", true)
        // The expanded band's chevron (on its first row) collapses the top-level completed band.
        composeTestRule.onAllNodesWithContentDescription(collapseCompleted)[0].performClick()
        waitShown("Done-$ts", false)
        // The menu reflects what the top level shows (collapsed), so one toggle expands it.
        // Mirrors web BandCollapse.spec "the menu still works after a top-level chevron".
        menu()
        waitShown("Done-$ts", true)
        menu()
        waitShown("Done-$ts", false)
    }
}
