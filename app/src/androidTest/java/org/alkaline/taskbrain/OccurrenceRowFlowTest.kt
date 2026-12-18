package org.alkaline.taskbrain

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.alkaline.taskbrain.EmulatorTestSupport.seedMultiLineNote
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickText
import org.alkaline.taskbrain.EmulatorTestSupport.waitForNoteInStore
import org.alkaline.taskbrain.ui.currentnote.ime.OCCURRENCE_ROW_TAG
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A completed recurring occurrence renders like a live line: its directives evaluated into chips,
 * not printed as source. Mirrors the web RecurrenceSave e2e assertion.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class OccurrenceRowFlowTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Test
    fun completedOccurrenceShowsEvaluatedDirectives() {
        val ts = System.currentTimeMillis()
        val title = "occurrence-title-$ts"
        val seedId = seedMultiLineNote("$title\n☐ Ping-$ts {recur(after: \"1d\")}")
        composeTestRule.waitForNoteInStore(seedId, timeoutMillis = 15_000)
        val activity = composeTestRule.activity
        composeTestRule.waitAndClickText(activity.getString(R.string.title_note_list))
        composeTestRule.waitAndClickText(title)

        composeTestRule.waitUntilAtLeastOneExists(hasText("☐↺", substring = true), 10_000)
        composeTestRule.onNodeWithText("☐↺", substring = true).performClick()
        composeTestRule.waitAndClickText(activity.getString(R.string.action_save))
        // A new note's completed band starts collapsed: expand it to show the occurrence row.
        val summary = activity.getString(R.string.completed_band_count, 1)
        composeTestRule.waitUntil(15_000) {
            composeTestRule.onAllNodes(hasTestTag(OCCURRENCE_ROW_TAG)).fetchSemanticsNodes().isNotEmpty() ||
                composeTestRule.onAllNodes(hasText(summary)).fetchSemanticsNodes().isNotEmpty()
        }
        if (composeTestRule.onAllNodes(hasTestTag(OCCURRENCE_ROW_TAG)).fetchSemanticsNodes().isEmpty()) {
            composeTestRule.onNodeWithText(summary).performClick()
        }
        composeTestRule.waitUntilAtLeastOneExists(hasTestTag(OCCURRENCE_ROW_TAG), 10_000)

        val row = composeTestRule.onNodeWithTag(OCCURRENCE_ROW_TAG, useUnmergedTree = true).fetchSemanticsNode()
        val text = collectText(row).joinToString(" ")
        assertFalse("row shows source: $text", text.contains("parse_datetime("))
        assertTrue("row shows the evaluated recur chip: $text", text.contains("recur(after 1d)"))
    }

    /**
     * A ghost row isn't a document line, so tapping its gutter box selects nothing (it used to
     * select the line above). Control: tapping a real line's box does open the selection menu.
     */
    @Test
    fun tappingAGhostRowsGutterBoxSelectsNothing() {
        val ts = System.currentTimeMillis()
        val title = "ghost-gutter-$ts"
        val seedId = seedMultiLineNote("$title\n☐ Ping-$ts {recur(after: \"1d\")}\nAfter-$ts")
        composeTestRule.waitForNoteInStore(seedId, timeoutMillis = 15_000)
        val activity = composeTestRule.activity
        val deleteLabel = activity.getString(R.string.action_delete)
        composeTestRule.waitAndClickText(activity.getString(R.string.title_note_list))
        composeTestRule.waitAndClickText(title)

        composeTestRule.waitUntilAtLeastOneExists(hasText("☐↺", substring = true), 10_000)
        composeTestRule.onNodeWithText("☐↺", substring = true).performClick()
        composeTestRule.waitAndClickText(activity.getString(R.string.action_save))
        val summary = activity.getString(R.string.completed_band_count, 1)
        composeTestRule.waitUntil(15_000) {
            composeTestRule.onAllNodes(hasTestTag(OCCURRENCE_ROW_TAG)).fetchSemanticsNodes().isNotEmpty() ||
                composeTestRule.onAllNodes(hasText(summary)).fetchSemanticsNodes().isNotEmpty()
        }
        if (composeTestRule.onAllNodes(hasTestTag(OCCURRENCE_ROW_TAG)).fetchSemanticsNodes().isEmpty()) {
            composeTestRule.onNodeWithText(summary).performClick()
        }
        composeTestRule.waitUntilAtLeastOneExists(hasTestTag(OCCURRENCE_ROW_TAG), 10_000)
        composeTestRule.waitForIdle()

        val gutter = composeTestRule.onNodeWithTag("editor-gutter").fetchSemanticsNode().boundsInRoot
        fun tapGutterAt(rootY: Float) = composeTestRule.onNodeWithTag("editor-gutter")
            .performTouchInput { click(Offset(width / 2f, rootY - gutter.top)) }

        val ghost = composeTestRule.onNodeWithTag(OCCURRENCE_ROW_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        tapGutterAt(ghost.center.y)
        assertTrue(
            "tapping the ghost row's gutter box opened the selection menu",
            runCatching { composeTestRule.waitUntilAtLeastOneExists(hasText(deleteLabel), 2_000) }.isFailure,
        )

        val after = composeTestRule.onNodeWithText("After-$ts", substring = true).fetchSemanticsNode().boundsInRoot
        tapGutterAt(after.center.y)
        composeTestRule.waitUntilAtLeastOneExists(hasText(deleteLabel), 5_000)
    }

    /** The "+" at the end of the note goes below the last line's ghost rows. Mirrors web RecurrenceSave e2e. */
    @Test
    fun bottomPlusSitsBelowTheLastLinesGhostRows() {
        val ts = System.currentTimeMillis()
        val title = "ghost-plus-$ts"
        val seedId = seedMultiLineNote("$title\n☐ Ping-$ts {recur(after: \"1d\")}")
        composeTestRule.waitForNoteInStore(seedId, timeoutMillis = 15_000)
        val activity = composeTestRule.activity
        composeTestRule.waitAndClickText(activity.getString(R.string.title_note_list))
        composeTestRule.waitAndClickText(title)
        composeTestRule.waitUntilAtLeastOneExists(hasText("☐↺", substring = true), 10_000)
        composeTestRule.onNodeWithText("☐↺", substring = true).performClick()
        composeTestRule.waitAndClickText(activity.getString(R.string.action_save))
        val summary = activity.getString(R.string.completed_band_count, 1)
        composeTestRule.waitUntil(15_000) {
            composeTestRule.onAllNodes(hasTestTag(OCCURRENCE_ROW_TAG)).fetchSemanticsNodes().isNotEmpty() ||
                composeTestRule.onAllNodes(hasText(summary)).fetchSemanticsNodes().isNotEmpty()
        }
        if (composeTestRule.onAllNodes(hasTestTag(OCCURRENCE_ROW_TAG)).fetchSemanticsNodes().isEmpty()) {
            composeTestRule.onNodeWithText(summary).performClick()
        }
        composeTestRule.waitUntilAtLeastOneExists(hasTestTag(OCCURRENCE_ROW_TAG), 10_000)
        composeTestRule.waitForIdle()

        val ghost = composeTestRule.onNodeWithTag(OCCURRENCE_ROW_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val plus = composeTestRule.onAllNodesWithContentDescription("Add line").fetchSemanticsNodes().maxBy { it.boundsInRoot.top }.boundsInRoot
        assertTrue("bottom + (center ${plus.center.y}) should be below the ghost row (bottom ${ghost.bottom})", plus.center.y > ghost.bottom)
    }

    private fun collectText(node: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        (node.config.getOrNull(SemanticsProperties.Text)?.map { it.text } ?: emptyList()) +
            node.children.flatMap { collectText(it) }
}
