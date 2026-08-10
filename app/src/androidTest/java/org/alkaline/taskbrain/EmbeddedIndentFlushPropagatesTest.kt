package org.alkaline.taskbrain

import android.util.Log
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickContentDescription
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickText
import org.alkaline.taskbrain.EmulatorTestSupport.waitForNoteInStore
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.writeAsOtherClient
import org.junit.Assert.assertEquals
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Flush-path regression for the 2026-08-06 main-vs-embedded audit (bugs A1/A2).
 *
 * A structural edit (indent) inside an EMBEDDED (inline view-directive) note
 * changes `parentBranchId` but NOT the line text. Pre-fix, the note-switch flush
 * in `CurrentNoteScreen` re-gated the save on a TEXT diff (A1) and/or on the
 * MAIN note's `isSaved` flag (A2, the host here is never edited), so the reparent
 * was undoable-but-never-saved — it never reached Firestore and never propagated
 * to the other platform. This drives the real UI: open a host whose view
 * directive embeds a child note, indent a child line via the command bar, then
 * navigate away (the flush trigger), and assert the reparent actually persisted
 * to Firestore.
 *
 * This is the coverage the unit tests can't reach — the flush lives in Compose
 * lifecycle effects, not in `EditorController`/`InlineEditSession`.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class EmbeddedIndentFlushPropagatesTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    companion object {
        private const val TAG = "EmbeddedIndentFlush"
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Test
    fun indentInEmbeddedNote_persistsOnNoteSwitch() {
        val ts = System.currentTimeMillis()
        val marker = "embed-marker-$ts"
        val title = "embed-host-$ts"
        val firstChild = "first-child-$ts"   // c1 — the sibling that becomes the parent
        val secondChild = "second-child-$ts" // c2 — the line we indent

        val hostId = "ext_${UUID.randomUUID()}"
        val directiveLineId = "ext_${UUID.randomUUID()}"
        val childRootId = "ext_${UUID.randomUUID()}"
        val c1Id = "ext_${UUID.randomUUID()}"
        val c2Id = "ext_${UUID.randomUUID()}"

        runBlocking {
            val uid = FirebaseAuth.getInstance().currentUser!!.uid
            // Child note: root (marker) + two top-level siblings c1, c2.
            writeAsOtherClient(noteId = c1Id, userId = uid, content = firstChild,
                parentId = childRootId, rootId = childRootId)
            writeAsOtherClient(noteId = c2Id, userId = uid, content = secondChild,
                parentId = childRootId, rootId = childRootId)
            writeAsOtherClient(noteId = childRootId, userId = uid, content = marker,
                children = listOf(c1Id, c2Id))
            // Host note with a view directive that embeds the child inline.
            writeAsOtherClient(noteId = directiveLineId, userId = uid,
                content = "{view find(name: pattern(\"$marker\"))}",
                parentId = hostId, rootId = hostId)
            writeAsOtherClient(noteId = hostId, userId = uid, content = title,
                children = listOf(directiveLineId))
        }

        composeTestRule.waitForNoteInStore(hostId)
        composeTestRule.waitForNoteInStore(childRootId)
        composeTestRule.waitForNoteInStore(c1Id)
        composeTestRule.waitForNoteInStore(c2Id)

        val activity = composeTestRule.activity
        val allNotesLabel = activity.getString(R.string.title_note_list)
        val indentDesc = activity.getString(R.string.command_indent)

        // Open the host — the view directive renders the child inline.
        composeTestRule.waitAndClickText(allNotesLabel)
        composeTestRule.waitAndClickText(title)
        composeTestRule.waitUntilAtLeastOneExists(hasText(firstChild, substring = true), 10_000)
        composeTestRule.waitUntilAtLeastOneExists(hasText(secondChild, substring = true), 10_000)

        // Focus the second child line in the EMBEDDED editor, then indent it
        // under the first via the command bar. This changes parentBranchId only;
        // the line text is unchanged, and the HOST note is never edited (so its
        // isSaved stays true — the A2 condition).
        composeTestRule.onNodeWithText(secondChild, substring = true).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.waitAndClickContentDescription(indentDesc)
        composeTestRule.waitForIdle()
        Log.i(TAG, "indented '$secondChild' under '$firstChild' in the embedded note")

        // Navigate away — this is the flush trigger (note switch / dispose).
        composeTestRule.waitAndClickText(allNotesLabel)

        // Assert the reparent actually reached Firestore: c2.parentNoteId == c1.
        // Pre-fix the flush skipped the save, so c2.parentNoteId stayed childRootId.
        val fs = FirebaseFirestore.getInstance()
        val finalParent = runBlocking {
            withTimeoutOrNull(15_000) {
                while (true) {
                    val snap = fs.collection("notes").document(c2Id).get().await()
                    val parent = snap.getString("parentNoteId")
                    if (parent == c1Id) return@withTimeoutOrNull parent
                    delay(200)
                }
                @Suppress("UNREACHABLE_CODE") null
            }
        }
        assertEquals(
            "Embedded indent did not persist on note switch — the flush dropped the " +
                "structural (parentBranchId) edit. c2.parentNoteId never became c1 " +
                "(host was clean, so this is the A1 text-gate / A2 isSaved-gate bug).",
            c1Id, finalParent,
        )
    }
}
