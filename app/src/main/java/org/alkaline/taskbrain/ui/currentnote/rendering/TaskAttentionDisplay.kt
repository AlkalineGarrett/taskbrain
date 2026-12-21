package org.alkaline.taskbrain.ui.currentnote.rendering

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.alkaline.taskbrain.dsl.TaskAttention
import org.alkaline.taskbrain.ui.currentnote.*
import org.alkaline.taskbrain.data.*
import kotlinx.coroutines.launch
import org.alkaline.taskbrain.ui.currentnote.LineState
import org.alkaline.taskbrain.ui.currentnote.EditorController
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils
import org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils.CompletedDisplay
import org.alkaline.taskbrain.ui.currentnote.util.IndentationUtils
import org.alkaline.taskbrain.ui.currentnote.util.applyTaskAttention
import java.time.ZoneId

internal data class LiveAttentionDisplay(val display: CompletedDisplay, val expand: (Int, Int) -> Unit)

/** Render-only deadlines, canceled while inactive and recomputed on resume. */
@Composable
internal fun rememberTaskAttentionDisplay(
    base: CompletedDisplay, lines: List<LineState>, texts: List<String>, controller: EditorController, isHopper: Boolean = false,
): LiveAttentionDisplay {
    val context = LocalDisplayContext.current ?: controller.state.parentId
    // Only the editor whose own note is the context (the main editor) keeps the cold-start snapshot
    // current. A view's embedded editors share the host's context: each patching it re-read the host's
    // whole snapshot — 180 times per tab switch to a 165-note view (1.5s of IO-thread work on a Galaxy S25).
    val ownsSnapshot = context == controller.state.parentId
    val inherited = LocalDisplayAncestors.current
    // Only the context note's showCompleted (null = not loaded) — not every NoteStore emission.
    val showCompletedFlow = remember(context) {
        NoteStore.notes.map { notes -> notes.find { it.id == context }?.showCompleted }.distinctUntilChanged()
    }
    val showCompleted by showCompletedFlow.collectAsState(NoteStore.notes.value.find { it.id == context }?.showCompleted)
    val version by DisplaySettingsStore.version.collectAsState()
    val scope = rememberCoroutineScope()
    // Keep the cold-start snapshot's collapse state current (only from server-delivered settings),
    // writing only when the settings changed since this editor last wrote them.
    var patchedSlices by remember(context) { mutableStateOf<Map<String, org.alkaline.taskbrain.data.DisplaySettings>?>(null) }
    LaunchedEffect(context, version) {
        if (!ownsSnapshot) return@LaunchedEffect
        val slices = DisplaySettingsStore.authoritativeSlices(context) ?: return@LaunchedEffect
        if (slices == patchedSlices) return@LaunchedEffect
        patchedSlices = slices
        val uid = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid ?: return@LaunchedEffect
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            org.alkaline.taskbrain.data.NoteSnapshotStore.patch(uid, context) { it.copy(displaySettings = slices) }
        }
    }
    DisposableEffect(context) { val stop = DisplaySettingsStore.subscribe(context); onDispose { stop() } }
    LaunchedEffect(context, showCompleted, version) { showCompleted?.let { DisplaySettingsStore.seed(context, it) } }
    val byId = remember(lines, lines.map { it.effectiveId }) { bandAncestorsById(lines) }
    val ancestry = mutableMapOf<Int, List<String>>()
    fun ancestors(index: Int) = ancestry.getOrPut(index) { bandAncestors(lines, index, controller.state.parentId, inherited, byId) }
    fun isCollapsed(index: Int, band: CollapsibleBand): Boolean =
        DisplaySettingsStore.resolve(context, ancestors(index), band, showCompleted ?: true) == BandState.Collapsed
    fun collapsed(index: Int, band: org.alkaline.taskbrain.dsl.VisibilityBand): Boolean = band.collapsible()?.let { isCollapsed(index, it) } ?: false
    version // Subscribe to optimistic settings and remote changes.
    val zone = ZoneId.systemDefault().id
    val configs = remember(texts, zone) { texts.map { TaskAttention.compile(it, zone) } }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val savedConfigs = remember(controller, controller.state.attentionSaveVersion, zone) { controller.state.savedAttentionTexts.mapValues { TaskAttention.compile(it.value, zone) } }
    val emptyConfig = remember(zone) { TaskAttention.compile("", zone) }
    val placementConfigs = remember(savedConfigs, emptyConfig, lines.map { it.effectiveId }) { lines.map { savedConfigs[it.effectiveId] ?: emptyConfig } }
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
        bandOrder.observe(ids, texts, now, zone, controller.state.attentionSaveVersion, placementConfigs)?.let { order ->
            controller.applyBandDisplayOrder(order.map { ids[it] }, now, zone)
        }
    }
    val historyIds = ids.filterIndexed { i, id -> configs[i].recurring && controller.state.isSavedBranchId(id) }.sorted()
    // Starts from the cold-start snapshot (if any) so completed rows paint before the live read,
    // which queues behind the note hydrate; the read replaces it.
    var history by remember(controller, controller.state.parentId) { mutableStateOf(org.alkaline.taskbrain.data.SnapshotOccurrences.get(controller.state.parentId)) }
    LaunchedEffect(historyIds, controller.state.attentionSaveVersion) {
        if (historyIds.isEmpty()) { history = emptyMap(); controller.state.occurrenceError = null; return@LaunchedEffect }
        try {
            val repo = org.alkaline.taskbrain.data.LineHistoryRepository()
            history = coroutineScope { historyIds.map { async { repo.readPage(it, 1, newestFirst = true) } }.awaitAll() }
                .flatten().associateBy { it.branchId }
            controller.state.occurrenceError = null
            val noteId = controller.state.parentId
            val read = history.values.toList()
            if (ownsSnapshot) com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid?.let { uid ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    org.alkaline.taskbrain.data.NoteSnapshotStore.patch(uid, noteId) { it.copy(occurrences = read) }
                }
            }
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
    val attention = applyTaskAttention(base, texts, placementConfigs, now, ::collapsed, isHopper)
    val headers = mutableMapOf<Int, BandHeader>()
    val groups = mutableSetOf<Pair<String, CollapsibleBand>>()
    // Single pass: bucket eligible line counts by (group root, band); each header reads its bucket.
    val groupCounts = mutableMapOf<Pair<String, CollapsibleBand>, Int>()
    placementConfigs.forEachIndexed { i, config ->
        if (i == 0) return@forEachIndexed
        val band = config.band(now).collapsible() ?: return@forEachIndexed
        val group = ancestors(i).first() to band
        groupCounts[group] = (groupCounts[group] ?: 0) + 1
    }
    placementConfigs.forEachIndexed { index, config ->
        val band = config.band(now).collapsible()
        if (band != null && index > 0 && index !in attention.effectiveHidden && groups.add(ancestors(index).first() to band)) {
            headers[index] = BandHeader(band, groupCounts[ancestors(index).first() to band] ?: 0)
        }
    }
    fun setCollapsed(index: Int, value: Boolean, explicit: CollapsibleBand? = null) {
        val band = explicit ?: placementConfigs.getOrNull(index)?.band(now)?.collapsible() ?: return
        scope.launch {
            try { DisplaySettingsStore.set(context, ancestors(index).firstOrNull() ?: context, band, if (value) BandState.Collapsed else BandState.Expanded) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { controller.state.occurrenceError = e.message }
        }
    }
    controller.state.displayAncestors = inherited
    controller.state.bandHeaders = headers
    controller.state.setBandCollapsed = ::setCollapsed
    controller.state.isBandCollapsed = ::isCollapsed
    var display = attention.display
    val slots = mutableMapOf<Int, List<String>>()
    configs.forEachIndexed { i, config ->
        if (!config.recurring || (isHopper && i in base.effectiveHidden)) return@forEachIndexed
        var depth = IndentationUtils.getIndentLevel(texts[i])
        for (ancestor in i - 1 downTo 0) {
            if (depth == 0) break
            val parentDepth = IndentationUtils.getIndentLevel(texts[ancestor])
            if (parentDepth < depth) {
                if (ancestor in display.effectiveHidden) return@forEachIndexed
                depth = parentDepth
            }
        }
        val end = org.alkaline.taskbrain.ui.currentnote.occurrenceViewEnd(texts, i)
        slots[end] = slots.getOrDefault(end, emptyList()) + ids[i]
    }
    controller.state.occurrenceSlots = slots
    display = display.copy(displayItems = display.displayItems.mapIndexed { itemIndex, item ->
        if (item is CompletedLineUtils.DisplayItem.CompletedPlaceholder && !item.scheduled) {
            val end = CompletedLineUtils.blockEndExclusive(display.displayItems, itemIndex, lines.size) - 1
            item.copy(count = item.count + slots.getOrDefault(end, emptyList()).count { it in history && controller.state.tabDepthsFromStructure()[ids.indexOf(it)] == item.indentLevel })
        } else item
    })
    for ((index, header) in headers.toMap()) if (header.band == CollapsibleBand.Completed) {
        headers[index] = header.copy(count = header.count + slots.values.flatten().count { it in history && ancestors(ids.indexOf(it)).first() == ancestors(index).first() })
    }
    controller.hiddenIndices = display.effectiveHidden
    controller.state.fadedLineIds = display.fadedIndices.mapNotNull { lines.getOrNull(it)?.effectiveId }.toSet()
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
    return LiveAttentionDisplay(display, expand = { start, _ -> setCollapsed(start, false) })
}
