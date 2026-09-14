import { MdIcon } from './MdIcon'
import { ActionButton } from './ActionButton'
import { FlattenGuardCounter } from './FlattenGuardCounter'
import { useDropdown, DropdownMenuContainer, DropdownMenuPanel, MenuItem } from './DropdownMenu'
import { IC_ADD } from './MaterialIconPaths'
import { CHECKBOX_CHECKED, CHECKBOX_UNCHECKED } from '@/editor/LinePrefixes'
import {
  SAVE, SAVING, SAVED, NEEDS_FIX, ADD_NOTE,
  DELETE_NOTE, RESTORE_NOTE, NOTE_MENU, COPY_REFERENCE, SHOW_COMPLETED, SHOW_FUTURE, SHOW_ACTIVE, SHOW_HIDDEN,
} from '@/strings'
import styles from './toolbar.module.css'

const IC_UNDO = "M12.5,8c-2.65,0 -5.05,0.99 -6.9,2.6L2,7v9h9l-3.62,-3.62c1.39,-1.16 3.16,-1.88 5.12,-1.88 3.54,0 6.55,2.31 7.6,5.5l2.37,-0.78C21.08,11.03 17.15,8 12.5,8z"
const IC_REDO = "M18.4,10.6C16.55,8.99 14.15,8 11.5,8c-4.65,0 -8.58,3.03 -9.96,7.22L3.9,16c1.05,-3.19 4.05,-5.5 7.6,-5.5 1.95,0 3.73,0.72 5.12,1.88L13,16h9V7l-3.6,3.6z"
const IC_CHECK_CIRCLE = "M12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM10,17l-5,-5 1.41,-1.41L10,14.17l7.59,-7.59L19,8l-9,9z"
const IC_WARNING = "M1,21h22L12,2 1,21zM13,18h-2v-2h2v2zM13,14h-2v-4h2v4z"

export type SaveStatus = 'idle' | 'saving' | 'saved' | 'partial-error'

export interface NoteMenuActions {
  isDeleted?: boolean
  showFuture?: boolean
  showActive?: boolean
  showHidden?: boolean
  onToggleBand?: (band: 'Future' | 'Active' | 'Hidden') => void
  showCompleted: boolean
  onToggleShowCompleted: () => void
  onCopyReference?: () => void
  onDelete?: () => void
  onRestore?: () => void
}

interface NoteStatusBarProps {
  onSave: () => void
  /** Create a new note and open it. Shown as a "+ New note" button beside Save. */
  onNewNote: () => void
  onUndo: () => void
  onRedo: () => void
  canUndo: boolean
  canRedo: boolean
  anyDirty: boolean
  saveStatus: SaveStatus
  needsFix?: boolean
  menu: NoteMenuActions
}

/**
 * The bar directly above the note: Save/Saved status on the left, Undo/Redo and
 * the note (⋮) menu on the right. Mirrors Android's `StatusBar` (top bar). The
 * per-line command controls live in a separate `CommandBar` below this one.
 */
export function NoteStatusBar({
  onSave, onNewNote, onUndo, onRedo, canUndo, canRedo, anyDirty, saveStatus, needsFix, menu: menuActions,
}: NoteStatusBarProps) {
  const { isDeleted, showCompleted, onToggleShowCompleted, onCopyReference, onDelete, onRestore } = menuActions
  const menu = useDropdown()

  const isSaved = !needsFix && !anyDirty &&
    (saveStatus === 'idle' || saveStatus === 'saved')

  return (
    <div className={styles.bar} onMouseDown={(e) => e.preventDefault()}>
      <FlattenGuardCounter />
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

      <ActionButton icon={IC_ADD} label={ADD_NOTE} onClick={onNewNote} />

      <div className={styles.spacer} />

      <button
        className={styles.button}
        onClick={onUndo}
        title="Undo (Ctrl+Z)"
        disabled={!canUndo}
      >
        <MdIcon path={IC_UNDO} />
      </button>
      <button
        className={styles.button}
        onClick={onRedo}
        title="Redo (Ctrl+Y)"
        disabled={!canRedo}
      >
        <MdIcon path={IC_REDO} />
      </button>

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
            {menuActions.onToggleBand && (['Future', 'Active', 'Hidden'] as const).map(band => {
              const shown = band === 'Future' ? menuActions.showFuture : band === 'Active' ? menuActions.showActive : menuActions.showHidden
              return <MenuItem key={band}
                icon={(shown ?? true) ? CHECKBOX_CHECKED.trim() : CHECKBOX_UNCHECKED.trim()}
                label={band === 'Future' ? SHOW_FUTURE : band === 'Active' ? SHOW_ACTIVE : SHOW_HIDDEN}
                onClick={() => { menu.close(); menuActions.onToggleBand!(band) }} />
            })}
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
                    icon={'↩'}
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
