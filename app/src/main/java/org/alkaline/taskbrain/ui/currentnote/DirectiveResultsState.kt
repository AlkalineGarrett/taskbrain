package org.alkaline.taskbrain.ui.currentnote

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.alkaline.taskbrain.data.Note
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.data.NoteStore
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
    directiveCacheGeneration: Int,
    editorState: EditorState,
    controller: EditorController,
    directiveManager: NoteDirectiveManager,
    alarmManager: NoteAlarmManager,
    onInvalidateCache: (String) -> Unit,
    /** Suspends while the user is touching or scrolling the note (EditorInteraction.awaitIdle). */
    awaitIdle: suspend () -> Unit = {},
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

        // Execute directives for freshly created sessions so directives inside embedded notes
        // render collapsed instead of as raw source text.
        fun prepare(noteIds: List<String>) {
            for (noteId in noteIds) {
                val session = inlineEditState.viewSessions[noteId] ?: continue
                directiveManager.executeDirectivesForContent(session.text, session.noteId, session.getEditorBranchIds()) { results ->
                    session.updateDirectiveResults(results)
                }
                // Flatten guard, live-op detection for the EMBEDDED editor: catch
                // an indent/unindent/paste in this session that flattens it, before save.
                session.editorState.wireFlattenGuardEditOp({ session.noteId }) { detection ->
                    directiveManager.onFlattenDetected?.invoke(detection)
                }
            }
        }

        coroutineScope {
            // Notes the store/snapshot can't resolve yet (a hopper on a cold start, whose backing subtree
            // only exists once the store loads) resolve via loadNoteAwait (ensureSessionsForNotes) —
            // started now, alongside the fill below. Waiting for the fill first left such a note a
            // placeholder for the whole fill: ~30s for a 168-note view on a Galaxy A06.
            val pending = viewNotes.filterNot { inlineEditState.canCreateFromStore(it, linesOf) }
            val awaited = async {
                inlineEditState.ensureSessionsForNotes(pending) { noteId ->
                    directiveManager.loadNoteForSession(noteId)
                }.also(::prepare)
            }

            val storeCreated = initialSessionIds.toMutableList()
            // Remaining embedded notes: create from the disk snapshot a few per frame,
            // yielding between batches so Compose paints each batch's editors before
            // we build more. Turns "stall until all editors exist" into "editors
            // stream in top-to-bottom."
            for (chunk in viewNotes.drop(INITIAL_VIEW_SESSION_BATCH).chunked(INCREMENTAL_VIEW_SESSION_BATCH)) {
                // Each batch's editors cost a whole frame (~500ms on a Galaxy A06, debug): never build
                // them under a touch or scroll. Scrolling during "To do"'s fill went from 50% janky
                // frames (p90 1.3s) to 2% (p90 47ms).
                awaitIdle()
                storeCreated += inlineEditState.ensureSessionsFromStore(chunk, linesOf)
                withFrameNanos { }
            }
            prepare(storeCreated)
            awaited.await()

            // Any note neither path created yet (became unresolvable mid-fill): resolve the same way.
            // ensureSessionsForNotes skips ids already created.
            prepare(inlineEditState.ensureSessionsForNotes(viewNotes) { noteId ->
                directiveManager.loadNoteForSession(noteId)
            })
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
 * Each result's value contributes its own [DslValue.stableSignature] (which omits the
 * timestamps `ViewVal`/`NoteVal` serialization embeds), plus the collapse flag and
 * error/warning. A temporal tick, alarm-state change, error, or collapse toggle still
 * differs and flows through. The invariant this must preserve: NEVER report two results
 * equal when anything the view renders differs (that would show a stale view) — err
 * toward "changed".
 */
internal fun directiveResultsStableSignature(
    results: Map<String, DirectiveResult>,
): List<Any?> =
    results.entries
        .sortedBy { it.key }
        .map { (key, r) ->
            // Each value type declares its own timestamp-free signature (DslValue.
            // stableSignature) — so a ViewVal AND a bare NoteVal (both serialize
            // updatedAt) are self-echo-stable, without the guard enumerating types.
            val valueSig: Any? = r.toValue()?.stableSignature() ?: r.result
            listOf(key, r.collapsed, r.displayError, r.warning, valueSig)
        }
