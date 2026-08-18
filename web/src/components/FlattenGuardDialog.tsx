import { useEffect, useRef, useSyncExternalStore } from 'react'
import { flattenGuardPromptStore } from '@/data/flattenGuardPrompt'
import { acceptFlatten } from '@/data/flattenGuard'
import styles from './ConfirmDialog.module.css'

/**
 * The user-facing flatten-guard dialog: shown when a note's structure would collapse
 * to the top level (all nesting lost). The guard has already refused the write; this
 * asks the user what to do. Subscribes to `flattenGuardPromptStore` so any save site
 * can raise it. Mirror of app/.../ui/currentnote/FlattenGuardDialog.kt.
 *
 * Options by context:
 *  - SAVE: "Save anyway" (persist the flat structure), "Close without save", "Cancel".
 *  - EDIT_OP / LOAD: "Keep editing", "Close without save".
 */
export function FlattenGuardDialog({ onCloseWithoutSave }: { onCloseWithoutSave: () => void }): React.JSX.Element {
  const prompt = useSyncExternalStore(flattenGuardPromptStore.subscribe, flattenGuardPromptStore.getSnapshot)
  const dialogRef = useRef<HTMLDialogElement>(null)
  const open = prompt != null

  useEffect(() => {
    const el = dialogRef.current
    if (!el) return
    if (open && !el.open) el.showModal()
    if (!open && el.open) el.close()
  }, [open])

  const dismiss = () => flattenGuardPromptStore.dismiss()
  // Any dismissal but "close without save" = the user accepts the flat content:
  // suppress further dialogs and let saves persist it for this note.
  const accept = () => {
    if (prompt != null) acceptFlatten(prompt.detection.noteId)
    dismiss()
  }
  const isSave = prompt?.detection.context === 'SAVE'

  return (
    <dialog ref={dialogRef} className={styles.dialog} onClose={dismiss}>
      {prompt != null && (
        <>
          <h3 className={styles.title}>Note would lose all nesting</h3>
          <p className={styles.message}>
            This {isSave ? 'save' : 'change'} would flatten the note — collapsing{' '}
            {prompt.detection.beforeParentCount} nested group(s) into a flat list with no indentation. This may be the
            note-flattening bug. The change has NOT been saved.
          </p>
          <div className={styles.actions}>
            <button
              className={styles.cancelButton}
              onClick={() => {
                dismiss()
                onCloseWithoutSave()
              }}
            >
              Close without save
            </button>
            {isSave ? (
              <>
                <button className={styles.cancelButton} onClick={accept}>
                  Cancel
                </button>
                <button
                  className={`${styles.confirmButton} ${styles.danger}`}
                  onClick={() => {
                    prompt.onSaveAnyway?.()
                    accept()
                  }}
                >
                  Save anyway
                </button>
              </>
            ) : (
              <button className={styles.confirmButton} onClick={accept}>
                Keep editing
              </button>
            )}
          </div>
        </>
      )}
    </dialog>
  )
}
