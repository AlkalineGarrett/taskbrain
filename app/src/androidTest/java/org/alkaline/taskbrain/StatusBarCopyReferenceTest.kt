package org.alkaline.taskbrain

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import org.alkaline.taskbrain.ui.currentnote.UnifiedSaveStatus
import org.alkaline.taskbrain.ui.currentnote.components.NoteMenuActions
import org.alkaline.taskbrain.ui.currentnote.components.StatusBar
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals

class StatusBarCopyReferenceTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun copyReferenceLabel(): String =
        InstrumentationRegistry.getInstrumentation().targetContext
            .getString(R.string.action_copy_reference)

    private fun moreOptionsLabel(): String =
        InstrumentationRegistry.getInstrumentation().targetContext
            .getString(R.string.action_more_options)

    private fun renderStatusBar(onCopyReferenceClick: (() -> Unit)?) {
        composeRule.setContent {
            StatusBar(
                saveStatus = UnifiedSaveStatus.Idle,
                onSaveClick = {},
                menu = NoteMenuActions(onCopyReferenceClick = onCopyReferenceClick),
                showOfflineIcon = false,
            )
        }
        composeRule.onNodeWithContentDescription(moreOptionsLabel()).performClick()
    }

    @Test
    fun copyReferenceItemHidden_whenCallbackNotProvided() {
        renderStatusBar(onCopyReferenceClick = null)
        composeRule.onAllNodesWithText(copyReferenceLabel()).assertCountEquals(0)
    }

    @Test
    fun copyReferenceItemRenders_whenCallbackProvided() {
        renderStatusBar(onCopyReferenceClick = {})
        composeRule.onNodeWithText(copyReferenceLabel()).assertIsDisplayed()
    }

    @Test
    fun copyReferenceItemClick_invokesCallbackAndClosesMenu() {
        var invocations = 0
        renderStatusBar(onCopyReferenceClick = { invocations += 1 })
        composeRule.onNodeWithText(copyReferenceLabel()).performClick()
        assertEquals(1, invocations)
        composeRule.onAllNodesWithText(copyReferenceLabel()).assertCountEquals(0)
    }
}
