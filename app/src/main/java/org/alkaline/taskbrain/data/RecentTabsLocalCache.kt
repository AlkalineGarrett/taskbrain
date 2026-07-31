package org.alkaline.taskbrain.data

import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * On-disk mirror of the recent-tabs bar, so the tab row paints on cold start
 * without waiting for Firestore.
 *
 * The bar is fed by a Firestore snapshot listener on `users/{uid}/openTabs`
 * (see [RecentTabsRepository]); on cold start that listener's first delivery is
 * queued behind NoteStore's whole-collection hydrate on the SDK's single worker,
 * so the tabs — and the current tab's real title — appear ~1.4s late (the bar
 * shows only a placeholder "New Note" until then). This cache holds the last
 * known tab list (id + display text, in order) so the repository can seed the
 * bar immediately; the listener then reconciles to Firestore truth.
 *
 * Only [noteId] and [displayText] are stored — order is the list order, and the
 * bar doesn't render `lastAccessedAt`. One JSON file per user under
 * `<filesDir>/recent_tabs/<uid>.json`. Synchronous file IO — call off the main
 * thread. See `docs/cold-start-snapshots.md`.
 */
object RecentTabsLocalCache {
    private const val TAG = "RecentTabsLocalCache"
    private const val DIR = "recent_tabs"

    private var baseDir: File? = null

    fun attach(context: Context) {
        baseDir = File(context.filesDir, DIR)
    }

    @VisibleForTesting
    fun attachForTest(dir: File) {
        baseDir = dir
    }

    @VisibleForTesting
    fun detachForTest() {
        baseDir = null
    }

    private fun fileFor(userId: String): File? {
        val base = baseDir ?: return null
        if (userId.isBlank()) return null
        return File(base, "${sanitizeForFilename(userId)}.json")
    }

    fun save(userId: String, tabs: List<RecentTab>) {
        val file = fileFor(userId) ?: return
        try {
            file.parentFile?.mkdirs()
            val arr = JSONArray()
            tabs.forEach { tab ->
                arr.put(JSONObject().apply {
                    put("noteId", tab.noteId)
                    put("displayText", tab.displayText)
                })
            }
            file.writeText(arr.toString())
        } catch (e: Exception) {
            Log.w(TAG, "save failed: ${e.message}")
        }
    }

    fun load(userId: String): List<RecentTab> {
        val file = fileFor(userId) ?: return emptyList()
        if (!file.exists()) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                RecentTab(o.getString("noteId"), o.optString("displayText", ""), null)
            }
        } catch (e: Exception) {
            Log.w(TAG, "load failed: ${e.message} — dropping corrupt cache")
            file.delete()
            emptyList()
        }
    }

    /** Drop the cached tab list for a user (logout). */
    fun clearUser(userId: String) {
        fileFor(userId)?.delete()
    }
}
