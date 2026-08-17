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
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.runBlocking
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickText
import org.alkaline.taskbrain.EmulatorTestSupport.waitForNoteInStore
import org.alkaline.taskbrain.data.LinePrefixes
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.writeAsOtherClient
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Embedded-editor analogue of [ShowCompletedToggleTest]. The completed-collapse
 * render path (visible lines via `EditorLineItem`, the "(N completed)" placeholder
 * via `CompletedPlaceholderRow`) was single-sourced with the main editor in the
 * 2026-08-17 shell unification; this pins that the EMBEDDED (view-directive) editor
 * still collapses a checked line into the placeholder and returns it — the structural
 * half of the change that unit tests can't reach (it lives in Compose composition).
 *
 * Note: the recently-checked *fade opacity* the embedded editor also gained is not
 * asserted here — Compose's test API can't query `Modifier.alpha`; that remains a
 * visual check.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class EmbeddedShowCompletedCollapseTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Test
    fun togglingShowCompletedCollapsesAndReturnsCheckedLineInEmbeddedNote() {
        val ts = System.currentTimeMillis()
        val title = "embed-sc-host-$ts"
        val marker = "embed-sc-marker-$ts"
        val active = "active-$ts"   // unchecked — always visible
        val done = "done-$ts"       // checked — collapses when completed hidden

        val hostId = "ext_${UUID.randomUUID()}"
        val directiveLineId = "ext_${UUID.randomUUID()}"
        val childRootId = "ext_${UUID.randomUUID()}"
        val activeId = "ext_${UUID.randomUUID()}"
        val doneId = "ext_${UUID.randomUUID()}"

        runBlocking {
            val uid = FirebaseAuth.getInstance().currentUser!!.uid
            // Child note: root (marker) + one active line + one checked line.
            writeAsOtherClient(noteId = activeId, userId = uid, content = active,
                parentId = childRootId, rootId = childRootId)
            writeAsOtherClient(noteId = doneId, userId = uid,
                content = "${LinePrefixes.CHECKBOX_CHECKED}$done",
                parentId = childRootId, rootId = childRootId)
            writeAsOtherClient(noteId = childRootId, userId = uid, content = marker,
                children = listOf(activeId, doneId))
            // Host note whose view directive embeds the child inline.
            writeAsOtherClient(noteId = directiveLineId, userId = uid,
                content = "{view find(name: pattern(\"$marker\"))}",
                parentId = hostId, rootId = hostId)
            writeAsOtherClient(noteId = hostId, userId = uid, content = title,
                children = listOf(directiveLineId))
        }

        composeTestRule.waitForNoteInStore(hostId, timeoutMillis = 15_000)
        composeTestRule.waitForNoteInStore(childRootId, timeoutMillis = 15_000)
        composeTestRule.waitForNoteInStore(doneId, timeoutMillis = 15_000)

        val activity = composeTestRule.activity
        val allNotesLabel = activity.getString(R.string.title_note_list)
        val moreOptionsLabel = activity.getString(R.string.action_more_options)
        val showCompletedLabel = activity.getString(R.string.action_show_completed)
        val placeholder = activity.getString(R.string.completed_count, 1)

        // Open the host — the view directive renders the child inline. Both lines show.
        composeTestRule.waitAndClickText(allNotesLabel)
        composeTestRule.waitAndClickText(title)
        composeTestRule.waitUntilAtLeastOneExists(hasText(active, substring = true), 10_000)
        composeTestRule.waitUntilAtLeastOneExists(hasText(done, substring = true), 10_000)

        // Toggle "Show completed" OFF via the StatusBar overflow (index 0 is unambiguous
        // — only the CurrentNote screen shows it). The parent's setting propagates to the
        // embedded view, which collapses its checked line into the placeholder.
        composeTestRule.waitUntilAtLeastOneExists(hasContentDescription(moreOptionsLabel), 5_000)
        composeTestRule.onAllNodesWithContentDescription(moreOptionsLabel)[0].performClick()
        composeTestRule.waitAndClickText(showCompletedLabel, timeoutMillis = 5_000)

        composeTestRule.waitUntil(timeoutMillis = 10_000) {
            composeTestRule.onAllNodesWithText(done, substring = true).fetchSemanticsNodes().isEmpty() &&
                composeTestRule.onAllNodesWithText(placeholder).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText(placeholder).assertIsDisplayed()
        // The active line stays visible in the embedded view.
        composeTestRule.onNodeWithText(active, substring = true).assertIsDisplayed()

        // Toggle back ON — the checked line returns in the embedded view.
        composeTestRule.onAllNodesWithContentDescription(moreOptionsLabel)[0].performClick()
        composeTestRule.waitAndClickText(showCompletedLabel, timeoutMillis = 5_000)
        composeTestRule.waitUntilAtLeastOneExists(hasText(done, substring = true), 10_000)
        composeTestRule.onNodeWithText(done, substring = true).assertIsDisplayed()
    }
}
