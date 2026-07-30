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
 * One content-drop guard abort: `NoteRepository.planSave` refused a save that
 * would soft-delete more than half of a note's declared children. [summary] is
 * the one-line human description; [detail] is the full
 * `buildContentDropDiagnostics` output captured at the failure site.
 */
data class ContentGuardFailureRecord(
    val id: String,
    val timestamp: Long,
    val noteId: String,
    val summary: String,
    val detail: String,
)

/**
 * Persistent diagnostic store for content-drop guard aborts (debug builds only).
 *
 * The guard runs in every build, but its diagnostics currently go only to
 * logcat, which rotates out before the phone can be connected to a computer.
 * This store keeps each failure in SharedPreferences so it survives app
 * restarts and can be read / copied from Admin > Guard failures an indefinite
 * amount of time later.
 *
 * Unlike [StructuralMismatchStore], failures are NOT deduped: each abort is a
 * distinct, timestamped record (these are rare events worth inspecting
 * individually). The store is bounded to [MAX_RECORDS]; the oldest is dropped
 * first.
 *
 * Cross-platform mirror: web/src/data/ContentGuardFailureStore.ts — keep the
 * record model and clipboard format in sync.
 */
object ContentGuardFailureStore {
    private const val TAG = "content-guard"
    private const val PREFS_NAME = "content_guard_failures"
    private const val KEY_RECORDS = "records"

    // Bound the store so a pathological, always-failing build can't grow it
    // without limit; the oldest record is dropped first.
    private const val MAX_RECORDS = 200

    private var prefs: SharedPreferences? = null

    // Disambiguates records minted within the same millisecond (session-local;
    // the timestamp keeps older ids distinct across restarts).
    private var seq = 0

    // Observable list: Compose reads `count` and recomposes on mutation, so
    // there is no separate counter field to keep in sync.
    private val records = mutableStateListOf<ContentGuardFailureRecord>()

    /** Reactive record count; Compose observes the backing list. */
    val count: Int get() = records.size

    fun attach(context: Context) {
        synchronized(this) {
            if (prefs != null) return
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            load()
        }
    }

    fun record(noteId: String, summary: String, detail: String) {
        val now = System.currentTimeMillis()
        val id = "$now-${seq++}"
        if (records.size >= MAX_RECORDS) records.removeAt(0)
        records.add(ContentGuardFailureRecord(id, now, noteId, summary, detail))
        Log.e(
            TAG,
            "content-drop guard failure recorded (note ${noteId.ifEmpty { "(unsaved)" }}): " +
                "$summary — see Admin > Guard failures",
        )
        save()
    }

    /** Newest first. */
    fun getAll(): List<ContentGuardFailureRecord> = records.reversed()

    fun clear() {
        records.clear()
        save()
    }

    fun formatForClipboard(): String {
        val all = getAll()
        if (all.isEmpty()) return "No content guard failures recorded."
        val sb = StringBuilder()
        sb.append("Content guard failures — ${all.size} recorded (platform: android)\n")
        sb.append("=".repeat(56)).append('\n')
        all.forEachIndexed { i, r ->
            sb.append('\n')
            sb.append("[${i + 1}] ${iso(r.timestamp)}  noteId=${r.noteId.ifEmpty { "(unsaved)" }}\n")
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
                    ContentGuardFailureRecord(
                        id = o.optString("id", ""),
                        timestamp = o.optLong("timestamp"),
                        noteId = o.optString("noteId", ""),
                        summary = o.optString("summary", ""),
                        detail = o.optString("detail", ""),
                    ),
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load content guard failures from prefs; resetting", e)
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
                        .put("summary", r.summary)
                        .put("detail", r.detail),
                )
            }
            p.edit().putString(KEY_RECORDS, arr.toString()).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist content guard failures", e)
        }
    }
}
