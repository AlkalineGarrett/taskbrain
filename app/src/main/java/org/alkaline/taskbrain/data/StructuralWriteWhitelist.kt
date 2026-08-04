package org.alkaline.taskbrain.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray

/**
 * Phase 6 flip canary whitelist (TEMPORARY -- deleted at the reader flip, F2).
 *
 * During F1 the save planner keeps writing each note's `parentId` from the tab
 * derivation (today's authoritative behavior -- byte-identical) for every note
 * EXCEPT those on this whitelist. For a whitelisted note, `planSave` instead
 * writes the parent from the structural pointer (`NoteLine.parentIndex`, threaded
 * from the editor's `parentBranchId` chain). That makes the *persisted* tree
 * genuinely depend on the pointer for chosen canary notes, cross-checked against
 * the tabs on every real save -- while every other note is untouched, so a bad
 * pointer can only ever corrupt a disposable canary.
 *
 * A whitelisted note that persists a wrong parent will *visibly reconstruct
 * wrong* on next load (reconstruction reads `parentId`), giving an observable
 * real-data signal with zero blast radius. This matters most on Android, where a
 * debug build soaks against real (prod) device data.
 *
 * Debug builds only, gated by the same flag as the oracle logging (wired in
 * [org.alkaline.taskbrain.TaskBrainApplication]). Persisted so the canary set
 * survives restarts. Managed from Admin > Structural canaries or the editor's
 * more-actions menu.
 *
 * Cross-platform mirror: web/src/data/StructuralWriteWhitelist.ts.
 */
object StructuralWriteWhitelist {
    private const val PREFS_NAME = "structural_write_canaries"
    private const val KEY_IDS = "ids"

    /**
     * Hardcoded canary notes -- always treated as canaries in debug, unioned with
     * any UI-added ones, so they survive a `clear()` and don't depend on
     * persistence. Keep in sync with the web mirror. Removed at the flip.
     */
    private val DEFAULT_CANARIES = setOf(
        "z37Ie8C9jVAnikk2KY99",
        "UkqmojmuQ9r0U4Ut321C",
        "KpF5UzovO1FVA8L8f1Xk",
        "hKWcax3QwimzTN8Stcgb",
        "qs92Wp7PLeF0toYZSm2C",
    )

    private var prefs: SharedPreferences? = null
    private var enabled = false

    // Observable so the Admin screen recomposes on add/remove.
    private val ids = mutableStateListOf<String>()

    fun attach(context: Context) {
        synchronized(this) {
            if (prefs != null) return
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            load()
        }
    }

    fun setEnabled(value: Boolean) {
        enabled = value
    }

    fun isEnabled(): Boolean = enabled

    /**
     * Whether `planSave` should write this note's parents from the structural
     * pointer. Always false unless the flag is enabled, so release and any
     * non-debug build behave exactly as today regardless of persisted contents.
     */
    fun has(noteId: String): Boolean =
        enabled && (DEFAULT_CANARIES.contains(noteId) || ids.contains(noteId))

    fun add(noteId: String) {
        if (noteId.isBlank() || ids.contains(noteId)) return
        ids.add(noteId)
        save()
    }

    fun remove(noteId: String) {
        if (ids.remove(noteId)) save()
    }

    /** Toggle membership; returns the new state (true = now a canary). */
    fun toggle(noteId: String): Boolean {
        return if (ids.contains(noteId)) {
            remove(noteId); false
        } else {
            add(noteId); true
        }
    }

    /** Reactive canary list (hardcoded defaults first, then UI-added extras). */
    fun list(): List<String> = (DEFAULT_CANARIES + ids).distinct()

    val count: Int get() = list().size

    fun clear() {
        if (ids.isEmpty()) return
        ids.clear()
        save()
    }

    private fun load() {
        val raw = prefs?.getString(KEY_IDS, null) ?: return
        runCatching {
            val arr = JSONArray(raw)
            ids.clear()
            for (i in 0 until arr.length()) ids.add(arr.getString(i))
        }
    }

    private fun save() {
        val arr = JSONArray()
        ids.forEach { arr.put(it) }
        prefs?.edit()?.putString(KEY_IDS, arr.toString())?.apply()
    }
}
