package org.alkaline.taskbrain.ui.currentnote

import org.alkaline.taskbrain.data.LineHistoryEntry
import org.alkaline.taskbrain.dsl.RecurrenceBookkeeping
import org.alkaline.taskbrain.data.LinePrefixes
import org.alkaline.taskbrain.ui.currentnote.util.IndentationUtils

fun occurrenceViewText(currentText: String, entry: LineHistoryEntry, checked: Boolean = true): String {
    var text = RecurrenceBookkeeping.removeDirective(RecurrenceBookkeeping.removeDirective(currentText, "due"), "resolved_at")
    entry.due?.let { text = RecurrenceBookkeeping.setTemporalDirective(text, "due", it.replace('T', ' ')) }
    entry.resolvedAt?.let { text = RecurrenceBookkeeping.setTemporalDirective(text, "resolved_at", it.replace('T', ' ')) }
    return LinePrefixes.addPrefix(text, if (checked) entry.glyph?.let { "$it " } ?: LinePrefixes.CHECKBOX_CHECKED else LinePrefixes.CHECKBOX_UNCHECKED)
}

fun occurrenceViewEnd(texts: List<String>, index: Int): Int {
    val depth = IndentationUtils.getIndentLevel(texts[index])
    var end = index
    while (end + 1 < texts.size && texts[end + 1].isNotBlank() && IndentationUtils.getIndentLevel(texts[end + 1]) >= depth) end++
    return end
}
