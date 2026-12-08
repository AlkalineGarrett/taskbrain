import { onAuthStateChanged, type Auth } from 'firebase/auth'
import { auth } from './config'
import type { Firestore } from 'firebase/firestore'
import { displaySettingsStore } from '@/data/DisplaySettingsStore'
import { noteStore } from '@/data/NoteStore'
import { noteStatsRepo } from '@/data/NoteStatsRepository'
import { recentTabsRepo } from '@/data/RecentTabsRepository'
import { lineHistoryRepo } from '@/data/LineHistoryRepository'
import { firestoreLifecycle } from './lifecycle'
import { startIdleLifecycleObserver } from './idleLifecycleObserver'

interface LifecycleBoundRepo {
  attach(db: Firestore, auth: Auth): void
  detach(): void
}

let installed = false

/**
 * One-shot wiring: registers the singleton repos with the lifecycle so they
 * auto-attach on every start and auto-detach on every stop. Also installs
 * the idle/visibility observer that drives lifecycle.start()/stop(). Called
 * once at app boot.
 */
export function installFirestoreBootstrap(): void {
  if (installed) return
  installed = true

  for (const repo of [noteStore, noteStatsRepo, recentTabsRepo, lineHistoryRepo, displaySettingsStore] as LifecycleBoundRepo[]) {
    firestoreLifecycle.subscribe(
      ({ db, auth }) => repo.attach(db, auth),
      () => repo.detach(),
    )
  }

  startIdleLifecycleObserver()
  endSessionOnSignOut()
}

/**
 * Signed out some other way than the sign-out button (a revoked token, another tab): restart the
 * lifecycle so every lifecycle-bound repo detaches its listeners and drops the account's data. The
 * button path stops the lifecycle before signing out; stop/start are idempotent, so both paths
 * coexist. Android: the auth-state listener in TaskBrainApplication.
 */
function endSessionOnSignOut(): void {
  let signedIn = auth.currentUser != null
  onAuthStateChanged(auth, (user) => {
    if (signedIn && !user) void firestoreLifecycle.stop().then(() => firestoreLifecycle.start())
    signedIn = user != null
  })
}
