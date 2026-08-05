export enum CommandType {
  BULLET = 'BULLET',
  CHECKBOX = 'CHECKBOX',
  INDENT = 'INDENT',
  UNINDENT = 'UNINDENT',
  MOVE = 'MOVE',
  OTHER = 'OTHER',
}

export interface UndoSnapshot {
  lineContents: string[]
  lineBranchIds: string[][]
  /**
   * Per-line structural parent (`LineState.parentBranchId`) at capture time.
   * Restored directly — depth no longer lives in `lineContents` tabs (Phase 6).
   */
  lineParentBranchIds: (string | null)[]
  /**
   * Stable id (`LineState.effectiveId`) of the focused line. Primary on restore.
   * `focusedLineIndex` is the positional fallback: a line with no branchId yet
   * carries a `tempId` effectiveId, and restore mints fresh tempIds, so such an
   * id won't resolve in the rebuilt list — then the clamped index is used.
   */
  focusedLineId: string
  focusedLineIndex: number
  cursorPosition: number
}

/**
 * Undo/redo history manager for the editor.
 * Line-level granularity with command grouping.
 */
export class UndoManager {
  private undoStack: UndoSnapshot[] = []
  private redoStack: UndoSnapshot[] = []

  private baselineSnapshot: UndoSnapshot | null = null
  private isAtBaseline = false

  private pendingSnapshot: UndoSnapshot | null = null
  // Grouping key is the line's stable id (effectiveId), not its index — so
  // continued editing of the same line stays one undo group across a reorder,
  // and edits to a different line that lands at the old index aren't folded in.
  private editingLineId: string | null = null
  private lastCommandType: CommandType | null = null
  private lastMoveLineRange: [number, number] | null = null
  private hasUncommittedChanges = false
  private _stateVersion = 0
  private suppressCallbacks = false

  /** Whether this editor has uncommitted changes. Exposed for UnifiedUndoManager. */
  get currentHasUncommittedChanges(): boolean { return this.hasUncommittedChanges }

  /** Callback fired when a new undo entry is committed (not during undo/redo). */
  onEntryPushed: (() => void) | null = null

  /** Callback fired when the redo stack is cleared (not during undo/redo). */
  onRedoCleared: (() => void) | null = null

  private readonly maxHistorySize: number

  constructor(maxHistorySize = 50) {
    this.maxHistorySize = maxHistorySize
  }

  get stateVersion(): number {
    return this._stateVersion
  }

  private notifyStateChanged(): void {
    this._stateVersion++
  }

  markContentChanged(): void {
    if (this.pendingSnapshot != null && !this.hasUncommittedChanges) {
      this.hasUncommittedChanges = true
      this.clearRedoStack()
      this.notifyStateChanged()
    }
  }

  get canUndo(): boolean {
    return (
      this.undoStack.length > 0 ||
      this.hasUncommittedChanges ||
      (this.baselineSnapshot != null && !this.isAtBaseline)
    )
  }

  get canRedo(): boolean {
    return this.redoStack.length > 0
  }

  private captureSnapshot(lines: { text: string; branchIds?: string[]; parentBranchId?: string | null }[], focusedLineIndex: number): UndoSnapshot {
    const focusedLine = lines[focusedLineIndex] as
      { text: string; cursorPosition: number; branchIds?: string[]; effectiveId?: string } | undefined
    return {
      lineContents: lines.map((l) => l.text),
      lineBranchIds: lines.map((l) => l.branchIds ?? []),
      lineParentBranchIds: lines.map((l) => l.parentBranchId ?? null),
      focusedLineId: focusedLine?.effectiveId ?? focusedLine?.branchIds?.[0] ?? '',
      focusedLineIndex,
      cursorPosition: focusedLine?.cursorPosition ?? 0,
    }
  }

  /** The focused line's stable id, used as the editing-line grouping key. */
  private focusedIdOf(lines: { text: string; branchIds?: string[] }[], focusedLineIndex: number): string {
    const line = lines[focusedLineIndex] as { branchIds?: string[]; effectiveId?: string } | undefined
    return line?.effectiveId ?? line?.branchIds?.[0] ?? ''
  }

  setBaseline(lines: { text: string; cursorPosition: number }[], focusedLineIndex: number): void {
    this.baselineSnapshot = this.captureSnapshot(lines, focusedLineIndex)
    this.isAtBaseline = true
    this.notifyStateChanged()
  }

  beginEditingLine(
    lines: { text: string; cursorPosition: number }[],
    focusedLineIndex: number,
    lineId: string,
  ): void {
    if (this.editingLineId !== lineId) {
      this.pendingSnapshot = this.captureSnapshot(lines, focusedLineIndex)
      this.editingLineId = lineId
    }
    this.lastCommandType = null
    this.lastMoveLineRange = null
  }

  commitPendingUndoState(
    lines: { text: string; cursorPosition: number }[],
    focusedLineIndex: number,
  ): void {
    const pending = this.pendingSnapshot
    if (!pending) return
    const currentSnapshot = this.captureSnapshot(lines, focusedLineIndex)

    if (snapshotsDiffer(pending, currentSnapshot)) {
      this.pushUndo(pending)
      this.clearRedoStack()
    }

    this.pendingSnapshot = null
    this.editingLineId = null
    this.lastCommandType = null
    this.lastMoveLineRange = null
    this.hasUncommittedChanges = false
  }

  prepareForStructuralChange(
    lines: { text: string; cursorPosition: number }[],
    focusedLineIndex: number,
  ): void {
    const pending = this.pendingSnapshot
    const currentSnapshot = this.captureSnapshot(lines, focusedLineIndex)

    if (pending && snapshotsDiffer(pending, currentSnapshot)) {
      this.pushUndo(pending)
      this.clearRedoStack()
    }

    this.pendingSnapshot = currentSnapshot
    this.editingLineId = this.focusedIdOf(lines, focusedLineIndex)
    this.lastCommandType = null
    this.hasUncommittedChanges = false
  }

  continueAfterStructuralChange(newLineId: string): void {
    this.editingLineId = newLineId
    // A structural change (split/merge) is itself an undoable edit relative to the
    // pending pre-change snapshot — surface it via canUndo immediately, instead of
    // only after the user's next keystroke. Subsequent typing groups into the same
    // entry (markContentChanged no-ops once already flagged).
    this.markContentChanged()
  }

  captureStateBeforeChange(
    lines: { text: string; cursorPosition: number }[],
    focusedLineIndex: number,
  ): void {
    this.commitPendingUndoState(lines, focusedLineIndex)
    this.pushUndo(this.captureSnapshot(lines, focusedLineIndex))
    this.clearRedoStack()
  }

  recordCommand(
    lines: { text: string; cursorPosition: number }[],
    focusedLineIndex: number,
    type: CommandType,
  ): boolean {
    let shouldCommit: boolean

    switch (type) {
      case CommandType.BULLET:
      case CommandType.CHECKBOX:
        shouldCommit = true
        break
      case CommandType.INDENT:
      case CommandType.UNINDENT:
        shouldCommit = this.lastCommandType !== CommandType.INDENT &&
          this.lastCommandType !== CommandType.UNINDENT
        break
      default:
        shouldCommit = true
    }

    if (shouldCommit) {
      this.commitPendingUndoState(lines, focusedLineIndex)
      this.pendingSnapshot = this.captureSnapshot(lines, focusedLineIndex)
      this.editingLineId = this.focusedIdOf(lines, focusedLineIndex)
    }

    this.lastCommandType = type
    return shouldCommit
  }

  commitAfterCommand(
    lines: { text: string; cursorPosition: number }[],
    focusedLineIndex: number,
    type: CommandType,
  ): void {
    if (type === CommandType.BULLET || type === CommandType.CHECKBOX) {
      const pending = this.pendingSnapshot
      if (pending) {
        this.pushUndo(pending)
        this.clearRedoStack()
        this.pendingSnapshot = null
        this.editingLineId = null
      }
    }
    void lines
    void focusedLineIndex
  }

  recordMoveCommand(
    lines: { text: string; cursorPosition: number }[],
    focusedLineIndex: number,
    newRange: [number, number],
  ): boolean {
    const isSameGroup =
      this.lastCommandType === CommandType.MOVE &&
      this.lastMoveLineRange != null &&
      this.lastMoveLineRange[0] === newRange[0] &&
      this.lastMoveLineRange[1] === newRange[1]

    if (!isSameGroup) {
      this.commitPendingUndoState(lines, focusedLineIndex)
      this.pendingSnapshot = this.captureSnapshot(lines, focusedLineIndex)
      this.editingLineId = this.focusedIdOf(lines, focusedLineIndex)
    }

    this.lastMoveLineRange = newRange
    this.lastCommandType = CommandType.MOVE
    return !isSameGroup
  }

  updateMoveRange(newRange: [number, number]): void {
    this.lastMoveLineRange = newRange
  }

  undo(
    lines: { text: string; cursorPosition: number }[],
    focusedLineIndex: number,
  ): UndoSnapshot | null {
    this.suppressCallbacks = true
    try {
      this.commitPendingUndoState(lines, focusedLineIndex)

      if (this.undoStack.length === 0 && (this.baselineSnapshot == null || this.isAtBaseline)) {
        return null
      }

      let targetSnapshot: UndoSnapshot
      if (this.undoStack.length > 0) {
        targetSnapshot = this.undoStack.pop()!
        if (this.undoStack.length === 0 && this.baselineSnapshot != null) {
          this.isAtBaseline = true
        }
      } else {
        this.isAtBaseline = true
        targetSnapshot = this.baselineSnapshot!
      }

      const currentSnapshot = this.captureSnapshot(lines, focusedLineIndex)
      if (snapshotsDiffer(currentSnapshot, targetSnapshot)) {
        this.redoStack.push(currentSnapshot)
      }
      this.notifyStateChanged()

      return targetSnapshot
    } finally {
      this.suppressCallbacks = false
    }
  }

  redo(
    lines: { text: string; cursorPosition: number }[],
    focusedLineIndex: number,
  ): UndoSnapshot | null {
    this.suppressCallbacks = true
    try {
      // Reset any pending-edit state so the post-redo beginEditingLine
      // captures a fresh snapshot of the new state — without this, a stale
      // pendingSnapshot from before the redo would be reused as the undo
      // target for subsequent typing.
      this.commitPendingUndoState(lines, focusedLineIndex)

      if (this.redoStack.length === 0) return null

      const currentSnapshot = this.captureSnapshot(lines, focusedLineIndex)
      this.pushUndo(currentSnapshot)

      const snapshot = this.redoStack.pop()!
      this.notifyStateChanged()
      return snapshot
    } finally {
      this.suppressCallbacks = false
    }
  }

  private pushUndo(snapshot: UndoSnapshot): void {
    this.undoStack.push(snapshot)
    this.isAtBaseline = false
    while (this.undoStack.length > this.maxHistorySize) {
      this.undoStack.shift()
    }
    this.notifyStateChanged()
    if (!this.suppressCallbacks) this.onEntryPushed?.()
  }

  clearRedoStack(): void {
    if (this.redoStack.length > 0) {
      this.redoStack.length = 0
      this.notifyStateChanged()
      if (!this.suppressCallbacks) this.onRedoCleared?.()
    }
  }

  reset(): void {
    this.undoStack.length = 0
    this.redoStack.length = 0
    this.baselineSnapshot = null
    this.isAtBaseline = false
    this.pendingSnapshot = null
    this.editingLineId = null
    this.lastCommandType = null
    this.lastMoveLineRange = null
    this.hasUncommittedChanges = false
    this.notifyStateChanged()
  }

  // --- Persistence ---

  exportState(): UndoManagerState {
    return {
      undoStack: [...this.undoStack],
      redoStack: [...this.redoStack],
      baselineSnapshot: this.baselineSnapshot,
      isAtBaseline: this.isAtBaseline,
      hasUncommittedChanges: this.hasUncommittedChanges,
    }
  }

  importState(state: UndoManagerState): void {
    this.undoStack = [...state.undoStack]
    this.redoStack = [...state.redoStack]
    this.baselineSnapshot = state.baselineSnapshot
    this.isAtBaseline = state.isAtBaseline
    this.hasUncommittedChanges = state.hasUncommittedChanges
    this.pendingSnapshot = null
    this.editingLineId = null
    this.lastCommandType = null
    this.lastMoveLineRange = null
    this.notifyStateChanged()
  }
}

export interface UndoManagerState {
  undoStack: UndoSnapshot[]
  redoStack: UndoSnapshot[]
  baselineSnapshot: UndoSnapshot | null
  isAtBaseline: boolean
  hasUncommittedChanges: boolean
}

function arraysEqual<T>(a: T[], b: T[]): boolean {
  if (a.length !== b.length) return false
  for (let i = 0; i < a.length; i++) {
    if (a[i] !== b[i]) return false
  }
  return true
}

/**
 * Whether two snapshots represent a meaningful difference. Phase 6: indent /
 * unindent change ONLY `lineParentBranchIds` (depth left the text), so comparing
 * `lineContents` alone would treat a reparent as a no-op and silently drop it
 * from undo history. Compare both content and structure.
 */
function snapshotsDiffer(a: UndoSnapshot, b: UndoSnapshot): boolean {
  return (
    !arraysEqual(a.lineContents, b.lineContents) ||
    !arraysEqual(a.lineParentBranchIds, b.lineParentBranchIds)
  )
}
