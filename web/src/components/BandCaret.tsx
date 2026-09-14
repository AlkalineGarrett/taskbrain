import type { CollapsibleBand } from '@/data/DisplaySettingsStore'
import styles from './BandCaret.module.css'

export function BandCaret({ band, expanded, onToggle }: { band: CollapsibleBand; expanded: boolean; onToggle: () => void }) {
  return <button className={styles.caret} type="button" aria-label={`${expanded ? 'Collapse' : 'Expand'} ${band} band`}
    aria-expanded={expanded} onMouseDown={event => event.preventDefault()} onClick={onToggle}>
    <svg aria-hidden="true" width="18" height="18" viewBox="0 0 24 24" style={{ transform: expanded ? 'rotate(90deg)' : undefined }}>
      <path d="m9 5 7 7-7 7" fill="none" stroke="currentColor" strokeWidth="2" />
    </svg>
  </button>
}
