package org.alkaline.taskbrain.ui.currentnote.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.alkaline.taskbrain.data.FlattenGuardStore

/**
 * Flatten-guard counter badge in the status bar. Successor to the deleted
 * content-drop `ContentGuardFailureCounter`; unlike that (debug-only) this is a
 * LIVE user-facing guard, so it shows in **all builds** — but only once at least
 * one flatten has been detected (hidden at zero to avoid clutter in normal use).
 * "F{count}" = Flatten. Details + copy/clear live on the Admin screen.
 *
 * Cross-platform mirror: web/src/components/FlattenGuardCounter.tsx.
 */
@Composable
fun FlattenGuardCounter() {
    val count = FlattenGuardStore.count
    if (count == 0) return
    Box(
        modifier = Modifier
            .padding(horizontal = 4.dp)
            .background(color = Color(0xFFE65100), shape = RoundedCornerShape(12.dp))
            .defaultMinSize(minWidth = 24.dp)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "F$count",
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
