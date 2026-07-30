import { useSyncExternalStore } from 'react'
import { structuralMismatchStore } from '@/data/StructuralMismatchStore'
import styles from './CommandBar.module.css'

/**
 * Phase 6 real-data diagnostic badge (dev/debug only), shown left of Undo in the
 * command bar. Black when zero, red when any `parentBranchId` drift has been
 * recorded this-or-a-prior session. Details + copy live on the Admin page.
 */
export function StructuralMismatchCounter() {
  const count = useSyncExternalStore(
    structuralMismatchStore.subscribe,
    structuralMismatchStore.getSnapshot,
  )
  // Gated here (not by the caller) so both platforms own the debug decision in
  // the same place — Android's mirror does the same with BuildConfig.DEBUG.
  if (!import.meta.env.DEV) return null
  return (
    <span
      className={`${styles.mismatchCounter} ${count > 0 ? styles.mismatchCounterActive : ''}`}
      title={
        count > 0
          ? `${count} structural parent mismatch(es) recorded — see Admin → Structural mismatches`
          : 'No structural parent mismatches recorded'
      }
      aria-label={`Structural parent mismatches: ${count}`}
    >
      {`H${count}`}
    </span>
  )
}
