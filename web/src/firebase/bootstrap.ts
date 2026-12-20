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

/**
 * detach (lifecycle stop, e.g. tab idle) stops listening but keeps the last-known data, so the UI
 * keeps rendering it while asleep; clearAccount drops the account's data on sign-out / account change.
 */
interface LifecycleBoundRepo {
  attach(db: Firestore, auth: Auth): void
  detach(): void
  clearAccount(): void
}

const repos = (): LifecycleBoundRepo[] => [noteStore, noteStatsRepo, recentTabsRepo, lineHistoryRepo, displaySettingsStore]

/** Drop every lifecycle-bound repo's data for the account that is signing out or being replaced. */
export function clearAccountData(): void {
  for (const repo of repos()) repo.clearAccount()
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

  for (const repo of repos()) {
    firestoreLifecycle.subscribe(
      ({ db, auth }) => repo.attach(db, auth),
      () => repo.detach(),
    )
  }

  startIdleLifecycleObserver()
  endSessionOnSignOut()
}

/**
 * Signed out some other way than the sign-out button (a revoked token, another tab), or switched
 * accounts: drop the old account's data and restart the lifecycle so every lifecycle-bound repo
 * detaches its listeners. The button path does the same before signing out; stop/start are
 * idempotent, so both paths coexist. Android: the auth-state listener in TaskBrainApplication.
 */
function endSessionOnSignOut(): void {
  let uid = auth.currentUser?.uid ?? null
  onAuthStateChanged(auth, (user) => {
    const next = user?.uid ?? null
    if (uid != null && next !== uid) {
      clearAccountData()
      void firestoreLifecycle.stop().then(() => firestoreLifecycle.start())
    }
    uid = next
  })
}
