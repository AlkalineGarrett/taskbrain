package org.alkaline.taskbrain

import android.app.Application
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FirebaseFirestore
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
        // Phase 6 real-data diagnostic: in debug builds, record (don't throw) when a
        // mutation leaves parentBranchId out of sync with the tab layout. Surfaces
        // editing scenarios the unit tests don't cover before the reader flip.
        // Safe — tabs are still authoritative, so a drift is a signal, not data loss.
        // Drift is persisted (survives restarts), counted in the status bar, and
        // readable/copyable from Admin > Mismatches.
        if (BuildConfig.DEBUG) {
            org.alkaline.taskbrain.data.StructuralMismatchStore.attach(this)
            // Coverage counts which parentBranchId paths actually ran during the
            // soak (readable from Admin > Coverage) so unexercised paths are
            // visible before the reader flip. Same enablement as the oracle below.
            org.alkaline.taskbrain.data.StructuralCoverageStore.attach(this)
            org.alkaline.taskbrain.ui.currentnote.setStructuralParentOracleLogging(true)
            // Phase 6 flip (F1) canary: whitelisted notes persist parents from the
            // structural pointer (cross-checked against tabs on every save).
            // Non-whitelisted notes are untouched. Managed from Admin > Canaries or
            // the editor's more-actions menu. Matters most here — Android debug
            // soaks against real device data, unlike web dev (emulator).
            org.alkaline.taskbrain.data.StructuralWriteWhitelist.attach(this)
            org.alkaline.taskbrain.data.StructuralWriteWhitelist.setEnabled(true)
            // Persist content-drop guard aborts so they survive app restarts and
            // can be read from Admin > Guard failures after logcat has rotated
            // out (the failure typically happens away from a computer).
            org.alkaline.taskbrain.data.ContentGuardFailureStore.attach(this)
        }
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
        // Create-on-login: ensure `users/{uid}` exists for the signal
        // listener to observe. `UserDocSignal.bump` also uses set(merge=true)
        // so it auto-creates on first call, but doing it explicitly on auth
        // makes the listener attach reliably even before any note write.
        observeAuthStateForUserDocSignal()
    }

    private fun observeAuthStateForUserDocSignal() {
        FirebaseAuth.getInstance().addAuthStateListener { auth ->
            val user: FirebaseUser = auth.currentUser ?: return@addAuthStateListener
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
