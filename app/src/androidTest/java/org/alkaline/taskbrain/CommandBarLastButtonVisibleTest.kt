package org.alkaline.taskbrain

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.alkaline.taskbrain.ui.currentnote.MoveButtonState
import org.alkaline.taskbrain.ui.currentnote.components.CommandBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Regression guard for the CommandBar bottom toolbar: when new buttons are
 * added, the last button (the more-actions chevron) must remain fully within
 * a ~393dp-wide phone (Pixel 5 / 4a / 3a class). This test mounts the
 * CommandBar inside a fixed-width box that matches that screen size and
 * asserts the chevron does not overflow.
 *
 * Also covers the chevron popup wiring: tapping the chevron opens a vertical
 * popup containing the alarm + copy-line-reference icon buttons; tapping
 * either fires its callback.
 *
 * The fixed-width container is essential — the default AVD profile is wider
 * (~411dp) than the narrowest supported screen, so a full-app instrumentation
 * test could pass even on the overflow bug.
 */
class CommandBarLastButtonVisibleTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun assertAbsent(contentDescription: String) {
        assertEquals(
            0,
            composeRule.onAllNodesWithContentDescription(contentDescription).fetchSemanticsNodes().size
        )
    }

    private fun mountCommandBar(
        onAddAlarm: () -> Unit = {},
        onCopyReference: () -> Unit = {},
    ) {
        composeRule.setContent {
            // 393dp = Pixel 5 / 4a / 3a width — the narrowest screen segment
            // we expect to support. requiredWidth forces the constraint even
            // if the host device is wider.
            Box(modifier = Modifier.requiredWidth(393.dp)) {
                CommandBar(
                    onToggleBullet = {},
                    onToggleCheckbox = {},
                    onIndent = {},
                    onUnindent = {},
                    indentState = MoveButtonState(isEnabled = true, isWarning = false),
                    unindentState = MoveButtonState(isEnabled = true, isWarning = false),
                    onMoveUp = {},
                    onMoveDown = {},
                    moveUpState = MoveButtonState(isEnabled = true, isWarning = false),
                    moveDownState = MoveButtonState(isEnabled = true, isWarning = false),
                    onRecycle = {},
                    recycleState = MoveButtonState(isEnabled = true, isWarning = false),
                    onPaste = { _, _ -> },
                    isPasteEnabled = true,
                    onAddAlarm = onAddAlarm,
                    isAlarmEnabled = true,
                    onCopyReference = onCopyReference,
                    onMarkCancelled = {},
                )
            }
        }
    }

    @Test
    fun chevronIsFullyWithinNarrowestSupportedScreen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val chevronLabel = context.getString(R.string.command_more_actions)

        mountCommandBar()

        composeRule.onNodeWithContentDescription(chevronLabel).assertIsDisplayed()

        // Two bounds checks because each catches a different overflow mode:
        //   - SpaceEvenly (current): if buttons don't fit, Compose places
        //     them at their fixed 40dp width and the last one extends past
        //     the row's right edge. boundsInRoot.right > rootBounds.right.
        //   - spacedBy (previous, buggy): Row clamps the last child's max
        //     width to whatever space remained, so the reported width comes
        //     back smaller than the expected 40dp.
        // Keep both so either future regression is caught.
        val rootBounds = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val chevronBounds = composeRule.onNodeWithContentDescription(chevronLabel)
            .fetchSemanticsNode().boundsInRoot
        val density = context.resources.displayMetrics.density
        val expectedButtonWidthPx = 40f * density

        assertTrue(
            "Chevron right edge (${chevronBounds.right}) extends past the " +
                "393dp container's right edge (${rootBounds.right}). The bar " +
                "overflows on Pixel 5–class phones.",
            chevronBounds.right <= rootBounds.right
        )
        assertTrue(
            "Chevron width ${chevronBounds.width}px is less than expected " +
                "${expectedButtonWidthPx}px (40dp at density $density). Row is " +
                "clamping the last child — bar overflows on Pixel 5–class phones.",
            chevronBounds.width >= expectedButtonWidthPx - 0.5f
        )
    }

    @Test
    fun chevronPopupFiresAlarmAndCopyReferenceCallbacks() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val chevronLabel = context.getString(R.string.command_more_actions)
        val alarmLabel = context.getString(R.string.command_add_alarm)
        val copyReferenceLabel = context.getString(R.string.command_copy_line_reference)

        var alarmInvocations = 0
        var copyInvocations = 0

        mountCommandBar(
            onAddAlarm = { alarmInvocations++ },
            onCopyReference = { copyInvocations++ },
        )

        // Popup closed initially — the alarm + copy-reference items aren't in the tree.
        assertAbsent(alarmLabel)
        assertAbsent(copyReferenceLabel)

        // Open the popup.
        composeRule.onNodeWithContentDescription(chevronLabel).performClick()
        composeRule.onNodeWithContentDescription(alarmLabel).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(copyReferenceLabel).assertIsDisplayed()

        // Tap alarm — it should fire and dismiss the popup.
        composeRule.onNodeWithContentDescription(alarmLabel).performClick()
        assertEquals(1, alarmInvocations)
        assertAbsent(alarmLabel)

        // Re-open and tap copy-reference.
        composeRule.onNodeWithContentDescription(chevronLabel).performClick()
        composeRule.onNodeWithContentDescription(copyReferenceLabel).performClick()
        assertEquals(1, copyInvocations)
        assertAbsent(copyReferenceLabel)
    }
}
