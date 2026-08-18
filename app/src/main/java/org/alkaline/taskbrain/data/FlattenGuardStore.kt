package org.alkaline.taskbrain.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * One flatten-guard occurrence: a save / live editor op / load that would collapse a
 * nested note to the top level (see [FlattenGuard]). [summary] is the one-line human
 * description; [detail] is the full [FlattenDetection.detail] captured at the site.
 */
data class FlattenGuardRecord(
    val id: String,
    val timestamp: Long,   // first seen
    val noteId: String,
    val context: String,   // FlattenContext.name (of the first detection in this cluster)
    val summary: String,
    val detail: String,
    var occurrences: Int = 1,
    var lastSeen: Long = timestamp,
)

/**
 * Persistent diagnostic store for flatten-guard occurrences. Successor to the deleted
 * `ContentGuardFailureStore`; unlike that (debug-only diagnostics) this is a LIVE
 * user-facing guard, so it records in all builds and drives a status-bar counter +
 * user dialog.
 *
 * Detections for the same note within [DEDUP_WINDOW_MS] collapse into one record with
 * an occurrence count (one user action fires the guard several times — live op, then
 * save + echo). Bounded to [MAX_RECORDS]; oldest dropped first. SharedPreferences-
 * backed so records survive restarts and can be copied from the Admin screen later.
 *
 * Cross-platform mirror: web/src/data/FlattenGuardStore.ts — keep the record model
 * and clipboard format in sync.
 */
object FlattenGuardStore {
    private const val TAG = "flatten-guard"
    private const val PREFS_NAME = "flatten_guard_failures"
    private const val KEY_RECORDS = "records"
    private const val MAX_RECORDS = 200

    // One user action (an unindent, then its save + echo) fires the guard several
    // times for the same note within a moment. Collapse detections for the same note
    // seen within this window into one record + an occurrence count, so the counter
    // reflects distinct trigger-events, not internal re-fires.
    private const val DEDUP_WINDOW_MS = 5000L

    private var prefs: SharedPreferences? = null
    private var seq = 0

    // Observable list: Compose reads `count` and recomposes on mutation.
    private val records = mutableStateListOf<FlattenGuardRecord>()

    /** Reactive record count; Compose observes the backing list. */
    val count: Int get() = records.size

    fun attach(context: Context) {
        synchronized(this) {
            if (prefs != null) return
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            load()
        }
    }

    /** Record a detected flatten. Safe to call from any thread/site. */
    fun record(detection: FlattenDetection) {
        record(detection.noteId, detection.context.name, detection.summary, detection.detail)
    }

    fun record(noteId: String, context: String, summary: String, detail: String) {
        val now = System.currentTimeMillis()
        // Same-trigger dedup: a recent record for the same note bumps its occurrence
        // count instead of adding a duplicate (see DEDUP_WINDOW_MS).
        val recent = records.lastOrNull { it.noteId == noteId && now - it.lastSeen <= DEDUP_WINDOW_MS }
        if (recent != null) {
            recent.occurrences++
            recent.lastSeen = now
            save()
            return
        }
        val id = "$now-${seq++}"
        if (records.size >= MAX_RECORDS) records.removeAt(0)
        records.add(FlattenGuardRecord(id, now, noteId, context, summary, detail))
        Log.e(
            TAG,
            "flatten guard fired (note ${noteId.ifEmpty { "(unsaved)" }}, $context): " +
                "$summary — see Admin > Flatten failures",
        )
        save()
    }

    /** Newest first. */
    fun getAll(): List<FlattenGuardRecord> = records.reversed()

    fun clear() {
        records.clear()
        save()
    }

    fun formatForClipboard(): String {
        val all = getAll()
        if (all.isEmpty()) return "No flatten guard failures recorded."
        val sb = StringBuilder()
        sb.append("Flatten guard failures — ${all.size} recorded (platform: android)\n")
        sb.append("=".repeat(56)).append('\n')
        all.forEachIndexed { i, r ->
            sb.append('\n')
            val occ = if (r.occurrences > 1) "  x${r.occurrences} (last ${iso(r.lastSeen)})" else ""
            sb.append("[${i + 1}] ${iso(r.timestamp)}  [${r.context}]  noteId=${r.noteId.ifEmpty { "(unsaved)" }}$occ\n")
            sb.append(r.summary).append('\n')
            sb.append(r.detail).append('\n')
        }
        return sb.toString()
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
                records.add(
                    FlattenGuardRecord(
                        id = o.optString("id", ""),
                        timestamp = o.optLong("timestamp"),
                        noteId = o.optString("noteId", ""),
                        context = o.optString("context", ""),
                        summary = o.optString("summary", ""),
                        detail = o.optString("detail", ""),
                        occurrences = o.optInt("occurrences", 1),
                        lastSeen = o.optLong("lastSeen", o.optLong("timestamp")),
                    ),
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load flatten guard failures from prefs; resetting", e)
            records.clear()
        }
    }

    private fun save() {
        val p = prefs ?: return
        try {
            val arr = JSONArray()
            for (r in records) {
                arr.put(
                    JSONObject()
                        .put("id", r.id)
                        .put("timestamp", r.timestamp)
                        .put("noteId", r.noteId)
                        .put("context", r.context)
                        .put("summary", r.summary)
                        .put("detail", r.detail)
                        .put("occurrences", r.occurrences)
                        .put("lastSeen", r.lastSeen),
                )
            }
            p.edit().putString(KEY_RECORDS, arr.toString()).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist flatten guard failures", e)
        }
    }
}
