package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.dsl.TaskAttention
import org.alkaline.taskbrain.dsl.VisibilityBand

class TaskActivationState {
    private val previous = mutableMapOf<String, Pair<Long?, VisibilityBand>>()
    private val until = mutableMapOf<String, Long>()
    fun observe(ids: List<String>, configs: List<TaskAttention>, now: Long, savedAt: Long? = null): Set<String> {
        previous.keys.retainAll(ids.toSet())
        ids.forEachIndexed { i, id ->
            val config = configs[i]
            val band = config.band(now)
            val before = previous[id]
            if (band == VisibilityBand.Active && ((before?.second == VisibilityBand.Future && before.first == config.startMs) ||
                (before == null && savedAt != null && config.startMs != null && savedAt < config.startMs && config.startMs <= now))) {
                until[id] = now + 5000
            }
            previous[id] = config.startMs to band
        }
        until.entries.removeAll { it.value <= now || it.key !in ids }
        return until.keys.toSet()
    }
}

/** Saved membership freezes user changes until save; only arrivals reorder the live editor. */
class TaskBandOrderState {
    private var saved = emptyMap<String, TaskAttention>()
    private var bands = emptyMap<String, VisibilityBand>()
    private var version: Int? = null
    fun observe(ids: List<String>, texts: List<String>, now: Long, zone: String, saveVersion: Int, initialConfigs: List<TaskAttention>? = null): List<Int>? {
        val fresh = version != saveVersion
        if (fresh) {
            saved = ids.mapIndexed { i, id -> id to (initialConfigs?.get(i) ?: TaskAttention.compile(texts[i], zone)) }.toMap()
            version = saveVersion
        }
        val configs = ids.map { saved[it] ?: TaskAttention.compile("", zone) }
        val current = ids.mapIndexed { i, id -> id to configs[i].band(now) }.toMap()
        val arrival = ids.any { bands[it] == VisibilityBand.Future && current[it] == VisibilityBand.Active }
        bands = current
        return if (fresh || arrival)
            org.alkaline.taskbrain.ui.currentnote.util.CompletedLineUtils.sortCompletedToBottomIndexed(texts, now, zone, configs) else null
    }
}
