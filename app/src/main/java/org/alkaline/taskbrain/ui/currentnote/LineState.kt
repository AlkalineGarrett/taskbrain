package org.alkaline.taskbrain.ui.currentnote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.alkaline.taskbrain.data.LinePrefixes
import java.util.UUID

/**
 * Represents the state of a single line in the editor.
 * Handles prefix extraction, cursor position, and line operations.
 */
class LineState(
    text: String,
    cursorPosition: Int = text.length,
    branchIds: List<String> = emptyList(),
) {
    var text by mutableStateOf(text)
        private set
    var cursorPosition by mutableIntStateOf(cursorPosition.coerceIn(0, text.length))
        private set

    /** NoteBranch IDs associated with this line (first = primary, rest = from merges). */
    var branchIds: List<String> = branchIds
        internal set

    /**
     * Structural parent pointer : the branchId of this line's immediate
     * hierarchical parent, or null for a top-level line (direct child of the note
     * root). Source of truth for outline depth — replaces leading tabs in [text].
     * Render computes depth by walking this chain; save reads it directly.
     *
     * Observable ([mutableStateOf]) because reparenting changes the rendered
     * indent and must trigger recomposition — following [branchIds]'s plain-var
     * declaration here would be a silent no-repaint bug.
     */
    var parentBranchId: String? by mutableStateOf(null)
        internal set

    /**
     * Content lengths per branchId, in text order (not branchId order).
     * When lines merge, records how many content characters each branchId contributed.
     * Used by splitBranchIds to distribute branchIds to the correct halves when a line is re-split.
     * Empty when not applicable (single branchId, loaded from server, etc.).
     */
    var branchIdContentLengths: List<Int> = emptyList()
        internal set

    /**
     * IME composing range within content (post-prefix). Non-null while
     * the IME is actively composing text on this line (autocorrect /
     * autocomplete underlining). Cleared on commit / structural mutation.
     *
     * Lives on [LineState] rather than in a parallel IME-side buffer so
     * that there is exactly one source of truth for the line's state.
     */
    var composingRange: IntRange? by mutableStateOf<IntRange?>(null)
        internal set

    /**
     * True when this line's trailing space was inserted by the IME as part of an
     * autocomplete / autocorrect / suggestion chunk (a multi-char `commitText`
     * ending in a space) rather than typed by the user. Such a space is provisional
     * junk: it is trimmed when the user commits the line via Enter or an explicit
     * Save, and cleared the moment the user makes any further edit to the line. Not
     * persisted — purely transient editor state. See `LineImeState`.
     */
    var autoInsertedTrailingSpace: Boolean = false
        internal set

    /** Stable temporary ID for directive key generation before a Firestore branchId is assigned. */
    val tempId: String = UUID.randomUUID().toString()

    /** The effective ID for directive keys: branchId if available, otherwise tempId. */
    val effectiveId: String get() = branchIds.firstOrNull() ?: tempId

    /** The prefix portion (tabs + bullet/checkbox) */
    val prefix: String get() = extractPrefix(text)

    /** The content portion (after the prefix) */
    val content: String get() {
        val p = prefix
        return if (p.length < text.length) text.substring(p.length) else ""
    }

    /** Cursor position relative to content (for the TextField) */
    val contentCursorPosition: Int get() = (cursorPosition - prefix.length).coerceIn(0, content.length)

    /**
     * Updates the content portion of the line, keeping the prefix.
     */
    fun updateContent(newContent: String, newContentCursor: Int) {
        updateFull(prefix + newContent, prefix.length + newContentCursor.coerceIn(0, newContent.length))
    }

    /** Sets cursor position without modifying text or branchIdContentLengths. */
    fun moveCursor(pos: Int) {
        cursorPosition = pos.coerceIn(0, text.length)
    }

    /**
     * Updates the full line text and cursor position. Merge history ([branchIdContentLengths])
     * describes the current text, so it is dropped only when the text changes: cursor-only calls
     * keep it, otherwise a cursor move followed by a split gives the absorbed line a fresh id.
     */
    fun updateFull(newText: String, newCursor: Int) {
        if (newText != text) branchIdContentLengths = emptyList()
        text = newText
        cursorPosition = newCursor.coerceIn(0, newText.length)
    }

    /**
     * Toggles bullet prefix on the line.
     */
    fun toggleBullet() {
        val tabCount = text.takeWhile { it == '\t' }.length
        val tabs = text.substring(0, tabCount)
        val afterTabs = text.substring(tabCount)

        val (newAfterTabs, cursorDelta) = when {
            afterTabs.startsWith(LinePrefixes.BULLET) -> {
                afterTabs.substring(LinePrefixes.BULLET.length) to -LinePrefixes.BULLET.length
            }
            afterTabs.startsWith(LinePrefixes.CHECKBOX_UNCHECKED) -> {
                LinePrefixes.BULLET + afterTabs.substring(LinePrefixes.CHECKBOX_UNCHECKED.length) to
                    (LinePrefixes.BULLET.length - LinePrefixes.CHECKBOX_UNCHECKED.length)
            }
            afterTabs.startsWith(LinePrefixes.CHECKBOX_CHECKED) -> {
                LinePrefixes.BULLET + afterTabs.substring(LinePrefixes.CHECKBOX_CHECKED.length) to
                    (LinePrefixes.BULLET.length - LinePrefixes.CHECKBOX_CHECKED.length)
            }
            afterTabs.startsWith(LinePrefixes.CHECKBOX_CANCELLED) -> {
                LinePrefixes.BULLET + afterTabs.substring(LinePrefixes.CHECKBOX_CANCELLED.length) to
                    (LinePrefixes.BULLET.length - LinePrefixes.CHECKBOX_CANCELLED.length)
            }
            afterTabs.startsWith(LinePrefixes.CHECKBOX_IMPLIED) -> {
                LinePrefixes.BULLET + afterTabs.substring(LinePrefixes.CHECKBOX_IMPLIED.length) to
                    (LinePrefixes.BULLET.length - LinePrefixes.CHECKBOX_IMPLIED.length)
            }
            else -> {
                LinePrefixes.BULLET + afterTabs to LinePrefixes.BULLET.length
            }
        }

        text = tabs + newAfterTabs
        cursorPosition = (cursorPosition + cursorDelta).coerceIn(0, text.length)
    }

    /**
     * Toggles checkbox prefix on the line.
     * Cycles: nothing → unchecked → checked → removed
     */
    fun toggleCheckbox() {
        val tabCount = text.takeWhile { it == '\t' }.length
        val tabs = text.substring(0, tabCount)
        val afterTabs = text.substring(tabCount)

        val (newAfterTabs, cursorDelta) = when {
            afterTabs.startsWith(LinePrefixes.CHECKBOX_UNCHECKED) -> {
                LinePrefixes.CHECKBOX_CHECKED + afterTabs.substring(LinePrefixes.CHECKBOX_UNCHECKED.length) to 0
            }
            afterTabs.startsWith(LinePrefixes.CHECKBOX_CHECKED) -> {
                afterTabs.substring(LinePrefixes.CHECKBOX_CHECKED.length) to -LinePrefixes.CHECKBOX_CHECKED.length
            }
            afterTabs.startsWith(LinePrefixes.CHECKBOX_CANCELLED) -> {
                // A cancelled task is a checkbox-family state; the checkbox button
                // reactivates it to unchecked (matches tap-on-cancelled) rather than
                // prepending a second prefix.
                LinePrefixes.CHECKBOX_UNCHECKED + afterTabs.substring(LinePrefixes.CHECKBOX_CANCELLED.length) to
                    (LinePrefixes.CHECKBOX_UNCHECKED.length - LinePrefixes.CHECKBOX_CANCELLED.length)
            }
            afterTabs.startsWith(LinePrefixes.CHECKBOX_IMPLIED) -> {
                // Implied-complete behaves like cancelled here: reactivate to unchecked.
                LinePrefixes.CHECKBOX_UNCHECKED + afterTabs.substring(LinePrefixes.CHECKBOX_IMPLIED.length) to
                    (LinePrefixes.CHECKBOX_UNCHECKED.length - LinePrefixes.CHECKBOX_IMPLIED.length)
            }
            afterTabs.startsWith(LinePrefixes.BULLET) -> {
                LinePrefixes.CHECKBOX_UNCHECKED + afterTabs.substring(LinePrefixes.BULLET.length) to
                    (LinePrefixes.CHECKBOX_UNCHECKED.length - LinePrefixes.BULLET.length)
            }
            else -> {
                LinePrefixes.CHECKBOX_UNCHECKED + afterTabs to LinePrefixes.CHECKBOX_UNCHECKED.length
            }
        }

        text = tabs + newAfterTabs
        cursorPosition = (cursorPosition + cursorDelta).coerceIn(0, text.length)
    }

    /**
     * Toggles checkbox between checked and unchecked states only.
     * Does not remove the checkbox. Only works if line already has a checkbox.
     */
    fun toggleCheckboxState() {
        val tabCount = text.takeWhile { it == '\t' }.length
        val tabs = text.substring(0, tabCount)
        val afterTabs = text.substring(tabCount)

        val newAfterTabs = when {
            afterTabs.startsWith(LinePrefixes.CHECKBOX_UNCHECKED) -> {
                LinePrefixes.CHECKBOX_CHECKED + afterTabs.substring(LinePrefixes.CHECKBOX_UNCHECKED.length)
            }
            afterTabs.startsWith(LinePrefixes.CHECKBOX_CHECKED) -> {
                LinePrefixes.CHECKBOX_UNCHECKED + afterTabs.substring(LinePrefixes.CHECKBOX_CHECKED.length)
            }
            // Tapping a cancelled or implied-complete task reactivates it to unchecked (D3).
            afterTabs.startsWith(LinePrefixes.CHECKBOX_CANCELLED) -> {
                LinePrefixes.CHECKBOX_UNCHECKED + afterTabs.substring(LinePrefixes.CHECKBOX_CANCELLED.length)
            }
            afterTabs.startsWith(LinePrefixes.CHECKBOX_IMPLIED) -> {
                LinePrefixes.CHECKBOX_UNCHECKED + afterTabs.substring(LinePrefixes.CHECKBOX_IMPLIED.length)
            }
            else -> return // Not a checkbox, do nothing
        }

        text = tabs + newAfterTabs
        // Cursor position doesn't change since checkbox length is the same
    }

    /**
     * Replaces this line's checkbox-family prefix with [target] (one of the
     * `CHECKBOX_*` prefixes). No-op if the line is not a task line. Cursor is
     * unchanged because all checkbox prefixes are the same length.
     */
    private fun setCheckboxPrefix(target: String) {
        val tabCount = text.takeWhile { it == '\t' }.length
        val tabs = text.substring(0, tabCount)
        val afterTabs = text.substring(tabCount)
        val existing = LinePrefixes.CHECKBOX_PREFIXES.firstOrNull { afterTabs.startsWith(it) } ?: return
        text = tabs + target + afterTabs.substring(existing.length)
    }

    /** Forces this task line to checked or unchecked, overriding a cancelled state. */
    fun setCheckedState(checked: Boolean) =
        setCheckboxPrefix(if (checked) LinePrefixes.CHECKBOX_CHECKED else LinePrefixes.CHECKBOX_UNCHECKED)

    /** Marks this task line cancelled. No-op on non-task lines. */
    fun setCancelled() = setCheckboxPrefix(LinePrefixes.CHECKBOX_CANCELLED)

    /** Marks this task line implied-complete (`▣`) — the parent-clear cascade. No-op on non-task lines. */
    fun setImplied() = setCheckboxPrefix(LinePrefixes.CHECKBOX_IMPLIED)

    companion object {
        /**
         * Extracts the prefix (leading tabs + bullet/checkbox) from a line.
         */
        fun extractPrefix(line: String): String {
            var position = 0

            while (position < line.length && line[position] == '\t') {
                position++
            }

            val afterTabs = if (position < line.length) line.substring(position) else ""
            // Derive from the single prefix list so every display prefix (bullet,
            // and all checkbox states including cancelled) is recognized — no
            // per-state hardcoding.
            val matched = LinePrefixes.LINE_PREFIXES.firstOrNull { afterTabs.startsWith(it) }
            val prefixEnd = if (matched != null) position + matched.length else position

            return if (prefixEnd > 0) line.substring(0, prefixEnd) else ""
        }
    }
}
