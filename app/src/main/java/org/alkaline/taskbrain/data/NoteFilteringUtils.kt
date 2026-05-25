package org.alkaline.taskbrain.data

import kotlin.math.exp
import kotlin.math.ln

enum class NoteSortMode { RECENT, FREQUENT, CONSISTENT, ALPHABETICAL }

/**
 * Utility functions for filtering and sorting notes.
 *
 * View tracking lives in a separate per-user subcollection (see [NoteStats]); the
 * sort helpers that depend on it accept a `Map<noteId, NoteStats>` and derive all
 * scores from `viewedDays` (one map entry per distinct local date the note was
 * opened) at read time.
 */
object NoteFilteringUtils {

    private const val VIEW_HALF_LIFE_MS = 14L * 24L * 60L * 60L * 1000L
    private const val MS_PER_DAY = 24L * 60L * 60L * 1000L

    fun filterTopLevelNotes(notes: List<NoteBranch>): List<NoteBranch> {
        return notes.filter { note -> note.parentId == null && isLive(note.state) }
    }

    fun sortByUpdatedAtDescending(notes: List<NoteBranch>): List<NoteBranch> {
        return notes.sortedByDescending { it.updatedAt }
    }

    /** Falls back to updatedAt when a note has no recorded view. */
    fun sortByLastAccessedAtDescending(notes: List<NoteBranch>, stats: Map<String, NoteStats>): List<NoteBranch> {
        return notes.sortedByDescending { stats[it.id]?.lastAccessedAt ?: it.updatedAt }
    }

    /** Sum of `exp(-Δt/τ)` over each viewed day. Higher = more recent + frequent. */
    fun sortByDecayedScoreDescending(notes: List<NoteBranch>, stats: Map<String, NoteStats>, nowMs: Long): List<NoteBranch> {
        return sortByPrecomputedScore(notes) { decayedScore(stats[it.id], nowMs) }
    }

    /** daysViewed × ln(1 + daysSinceFirstView). Rewards sustained, long-running access. */
    fun sortByConsistencyDescending(notes: List<NoteBranch>, stats: Map<String, NoteStats>, nowMs: Long): List<NoteBranch> {
        return sortByPrecomputedScore(notes) { consistencyScore(stats[it.id], nowMs) }
    }

    /** Empty first lines sort to the end so named notes lead the list. */
    fun sortByFirstLineAlphabetical(notes: List<NoteBranch>): List<NoteBranch> {
        return notes.sortedWith(
            compareBy<NoteBranch> { it.firstLine().isEmpty() }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.firstLine() }
        )
    }

    private inline fun sortByPrecomputedScore(notes: List<NoteBranch>, score: (NoteBranch) -> Double): List<NoteBranch> {
        return notes
            .map { it to score(it) }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    fun filterAndSortNotes(notes: List<NoteBranch>): List<NoteBranch> {
        return sortByUpdatedAtDescending(filterTopLevelNotes(notes))
    }

    fun filterAndSortNotesByMode(
        notes: List<NoteBranch>,
        stats: Map<String, NoteStats>,
        mode: NoteSortMode,
        nowMs: Long,
    ): List<NoteBranch> {
        val filtered = filterTopLevelNotes(notes)
        return when (mode) {
            NoteSortMode.RECENT -> sortByLastAccessedAtDescending(filtered, stats)
            NoteSortMode.FREQUENT -> sortByDecayedScoreDescending(filtered, stats, nowMs)
            NoteSortMode.CONSISTENT -> sortByConsistencyDescending(filtered, stats, nowMs)
            NoteSortMode.ALPHABETICAL -> sortByFirstLineAlphabetical(filtered)
        }
    }

    fun filterDeletedNotes(notes: List<NoteBranch>): List<NoteBranch> {
        return notes.filter { note ->
            note.parentId == null && note.state == NoteState.DELETED
        }
    }

    fun filterAndSortDeletedNotes(notes: List<NoteBranch>): List<NoteBranch> {
        return sortByUpdatedAtDescending(filterDeletedNotes(notes))
    }

    private fun decayedScore(stats: NoteStats?, nowMs: Long): Double {
        if (stats == null) return 0.0
        var sum = 0.0
        for (day in stats.viewedDays.keys) {
            val dayMs = parseLocalDateMs(day) ?: continue
            val delta = (nowMs - dayMs).coerceAtLeast(0L)
            sum += exp(-delta.toDouble() / VIEW_HALF_LIFE_MS)
        }
        return sum
    }

    private fun consistencyScore(stats: NoteStats?, nowMs: Long): Double {
        if (stats == null) return 0.0
        val days = stats.viewedDays.keys
        if (days.isEmpty()) return 0.0
        // viewedDays uses ISO YYYY-MM-DD; lexicographic min == earliest date.
        val firstMs = parseLocalDateMs(days.min()) ?: return 0.0
        val span = ((nowMs - firstMs).coerceAtLeast(0L) / MS_PER_DAY).toDouble()
        return days.size * ln(1.0 + span)
    }

    private fun parseLocalDateMs(yyyyMmDd: String): Long? = try {
        java.time.LocalDate.parse(yyyyMmDd)
            .atStartOfDay(java.time.ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
    } catch (e: Exception) {
        null
    }
}
