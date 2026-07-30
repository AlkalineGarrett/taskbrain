import { useSyncExternalStore } from 'react'
import { contentGuardFailureStore } from '@/data/ContentGuardFailureStore'
import styles from './CommandBar.module.css'

/**
 * Content-drop guard failure badge (dev/debug only), shown left of the
 * structural-mismatch badge in the command bar. Black when zero, amber when any
 * guard abort has been recorded this-or-a-prior session (amber, not the
 * mismatch badge's red, so the two are distinguishable at a glance). Details +
 * copy live on the Admin page.
 *
 * Cross-platform mirror: app/.../components/ContentGuardFailureCounter.kt.
 */
export function ContentGuardFailureCounter() {
  const count = useSyncExternalStore(
    contentGuardFailureStore.subscribe,
    contentGuardFailureStore.getSnapshot,
  )
  // Gated here (not by the caller) so both platforms own the debug decision in
  // the same place — Android's mirror does the same with BuildConfig.DEBUG.
  if (!import.meta.env.DEV) return null
  return (
    <span
      className={`${styles.guardCounter} ${count > 0 ? styles.guardCounterActive : ''}`}
      title={
        count > 0
          ? `${count} content guard failure(s) recorded — see Admin → Guard failures`
          : 'No content guard failures recorded'
      }
      aria-label={`Content guard failures: ${count}`}
    >
      {`L${count}`}
    </span>
  )
}
