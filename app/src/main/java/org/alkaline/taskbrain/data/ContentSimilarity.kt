package org.alkaline.taskbrain.data

/**
 * Content similarity utilities for matching edited lines to their originals.
 *
 * Used by line matching algorithms (EditorState.updateFromText, CurrentNoteViewModel)
 * to assign branchIds to the line fragment with the highest proportion of original
 * content after a line split.
 */

/**
 * Returns the proportion of [oldContent] that appears in [newContent],
 * measured by longest common subsequence length / old content length.
 * Returns 0.0 early if the strings share no characters.
 */
fun contentOverlapProportion(oldContent: String, newContent: String): Double {
    if (oldContent.isEmpty()) return 0.0
    if (!sharesAnyCharacter(oldContent, newContent)) return 0.0
    return lcsLength(oldContent, newContent).toDouble() / oldContent.length.toDouble()
}

private fun sharesAnyCharacter(a: String, b: String): Boolean {
    val charSet = a.toSet()
    return b.any { it in charSet }
}

/**
 * Computes the length of the longest common subsequence between two strings.
 * Space-optimized to O(min(m, n)).
 */
fun lcsLength(a: String, b: String): Int {
    if (a.isEmpty() || b.isEmpty()) return 0
    val m = a.length
    val n = b.length
    var prev = IntArray(n + 1)
    var curr = IntArray(n + 1)
    for (i in 1..m) {
        for (j in 1..n) {
            curr[j] = if (a[i - 1] == b[j - 1]) prev[j - 1] + 1
            else maxOf(prev[j], curr[j - 1])
        }
        val temp = prev
        prev = curr
        curr = temp
        curr.fill(0)
    }
    return prev[n]
}

/**
 * Matches unmatched new lines to unconsumed old lines by content similarity.
 *
 * For each (old, new) pair, computes the proportion of old content present in the
 * new content (via LCS). Greedily assigns the highest-proportion match first, ensuring
 * that when a line is split, the fragment with more original content keeps the ID.
 *
 * @param oldContents text of old lines
 * @param newContents text of new lines
 * @param oldConsumed which old lines are already matched; updated in place
 * @param newMatched which new lines are already matched (non-null entries); updated in place
 * @param getOldContent extracts the text to compare from old line index
 * @param getNewContent extracts the text to compare from new line index
 */
fun performSimilarityMatching(
    unmatchedNewIndices: Set<Int>,
    unconsumedOldIndices: List<Int>,
    getOldContent: (Int) -> String,
    getNewContent: (Int) -> String,
    onMatch: (oldIdx: Int, newIdx: Int) -> Unit
) {
    data class Match(val oldIdx: Int, val newIdx: Int, val proportion: Double)

    val candidates = mutableListOf<Match>()
    for (oldIdx in unconsumedOldIndices) {
        val oldContent = getOldContent(oldIdx)
        for (newIdx in unmatchedNewIndices) {
            val proportion = contentOverlapProportion(oldContent, getNewContent(newIdx))
            if (proportion > 0.0) {
                candidates.add(Match(oldIdx, newIdx, proportion))
            }
        }
    }
    candidates.sortByDescending { it.proportion }
    val matchedOld = mutableSetOf<Int>()
    val matchedNew = mutableSetOf<Int>()
    for (match in candidates) {
        if (match.oldIdx in matchedOld || match.newIdx in matchedNew) continue
        onMatch(match.oldIdx, match.newIdx)
        matchedOld.add(match.oldIdx)
        matchedNew.add(match.newIdx)
    }
}

/**
 * Determines which half of a split line should keep the branchIds.
 *
 * When [branchIdContentLengths] is available (from a prior merge), each branchId is assigned
 * to the half that contains more of its original content. This correctly distributes
 * branchIds back to their original lines after a merge–split round-trip.
 *
 * When content lengths aren't available (single branchId or loaded from server),
 * all branchIds go to the longer half.
 *
 * @param branchIds the line's branchIds (in text order when from a merge)
 * @param beforeContentLen length of content before the split point (excluding prefix)
 * @param afterContentLen length of content after the split point
 * @param beforeHasContent whether the before half has any content
 * @param afterHasContent whether the after half has any content
 * @param branchIdContentLengths per-branchId content lengths in text order (from merge metadata)
 * @return pair of (beforeBranchIds, afterBranchIds)
 */
fun splitBranchIds(
    branchIds: List<String>,
    beforeContentLen: Int,
    afterContentLen: Int,
    beforeHasContent: Boolean,
    afterHasContent: Boolean,
    branchIdContentLengths: List<Int> = emptyList()
): Pair<List<String>, List<String>> {
    val (before, after) = when {
        // One or no content side — all branchIds go to the side with content
        !beforeHasContent && afterHasContent -> emptyList<String>() to branchIds
        beforeHasContent && !afterHasContent -> branchIds to emptyList()
        // Multiple branchIds with content-length metadata — distribute by overlap
        branchIds.size > 1 && branchIdContentLengths.size == branchIds.size ->
            distributeBranchIdsByOverlap(branchIds, beforeContentLen, branchIdContentLengths)
        // Fallback: all branchIds go to the longer half
        beforeContentLen >= afterContentLen -> branchIds to emptyList()
        else -> emptyList<String>() to branchIds
    }
    // Sentinel origin distinguishes "Enter at line edge created a fresh empty
    // line" (typed) from "true mid-line split where one fragment had no id to
    // inherit" (split). The empty-content half is fresh; the content-bearing
    // half came from a real split.
    return stampSentinelIfNeeded(before, beforeHasContent) to stampSentinelIfNeeded(after, afterHasContent)
}

private fun stampSentinelIfNeeded(ids: List<String>, hasContent: Boolean): List<String> {
    if (ids.isNotEmpty()) return ids
    val origin = if (hasContent) BranchIdSentinel.Origin.SPLIT else BranchIdSentinel.Origin.TYPED
    return listOf(BranchIdSentinel.new(origin))
}

/**
 * Distributes branchIds to before/after halves based on how much of each branchId's
 * original content falls on each side of the split point.
 */
private fun distributeBranchIdsByOverlap(
    branchIds: List<String>,
    splitPos: Int,
    contentLengths: List<Int>
): Pair<List<String>, List<String>> {
    val beforeIds = mutableListOf<String>()
    val afterIds = mutableListOf<String>()
    var offset = 0

    for (i in branchIds.indices) {
        val len = contentLengths[i]
        val end = offset + len
        val overlapBefore = (minOf(end, splitPos) - offset).coerceAtLeast(0)
        val overlapAfter = (end - maxOf(offset, splitPos)).coerceAtLeast(0)

        if (overlapBefore >= overlapAfter) {
            beforeIds.add(branchIds[i])
        } else {
            afterIds.add(branchIds[i])
        }
        offset = end
    }

    return beforeIds to afterIds
}
