package org.alkaline.taskbrain.ui.currentnote

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

/**
 * Owns [displayedNoteId] — the note currently shown in the editor — and the two
 * effects that keep it in sync with navigation and the ViewModel:
 *
 *  - When the navigation argument [initialNoteId] changes, adopt it (skipping
 *    null transitions to avoid flashing empty content during navigation).
 *  - When the route did not pass a noteId, adopt a note the ViewModel resolved
 *    itself ([CurrentNote.resolvedByViewModel]: the remembered last-viewed note, or
 *    the stale-prefs fallback's fresh note). Never adopt the ViewModel echoing a note
 *    this screen requested: the two copies then fed each other and swapped every frame.
 */
/**
 * The ViewModel's current note and where it came from: [resolvedByViewModel] when the ViewModel
 * chose it itself (the remembered last-viewed note, or a fresh note replacing an unreadable
 * remembered one), false when it is loading a note the screen asked for.
 */
data class CurrentNote(val id: String?, val resolvedByViewModel: Boolean)

/** The note id the screen should adopt from the ViewModel, or null to keep its own. */
internal fun adoptViewModelNote(initialNoteId: String?, displayed: String?, viewModelNote: CurrentNote?): String? =
    if (initialNoteId == null && viewModelNote?.id != null && (viewModelNote.resolvedByViewModel || displayed == null)) viewModelNote.id
    else null

@Composable
fun rememberDisplayedNoteId(
    initialNoteId: String?,
    currentNote: CurrentNote?,
): MutableState<String?> {
    val displayedNoteId = remember { mutableStateOf(initialNoteId) }

    LaunchedEffect(initialNoteId) {
        if (initialNoteId != null && initialNoteId != displayedNoteId.value) {
            displayedNoteId.value = initialNoteId
        }
    }

    LaunchedEffect(currentNote) {
        adoptViewModelNote(initialNoteId, displayedNoteId.value, currentNote)?.let { displayedNoteId.value = it }
    }

    return displayedNoteId
}

/**
 * Pushes the previous tab's editor text to NoteStore the moment [displayedNoteId]
 * changes, so the next composition reads the user's latest edits rather than the
 * stale branches that NoteStore would otherwise return.
 *
 * The [SideEffect] writes [currentContent]/[displayedNoteId] into the prev refs
 * AFTER each composition. The displayedNoteId-keyed [remember] runs BEFORE the
 * SideEffect on a tab switch, so the refs still hold the previous values when
 * the push decision is made.
 */
@Composable
fun PushPreviousTabContentOnSwitch(
    displayedNoteId: String?,
    currentContent: String,
    onPush: (noteId: String, content: String) -> Unit,
) {
    val prevContentRef = remember { mutableStateOf("") }
    val prevNoteIdRef = remember { mutableStateOf<String?>(null) }
    SideEffect {
        prevContentRef.value = currentContent
        prevNoteIdRef.value = displayedNoteId
    }
    remember(displayedNoteId) {
        val prevId = prevNoteIdRef.value
        val prevContent = prevContentRef.value
        if (prevId != null && prevId != displayedNoteId && prevContent.isNotEmpty()) {
            onPush(prevId, prevContent)
        }
        Unit
    }
}
