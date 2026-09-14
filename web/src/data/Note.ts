import type { LineHistoryEntry } from './LineHistoryRepository'
import { Timestamp } from 'firebase/firestore'

/**
 * The user-facing whole note. Reconstructed from a root `NoteBranch` plus
 * all of its descendants — what the user perceives as "a note" of one or
 * more lines.
 *
 * - `text` is the joined multi-line content (root branch's selfLine +
 *   every descendant's selfLine, joined with `\n`, with per-depth indents).
 *   Always populated.
 * - `lines` is the per-line projection (each line carries the branchId of
 *   the doc that backs it). `null` when the most recent reconstruction had
 *   to heal a structural issue (orphan ref dropped, stray child appended,
 *   cycle broken). Callers that need the heal-aware signal can also check
 *   `noteStore.notesNeedingFix`.
 *
 * Freshness: `text` advances optimistically via `noteStore.updateNoteText`
 * (in-flight editor writes the save path applies before Firestore confirms).
 * `lines` lags — it is only recomputed by reconstruction, so for a brief
 * window after `updateNoteText` it reflects the previous structural layout.
 * Callers that need the post-edit lines should re-read via the editor's
 * own tracked lines, not via this field.
 *
 * IMPORTANT: Keep in sync with Kotlin Note.kt and docs/schema.md.
 */
export interface Note {
  id: string
  userId: string
  parentId: string | null
  rootId: string | null
  path: string
  text: string
  lines: NoteLine[] | null
  state: string | null
  /** Legacy completed preference, retained for first-open display-settings seeding. */
  showCompleted: boolean
  showActive?: boolean
  showFuture?: boolean
  showHidden?: boolean
  tags: string[]
  onceCache: Record<string, Record<string, unknown>>
  createdAt: Timestamp | null
  updatedAt: Timestamp | null
  deletionBatchId: string | null
  /**
   * Runtime-only marker (NEVER persisted / reconstructed — absent/false off the
   * data layer). True when this `Note` is a synthesized projection produced by a
   * DSL builtin — currently `hopper`, which returns a filtered subset of a real
   * note's lines. The view render path reads it to render the note READ-ONLY (a
   * save over the subset would soft-delete the filtered-out siblings), and Phase
   * 7's boundary-enforced editing will consult it per editor op. See `docs/hopper.md`.
   */
  synthesized?: boolean
}

/**
 * A line within a note tree at save time. [branchId] is always present —
 * a real Firestore document ID allocated when the line is created.
 * The save planner enforces this at runtime; the type system captures it
 * here so upstream paths can't silently produce nulls.
 */
export interface NoteLine {
  /** Save-only occurrence write, committed with the backing branch. */
  historyChange?: { entry: LineHistoryEntry; remove: boolean }

  content: string
  branchId: string
  /**
   * the line's structural parent branchId (immediate parent's head), or
   * null/undefined for the root line. Populated by reconstruction from the stored
   * `parentId` tree; seeds `LineState.parentBranchId` at editor init so depth
   * comes from structure, not tabs.
   */
  parentBranchId?: string | null
  /**
   * flip plumbing: the line's structural parent as an index into the
   * same line array (planSave's `parentOfLine` convention — 0 = note root).
   * Populated by `resolveBranchIds` from the editor's `parentBranchId` chain
   * when the caller supplies it; `undefined` for non-editor callers (RecoverScreen,
   * legacy paths) so `planSave` falls back to the tab derivation for them. Positional
   * so it survives `resolveBranchIds`'s id remap. See `structuralParentIndices`.
   */
  parentIndex?: number
}

/** Shape consumed by `EditorState.initFromNoteLines`. */
export interface EditorLineInput {
  text: string
  branchIds: string[]
  parentBranchId: string | null
}

export function toEditorLines(lines: NoteLine[]): EditorLineInput[] {
  // Reconstruction re-prefixes tabs into `content` for the joined `Note.text`;
  // the editor is tab-free (depth comes from `parentBranchId`), so strip them here.
  return lines.map(l => ({
    text: l.content.replace(/^\t+/, ''),
    branchIds: [l.branchId],
    parentBranchId: l.parentBranchId ?? null,
  }))
}

export function firstLineOf(content: string): string {
  return content.split('\n', 1)[0] ?? ''
}

/** Per line: tab-free text + structural parent (parentBranchId or null). */
export type StructuralSignature = ReadonlyArray<readonly [string, string | null]>

/**
 * Structural fingerprint of a note's lines — the canonical way to decide whether
 * editor content differs from stored/loaded content (dirty / reload / echo
 * suppression). Keys on (tab-free text, `parentBranchId`) per line. See
 * `docs/note-types.md` Anti-pattern 5: comparing joined strings both fires on
 * tab-representation-only differences and misses a structural-only change.
 *
 * The parent is normalized across the sources that encode it differently:
 * reconstruction sets `parentBranchId`; the editor's save payload sets a
 * positional `parentIndex` (0 = note root — so index 0 is the root's branchId for
 * a non-root line, and null for the root line itself). Mirror of the Android
 * `structuralSignature` in `CurrentNoteViewModel.kt`.
 */
export function structuralSignature(lines: NoteLine[]): StructuralSignature {
  return lines.map((line, i) => {
    const parent =
      line.parentBranchId ??
      (line.parentIndex == null || i === 0 ? null : lines[line.parentIndex]?.branchId ?? null)
    return [line.content.replace(/^\t+/, ''), parent] as const
  })
}

/** Structural equality of two signatures (element-wise; order + length matter). */
export function signaturesEqual(a: StructuralSignature, b: StructuralSignature): boolean {
  if (a.length !== b.length) return false
  return a.every((s, i) => {
    const t = b[i]
    return t !== undefined && s[0] === t[0] && s[1] === t[1]
  })
}

/**
 * Project the subtree rooted at `branchId` within `note` into a standalone
 * `Note`, or null if `branchId` isn't a live line of this note's tree.
 *
 * The projection RE-ROOTS the subtree — its top line's `parentBranchId` becomes
 * null so it renders and edits as a note in its own right (depth 0) — while the
 * returned `Note` preserves the branch's REAL `parentId` (its parent in the full
 * tree) and `rootId` (the original root). The save path reads those to graft the
 * subtree back WITHOUT reparenting it to a root; see `docs/hopper.md` and the
 * `branch()` builtin.
 *
 * Pure over `note.lines`: the subtree is the contiguous pre-order run of the
 * branch line plus every descendant (a line is in-subtree iff its parent is).
 * When `branchId` equals the note's own id it returns the whole note re-rooted
 * (so `branch(id: <root>)` ≡ `note(id: <root>)`).
 *
 * Cross-platform mirror: app/.../data/Note.kt (Note.extractSubtree).
 */
export function extractSubtree(note: Note, branchId: string): Note | null {
  const lines = note.lines
  if (!lines) return branchId === note.id ? note : null
  const startIdx = lines.findIndex((l) => l.branchId === branchId)
  if (startIdx < 0) return null
  const realParent = lines[startIdx]!.parentBranchId ?? null
  // Collect the contiguous pre-order run: the branch line + every descendant.
  const subtreeIds = new Set<string>([branchId])
  const raw: NoteLine[] = [lines[startIdx]!]
  for (let i = startIdx + 1; i < lines.length; i++) {
    const line = lines[i]!
    if (line.parentBranchId != null && subtreeIds.has(line.parentBranchId)) {
      raw.push(line)
      subtreeIds.add(line.branchId)
    } else break
  }
  // Re-root (top line's parent → null) AND re-tab: recompute each line's
  // leading-tab indent from its depth WITHIN the subtree, matching the
  // reconstruction convention (tabs = max(0, depth - 1)). Without this the
  // subtree keeps its old deeper indents and `text` disagrees with the editor's
  // recomputed tab form — spuriously dirtying the session.
  const depthByBranch = new Map<string, number>()
  const sub: NoteLine[] = raw.map((line, idx) => {
    const depth = idx === 0 ? 0 : depthByBranch.get(line.parentBranchId!)! + 1
    depthByBranch.set(line.branchId, depth)
    return {
      ...line,
      content: '\t'.repeat(Math.max(0, depth - 1)) + line.content.replace(/^\t+/, ''),
      parentBranchId: idx === 0 ? null : line.parentBranchId,
    }
  })
  return {
    ...note,
    id: branchId,
    text: sub.map((l) => l.content).join('\n'),
    lines: sub,
    parentId: realParent,
    rootId: note.rootId ?? note.id,
  }
}
