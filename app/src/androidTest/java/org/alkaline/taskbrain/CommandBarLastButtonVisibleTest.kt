package org.alkaline.taskbrain

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.alkaline.taskbrain.ui.currentnote.MoveButtonState
import org.alkaline.taskbrain.ui.currentnote.components.CommandBar
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Regression guard for the CommandBar bottom toolbar: when the recycle
 * button was added, the alarm button (the rightmost button) fell off the
 * right edge on a ~393dp-wide phone (Pixel 5 / 4a / 3a class). This test
 * mounts the CommandBar inside a fixed-width box that matches that screen
 * size and asserts the alarm button does not extend past the box's right
 * edge.
 *
 * The fixed-width container is essential: the default AVD profile is wide
 * enough (~411dp) that the pre-fix bar barely fit, so a full-app
 * instrumentation test would have passed even on the bug.
 */
class CommandBarLastButtonVisibleTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun alarmButtonIsFullyWithinNarrowestSupportedScreen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alarmLabel = context.getString(R.string.command_add_alarm)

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
                    onMoveUp = {},
                    onMoveDown = {},
                    moveUpState = MoveButtonState(isEnabled = true, isWarning = false),
                    moveDownState = MoveButtonState(isEnabled = true, isWarning = false),
                    onRecycle = {},
                    recycleState = MoveButtonState(isEnabled = true, isWarning = false),
                    onPaste = { _, _ -> },
                    isPasteEnabled = true,
                    onAddAlarm = {},
                    isAlarmEnabled = true,
                )
            }
        }

        composeRule.onNodeWithContentDescription(alarmLabel).assertIsDisplayed()

        // Two bounds checks because each catches a different overflow mode:
        //   - SpaceEvenly (current): if buttons don't fit, Compose places
        //     them at their fixed 40dp width and the last one extends past
        //     the row's right edge. boundsInRoot.right > rootBounds.right.
        //   - spacedBy (previous, buggy): Row clamps the last child's max
        //     width to whatever space remained, so the alarm button's
        //     reported width comes back smaller than the expected 40dp.
        // Keep both so either future regression is caught.
        val rootBounds = composeRule.onRoot().fetchSemanticsNode().boundsInRoot
        val alarmBounds = composeRule.onNodeWithContentDescription(alarmLabel)
            .fetchSemanticsNode().boundsInRoot
        val density = context.resources.displayMetrics.density
        val expectedButtonWidthPx = 40f * density

        assertTrue(
            "Alarm button right edge (${alarmBounds.right}) extends past the " +
                "393dp container's right edge (${rootBounds.right}). The bar " +
                "overflows on Pixel 5–class phones.",
            alarmBounds.right <= rootBounds.right
        )
        assertTrue(
            "Alarm button width ${alarmBounds.width}px is less than expected " +
                "${expectedButtonWidthPx}px (40dp at density $density). Row is " +
                "clamping the last child — bar overflows on Pixel 5–class phones.",
            alarmBounds.width >= expectedButtonWidthPx - 0.5f
        )
    }
}
