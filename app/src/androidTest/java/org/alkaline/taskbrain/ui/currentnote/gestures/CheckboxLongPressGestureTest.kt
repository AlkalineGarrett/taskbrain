package org.alkaline.taskbrain.ui.currentnote.gestures

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.alkaline.taskbrain.data.LinePrefixes
import org.alkaline.taskbrain.ui.currentnote.EditorController
import org.alkaline.taskbrain.ui.currentnote.EditorState
import org.alkaline.taskbrain.ui.currentnote.rendering.HangingIndentEditor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Gesture coverage for the checkbox-vs-editor long-press collision.
 *
 * The bug: long-pressing a checkbox glyph selected the line's first word. The
 * editor's global gesture handler re-arms on any still-pressed, un-consumed move
 * (that's how content cursor-drag / long-press-to-select work); the checkbox prefix
 * Box only consumed the DOWN, so the editor re-armed on its un-consumed jitter moves
 * and fired its long-press-to-select. The fix makes the checkbox own its whole
 * gesture (consume every event) while the editor's re-arm stays intact for content.
 *
 * These render the real editor composable directly (no MainActivity / Firestore) so
 * assertions read [EditorController.hasSelection] / the seeded [EditorState] straight
 * off the state the gesture handler mutates.
 *
 * On the exact race: the shipped bug is a timing race between two ~500ms timers (the
 * checkbox's menu timer vs. the editor's re-arm select timer). It can't be forced
 * deterministically from a synthetic gesture — every attempt to reproduce the old
 * behavior (or the editor's re-arm-driven content selection) proved either vacuous or
 * flaky. So this locks the deterministic, non-racy part of the fix: a tap on the
 * checkbox is handled entirely by the checkbox's own gesture ([consumeUntilRelease]
 * swallows the release), toggling the glyph and never leaving a text selection. The
 * long-press-owns-the-gesture behavior and the reliable cursor-drag were verified
 * manually on-device.
 */
@RunWith(AndroidJUnit4::class)
class CheckboxLongPressGestureTest {

    @get:Rule
    val rule = createComposeRule()

    private fun render(text: String): EditorController {
        val state = EditorState()
        val controller = EditorController(state)
        // Seed one real branchId per line (structurally valid, stable effectiveId).
        state.initFromNoteLines(
            text.split("\n").mapIndexed { i, line -> line to listOf("seed$i") },
            preserveCursor = false,
        )
        rule.setContent {
            // wrapContentHeight Box → node bounds hug the single rendered line, so
            // `centerY` in performTouchInput lands on line 0.
            Box(Modifier.testTag("editor").fillMaxWidth()) {
                HangingIndentEditor(
                    text = text,
                    onTextChange = {},
                    state = state,
                    controller = controller,
                )
            }
        }
        rule.waitForIdle()
        return controller
    }

    /** Tapping the checkbox glyph toggles its state and never selects text. */
    @Test
    fun tapOnCheckboxTogglesAndDoesNotSelect() {
        val controller = render("${LinePrefixes.CHECKBOX_UNCHECKED}hello world")

        rule.onNodeWithTag("editor").performTouchInput { click(Offset(6f, centerY)) }
        rule.waitForIdle()

        assertTrue(
            "Tapping the checkbox should toggle ☐ → ☑",
            controller.state.lines[0].text.startsWith(LinePrefixes.CHECKBOX_CHECKED),
        )
        assertFalse("Tapping the checkbox must not select text", controller.hasSelection())
    }
}
