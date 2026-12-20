package org.alkaline.taskbrain.ui.currentnote.util

import org.alkaline.taskbrain.ui.currentnote.LineState
import org.alkaline.taskbrain.ui.currentnote.structuralIndentLevels

/**
 * Utility functions for calculating indentation levels and logical blocks.
 */
object IndentationUtils {

    /**
     * Gets the indentation level from a raw text string (number of leading tabs).
     * Empty strings have indent level 0. Retained for external tab-bearing text
     * (clipboard import, saveNoteFromText) — NOT for editor line depth, which is
     * structural (see the `List<LineState>` overload).
     */
    fun getIndentLevel(text: String): Int {
        if (text.isEmpty()) return 0
        return text.takeWhile { it == '\t' }.length
    }

    /**
     * Root and top-level are 0. Returns 0 if the line index is out of bounds.
     * O(lines): derives the whole note's structure. For several lines, call
     * [structuralIndentLevels] once and index it — per-line calls are O(n²).
     */
    fun getIndentLevel(lines: List<LineState>, lineIndex: Int): Int {
        if (lineIndex < 0 || lineIndex >= lines.size) return 0
        return structuralIndentLevels(lines).getOrElse(lineIndex) { 0 }
    }

    /**
     * Gets the logical block for a line: the line itself plus all deeper-indented children below it.
     * A logical block represents a parent line and all its nested children.
     */
    fun getLogicalBlock(lines: List<LineState>, startIndex: Int): IntRange {
        if (startIndex !in lines.indices) return startIndex..startIndex
        val levels = structuralIndentLevels(lines)
        val startIndent = levels[startIndex]
        var endIndex = startIndex
        for (i in (startIndex + 1) until lines.size) {
            if (levels[i] <= startIndent) break
            endIndex = i
        }
        return startIndex..endIndex
    }
}
