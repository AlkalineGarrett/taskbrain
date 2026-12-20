package org.alkaline.taskbrain

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.auth.FirebaseAuth
import org.alkaline.taskbrain.EmulatorTestSupport.seedMultiLineNote
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickText
import org.alkaline.taskbrain.EmulatorTestSupport.waitForNoteInStore
import org.alkaline.taskbrain.data.NoteSnapshotStore
import org.alkaline.taskbrain.data.NoteStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A note's own save must leave its cold-start snapshot usable. On device: edit, save, kill, restart
 * showed the loading spinner (Path 0 distrusts a dirty snapshot) — the save's Firestore echo was
 * treated as a remote change and marked the snapshot dirty (local-first: never react to your own write).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SaveKeepsSnapshotCleanFlowTest {
    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Test
    fun savingANoteLeavesItsSnapshotClean() {
        val ts = System.currentTimeMillis()
        val title = "snap-title-$ts"
        val seedId = seedMultiLineNote("$title\n☐ task-$ts")
        composeTestRule.waitForNoteInStore(seedId, timeoutMillis = 15_000)
        val activity = composeTestRule.activity
        composeTestRule.waitAndClickText(activity.getString(R.string.title_note_list))
        composeTestRule.waitAndClickText(title)
        composeTestRule.waitUntilAtLeastOneExists(hasText("task-$ts", substring = true), 10_000)

        composeTestRule.onNodeWithText("☐ ").performClick() // the checkbox (exact: a recent-tab title may contain ☐)
        composeTestRule.waitAndClickText(activity.getString(R.string.action_save))
        composeTestRule.waitUntilAtLeastOneExists(hasText(activity.getString(R.string.status_saved)), 10_000)
        composeTestRule.waitUntil(15_000) { NoteStore.getNote(seedId)?.text?.contains("☑ task-$ts") == true }
        composeTestRule.waitForIdle()
        Thread.sleep(3_000) // let the save's echo, its delta pull and the snapshot writes land
        composeTestRule.waitForIdle()

        val uid = FirebaseAuth.getInstance().currentUser!!.uid
        val snapshot = NoteSnapshotStore.read(uid, seedId)
        assertNotNull("the save wrote a snapshot", snapshot)
        assertEquals("snapshot dirty after our own save", false, snapshot!!.dirty)
        // …and it holds the saved content, so the next cold start paints the edit.
        assertEquals("snapshot lines ${snapshot.lines.map { it.content }}", true, snapshot.lines.any { it.content.startsWith("☑ task-$ts") })
    }
}
