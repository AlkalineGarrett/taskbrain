package org.alkaline.taskbrain.ui.currentnote.gestures

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope

/**
 * A quick tap on a line's text, WITHOUT consuming the down — unlike `detectTapGestures`, which
 * consumes it. The editor's gesture handler (editorPointerInput) ignores a consumed down, so with
 * `detectTapGestures` a steady press never started its long-press timer and holding a finger on
 * text selected nothing (it only worked after the finger moved past touch slop).
 *
 * A tap is an up within the long-press timeout and touch slop: [onTap] runs and the up is consumed,
 * so the editor's handler drops the gesture as handled by a child. A longer press or a drag is left
 * entirely to the editor's handler (word selection, cursor drag, move drag).
 */
internal suspend fun PointerInputScope.detectLineTap(onTap: (Offset) -> Unit) = awaitEachGesture {
    awaitFirstDown(requireUnconsumed = false)
    val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
    if (up != null) {
        up.consume()
        onTap(up.position)
    }
}
