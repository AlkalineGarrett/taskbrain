package org.alkaline.taskbrain.ui.currentnote.rendering

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import org.alkaline.taskbrain.dsl.TaskAttention
import org.alkaline.taskbrain.ui.currentnote.TaskRevealState
import org.alkaline.taskbrain.ui.currentnote.LineState
import org.alkaline.taskbrain.ui.currentnote.EditorController
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils.CompletedDisplay
import org.alkaline.taskbrain.ui.currentnote.util.applyTaskAttention
import java.time.ZoneId

internal data class LiveAttentionDisplay(val display: CompletedDisplay, val reveal: (Int, Int) -> Unit, val revealedScheduled: Set<Int>, val hide: (Int) -> Unit)

/** Render-only deadlines, canceled while inactive and recomputed on resume. */
@Composable
internal fun rememberTaskAttentionDisplay(
    base: CompletedDisplay, lines: List<LineState>, texts: List<String>, controller: EditorController, isHopper: Boolean = false, showCompleted: Boolean = true,
): LiveAttentionDisplay {
    val notes by org.alkaline.taskbrain.data.NoteStore.notes.collectAsState()
    val note = notes.find { it.id == controller.state.parentId }
    LaunchedEffect(note?.showFuture, note?.showActive, note?.showHidden, controller.state.parentId) {
        controller.state.showFuture = note?.showFuture ?: true
        controller.state.showActive = note?.showActive ?: true
        controller.state.showHidden = note?.showHidden ?: true
    }
    controller.state.shownCompletedBand = showCompleted
    val zone = ZoneId.systemDefault().id
    val configs = remember(texts, zone) { texts.map { TaskAttention.compile(it, zone) } }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val reveal = remember(controller) { TaskRevealState() }
    var revealVersion by remember { mutableIntStateOf(0) }
    var hiddenDrafts by remember(controller, controller.state.attentionSaveVersion) { mutableStateOf<Set<String>>(emptySet()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(configs, lifecycle) {
        if (configs.none { it.startMs != null }) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = System.currentTimeMillis()
                val next = configs.mapNotNull { it.startMs }.filter { it > now }.minOrNull()
                delay(minOf(60_000L, next?.minus(now) ?: 60_000L).coerceAtLeast(1L))
            }
        }
    }
    val ids = lines.map { it.effectiveId }
    val bandOrder = remember(controller) { org.alkaline.taskbrain.ui.currentnote.TaskBandOrderState() }
    LaunchedEffect(controller, now, zone, controller.state.attentionSaveVersion) {
        bandOrder.observe(ids, texts, now, zone, controller.state.attentionSaveVersion)?.let {
            controller.applyBandDisplayOrder(it, now, zone)
        }
    }
    val historyIds = ids.filterIndexed { i, id -> configs[i].recurring && controller.state.isSavedBranchId(id) }.sorted()
    var history by remember(controller) { mutableStateOf<Map<String, org.alkaline.taskbrain.data.LineHistoryEntry>>(emptyMap()) }
    LaunchedEffect(historyIds, controller.state.attentionSaveVersion) {
        if (historyIds.isEmpty()) { history = emptyMap(); controller.state.occurrenceError = null; return@LaunchedEffect }
        try {
            val repo = org.alkaline.taskbrain.data.LineHistoryRepository()
            history = historyIds.flatMap { repo.readPage(it, 1, newestFirst = true) }.associateBy { it.branchId }
            controller.state.occurrenceError = null
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { controller.state.occurrenceError = e.message }
    }
    controller.state.occurrenceEntries = history

    val activations = remember(controller) { org.alkaline.taskbrain.ui.currentnote.TaskActivationState() }
    val activated = activations.observe(ids, configs, now, org.alkaline.taskbrain.data.NoteStore.getBranch(controller.state.parentId)?.updatedAt?.toDate()?.time)
    controller.state.futureLineIds = ids.filterIndexed { i, _ -> configs[i].band(now) == org.alkaline.taskbrain.dsl.VisibilityBand.Future }.toSet()
    controller.state.recentlyActivatedIds = activated
    controller.state.taskMarkers = ids.mapIndexed { i, id -> id to configs[i].marker(now) }.toMap()
    LaunchedEffect(activated) {
        if (activated.isNotEmpty()) { delay(5000); now = System.currentTimeMillis() }
    }
    val held = (controller.state.attentionHoldIds + ids.filter { !controller.state.isSavedBranchId(it) }) - hiddenDrafts
    revealVersion // Subscribe to explicit reveal/hide actions.
    val overrides = reveal.observe(ids, texts, controller.state.focusedLineId, controller.state.attentionSaveVersion, held)
    val attention = applyTaskAttention(base, texts, configs, now, overrides, isHopper, controller.state.showFuture, controller.state.showHidden, controller.state.showActive)
    var display = attention.display
    val slots = mutableMapOf<Int, List<String>>()
    configs.forEachIndexed { i, config ->
        if (!config.recurring || (isHopper && i in base.effectiveHidden)) return@forEachIndexed
        var depth = texts[i].takeWhile { it == '\t' }.length
        for (ancestor in i - 1 downTo 0) {
            if (depth == 0) break
            val parentDepth = texts[ancestor].takeWhile { it == '\t' }.length
            if (parentDepth < depth) {
                if (ancestor in display.effectiveHidden) return@forEachIndexed
                depth = parentDepth
            }
        }
        val end = org.alkaline.taskbrain.ui.currentnote.occurrenceViewEnd(texts, i)
        slots[end] = slots.getOrDefault(end, emptyList()) + ids[i]
    }
    controller.state.occurrenceSlots = slots
    if (!showCompleted) {
        display = display.copy(displayItems = display.displayItems.mapIndexed { itemIndex, item ->
            if (item is CompletedLineUtils.DisplayItem.CompletedPlaceholder && !item.scheduled) {
                val end = CompletedLineUtils.blockEndExclusive(display.displayItems, itemIndex, lines.size) - 1
                item.copy(count = item.count + slots.getOrDefault(end, emptyList()).count { it in history && controller.state.tabDepthsFromStructure()[ids.indexOf(it)] == item.indentLevel })
            } else item
        })
    }
    controller.state.activeHiddenIndices = attention.activeHidden
    controller.state.futureHiddenIndices = attention.futureHidden
    controller.state.scheduledHiddenLineIds = attention.scheduledHidden.map { ids[it] }.toSet()
    val hiddenIds = display.effectiveHidden.map { lines[it].effectiveId }.toSet()
    var previousHidden by remember(controller) { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(hiddenIds, controller) {
        val newlyHidden = hiddenIds - previousHidden
        previousHidden = hiddenIds
        if (newlyHidden.isNotEmpty()) {
            val state = controller.state
            if (state.focusedLineId in hiddenIds) {
                val currentHidden = state.lines.indices.filter { state.lines[it].effectiveId in hiddenIds }.toSet()
                val index = CompletedLineUtils.nearestVisibleLine(CompletedLineUtils.toTabIndentedTexts(state.lines), state.focusedLineIndex, currentHidden)
                state.lines.getOrNull(index)?.let { controller.setCursor(it.effectiveId, it.cursorPosition) }
            }
            if (state.hasSelection) state.clearSelection()
        }
    }
    return LiveAttentionDisplay(display, reveal = { start, end ->
        hiddenDrafts = hiddenDrafts - ids.subList(start, end + 1).toSet()
        reveal.show(ids, texts, start, end)
        revealVersion++
    }, revealedScheduled = attention.revealedScheduled, hide = { index ->
        hiddenDrafts = hiddenDrafts + (reveal.hideGroup(ids, texts, index, overrides) intersect held)
        revealVersion++
    })
}
