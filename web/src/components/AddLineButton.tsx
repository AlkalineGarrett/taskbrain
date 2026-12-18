import { MdIcon } from './MdIcon'
import { IC_ADD } from './MaterialIconPaths'
import styles from './AddLineButton.module.css'

/** Adds an empty line at a gap no cursor can reach (see `addLineGaps`). */
export function AddLineButton({ onAdd }: { onAdd: () => void }) {
  return (
    <div className={styles.row}>
      <button
        type="button"
        className={styles.button}
        // Keep focus where it is until the new line takes it.
        onMouseDown={(e) => e.preventDefault()}
        onClick={onAdd}
        title="Add line"
        aria-label="Add line"
      >
        <MdIcon path={IC_ADD} size={14} />
      </button>
    </div>
  )
}
