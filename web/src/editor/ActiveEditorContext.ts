import { createContext, useContext } from 'react'
import type { Note } from '@/data/Note'
import type { NoteMutation } from '@/dsl/runtime/NoteMutation'
import type { EditorController } from './EditorController'
import type { EditorState } from './EditorState'
import type { InlineEditSession } from './InlineEditSession'
import type { InlineSessionManager } from './InlineSessionManager'
import type { UnifiedUndoManager } from './UnifiedUndoManager'

export interface ActiveEditorContextValue {
  /** The controller that command bar buttons should route to. */
  activeController: EditorController
  /** The state that command bar buttons should read from. */
  activeState: EditorState
  /** The currently active inline edit session, if any. */
  activeSession: InlineEditSession | null
  /** Called by a ViewNoteSection when it gains focus. */
  activateSession: (session: InlineEditSession) => void
  /** Called when focus leaves a view section. Returns the old session for saving.
   *  If expectedSession is provided, only deactivates if it matches the current active session
   *  (prevents a blurring section from deactivating a newly-activated sibling). */
  deactivateSession: (expectedSession?: InlineEditSession) => InlineEditSession | null
  /** Notify that the active session's state changed (triggers CommandBar re-render). */
  notifyActiveChange: () => void
  /** Centralized manager for inline edit sessions (eagerly created for all embedded notes). */
  sessionManager: InlineSessionManager
  /** Cross-editor undo coordinator. Cross-editor drag-drop wraps its source-delete
   *  + target-paste in `unifiedUndoManager.withGroup` so one undo reverts both. */
  unifiedUndoManager: UnifiedUndoManager
  /** True while a save batch is in flight. Read by inline reload effects so they
   *  skip while the save is mid-commit — mirrors `useEditor.ts:savingRef` guard
   *  on the main editor's NoteStore listener flow. */
  isSaveInFlight: boolean
  /** Executes a `{button(...)}` tapped inside an EMBEDDED note against THAT note
   *  (main-editor parity — the main editor already runs buttons via
   *  `handleButtonClick`). Provided by `NoteEditorScreen` (which holds
   *  `noteOperations` + `activeNotes`); a `ViewNoteSection` calls it with its own
   *  note and a session-bound `applyMutations` (a `useDirectiveMutations` applier)
   *  so the resulting content mutation lands in the embedded editor. Returns the
   *  action promise so the chip stays grayed until it settles; rejects on failure.
   *  Undefined until the editor lifecycle has `noteOperations`. */
  runViewButton?: (
    embeddedNote: Note,
    sourceText: string,
    applyMutations: (mutations: NoteMutation[]) => void,
  ) => Promise<void>
}

export const ActiveEditorContext = createContext<ActiveEditorContextValue | null>(null)

export function useActiveEditor(): ActiveEditorContextValue {
  const ctx = useContext(ActiveEditorContext)
  if (!ctx) throw new Error('useActiveEditor must be used within an ActiveEditorContext.Provider')
  return ctx
}
