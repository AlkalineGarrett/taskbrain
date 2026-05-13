package org.alkaline.taskbrain

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.waitUntilAtLeastOneExists
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.alkaline.taskbrain.EmulatorTestSupport.seedMultiLineNote
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickText
import org.alkaline.taskbrain.EmulatorTestSupport.waitForNoteInStore
import org.alkaline.taskbrain.ui.currentnote.util.LinePrefixes
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Mirrors `RecycleFlow.spec.ts`.
 *
 * Seeds a note where every line is an unchecked task so the editor's
 * auto-focused first line is recyclable, opens the note, clicks the recycle
 * button on the CommandBar, and verifies the focused (top) task is now at
 * the bottom of the unchecked run via semantic-node Y bounds. Then taps
 * again to confirm the cursor stayed at index 0 — the button remains
 * enabled and the *next* sibling defers in turn, which is the
 * "defer multiple items in a row" UX recycle is shaped for.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class RecycleFlowTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Test
    fun recycleMovesFocusedUncheckedLineToBottomOfRun() {
        val ts = System.currentTimeMillis()
        val tA = "task-a-$ts"
        val tB = "task-b-$ts"
        val tC = "task-c-$ts"
        val tD = "task-d-$ts"
        val prefix = LinePrefixes.CHECKBOX_UNCHECKED
        val seedId = seedMultiLineNote("$prefix$tA\n$prefix$tB\n$prefix$tC\n$prefix$tD")
        composeTestRule.waitForNoteInStore(seedId)

        val activity = composeTestRule.activity
        val allNotesLabel = activity.getString(R.string.title_note_list)
        val saveLabel = activity.getString(R.string.action_save)
        val recycleLabel = activity.getString(R.string.command_recycle)

        composeTestRule.waitAndClickText(allNotesLabel)
        // The All Notes row's text is the first line including the ☐ prefix, so
        // search by the tail as a substring rather than via the exact-match
        // helper. Multiple matches are possible (list row + recent-tabs bar),
        // so just take the first.
        composeTestRule.waitUntilAtLeastOneExists(hasText(tA, substring = true), 10_000)
        composeTestRule.onAllNodesWithText(tA, substring = true)[0].performClick()
        // Editor is mounted once Save is composed.
        composeTestRule.waitUntilAtLeastOneExists(hasText(saveLabel), 10_000)
        composeTestRule.waitUntilAtLeastOneExists(hasText(tD, substring = true), 10_000)

        // Initial vertical order: A above B above C above D. Use substring
        // matching throughout because the editor renders the ☐ prefix as a
        // separate Text composable from the content tail.
        val tails = listOf(tA, tB, tC, tD)
        val yBefore = tails.map { topOf(it) }
        for (i in 0 until yBefore.size - 1) {
            assertTrue(
                "Before recycle: ${tails[i]} (y=${yBefore[i]}) should sit above " +
                    "${tails[i + 1]} (y=${yBefore[i + 1]})",
                yBefore[i] < yBefore[i + 1]
            )
        }

        composeTestRule.waitUntilAtLeastOneExists(hasContentDescription(recycleLabel), 5_000)
        composeTestRule.onNodeWithContentDescription(recycleLabel).assertIsEnabled()
        composeTestRule.onNodeWithContentDescription(recycleLabel).performClick()

        // Order after recycle: B, C, D, A. Wait for A to land below D.
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            val yA = topOfOrNull(tA) ?: return@waitUntil false
            val yD = topOfOrNull(tD) ?: return@waitUntil false
            yA > yD
        }
        val tailsAfter = listOf(tB, tC, tD, tA)
        val yAfter = tailsAfter.map { topOf(it) }
        for (i in 0 until yAfter.size - 1) {
            assertTrue(
                "After recycle: ${tailsAfter[i]} (y=${yAfter[i]}) should sit above " +
                    "${tailsAfter[i + 1]} (y=${yAfter[i + 1]})",
                yAfter[i] < yAfter[i + 1]
            )
        }

        // Focus stayed at index 0 (now B). The button must remain enabled —
        // otherwise the user can't defer the next item without manually
        // tapping a different line.
        composeTestRule.onNodeWithContentDescription(recycleLabel).assertIsEnabled()

        // Tap again — B (still at index 0) defers past C, D, A → [C, D, A, B].
        composeTestRule.onNodeWithContentDescription(recycleLabel).performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            val yB = topOfOrNull(tB) ?: return@waitUntil false
            val yA2 = topOfOrNull(tA) ?: return@waitUntil false
            yB > yA2
        }
        val tailsAfter2 = listOf(tC, tD, tA, tB)
        val yAfter2 = tailsAfter2.map { topOf(it) }
        for (i in 0 until yAfter2.size - 1) {
            assertTrue(
                "After 2nd recycle: ${tailsAfter2[i]} (y=${yAfter2[i]}) should sit above " +
                    "${tailsAfter2[i + 1]} (y=${yAfter2[i + 1]})",
                yAfter2[i] < yAfter2[i + 1]
            )
        }
    }

    private fun topOf(tail: String): Float =
        composeTestRule.onAllNodesWithText(tail, substring = true).fetchSemanticsNodes()
            .first().boundsInRoot.top

    private fun topOfOrNull(tail: String): Float? =
        composeTestRule.onAllNodesWithText(tail, substring = true).fetchSemanticsNodes()
            .firstOrNull()?.boundsInRoot?.top
}
