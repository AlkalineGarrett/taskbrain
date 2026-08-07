package org.alkaline.taskbrain.ui.currentnote.rendering

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import org.alkaline.taskbrain.R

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
    indentLevel: Int,
    textStyle: TextStyle,
    hopper: Boolean = false,
    onHeightMeasured: (Float) -> Unit = {},
) {
    val tabs = "\t".repeat(indentLevel)
    val label = if (hopper) R.string.hopper_more_count else R.string.completed_count
    BasicText(
        text = tabs + stringResource(label, count),
        style = textStyle.copy(color = Color.Gray),
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coordinates ->
                onHeightMeasured(coordinates.size.height.toFloat())
            }
    )
}
