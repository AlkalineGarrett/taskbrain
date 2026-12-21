package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.DisplaySettingsStore
import org.alkaline.taskbrain.data.CollapsibleBand
import org.alkaline.taskbrain.data.BandState

import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.alkaline.taskbrain.BuildConfig
import org.alkaline.taskbrain.R
import org.alkaline.taskbrain.data.CloseTabResult
import org.alkaline.taskbrain.data.ConnectivityMonitor
import org.alkaline.taskbrain.data.structuralSignature
import org.alkaline.taskbrain.data.InvalidNavigationTargetException
import org.alkaline.taskbrain.data.FlattenGuard
import org.alkaline.taskbrain.data.NoteStore
import org.alkaline.taskbrain.data.editorOwnsOrphan
import org.alkaline.taskbrain.data.TabState
import org.alkaline.taskbrain.data.resolveNavigationTarget
import org.alkaline.taskbrain.dsl.runtime.MutationType
import org.alkaline.taskbrain.ui.components.OfflineBanner
import org.alkaline.taskbrain.ui.currentnote.components.AgentCommandSection
import org.alkaline.taskbrain.ui.currentnote.components.CommandBar
import org.alkaline.taskbrain.ui.currentnote.components.NoteMenuActions
import org.alkaline.taskbrain.ui.currentnote.components.StatusBar
import org.alkaline.taskbrain.ui.currentnote.undo.UndoStatePersistence
import org.alkaline.taskbrain.ui.currentnote.undo.UnifiedUndoManager
import org.alkaline.taskbrain.ui.currentnote.util.AlarmSymbolUtils
import org.alkaline.taskbrain.ui.currentnote.util.ClipboardHtmlConverter
import org.alkaline.taskbrain.ui.currentnote.util.SymbolTapInfo
import org.alkaline.taskbrain.ui.currentnote.util.TappableSymbol
import org.alkaline.taskbrain.ui.currentnote.util.TextLineUtils

/**
 * Maximum number of note-switch entries the in-memory back stack keeps.
 * The 51st push drops the oldest entry — bounded memory at the cost of
 * system back stopping short of the earliest jumps if the user goes deep.
 */
private const val LINK_HISTORY_LIMIT = 50

/**
 * One frame of the link/tab back stack: the note the user was on and the
 * scroll target they were viewing within it when they switched away.
 */
private data class LinkHistoryEntry(val noteId: String, val scrollTargetLineId: String?)

/**
 * Saver for the link/tab back stack. Flattens each entry into two slots
 * `(noteId, scrollTargetLineId)` so the saved-state bundle just sees a
 * list of nullable strings — small, easy to round-trip through config
 * change and process death.
 */
private val LinkHistorySaver: Saver<SnapshotStateList<LinkHistoryEntry>, Any> =
    listSaver(
        save = { list ->
            buildList {
                for (entry in list) {
                    add(entry.noteId)
                    add(entry.scrollTargetLineId)
                }
            }
        },
        restore = { flat ->
            // Silent break on malformed slots: a partial restore is safer
            // than crashing the screen, and a corrupted save-state bundle
            // can't be recovered anyway. The user just loses some history.
            mutableStateListOf<LinkHistoryEntry>().also { state ->
                var i = 0
                while (i + 1 < flat.size) {
                    val noteId = flat[i] as? String ?: break
                    val target = flat[i + 1] as? String
                    state.add(LinkHistoryEntry(noteId, target))
                    i += 2
                }
            }
        },
    )

/**
 * Main screen for viewing and editing a note.
 * Coordinates the note text field, command bar, and agent command section.
 */
@Composable
fun CurrentNoteScreen(
    noteId: String? = null,
    isFingerDownFlow: StateFlow<Boolean>? = null,
    onNavigateBack: () -> Unit = {},
    currentNoteViewModel: CurrentNoteViewModel = viewModel(),
    recentTabsViewModel: RecentTabsViewModel = viewModel(),
) {
    // --- ViewModel state observations ---
    val saveStatus by currentNoteViewModel.saveStatus.observeAsState()
    val loadStatus by currentNoteViewModel.loadStatus.observeAsState()
    val contentModified by currentNoteViewModel.contentModified.observeAsState(false)
    val isAgentProcessing = if (BuildConfig.AGENT_COMMAND_ENABLED) {
        currentNoteViewModel.isAgentProcessing.observeAsState(false).value
    } else false
    val alarmCreated by currentNoteViewModel.alarmManager.alarmCreated.observeAsState()
    val alarmError by currentNoteViewModel.alarmManager.alarmError.observeAsState()
    val alarmPermissionWarning by currentNoteViewModel.alarmManager.alarmPermissionWarning.observeAsState(false)
    val notificationPermissionWarning by currentNoteViewModel.alarmManager.notificationPermissionWarning.observeAsState(false)
    val schedulingWarning by currentNoteViewModel.alarmManager.schedulingWarning.observeAsState()
    val isAlarmOperationPending by currentNoteViewModel.alarmManager.isAlarmOperationPending.observeAsState(false)
    val redoRollbackWarning by currentNoteViewModel.alarmManager.redoRollbackWarning.observeAsState()
    val saveWarning by currentNoteViewModel.directiveManager.saveWarning.observeAsState()
    val isNoteDeletedFromVm by currentNoteViewModel.isNoteDeleted.observeAsState(false)
    val showCompletedFromVm by currentNoteViewModel.showCompleted.observeAsState(true)
    val noteNeedsFix by currentNoteViewModel.noteNeedsFix.observeAsState(false)
    // Generation counter bumps after async cache fills, triggering recomposition
    val directiveCacheGeneration by currentNoteViewModel.directiveManager.directiveCacheGeneration.observeAsState(0)
    val buttonExecutionStates by currentNoteViewModel.directiveManager.buttonExecutionStates.observeAsState(emptyMap())
    val buttonErrors by currentNoteViewModel.directiveManager.buttonErrors.observeAsState(emptyMap())
    val recentTabs by recentTabsViewModel.tabs.observeAsState(emptyList())
    val tabsError by recentTabsViewModel.error.observeAsState()
    val currentNote by currentNoteViewModel.currentNote.observeAsState()
    val currentNoteId = currentNote?.id
    val alarmCacheForOverlay by currentNoteViewModel.alarmManager.alarmCache.observeAsState(emptyMap())
    val recurringAlarmCacheForOverlay by currentNoteViewModel.alarmManager.recurringAlarmCache.observeAsState(emptyMap())
    val alarmDialogRecurrenceConfig by currentNoteViewModel.alarmManager.recurrenceConfig.observeAsState()
    val alarmDialogRecurringAlarm by currentNoteViewModel.alarmManager.recurringAlarm.observeAsState()

    // --- Tab/note state ---
    val displayedNoteIdState = rememberDisplayedNoteId(
        initialNoteId = noteId,
        currentNote = currentNote,
    )
    var displayedNoteId by displayedNoteIdState

    var pendingScrollTargetLineId by remember { mutableStateOf<String?>(null) }

    // In-memory back stack for note switches initiated by the user — chip
    // navigation AND tab clicks both push here. Each entry records the
    // (noteId, scroll target) the user was viewing when they switched away;
    // system back pops the latest entry and restores it. Saveable so the
    // history survives rotation / process recreation. We cap the stack so
    // long chains of switches can't grow memory unboundedly — pushing past
    // the cap drops the oldest entry instead.
    val linkHistory = rememberSaveable(saver = LinkHistorySaver) {
        mutableStateListOf<LinkHistoryEntry>()
    }
    val pushSwitchToHistory: (String) -> Unit = pushSwitchToHistory@{ destinationNoteId ->
        val current = displayedNoteId ?: return@pushSwitchToHistory
        if (current == destinationNoteId) return@pushSwitchToHistory
        linkHistory.add(LinkHistoryEntry(current, pendingScrollTargetLineId))
        while (linkHistory.size > LINK_HISTORY_LIMIT) {
            linkHistory.removeAt(0)
        }
    }

    // When a save completes, clear the dirty cache for the just-saved note so
    // future tab returns read from NoteStore (which has the fresh content after
    // Firestore echoes). The cache is only meant to bridge the save-echo gap.
    LaunchedEffect(saveStatus) {
        val status = saveStatus
        if (status is UnifiedSaveStatus.Saved) {
            recentTabsViewModel.invalidateCache(status.noteId)
        }
    }

    // --- Editor state + content ---
    val editorContent = rememberEditorAndContent(
        displayedNoteId = displayedNoteId,
        isNoteDeletedFromVm = isNoteDeletedFromVm,
        showCompletedFromVm = showCompletedFromVm,
        onMarkDirty = {
            // Reload-guard dirtiness now comes from editorContent.session.isDirty
            // (bridged to the VM below); this callback only nudges the Save-button
            // LiveData state machine.
            currentNoteViewModel.markAsDirty()
        },
        getCachedNoteContent = recentTabsViewModel::getCachedContent,
    )
    val editorState = editorContent.editorState
    val controller = editorContent.controller

    // Bridge the main editor's session (created in Compose over editorState) into
    // the VM so its save orchestration and external-change reload guard read one
    // source of truth. Re-fires on note switch (new session per note).
    LaunchedEffect(editorContent.session) {
        currentNoteViewModel.attachMainSession(editorContent.session)
    }

    PushPreviousTabContentOnSwitch(
        displayedNoteId = displayedNoteId,
        currentContent = editorContent.userContent,
        onPush = currentNoteViewModel::pushContentToNoteStore,
    )

    var agentCommand by remember { mutableStateOf("") }
    var isAgentSectionExpanded by remember { mutableStateOf(false) }
    @Suppress("KotlinConstantConditions")
    val agentCommandEnabled = BuildConfig.AGENT_COMMAND_ENABLED

    // --- Directives, view notes, inline sessions ---
    val editorInteraction = remember { EditorInteraction() }
    LaunchedEffect(editorInteraction, isFingerDownFlow) { editorInteraction.observe(isFingerDownFlow) }
    val directiveState = rememberDirectiveResultsAndSessions(
        userContent = editorContent.userContent,
        displayedNoteId = displayedNoteId,
        directiveCacheGeneration = directiveCacheGeneration,
        editorState = editorState,
        controller = controller,
        directiveManager = currentNoteViewModel.directiveManager,
        alarmManager = currentNoteViewModel.alarmManager,
        onInvalidateCache = recentTabsViewModel::invalidateCache,
        awaitIdle = { editorInteraction.awaitIdle() },
    )
    val directiveResults = directiveState.directiveResults
    val viewNotes = directiveState.viewNotes
    val inlineEditState = directiveState.inlineEditState

    // --- Selection coordinator: mutual exclusivity for focus/selection ---
    val coordinator = remember(editorState, controller) {
        SelectionCoordinator(editorState, controller)
    }
    coordinator.inlineEditState = inlineEditState
    val activeController = coordinator.activeController

    // --- Unified undo/redo across main editor + all inline sessions ---
    val undoState = rememberUnifiedUndoState(
        controller = controller,
        editorState = editorState,
        viewNotes = viewNotes,
        inlineEditState = inlineEditState,
    )
    val unifiedUndoManager = undoState.manager
    val canUndo = undoState.canUndo
    val canRedo = undoState.canRedo

    // Reflect inline-session dirtiness into the Save-button status BOTH ways.
    // Reading each session's stateVersion subscribes to its changes.
    val anyInlineDirty = inlineEditState.viewSessions.values.any { session ->
        @Suppress("UNUSED_VARIABLE")
        val v = session.editorState.stateVersion
        session.isDirty
    }
    SideEffect {
        if (anyInlineDirty) {
            currentNoteViewModel.markAsDirty()
        } else if (editorContent.isSaved) {
            // Whole tree clean (no dirty inline session AND the main note is saved):
            // settle a lingering Dirty → Idle. Without this, an inline save that
            // doesn't itself set _saveStatus (blur / tab-switch / directive-confirm /
            // alarm-create) left the button stuck active. Gated on editorContent.isSaved
            // — which is set true only AFTER _saveStatus becomes Saved (LaunchedEffect
            // below) — so a just-completed main save keeps its "Saved" status: while
            // isSaved still lags false this branch is skipped, and once it flips true
            // settleIfClean() is a no-op against Saved (it only downgrades Dirty).
            currentNoteViewModel.settleIfClean()
        }
    }

    // --- Alarm dialog state ---
    val alarmDialog = rememberAlarmDialogState(
        inlineEditState = inlineEditState,
        alarmManager = currentNoteViewModel.alarmManager,
    )

    // --- Effects ---
    LifecycleAutoSaveEffect(
        controller = controller,
        currentNoteViewModel = currentNoteViewModel,
        recentTabsViewModel = recentTabsViewModel,
        userContent = editorContent.userContent,
        isSaved = editorContent.isSaved,
        isNoteDeleted = editorContent.isNoteDeleted,
        currentNoteId = currentNoteId,
        inlineEditState = inlineEditState,
    )

    DataLoadingEffects(
        displayedNoteId = displayedNoteId,
        loadStatus = loadStatus,
        tabsError = tabsError,
        userContent = editorContent.userContent,
        isSaved = editorContent.isSaved,
        editorState = editorState,
        controller = controller,
        session = editorContent.session,
        editorHasFocus = editorContent.isMainContentFocused,
        currentNoteViewModel = currentNoteViewModel,
        recentTabsViewModel = recentTabsViewModel,
        inlineEditState = inlineEditState,
        onContentLoaded = { editorContent.applyLoadedContent(it) },
    )

    ContentSyncEffects(
        currentNoteId = currentNoteId,
        loadStatus = loadStatus,
        saveStatus = saveStatus,
        contentModified = contentModified,
        alarmCreated = alarmCreated,
        userContent = editorContent.userContent,
        isNoteDeleted = editorContent.isNoteDeleted,
        editorState = editorState,
        controller = controller,
        inlineEditState = inlineEditState,
        currentNoteViewModel = currentNoteViewModel,
        recentTabsViewModel = recentTabsViewModel,
        onContentChanged = { editorContent.updateContent(it) },
        onSavedChanged = { editorContent.isSaved = it },
    )

    DirectiveMutationEffect(
        currentNoteId = currentNoteId,
        userContent = editorContent.userContent,
        editorState = editorState,
        controller = controller,
        currentNoteViewModel = currentNoteViewModel,
        inlineEditState = inlineEditState,
        onContentChanged = { content, tfv ->
            editorContent.updateContent(content)
            editorContent.textFieldValue = tfv
        },
        onMarkUnsaved = { editorContent.markUnsaved() },
    )

    // Switches the directive text in the editor if the directive type changed.
    // e.g., {alarm("id")} → {recurringAlarm("recId")} or vice versa.
    //
    // Uses the surgical replaceDirectiveText helper so only the lines actually containing
    // the directive are modified — every other line keeps its LineState (and branchIds)
    // untouched. No round-trip through updateFromText.
    fun switchDirectiveIfNeeded(newDirective: String) {
        val tapped = alarmDialog.tappedDirectiveText ?: return
        if (tapped == newDirective) return
        val session = alarmDialog.inlineSession
        if (session != null) {
            // Embedded: rewrite the directive on the SESSION's line; replaceDirectiveText
            // notifies, so the session goes dirty and persists via the normal save flow
            // (parent Save / flush) — same bridge every other embedded edit uses.
            session.controller.state.replaceDirectiveText(tapped, newDirective)
            return
        }
        val before = editorState.text
        editorState.replaceDirectiveText(tapped, newDirective)
        if (editorState.text != before) {
            editorContent.updateContent(editorState.text)
            editorContent.markUnsaved()
            currentNoteViewModel.saveContent(editorState.toNoteLines())
        }
    }

    // --- Dialogs ---
    // Flatten guard: route embedded-session save aborts (from NoteDirectiveManager)
    // into the same prompt the main-editor save paths set directly.
    LaunchedEffect(currentNoteViewModel) {
        currentNoteViewModel.directiveManager.onFlattenGuardAbort = { detection, retry ->
            currentNoteViewModel.showFlattenGuardPrompt(detection, retry)
        }
        currentNoteViewModel.directiveManager.onFlattenDetected = { detection ->
            currentNoteViewModel.showFlattenGuardPrompt(detection, onSaveAnyway = null)
        }
    }
    // Flatten guard, live-op detection : catch an indent/unindent/paste that
    // collapses the MAIN note to the top level, before any save. EDIT_OP context → the
    // dialog offers "Keep editing" / "Close without save" (no save-anyway).
    LaunchedEffect(editorState, displayedNoteId) {
        editorState.wireFlattenGuardEditOp({ displayedNoteId }) { detection ->
            currentNoteViewModel.showFlattenGuardPrompt(detection, onSaveAnyway = null)
        }
    }
    val flattenGuardPrompt by currentNoteViewModel.flattenGuardPrompt.observeAsState()
    flattenGuardPrompt?.let { prompt ->
        FlattenGuardDialog(
            prompt = prompt,
            onDismiss = {
                // Any dismissal but "close without save" = the user accepts the flat
                // content: suppress further dialogs and let saves persist it for this
                // note (until it's re-nested or they leave it). Covers Keep editing,
                // Cancel, and Save anyway (which also persists via its own retry).
                FlattenGuard.acceptFlatten(prompt.detection.noteId)
                currentNoteViewModel.dismissFlattenGuardPrompt()
            },
            onCloseWithoutSave = {
                // Discard the flat edit: the guard already reverted NoteStore to the
                // persisted (nested) structure, so reload the editor from it. That
                // makes the editor clean, so the navigate-away panic save is a no-op
                // (no guard re-trigger, no stale prompt on return).
                currentNoteViewModel.dismissFlattenGuardPrompt()
                displayedNoteId?.let { id ->
                    NoteStore.getNote(id)?.lines?.let { editorContent.session.reloadFrom(it) }
                }
                editorContent.isSaved = true
                onNavigateBack()
            },
        )
    }

    NoteScreenDialogs(
        saveStatus = saveStatus,
        loadStatus = loadStatus,
        tabsError = tabsError,
        alarmError = alarmError,
        alarmPermissionWarning = alarmPermissionWarning,
        notificationPermissionWarning = notificationPermissionWarning,
        schedulingWarning = schedulingWarning,
        redoRollbackWarning = redoRollbackWarning,
        saveWarning = saveWarning,
        onClearSaveWarning = { currentNoteViewModel.directiveManager.clearSaveWarning() },
        onClearSaveError = { currentNoteViewModel.clearSaveError() },
        onClearLoadError = { currentNoteViewModel.clearLoadError() },
        onClearTabsError = { recentTabsViewModel.clearError() },
        onClearAlarmError = { currentNoteViewModel.alarmManager.clearAlarmError() },
        onClearAlarmPermissionWarning = { currentNoteViewModel.alarmManager.clearAlarmPermissionWarning() },
        onClearNotificationPermissionWarning = { currentNoteViewModel.alarmManager.clearNotificationPermissionWarning() },
        onClearSchedulingWarning = { currentNoteViewModel.alarmManager.clearSchedulingWarning() },
        onClearRedoRollbackWarning = { currentNoteViewModel.alarmManager.clearRedoRollbackWarning() },
        showAlarmDialog = alarmDialog.showDialog,
        alarmDialogLineContent = alarmDialog.lineContent,
        alarmDialogExistingAlarm = alarmDialog.alarm,
        alarmDialogInitialMode = alarmDialog.initialMode,
        alarmDialogRecurrenceConfig = alarmDialogRecurrenceConfig,
        alarmDialogRecurringAlarm = alarmDialogRecurringAlarm,
        alarmDialogInstanceCount = alarmDialog.siblings.size,
        onAlarmSave = { dueTime, stages ->
            val existing = alarmDialog.alarm
            if (existing != null) {
                currentNoteViewModel.alarmManager.updateAlarm(existing, dueTime, stages)
                // Non-recurring save: switch {recurringAlarm(...)} → {alarm(...)}
                switchDirectiveIfNeeded(AlarmSymbolUtils.alarmDirective(existing.id))
            } else {
                // Pre-allocate the alarm ID and embed its directive into the line so
                // the note save and the alarm doc create ride one batch.
                val alarmId = currentNoteViewModel.newAlarmId()
                val targetController = alarmDialog.inlineSession?.controller ?: controller
                targetController.insertAtEndOfCurrentLine(AlarmSymbolUtils.alarmDirective(alarmId))
                currentNoteViewModel.saveAndCreateAlarm(
                    trackedLines = editorState.toNoteLines(),
                    lineContent = alarmDialog.lineContent,
                    lineIndex = alarmDialog.lineIndex,
                    alarmId = alarmId,
                    dueTime = dueTime,
                    stages = stages,
                    inlineSession = alarmDialog.inlineSession,
                )
            }
        },
        onAlarmSaveRecurring = { dueTime, stages, recurrenceConfig ->
            val existing = alarmDialog.alarm
            if (existing != null) {
                currentNoteViewModel.alarmManager.updateRecurringAlarm(existing, dueTime, stages, recurrenceConfig)
                // Recurring save: switch {alarm(...)} → {recurringAlarm(...)}
                val recurringId = existing.recurringAlarmId
                if (recurringId != null) {
                    switchDirectiveIfNeeded(AlarmSymbolUtils.recurringAlarmDirective(recurringId))
                }
            } else {
                val recurringAlarmId = currentNoteViewModel.newRecurringAlarmId()
                val alarmId = currentNoteViewModel.newAlarmId()
                val targetController = alarmDialog.inlineSession?.controller ?: controller
                targetController.insertAtEndOfCurrentLine(AlarmSymbolUtils.recurringAlarmDirective(recurringAlarmId))
                currentNoteViewModel.saveAndCreateRecurringAlarm(
                    trackedLines = editorState.toNoteLines(),
                    lineContent = alarmDialog.lineContent,
                    lineIndex = alarmDialog.lineIndex,
                    recurringAlarmId = recurringAlarmId,
                    alarmId = alarmId,
                    dueTime = dueTime,
                    stages = stages,
                    recurrenceConfig = recurrenceConfig,
                    inlineSession = alarmDialog.inlineSession,
                )
            }
        },
        onAlarmSaveInstance = alarmDialogRecurringAlarm?.let { recurring ->
            { alarm, dueTime, stages, alsoUpdateRecurrence ->
                currentNoteViewModel.alarmManager.updateInstanceTimes(alarm, dueTime, stages, alsoUpdateRecurrence)
                // Instance save on recurring: switch {alarm(...)} → {recurringAlarm(...)}
                switchDirectiveIfNeeded(AlarmSymbolUtils.recurringAlarmDirective(recurring.id))
            }
        },
        onAlarmSaveRecurrenceTemplate = alarmDialogRecurringAlarm?.let { recurring ->
            { recId, dueTime, stages, config, alsoUpdateInstances ->
                currentNoteViewModel.alarmManager.updateRecurrenceTemplate(recId, dueTime, stages, config, alsoUpdateInstances)
                // Recurrence template save: switch {alarm(...)} → {recurringAlarm(...)}
                switchDirectiveIfNeeded(AlarmSymbolUtils.recurringAlarmDirective(recurring.id))
            }
        },
        onAlarmMarkDone = alarmDialog.alarm?.let { alarm -> { currentNoteViewModel.alarmManager.markAlarmDone(alarm.id) } },
        onAlarmMarkCancelled = alarmDialog.alarm?.let { alarm -> { currentNoteViewModel.alarmManager.cancelAlarm(alarm.id) } },
        onAlarmReactivate = alarmDialog.alarm?.let { alarm -> { currentNoteViewModel.alarmManager.reactivateAlarm(alarm.id) } },
        onAlarmDelete = alarmDialog.alarm?.let { alarm -> { currentNoteViewModel.alarmManager.deleteAlarmPermanently(alarm.id) } },
        onAlarmNavigatePrevious = if (alarmDialog.recurringId != null) {{ alarmDialog.navigatePrevious() }} else null,
        onAlarmNavigateNext = if (alarmDialog.recurringId != null) {{ alarmDialog.navigateNext() }} else null,
        alarmHasPrevious = alarmDialog.hasPrevious,
        alarmHasNext = alarmDialog.hasNext,
        onAlarmDismiss = {
            alarmDialog.dismiss()
            currentNoteViewModel.alarmManager.fetchRecurrenceConfig(null)
        },
        onFetchRecurrenceConfig = { currentNoteViewModel.alarmManager.fetchRecurrenceConfig(it) },
    )

    // Clipboard HTML formatting
    ClipboardHtmlConverter()

    // Text field value change handler
    val updateTextFieldValue: (TextFieldValue) -> Unit = { newValue ->
        val oldText = editorContent.textFieldValue.text
        editorContent.textFieldValue = newValue
        if (newValue.text != editorContent.userContent) {
            editorContent.updateContent(newValue.text)
            if (editorContent.isSaved) editorContent.isSaved = false
            val oldBracketCount = oldText.count { it == ']' }
            val newBracketCount = newValue.text.count { it == ']' }
            if (newBracketCount > oldBracketCount) {
                currentNoteViewModel.directiveManager.bumpDirectiveCacheGeneration()
            }
        }
    }

    // --- UI Composition ---
    val deletedNoteBackground = colorResource(R.color.deleted_note_background)
    val deletedNoteTextColor = colorResource(R.color.deleted_note_text)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(if (editorContent.isNoteDeleted) deletedNoteBackground else Color.White)
    ) {
        val notesNeedingFix by NoteStore.notesNeedingFix.collectAsState()
        val currentTabForBar = displayedNoteId?.let { id ->
            // While the note is still loading, editorContent is empty — falling back
            // to extractDisplayText("") would label the current tab "New Note" even
            // though its title is already known. Use the persisted RecentTabs title
            // for this note (the same source the other tabs render from) until the
            // real content arrives, so the current tab shows its title immediately.
            // While the note is still loading, editorContent is empty and
            // extractDisplayText returns the "New Note" PLACEHOLDER (not ""), so we
            // must branch on the raw content, not the extracted title. Prefer the
            // persisted RecentTabs title (same source the other tabs use) until the
            // real content arrives.
            val persisted = recentTabs.firstOrNull { it.noteId == id }?.displayText
            val displayText = if (editorContent.userContent.isEmpty()) {
                persisted?.takeIf { it.isNotEmpty() } ?: TabState.extractDisplayText(editorContent.userContent)
            } else {
                TabState.extractDisplayText(editorContent.userContent)
            }
            TabState.CurrentTab(noteId = id, displayText = displayText)
        }
        // Save the displayed note's dirty edits before switching to a
        // different tab/note. The cacheNoteContent call lets a quick
        // round-trip back to this tab restore the edit (loadContent Path 1)
        // before the Firestore echo arrives — otherwise the user would see
        // stale branches content.
        fun persistDirtyEditorBeforeSwitch() {
            val dirtySessions = inlineEditState.getAllDirtySessions()
            // Flush when the MAIN note is dirty OR any embedded session is dirty.
            // Gating only on the main note's isSaved dropped embedded edits — e.g.
            // a structural indent that changes parentBranchId but no main-note text —
            // when the parent note itself was untouched. saveAll no-ops the main
            // note when it's unchanged (planSave skips unchanged docs).
            val mainDirty = !editorContent.isSaved && editorContent.userContent.isNotEmpty()
            if (!mainDirty && dirtySessions.isEmpty()) return
            val noteLines = editorState.toNoteLines()
            displayedNoteId?.let { currentTabId ->
                recentTabsViewModel.cacheNoteContent(
                    currentTabId,
                    noteLines,
                    isDeleted = editorContent.isNoteDeleted,
                    isDirty = true,
                )
            }
            currentNoteViewModel.saveAll(
                noteLines,
                dirtySessions,
                controller.consumePendingSoftDeletes(),
            )
        }

        RecentTabsBar(
            tabs = TabState.computeDisplayTabs(currentTabForBar, recentTabs),
            currentNoteId = displayedNoteId ?: "",
            notesNeedingFix = notesNeedingFix,
            onTabClick = { targetNoteId ->
                pushSwitchToHistory(targetNoteId)
                persistDirtyEditorBeforeSwitch()
                pendingScrollTargetLineId = null
                displayedNoteId = targetNoteId
            },
            onTabClose = { targetNoteId ->
                recentTabsViewModel.closeTab(targetNoteId)
                when (val result = TabState.closeTabNavigationTarget(recentTabs, targetNoteId, displayedNoteId ?: "")) {
                    is CloseTabResult.StayOnCurrent -> { /* no-op */ }
                    is CloseTabResult.NavigateBack -> onNavigateBack()
                    is CloseTabResult.SwitchTo -> { displayedNoteId = result.noteId }
                }
            }
        )

        // Offline state (must be declared before NoteStatusBar which uses showOfflineIcon)
        val isOnline by ConnectivityMonitor.isOnline.collectAsState()
        var showOfflineIcon by remember { mutableStateOf(false) }

        val clipboardManager = LocalClipboardManager.current
        val statusBarContext = LocalContext.current
        val copyFailedText = stringResource(R.string.action_copy_reference_failed)
        val copyReferenceCallback: (() -> Unit)? = displayedNoteId?.let { id ->
            {
                try {
                    clipboardManager.setText(AnnotatedString("note(id: \"$id\")"))
                } catch (t: Throwable) {
                    Toast.makeText(
                        statusBarContext,
                        "$copyFailedText: ${t.message ?: t::class.simpleName}",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }

        NoteStatusBar(
            saveStatus = saveStatus,
            noteNeedsFix = noteNeedsFix,
            canUndo = canUndo && !isAlarmOperationPending,
            canRedo = canRedo && !isAlarmOperationPending,
            isNoteDeleted = editorContent.isNoteDeleted,
            userContent = editorContent.userContent,
            editorState = editorState,
            controller = controller,
            coordinator = coordinator,
            unifiedUndoManager = unifiedUndoManager,
            currentNoteViewModel = currentNoteViewModel,
            inlineEditState = inlineEditState,
            onContentChanged = { editorContent.updateContent(it) },
            onSyncUserContent = { editorContent.userContent = it },
            onMarkUnsaved = { editorContent.markUnsaved() },
            showCompleted = editorContent.showCompleted,
            onCopyReference = copyReferenceCallback,
            showOfflineIcon = showOfflineIcon,
            onAddNote = {
                // Create a new note and switch to it, same as the note list's "+ New
                // note" button but without leaving the editor. Persist the current
                // note's edits first, then flag the new (empty) note for auto-focus so
                // the user can type immediately.
                persistDirtyEditorBeforeSwitch()
                currentNoteViewModel.createNote { newId ->
                    currentNoteViewModel.markCreatedForFocus(newId)
                    pushSwitchToHistory(newId)
                    pendingScrollTargetLineId = null
                    displayedNoteId = newId
                }
            },
            onDeleteNote = {
                currentNoteViewModel.deleteCurrentNote(onSuccess = {
                    recentTabsViewModel.closeTab(displayedNoteId ?: "")
                    when (val result = TabState.closeTabNavigationTarget(recentTabs, displayedNoteId ?: "", displayedNoteId ?: "")) {
                        is CloseTabResult.StayOnCurrent -> onNavigateBack()
                        is CloseTabResult.NavigateBack -> onNavigateBack()
                        is CloseTabResult.SwitchTo -> { displayedNoteId = result.noteId }
                    }
                })
            }
        )

        // Offline banner
        OfflineBanner(
            isOnline = isOnline,
            onCollapsedStateChange = { showOfflineIcon = it }
        )

        // Loading indicator: also covers a loaded note the editor hasn't drawn yet (before the
        // first load result, and the frame before the editor's first composition with content,
        // which takes ~1s on a slow phone) — otherwise the editor shows blank meanwhile.
        val awaitingContent = editorContent.userContent.isEmpty() && when (val status = loadStatus) {
            null, is LoadStatus.Loading -> true
            is LoadStatus.Success -> status.lines.any { it.content.isNotEmpty() }
            else -> false
        }
        if (awaitingContent) {
            Box(
                modifier = Modifier.weight(1f).fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // The platform spinner animates on the render thread, so it keeps turning while
                    // the main thread composes the editor; Compose's CircularProgressIndicator would freeze.
                    androidx.compose.ui.viewinterop.AndroidView(factory = { context ->
                        android.widget.ProgressBar(context).apply {
                            isIndeterminate = true
                            // The theme's primary (the "New note" button / splash purple).
                            indeterminateTintList = android.content.res.ColorStateList.valueOf(context.getColor(R.color.purple_500))
                        }
                    })
                    Text(
                        text = stringResource(R.string.loading_note),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 16.dp)
                    )
                }
            }
        }

        val brokenLinkText = stringResource(R.string.action_navigate_broken_link)
        val handleNavigateToNote: (String) -> Unit = { targetNoteId ->
            try {
                val target = resolveNavigationTarget(targetNoteId) {
                    NoteStore.getBranch(it)
                }
                val scrollTarget =
                    if (target.noteId == target.targetBranchId) null else target.targetBranchId
                if (target.noteId == displayedNoteId) {
                    // Same note — scroll to the target line. No history push.
                    pendingScrollTargetLineId = scrollTarget
                } else {
                    pushSwitchToHistory(target.noteId)
                    persistDirtyEditorBeforeSwitch()
                    pendingScrollTargetLineId = scrollTarget
                    displayedNoteId = target.noteId
                }
            } catch (e: InvalidNavigationTargetException) {
                Toast.makeText(
                    statusBarContext,
                    "$brokenLinkText: ${e.message}",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }

        // Intercept system back when there's chip-link history to unwind.
        // When empty, the handler is disabled so back falls through to the
        // host navigator (typically: exit the app).
        BackHandler(enabled = linkHistory.isNotEmpty()) {
            val prev = linkHistory.removeAt(linkHistory.lastIndex)
            persistDirtyEditorBeforeSwitch()
            pendingScrollTargetLineId = prev.scrollTargetLineId
            displayedNoteId = prev.noteId
        }

        // Wait for the requested line to appear in editorState, then focus +
        // scroll. snapshotFlow observes editorState.lines without cancelling
        // the effect on every state bump, so concurrent typing can't keep
        // restarting the search. delay(50) afterwards lets HangingIndentEditor
        // populate per-line yOffsets before scrollIntoViewVersion is read.
        LaunchedEffect(pendingScrollTargetLineId, displayedNoteId, loadStatus) {
            val targetId = pendingScrollTargetLineId ?: return@LaunchedEffect
            val status = loadStatus
            if (status !is LoadStatus.Success || status.noteId != displayedNoteId) return@LaunchedEffect
            val idx = withTimeoutOrNull(2000) {
                snapshotFlow { editorState.lines.indexOfFirst { it.branchIds.contains(targetId) } }
                    .first { it >= 0 }
            }
            if (idx == null) {
                pendingScrollTargetLineId = null
                return@LaunchedEffect
            }
            delay(50)
            val focusLineId = editorState.lines.getOrNull(idx)?.effectiveId ?: return@LaunchedEffect
            controller.focusLine(focusLineId)
            editorState.requestScrollIntoView()
            pendingScrollTargetLineId = null
        }

        // Editor
        if (!awaitingContent) {
            NoteEditorBody(
                displayedNoteId = displayedNoteId,
                editorContent = editorContent,
                coordinator = coordinator,
                inlineEditState = inlineEditState,
                directiveResults = directiveResults,
                alarmCacheForOverlay = alarmCacheForOverlay,
                recurringAlarmCacheForOverlay = recurringAlarmCacheForOverlay,
                buttonExecutionStates = buttonExecutionStates,
                buttonErrors = buttonErrors,
                isFingerDownFlow = isFingerDownFlow,
                editorInteraction = editorInteraction,
                deletedNoteTextColor = deletedNoteTextColor,
                currentNoteViewModel = currentNoteViewModel,
                recentTabsViewModel = recentTabsViewModel,
                onAlarmSymbolTap = { tapInfo, inlineSession ->
                    when (tapInfo.symbol) {
                        TappableSymbol.ALARM -> openAlarmDialogForTappedSymbol(
                            tapInfo,
                            // Read the tapped line's content from the note the tap came
                            // from — the embedded session's editor, or the main note.
                            inlineSession?.controller?.state ?: editorState,
                            alarmDialog,
                            currentNoteViewModel.alarmManager,
                            inlineSession,
                        )
                    }
                },
                onTextFieldValueChange = updateTextFieldValue,
                onNavigateToNote = handleNavigateToNote,
                isSaveInFlight = saveStatus is UnifiedSaveStatus.Saving,
                modifier = Modifier.weight(1f),
            )
        }

        fun guarded(action: () -> Unit) {
            coordinator.withFocusGuard { action() }
        }

        // Copy-reference for the focused line.
        // Every line already carries a real doc id from creation, so the reference
        // is stable even before the line saves (the save writes the doc under
        // that id).
        val copyLineReference: () -> Unit = handler@{
            val activeState = coordinator.activeState
            val realId = activeState.currentLine?.branchIds?.firstOrNull() ?: return@handler
            try {
                // A per-LINE reference addresses a branch — the root note only for
                // line 0, a CHILD branch for every body line. `note(id:)` is
                // root-only (a child id yields "Invalid note"), so emit `branch(id:)`,
                // the general branch addresser (≡ note() for a root). See docs/hopper.md.
                clipboardManager.setText(AnnotatedString("branch(id: \"$realId\")"))
            } catch (t: Throwable) {
                Toast.makeText(
                    statusBarContext,
                    "$copyFailedText: ${t.message ?: t::class.simpleName}",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }

        CommandBar(
            onToggleBullet = { guarded { activeController.toggleBullet() } },
            onToggleCheckbox = { guarded { activeController.toggleCheckbox() } },
            // Mark unsaved here like move/recycle do. The button is enabled only when the op will actually change
// something (getIndentState uses the same canIndent predicate indentInternal guards on), so this can't
// spuriously dirty. Skip for inline sessions — their own isDirty bridges.
            onIndent = {
                guarded {
                    activeController.indent()
                    if (!inlineEditState.isActive) editorContent.markUnsaved()
                }
            },
            onUnindent = {
                guarded {
                    activeController.unindent()
                    if (!inlineEditState.isActive) editorContent.markUnsaved()
                }
            },
            indentState = activeController.getIndentState(),
            unindentState = activeController.getUnindentState(),
            onMoveUp = {
                guarded {
                    if (activeController.moveUp()) {
                        if (!inlineEditState.isActive) {
                            editorContent.updateContent(editorState.text)
                            editorContent.markUnsaved()
                        }
                    }
                }
            },
            onMoveDown = {
                guarded {
                    if (activeController.moveDown()) {
                        if (!inlineEditState.isActive) {
                            editorContent.updateContent(editorState.text)
                            editorContent.markUnsaved()
                        }
                    }
                }
            },
            moveUpState = activeController.getMoveUpState(),
            moveDownState = activeController.getMoveDownState(),
            onRecycle = {
                guarded {
                    if (activeController.recycle()) {
                        if (!inlineEditState.isActive) {
                            editorContent.updateContent(editorState.text)
                            editorContent.markUnsaved()
                        }
                    }
                }
            },
            recycleState = activeController.getRecycleState(),
            onPaste = { clipText, html -> guarded { activeController.paste(clipText, html) } },
            isPasteEnabled = (editorContent.isMainContentFocused || inlineEditState.isActive) &&
                !(inlineEditState.activeSession?.editorState?.hasSelection ?: editorState.hasSelection),
            onAddAlarm = {
                val activeState = coordinator.activeState
                activeController.commitUndoState(continueEditing = true)
                alarmDialog.openForNewAlarm(
                    lineContent = TextLineUtils.trimLineForAlarm(activeState.currentLine?.text ?: ""),
                    lineIndex = activeState.focusedLineIndex,
                    inlineSession = coordinator.activeSession,
                )
            },
            isAlarmEnabled = (editorContent.isMainContentFocused || inlineEditState.isActive) &&
                !coordinator.activeState.hasSelection,
            onCopyReference = copyLineReference,
            onMarkCancelled = {
                guarded { activeController.cancelTasks(coordinator.activeState.focusedLineId) }
            },
        )

        if (agentCommandEnabled) {
            AgentCommandSection(
                isExpanded = isAgentSectionExpanded,
                onExpandedChange = { isAgentSectionExpanded = it },
                agentCommand = agentCommand,
                onAgentCommandChange = { agentCommand = it },
                isProcessing = isAgentProcessing,
                onSendCommand = {
                    currentNoteViewModel.processAgentCommand(editorContent.userContent, agentCommand)
                    agentCommand = ""
                },
                mainContentFocusRequester = editorContent.mainContentFocusRequester,
                enabled = isOnline,
            )
        }
    }
}

/**
 * Splits cleanly between recurring and single-instance directives based on the
 * IDs in [tapInfo]. The async fetch arms `alarmDialog.alarm` and flips
 * `showDialog` only after the alarm record returns, so a missing alarm doesn't
 * leave the dialog open with no contents.
 */
private fun openAlarmDialogForTappedSymbol(
    tapInfo: SymbolTapInfo,
    editorState: EditorState,
    alarmDialog: AlarmDialogState,
    alarmManager: NoteAlarmManager,
    inlineSession: InlineEditSession?,
) {
    val lineContent = TextLineUtils.trimLineForAlarm(
        editorState.lines.getOrNull(tapInfo.lineIndex)?.text ?: ""
    )
    when {
        tapInfo.recurringAlarmId != null -> {
            alarmDialog.beginOpenForTappedRecurring(
                lineContent = lineContent,
                lineIndex = tapInfo.lineIndex,
                recurringId = tapInfo.recurringAlarmId,
                directiveText = AlarmSymbolUtils.recurringAlarmDirective(tapInfo.recurringAlarmId),
                inlineSession = inlineSession,
            )
            alarmManager.fetchRecurringAlarmInstance(tapInfo.recurringAlarmId) { alarm ->
                alarmDialog.alarm = alarm
                alarmDialog.showDialog = true
            }
        }
        tapInfo.alarmId != null -> {
            alarmDialog.beginOpenForTappedAlarm(
                lineContent = lineContent,
                lineIndex = tapInfo.lineIndex,
                alarmId = tapInfo.alarmId,
                directiveText = AlarmSymbolUtils.alarmDirective(tapInfo.alarmId),
                inlineSession = inlineSession,
            )
            alarmManager.fetchAlarmById(tapInfo.alarmId) { alarm ->
                alarmDialog.alarm = alarm
                alarmDialog.showDialog = true
            }
        }
    }
}

// --- Extracted effect composables ---

/**
 * Handles auto-save on lifecycle events (background, dispose) and undo state persistence.
 * Saves both the main note and all dirty inline edit sessions.
 */
@Composable
private fun LifecycleAutoSaveEffect(
    controller: EditorController,
    currentNoteViewModel: CurrentNoteViewModel,
    recentTabsViewModel: RecentTabsViewModel,
    userContent: String,
    isSaved: Boolean,
    isNoteDeleted: Boolean,
    currentNoteId: String?,
    inlineEditState: InlineEditState?,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentUserContent by rememberUpdatedState(userContent)
    val currentIsSaved by rememberUpdatedState(isSaved)
    val currentIsNoteDeleted by rememberUpdatedState(isNoteDeleted)
    val currentNoteIdForPersistence by rememberUpdatedState(currentNoteId)
    val currentInlineEditState by rememberUpdatedState(inlineEditState)

    // Track whether the dirty-note save has already fired (ON_STOP or onDispose —
    // whichever runs first). Without this guard, both fire saveAll with the same
    // content, launching two concurrent persistCurrentNote coroutines that race and
    // can produce duplicate or conflicting Firestore writes.
    val alreadySaved = remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                controller.commitUndoState()
                currentNoteIdForPersistence?.let { noteId ->
                    UndoStatePersistence.saveStateBlocking(context, noteId, controller.undoManager)
                }
                // Save when the main note is dirty OR any embedded session is —
                // otherwise a dirty embedded edit (incl. a structural indent) is
                // lost on backgrounding when the parent note wasn't touched.
                val dirtySessions = currentInlineEditState?.getAllDirtySessions() ?: emptyList()
                if (!alreadySaved.value && (!currentIsSaved || dirtySessions.isNotEmpty()) && currentUserContent.isNotEmpty()) {
                    val noteLines = safePanicSaveLines(controller, currentUserContent, "ON_STOP")
                        ?: return@LifecycleEventObserver
                    alreadySaved.value = true
                    currentNoteViewModel.saveAll(
                        noteLines,
                        dirtySessions,
                        controller.consumePendingSoftDeletes(),
                    )
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            controller.commitUndoState()
            currentNoteIdForPersistence?.let { noteId ->
                UndoStatePersistence.saveStateBlocking(context, noteId, controller.undoManager)
            }
            val dirtySessions = currentInlineEditState?.getAllDirtySessions() ?: emptyList()
            // Save when the main note is dirty OR any embedded session is — a
            // dirty embedded edit must persist on dispose even if the parent
            // note was untouched.
            if ((!currentIsSaved || dirtySessions.isNotEmpty()) && currentUserContent.isNotEmpty()) {
                val noteLines = safePanicSaveLines(controller, currentUserContent, "onDispose")
                    ?: return@onDispose
                recentTabsViewModel.cacheNoteContent(
                    currentNoteIdForPersistence!!,
                    noteLines,
                    currentIsNoteDeleted,
                    isDirty = true
                )
                recentTabsViewModel.updateTabDisplayText(currentNoteIdForPersistence!!, currentUserContent)
                if (!alreadySaved.value) {
                    currentNoteViewModel.saveAll(
                        noteLines,
                        dirtySessions,
                        controller.consumePendingSoftDeletes(),
                    )
                }
            }
        }
    }
}

/**
 * Returns the editor's lines to save, or null (with a warning log) when
 * the editor and the ViewModel's userContent disagree. The disagreement
 * is the panic-save degenerate case: editor reset to default while
 * userContent still has the real note. Saving in that state would write
 * an empty doc over the real one — only the content-drop guard caught
 * this in the wild, and we'd rather refuse the save up front.
 */
private fun safePanicSaveLines(
    controller: EditorController,
    currentUserContent: String,
    trigger: String,
): List<org.alkaline.taskbrain.data.NoteLine>? {
    val noteLines = controller.state.toNoteLines()
    val editorContent = noteLines.joinToString("\n") { it.content }
    // A live band reorder permutes the editor without updating the userContent mirror; that is not
    // the degenerate state this guard exists for, so compare in band order.
    if (!org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils.sameInBandOrder(editorContent.split("\n"), currentUserContent.split("\n"))) {
        Log.w(
            "CurrentNoteScreen",
            "$trigger panic save: editor/userContent mismatch — refusing to save. " +
                "editorLines=${noteLines.size} editorLen=${editorContent.length} " +
                "userContentLen=${currentUserContent.length}"
        )
        return null
    }
    return noteLines
}

/**
 * Handles initial data loading: note content, undo restoration, tab loading, and retry logic.
 */
@Composable
private fun DataLoadingEffects(
    displayedNoteId: String?,
    loadStatus: LoadStatus?,
    tabsError: TabsError?,
    userContent: String,
    isSaved: Boolean,
    editorState: EditorState,
    controller: EditorController,
    session: EditSession,
    editorHasFocus: Boolean,
    currentNoteViewModel: CurrentNoteViewModel,
    recentTabsViewModel: RecentTabsViewModel,
    inlineEditState: InlineEditState?,
    onContentLoaded: (String) -> Unit,
) {
    val context = LocalContext.current

    // Load content when displayed note changes.
    // Flush any dirty inline edit to NoteStore before loading the new note.
    // Focus loss fires AFTER recomposition, so the inline edit's onSave hasn't
    // run yet — push the dirty content to NoteStore here so loadContent sees it.
    LaunchedEffect(displayedNoteId) {
        inlineEditState?.activeSession?.let { session ->
            if (session.isDirty) {
                // Only save if the session's content is actually NEWER than NoteStore.
                // The user may have edited the note directly (on another tab) after the
                // inline session was created — NoteStore would have the newer content.
                // Saving the stale session content would overwrite the direct edit.
                // (the flip): `session.text`/`savedBaseline` are the editor's
                // TAB-FREE joined form, but `NoteStore.getNote().text` re-prefixes tabs.
                // Compare like-for-like on the editor form (tabs stripped per line) so a
                // multi-level note isn't misread as a concurrent direct edit — which
                // would drop the dirty inline session on note switch.
                val storeContent = NoteStore.getNote(session.noteId)?.text
                    ?.split("\n")?.joinToString("\n") { it.trimStart('\t') }
                val sessionContent = session.text
                if (storeContent == null || storeContent == session.savedBaseline || sessionContent == storeContent) {
                    // Safe: NoteStore hasn't changed since the session started (or
                    // already matches it), so we're not clobbering a concurrent
                    // direct edit. Save unconditionally — `session.isDirty` above
                    // already established there's a change to persist, and a
                    // structural indent/unindent/move changes `parentBranchId` but
                    // NOT text. An inner `storeContent != sessionContent` text gate
                    // (removed) dropped exactly those structural edits on note switch
                    // — the reported "embedded indent doesn't propagate" bug.
                    currentNoteViewModel.directiveManager.saveInlineEditSession(
                        session = session,
                        onFailure = { e ->
                            currentNoteViewModel.reportInlineSaveFailure(session.noteId, e)
                        },
                    )
                }
                // else: NoteStore has different content from a direct edit — don't overwrite
            }
        }
        // Skip if the VM is already loading or has loaded this same note.
        // On startup, displayedNoteId transitions null→noteId: the first fire
        // calls loadContent(null) which resolves the last-viewed note and
        // starts a Firestore load (status=Loading); the second fire arrives
        // before that load completes, so a Success-only check would re-issue
        // the same fetch. Treat Loading-for-this-note as already handled.
        val alreadyTargetingThisNote = displayedNoteId != null &&
            displayedNoteId == currentNoteViewModel.getCurrentNoteId() &&
            currentNoteViewModel.loadStatus.value.let { status ->
                status is LoadStatus.Loading ||
                    (status is LoadStatus.Success && status.noteId == displayedNoteId)
            }
        if (!alreadyTargetingThisNote) {
            currentNoteViewModel.loadContent(displayedNoteId, recentTabsViewModel)
        }
    }

    // Re-execute directives when notes cache is refreshed
    LaunchedEffect(Unit) {
        currentNoteViewModel.directiveManager.notesCacheRefreshed.collect {
            if (userContent.isNotEmpty()) {
                currentNoteViewModel.directiveManager.bumpDirectiveCacheGeneration()
            }
        }
    }

    // Update content when loaded from ViewModel
    LaunchedEffect(loadStatus) {
        if (loadStatus is LoadStatus.Success) {
            // Guard: only apply content if it's for the currently displayed note.
            // Stale results from a previous loadContent can arrive after a tab switch.
            if (loadStatus.noteId != displayedNoteId) return@LaunchedEffect
            val loadedContent = loadStatus.content
            // Decide whether to reload by comparing the editor against the loaded
            // state STRUCTURALLY — per line, tab-free text + structural parent
            // (parentBranchId) — rather than comparing joined strings. Depth's
            // source of truth is parentBranchId (one valid depth per direct parent),
            // and loadStatus.content re-prefixes depth tabs while the editor is
            // tab-free, so a string compare either fires on every indented line's
            // own save echo (rebuild → focus drop → keyboard flicker) or, if tab-
            // stripped, silently misses an external re-indent / reparent. Comparing
            // editorState directly also drops the flip-floppy tab-ful/tab-free
            // `userContent` mirror from the decision. See [structuralSignature].
            // In band order: a live band reorder permutes the editor's lines, which is not a
            // content change (comparing in order reloaded the editor and dropped focus).
            val contentChanged = loadedDiffersFromEditor(loadStatus.lines, editorState)
            // Capture focus BEFORE reloadFrom rebuilds the lines (which drops it).
            val hadFocus = editorHasFocus
            if (contentChanged) {
                onContentLoaded(loadedContent)
                // Shared external-reload body (EditSession.reloadFrom): drops the
                // pending-soft-delete tracker (a reload supersedes any local
                // removals), re-inits the editor (BEFORE the undo baseline is
                // captured below — else undo could restore to an empty editor and
                // LOSE USER DATA), and re-anchors the session baseline + 3-way-
                // merge base. Same sequence the inline sessions use.
                session.reloadFrom(
                    loadStatus.lines,
                    preserveCursor = editorState.lines.isNotEmpty(),
                )
            }

            // Always set up undo state (needed even for cached content on initial load)
            val noteIdForRestore = currentNoteViewModel.getCurrentNoteId()
            val restored = UndoStatePersistence.restoreState(context, noteIdForRestore, controller.undoManager)
            if (!restored) {
                controller.resetUndoHistory()
            }
            if (!controller.undoManager.hasBaseline) {
                controller.undoManager.setBaseline(editorState)
            }
            controller.undoManager.beginEditingLine(editorState, editorState.focusedLineId)
            // Do NOT grab focus on note open/switch. The default state is
            // unfocused so the soft keyboard stays down and the user sees as much
            // of the note as possible (an explicit product choice; web auto-focuses
            // on open but has no soft keyboard, so this is an intentional non-parity
            // — see docs/cross-platform-non-parity.md). Two exceptions grab focus:
            //  (1) A BRAND-NEW note (just created via "+" or the first-note path):
            //      the create site flags its id, consumed one-shot here — an empty
            //      note has nothing to scan, so focus it to type immediately.
            //  (2) A reload that rebuilt the lines while the editor was focused
            //      going in (typing then saving: the save re-emits LoadStatus with
            //      re-sorted/normalized content → contentChanged → reloadFrom
            //      rebuilds the lines → focus is dropped; re-grab so the keyboard
            //      doesn't retract mid-edit).
            // requestFocusUpdate fires the focus effect, whose focusable() bring-
            // into-view scrolls to the focused line — but the blur-on-scroll-off
            // effect guarantees focus only exists while the caret is ON-screen, so
            // re-grabbing here can't scroll a multi-screen note away (the checkbox
            // case had already blurred because the caret was scrolled off, so
            // hadFocus is false there). Genuine link navigation to a target line
            // uses focusLine + requestScrollIntoView (~L765). Consume the created-
            // focus flag unconditionally (before the ||) so it's always cleared.
            val newlyCreated = currentNoteViewModel.consumeCreatedFocus(loadStatus.noteId)
            if (newlyCreated || (contentChanged && hadFocus)) {
                editorState.requestFocusUpdate()
            }


        }
    }


    // Auto-retry on transient load failures
    var loadRetryCount by remember(displayedNoteId) { mutableIntStateOf(0) }
    LaunchedEffect(loadStatus, loadRetryCount) {
        if (loadStatus is LoadStatus.Error && loadRetryCount < 2) {
            delay(1500)
            loadRetryCount++
            currentNoteViewModel.loadContent(displayedNoteId, recentTabsViewModel)
        }
    }

    // The ViewModel's init block kicks off the Firestore listener; the cache
    // flow into _tabs is the load path. Surface listener errors and clear them
    // after a short delay so transient failures don't leave a sticky banner.
    val tabsError2 = tabsError
    var tabsRetryCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(tabsError2, tabsRetryCount) {
        if (tabsError2 != null && tabsRetryCount < 2) {
            delay(1500)
            tabsRetryCount++
            recentTabsViewModel.clearError()
        }
    }
}

/**
 * Handles content sync: tab updates, save status, content modification signals, alarm creation.
 */
@Composable
private fun ContentSyncEffects(
    currentNoteId: String?,
    loadStatus: LoadStatus?,
    saveStatus: UnifiedSaveStatus?,
    contentModified: Boolean,
    alarmCreated: AlarmCreatedEvent?,
    userContent: String,
    isNoteDeleted: Boolean,
    editorState: EditorState,
    controller: EditorController,
    inlineEditState: InlineEditState,
    currentNoteViewModel: CurrentNoteViewModel,
    recentTabsViewModel: RecentTabsViewModel,
    onContentChanged: (String) -> Unit,
    onSavedChanged: (Boolean) -> Unit,
) {
    // Update tab when note is loaded
    LaunchedEffect(loadStatus, currentNoteId) {
        if (loadStatus is LoadStatus.Success && currentNoteId != null) {
            recentTabsViewModel.onNoteOpened(currentNoteId, loadStatus.content)
        }
    }

    // React to content modification signal (e.g. from Agent)
    LaunchedEffect(contentModified) {
        if (contentModified) {
            onSavedChanged(false)
            controller.resetUndoHistory()
            currentNoteId?.let { recentTabsViewModel.invalidateCache(it) }
        }
    }

    // Handle save status changes
    LaunchedEffect(saveStatus) {
        if (saveStatus is UnifiedSaveStatus.Saved) {
            onSavedChanged(true)
            currentNoteViewModel.markAsSaved()
            // Use saveStatus.noteId (not currentNoteId) because a tab switch
            // may have changed currentNoteId before the save completed.
            if (saveStatus.noteId == currentNoteId && userContent.isNotEmpty()) {
                recentTabsViewModel.updateTabDisplayText(saveStatus.noteId, userContent)
            }
        }
    }

    // Note: Tab removal on delete is handled by the onDeleteNote callback in NoteStatusBar,
    // which closes the tab and navigates to the next one in a single step.

    LaunchedEffect(alarmCreated) {
        alarmCreated?.let { event ->
            event.alarmSnapshot?.let { snapshot ->
                val session = inlineEditState.activeSession
                val isInlineAlarm = session != null && snapshot.branchId == session.noteId
                val targetController = if (isInlineAlarm) session!!.controller else controller
                targetController.recordAlarmCreation(snapshot)
            }
            currentNoteViewModel.directiveManager.bumpDirectiveCacheGeneration()
            currentNoteViewModel.alarmManager.clearAlarmCreatedEvent()
        }
    }
}

/**
 * Handles directive mutations that affect the current note's editor content.
 */
@Composable
private fun DirectiveMutationEffect(
    currentNoteId: String?,
    userContent: String,
    editorState: EditorState,
    controller: EditorController,
    currentNoteViewModel: CurrentNoteViewModel,
    inlineEditState: InlineEditState?,
    onContentChanged: (String, TextFieldValue) -> Unit,
    onMarkUnsaved: () -> Unit,
) {
    // Key on currentNoteId too: the callback closes over currentNoteId (and the
    // per-note editorState / onContentChanged) and gates on `noteId == currentNoteId`.
    // Without currentNoteId in the key, navigating to a note via a path that keeps
    // `controller` stable (link/tab, or the effect running before the id settled)
    // leaves a STALE currentNoteId captured — the gate then fails and directive
    // mutations (e.g. an append-button tap) silently no-op.
    DisposableEffect(currentNoteViewModel, controller, currentNoteId) {
        currentNoteViewModel.directiveManager.onEditorContentMutated = { noteId, newContent, mutationType, alreadyPersisted, appendedText ->
            // Apply the mutation surgically (only affected lines touched, so every other
            // line keeps its branchIds) to whichever editor owns this note — the main
            // editor, or the embedded session a button executed inside. Shared so main
            // and embedded can't drift on how a directive mutation lands.
            if (noteId == currentNoteId) {
                if (applySurgicalDirectiveMutation(editorState, mutationType, newContent, appendedText)) {
                    val updatedText = editorState.text
                    onContentChanged(updatedText, TextFieldValue(updatedText, TextRange(updatedText.length)))
                }
                if (!alreadyPersisted) onMarkUnsaved()
                controller.resetUndoHistory()
            } else {
                // Embedded session: it goes dirty (its onTextChange re-renders + flips the
                // parent Save button) and the parent screen's save orchestration persists
                // it — the embedded parallel of the main note's mark-unsaved above.
                inlineEditState?.getSession(noteId)?.let { session ->
                    if (applySurgicalDirectiveMutation(session.editorState, mutationType, newContent, appendedText)) {
                        session.controller.resetUndoHistory()
                    }
                }
            }
        }
        onDispose {
            currentNoteViewModel.directiveManager.onEditorContentMutated = null
        }
    }
}

/**
 * Apply a directive content mutation surgically to [editorState] (main editor's or an
 * embedded session's). Returns whether the editor content changed — `PATH_CHANGED`
 * doesn't touch content, and a `CONTENT_APPENDED` with no text is a no-op.
 */
private fun applySurgicalDirectiveMutation(
    editorState: EditorState,
    mutationType: MutationType,
    newContent: String,
    appendedText: String?,
): Boolean = when (mutationType) {
    MutationType.CONTENT_CHANGED -> {
        editorState.replaceFirstLineContent(newContent)
        true
    }
    MutationType.CONTENT_APPENDED -> {
        if (appendedText != null) {
            editorState.appendContent(appendedText)
            true
        } else false
    }
    MutationType.PATH_CHANGED -> false
}

/**
 * Status bar with undo/redo handling extracted from the main composable.
 */
@Composable
private fun NoteStatusBar(
    saveStatus: UnifiedSaveStatus?,
    noteNeedsFix: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    isNoteDeleted: Boolean,
    userContent: String,
    editorState: EditorState,
    controller: EditorController,
    coordinator: SelectionCoordinator,
    unifiedUndoManager: UnifiedUndoManager,
    currentNoteViewModel: CurrentNoteViewModel,
    inlineEditState: InlineEditState?,
    onContentChanged: (String) -> Unit,
    onSyncUserContent: (String) -> Unit,
    onMarkUnsaved: () -> Unit,
    showCompleted: Boolean,
    onDeleteNote: () -> Unit,
    onCopyReference: (() -> Unit)?,
    onAddNote: () -> Unit,
    showOfflineIcon: Boolean,
) {
    val bandScope = rememberCoroutineScope()
    val bandContext = LocalContext.current
    val settingsVersion by DisplaySettingsStore.version.collectAsState()
    val toggleBand: (CollapsibleBand) -> Unit = { band ->
        val context = controller.state.parentId
        // What the top level shows (the note's own setting, then the default) — the state the menu flips.
        val previous = DisplaySettingsStore.resolve(context, listOf(context), band, showCompleted)
        bandScope.launch {
            try { DisplaySettingsStore.resetBand(context, band, if (previous == BandState.Collapsed) BandState.Expanded else BandState.Collapsed) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { Toast.makeText(bandContext, e.message, Toast.LENGTH_LONG).show() }
        }
    }
    settingsVersion
    val activeContextId = coordinator.activeSession?.let { inlineContextId(it.noteId) } ?: MAIN_CONTEXT_ID
    val activateEditorByContextId: (String) -> Unit = { contextId ->
        if (contextId == MAIN_CONTEXT_ID) {
            coordinator.activate(EditorId.Parent)
        } else {
            coordinator.activate(EditorId.View(noteIdFromInlineContextId(contextId)))
        }
    }

    // Concurrent-edit auto-heal: if a peer's save clobbered one of OUR lines out of
    // its parent's children (leaving it a stray → needsFix), we're the originator
    // and still hold it in position (the needsFix reload is skipped, so the editor
    // keeps our order). Re-save to re-link it where it belongs. Only the owning
    // client matches editorOwnsOrphan, so peers leave it alone and this can't
    // ping-pong. Skips while dirty/saving so it never fights a live edit or itself.
    // Keyed on saveStatus too so that if needsFix arrives WHILE dirty/saving, the
    // effect re-checks and heals once the save settles (rather than skipping forever).
    LaunchedEffect(noteNeedsFix, saveStatus) {
        if (!noteNeedsFix) return@LaunchedEffect
        if (saveStatus is UnifiedSaveStatus.Dirty || saveStatus is UnifiedSaveStatus.Saving) return@LaunchedEffect
        val branchIds = editorState.lines.map { it.branchIds.firstOrNull() ?: "" }
        if (!editorOwnsOrphan(branchIds, NoteStore::getBranch)) return@LaunchedEffect
        // Auto-heal fires with a line possibly still focused (no blur to trigger the
        // click-away trim), so run the full save transforms on the main controller.
        controller.prepareForSave()
        controller.commitUndoState(continueEditing = true)
        currentNoteViewModel.saveAll(
            editorState.toNoteLines(),
            inlineEditState?.getAllDirtySessions() ?: emptyList(),
            controller.consumePendingSoftDeletes(),
        )
    }

    StatusBar(
        saveStatus = saveStatus ?: UnifiedSaveStatus.Idle,
        noteNeedsFix = noteNeedsFix,
        onSaveClick = {
            // Save transforms (autocomplete trailing-space trim, completed-sort) run on
            // the main controller here (before toNoteLines reads it); saveAll runs them
            // on every dirty embedded session, so all save paths stay in lockstep.
            // commitUndoState is main-only (global undo).
            controller.prepareForSave()
            controller.commitUndoState(continueEditing = true)
            currentNoteViewModel.saveAll(
                editorState.toNoteLines(),
                inlineEditState?.getAllDirtySessions() ?: emptyList(),
                controller.consumePendingSoftDeletes(),
            )
        },
        onAddNote = onAddNote,
        canUndo = canUndo,
        canRedo = canRedo,
        onUndoClick = {
            val expandedHashes = currentNoteViewModel.directiveManager.getExpandedDirectiveHashes()
            val result = unifiedUndoManager.undo(activeContextId, activateEditorByContextId)
            if (result != null) {
                onSyncUserContent(editorState.text)
                onMarkUnsaved()
                currentNoteViewModel.directiveManager.restoreExpandedDirectiveHashes(expandedHashes)
                result.snapshot.createdAlarm?.let { alarm ->
                    currentNoteViewModel.alarmManager.deleteAlarmPermanently(alarm.id)
                }
            }
        },
        onRedoClick = {
            val expandedHashes = currentNoteViewModel.directiveManager.getExpandedDirectiveHashes()
            val result = unifiedUndoManager.redo(activeContextId, activateEditorByContextId)
            if (result != null) {
                onSyncUserContent(editorState.text)
                onMarkUnsaved()
                currentNoteViewModel.directiveManager.restoreExpandedDirectiveHashes(expandedHashes)
                result.snapshot.createdAlarm?.let { alarm ->
                    currentNoteViewModel.alarmManager.recreateAlarm(
                        alarmSnapshot = alarm,
                        onAlarmCreated = { newId ->
                            controller.updateLastUndoAlarmId(newId)
                            // Update alarm directive in text with new ID.
                            val oldDirective = AlarmSymbolUtils.alarmDirective(alarm.id)
                            val newDirective = AlarmSymbolUtils.alarmDirective(newId)
                            val before = editorState.text
                            editorState.replaceDirectiveText(oldDirective, newDirective)
                            if (editorState.text != before) {
                                onContentChanged(editorState.text)
                                currentNoteViewModel.saveContent(editorState.toNoteLines())
                            }
                        },
                        onFailure = { errorMessage ->
                            val rollbackSnapshot = controller.undo()
                            val rollbackSucceeded = rollbackSnapshot != null
                            if (rollbackSucceeded) onContentChanged(editorState.text)
                            currentNoteViewModel.alarmManager.showRedoRollbackWarning(rollbackSucceeded, errorMessage)
                        }
                    )
                }
            }
        },
        menu = NoteMenuActions(
            isDeleted = isNoteDeleted,
            collapsedBands = CollapsibleBand.entries.associateWith { DisplaySettingsStore.resolve(controller.state.parentId, listOf(controller.state.parentId), it, showCompleted) == BandState.Collapsed },
            onBandToggle = toggleBand,
            onCopyReferenceClick = onCopyReference,
            onDeleteClick = onDeleteNote,
            onUndeleteClick = { currentNoteViewModel.undeleteCurrentNote(onSuccess = {}) },
        ),
        showOfflineIcon = showOfflineIcon
    )
}

@Preview(showBackground = true)
@Composable
fun CurrentNoteScreenPreview() {
    CurrentNoteScreen()
}
