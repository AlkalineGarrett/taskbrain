import { useSyncExternalStore } from 'react'
import { flattenGuardStore } from '../data/FlattenGuardStore'

/**
 * Flatten-guard counter badge in the command bar. Successor to the deleted
 * content-drop counter; unlike that (dev-only) this is a LIVE user-facing guard, so
 * it shows in all builds — but only once at least one flatten has been detected
 * (hidden at zero). "F{count}" = Flatten. Details + copy/clear live on the Admin page.
 *
 * Cross-platform mirror: app/.../ui/currentnote/components/FlattenGuardCounter.kt.
 */
export function FlattenGuardCounter(): React.JSX.Element | null {
  const count = useSyncExternalStore(flattenGuardStore.subscribe, flattenGuardStore.getSnapshot)
  if (count === 0) return null
  return (
    <span
      title="Flatten guard failures — see Admin → Flatten failures"
      style={{
        background: '#e65100',
        color: '#fff',
        fontSize: 12,
        fontWeight: 600,
        borderRadius: 12,
        minWidth: 24,
        textAlign: 'center',
        padding: '2px 6px',
        marginRight: 4,
      }}
    >
      F{count}
    </span>
  )
}
