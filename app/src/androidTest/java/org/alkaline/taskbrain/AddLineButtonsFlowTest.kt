package org.alkaline.taskbrain

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.alkaline.taskbrain.EmulatorTestSupport.seedMultiLineNote
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickText
import org.alkaline.taskbrain.EmulatorTestSupport.waitForNoteInStore
import org.alkaline.taskbrain.data.NoteStore
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The "+" buttons reach gaps no cursor can: around a view line (which renders as the view) and
 * the note's edges. The top one keeps the note's root branch on top, with an empty title.
 * Cross-platform mirror: web/e2e/AddLineButtons.spec.ts.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AddLineButtonsFlowTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    private val addLine = "Add line"

    /** Taps the [n]th "+" on its overhang and types [text] into the line it adds (retrying a dropped first commit). */
    private fun addAt(n: Int, text: String) {
        // Near the circle's top edge — outside the thin row it sits on, so this proves the overhang
        // takes taps (Compose drops touches outside a parent's bounds; see AddLineRows).
        composeTestRule.onAllNodesWithContentDescription(addLine)[n].performTouchInput { click(Offset(centerX, height * 0.25f)) }
        composeTestRule.waitForIdle()
        var shown = false
        repeat(3) {
            if (shown) return@repeat
            InstrumentationRegistry.getInstrumentation().sendStringSync(text)
            shown = runCatching { composeTestRule.waitUntilAtLeastOneExists(hasText(text), 5_000) }.isSuccess
        }
        composeTestRule.waitUntilAtLeastOneExists(hasText(text), 5_000)
    }

    @Test
    fun plusButtonsAddLinesAroundAViewAndAtTheTopAndBottom() {
        val ts = System.currentTimeMillis()
        val childId = seedMultiLineNote("add-child-$ts\nChild line $ts")
        composeTestRule.waitForNoteInStore(childId, timeoutMillis = 15_000)
        val hostTitle = "add-host-$ts"
        val view = "{view(note(id: \"$childId\"))}"
        val hostId = seedMultiLineNote("$hostTitle\n$view\nTail")
        composeTestRule.waitForNoteInStore(hostId, timeoutMillis = 15_000)

        val activity = composeTestRule.activity
        composeTestRule.waitAndClickText(activity.getString(R.string.title_note_list))
        composeTestRule.waitAndClickText(hostTitle)
        composeTestRule.waitUntilAtLeastOneExists(hasText("Child line $ts", substring = true), 10_000)

        // Top, before the view, after the view, bottom.
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onAllNodesWithContentDescription(addLine).fetchSemanticsNodes().size == 4
        }
        addAt(1, "Above$ts")
        addAt(2, "Below$ts")
        addAt(3, "End$ts")
        addAt(0, "Top$ts")

        composeTestRule.waitAndClickText(activity.getString(R.string.action_save))
        composeTestRule.waitUntilAtLeastOneExists(hasText(activity.getString(R.string.status_saved)), 10_000)
        val expected = listOf("Top$ts", hostTitle, "Above$ts", view, "Below$ts", "Tail", "End$ts")
        composeTestRule.waitUntil(15_000) {
            NoteStore.getNote(hostId)?.lines?.map { it.content.trimStart('\t') } == expected
        }
        assertEquals(hostId, NoteStore.getNote(hostId)!!.lines!!.first().branchId)
    }
}
