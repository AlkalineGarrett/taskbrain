package org.alkaline.taskbrain.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** One violating editor line, as found by `findParentBranchIdViolations`. */
data class StructuralViolation(
    val index: Int,
    val text: String,
    val expected: String?, // what the tab layout implies the parent head should be
    val actual: String?, // the (drifted) parentBranchId
)

/**
 * Which representation the drift was found in.
 * - [POINTER]: the maintained `parentBranchId` disagrees with the tab layout.
 * - [STORED]:  Firestore's `NoteBranch.parentId` disagrees with the tab layout.
 *   This is the only independent check at the six sites where the pointer is
 *   *derived from* tabs and so can never disagree with them.
 * - [SAVE_BOUNDARY]: at save time, the pointer-derived parent (threaded onto
 *   NoteLine as a positional index) disagrees with the tab derivation planSave
 *   reads today. The one surface the per-mutation notifyChange oracle can't see.
 */
enum class MismatchSource { POINTER, STORED, SAVE_BOUNDARY }

data class StructuralMismatchRecord(
    val key: String,
    val source: MismatchSource,
    val noteId: String,
    val firstSeen: Long,
    var lastSeen: Long,
    var occurrences: Int,
    val detail: String,
)

/**
 * Phase 6 real-data diagnostic store. Persists distinct `parentBranchId` drift
 * events (recorded in `EditorState.notifyChange` on debug builds) so they survive
 * app restarts, drives the status-bar counter, and feeds the Admin screen's
 * detail + copy view.
 *
 * Dedup key = noteId + the violation signature, so the same drift on the same
 * note collapses into one record with an occurrence count (rather than one per
 * keystroke); the same drift on a different note is a distinct record. The
 * status-bar counter shows the number of DISTINCT records.
 *
 * Tabs are still authoritative (dual-write), so a recorded drift is a signal that
 * some mutation failed to maintain the pointer — not data loss.
 *
 * Cross-platform mirror: web/src/data/StructuralMismatchStore.ts — keep the
 * record model and clipboard format in sync.
 */
object StructuralMismatchStore {
    private const val TAG = "structural-parent-oracle"
    private const val PREFS_NAME = "structural_mismatches"
    private const val KEY_RECORDS = "records"

    // Bound the store so a pathological, always-drifting build can't grow it
    // without limit; the oldest record is dropped first.
    private const val MAX_RECORDS = 500

    private var prefs: SharedPreferences? = null

    // Observable map: Compose reads `distinctCount` and recomposes on mutation,
    // so there is no separate counter field to keep in sync.
    private val records = mutableStateMapOf<String, StructuralMismatchRecord>()

    /** Reactive distinct-record count; Compose observes the backing map. */
    val distinctCount: Int get() = records.size

    fun attach(context: Context) {
        synchronized(this) {
            if (prefs != null) return
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            load()
        }
    }

    fun record(noteId: String, violations: List<StructuralViolation>, source: MismatchSource) {
        if (violations.isEmpty()) return
        // NOTE: text is deliberately NOT part of the identity -- otherwise typing on
        // a drifting line mints a new record per keystroke. Text stays in `detail`.
        val signature = violations.joinToString(";") { "${it.index}|${it.expected}|${it.actual}" }
        val key = "$source::$noteId::$signature"
        val now = System.currentTimeMillis()
        val existing = records[key]
        if (existing != null) {
            // Already recorded and persisted; bump in memory only. Re-serializing
            // the whole store here would run on every keystroke for as long as the
            // drift lasts -- which is exactly when this code is active.
            existing.occurrences++
            existing.lastSeen = now
            return
        } else {
            if (records.size >= MAX_RECORDS) {
                records.keys.firstOrNull()?.let { records.remove(it) }
            }
            val detail = violations.joinToString("\n") { formatViolation(it, source) }
            records[key] = StructuralMismatchRecord(key, source, noteId, now, now, 1, detail)
            Log.e(
                TAG,
                "$source drift recorded (note ${noteId.ifEmpty { "(unsaved)" }}). Tabs are " +
                    "still authoritative — see Admin > Mismatches:\n$detail",
            )
        }
        save()
    }

    fun getAll(): List<StructuralMismatchRecord> = records.values.sortedByDescending { it.lastSeen }

    fun clear() {
        records.clear()
        save()
    }

    fun formatForClipboard(): String {
        val all = getAll()
        if (all.isEmpty()) return "No structural parent mismatches recorded."
        val sb = StringBuilder()
        sb.append("Structural parent mismatches — ${all.size} distinct (platform: android)\n")
        sb.append("=".repeat(56)).append('\n')
        all.forEachIndexed { i, r ->
            sb.append('\n')
            sb.append(
                "[${i + 1}] ${r.source}  noteId=${r.noteId.ifEmpty { "(unsaved)" }}  x${r.occurrences}  " +
                    "first=${iso(r.firstSeen)}  last=${iso(r.lastSeen)}\n",
            )
            sb.append(r.detail).append('\n')
        }
        return sb.toString()
    }

    private fun formatViolation(v: StructuralViolation, source: MismatchSource): String {
        val lhs = when (source) {
            MismatchSource.STORED -> "Firestore parentId"
            MismatchSource.SAVE_BOUNDARY -> "save-time parentIndex parent"
            MismatchSource.POINTER -> "parentBranchId"
        }
        return "  line ${v.index} \"${v.text}\": $lhs=${v.actual} but tab layout implies ${v.expected}"
    }

    private fun iso(ms: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date(ms))
    }

    private fun load() {
        val p = prefs ?: return
        try {
            val raw = p.getString(KEY_RECORDS, null) ?: return
            val arr = JSONArray(raw)
            records.clear()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val key = o.getString("key")
                records[key] = StructuralMismatchRecord(
                    key = key,
                    source = runCatching {
                        MismatchSource.valueOf(o.optString("source", "POINTER"))
                    }.getOrDefault(MismatchSource.POINTER),
                    noteId = o.optString("noteId", ""),
                    firstSeen = o.optLong("firstSeen"),
                    lastSeen = o.optLong("lastSeen"),
                    occurrences = o.optInt("occurrences", 1),
                    detail = o.optString("detail", ""),
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load mismatch records from prefs; resetting", e)
            records.clear()
        }
    }

    private fun save() {
        val p = prefs ?: return
        try {
            val arr = JSONArray()
            for (r in records.values) {
                arr.put(
                    JSONObject()
                        .put("key", r.key)
                        .put("source", r.source.name)
                        .put("noteId", r.noteId)
                        .put("firstSeen", r.firstSeen)
                        .put("lastSeen", r.lastSeen)
                        .put("occurrences", r.occurrences)
                        .put("detail", r.detail),
                )
            }
            p.edit().putString(KEY_RECORDS, arr.toString()).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist mismatch records", e)
        }
    }
}
