package org.alkaline.taskbrain.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import org.json.JSONArray
import org.json.JSONObject

/**
 * Which half of the flip a path belongs to.
 * - [POINTER_OP]: a structural mutation where the pointer is computed from the
 *   pointer chain ± the op's delta, then cross-checked against tabs — the oracle
 *   has genuine teeth here, so coverage of these is load-bearing.
 * - [TAB_OP]: the pointer is assigned *from* the tab derivation, so the oracle
 *   can't fail here; coverage still tells us the path executed at all.
 * - [CHECK]: a drift check (not a mutation). `distinctNotes` is the key metric.
 */
enum class CoverageKind { POINTER_OP, TAB_OP, CHECK, F1_SAVE }

data class CoveragePath(val label: String, val kind: CoverageKind)

data class CoverageRecord(
    val label: String,
    var count: Int,
    val firstSeen: Long,
    var lastSeen: Long,
    val notes: MutableSet<String>, // distinct noteIds seen for this path (capped)
)

/**
 * Phase 6 coverage instrumentation. Counts how many times each `parentBranchId`
 * conversion path and each drift-check actually RUNS, so a real-data soak can
 * show which paths have been exercised — and, more importantly, which are still
 * at zero — before the irreversible reader flip (Increment C).
 *
 * Complements [StructuralMismatchStore]: that store records FAILURES (drift);
 * this one records EXECUTIONS (coverage). A clean mismatch store only proves
 * "no drift was seen"; it does not prove the drifting path ever ran. This store
 * closes that gap by enumerating ALL known paths — the report lists every path
 * in [KNOWN_PATHS], including the ones with count 0, because the zeros are the
 * whole point.
 *
 * Dev/debug only, same enablement gate as the mismatch store
 * (`isStructuralParentOracleLoggingEnabled`). Persisted so counts accumulate
 * across restarts over a multi-day soak.
 *
 * Cross-platform mirror: web/src/data/StructuralCoverageStore.ts — keep
 * [KNOWN_PATHS] and the clipboard format in sync (allowing for the documented
 * per-platform path differences: web has an `agent-rewrite` path that Android
 * does not).
 */
object StructuralCoverageStore {
    private const val TAG = "structural-coverage"
    private const val PREFS_NAME = "structural_coverage"
    private const val KEY_RECORDS = "records"
    private const val KEY_MANUAL = "manual"

    // Cap the distinct-note list per path — for a soak we only need to know the
    // breadth is "many", not retain every id forever.
    private const val MAX_NOTES = 200

    /**
     * Every parentBranchId-maintaining path and check, in report order, grouped
     * by kind. Mirrors web KNOWN_PATHS minus `agent-rewrite` (Android has no
     * `updateFromText` agent-rewrite path).
     */
    val KNOWN_PATHS: List<CoveragePath> = listOf(
        // Genuine cross-check ops (oracle has teeth).
        CoveragePath("indent", CoverageKind.POINTER_OP),
        CoveragePath("unindent", CoverageKind.POINTER_OP),
        CoveragePath("move", CoverageKind.POINTER_OP),
        CoveragePath("recycle", CoverageKind.POINTER_OP),
        CoveragePath("sort-completed", CoverageKind.POINTER_OP),
        CoveragePath("split", CoverageKind.POINTER_OP),
        CoveragePath("merge", CoverageKind.POINTER_OP),
        CoveragePath("surgical-edit", CoverageKind.POINTER_OP),
        // Tab-derived ops (oracle compares tabs against themselves — weaker).
        CoveragePath("load-seed", CoverageKind.TAB_OP),
        CoveragePath("paste", CoverageKind.TAB_OP),
        CoveragePath("undo-restore", CoverageKind.TAB_OP),
        CoveragePath("directive-append", CoverageKind.TAB_OP),
        // Checks.
        CoveragePath("pointer-check", CoverageKind.CHECK),
        CoveragePath("stored-check", CoverageKind.CHECK),
        // F1 flip: save-path shapes exercised on a CANARY write (planSave wrote the
        // parent from the pointer) — the moving parts the per-mutation oracle above
        // never saw. `notes=` is the distinct-canary breadth. See F1_MANUAL_CHECKS.
        CoveragePath("f1-canary-save", CoverageKind.F1_SAVE),
        CoveragePath("f1-nested", CoverageKind.F1_SAVE),
        CoveragePath("f1-new-parent-alloc", CoverageKind.F1_SAVE),
        CoveragePath("f1-concurrent-merge", CoverageKind.F1_SAVE),
        CoveragePath("f1-skip-resave", CoverageKind.F1_SAVE),
        CoveragePath("f1-child-delete", CoverageKind.F1_SAVE),
    )

    /**
     * F1 cases code can't assert — the primary one (reload round-trip) needs a
     * human eye. Printed at the foot of the coverage report as a standing
     * checklist; NOT counted in exercised/total (they'd always read ! and mislead).
     */
    val F1_MANUAL_CHECKS: List<String> = listOf(
        "Reload round-trip: after any canary edit, reopen the note (or view it on " +
            "the other platform) and confirm the tree is identical. THE primary F1 signal.",
        "Cross-parent move: move a line across a parent boundary on a canary -> save " +
            "-> reload -> confirm it reparented correctly.",
        "Copy-reference a NEW (unsaved) parent line, then save its children -> reload " +
            "-> confirm children resolve to the parent's real id (out-of-band remap).",
    )

    private val knownLabels: Set<String> = KNOWN_PATHS.map { it.label }.toSet()

    private var prefs: SharedPreferences? = null

    // Observable map so a Compose counter can recompose on mutation.
    private val records = mutableStateMapOf<String, CoverageRecord>()

    // Observable set of ticked [F1_MANUAL_CHECKS] indices (Admin checkboxes).
    private val manualDone = mutableStateListOf<Int>()

    /** Number of known paths with at least one execution. */
    val exercisedCount: Int get() = KNOWN_PATHS.count { (records[it.label]?.count ?: 0) > 0 }

    /** Canaries (by noteId) that have had at least one canary save recorded. */
    fun exercisedCanaries(): List<String> = records["f1-canary-save"]?.notes?.toList() ?: emptyList()

    fun isManualDone(index: Int): Boolean = manualDone.contains(index)

    fun setManualDone(index: Int, done: Boolean) {
        val changed = if (done) {
            if (!manualDone.contains(index)) { manualDone.add(index); true } else false
        } else {
            manualDone.remove(index)
        }
        if (changed) saveManual()
    }

    fun attach(context: Context) {
        synchronized(this) {
            if (prefs != null) return
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            load()
        }
    }

    /**
     * Record one execution of [label]. [noteId] (when known) feeds the distinct-
     * note breadth for that path. Unknown labels are ignored rather than silently
     * accumulating — a typo shouldn't invent a path that hides a real zero.
     */
    fun record(label: String, noteId: String? = null) {
        if (label !in knownLabels) {
            Log.e(TAG, "unknown path label \"$label\" — not counted")
            return
        }
        val now = System.currentTimeMillis()
        // Persist only on a STRUCTURAL change — a new label, or a new distinct
        // note for a label. `pointer-check` fires on every keystroke; re-writing
        // SharedPreferences each time would add work to the edit path. The
        // in-memory count still bumps live; only the exact persisted count is
        // approximate across restarts, which is fine for a soak — the load-bearing
        // signals (which paths ran, distinct-note breadth) persist exactly.
        // Mirrors StructuralMismatchStore's "bump in memory only" path.
        var structuralChange = false
        val r = records[label]
        if (r == null) {
            val notes = mutableSetOf<String>()
            if (noteId != null && noteId.isNotEmpty()) notes.add(noteId)
            records[label] = CoverageRecord(label, 1, now, now, notes)
            structuralChange = true
        } else {
            r.count++
            r.lastSeen = now
            if (noteId != null && noteId.isNotEmpty() && r.notes.size < MAX_NOTES) {
                structuralChange = r.notes.add(noteId)
            }
        }
        if (structuralChange) save()
    }

    fun clear() {
        records.clear()
        manualDone.clear()
        save()
        saveManual()
    }

    /**
     * Full report over ALL known paths (zeros included — they are the point),
     * grouped by kind, with a marker on unexercised paths.
     */
    fun formatForClipboard(): String {
        val sb = StringBuilder()
        sb.append("Structural coverage — $exercisedCount/${KNOWN_PATHS.size} paths exercised (platform: android)\n")
        sb.append("=".repeat(56)).append('\n')
        var lastKind: CoverageKind? = null
        for (p in KNOWN_PATHS) {
            if (p.kind != lastKind) {
                sb.append('\n').append("[${p.kind.name.lowercase()}]\n")
                lastKind = p.kind
            }
            val r = records[p.label]
            val count = r?.count ?: 0
            val mark = if (count == 0) "! " else "  "
            // Distinct-note breadth matters for checks AND F1 (which canaries hit it).
            val notes = if (p.kind == CoverageKind.CHECK || p.kind == CoverageKind.F1_SAVE) {
                "  notes=${r?.notes?.size ?: 0}"
            } else {
                ""
            }
            val last = if (r != null) "  last=${iso(r.lastSeen)}" else ""
            sb.append("$mark${p.label.padEnd(20)} x$count$notes$last\n")
        }

        // Canary exercise summary: which whitelisted notes have had a canary save.
        val canaries = StructuralWriteWhitelist.list()
        val exercised = exercisedCanaries().toSet()
        sb.append("\n[canaries] ${canaries.count { it in exercised }}/${canaries.size} exercised\n")
        for (c in canaries) sb.append("  ${if (c in exercised) "✓" else "!"} $c\n")

        sb.append("\n[f1-manual] (verify by hand — not counted)\n")
        F1_MANUAL_CHECKS.forEachIndexed { i, c -> sb.append("  [${if (manualDone.contains(i)) "x" else " "}] $c\n") }
        return sb.toString()
    }

    private fun iso(ms: Long): String {
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
        fmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
        return fmt.format(java.util.Date(ms))
    }

    private fun saveManual() {
        val p = prefs ?: return
        try {
            val arr = JSONArray()
            for (i in manualDone) arr.put(i)
            p.edit().putString(KEY_MANUAL, arr.toString()).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist manual checks", e)
        }
    }

    private fun load() {
        val p = prefs ?: return
        runCatching {
            val rawManual = p.getString(KEY_MANUAL, null)
            if (rawManual != null) {
                val arr = JSONArray(rawManual)
                manualDone.clear()
                for (i in 0 until arr.length()) manualDone.add(arr.getInt(i))
            }
        }
        try {
            val raw = p.getString(KEY_RECORDS, null) ?: return
            val arr = JSONArray(raw)
            records.clear()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val label = o.getString("label")
                val notes = mutableSetOf<String>()
                val notesArr = o.optJSONArray("notes")
                if (notesArr != null) for (j in 0 until notesArr.length()) notes.add(notesArr.getString(j))
                records[label] = CoverageRecord(
                    label = label,
                    count = o.optInt("count", 0),
                    firstSeen = o.optLong("firstSeen"),
                    lastSeen = o.optLong("lastSeen"),
                    notes = notes,
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load coverage records from prefs; resetting", e)
            records.clear()
        }
    }

    private fun save() {
        val p = prefs ?: return
        try {
            val arr = JSONArray()
            for (r in records.values) {
                val notesArr = JSONArray()
                for (n in r.notes) notesArr.put(n)
                arr.put(
                    JSONObject()
                        .put("label", r.label)
                        .put("count", r.count)
                        .put("firstSeen", r.firstSeen)
                        .put("lastSeen", r.lastSeen)
                        .put("notes", notesArr),
                )
            }
            p.edit().putString(KEY_RECORDS, arr.toString()).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist coverage records", e)
        }
    }
}
