package org.alkaline.taskbrain.data

/**
 * Single source of truth for line prefix constants used in bullet lists and
 * checkboxes. Lives in the data layer (like [Checkbox]) so both data models
 * (e.g. AlarmMarkers) and the UI editor can depend on it downward — never the
 * reverse.
 */
object LinePrefixes {
    // Display prefixes (what the user sees)
    const val BULLET = "• "
    // Task glyphs are defined once in Checkbox.kt.
    const val CHECKBOX_UNCHECKED = "$UNCHECKED_GLYPH "
    const val CHECKBOX_CHECKED = "$CHECKED_GLYPH "
    const val CHECKBOX_CANCELLED = "$CANCELLED_GLYPH "
    const val CHECKBOX_IMPLIED = "$IMPLIED_GLYPH " // implied-completion (parent-clear cascade); see docs/unified-schedule.md

    // Source prefixes (what the user types)
    const val ASTERISK_SPACE = "* "
    const val BRACKETS_EMPTY = "[]"
    const val BRACKETS_CHECKED = "[x]"
    const val BRACKETS_CANCELLED = "[-]"

    // Indentation
    const val TAB = "\t"

    // All display prefixes recognized as a line prefix (continuation on Enter,
    // prefix stripping/replacement, clipboard). Cancelled and implied-complete are
    // recognized here so editing such a line behaves like any other task line;
    // continuation maps it back to unchecked.
    /**
     * [prefix] as displayed with render-only [markers] (⧖ future, ↺ recurring): after the glyph,
     * before its trailing space ("☐ " + "⧖" → "☐⧖ "), so glyphs stay aligned with unmarked lines.
     * The one place markers are placed; selection mapping uses [markerInsertIndex]. Web mirror:
     * withMarkers in editor/LinePrefixes.ts.
     */
    fun withMarkers(prefix: String, markers: String): String {
        if (markers.isEmpty()) return prefix
        val at = markerInsertIndex(prefix)
        return prefix.substring(0, at) + markers + prefix.substring(at)
    }

    /** Where [withMarkers] puts markers in [prefix]: before its trailing space, else at its end. */
    fun markerInsertIndex(prefix: String): Int = if (prefix.endsWith(" ")) prefix.length - 1 else prefix.length

    val LINE_PREFIXES = listOf(BULLET, CHECKBOX_UNCHECKED, CHECKBOX_CHECKED, CHECKBOX_CANCELLED, CHECKBOX_IMPLIED)

    /** The four checkbox-family (task-line) prefixes, in no particular order. */
    val CHECKBOX_PREFIXES = listOf(CHECKBOX_UNCHECKED, CHECKBOX_CHECKED, CHECKBOX_CANCELLED, CHECKBOX_IMPLIED)

    /**
     * Typed source-prefix trigger → display glyph (each trigger includes its
     * trailing space). Drives the editor's source-prefix conversion. Adding a new
     * typed form (e.g. "[-] "→"⊘ ") is a single entry here rather than another
     * if-branch.
     */
    val SOURCE_PREFIX_TO_GLYPH: List<Pair<String, String>> = listOf(
        ASTERISK_SPACE to BULLET,
        "$BRACKETS_CHECKED " to CHECKBOX_CHECKED,
        "$BRACKETS_EMPTY " to CHECKBOX_UNCHECKED,
    )

    /**
     * Demote a checked/cancelled/implied-complete prefix (or a full line's text) to
     * unchecked — used on Enter-continuation and split so a new or emptied line is
     * never left closed. A no-op on unchecked/bullet/plain strings.
     */
    fun demoteToUnchecked(s: String): String =
        s.replace(CHECKBOX_CHECKED, CHECKBOX_UNCHECKED)
            .replace(CHECKBOX_CANCELLED, CHECKBOX_UNCHECKED)
            .replace(CHECKBOX_IMPLIED, CHECKBOX_UNCHECKED)

    /**
     * Returns the display prefix if the line (after indentation) starts with one, null otherwise.
     */
    fun getPrefix(lineContent: String): String? {
        val trimmed = lineContent.trimStart(TAB[0])
        return LINE_PREFIXES.find { trimmed.startsWith(it) }
    }

    /**
     * Returns true if the line starts with a bullet prefix (after indentation).
     */
    fun hasBullet(lineContent: String): Boolean {
        return lineContent.trimStart(TAB[0]).startsWith(BULLET)
    }

    /**
     * Returns true if the line starts with any checkbox prefix (after indentation).
     */
    fun hasCheckbox(lineContent: String): Boolean {
        val trimmed = lineContent.trimStart(TAB[0])
        return CHECKBOX_PREFIXES.any { trimmed.startsWith(it) }
    }

    /**
     * Returns true if the line starts with any display prefix (bullet or checkbox, after indentation).
     */
    fun hasAnyPrefix(lineContent: String): Boolean {
        return getPrefix(lineContent) != null
    }

    /**
     * Removes the prefix from line content (preserving indentation).
     * Returns the original content if no prefix found.
     */
    fun removePrefix(lineContent: String): String {
        val indentation = lineContent.takeWhile { it == TAB[0] }
        val afterIndent = lineContent.removePrefix(indentation)
        val prefix = LINE_PREFIXES.find { afterIndent.startsWith(it) } ?: return lineContent
        return indentation + afterIndent.removePrefix(prefix)
    }

    /**
     * Adds a prefix to line content (after indentation).
     * If the line already has a prefix, replaces it.
     */
    fun addPrefix(lineContent: String, prefix: String): String {
        val indentation = lineContent.takeWhile { it == TAB[0] }
        val afterIndent = lineContent.removePrefix(indentation)
        val existingPrefix = LINE_PREFIXES.find { afterIndent.startsWith(it) }
        return if (existingPrefix != null) {
            indentation + prefix + afterIndent.removePrefix(existingPrefix)
        } else {
            indentation + prefix + afterIndent
        }
    }
}
