package org.alkaline.taskbrain.ui.currentnote.rendering

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.alkaline.taskbrain.R
import org.alkaline.taskbrain.data.CollapsibleBand

/** Shared caret for collapsed summaries and the first row of expanded bands. */
@Composable
internal fun BandCaret(band: CollapsibleBand, expanded: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val name = stringResource(when (band) {
        CollapsibleBand.Future -> R.string.band_future
        CollapsibleBand.Hidden -> R.string.band_hidden
        CollapsibleBand.Completed -> R.string.band_completed
    })
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = stringResource(if (expanded) R.string.collapse_band else R.string.expand_band, name),
        modifier = modifier.size(24.dp).clickable(onClick = onToggle).rotate(if (expanded) 90f else 0f))
}
