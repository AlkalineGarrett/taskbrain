import { sortCompletedToBottomIndexed, toTabIndentedTexts } from './CompletedLineUtils'
import { toEditorLines, type NoteLine } from '@/data/Note'
import { noteStore } from '@/data/NoteStore'
import type { EditorState, SavedLinesSnapshot } from './EditorState'
import type { EditorController } from './EditorController'

/**
 * A captured baseline — the clean reference the session compares against for
 * dirty detection, plus its 3-way-merge base. The main editor's instant
 * tab-switch cache snapshots this on switch-away and re-adopts it on
 * switch-back, so an unsaved delta (editor content ≠ baseline) survives the
 * switch and `isDirty` stays true (a plain "dirty=true" bool can't reconstruct
 * the baseline once the flag-based mechanism is gone).
 */
export interface BaselineSnapshot {
  savedBaselineIds?: string[]
  savedBaseline: string
  savedBaselineParents: (string | null)[]
  childrenBases: Map<string, string[]>
}

/**
 * The shared editing-session core for BOTH the main editor and the embedded (inline view-directive) editor.
 *
 * A session wraps an already-initialized [editorState] + [controller]; the
 * baseline is captured from whatever's currently in [editorState] at
 * construction. Callers that build the editor from note lines must initialize it
 * BEFORE constructing the session (the inline session does this with locals
 * before `super(...)`; the main editor loads then constructs).
 *
 * `InlineEditSession` extends this, adding directive-expansion + hidden-index
 * ergonomics. The main editor holds a plain `EditSession`.
 */

/** See `EditSession.beginSave`. */
export interface SaveSnapshot {
  readonly text: string
  readonly parents: readonly (string | null)[]
  readonly ids: readonly string[]
  readonly saved: SavedLinesSnapshot
}

export class EditSession {
  readonly noteId: string
  readonly editorState: EditorState
  readonly controller: EditorController

  /**
   * The full joined-lines content this session was initialized from /
   * last synced to. Compared against `editorState.text` to compute `isDirty`.
   *
   * When syncing against the reconstructed `noteStore.getNote(id).text` (which re-prefixes depth tabs), strip
   * those tabs first (`reloadFrom` routes through `toEditorLines`, which strips them).
   */
  protected savedBaseline: string
  /**
   * The `parentBranchId` chain at the saved/synced baseline, parallel to `savedBaseline`'s lines.
   */
  protected savedBaselineIds: string[]
  protected savedBaselineParents: (string | null)[]
  /**
   * `children` snapshots captured at session start, keyed by id for
   * the root and every live descendant. Anchors the 3-way merge in
   * NoteRepository.planSave at every depth. Refreshed after each save via
   * [refreshChildrenBase] and on external reload via [reloadFrom].
   */
  protected childrenBases: Map<string, string[]>

  constructor(noteId: string, editorState: EditorState, controller: EditorController) {
    this.noteId = noteId
    this.editorState = editorState
    this.controller = controller
    this.childrenBases = noteStore.snapshotChildrenBases(noteId)
    this.savedBaseline = this.getText()
    this.savedBaselineParents = this.currentParents()
    this.savedBaselineIds = this.editorState.lines.map(line => line.effectiveId)
    editorState.onBandDisplayOrderChanged = (now, zone) => {
      const texts = this.savedBaseline.split('\n')
      const tabbed = toTabIndentedTexts(texts.map((text, i) => ({
        text, branchIds: [this.savedBaselineIds[i]!], parentBranchId: this.savedBaselineParents[i] ?? null,
      })))
      const permutation = sortCompletedToBottomIndexed(tabbed, now, zone)
      this.savedBaseline = permutation.map(i => texts[i]!).join('\n')
      this.savedBaselineParents = permutation.map(i => this.savedBaselineParents[i] ?? null)
      this.savedBaselineIds = permutation.map(i => this.savedBaselineIds[i]!)
    }

  }

  getChildrenBases(): Map<string, string[]> {
    return this.childrenBases
  }

  /**
   * Refresh from the just-committed save's own post-write state. Reading
   * from `noteStore.snapshotChildrenBases` here would race the Firestore
   * listener echo: rawNotes may not yet reflect the save, leaving a stale
   * base that causes the next save's 3-way merge to re-add removed items.
   */
  refreshChildrenBase(postSaveChildren: Map<string, string[]>): void {
    this.childrenBases = postSaveChildren
  }

  get isDirty(): boolean {
    if (this.editorState.occurrenceReversals.size || this.editorState.historyChanges.size) return true
    if (this.getText() !== this.savedBaseline) return true
    // Structural edits (indent/unindent/move) change parentBranchId, not text.
    const cur = this.currentParents()
    const base = this.savedBaselineParents
    if (cur.length !== base.length) return true
    return cur.some((p, i) => p !== base[i])
  }

  /** The current parentBranchId chain, parallel to getText()'s lines. */
  protected currentParents(): (string | null)[] {
    return this.editorState.lines.map((l) => l.parentBranchId)
  }

  /** Snapshot of the content last loaded/saved — used by external-change
   *  reload logic to decide whether the session is in sync with NoteStore. */
  getSavedBaseline(): string {
    return this.savedBaseline
  }

  /**
   * Everything a save persists, captured in one synchronous step BEFORE the save's await. Edits
   * made while the save is in flight are not in it, so `markSaved` leaves them dirty instead of
   * recording them as saved.
   */
  beginSave(): SaveSnapshot {
    return {
      text: this.getText(),
      parents: this.currentParents(),
      ids: this.editorState.lines.map(line => line.effectiveId),
      saved: this.editorState.captureSavedLines(),
    }
  }

  /** Record `snapshot` (taken by `beginSave` before the save's await) as saved. Default: the
   *  current state, for synchronous callers that just wrote it. */
  markSaved(snapshot: SaveSnapshot = this.beginSave()): void {
    this.savedBaseline = snapshot.text
    this.savedBaselineParents = [...snapshot.parents]
    this.savedBaselineIds = [...snapshot.ids]
    // Every saved line now has a doc — record its ids so identity logic (merge
    // head-selection, hopper, cut-reclaim) treats them as saved.
    this.editorState.markLinesSaved(snapshot.saved)
  }

  /** Update the baseline content after an external change was applied to the EditorState. */
  resetBaseline(text: string): void {
    this.savedBaseline = text
    this.savedBaselineParents = this.currentParents()
    this.savedBaselineIds = this.editorState.lines.map(line => line.effectiveId)
  }

  /** Capture the clean baseline for the main editor's instant tab-switch cache. */
  snapshotBaseline(): BaselineSnapshot {
    return {
      savedBaselineIds: [...this.savedBaselineIds],
      savedBaseline: this.savedBaseline,
      savedBaselineParents: [...this.savedBaselineParents],
      childrenBases: this.childrenBases,
    }
  }

  /** Restore a baseline captured on switch-away, so an unsaved delta carried in
   *  the tab-switch cache makes this session dirty again on switch-back. */
  adoptBaseline(snapshot: BaselineSnapshot): void {
    this.savedBaselineIds = snapshot.savedBaselineIds ?? this.editorState.lines.map(line => line.effectiveId)
    this.savedBaseline = snapshot.savedBaseline
    this.savedBaselineParents = snapshot.savedBaselineParents
    this.childrenBases = snapshot.childrenBases
  }

  /** Returns the serialized (tab-free) editor content. Empty lines round-trip
   * as their own docs now, so no trailing-empty stripping is needed. */
  getText(): string {
    return this.editorState.text
  }

  /**
   * Per-line head branchIds, parallel to `getText()`'s lines. The head id
   * is what `matchLinesToIds` uses to detect foreign-tree paste
   * lines (carrying the source session's real id) and preserve them
   * through save instead of re-allocating a fresh doc.
   */
  getEditorBranchIds(): (string | null)[] {
    return this.editorState.lines.map((l) => l.branchIds[0] ?? null)
  }

  /**
   * Save payload for this session — delegates to the shared
   * [EditorState.toTrackedLines] so the main editor and inline sessions can
   * never drift on payload construction. Pins line 0 to this session's [noteId].
   */
  getTrackedLines(): NoteLine[] {
    return this.editorState.toTrackedLines(this.noteId)
  }

  /**
   * Re-initialize the editor from an authoritative external state (NoteStore
   * reconstruction) and re-anchor the baseline + merge base to it. The single
   * external-reload body shared by the main editor's `subscribeChangedNoteIds`
   * handler and the inline `InlineSessionManager.syncExternalChanges` — so the
   * two can't drift on the reload sequence.
   */
  reloadFrom(lines: NoteLine[]): void {
    this.controller.resetPendingSoftDeletes()
    this.editorState.initFromNoteLines(toEditorLines(lines), true)
    // Baseline is the tab-free editor shape (what getText() returns), not the
    // tab-bearing Note.text — else isDirty flips permanently true.
    this.savedBaseline = this.getText()
    this.savedBaselineParents = this.currentParents()
    this.savedBaselineIds = this.editorState.lines.map(line => line.effectiveId)
    this.childrenBases = noteStore.snapshotChildrenBases(this.noteId)
  }
}
