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
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import org.alkaline.taskbrain.R
import org.alkaline.taskbrain.data.CollapsibleBand

/**
 * Shared caret for collapsed summaries and the first row of expanded bands. Sized to one text
 * line of [textStyle] so it never makes its row taller than a plain line: a band toggle must not
 * shift the rows below (web: the caret and summary row are both exactly 1.5rem).
 */
@Composable
internal fun BandCaret(band: CollapsibleBand, expanded: Boolean, onToggle: () -> Unit, textStyle: TextStyle, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val size = remember(textStyle, density) { with(density) { measurer.measure("Ag", textStyle).size.height.toDp() } }
    val name = stringResource(when (band) {
        CollapsibleBand.Future -> R.string.band_future
        CollapsibleBand.Hidden -> R.string.band_hidden
        CollapsibleBand.Completed -> R.string.band_completed
    })
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = stringResource(if (expanded) R.string.collapse_band else R.string.expand_band, name),
        modifier = modifier.size(size).clickable(onClick = onToggle).rotate(if (expanded) 90f else 0f))
}
