package org.alkaline.taskbrain.ui.currentnote.ime

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.alkaline.taskbrain.dsl.runtime.values.ButtonVal
import org.alkaline.taskbrain.dsl.ui.ButtonExecutionState

private val ButtonMinHeight = 32.dp
private val ButtonCornerRadius = 4.dp
private val ButtonIconSize = 16.dp
private val ButtonBackground = Color(0xFF2196F3)
// Grayed-out while the action runs (with the spinner + disabled click).
private val ButtonLoadingBackground = Color(0xFF9E9E9E)
// Result-badge colors (green check / red cross) — the button background itself
// stays blue; the outcome shows as a persistent corner badge instead.
private val ButtonSuccessBackground = Color(0xFF4CAF50)
private val ButtonErrorBackground = Color(0xFFF44336)
private val ButtonContentColor = Color.White
private val BadgeSize = 15.dp
private val BadgeGlyphSize = 11.dp
private val BadgeCornerOffset = 4.dp

/**
 * Button directive rendered as an interactive button with settings icon.
 * Shows the button label and executes the action when clicked.
 * Displays error message below the button if execution failed.
 */
@Composable
internal fun ButtonDirectiveInlineContent(
    buttonVal: ButtonVal,
    directiveKey: String,
    sourceText: String,
    executionState: ButtonExecutionState,
    errorMessage: String? = null,
    onButtonClick: () -> Unit,
    onEditDirective: () -> Unit
) {
    // The background only changes while loading (gray). Success/error keep the
    // normal blue and show their outcome as a persistent corner badge instead.
    val backgroundColor = if (executionState == ButtonExecutionState.LOADING) {
        ButtonLoadingBackground
    } else {
        ButtonBackground
    }

    val isEnabled = executionState != ButtonExecutionState.LOADING

    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          // Wrapper so a result badge can overhang the button's upper-right corner.
          Box {
            // The clickable button
            Box(
                modifier = Modifier
                    .height(ButtonMinHeight)
                    .background(
                        color = backgroundColor,
                        shape = RoundedCornerShape(ButtonCornerRadius)
                    )
                    .clickable(enabled = isEnabled) { onButtonClick() }
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                // Keep the label (and button size) constant across states; only the
                // leading glyph swaps between the play icon and the loading spinner,
                // both sized to [ButtonIconSize], so the button doesn't resize on tap.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (executionState == ButtonExecutionState.LOADING) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(ButtonIconSize),
                            color = ButtonContentColor,
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = ButtonContentColor,
                            modifier = Modifier.size(ButtonIconSize)
                        )
                    }
                    Text(
                        text = buttonVal.label,
                        color = ButtonContentColor,
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
            }

            // Persistent result badge: green check on success, red cross on error.
            // Stays until the note is left or the button is tapped again (→ LOADING,
            // which drops the badge). Overhangs the button's upper-right corner.
            if (executionState == ButtonExecutionState.SUCCESS ||
                executionState == ButtonExecutionState.ERROR) {
                val isSuccess = executionState == ButtonExecutionState.SUCCESS
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = BadgeCornerOffset, y = -BadgeCornerOffset)
                        .size(BadgeSize)
                        .background(
                            if (isSuccess) ButtonSuccessBackground else ButtonErrorBackground,
                            CircleShape,
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isSuccess) Icons.Default.Check else Icons.Default.Close,
                        contentDescription = if (isSuccess) "Succeeded" else "Failed",
                        tint = ButtonContentColor,
                        modifier = Modifier.size(BadgeGlyphSize)
                    )
                }
            }
          }

            // Settings icon to edit the directive
            IconButton(
                onClick = onEditDirective,
                modifier = Modifier
                    .size(ViewEditButtonSize)
                    .padding(start = 4.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = "Edit button directive",
                    tint = ViewIndicatorColor,
                    modifier = Modifier.size(ViewEditIconSize)
                )
            }
        }

        if (errorMessage != null) {
            Text(
                text = errorMessage,
                color = ButtonErrorBackground,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}
