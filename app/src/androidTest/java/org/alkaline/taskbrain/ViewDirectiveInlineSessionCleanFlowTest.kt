package org.alkaline.taskbrain

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.waitUntilAtLeastOneExists
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.runBlocking
import org.alkaline.taskbrain.EmulatorTestSupport.waitAndClickText
import org.alkaline.taskbrain.EmulatorTestSupport.waitForNoteInStore
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.saverefactor.SaveRefactorTestSupport.writeAsOtherClient
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Regression pin for commit 581c5a1 — "Directive coloring consistency,
 * inline editor in flight fix".
 *
 * Surface this test exercises: a parent note's view directive renders a
 * multi-line child note inline; the child's [InlineEditSession] is
 * created by `ensureSessionsForNotes` from the directive evaluation.
 * The session's `originalContent` must match the editor's
 * `editorState.text` (the joined-lines content), NOT the raw Firestore
 * field `note.content` (which is first-line-only per the foundational
 * invariant). The post-save `LaunchedEffect` reload in
 * `ViewDirectiveContent.kt` must also compare against (and write back)
 * the same shape — otherwise a successful save's `markSaved` triggers
 * a spurious reload that can drop in-progress edits.
 *
 * What's pinned end-to-end here:
 *   - The directive evaluation pipeline (find → ViewVal → viewNotes)
 *     produces a Note whose `content` is the reconstructed multi-line
 *     content (not first-line-only).
 *   - Opening the host renders the multi-line child correctly inline
 *     (proves reconstruction + view directive eval work together).
 *   - The child's data in `NoteStore` is unchanged after navigating
 *     into and out of the host. The Bug A regression causes
 *     `dirtySessions=N` on every save with N being the count of
 *     view-rendered notes; this test wouldn't trigger save, but the
 *     simple structural check confirms the directive isn't producing
 *     a corrupt view of the child.
 *
 * The detailed unit-test mirror lives in `InlineEditSessionTest`
 * (`ensureSessionsForNotes creates non-dirty session for multi-line note`).
 * The data-layer content-shape invariant lives in `NoteStoreTest`
 * (`getRawNoteById content is first line only`, etc.). Together these
 * cover the contract at three layers: data semantics, session
 * construction, and the rendered view.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ViewDirectiveInlineSessionCleanFlowTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    companion object {
        @JvmStatic
        @BeforeClass
        fun classSetUp() = EmulatorTestSupport.requireEmulatorAndSignIn()
    }

    @Test
    fun viewDirectiveRendersMultiLineChildInlineWithoutCorruption() {
        val ts = System.currentTimeMillis()
        val marker = "marker-$ts"
        val title = "view-host-$ts"
        val secondLine = "second-line-$ts"
        val thirdLine = "third-line-$ts"
        val fourthLine = "fourth-line-$ts"

        val hostId = "ext_${UUID.randomUUID()}"
        val directiveLineId = "ext_${UUID.randomUUID()}"
        val childParentId = "ext_${UUID.randomUUID()}"
        val childLine1Id = "ext_${UUID.randomUUID()}"
        val childLine2Id = "ext_${UUID.randomUUID()}"
        val childLine3Id = "ext_${UUID.randomUUID()}"

        runBlocking {
            val uid = FirebaseAuth.getInstance().currentUser!!.uid

            // Multi-line child note that matches the view directive. The
            // parent doc's `content` field is the first line only —
            // exactly the Firestore-stored shape that triggered Bug A.
            writeAsOtherClient(noteId = childLine1Id, userId = uid, content = secondLine,
                parentNoteId = childParentId, rootNoteId = childParentId)
            writeAsOtherClient(noteId = childLine2Id, userId = uid, content = thirdLine,
                parentNoteId = childParentId, rootNoteId = childParentId)
            writeAsOtherClient(noteId = childLine3Id, userId = uid, content = fourthLine,
                parentNoteId = childParentId, rootNoteId = childParentId)
            writeAsOtherClient(
                noteId = childParentId,
                userId = uid,
                content = marker,
                containedNotes = listOf(childLine1Id, childLine2Id, childLine3Id),
            )

            writeAsOtherClient(
                noteId = directiveLineId,
                userId = uid,
                content = "[view find(name: pattern(\"$marker\"))]",
                parentNoteId = hostId,
                rootNoteId = hostId,
            )
            writeAsOtherClient(
                noteId = hostId,
                userId = uid,
                content = title,
                containedNotes = listOf(directiveLineId),
            )
        }

        composeTestRule.waitForNoteInStore(hostId)
        composeTestRule.waitForNoteInStore(directiveLineId)
        composeTestRule.waitForNoteInStore(childParentId)
        composeTestRule.waitForNoteInStore(childLine1Id)
        composeTestRule.waitForNoteInStore(childLine2Id)
        composeTestRule.waitForNoteInStore(childLine3Id)

        val activity = composeTestRule.activity
        val allNotesLabel = activity.getString(R.string.title_note_list)

        composeTestRule.waitAndClickText(allNotesLabel)
        composeTestRule.waitAndClickText(title)

        // The view directive renders the child note inline. All three
        // body lines must be visible. Bug A doesn't directly remove them
        // from the rendered output, but if `ensureSessionsForNotes` or
        // the post-save sync ever blew away the editor state (Bug B's
        // tail), the body lines would disappear.
        composeTestRule.waitUntilAtLeastOneExists(hasText(marker, substring = true), 10_000)
        composeTestRule.waitUntilAtLeastOneExists(hasText(secondLine, substring = true), 10_000)
        composeTestRule.waitUntilAtLeastOneExists(hasText(thirdLine, substring = true), 10_000)
        composeTestRule.waitUntilAtLeastOneExists(hasText(fourthLine, substring = true), 10_000)
        composeTestRule.onNodeWithText(secondLine, substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText(thirdLine, substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText(fourthLine, substring = true).assertIsDisplayed()

        // Navigate away and back. The reload comes from NoteStore. With
        // the regression, the post-save LaunchedEffect cycle ran an
        // initFromNoteLines whose comparison and sync used the wrong
        // content shape — under repeat navigation this could leave the
        // session in an inconsistent state. We check the data layer is
        // unchanged through the round-trip.
        composeTestRule.waitAndClickText(allNotesLabel)
        composeTestRule.waitAndClickText(title)
        composeTestRule.waitUntilAtLeastOneExists(hasText(secondLine, substring = true), 10_000)

        val rawAfter = NoteStore.getRawNoteById(childParentId)
        assert(rawAfter?.content == marker) {
            "Child parent doc's content (first-line Firestore field) was mutated " +
                "by view-directive rendering. Expected '$marker' but got '${rawAfter?.content}'. " +
                "This would happen if the post-save sync wrote " +
                "editorState.text back to NoteStore.updateNote() with the wrong shape."
        }
        val reconstructed = NoteStore.getNoteById(childParentId)
        assert(reconstructed?.content == "$marker\n$secondLine\n$thirdLine\n$fourthLine") {
            "Reconstructed child content drifted from the seeded state. " +
                "Got '${reconstructed?.content}'."
        }
    }
}
