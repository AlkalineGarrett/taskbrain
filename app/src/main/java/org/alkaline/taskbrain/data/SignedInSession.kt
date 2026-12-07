package org.alkaline.taskbrain.data

import java.lang.ref.WeakReference

/** Holds Firestore listeners or cached data belonging to the signed-in account. */
interface SessionScoped {
    /** Detach listeners and drop the account's data; the owner must be usable again after the next sign-in. */
    fun endSession()
}

/**
 * Every [SessionScoped] owner registers itself here when created, and sign-out ends them all
 * before the credentials change, so no listener keeps running (and gets rejected by the security
 * rules) under the next account or none. Owners are held weakly: an instance that is gone has
 * nothing left to end. FirestoreIoGuardTest fails if a file attaches a listener without
 * registering. Web counterpart: firebase/lifecycle.ts.
 */
object SignedInSession {
    private val owners = mutableListOf<WeakReference<SessionScoped>>()

    fun register(owner: SessionScoped) = synchronized(owners) {
        owners.removeAll { it.get() == null }
        owners.add(WeakReference(owner))
    }

    fun unregister(owner: SessionScoped) = synchronized(owners) {
        owners.removeAll { it.get().let { o -> o == null || o === owner } }
    }

    /** End every live owner's session. Idempotent. */
    fun end() {
        val live = synchronized(owners) { owners.mapNotNull { it.get() } }
        live.forEach { it.endSession() }
    }
}
