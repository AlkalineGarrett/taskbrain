package org.alkaline.taskbrain.ui.currentnote

import com.google.firebase.Timestamp
import org.alkaline.taskbrain.data.Alarm
import org.alkaline.taskbrain.data.AlarmMarkers
import org.alkaline.taskbrain.data.AlarmRepository
import org.alkaline.taskbrain.data.AlarmStatus
import org.alkaline.taskbrain.data.BranchIdSentinel
import org.alkaline.taskbrain.data.NoteLine
import org.alkaline.taskbrain.ui.currentnote.util.AlarmOverlayMapping
import org.alkaline.taskbrain.ui.currentnote.util.SymbolBadge
import org.alkaline.taskbrain.ui.currentnote.util.SymbolOverlay
import java.util.Date

/**
 * Pure logic extracted from CurrentNoteViewModel for testability.
 * These functions have no Android or ViewModel dependencies.
 */

// ==================== Alarm branchId sync ====================

/**
 * Determines which alarm-to-branchId updates are needed after a save.
 * Returns pairs of (alarmId, newBranchId) for alarms whose branchId is stale.
 */
internal data class AlarmBranchIdUpdate(val alarmId: String, val lineBranchId: String)

internal suspend fun findAlarmBranchIdUpdates(
    trackedLines: List<NoteLine>,
    getAlarmBranchId: suspend (alarmId: String) -> String?
): List<AlarmBranchIdUpdate> {
    val updates = mutableListOf<AlarmBranchIdUpdate>()
    for (line in trackedLines) {
        // Sentinel ids mark not-yet-allocated lines; alarm bindings only
        // apply to lines with real Firestore doc ids.
        if (BranchIdSentinel.isSentinel(line.branchId)) continue
        val lineBranchId = line.branchId
        for (occurrence in AlarmMarkers.findDirectiveOccurrences(line.content)) {
            val alarmId = occurrence.id
            val currentBranchId = getAlarmBranchId(alarmId) ?: continue
            if (currentBranchId != lineBranchId) {
                updates.add(AlarmBranchIdUpdate(alarmId, lineBranchId))
            }
        }
    }
    return updates
}

// ==================== Alarm ID extraction ====================

/**
 * Extracted alarm IDs from both [alarm("id")] and [recurringAlarm("id")] directives.
 */
internal data class ExtractedAlarmIds(
    val alarmIds: List<String>,
    val recurringAlarmIds: List<String>
) {
    operator fun plus(other: ExtractedAlarmIds) = ExtractedAlarmIds(
        alarmIds = (alarmIds + other.alarmIds).distinct(),
        recurringAlarmIds = (recurringAlarmIds + other.recurringAlarmIds).distinct()
    )

    companion object {
        val EMPTY = ExtractedAlarmIds(emptyList(), emptyList())
    }
}

/**
 * Extracts all distinct alarm IDs and recurring alarm IDs from directive markers in tracked lines.
 */
internal fun extractAlarmIds(trackedLines: List<NoteLine>): ExtractedAlarmIds {
    val alarmIds = mutableListOf<String>()
    val recurringAlarmIds = mutableListOf<String>()
    for (line in trackedLines) {
        for ((_, id, isRecurring) in AlarmMarkers.findDirectiveOccurrences(line.content)) {
            if (isRecurring) recurringAlarmIds.add(id) else alarmIds.add(id)
        }
    }
    return ExtractedAlarmIds(
        alarmIds = alarmIds.distinct(),
        recurringAlarmIds = recurringAlarmIds.distinct()
    )
}

/**
 * Extracts alarm IDs from raw content strings (e.g. view directive note content).
 */
internal fun extractAlarmIdsFromContent(contentLines: List<String>): ExtractedAlarmIds {
    if (contentLines.isEmpty()) return ExtractedAlarmIds.EMPTY
    // Synthetic sentinel: extractAlarmIds reads `content` only.
    return extractAlarmIds(contentLines.map { NoteLine(it, BranchIdSentinel.new(BranchIdSentinel.Origin.TYPED)) })
}

// ==================== Recurring alarm instance resolution ====================

/**
 * Fetches all instances for a recurring alarm and selects the current one.
 * Shared by all callers that need to resolve "which instance is current" for a recurrence.
 */
internal suspend fun AlarmRepository.resolveCurrentInstance(recurringAlarmId: String): Alarm? {
    val instances = getInstancesForRecurring(recurringAlarmId).getOrNull() ?: return null
    return selectCurrentInstance(instances)
}

// ==================== Recurring alarm instance selection ====================

/**
 * Selects today's alarm instance from a list of recurring instances.
 *
 * Priority:
 * 1. The instance whose due date is today (regardless of status)
 * 2. If no instance is due today, the most recent past instance
 *
 * Used as a fallback when [RecurringAlarm.currentAlarmId] is missing or stale.
 */
internal fun selectCurrentInstance(instances: List<Alarm>, now: Date = Date()): Alarm? {
    if (instances.isEmpty()) return null

    val calendar = java.util.Calendar.getInstance().apply { time = now }
    val todayYear = calendar.get(java.util.Calendar.YEAR)
    val todayDay = calendar.get(java.util.Calendar.DAY_OF_YEAR)

    fun Alarm.isDueToday(): Boolean {
        val dueDate = dueTime?.toDate() ?: return false
        val cal = java.util.Calendar.getInstance().apply { time = dueDate }
        return cal.get(java.util.Calendar.YEAR) == todayYear &&
            cal.get(java.util.Calendar.DAY_OF_YEAR) == todayDay
    }

    // Prefer today's instance
    val todayInstance = instances.find { it.isDueToday() }
    if (todayInstance != null) return todayInstance

    // No instance due today — pick the most recent past instance if it's still PENDING,
    // otherwise pick the earliest future instance
    val nowMs = now.time
    val mostRecentPast = instances
        .filter { (it.dueTime?.toDate()?.time ?: Long.MAX_VALUE) <= nowMs }
        .maxByOrNull { it.dueTime?.toDate()?.time ?: 0L }
    if (mostRecentPast?.status == AlarmStatus.PENDING) return mostRecentPast

    return instances
        .filter { (it.dueTime?.toDate()?.time ?: 0L) > nowMs }
        .minByOrNull { it.dueTime?.toDate()?.time ?: Long.MAX_VALUE }
        ?: mostRecentPast
}

// ==================== Symbol overlay computation ====================

/**
 * Computes [SymbolOverlay] list for alarm directives in a line.
 * Returns one overlay per directive, in left-to-right order.
 * Handles both [alarm("id")] and [recurringAlarm("id")] directives.
 */
internal fun computeSymbolOverlays(
    lineContent: String,
    alarmCache: Map<String, Alarm>,
    recurringAlarmCache: Map<String, Alarm>,
    now: Timestamp
): List<SymbolOverlay> {
    val occurrences = AlarmMarkers.findDirectiveOccurrences(lineContent)
    if (occurrences.isEmpty()) return emptyList()

    return occurrences.map { occurrence ->
        val alarm = if (occurrence.isRecurring) {
            recurringAlarmCache[occurrence.id]
        } else {
            alarmCache[occurrence.id]
        }
        if (alarm != null) {
            AlarmOverlayMapping.alarmToOverlay(alarm, now)
        } else {
            SymbolOverlay(symbol = AlarmMarkers.ALARM_SYMBOL, badge = SymbolBadge.None)
        }
    }
}

// ==================== NoteBranch ID resolution ====================

/**
 * Resolves branchId conflicts at save time.
 *
 * When multiple lines claim the same branchId (e.g., after a split), the line with
 * the most content (excluding prefix) keeps the branchId. Others get null, causing
 * a new Firestore document to be created.
 *
 * For lines with multiple branchIds (from merges), the first (primary) branchId is used.
 */
internal fun resolveBranchIds(
    contentLines: List<String>,
    lineBranchIds: List<List<String>>,
    parentIndices: List<Int>? = null,
): List<NoteLine> {
    data class LineCandidate(val index: Int, val branchId: String, val contentLength: Int)

    val candidates = contentLines.mapIndexedNotNull { index, text ->
        val primaryId = lineBranchIds.getOrElse(index) { emptyList() }.firstOrNull()
            ?: return@mapIndexedNotNull null
        val contentLength = LineState.extractPrefix(text).let { prefix ->
            text.substring(prefix.length).length
        }
        LineCandidate(index, primaryId, contentLength)
    }

    val branchIdWinner = candidates
        .groupBy { it.branchId }
        .mapValues { (_, candidates) -> candidates.maxByOrNull { it.contentLength }!!.index }

    return contentLines.mapIndexed { index, text ->
        val ids = lineBranchIds.getOrElse(index) { emptyList() }
        val primaryId = ids.firstOrNull()
        val resolvedId = if (primaryId != null && branchIdWinner[primaryId] == index) {
            primaryId
        } else {
            // Lost a duplicate-id conflict, or no id at all — produce a fresh
            // sentinel so the save planner allocates a new doc. Null is no
            // longer legal at save entry under the structural-identity
            // contract (see NoteRepository.planSave).
            BranchIdSentinel.new(BranchIdSentinel.Origin.SPLIT)
        }
        // Phase 6: carry the positional structural parent through unchanged --
        // this map preserves array order/length, so the index stays aligned.
        NoteLine(text, resolvedId, parentIndex = parentIndices?.getOrNull(index))
    }
}
