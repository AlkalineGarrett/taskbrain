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
import org.alkaline.taskbrain.data.StructuralMismatchStore

/**
 * Phase 6 real-data diagnostic badge (debug builds only), shown left of Undo in
 * the status bar. Black when zero, red when any `parentBranchId` drift has been
 * recorded this-or-a-prior session. Details + copy live on the Admin screen.
 *
 * Cross-platform mirror: web/src/components/StructuralMismatchCounter.tsx.
 */
@Composable
fun StructuralMismatchCounter() {
    if (!BuildConfig.DEBUG) return
    val count = StructuralMismatchStore.distinctCount
    Box(
        modifier = Modifier
            .padding(horizontal = 4.dp)
            .background(
                color = if (count > 0) Color(0xFFC62828) else Color.Black,
                shape = RoundedCornerShape(12.dp),
            )
            .defaultMinSize(minWidth = 24.dp)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            // "H" = Hopper Phase 6 structural mismatches, to disambiguate from
            // the adjacent content-loss-guard ("L") badge.
            text = "H$count",
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
