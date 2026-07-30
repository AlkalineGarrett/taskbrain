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
import org.alkaline.taskbrain.BuildConfig
import org.alkaline.taskbrain.data.ContentGuardFailureStore

/**
 * Content-drop guard failure badge (debug builds only), shown left of the
 * structural-mismatch badge in the status bar. Black when zero, amber when any
 * guard abort has been recorded this-or-a-prior session (amber, not the
 * mismatch badge's red, so the two are distinguishable at a glance). Details +
 * copy live on the Admin screen.
 *
 * Cross-platform mirror: web/src/components/ContentGuardFailureCounter.tsx.
 */
@Composable
fun ContentGuardFailureCounter() {
    if (!BuildConfig.DEBUG) return
    val count = ContentGuardFailureStore.count
    Box(
        modifier = Modifier
            .padding(horizontal = 4.dp)
            .background(
                color = if (count > 0) Color(0xFFE65100) else Color.Black,
                shape = RoundedCornerShape(12.dp),
            )
            .defaultMinSize(minWidth = 24.dp)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            // "L" = content-Loss guard failures, to disambiguate from the
            // adjacent Hopper structural-mismatch ("H") badge.
            text = "L$count",
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
