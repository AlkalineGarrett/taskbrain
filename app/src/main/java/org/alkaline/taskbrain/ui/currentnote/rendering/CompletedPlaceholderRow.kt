package org.alkaline.taskbrain.ui.currentnote.rendering

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import org.alkaline.taskbrain.R
import org.alkaline.taskbrain.ui.currentnote.EditorConfig

/**
 * Non-editable placeholder row shown when hidden lines are collapsed. Displays
 * "(N completed)" at the correct indent level using tab characters — or, in
 * [hopper] mode, "(N more)": a hopper hides everything beyond its next-N filter
 * (deferred UNCHECKED items as well as completed ones), so "completed" would be
 * wrong there.
 *
 * Renders structurally identical to a regular line so its height matches —
 * any extra padding here would cause the gutter to drift relative to the
 * editor lines as more placeholders accumulate.
 */
@Composable
fun CompletedPlaceholderRow(
    count: Int,
    future: Boolean = false,
    active: Boolean = false,
    scheduled: Boolean = true,
    onReveal: (() -> Unit)? = null,
    indentLevel: Int,
    textStyle: TextStyle,
    hopper: Boolean = false,
    isSelected: Boolean = false,
    onHeightMeasured: (Float) -> Unit = {},
) {
    val tabs = "\t".repeat(indentLevel)
    val label = if (future) R.string.future_count else if (active) R.string.active_count else if (onReveal != null) { if (scheduled) R.string.scheduled_hidden_count else R.string.completed_reveal_count } else if (hopper) R.string.hopper_more_count else R.string.completed_count
    BasicText(
        text = tabs + stringResource(label, count),
        style = textStyle.copy(color = if (future) colorResource(R.color.task_future) else Color.Gray),
        modifier = Modifier
            .then(if (onReveal != null) Modifier.clickable(onClick = onReveal) else Modifier)
            // Highlight when the collapsed block is inside a gutter selection, matching a
            // regular selected line. Wraps just the text (NOT fillMaxWidth) so it doesn't
            // draw a full-width bar to the right edge. Same SelectionColor as line selection.
            // Hopper placeholders ("(N more)") have no gutter selection, so never highlight.
            .then(if (isSelected && !hopper) Modifier.background(EditorConfig.SelectionColor) else Modifier)
            .onGloballyPositioned { coordinates ->
                onHeightMeasured(coordinates.size.height.toFloat())
            }
    )
}
