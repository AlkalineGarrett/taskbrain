package org.alkaline.taskbrain.ui.currentnote.rendering

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import org.alkaline.taskbrain.ui.currentnote.EditorConfig
import org.alkaline.taskbrain.ui.currentnote.ime.ViewIconColor
import kotlin.math.roundToInt

/**
 * The add-line ("+") rows of one editor, by where they sit in [container] (the editor's content
 * column). The circled "+" is drawn by [AddLineOverlay] over the whole column rather than inside
 * its thin row, because Compose only hit-tests a child within its parent's bounds — a circle
 * overhanging its row would ignore taps on the overhang. Rows register under a per-row token:
 * a row's gap index shifts as lines are inserted above it.
 */
internal class AddLineRows {
    var container: LayoutCoordinates? = null
    val rows = mutableStateMapOf<Any, Row>()

    data class Row(val gap: Int, val depth: Int, val center: Offset)
}

/**
 * The row for the add-line gap [gap] (see `addLineGaps`): a thin rule across the content. Its
 * circled "+" overhangs the rows above and below; [AddLineOverlay] draws it. Web: AddLineButton.tsx.
 */
@Composable
internal fun AddLineRow(gap: Int, depth: Int, rows: AddLineRows) {
    val token = remember { Any() }
    DisposableEffect(rows, token) { onDispose { rows.rows.remove(token) } }
    // The gap or depth can change while the row stays put (a line indented above it), which
    // fires no position callback — refresh them on every composition.
    val current by rememberUpdatedState(gap to depth)
    SideEffect {
        val row = rows.rows[token]
        if (row != null && (row.gap != gap || row.depth != depth)) rows.rows[token] = row.copy(gap = gap, depth = depth)
    }
    Box(
        Modifier
            .fillMaxWidth()
            .height(EditorConfig.AddLineRowHeight)
            .drawBehind {
                val y = size.height / 2
                drawLine(ViewIconColor.copy(alpha = 0.3f), Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
            }
            .onGloballyPositioned { coordinates ->
                val container = rows.container ?: return@onGloballyPositioned
                if (!container.isAttached) return@onGloballyPositioned
                // Relative to the content column, so scrolling doesn't change it (no recomposition).
                val center = container.localPositionOf(coordinates, Offset(coordinates.size.width / 2f, coordinates.size.height / 2f))
                val row = AddLineRows.Row(current.first, current.second, center)
                if (rows.rows[token] != row) rows.rows[token] = row
            },
    )
}

/** The circled "+" of every row in [rows], over the content column. Place it on top of that column, the same size. */
@Composable
internal fun AddLineOverlay(rows: AddLineRows, onAdd: (gap: Int, depth: Int) -> Unit, modifier: Modifier = Modifier) {
    Box(modifier) {
        // Top to bottom, so the semantics (accessibility) order matches the screen.
        for ((token, row) in rows.rows.entries.sortedBy { it.value.center.y }) key(token) {
            // A 32dp touch target around the 20dp circle.
            Box(
                Modifier
                    .offset { IntOffset((row.center.x - 16.dp.toPx()).roundToInt(), (row.center.y - 16.dp.toPx()).roundToInt()) }
                    .size(32.dp)
                    .clickable(interactionSource = null, indication = null) { onAdd(row.gap, row.depth) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.background)
                        .border(1.dp, ViewIconColor.copy(alpha = 0.6f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "Add line", tint = ViewIconColor, modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}
