package org.alkaline.taskbrain.ui.currentnote

import android.content.SharedPreferences
import org.alkaline.taskbrain.data.Note
import org.alkaline.taskbrain.data.isLive
import org.alkaline.taskbrain.data.NoteStats

/**
 * The note an account last viewed on this device, kept per account so one account never opens
 * (and is denied) another's note. The old device-wide value is moved to the account that wrote it
 * ([ownerKey], the last signed-in uid) the first time it is read, never to a different account;
 * a value with no known owner is dropped.
 */
internal class LastViewedNote(private val prefs: SharedPreferences, private val ownerKey: String) {
    private fun key(uid: String) = "$LEGACY_KEY:$uid"

    fun read(uid: String?): String? {
        migrateLegacy()
        return uid?.let { prefs.getString(key(it), null) }
    }

    fun write(uid: String?, noteId: String) {
        if (uid != null) prefs.edit().putString(key(uid), noteId).apply()
    }

    fun forget(uid: String?) {
        if (uid != null) prefs.edit().remove(key(uid)).apply()
    }

    private fun migrateLegacy() {
        val legacy = prefs.getString(LEGACY_KEY, null) ?: return
        val owner = prefs.getString(ownerKey, null)
        prefs.edit().apply {
            if (owner != null && prefs.getString(key(owner), null) == null) putString(key(owner), legacy)
            remove(LEGACY_KEY)
        }.apply()
    }

    companion object {
        const val LEGACY_KEY = "last_viewed_note_id"
    }
}

/**
 * The account's most recently viewed live top-level note (by view stats, then creation time), or
 * null if it has none. Used when the remembered note is gone or unreadable, so the fallback opens
 * existing work instead of creating an empty note.
 */
internal fun mostRecentlyViewedNote(notes: List<Note>, stats: Map<String, NoteStats>): String? =
    notes.asSequence()
        .filter { it.parentId == null && isLive(it.state) }
        .maxWithOrNull(compareBy<Note>({ stats[it.id]?.lastAccessedAt }, { it.createdAt }))
        ?.id
