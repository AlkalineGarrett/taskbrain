/**
 * Guard against the recurring, non-deterministic "flatten" corruption: a note whose
 * whole tree collapses to the top level (every line reparented to the root, all
 * nesting lost). We detect it at the boundaries (save / live editor op / load),
 * refuse to persist it, and record a diagnostic.
 *
 * Trigger predicate: a "parent" is any line that has >= 1 child, i.e. any branchId
 * referenced as some line's normalized parent (the ROOT line counts — it is the
 * note's first content line and has children). Fire when:
 *   distinctParents(before) >= 2  AND  distinctParents(after) <= 1
 * i.e. the note had real nesting (root + >=1 deeper parent) and is now flat.
 *
 * Worked example — `parent -> child -> grandchild` (only 3 lines): normalized
 * parents are `[null, parent, child]`, so distinctParents = {parent, child} = 2 and
 * it fires. The minimal `[parent, child]` (no grandchild) is {parent} = 1 and does
 * NOT fire (already flat).
 *
 * Cross-platform mirror: app/.../data/FlattenGuard.kt.
 */
import type { NoteLine } from './Note'
import { structuralSignature } from './Note'

export type FlattenContext = 'SAVE' | 'EDIT_OP' | 'LOAD'

export interface FlattenDetection {
  noteId: string
  context: FlattenContext
  beforeParentCount: number
  afterParentCount: number
  beforeDump: string
  afterDump: string
}

/** Per-line normalized parent branchId (null = root / parentless), same normalization as structuralSignature. */
export function normalizedParents(lines: NoteLine[]): Array<string | null> {
  return structuralSignature(lines).map(([, parent]) => parent)
}

/** Count of distinct lines that have >= 1 child. */
export function distinctParentCount(normalized: Array<string | null>): number {
  return new Set(normalized.filter((p): p is string => p != null)).size
}

export function isFlatten(before: Array<string | null>, after: Array<string | null>): boolean {
  return distinctParentCount(before) >= 2 && distinctParentCount(after) <= 1
}

/** Distinct parents implied by an edit-session children snapshot: docs with >= 1 child. */
export function parentCountFromChildrenBases(children: Map<string, string[]>): number {
  let n = 0
  for (const kids of children.values()) if (kids.length > 0) n++
  return n
}

// Notes the user has accepted as intentionally flat (dismissed the dialog with
// anything but "close without save"). While accepted, the guard skips the note — no
// dialog, and saves persist it — until it's re-nested or the editor leaves it.
const accepted = new Set<string>()
export function acceptFlatten(noteId: string): void {
  accepted.add(noteId)
}
export function clearAcceptedFlatten(noteId: string): void {
  accepted.delete(noteId)
}
export function isFlattenAccepted(noteId: string): boolean {
  return accepted.has(noteId)
}

/**
 * Detect a flatten directly from before/after normalized parent lists (the live
 * editor-op path). Returns null unless the op collapsed a >= 2-parent structure to flat.
 */
export function detectFromParents(
  before: Array<string | null>,
  after: Array<string | null>,
  noteId: string,
  context: FlattenContext,
  beforeDump?: string,
  afterDump?: string,
): FlattenDetection | null {
  if (!isFlatten(before, after)) return null
  return {
    noteId,
    context,
    beforeParentCount: distinctParentCount(before),
    afterParentCount: distinctParentCount(after),
    beforeDump: beforeDump ?? `  parents: ${[...new Set(before.filter((p): p is string => p != null))].join(',')}`,
    afterDump: afterDump ?? `  parents: ${[...new Set(after.filter((p): p is string => p != null))].join(',')}`,
  }
}

/**
 * Save-boundary detection, comparing per-doc children snapshots. `before` is the
 * edit session's pre-edit baseline (childrenBases); `after` is the save planner's
 * FINAL merged structure (postSaveChildren) — NOT the raw payload, so a legit
 * partial save whose concurrent descendants are re-linked isn't a false positive.
 */
export function detectSaveByChildren(
  before: Map<string, string[]>,
  after: Map<string, string[]>,
  noteId: string,
  beforeDump?: string,
  afterDump?: string,
): FlattenDetection | null {
  const beforeCount = parentCountFromChildrenBases(before)
  const afterCount = parentCountFromChildrenBases(after)
  if (beforeCount < 2 || afterCount > 1) return null
  return {
    noteId,
    context: 'SAVE',
    beforeParentCount: beforeCount,
    afterParentCount: afterCount,
    beforeDump: beforeDump ?? dumpChildren(before),
    afterDump: afterDump ?? dumpChildren(after),
  }
}

/** Per-line forensic dump: index, branchId, both parent encodings, content preview. */
export function dumpNoteLines(lines: NoteLine[]): string {
  if (lines.length === 0) return '  (no lines)'
  return lines
    .map(
      (l, i) =>
        `  [${i}] id=${l.branchId} pIdx=${l.parentIndex ?? '-'} pBid=${l.parentBranchId ?? '-'} ` +
        `'${l.content.replace(/\t/g, '\\t').slice(0, 60)}'`,
    )
    .join('\n')
}

/** Minimal shape of the raw Firestore branch doc this dump needs. */
export interface RawBranchInfo {
  parentId?: string | null
  children?: readonly string[]
  state?: string | null
}

/**
 * Like [dumpNoteLines] but also shows each line's RAW stored branch `parentId` +
 * `children` — the decisive signal for a LOAD flatten. If a line reconstructed with
 * `pBid=root` (flat) while its `rawParentId` points at a DEEPER parent, reconstruction
 * dropped the nesting (a reconstruction / stray-attachment artifact — the note isn't
 * actually flat in Firestore). If `rawParentId=root` too, the stored doc itself is flat
 * (a genuine write-side flatten). `getBranch` reads the store's current raw doc.
 */
export function dumpLinesWithRawBranch(
  lines: NoteLine[],
  getBranch: (id: string) => RawBranchInfo | undefined,
): string {
  if (lines.length === 0) return '  (no lines)'
  return lines
    .map((l, i) => {
      const b = getBranch(l.branchId)
      const raw = b
        ? `rawParentId=${b.parentId ?? 'null'} rawChildren=[${(b.children ?? []).join(',')}]${b.state && b.state !== 'active' ? ` state=${b.state}` : ''}`
        : 'raw=(branch absent from store)'
      return `  [${i}] id=${l.branchId} pBid=${l.parentBranchId ?? '-'} ${raw} ` +
        `'${l.content.replace(/\t/g, '\\t').slice(0, 50)}'`
    })
    .join('\n')
}

export function detectionSummary(d: FlattenDetection): string {
  return `flatten in ${d.context}: ${d.beforeParentCount} parents → ${d.afterParentCount} (note ${d.noteId || '(unsaved)'})`
}

export function detectionDetail(d: FlattenDetection): string {
  return [
    '=== FLATTEN GUARD TRIGGERED ===',
    `context: ${d.context}`,
    `noteId: ${d.noteId || '(unsaved)'}`,
    `distinctParents: before=${d.beforeParentCount} after=${d.afterParentCount}`,
    '--- BEFORE ---',
    d.beforeDump,
    '--- AFTER ---',
    d.afterDump,
    `--- stack ---\n${new Error('flatten').stack ?? '(no stack)'}`,
    '=== END FLATTEN GUARD ===',
  ].join('\n')
}

/** Thrown by planSave when a save would flatten a note; carries the detection for the dialog. */
export class FlattenGuardAbortError extends Error {
  constructor(public readonly detection: FlattenDetection) {
    super(detectionSummary(detection))
    this.name = 'FlattenGuardAbortError'
  }
}

export function dumpChildren(children: Map<string, string[]>): string {
  const rows: string[] = []
  for (const [id, kids] of children) if (kids.length > 0) rows.push(`  ${id} -> ${kids.join(',')}`)
  return rows.length > 0 ? rows.join('\n') : '  (no parents)'
}
