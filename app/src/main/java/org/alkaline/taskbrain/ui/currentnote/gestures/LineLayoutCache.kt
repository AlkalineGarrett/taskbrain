package org.alkaline.taskbrain.ui.currentnote.gestures

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextLayoutResult
import org.alkaline.taskbrain.ui.currentnote.EditorState
import org.alkaline.taskbrain.ui.currentnote.LineState

/**
 * Measured layout for a single line, used for hit-testing / handle / cursor
 * positioning. Stored in [LineLayoutCache] keyed by line identity — it carries
 * NO line index (position is supplied by the reader from the current line order).
 */
internal data class LineLayoutInfo(
    val yOffset: Float,
    val height: Float,
    val textLayoutResult: TextLayoutResult?,
    val prefixWidthPx: Float = 0f,
)

internal val EMPTY_LINE_LAYOUT = LineLayoutInfo(0f, 0f, null)

/**
 * Per-line layout store keyed by `LineState.effectiveId` (not array position).
 *
 * Why identity: a line's measured layout must follow the line across a reorder. Keyed by id, each line's
 * entry stays with it; [ordered] rebuilds a positional view in the *current* line order, so `ordered[i]` is
 * always the line now at position `i`, read by its own id.
 */
internal class LineLayoutCache {
    private val byId = mutableStateMapOf<String, LineLayoutInfo>()

    fun get(id: String): LineLayoutInfo? = byId[id]

    /** Read-modify-write the entry for [id], creating a zero layout if absent. */
    fun update(id: String, transform: (LineLayoutInfo) -> LineLayoutInfo) {
        byId[id] = transform(byId[id] ?: EMPTY_LINE_LAYOUT)
    }

    /**
     * Drop entries whose line no longer exists. Mirrors the `focusRequestersById`
     * prune in `HangingIndentEditor`; removed or replaced row identities release
     * their stale measurements.
     */
    fun retainOnly(ids: Collection<String>) {
        if (byId.isEmpty()) return
        byId.keys.retainAll(ids.toHashSet())
    }

    /**
     * Positional view aligned to [lines] order: entry `i` is `lines[i]`'s layout,
     * fetched by its `effectiveId` (a zero layout when not yet measured). This is
     * the bridge that lets the positional consumers (handles, gutter, hit-testing)
     * stay index-based while storage is identity-based.
     */
    fun ordered(lines: List<LineState>): List<LineLayoutInfo> =
        lines.map { byId[it.effectiveId] ?: EMPTY_LINE_LAYOUT }
}

/**
 * Remembers a [LineLayoutCache] and prunes entries for lines that no longer
 * exist each composition (mirrors the `focusRequestersById` prune) so the map
 * doesn't grow across a long edit session. Replaced row identities are
 * measured again under their current keys. Shared by the main editor (`HangingIndentEditor`) and the inline
 * editor (`InlineNoteEditor`).
 */
@Composable
internal fun rememberLineLayoutCache(state: EditorState): LineLayoutCache {
    val cache = remember { LineLayoutCache() }
    cache.retainOnly(state.lines.map { it.effectiveId })
    return cache
}
