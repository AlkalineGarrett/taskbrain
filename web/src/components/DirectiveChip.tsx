import { useCallback, useState } from 'react'
import type { DirectiveResult } from '@/dsl/directives/DirectiveResult'
import { directiveResultToDisplayString, directiveResultToValue, isComputed } from '@/dsl/directives/DirectiveResult'
import { EMPTY_VIEW } from '@/strings'
import { MdIcon } from './MdIcon'
import { IC_EDIT } from './MaterialIconPaths'
import styles from './DirectiveChip.module.css'

/** Minimum time a button stays grayed-out on click, so the feedback is
 *  perceptible even when the action completes near-instantly. */
const MIN_LOADING_MS = 300

/**
 * Pencil affordance next to a directive chip that opens the generic edit row.
 * It's a separate target from the chip body, whose own click navigates (link) or
 * runs the action (button) — so editing needs its own click. stopPropagation on
 * mousedown keeps the click from focusing the line (which would swap in the raw
 * textarea and swallow the click).
 */
function EditPencil({ className, label, onEdit }: { className?: string; label: string; onEdit?: () => void }) {
  return (
    <button
      type="button"
      className={className}
      onMouseDown={(e) => e.stopPropagation()}
      onClick={(e) => { e.stopPropagation(); onEdit?.() }}
      title={label}
      aria-label={label}
    >
      <MdIcon path={IC_EDIT} size={16} />
    </button>
  )
}

interface DirectiveChipProps {
  sourceText: string
  result: DirectiveResult | null
  /** "start:end" source range, stamped as data-directive-range so the editor's custom
   *  caret can snap to this chip's outer edge when the cursor is at a directive boundary. */
  sourceRange?: string
  isEditing?: boolean
  readOnly?: boolean
  onClick?: () => void
  onButtonClick?: () => Promise<void> | void
  onLinkClick?: (noteId: string) => void
}

export function DirectiveChip({
  sourceText,
  result,
  sourceRange,
  isEditing = false,
  readOnly = false,
  onClick,
  onButtonClick,
  onLinkClick,
}: DirectiveChipProps) {
  const [buttonState, setButtonState] = useState<'idle' | 'loading' | 'success' | 'error'>('idle')

  const value = result ? directiveResultToValue(result) : null
  const isButton = value?.kind === 'ButtonVal'
  const isView = value?.kind === 'ViewVal'
  const isLink = value?.kind === 'LinkVal'

  // View directives render their resolved notes as flat sibling rows
  // BELOW the directive line, so the chip itself shouldn't duplicate
  // that content — show just the directive source text. Other
  // directives still show their computed display value.
  const displayText = isView
    ? sourceText
    : result ? directiveResultToDisplayString(result) : sourceText

  const chipClass = (() => {
    if (isButton) {
      if (buttonState === 'loading') return `${styles.chip} ${styles.button} ${styles.buttonLoading}`
      // success/error keep the normal blue button; the outcome shows as a
      // persistent corner badge (see the button render below).
      return `${styles.chip} ${styles.button}`
    }
    if (result?.error) return `${styles.chip} ${styles.error}`
    if (result?.warning) return `${styles.chip} ${styles.warning}`
    if (isView) return `${styles.chip} ${styles.view}`
    if (isLink) return `${styles.chip} ${styles.link}`
    if (result && isComputed(result)) return `${styles.chip} ${styles.computed}`
    return `${styles.chip} ${styles.pending}`
  })()

  const handleClick = useCallback(() => {
    if (isLink && value?.kind === 'LinkVal' && onLinkClick) {
      onLinkClick(value.branchId)
      return
    }
    if (isButton && onButtonClick) {
      if (buttonState === 'loading') return
      setButtonState('loading')
      const start = Date.now()
      // Stay in the (grayed-out) loading state until the action completes, but
      // for a perceptible minimum — an optimistic create can finish in a few ms,
      // which would otherwise make the gray-out invisible.
      // The result (success/error) badge PERSISTS — no auto-revert. It clears
      // when the chip unmounts (navigating to another note / reload) or when the
      // button is tapped again (→ 'loading' above, which drops the badge).
      const finish = (next: 'success' | 'error') => {
        const apply = () => setButtonState(next)
        const remaining = MIN_LOADING_MS - (Date.now() - start)
        if (remaining > 0) setTimeout(apply, remaining)
        else apply()
      }
      Promise.resolve(onButtonClick())
        .then(() => finish('success'))
        .catch(() => finish('error'))
    } else if (onClick) {
      onClick()
    }
  }, [isButton, isLink, onButtonClick, onClick, onLinkClick, value, buttonState])

  if (readOnly) {
    return <span className={`${chipClass} ${styles.selectableError}`} title={sourceText}>{displayText}</span>
  }

  if (value?.kind === 'AlarmVal') {
    return <span data-directive-range={sourceRange}>⏰</span>
  }

  // View directives — when there are matched notes, the chip shows
  // nothing on the directive line because the resolved notes render
  // as flat sibling rows below. When the view is empty, fall back to
  // a small "(Empty view)" chip so the line isn't completely silent
  // and the user has something to click to open the edit row.
  // The parent EditorLine's `directiveContent` div has an onMouseDown
  // handler that re-focuses the line on any mousedown. Once focused, the
  // line swaps the chip out for a textarea before the click can fire on
  // the chip, so handleClick never runs. Stop mousedown propagation here
  // (and on the gear) so clicks on a chip stay on the chip.
  const stopMouseDown = (e: { stopPropagation: () => void }) => e.stopPropagation()

  if (isView && value.kind === 'ViewVal') {
    if (value.notes.length === 0) {
      return (
        <span className={chipClass} data-directive-range={sourceRange} onMouseDown={stopMouseDown} onClick={handleClick} title={sourceText}>
          {EMPTY_VIEW}
        </span>
      )
    }
    return null
  }

  if (isLink && value?.kind === 'LinkVal') {
    const labelText = value.label.length > 0 ? value.label : value.branchId
    return (
      <span className={styles.linkGroup}>
        <span className={chipClass} data-directive-range={sourceRange} onMouseDown={stopMouseDown} onClick={handleClick} title={sourceText}>
          {labelText}
        </span>
        <EditPencil className={styles.linkEditGear} label="Edit link" onEdit={onClick} />
      </span>
    )
  }

  if (isButton && value?.kind === 'ButtonVal') {
    return (
      <span className={styles.buttonGroup}>
        <span className={styles.buttonWrap}>
          <span className={chipClass} data-directive-range={sourceRange} onMouseDown={stopMouseDown} onClick={handleClick} title={sourceText}>
            {`▶ ${value.label}`}
          </span>
          {buttonState === 'success' && (
            <span className={`${styles.badge} ${styles.badgeSuccess}`} aria-label="Succeeded">✓</span>
          )}
          {buttonState === 'error' && (
            <span className={`${styles.badge} ${styles.badgeError}`} aria-label="Failed">✕</span>
          )}
        </span>
        <EditPencil className={styles.editGear} label="Edit button" onEdit={onClick} />
      </span>
    )
  }

  const selectableError = isEditing && !!result?.error
  return (
    <span
      className={`${chipClass}${selectableError ? ` ${styles.selectableError}` : ''}`}
      data-directive-range={sourceRange}
      data-selectable-error={selectableError || undefined}
      onMouseDown={stopMouseDown}
      onClick={(e) => { e.stopPropagation(); if (!selectableError) handleClick() }}
      onDoubleClick={selectableError ? (e) => e.stopPropagation() : undefined}
      onContextMenu={selectableError ? (e) => e.stopPropagation() : undefined}
      title={sourceText}
    >
      {displayText}
    </span>
  )
}
