package org.alkaline.taskbrain.ui.currentnote

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import org.alkaline.taskbrain.data.Note
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.data.structuralSignature
import org.alkaline.taskbrain.dsl.directives.DirectiveResult
import org.alkaline.taskbrain.dsl.runtime.values.ViewVal
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils

// NOTE: these batch sizes + the per-frame pacing below are interim scaffolding
// that spreads editor composition across frames. They exist only because the
// editor stack composes eagerly (NoteTextField is a `verticalScroll`, not a
// `LazyColumn`), so every embedded editor builds whether or not it's on screen.
// The real fix is viewport-lazy rendering (compose only visible embedded notes),
// which would make these constants — and the streaming — unnecessary. Hand-tuned
// values; recalibrate if they no longer feel smooth.

/** Embedded notes whose sessions are built synchronously during composition, so
 *  the on-screen top of a view paints as real editors on frame 1 (no placeholder
 *  swap). Small — just enough to cover an initial viewport. */
private const val INITIAL_VIEW_SESSION_BATCH = 6

/** Embedded-note sessions created per frame after the initial batch. Keeps each
 *  frame's editor-composition cost bounded so a dashboard embedding dozens of
 *  notes fills in progressively instead of stalling frame 1. */
private const val INCREMENTAL_VIEW_SESSION_BATCH = 4

/**
 * Result of [rememberDirectiveResultsAndSessions]: directive output for the
 * current text, the list of notes referenced by view directives, and the inline
 * edit state that owns sessions for those notes.
 */
class DirectiveResultsState(
    val directiveResults: Map<String, DirectiveResult>,
    val viewNotes: List<Note>,
    val inlineEditState: InlineEditState,
)

/**
 * Computes directive results for the current note text, derives the list of view
 * notes referenced by `{view ...}` directives, ensures an inline edit session
 * exists for each view note, and wires the inline-edit-state callbacks.
 *
 * Re-runs `computeDirectiveResults` whenever [userContent], [displayedNoteId], or
 * [directiveCacheGeneration] changes — the generation bump triggers recomputation
 * after the directive cache fills asynchronously on cold start.
 *
 * Also keeps `controller.hiddenIndices` in sync with the show-completed toggle
 * because the move system reads from it.
 */
@Composable
fun rememberDirectiveResultsAndSessions(
    userContent: String,
    displayedNoteId: String?,
    showCompleted: Boolean,
    directiveCacheGeneration: Int,
    editorState: EditorState,
    controller: EditorController,
    directiveManager: NoteDirectiveManager,
    alarmManager: NoteAlarmManager,
    onInvalidateCache: (String) -> Unit,
): DirectiveResultsState {
    // userContent is the joined-text projection of editorState.lines (which mutates
    // in place — see CLAUDE.md). Every flow that changes a line's branchIds also
    // changes its text (line-tracker re-keys, directive replacements, save-assigned
    // ids → applied via the newlyAssignedNoteIds collector), so userContent is a
    // sufficient cache key. Don't add editorState.lines as a key — its array
    // reference is stable and would never invalidate.
    val lineBranchIds = remember(userContent) {
        editorState.headBranchIds()
    }
    val computedResults = remember(userContent, directiveCacheGeneration, displayedNoteId) {
        directiveManager.computeDirectiveResults(userContent, displayedNoteId, lineBranchIds)
    }
    // Local-first self-echo guard. The Firestore echo of our OWN embedded-note write
    // re-runs computeDirectiveResults — the changedNoteIds collector bumps the directive
    // generation unconditionally so cross-note {view} deps re-validate (see
    // NoteDirectiveManager.invalidateDirectivesForChangedNotes). The recomputed {view}
    // yields fresh Note instances that differ only in volatile metadata (updatedAt),
    // churning directiveResults identity → the embedded editors re-render and blink (the
    // alarm-chip flicker). Hold the previous instance while the STRUCTURE is unchanged,
    // mirroring the main editor's structuralSignature self-echo suppression. A real change
    // (embedded content edited, temporal value advanced, collapse toggled) changes the
    // signature and flows through.
    // remember(key) re-runs its block only when the key's structural equals changes.
    // While the signature is stable it keeps returning the computedResults instance
    // captured the last time the signature changed — i.e. it retains identity across a
    // structurally-identical self-echo, and captures the new map when a real change lands.
    val computedSignature = remember(computedResults) { directiveResultsStableSignature(computedResults) }
    val directiveResults = remember(computedSignature) { computedResults }

    val viewNotes = remember(directiveResults) {
        directiveResults.values
            .mapNotNull { (it.toValue() as? ViewVal)?.notes }
            .flatten()
    }

    LaunchedEffect(viewNotes) {
        val viewNoteContents = viewNotes.map { it.text }
        if (viewNoteContents.isNotEmpty()) {
            alarmManager.loadAlarmStatesForContent(viewNoteContents)
        }
    }

    // controller.hiddenIndices is read by the move system (a non-Composable surface).
    // SideEffect runs after each successful composition and is the right hook for
    // pushing memoized Compose state out to plain mutable fields.
    // Phase 6: hidden blocks are computed from the tab-indented (depth-aware) view.
    // Key on that view, not `userContent` — indent/unindent changes depth without
    // changing the joined text, so keying on `userContent` would leave a completed
    // subtree's hidden set stale after a pure reparent.
    val tabIndentedTexts = CompletedLineUtils.toTabIndentedTexts(editorState.lines)
    val hiddenIndices = remember(tabIndentedTexts, showCompleted) {
        CompletedLineUtils.computeHiddenIndices(tabIndentedTexts, showCompleted)
    }
    SideEffect { controller.hiddenIndices = hiddenIndices }

    val inlineEditState = rememberInlineEditState()

    // A view can embed many notes (a "Today" dashboard embeds dozens), and each
    // becomes a full inline editor. The editor stack composes eagerly —
    // NoteTextField is a `verticalScroll`, not a `LazyColumn` — so building every
    // session up front stalls the first frame on composing all of them at once.
    //
    // EditableViewNoteSection shows a cheap text placeholder until its session is
    // published, and only then composes the heavy editor. So we build sessions in
    // two stages: a small first batch synchronously (the on-screen top paints as
    // real editors on frame 1, no placeholder swap), then the rest a few per
    // frame (below) so their editors compose progressively instead of all in
    // frame 1.
    //
    // Line source, in preference order: the authoritative in-memory
    // reconstruction (warm, in-app navigation), then the note's own
    // snapshot-carried lines (cold start — restored from the on-disk NoteSnapshot
    // via ViewVal, which serializes each embedded note's per-line branchIds).
    // Both null (unhydrated + no snapshot, or a healed reconstruction) → fall
    // through to the async loadNoteAwait path below (partial-tree defense —
    // never synthesize).
    val linesOf: (Note) -> List<NoteLine>? = { note ->
        NoteStore.getNote(note.id)?.lines ?: note.lines
    }
    val initialSessionIds = remember(viewNotes) {
        inlineEditState.ensureSessionsFromStore(
            viewNotes.take(INITIAL_VIEW_SESSION_BATCH), linesOf,
        )
    }

    // Incremental fill + authoritative fallback + directive execution.
    LaunchedEffect(viewNotes) {
        // Drop sessions for the previous note's embedded set up front (the
        // initial batch for the new set is already created above), so a
        // dashboard→dashboard switch doesn't hold both note's sessions during
        // the incremental fill below.
        // Persist any DIRTY embedded sessions being evicted on this parent-note /
        // view-set switch before they're dropped — otherwise the edit is lost
        // (mirrors web's unmount save of all dirty inline sessions). The save is
        // structural (getTrackedLines), so it captures indent/unindent edits that
        // change parentBranchId but not text.
        val evictedDirty = inlineEditState.removeStaleSessionsExcept(viewNotes.map { it.id }.toSet())
        for (evicted in evictedDirty) {
            directiveManager.saveInlineEditSession(
                session = evicted,
                onFailure = { e ->
                    Log.e("DirectiveResultsState", "evicted inline save failed for ${evicted.noteId}", e)
                },
            )
        }

        val storeCreated = initialSessionIds.toMutableList()
        // Remaining embedded notes: create from the disk snapshot a few per frame,
        // yielding between batches so Compose paints each batch's editors before
        // we build more. Turns "stall until all editors exist" into "editors
        // stream in top-to-bottom."
        for (chunk in viewNotes.drop(INITIAL_VIEW_SESSION_BATCH).chunked(INCREMENTAL_VIEW_SESSION_BATCH)) {
            storeCreated += inlineEditState.ensureSessionsFromStore(chunk, linesOf)
            withFrameNanos { }
        }

        // Authoritative fallback for any note not resolvable from store/snapshot
        // (getNote null AND snapshot lines null): resolve via loadNoteAwait.
        // ensureSessionsForNotes skips ids already created above.
        val awaitedNoteIds = inlineEditState.ensureSessionsForNotes(viewNotes) { noteId ->
            directiveManager.loadNoteForSession(noteId)
        }

        // Execute directives for every freshly created session so directives
        // inside embedded notes render collapsed instead of as raw source text.
        for (noteId in storeCreated + awaitedNoteIds) {
            val session = inlineEditState.viewSessions[noteId] ?: continue
            directiveManager.executeDirectivesForContent(session.text, session.noteId, session.getEditorBranchIds()) { results ->
                session.updateDirectiveResults(results)
            }
            // Flatten guard, live-op detection (Stage 3) for the EMBEDDED editor: catch
            // an indent/unindent/paste in this session that flattens it, before save.
            session.editorState.wireFlattenGuardEditOp({ session.noteId }) { detection ->
                directiveManager.onFlattenDetected?.invoke(detection)
            }
        }
    }

    LaunchedEffect(inlineEditState) {
        inlineEditState.onExecuteDirectives = { session, onResults ->
            directiveManager.executeDirectivesForContent(
                session.text, session.noteId, session.getEditorBranchIds(), onResults,
            )
        }
        inlineEditState.onExecuteSingleDirective = { sourceText, onResult ->
            directiveManager.executeSingleDirective(sourceText, onResult)
        }
        inlineEditState.onDirectiveEditConfirm = { _, _, _, _ ->
            inlineEditState.activeSession?.let { session ->
                directiveManager.saveInlineEditSession(
                    session = session,
                    onSuccess = {
                        // markSaved now runs inside saveInlineEditSession (all callers).
                        onInvalidateCache(session.noteId)
                        directiveManager.executeDirectivesForContent(session.text, session.noteId, session.getEditorBranchIds()) { results ->
                            session.updateDirectiveResults(results)
                            directiveManager.forceRefreshAllDirectives {}
                        }
                    }
                )
            }
        }
    }

    return DirectiveResultsState(
        directiveResults = directiveResults,
        viewNotes = viewNotes,
        inlineEditState = inlineEditState,
    )
}

/**
 * A structural fingerprint of a directive-results map that excludes volatile Note
 * metadata (`updatedAt`/`createdAt`), so the Firestore echo of our own write — which
 * changes nothing but the timestamp — compares equal and the previous map instance is
 * retained (no embedded-editor re-render).
 *
 * View results are keyed by their embedded notes' [structuralSignature] (content +
 * per-line structure, tab- and timestamp-free) plus the rendered strings and collapse
 * flag; every other result falls back to its serialized value ([DirectiveResult.result]),
 * so a temporal tick, alarm-state change, error, or collapse toggle still differs and
 * flows through. The invariant this must preserve: NEVER report two results equal when
 * anything the view renders differs (that would show a stale view) — err toward "changed".
 */
internal fun directiveResultsStableSignature(
    results: Map<String, DirectiveResult>,
): List<Any?> =
    results.entries
        .sortedBy { it.key }
        .map { (key, r) ->
            val valueSig: Any? = when (val value = r.toValue()) {
                is ViewVal -> value.notes.map { it.id to (it.lines?.structuralSignature() ?: it.text) } to
                    value.renderedContents
                else -> r.result
            }
            listOf(key, r.collapsed, r.displayError, r.warning, valueSig)
        }
