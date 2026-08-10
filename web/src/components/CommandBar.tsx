import type { EditorController } from '@/editor/EditorController'
import { MdIcon } from './MdIcon'
import { ContentGuardFailureCounter } from './ContentGuardFailureCounter'
import { useDropdown, DropdownMenuContainer, DropdownMenuPanel, MenuItem } from './DropdownMenu'
import { CHECKBOX_CHECKED, CHECKBOX_UNCHECKED } from '@/editor/LinePrefixes'
import {
  SAVE, SAVING, SAVED, NEEDS_FIX,
  COMMAND_TOGGLE_BULLET, COMMAND_TOGGLE_CHECKBOX,
  COMMAND_INDENT, COMMAND_UNINDENT,
  COMMAND_MOVE_UP, COMMAND_MOVE_DOWN, COMMAND_RECYCLE,
  DELETE_NOTE, RESTORE_NOTE, NOTE_MENU, COPY_REFERENCE,
  COPY_LINE_REFERENCE, COMMAND_MARK_CANCELLED, MORE_ACTIONS,
  SHOW_COMPLETED, PASTE,
} from '@/strings'
import styles from './CommandBar.module.css'

// Material Design icon paths (from Android vector drawables)
const IC_BULLET = "M4,4.5c-0.83,0 -1.5,0.67 -1.5,1.5s0.67,1.5 1.5,1.5 1.5,-0.67 1.5,-1.5 -0.67,-1.5 -1.5,-1.5zM4,10.5c-0.83,0 -1.5,0.67 -1.5,1.5s0.67,1.5 1.5,1.5 1.5,-0.67 1.5,-1.5 -0.67,-1.5 -1.5,-1.5zM4,16.5c-0.83,0 -1.5,0.68 -1.5,1.5s0.68,1.5 1.5,1.5 1.5,-0.68 1.5,-1.5 -0.67,-1.5 -1.5,-1.5zM7,18.5h14v-2H7v2zM7,12.5h14v-2H7v2zM7,4.5v2h14v-2H7z"
const IC_CHECKBOX = "M1.5,3.5h5v5h-5v-5M2.5,4.5v3h3v-3h-3M1.5,9.5h5v5h-5v-5M2.5,10.5v3h3v-3h-3M1.5,15.5h5v5h-5v-5M2.5,16.5v3h3v-3h-3M7,18.5h14v-2H7v2M7,12.5h14v-2H7v2M7,4.5v2h14v-2H7z"
const IC_UNINDENT = "M11,17h10v-2H11v2zM3,12l4,4V8l-4,4zM3,21h18v-2H3v2zM3,3v2h18V3H3zM11,9h10V7H11v2zM11,13h10v-2H11v2z"
const IC_INDENT = "M3,21h18v-2H3v2zM3,8v8l4,-4 -4,-4zM11,17h10v-2H11v2zM3,3v2h18V3H3zM11,9h10V7H11v2zM11,13h10v-2H11v2z"
const IC_ARROW_UP = "M4,12l1.41,1.41L11,7.83V20h2V7.83l5.58,5.59L20,12l-8,-8 -8,8z"
const IC_ARROW_DOWN = "M20,12l-1.41,-1.41L13,16.17V4h-2v12.17l-5.58,-5.59L4,12l8,8 8,-8z"
// Material "autorenew" — the closed loop reads as "send this back around to the bottom."
const IC_RECYCLE = "M12,6v3l4,-4l-4,-4v3c-4.42,0 -8,3.58 -8,8c0,1.57 0.46,3.03 1.24,4.26L6.7,14.8c-0.45,-0.83 -0.7,-1.79 -0.7,-2.8c0,-3.31 2.69,-6 6,-6zM18.76,7.74L17.3,9.2c0.44,0.84 0.7,1.79 0.7,2.8c0,3.31 -2.69,6 -6,6v-3l-4,4l4,4v-3c4.42,0 8,-3.58 8,-8c0,-1.57 -0.46,-3.03 -1.24,-4.26z"
const IC_UNDO = "M12.5,8c-2.65,0 -5.05,0.99 -6.9,2.6L2,7v9h9l-3.62,-3.62c1.39,-1.16 3.16,-1.88 5.12,-1.88 3.54,0 6.55,2.31 7.6,5.5l2.37,-0.78C21.08,11.03 17.15,8 12.5,8z"
const IC_REDO = "M18.4,10.6C16.55,8.99 14.15,8 11.5,8c-4.65,0 -8.58,3.03 -9.96,7.22L3.9,16c1.05,-3.19 4.05,-5.5 7.6,-5.5 1.95,0 3.73,0.72 5.12,1.88L13,16h9V7l-3.6,3.6z"
const IC_PASTE = "M19,2h-4.18C14.4,0.84 13.3,0 12,0c-1.3,0 -2.4,0.84 -2.82,2L5,2c-1.1,0 -2,0.9 -2,2v16c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2L21,4c0,-1.1 -0.9,-2 -2,-2zM12,2c0.55,0 1,0.45 1,1s-0.45,1 -1,1 -1,-0.45 -1,-1 0.45,-1 1,-1zM19,20L5,20L5,4h2v3h10L17,4h2v16z"
const IC_EXPAND_MORE = "M16.59,8.59L12,13.17 7.41,8.59 6,10l6,6 6,-6z"
const IC_EXPAND_LESS = "M12,8l-6,6 1.41,1.41L12,10.83l4.59,4.58L18,14z"
const IC_ALTERNATE_EMAIL = "M12,1C5.93,1 1,5.93 1,12s4.93,11 11,11h5v-2h-5c-4.91,0 -9,-4.09 -9,-9s4.09,-9 9,-9 9,4.09 9,9v1.43c0,0.79 -0.71,1.57 -1.5,1.57S17,13.22 17,12.43V12c0,-2.76 -2.24,-5 -5,-5s-5,2.24 -5,5 2.24,5 5,5c1.38,0 2.64,-0.56 3.54,-1.47 0.65,0.89 1.77,1.47 2.96,1.47 1.97,0 3.5,-1.6 3.5,-3.57V12c0,-6.07 -4.93,-11 -11,-11zM12,15c-1.66,0 -3,-1.34 -3,-3s1.34,-3 3,-3 3,1.34 3,3 -1.34,3 -3,3z"
const IC_CHECK_CIRCLE = "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM10,17l-5,-5 1.41,-1.41L10,14.17l7.59,-7.59L19,8l-9,9z"
// Material "block" — a circle with a slash, echoing the ⊘ cancelled glyph.
const IC_BLOCK = "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM4,12c0,-4.42 3.58,-8 8,-8 1.85,0 3.55,0.63 4.9,1.69L5.69,16.9C4.63,15.55 4,13.85 4,12zM12,20c-1.85,0 -3.55,-0.63 -4.9,-1.69L18.31,7.1C19.37,8.45 20,10.15 20,12c0,4.42 -3.58,8 -8,8z"
const IC_WARNING = "M1,21h22L12,2 1,21zM13,18h-2v-2h2v2zM13,14h-2v-4h2v4z"

export type SaveStatus = 'idle' | 'saving' | 'saved' | 'partial-error'

export interface NoteMenuActions {
  isDeleted?: boolean
  showCompleted: boolean
  onToggleShowCompleted: () => void
  onCopyReference?: () => void
  onDelete?: () => void
  onRestore?: () => void
}

interface CommandBarProps {
  controller: EditorController
  onSave: () => void
  onUndo?: () => void
  onRedo?: () => void
  canUndo?: boolean
  canRedo?: boolean
  anyDirty: boolean
  saveStatus: SaveStatus
  needsFix?: boolean
  menu: NoteMenuActions
  /** Mark the focused task line — or, with a multi-line selection, every
   *  same-level task line in it — cancelled (⊘). */
  onMarkCancelled: () => void
  /** Copy a reference to the currently focused line. Resolves a sentinel
   *  head id to a real Firestore doc id synchronously before copying so
   *  the clipboard never holds a sentinel. Distinct from the root-note
   *  `menu.onCopyReference` (which copies the viewed note's id). */
  onCopyReferenceLine: () => void
}

export function CommandBar({
  controller, onSave, onUndo, onRedo, canUndo, canRedo, anyDirty, saveStatus, needsFix, menu: menuActions, onCopyReferenceLine, onMarkCancelled,
}: CommandBarProps) {
  const { isDeleted, showCompleted, onToggleShowCompleted, onCopyReference, onDelete, onRestore } = menuActions
  const menu = useDropdown()
  const moreActions = useDropdown()

  const isSaved = !needsFix && !anyDirty &&
    (saveStatus === 'idle' || saveStatus === 'saved')

  const handlePasteClick = async () => {
    try {
      await controller.pasteFromClipboard()
    } catch (e) {
      window.alert(`Paste failed: ${e instanceof Error ? e.message : String(e)}`)
    }
  }

  const indentState = controller.getIndentState()
  const unindentState = controller.getUnindentState()
  const moveUp = controller.getMoveUpState()
  const moveDown = controller.getMoveDownState()
  const recycle = controller.getRecycleState()

  return (
    <div className={styles.bar} onMouseDown={(e) => e.preventDefault()}>
      <MdIcon
        path={isSaved ? IC_CHECK_CIRCLE : IC_WARNING}
        className={`${styles.statusIcon} ${isSaved ? styles.statusIconSaved : styles.statusIconUnsaved}`}
      />

      <button
        className={`${styles.button} ${styles.saveButton} ${needsFix ? styles.saveButtonNeedsFix : ''}`}
        onClick={onSave}
        disabled={saveStatus === 'saving' || (!anyDirty && !needsFix && saveStatus !== 'partial-error')}
        title={`${SAVE} (Ctrl+S)`}
      >
        {saveStatus === 'saving'
          ? SAVING
          : anyDirty || saveStatus === 'partial-error'
          ? SAVE
          : needsFix
          ? NEEDS_FIX
          : SAVED}
      </button>

      <div className={styles.group}>
        <button
          className={styles.button}
          onClick={() => controller.toggleBullet()}
          title={COMMAND_TOGGLE_BULLET}
        >
          <MdIcon path={IC_BULLET} />
        </button>
        <button
          className={styles.button}
          onClick={() => controller.toggleCheckbox()}
          title={COMMAND_TOGGLE_CHECKBOX}
        >
          <MdIcon path={IC_CHECKBOX} />
        </button>
      </div>

      <div className={styles.group}>
        <button
          className={styles.button}
          onClick={() => controller.unindent()}
          title={COMMAND_UNINDENT}
          disabled={!unindentState.isEnabled}
        >
          <MdIcon path={IC_UNINDENT} />
        </button>
        <button
          className={styles.button}
          onClick={() => controller.indent()}
          title={COMMAND_INDENT}
          disabled={!indentState.isEnabled}
        >
          <MdIcon path={IC_INDENT} />
        </button>
      </div>

      <div className={styles.group}>
        <button
          className={`${styles.button} ${moveUp.isWarning ? styles.warning : ''}`}
          onClick={() => controller.moveUp()}
          title={COMMAND_MOVE_UP}
          disabled={!moveUp.isEnabled}
        >
          <MdIcon path={IC_ARROW_UP} />
        </button>
        <button
          className={`${styles.button} ${moveDown.isWarning ? styles.warning : ''}`}
          onClick={() => controller.moveDown()}
          title={COMMAND_MOVE_DOWN}
          disabled={!moveDown.isEnabled}
        >
          <MdIcon path={IC_ARROW_DOWN} />
        </button>
        <button
          className={styles.button}
          onClick={() => controller.recycle()}
          title={COMMAND_RECYCLE}
          disabled={!recycle.isEnabled}
        >
          <MdIcon path={IC_RECYCLE} />
        </button>
        <button
          className={styles.button}
          onClick={() => { void handlePasteClick() }}
          title={PASTE}
        >
          <MdIcon path={IC_PASTE} />
        </button>
        <DropdownMenuContainer innerRef={moreActions.ref}>
          <button
            className={styles.button}
            onClick={moreActions.toggle}
            title={MORE_ACTIONS}
          >
            {/* Closed → chevron points toward where the popup will open
              * (down). Open → flips to up as a "tap me to close" cue. */}
            <MdIcon path={moreActions.open ? IC_EXPAND_LESS : IC_EXPAND_MORE} />
          </button>
          {moreActions.open && (
            <div className={styles.popupVertical}>
              <button
                className={styles.button}
                onClick={() => { moreActions.close(); onMarkCancelled() }}
                title={COMMAND_MARK_CANCELLED}
              >
                <MdIcon path={IC_BLOCK} />
              </button>
              <button
                className={styles.button}
                onClick={() => { moreActions.close(); onCopyReferenceLine() }}
                title={COPY_LINE_REFERENCE}
              >
                <MdIcon path={IC_ALTERNATE_EMAIL} />
              </button>
            </div>
          )}
        </DropdownMenuContainer>
      </div>

      <div className={styles.group}>
        <ContentGuardFailureCounter />
        <button
          className={styles.button}
          onClick={onUndo}
          title="Undo (Ctrl+Z)"
          disabled={canUndo !== undefined ? !canUndo : !controller.canUndo}
        >
          <MdIcon path={IC_UNDO} />
        </button>
        <button
          className={styles.button}
          onClick={onRedo}
          title="Redo (Ctrl+Y)"
          disabled={canRedo !== undefined ? !canRedo : !controller.canRedo}
        >
          <MdIcon path={IC_REDO} />
        </button>
      </div>

      <div className={styles.spacer} />

      <DropdownMenuContainer innerRef={menu.ref}>
        <button
          className={styles.button}
          onClick={menu.toggle}
          title={NOTE_MENU}
        >
          ⋮
        </button>
        {menu.open && (
          <DropdownMenuPanel>
            <MenuItem
              icon={showCompleted ? CHECKBOX_CHECKED.trim() : CHECKBOX_UNCHECKED.trim()}
              label={SHOW_COMPLETED}
              onClick={() => { menu.close(); onToggleShowCompleted() }}
            />
            {onCopyReference && (
              <MenuItem
                icon={'\u{1F517}'}
                label={COPY_REFERENCE}
                onClick={() => { menu.close(); onCopyReference() }}
              />
            )}
            {isDeleted
              ? onRestore && (
                  <MenuItem
                    icon={'\u21A9'}
                    label={RESTORE_NOTE}
                    onClick={() => { menu.close(); onRestore() }}
                  />
                )
              : onDelete && (
                  <MenuItem
                    icon={'\u{1F5D1}'}
                    label={DELETE_NOTE}
                    danger
                    onClick={() => { menu.close(); onDelete() }}
                  />
                )}
          </DropdownMenuPanel>
        )}
      </DropdownMenuContainer>
    </div>
  )
}
