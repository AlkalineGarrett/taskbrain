import { BandCaret } from './BandCaret'
import type { MouseEvent } from 'react'
import { COMPLETED_COUNT, MORE_COUNT, HIDDEN_COUNT, FUTURE_COUNT, ACTIVE_COUNT, COMPLETED_BAND_COUNT } from '@/strings'
import styles from './CompletedPlaceholderRow.module.css'

interface CompletedPlaceholderRowProps {
  future?: boolean
  active?: boolean
  scheduled?: boolean
  onToggle?: () => void
  count: number
  indentLevel: number
  isSelected: boolean
  branchIdText: string
  /** Hopper mode collapses everything beyond the next-N filter (deferred
   *  UNCHECKED items as well as completed ones), so it reads "(N more)" rather
   *  than the wrong "(N completed)". */
  isHopper?: boolean
  onGutterDragStart: () => void
  onGutterDragUpdate: () => void
}

export function CompletedPlaceholderRow({ count, indentLevel, isSelected, branchIdText, isHopper, future, active, scheduled, onToggle, onGutterDragStart, onGutterDragUpdate }: CompletedPlaceholderRowProps) {
  const handleMouseDown = (e: MouseEvent) => {
    e.preventDefault()
    onGutterDragStart()
  }

  const handleMouseEnter = (e: MouseEvent) => {
    if (e.buttons === 1) {
      onGutterDragUpdate()
    }
  }

  // Match EditorLine's inner-wrapper paddingLeft so the placeholder's
  // text starts where the lines it collapses would have started. The
  // `--embedded-content-inset` var is set by `.noteSection` for
  // embedded placeholders; main-editor placeholders see the fallback
  // `0px`.
  const contentPaddingLeft = `calc(${0.25 + indentLevel * 0.6}rem + var(--embedded-content-inset, 0px))`

  return (
    <div className={styles.placeholder}>
      <div className={styles.noteIdCell}>{branchIdText || ' '}</div>
      <div
        className={`${styles.placeholderGutter}${isSelected ? ` ${styles.selected}` : ''}`}
        onMouseDown={handleMouseDown}
        onMouseEnter={handleMouseEnter}
      />
      <div className={`${styles.content}${isSelected ? ` ${styles.selected}` : ''}`} style={{ paddingLeft: contentPaddingLeft, color: future ? 'var(--color-task-future)' : undefined }}>
        {(onToggle ? (future ? FUTURE_COUNT : active ? ACTIVE_COUNT : scheduled === false ? COMPLETED_BAND_COUNT : HIDDEN_COUNT) : isHopper ? MORE_COUNT : COMPLETED_COUNT).replace('%d', String(count))}
      </div>
      {onToggle && <BandCaret band={future ? 'future' : scheduled === false ? 'completed' : 'hidden'} expanded={false} onToggle={onToggle} />}
    </div>
  )
}
