package org.alkaline.taskbrain.data

import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import org.alkaline.taskbrain.dsl.directives.DirectiveResult
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Everything needed to repaint a note's editor view from disk on cold start,
 * without touching Firestore:
 * - [lines]: the main note's per-line content + branchIds (identity-safe — the
 * same shape the editor loads, never synthesized from text).
 * - [directiveResults]: the computed directive output keyed by directive hash,
 * including the `{view...}` result (a serialized `ViewVal` carrying each
 * embedded note's rendered content). This is what lets the embedded view
 * paint before the full note store has hydrated.
 * - [containedNoteIds]: ids of every note the view embeds, so a delta pull can
 * mark this snapshot dirty when one of them changes remotely.
 * - [displaySettings]: the note context's band-collapse settings, by device ([DisplaySettingsStore]).
 * - [occurrences]: the newest history entry of each recurring line ([LineHistoryRepository]), which
 * the completed-occurrence rows render.
 *
 * Anything the first paint reads from Firestore belongs here: without it the cold-start paint differs
 * from the hydrated one (bands expanded, occurrence rows missing) until the hydrate frees Firestore's
 * worker — seconds on a slow phone. See docs/cold-start-snapshots.md.
 *
 * A snapshot is a NON-AUTHORITATIVE bootstrap cache. The background hydrate is always the authority and
 * always reconciles: a snapshot only has to be good enough for the first paint, and is corrected within the
 * same ~1.4s hydrate the app already pays.
 */
data class NoteSnapshot(
    val noteId: String,
    val isDeleted: Boolean,
    val showCompleted: Boolean,
    val lines: List<NoteLine>,
    val containedNoteIds: List<String>,
    val directiveResults: Map<String, DirectiveResult>,
    val dirty: Boolean = false,
    val displaySettings: Map<String, DisplaySettings> = emptyMap(),
    val occurrences: List<LineHistoryEntry> = emptyList(),
)

/**
 * Cold-start occurrence history served from a [NoteSnapshot], by note id, until the live read
 * replaces it (rememberTaskAttentionDisplay). Non-authoritative, like the rest of the snapshot.
 */
object SnapshotOccurrences : SessionScoped {
    init { SignedInSession.register(this) }
    override fun endSession() = byNote.clear()
    private val byNote = java.util.concurrent.ConcurrentHashMap<String, Map<String, LineHistoryEntry>>()
    fun prime(noteId: String, entries: List<LineHistoryEntry>) { byNote[noteId] = entries.associateBy { it.branchId } }
    fun get(noteId: String): Map<String, LineHistoryEntry> = byNote[noteId].orEmpty()
}

/**
 * On-disk, per-user cache of [NoteSnapshot]s — one JSON file per note under
 * `<filesDir>/note_snapshots/<userId>/<noteId>.json`.
 *
 * The point is to decouple first paint from Firestore's cold-start hydrate.
 * NoteStore eagerly reads the entire notes collection out of the SDK's SQLite
 * cache at launch (~1.4s for a large account, growing with note count), and it
 * monopolizes Firestore's single worker thread while it does — so no Firestore
 * read (even a keyed one) can beat it. Reading a snapshot is plain local file
 * IO on no shared worker, so it paints in tens of ms. See the cold-start
 * investigation in `docs/` and [DeltaPullEngine.hydrateFromCache].
 *
 * Bounded to [MAX_SNAPSHOTS_PER_USER] (> the open-tab cap so every open tab
 * keeps a snapshot); the least-recently-written file is evicted first.
 *
 * All methods do synchronous file IO — call them off the main thread.
 */
object NoteSnapshotStore {
    private const val TAG = "NoteSnapshotStore"
    private const val DIR = "note_snapshots"

    /** Open tabs cap at [RecentTabsRepository.MAX_STORED] (10); keep headroom so
     *  every open tab retains a snapshot even after a few recently-closed ones. */
    private const val MAX_SNAPSHOTS_PER_USER = 16

    private var baseDir: File? = null

    fun attach(context: Context) {
        baseDir = File(context.filesDir, DIR)
    }

    /** Test seam: point the store at a temp directory without a Context. */
    @VisibleForTesting
    fun attachForTest(dir: File) {
        baseDir = dir
    }

    @VisibleForTesting
    fun detachForTest() {
        baseDir = null
    }

    private fun userDir(userId: String): File? {
        val base = baseDir ?: return null
        if (userId.isBlank()) return null
        return File(base, sanitizeForFilename(userId))
    }

    private fun fileFor(userId: String, noteId: String): File? {
        if (noteId.isBlank()) return null
        return userDir(userId)?.let { File(it, "${sanitizeForFilename(noteId)}.json") }
    }


    fun write(userId: String, snapshot: NoteSnapshot) {
        val file = fileFor(userId, snapshot.noteId) ?: return
        try {
            file.parentFile?.mkdirs()
            file.writeText(serialize(snapshot).toString())
            evictIfNeeded(userId)
        } catch (e: Exception) {
            Log.w(TAG, "write failed for ${snapshot.noteId}: ${e.message}")
        }
    }

    /**
     * Rewrite an existing snapshot's sections (no-op when the note has none). For sections that change
     * without a note save — collapse settings, occurrence history — so the next cold start sees them.
     */
    fun patch(userId: String, noteId: String, transform: (NoteSnapshot) -> NoteSnapshot) {
        val file = fileFor(userId, noteId) ?: return
        if (!file.exists()) return
        try {
            val current = deserialize(JSONObject(file.readText()))
            val next = transform(current)
            if (next != current) file.writeText(serialize(next).toString())
        } catch (e: Exception) {
            Log.w(TAG, "patch failed for $noteId: ${e.message}")
        }
    }

    fun read(userId: String, noteId: String): NoteSnapshot? {
        val file = fileFor(userId, noteId) ?: return null
        if (!file.exists()) return null
        return try {
            deserialize(JSONObject(file.readText()))
        } catch (e: Exception) {
            Log.w(TAG, "read failed for $noteId: ${e.message} — dropping corrupt snapshot")
            file.delete()
            null
        }
    }

    /** Mark any snapshot dirty whose main note, or an embedded note, is in
     *  [changedNoteIds] — a remote change means first paint should distrust it.
     *  Reads each of the (≤ [MAX_SNAPSHOTS_PER_USER]) files once, checking the
     *  whole set in a single pass. [exceptNoteId]: the open note, whose snapshot its ViewModel rewrites
     *  instead (marking it dirty would make our own save's echo distrust it). */
    fun invalidateContaining(userId: String, changedNoteIds: Set<String>, exceptNoteId: String? = null) {
        if (changedNoteIds.isEmpty()) return
        val dir = userDir(userId) ?: return
        val files = dir.listFiles() ?: return
        for (file in files) {
            try {
                val snap = deserialize(JSONObject(file.readText()))
                if (snap.dirty || snap.noteId == exceptNoteId) continue
                if (snap.noteId in changedNoteIds ||
                    snap.containedNoteIds.any { it in changedNoteIds }
                ) {
                    file.writeText(serialize(snap.copy(dirty = true)).toString())
                }
            } catch (e: Exception) {
                file.delete()
            }
        }
    }

    /** Drop everything for a user (logout). */
    fun clearUser(userId: String) {
        userDir(userId)?.deleteRecursively()
    }

    private fun evictIfNeeded(userId: String) {
        val dir = userDir(userId) ?: return
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        if (files.size <= MAX_SNAPSHOTS_PER_USER) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_SNAPSHOTS_PER_USER)
            .forEach { it.delete() }
    }

    // region serialization

    private fun serialize(s: NoteSnapshot): JSONObject = JSONObject().apply {
        put("noteId", s.noteId)
        put("isDeleted", s.isDeleted)
        put("showCompleted", s.showCompleted)
        put("dirty", s.dirty)
        put("lines", JSONArray().apply {
            s.lines.forEach { line ->
                put(JSONObject().apply {
                    put("content", line.content)
                    put("branchId", line.branchId)
                    // (the flip): persist structural depth so the cold-start
                    // bootstrap paints correct indentation before the hydrate — the
                    // editor derives depth from parentBranchId, not the (stripped) tabs.
                    put("parentBranchId", line.parentBranchId ?: JSONObject.NULL)
                })
            }
        })
        put("containedNoteIds", JSONArray(s.containedNoteIds))
        put("results", JSONObject().apply {
            s.directiveResults.forEach { (hash, result) ->
                put(hash, JSONObject().apply {
                    put("result", result.result?.let { mapToJson(it) } ?: JSONObject.NULL)
                    put("error", result.error ?: JSONObject.NULL)
                    put("collapsed", result.collapsed)
                })
            }
        })
        put("displaySettings", JSONObject().apply {
            s.displaySettings.forEach { (device, slice) -> put(device, valueToJson(slice)) }
        })
        put("occurrences", JSONArray().apply {
            s.occurrences.forEach { e ->
                put(JSONObject().apply {
                    put("branchId", e.branchId)
                    put("anchorMs", e.anchorMs)
                    put("glyph", e.glyph ?: JSONObject.NULL)
                    put("due", e.due ?: JSONObject.NULL)
                    put("resolvedAt", e.resolvedAt ?: JSONObject.NULL)
                })
            }
        })
    }

    private fun deserialize(obj: JSONObject): NoteSnapshot {
        val linesArr = obj.getJSONArray("lines")
        val lines = (0 until linesArr.length()).map { i ->
            val l = linesArr.getJSONObject(i)
            NoteLine(
                l.getString("content"),
                l.getString("branchId"),
                // Absent (older snapshots) or JSON null → null (flat until hydrate reconciles).
                parentBranchId = if (l.has("parentBranchId") && !l.isNull("parentBranchId")) {
                    l.getString("parentBranchId")
                } else {
                    null
                },
            )
        }
        val containedArr = obj.optJSONArray("containedNoteIds") ?: JSONArray()
        val contained = (0 until containedArr.length()).map { containedArr.getString(it) }
        val resultsObj = obj.optJSONObject("results") ?: JSONObject()
        val results = mutableMapOf<String, DirectiveResult>()
        for (hash in resultsObj.keys()) {
            val r = resultsObj.getJSONObject(hash)
            @Suppress("UNCHECKED_CAST")
            val resultMap = r.opt("result").takeUnless { it == JSONObject.NULL }
                ?.let { jsonToValue(it) as? Map<String, Any?> }
            results[hash] = DirectiveResult(
                result = resultMap,
                error = r.opt("error").takeUnless { it == JSONObject.NULL } as? String,
                collapsed = r.optBoolean("collapsed", true),
            )
        }
        val settingsObj = obj.optJSONObject("displaySettings") ?: JSONObject()
        val displaySettings = settingsObj.keys().asSequence().associateWith { device ->
            @Suppress("UNCHECKED_CAST")
            (jsonToValue(settingsObj.getJSONObject(device)) as Map<String, Map<String, String>>)
        }
        val occArr = obj.optJSONArray("occurrences") ?: JSONArray()
        val occurrences = (0 until occArr.length()).map { i ->
            val o = occArr.getJSONObject(i)
            fun str(key: String) = o.opt(key).takeUnless { it == JSONObject.NULL } as? String
            LineHistoryEntry(o.getString("branchId"), o.getLong("anchorMs"), str("glyph"), str("due"), str("resolvedAt"))
        }
        return NoteSnapshot(
            noteId = obj.getString("noteId"),
            isDeleted = obj.optBoolean("isDeleted", false),
            showCompleted = obj.optBoolean("showCompleted", true),
            lines = lines,
            containedNoteIds = contained,
            directiveResults = results,
            dirty = obj.optBoolean("dirty", false),
            displaySettings = displaySettings,
            occurrences = occurrences,
        )
    }

    private fun mapToJson(map: Map<String, Any?>): JSONObject = JSONObject().apply {
        map.forEach { (k, v) -> put(k, valueToJson(v)) }
    }

    private fun valueToJson(v: Any?): Any = when (v) {
        null -> JSONObject.NULL
        is Map<*, *> -> JSONObject().apply {
            v.forEach { (k, value) -> put(k.toString(), valueToJson(value)) }
        }
        is List<*> -> JSONArray().apply { v.forEach { put(valueToJson(it)) } }
        else -> v
    }

    private fun jsonToValue(v: Any?): Any? = when (v) {
        null, JSONObject.NULL -> null
        is JSONObject -> buildMap { for (k in v.keys()) put(k, jsonToValue(v.get(k))) }
        is JSONArray -> (0 until v.length()).map { jsonToValue(v.get(it)) }
        else -> v
    }

    // endregion
}
