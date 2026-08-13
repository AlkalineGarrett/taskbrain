import { type MouseEvent } from 'react'
import styles from './SelectionContextMenu.module.css'
import { COPY, CUT, SELECT_ALL, SELECT_CHILDREN, UNSELECT, DELETE } from '@/strings'
import type { EditorController } from '@/editor/EditorController'
import type { EditorState } from '@/editor/EditorState'

interface SelectionContextMenuProps {
  pos: { x: number; y: number }
  onClose: () => void
  controller: EditorController
  state: EditorState
}

/**
 * Context menu shown when right-clicking a selection — the web mirror of Android's
 * `SelectionContextMenu`. "Select children" grows the selection to the subtree
 * (disabled when it would add nothing). Positioned at the click, closed by a
 * full-screen backdrop.
 */
export function SelectionContextMenu({ pos, onClose, controller, state }: SelectionContextMenuProps) {
  const run = (fn: () => void) => () => { onClose(); fn() }
  return (
    <>
      <div
        className={styles.backdrop}
        onClick={onClose}
        onContextMenu={(e: MouseEvent) => { e.preventDefault(); onClose() }}
      />
      <div className={styles.menu} style={{ left: pos.x, top: pos.y }} role="menu">
        <button className={styles.item} onClick={run(() => controller.copySelection())}>{COPY}</button>
        <button className={styles.item} onClick={run(() => controller.cutSelection())}>{CUT}</button>
        <button className={styles.item} onClick={run(() => state.selectAll())}>{SELECT_ALL}</button>
        <button
          className={styles.item}
          disabled={!controller.canSelectChildren()}
          onClick={run(() => controller.selectChildren())}
        >
          {SELECT_CHILDREN}
        </button>
        <button className={styles.item} onClick={run(() => controller.clearSelection())}>{UNSELECT}</button>
        <button className={styles.item} onClick={run(() => controller.deleteSelectionWithUndo())}>{DELETE}</button>
      </div>
    </>
  )
}
