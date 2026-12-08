package org.alkaline.taskbrain.data

/** The app's account-scoped preferences file and the key recording the last signed-in account. */
object AccountPrefs {
    const val FILE = "taskbrain_prefs"

    /**
     * The last signed-in uid, written on every sign-in (TaskBrainApplication). Read on cold start
     * before FirebaseAuth has restored its user, to pick per-account state (snapshots, the
     * remembered note).
     */
    const val LAST_UID = "last_uid"
}
