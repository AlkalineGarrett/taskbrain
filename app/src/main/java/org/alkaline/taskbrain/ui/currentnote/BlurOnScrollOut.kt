package org.alkaline.taskbrain.ui.currentnote

import androidx.compose.ui.focus.FocusManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * Shared blur-on-scroll-out tail for both editors — the main editor
 * ([org.alkaline.taskbrain.ui.currentnote.rendering.HangingIndentEditor]) and the
 * embedded view-directive editor
 * ([org.alkaline.taskbrain.ui.currentnote.ime.InlineNoteEditor]).
 *
 * Given a [visibility] flow (`true` = the focused line is within the viewport),
 * clears focus — dismissing the soft keyboard and, crucially, removing the
 * `verticalScroll` focus magnet — once the focused line has been continuously out
 * of view for [debounceMs].
 *
 * The debounce ([delay] under [collectLatest]) lets a keyboard-driven transient
 * hide settle: tapping a line near the bottom pops the keyboard, which shrinks the
 * viewport and momentarily pushes the just-focused line off-screen before Compose
 * scrolls it back. A returning `true` emission cancels the pending blur; a real
 * scroll-away stays hidden and blurs. [skipBlur] suppresses the blur while a
 * directive edit-row owns focus — its separately-focused field would otherwise
 * lose the keyboard ("tap directive → keyboard pops up then collapses").
 *
 * Detection (the [visibility] flow itself) stays per-surface: the main editor
 * computes it from its own `ScrollState` + `lineLayoutCache` y-offset math, the
 * embedded editor from the focused line's `boundsInWindow` clip test (its layout
 * cache is in a different coordinate space). Only the debounce/edge/guard/clear
 * tail is shared here. See `docs/main-vs-inline-editor.md`.
 */
suspend fun Flow<Boolean>.collectBlurOnScrollOut(
    focusManager: FocusManager,
    skipBlur: () -> Boolean,
    debounceMs: Long = 450,
) {
    distinctUntilChanged().collectLatest { visible ->
        if (!visible) {
            delay(debounceMs)
            if (skipBlur()) return@collectLatest
            focusManager.clearFocus()
        }
    }
}
