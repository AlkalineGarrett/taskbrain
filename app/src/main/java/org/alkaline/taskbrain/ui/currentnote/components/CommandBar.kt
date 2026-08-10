package org.alkaline.taskbrain.ui.currentnote.components

import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import org.alkaline.taskbrain.R
import org.alkaline.taskbrain.ui.currentnote.MoveButtonState

// Color constants for button states
private val EnabledTint = Color(0xFF616161)   // Dark gray
private val DisabledTint = Color(0xFFBDBDBD)  // Light gray
private val WarningTint = Color(0xFFFF9800)   // Orange

/**
 * A bottom toolbar with buttons for bullet/checkbox toggle, indent/unindent, move lines, paste, and alarm.
 */
@Composable
fun CommandBar(
    onToggleBullet: () -> Unit,
    onToggleCheckbox: () -> Unit,
    onIndent: () -> Unit,
    onUnindent: () -> Unit,
    indentState: MoveButtonState,
    unindentState: MoveButtonState,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    moveUpState: MoveButtonState,
    moveDownState: MoveButtonState,
    onRecycle: () -> Unit,
    recycleState: MoveButtonState,
    onPaste: (plainText: String, html: String?) -> Unit,
    isPasteEnabled: Boolean,
    onAddAlarm: () -> Unit,
    isAlarmEnabled: Boolean,
    onCopyReference: () -> Unit,
    onMarkCancelled: () -> Unit,
    modifier: Modifier = Modifier
) {
    var moreActionsOpen by remember { mutableStateOf(false) }
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xFFF5F5F5))
            .padding(vertical = 4.dp),
        // SpaceEvenly so adding/removing buttons re-balances the bar without
        // hand-tuning spacing and without the last button getting clipped.
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        // Bullet toggle button
        IconButton(
            onClick = onToggleBullet,
            modifier = Modifier.size(40.dp)
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_format_list_bulleted),
                contentDescription = stringResource(R.string.command_toggle_bullet),
                tint = EnabledTint,
                modifier = Modifier.size(24.dp)
            )
        }

        // Checkbox toggle button
        IconButton(
            onClick = onToggleCheckbox,
            modifier = Modifier.size(40.dp)
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_check_box_outline),
                contentDescription = stringResource(R.string.command_toggle_checkbox),
                tint = EnabledTint,
                modifier = Modifier.size(24.dp)
            )
        }

        // Unindent button
        IconButton(
            onClick = onUnindent,
            enabled = unindentState.isEnabled,
            modifier = Modifier.size(40.dp)
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_format_indent_decrease),
                contentDescription = stringResource(R.string.command_unindent),
                tint = if (unindentState.isEnabled) EnabledTint else DisabledTint,
                modifier = Modifier.size(24.dp)
            )
        }

        // Indent button
        IconButton(
            onClick = onIndent,
            enabled = indentState.isEnabled,
            modifier = Modifier.size(40.dp)
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_format_indent_increase),
                contentDescription = stringResource(R.string.command_indent),
                tint = if (indentState.isEnabled) EnabledTint else DisabledTint,
                modifier = Modifier.size(24.dp)
            )
        }

        // Move up button
        IconButton(
            onClick = onMoveUp,
            enabled = moveUpState.isEnabled,
            modifier = Modifier.size(40.dp)
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_arrow_up),
                contentDescription = stringResource(R.string.command_move_up),
                tint = when {
                    !moveUpState.isEnabled -> DisabledTint
                    moveUpState.isWarning -> WarningTint
                    else -> EnabledTint
                },
                modifier = Modifier.size(24.dp)
            )
        }

        // Move down button
        IconButton(
            onClick = onMoveDown,
            enabled = moveDownState.isEnabled,
            modifier = Modifier.size(40.dp)
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_arrow_down),
                contentDescription = stringResource(R.string.command_move_down),
                tint = when {
                    !moveDownState.isEnabled -> DisabledTint
                    moveDownState.isWarning -> WarningTint
                    else -> EnabledTint
                },
                modifier = Modifier.size(24.dp)
            )
        }

        // Recycle button
        IconButton(
            onClick = onRecycle,
            enabled = recycleState.isEnabled,
            modifier = Modifier.size(40.dp)
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_recycle),
                contentDescription = stringResource(R.string.command_recycle),
                tint = if (recycleState.isEnabled) EnabledTint else DisabledTint,
                modifier = Modifier.size(24.dp)
            )
        }

        // Paste button
        IconButton(
            onClick = {
                val clipText = clipboardManager.getText()?.text ?: ""
                if (clipText.isNotEmpty()) {
                    val nativeClip = (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                        ?.primaryClip?.getItemAt(0)
                    val htmlText = nativeClip?.htmlText
                    onPaste(clipText, htmlText)
                }
            },
            enabled = isPasteEnabled,
            modifier = Modifier.size(40.dp)
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_paste),
                contentDescription = stringResource(R.string.action_paste),
                tint = if (isPasteEnabled) EnabledTint else DisabledTint,
                modifier = Modifier.size(24.dp)
            )
        }

        // More-actions chevron — opens a vertical popup above the bar with
        // the secondary per-line actions (alarm, copy-reference). Replaces
        // the dedicated alarm button so the bar can grow without clipping.
        Box {
            IconButton(
                onClick = { moreActionsOpen = !moreActionsOpen },
                modifier = Modifier.size(40.dp)
            ) {
                // Closed → chevron points toward where the menu will open (up).
                // Open → chevron flips to point back toward the bar (down) as a
                // visual "tap me to close" cue.
                Icon(
                    painter = painterResource(
                        id = if (moreActionsOpen) R.drawable.ic_expand_more else R.drawable.ic_expand_less
                    ),
                    contentDescription = stringResource(R.string.command_more_actions),
                    tint = EnabledTint,
                    modifier = Modifier.size(24.dp)
                )
            }
            if (moreActionsOpen) {
                // focusable = false keeps the popup's window from stealing input
                // focus from the editor — otherwise the IME would collapse when
                // the popup opens and pop back up on dismiss.
                //
                // dismissOnClickOutside = false is required as well. With it on,
                // FLAG_NOT_TOUCH_MODAL still routes an outside tap to the popup
                // (which fires onDismissRequest) AND to the chevron (which
                // toggles back open) — so re-tapping the chevron made the popup
                // flash away and reappear. Turning it off makes the chevron's
                // toggle the sole state-mutator. Tradeoff: tapping outside the
                // popup no longer dismisses it; user closes via the chevron or
                // by selecting an item.
                Popup(
                    popupPositionProvider = MoreActionsPopupPositionProvider,
                    onDismissRequest = { moreActionsOpen = false },
                    properties = PopupProperties(focusable = false, dismissOnClickOutside = false)
                ) {
                    Column(
                        modifier = Modifier
                            .background(Color(0xFFF5F5F5))
                            .padding(vertical = 4.dp)
                    ) {
                        IconButton(
                            onClick = {
                                moreActionsOpen = false
                                onAddAlarm()
                            },
                            enabled = isAlarmEnabled,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_alarm),
                                contentDescription = stringResource(R.string.command_add_alarm),
                                tint = if (isAlarmEnabled) EnabledTint else DisabledTint,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                moreActionsOpen = false
                                onMarkCancelled()
                            },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_block),
                                contentDescription = stringResource(R.string.command_mark_cancelled),
                                tint = EnabledTint,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                moreActionsOpen = false
                                onCopyReference()
                            },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                painter = painterResource(id = R.drawable.ic_alternate_email),
                                contentDescription = stringResource(R.string.command_copy_line_reference),
                                tint = EnabledTint,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

// Places the popup so its bottom-right corner sits at the trigger's top-right corner —
// vertical icon stack rising upward from the chevron, right-aligned with it.
private val MoreActionsPopupPositionProvider = object : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset = IntOffset(
        x = anchorBounds.right - popupContentSize.width,
        y = anchorBounds.top - popupContentSize.height
    )
}
