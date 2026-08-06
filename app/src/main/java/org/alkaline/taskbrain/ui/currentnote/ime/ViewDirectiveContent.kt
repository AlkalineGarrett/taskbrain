package org.alkaline.taskbrain.ui.currentnote.ime

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.alkaline.taskbrain.data.Note
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.dsl.runtime.values.ViewVal
import org.alkaline.taskbrain.dsl.ui.DirectiveEditRow
import org.alkaline.taskbrain.ui.currentnote.EditorConfig
import org.alkaline.taskbrain.ui.currentnote.EditorId
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils
import org.alkaline.taskbrain.ui.currentnote.LocalInlineEditState
import org.alkaline.taskbrain.ui.currentnote.LocalSaveInFlight
import org.alkaline.taskbrain.ui.currentnote.LocalSelectionCoordinator

// Inter-note divider uses the same purple accent as the view's icons —
// they're conceptually the same "this is view-themed" cue.
private val ViewDividerColor: Color = ViewIconColor

/**
 * Content from a view directive, rendered inline with inline editing support.
 * Shows the viewed notes' content with a subtle left border indicator.
 *
 * Features:
 * - Edit button at top-right to open directive editor overlay
 * - Each note section is independently editable inline
 * - Notes are separated by "---" dividers (non-editable)
 * - Saves on blur (when focus leaves the editable section)
 */
@Composable
internal fun ViewDirectiveInlineContent(
    viewVal: ViewVal,
    displayText: String,
    directiveKey: String,
    sourceText: String,
    textStyle: TextStyle,
    isDirectiveExpanded: Boolean,
    directiveError: String?,
    directiveWarning: String?,
    onNoteTap: (noteId: String, noteContent: String) -> Unit,
    onEditDirective: () -> Unit,
    onOpenNote: ((noteId: String) -> Unit)? = null,
    onDirectiveRefresh: ((newText: String) -> Unit)?,
    onDirectiveConfirm: ((newText: String) -> Unit)?,
    onDirectiveCancel: (() -> Unit)?
) {
    val notes = viewVal.notes
    val renderedContents = viewVal.renderedContents

    var editingNoteIndex by remember { mutableStateOf<Int?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .viewIndicator(ViewIndicatorColor)
            .padding(
                start = 8.dp,
                top = EditorConfig.ViewContentVerticalPadding,
                bottom = EditorConfig.ViewContentVerticalPadding,
            )
    ) {
        // Directive edit row at the TOP when expanded
        if (isDirectiveExpanded) {
            DirectiveEditRow(
                initialText = sourceText,
                textStyle = textStyle,
                errorMessage = directiveError,
                warningMessage = directiveWarning,
                onRefresh = { newText -> onDirectiveRefresh?.invoke(newText) },
                onConfirm = { newText -> onDirectiveConfirm?.invoke(newText) },
                onCancel = { onDirectiveCancel?.invoke() }
            )
        }

        Box(modifier = Modifier.fillMaxWidth()) {
            if (notes.isEmpty()) {
                Text(
                    text = displayText,
                    style = textStyle.copy(color = ViewIndicatorColor),
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Column(modifier = Modifier.fillMaxWidth()) {
                    notes.forEachIndexed { index, note ->
                        if (index > 0) NoteSeparator()
                        EditableViewNoteSection(
                            note = note,
                            noteText = note.text,
                            textStyle = textStyle,
                            isEditing = editingNoteIndex == index,
                            onStartEditing = { editingNoteIndex = index },
                            onSave = { newContent -> onNoteTap(note.id, newContent) },
                            onCancel = {
                                if (editingNoteIndex == index) editingNoteIndex = null
                            },
                            onOpenNote = onOpenNote?.let { open -> { open(note.id) } },
                            // First section's TopEnd is the same screen
                            // location as the outer gear; pad the icon
                            // away so the two don't stack.
                            linkOutEndPadding =
                                if (index == 0) ViewEditButtonSize + 4.dp else 0.dp,
                        )
                    }
                }
            }

            // Gear button is last in the Box so it sits above note content in z-order and wins taps.
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onEditDirective,
                    modifier = Modifier.size(ViewEditButtonSize)
                ) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = "Edit view directive",
                        tint = ViewIconColor,
                        modifier = Modifier.size(ViewEditIconSize)
                    )
                }
            }
        }
    }
}

private val HopperIndentPerLevel = 16.dp

/**
 * Read-only rendering of a synthesized hopper note (Phase 7 Step 2). Renders the
 * label + the first-N-unchecked children non-interactively — depth from the
 * content's leading tabs, checkbox glyphs shown as-is. There is no editable
 * session, so nothing here can trigger a save. The "open" affordance deep-links
 * to the backing note, where the user actually checks items. Empty hopper (only
 * the label line) shows "(nothing to do)".
 */
@Composable
private fun HopperReadOnlySection(
    note: Note,
    textStyle: TextStyle,
    onOpenNote: (() -> Unit)?,
    linkOutEndPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val lines = note.text.split("\n")
    val hasChildren = lines.size > 1
    Box(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth()) {
            lines.forEach { content ->
                val depth = content.takeWhile { it == '\t' }.length
                Text(
                    text = content.trimStart('\t').ifEmpty { " " },
                    style = textStyle,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = HopperIndentPerLevel * depth),
                )
            }
            if (!hasChildren) {
                Text(
                    text = "(nothing to do)",
                    style = textStyle.copy(color = ViewIndicatorColor),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (onOpenNote != null) {
            Box(Modifier.matchParentSize()) {
                IconButton(
                    onClick = onOpenNote,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = linkOutEndPadding)
                        .size(ViewEditButtonSize),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = "Open note",
                        tint = ViewIconColor,
                        modifier = Modifier.size(ViewEditIconSize),
                    )
                }
            }
        }
    }
}

/**
 * A single note section within a view directive.
 * Supports inline editing — shows the note's text in [InlineNoteEditor], which
 * becomes editable when the user taps in.
 *
 * @param noteText The raw content to edit (preserves directives like `[now]`).
 */
@Composable
private fun EditableViewNoteSection(
    note: Note,
    noteText: String,
    textStyle: TextStyle,
    isEditing: Boolean,
    onStartEditing: () -> Unit,
    onSave: (newContent: String) -> Unit,
    onCancel: () -> Unit,
    onOpenNote: (() -> Unit)? = null,
    /** Right-edge padding on the open-in-new icon's TopEnd alignment.
     *  Used to slide the first section's icon off the gear above. */
    linkOutEndPadding: Dp = 0.dp,
    modifier: Modifier = Modifier
) {
    // Synthesized notes (hopper) render READ-ONLY — no editable session, so a
    // save can never clobber the filtered-out siblings.
    if (note.synthesized) {
        HopperReadOnlySection(
            note = note,
            textStyle = textStyle,
            onOpenNote = onOpenNote,
            linkOutEndPadding = linkOutEndPadding,
            modifier = modifier,
        )
        return
    }

    val inlineEditState = LocalInlineEditState.current
    val selectionCoordinator = LocalSelectionCoordinator.current
    // hasBeenFocused prevents canceling on the initial composition before any focus event.
    var hasBeenFocused by remember { mutableStateOf(false) }

    LaunchedEffect(isEditing) {
        if (!isEditing) hasBeenFocused = false
    }

    val isActiveSession = inlineEditState?.activeSession?.noteId == note.id

    // Sessions populate asynchronously via DirectiveResultsState's
    // LaunchedEffect; render a static placeholder until they arrive.
    val session = inlineEditState?.viewSessions?.get(note.id)
    if (session == null) {
        Box(modifier = modifier.fillMaxWidth()) {
            Text(text = noteText, style = textStyle)
        }
        return
    }

    // Update existing session content in place on external changes (same pattern as
    // main editor's NoteStore.changedNoteIds collector in CurrentNoteViewModel).
    // Skipped when the session has unsaved edits, or while a save is in flight.
    //
    // CRITICAL — read this before touching the comparison or the sync write.
    //
    // The comparison anchor is [noteText] (the directive's note.selfLine from
    // its evaluation off `notes.value`, the reconstructed list). That list
    // reflects [NoteStore.updateNoteText]'s optimistic save-time
    // updates. After a successful save's markSaved sets
    // `session.savedBaseline = editorState.text`, the next directive
    // re-evaluation re-emits the same full multi-line content as
    // `noteText`; the equality check below short-circuits and the editor
    // state is preserved.
    //
    // DO NOT switch the comparison or the sync write to
    // [NoteStore.getBranch]`.selfLine`. Per the foundational invariant
    // in CLAUDE.md, a raw branch's `selfLine` field is the FIRST LINE ONLY (the
    // Firestore-stored parent doc's content; additional lines are separate
    // child docs joined by reconstruction). And raw branches do NOT reflect
    // optimistic content updates — those only touch the reconstructed list.
    // Either mismatch (shape OR staleness) makes the session permanently
    // dirty and triggers a reload that drops in-progress edits the next
    // time isDirty momentarily flips false. This was the regression
    // introduced in commit 581c5a1; the post-mortem for that commit
    // documents the failure mode and the unit tests that pin this
    // contract (see InlineEditSessionTest and NoteStoreTest content-shape
    // asymmetry tests).
    //
    // The delta-pull race that 581c5a1 was trying to fix (noteText
    // cached from a previous run disagreeing with branches mid-pull) is
    // covered by [NoteStore.getNoteLinesById] returning null on partial
    // reconstruction — we skip the reload in that case below.
    //
    // Must run from a LaunchedEffect, not in composition: initFromNoteLines bumps
    // stateVersion, which used to feed back into the InlineNoteEditor's
    // stateVersion-keyed focus LaunchedEffect, pumping the IME show ~100x/sec
    // until the activity gave up and ON_STOP'd.
    val isSaveInFlight = LocalSaveInFlight.current
    LaunchedEffect(noteText, session.savedBaseline, session.isDirty, isSaveInFlight) {
        if (session.isDirty || isSaveInFlight) return@LaunchedEffect
        // Skip only when the editor already matches the incoming content in BOTH
        // text AND structure. Compare the editor's TAB-BEARING form (depth
        // re-encoded from the parentBranchId chain) against `noteText`
        // (reconstructed Note.text, also tab-bearing and reflecting optimistic
        // updates). Stripping to tab-free and comparing to `savedBaseline` (the
        // old code) missed a REMOTE indent/unindent — which changes the tabs but
        // not the tab-free text — so the embedded editor went stale and the Save
        // button lit up as if the edit were local.
        val sessionTabBearing = CompletedLineUtils.toTabIndentedTexts(session.editorState.lines)
            .joinToString("\n")
        if (noteText == sessionTabBearing) return@LaunchedEffect
        val storeLines = NoteStore.getNote(note.id)?.lines ?: run {
            // The note vanished from NoteStore, OR reconstruction had to heal
            // (orphan drop, mid-pull race). Skip; a later snapshot will trigger
            // another sync attempt once the tree is whole.
            android.util.Log.w(
                "DirectiveAwareLineInput",
                "Skipping external-change sync for ${note.id}: NoteStore returned " +
                    "no structured lines (race with delete, mid-save echo gap, " +
                    "or partial-tree reconstruction).",
            )
            return@LaunchedEffect
        }
        session.editorState.initFromNoteLines(storeLines, preserveCursor = true)
        // Phase 6 (the flip): baseline from the editor's own tab-free joined text
        // (not the tab-bearing reconstructed `noteText`) so the resynced session
        // isn't spuriously dirty. See buildViewSession.
        session.resetBaseline(session.editorState.text)
    }

    // When editing starts, register the SAME session as active (no new session).
    // [inlineEditState] is non-null here — the session-null branch above returned.
    remember(isEditing, note.id, session) {
        if (isEditing && inlineEditState.activeSession?.noteId != note.id) {
            inlineEditState.activateExistingSession(session)
        }
        Unit
    }

    Box(modifier = modifier.fillMaxWidth()) {
        // Editor content goes first so the IconButton declared below stacks
        // on top of it. Without this ordering the editor's pointerInput
        // consumes taps before they reach the IconButton, so tapping the
        // open-in-new icon does nothing.
        InlineNoteEditor(
            session = session,
            autoFocus = isEditing && isActiveSession,
            textStyle = textStyle,
            onFocusChanged = { isFocused ->
                if (isFocused) {
                    selectionCoordinator?.activate(EditorId.View(note.id))
                    if (!isEditing) {
                        onStartEditing()
                    }
                    hasBeenFocused = true
                } else if (hasBeenFocused && isEditing && isActiveSession) {
                    // On blur: push optimistic update to NoteStore (no Firestore write).
                    // This lets other view directives referencing the same note see edits.
                    val active = inlineEditState?.activeSession
                    if (active?.isDirty == true) {
                        val existing = NoteStore.getNote(active.noteId)
                        if (existing != null) {
                            NoteStore.updateNote(
                                active.noteId,
                                existing.copy(text = active.text),
                                persist = false
                            )
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        )

        if (onOpenNote != null) {
            // matchParentSize: the icon overlays the note section (sized by the
            // editor) WITHOUT contributing to its measured height. Otherwise the
            // 24dp icon sets a minimum height on a one-line note, making its section
            // taller than its single line — which the gutter then has to pad,
            // producing an unsightly gap between short notes.
            Box(Modifier.matchParentSize()) {
              IconButton(
                onClick = onOpenNote,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = linkOutEndPadding)
                    .size(ViewEditButtonSize)
              ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = "Open note",
                    tint = ViewIconColor,
                    modifier = Modifier.size(ViewEditIconSize)
                )
              }
            }
        }

        if (isEditing && isActiveSession) {
            val active = inlineEditState?.activeSession
            if (active != null) {
                LaunchedEffect(active.isCollapsingDirective) {
                    if (active.isCollapsingDirective) {
                        kotlinx.coroutines.delay(500)
                        active.clearCollapsingFlag()
                    }
                }
            }
        }
    }
}

/**
 * Visual separator between notes in a multi-note view.
 * Renders a dashed purple horizontal line.
 */
@Composable
private fun NoteSeparator() {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
    ) {
        val dashLength = 4.dp.toPx()
        val gapLength = 3.dp.toPx()
        drawLine(
            color = ViewDividerColor,
            start = Offset(0f, 0f),
            end = Offset(size.width, 0f),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashLength, gapLength))
        )
    }
}

/**
 * Modifier for view directive content — draws a left border indicator.
 * Provides a subtle visual distinction for viewed content.
 */
private fun Modifier.viewIndicator(color: Color): Modifier = this.drawBehind {
    val strokeWidth = 2.dp.toPx()
    drawLine(
        color = color,
        start = Offset(0f, 0f),
        end = Offset(0f, size.height),
        strokeWidth = strokeWidth
    )
}
