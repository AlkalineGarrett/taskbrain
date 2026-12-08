package org.alkaline.taskbrain

import android.app.Application
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FirebaseFirestore
import org.alkaline.taskbrain.data.SignedInSession
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.memoryCacheSettings
import com.google.firebase.firestore.persistentCacheSettings
import org.alkaline.taskbrain.data.ConnectivityMonitor
import org.alkaline.taskbrain.data.FirestoreUsage
import org.alkaline.taskbrain.data.LastSyncStorage
import org.alkaline.taskbrain.data.UserDocSignal
import org.alkaline.taskbrain.dsl.directives.ScheduleManager
import org.alkaline.taskbrain.service.NotificationChannels
import org.alkaline.taskbrain.ui.currentnote.undo.UndoStatePersistence

/**
 * Application class for TaskBrain.
 * Initializes notification channels, schedule manager, and clears session-scoped data on app startup.
 */
class TaskBrainApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.USE_FIREBASE_EMULATOR) {
            // 10.0.2.2 is the Android emulator's alias for the host machine.
            // Wire Auth before Firestore so the Firestore SDK picks up Auth
            // emulator tokens for the very first request.
            FirebaseAuth.getInstance().useEmulator("10.0.2.2", 9099)
            val firestore = FirebaseFirestore.getInstance()
            firestore.useEmulator("10.0.2.2", 8080)
            firestore.firestoreSettings = FirebaseFirestoreSettings.Builder()
                .setLocalCacheSettings(memoryCacheSettings {})
                .build()
            signInAnonymouslyForEmulator()
            Log.i(TAG, "Firebase emulators wired (Firestore 8080, Auth 9099)")
        } else {
            FirebaseFirestore.getInstance().firestoreSettings =
                FirebaseFirestoreSettings.Builder()
                    .setLocalCacheSettings(persistentCacheSettings {
                        setSizeBytes(100 * 1024 * 1024)
                    })
                    .build()
        }
        ConnectivityMonitor.start(this)
        NotificationChannels.createChannels(this)
        // Clear persisted undo state on cold start (session boundary)
        UndoStatePersistence.clearAllPersistedState(this)
        // Initialize schedule manager for periodic directive execution
        ScheduleManager.initialize(this)
        // Hook up FirestoreUsage persistence (so the Usage button on the
        // note list can show hourly/daily history that survives restarts).
        FirestoreUsage.attach(this)
        // Hook up the delta-pull watermark storage so NoteStore.pullDelta
        // can read/write `lastSync_${uid}` from SharedPreferences.
        LastSyncStorage.attach(this)
        // On-disk cold-start snapshots: paint the current note + its embedded
        // view from local files before the full note-store hydrate (which holds
        // Firestore's worker ~1.4s at launch) completes. See NoteSnapshotStore.
        org.alkaline.taskbrain.data.NoteSnapshotStore.attach(this)
        // On-disk mirror of the recent-tabs bar, so the tab row (and the current
        // tab's real title) paints on cold start instead of a placeholder while
        // the Firestore openTabs listener is queued behind the hydrate.
        org.alkaline.taskbrain.data.RecentTabsLocalCache.attach(this)
        // Flatten-guard diagnostics: persist each detected note-flatten so the
        // status-bar counter + Admin viewer survive restarts. See FlattenGuardStore.
        org.alkaline.taskbrain.data.FlattenGuardStore.attach(this)
        // Create-on-login: ensure `users/{uid}` exists for the signal
        // listener to observe. `UserDocSignal.bump` also uses set(merge=true)
        // so it auto-creates on first call, but doing it explicitly on auth
        // makes the listener attach reliably even before any note write.
        observeAuthStateForUserDocSignal()
    }

    private fun observeAuthStateForUserDocSignal() {
        FirebaseAuth.getInstance().addAuthStateListener { auth ->
            // Signed out some other way than the sign-out button (token revoked, account
            // removed): end the session too. Idempotent; the button already ended it first.
            val user: FirebaseUser = auth.currentUser ?: run { SignedInSession.end(); return@addAuthStateListener }
            // Start the account's session here, on every sign-in (including the user restored at
            // launch) — the counterpart of SignedInSession.end(). Idempotent per account.
            org.alkaline.taskbrain.data.NoteStore.start(FirebaseFirestore.getInstance(), user.uid)
            getSharedPreferences(org.alkaline.taskbrain.data.AccountPrefs.FILE, MODE_PRIVATE).edit()
                .putString(org.alkaline.taskbrain.data.AccountPrefs.LAST_UID, user.uid).apply()
            UserDocSignal.ensureExists(FirebaseFirestore.getInstance(), user.uid)
        }
    }

    private fun signInAnonymouslyForEmulator() {
        val auth = FirebaseAuth.getInstance()
        if (auth.currentUser != null) return
        auth.signInAnonymously()
            .addOnSuccessListener { result ->
                Log.i(TAG, "Emulator anonymous sign-in: uid=${result.user?.uid}")
            }
            .addOnFailureListener { e ->
                Log.e(TAG, "Emulator anonymous sign-in failed", e)
            }
    }

    companion object {
        private const val TAG = "TaskBrainApplication"
    }
}
