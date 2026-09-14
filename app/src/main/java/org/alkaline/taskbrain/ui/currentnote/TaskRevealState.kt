package org.alkaline.taskbrain.ui.currentnote

/** Identity-based reveal lifetime: editing commits on group blur or save, never on a keystroke. */
class TaskRevealState {
    val shown = mutableSetOf<String>()
    private val dirty = mutableSetOf<String>()
    private var previous = emptyMap<String, String>()
    private var editing: String? = null
    private var saveVersion: Int? = null

    fun observe(ids: List<String>, texts: List<String>, focusedId: String?, version: Int, held: Set<String>): Set<Int> {
        val saved = saveVersion != null && saveVersion != version
        saveVersion = version
        if (saved) hide()
        if (editing != focusedId) editing = null
        shown.retainAll(ids.toSet())
        dirty.retainAll(ids.toSet())
        var owner: String? = null
        var ownerDepth = -1
        val owners = mutableMapOf<String, String>()
        ids.forEachIndexed { i, id ->
            val depth = texts[i].takeWhile { it == '\t' }.length
            if (depth <= ownerDepth) owner = null
            if (owner == null && id in shown) { owner = id; ownerDepth = depth }
            owner?.let { owners[id] = it }
            if (!saved && id in previous && previous[id] != texts[i]) {
                owner?.let { dirty.add(it) }
                if (id == focusedId) editing = id
            }
        }
        for (id in dirty.toList()) {
            if (focusedId == null || owners[focusedId] != id) { shown.remove(id); dirty.remove(id) }
        }
        previous = ids.zip(texts).toMap()
        return ids.indices.filter { ids[it] in shown || ids[it] in held || editing == ids[it] }.toSet()
    }
    fun show(ids: List<String>, texts: List<String>, start: Int, end: Int) {
        var depth = Int.MAX_VALUE
        for (i in start..end) {
            val current = texts[i].takeWhile { it == '\t' }.length
            if (current <= depth) { shown.add(ids[i]); depth = current }
        }
    }
    fun hideGroup(ids: List<String>, texts: List<String>, index: Int, overrides: Set<Int>): Set<String> {
        var owner: Int? = null
        fun depth(i: Int) = texts[i].takeWhile { it == '\t' }.length
        for (i in 0..index) {
            if (owner != null && depth(i) <= depth(owner!!)) owner = null
            if (owner == null && i in overrides) owner = i
        }
        val start = owner ?: index
        var end = start + 1
        while (end < ids.size && depth(end) > depth(start)) end++
        val group = ids.subList(start, end).toSet()
        shown.removeAll(group)
        dirty.removeAll(group)
        if (editing in group) editing = null
        return group
    }
    fun hide() { shown.clear(); dirty.clear(); editing = null }
}
