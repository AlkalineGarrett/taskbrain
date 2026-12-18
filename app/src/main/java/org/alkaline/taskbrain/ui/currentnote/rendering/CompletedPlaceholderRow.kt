package org.alkaline.taskbrain.ui.currentnote.rendering

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import org.alkaline.taskbrain.R
import org.alkaline.taskbrain.ui.currentnote.EditorConfig

/** Collapsed band summary. The trailing chevron toggles persistent contextual collapse. */
@Composable
fun CompletedPlaceholderRow(
    count: Int,
    future: Boolean = false,
    scheduled: Boolean = true,
    onToggle: (() -> Unit)? = null,
    indentLevel: Int,
    textStyle: TextStyle,
    hopper: Boolean = false,
    isSelected: Boolean = false,
    onHeightMeasured: (Float) -> Unit = {},
) {
    val label = when {
        future -> R.string.future_count
        onToggle != null -> if (scheduled) R.string.scheduled_hidden_count else R.string.completed_band_count
        hopper -> R.string.hopper_more_count
        else -> R.string.completed_count
    }
    val color = if (future) colorResource(R.color.task_future) else Color.Gray
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()
        .then(if (isSelected && !hopper) Modifier.background(EditorConfig.SelectionColor) else Modifier)
        .onGloballyPositioned { onHeightMeasured(it.size.height.toFloat()) }) {
        BasicText("\t".repeat(indentLevel) + stringResource(label, count), style = textStyle.copy(color = color),
            modifier = Modifier.weight(1f).padding(start = org.alkaline.taskbrain.ui.currentnote.EditorConfig.ContentStartGap))
        if (onToggle != null) BandCaret(
            if (future) org.alkaline.taskbrain.data.CollapsibleBand.Future else if (scheduled) org.alkaline.taskbrain.data.CollapsibleBand.Hidden else org.alkaline.taskbrain.data.CollapsibleBand.Completed,
            expanded = false, onToggle = onToggle, textStyle = textStyle)
    }
}
