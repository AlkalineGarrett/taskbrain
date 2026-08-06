import { toEditorLines, type NoteLine } from '@/data/Note'
import { noteStore } from '@/data/NoteStore'
import { isSentinelBranchId } from '@/data/BranchIdSentinel'
import type { EditorState } from './EditorState'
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
  savedBaseline: string
  savedBaselineParents: (string | null)[]
  childrenBases: Map<string, string[]>
}

/**
 * The shared editing-session core for BOTH the main editor and the embedded
 * (inline view-directive) editor. Owns the session bookkeeping that used to be
 * reimplemented de-normalized on each surface — and drifted (see
 * `docs/main-vs-inline-editor.md` "Flip-era save/flush parity"): the saved
 * baseline (text + structural `parentBranchId` chain), the 3-way-merge
 * `childrenBases`, dirty detection, the save payload, the created-id remap, and
 * the external-reload body.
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
export class EditSession {
  readonly noteId: string
  readonly editorState: EditorState
  readonly controller: EditorController

  /**
   * The full joined-lines content this session was initialized from /
   * last synced to. Compared against `editorState.text` to compute `isDirty`.
   *
   * **Shape contract**: this MUST be the exact same shape as `editorState.text`
   * — i.e. the TAB-FREE editor form (post-flip the editor encodes depth in
   * `parentBranchId`, not tabs). When syncing against the reconstructed
   * `noteStore.getNote(id).text` (which re-prefixes depth tabs), strip those
   * tabs first (`reloadFrom` routes through `toEditorLines`, which strips them).
   * NEVER set this to `noteStore.getBranch(id).selfLine`, the first-line-only
   * Firestore field — that asymmetry was the 581c5a1 regression. See
   * `InlineSessionManager.test.ts`.
   */
  protected savedBaseline: string
  /**
   * The `parentBranchId` chain at the saved/synced baseline, parallel to
   * `savedBaseline`'s lines. Post-flip, structural edits (indent / unindent /
   * move) change depth via `parentBranchId` and leave the text untouched, so
   * `savedBaseline` (text) alone can't detect them — comparing this too is what
   * makes a reparent register as an unsaved edit instead of an undoable-but-lost
   * one.
   */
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

  /** Update the baseline content after a successful save.
   *  Accepts optional pre-computed content to avoid redundant getText() calls. */
  markSaved(savedContent?: string): void {
    this.savedBaseline = savedContent ?? this.getText()
    this.savedBaselineParents = this.currentParents()
  }

  /** Update the baseline content after an external change was applied to the EditorState. */
  resetBaseline(text: string): void {
    this.savedBaseline = text
    this.savedBaselineParents = this.currentParents()
  }

  /** Capture the clean baseline for the main editor's instant tab-switch cache. */
  snapshotBaseline(): BaselineSnapshot {
    return {
      savedBaseline: this.savedBaseline,
      savedBaselineParents: [...this.savedBaselineParents],
      childrenBases: this.childrenBases,
    }
  }

  /** Restore a baseline captured on switch-away, so an unsaved delta carried in
   *  the tab-switch cache makes this session dirty again on switch-back. */
  adoptBaseline(snapshot: BaselineSnapshot): void {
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
   * is what `matchLinesToIds` Phase 0 uses to detect foreign-tree paste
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
   * Replaces sentinel placeholders with the real Firestore ids the save
   * just allocated, looked up by sentinel id (not by line index) so a
   * mid-save line insert/delete doesn't land the real id on the wrong
   * line. See `docs/line-id-stability-catalog.md` Gap B (D6).
   */
  applyCreatedIds(trackedLines: NoteLine[], createdBranchIds: Map<number, string>): void {
    if (createdBranchIds.size === 0) return
    const sentinelToReal = new Map<string, string>()
    for (const [lineIndex, realId] of createdBranchIds) {
      const tracked = trackedLines[lineIndex]
      if (tracked && isSentinelBranchId(tracked.branchId)) {
        sentinelToReal.set(tracked.branchId, realId)
      }
    }
    this.editorState.replaceSentinelIds(sentinelToReal)
  }

  /**
   * Re-initialize the editor from an authoritative external state (NoteStore
   * reconstruction) and re-anchor the baseline + merge base to it. The single
   * external-reload body shared by the main editor's `subscribeChangedNoteIds`
   * handler and the inline `InlineSessionManager.syncExternalChanges` — so the
   * two can't drift on the reload sequence.
   *
   * Drops the pending-soft-delete tracker (an external reload supersedes any
   * locally-recorded removals; their branchIds are about to be replaced by
   * whatever Firestore says lives on this note) and refreshes `childrenBases`
   * to the just-loaded remote state (mirrors the old `captureLocalBase` /
   * inline base-refresh — without it a later local delete could resurrect a
   * remotely-added child via the stale 3-way merge base).
   */
  reloadFrom(lines: NoteLine[]): void {
    this.controller.resetPendingSoftDeletes()
    this.editorState.initFromNoteLines(toEditorLines(lines), true)
    // Baseline is the tab-free editor shape (what getText() returns), not the
    // tab-bearing Note.text — else isDirty flips permanently true.
    this.savedBaseline = this.getText()
    this.savedBaselineParents = this.currentParents()
    this.childrenBases = noteStore.snapshotChildrenBases(this.noteId)
  }
}
