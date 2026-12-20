import {
  collection,
  doc,
  query,
  orderBy,
  limit as fsLimit,
  startAfter,
  type Firestore,
  type QueryConstraint,
} from 'firebase/firestore'
import { getDocsRecorded } from './firestoreIo'

/**
 * One occurrence's history record — the minimal, out-of-tree snapshot a task
 * line writes when it rolls to its next occurrence (of
 * `docs/unified-schedule.md`). Only the queryable essentials are stored.
 */
export interface LineHistoryEntry {
  branchId: string
  /** The occurrence anchor (its due instant) in epoch ms — encodes the doc id and orders paging. */
  anchorMs: number
  /** The resolution glyph at roll time (`☐`/`☑`/`▣`/`⊘`), or null. */
  glyph: string | null
  /** The occurrence's `.due` value (zone-less ISO wall-clock), or null. */
  due: string | null
  /** The `.resolved_at` timestamp (ISO), or null if the occurrence was never resolved. */
  resolvedAt: string | null
}

const ANCHOR_PAD = 16

/**
 * The occurrence doc id: the anchor epoch-ms, zero-padded so it is deterministic —
 * same `(branchId, anchor)` → same id → an idempotent append that dedups a re-run.
 * Pages order by the stored `anchorMs` field (automatic single-field index), not by
 * `__name__`: the Firestore emulator rejects descending key scans, which the
 * newest-first ghost read needs.
 */
export function occurrenceId(anchorMs: number): string {
  if (!Number.isInteger(anchorMs) || anchorMs < 0) {
    throw new Error(`anchorMs must be a non-negative integer, got ${anchorMs}`)
  }
  return String(anchorMs).padStart(ANCHOR_PAD, '0')
}

/**
 * The occurrence codec — the ONE definition of where an occurrence doc lives and what it holds.
 * The save batch writes through it and `readPage` reads through it. `userId` is a security field
 * (the ownership rule), not part of the domain entry; null fields are omitted.
 * Mirrors Android `LineHistoryRepository.occurrenceRef` / `toDoc` / `fromDoc`.
 */
export function occurrenceRef(db: Firestore, branchId: string, anchorMs: number) {
  return doc(db, 'lineHistory', branchId, 'occurrences', occurrenceId(anchorMs))
}

export function occurrenceToDoc(entry: LineHistoryEntry, userId: string): Record<string, unknown> {
  const data: Record<string, unknown> = { userId, branchId: entry.branchId, anchorMs: entry.anchorMs }
  if (entry.glyph !== null) data.glyph = entry.glyph
  if (entry.due !== null) data.due = entry.due
  if (entry.resolvedAt !== null) data.resolvedAt = entry.resolvedAt
  return data
}

export function occurrenceFromDoc(data: Partial<LineHistoryEntry>, branchId: string): LineHistoryEntry {
  return {
    branchId: data.branchId ?? branchId,
    anchorMs: data.anchorMs ?? 0,
    glyph: data.glyph ?? null,
    due: data.due ?? null,
    resolvedAt: data.resolvedAt ?? null,
  }
}

/**
 * Out-of-tree, per-`branchId`, line-occurrence history. **Never
 * hydrated with the note** — fetched only branch-by-branch, paged. Stored at the
 * TOP LEVEL, keyed by branchId (`lineHistory/{branchId}/occurrences/{occurrenceId}`),
 * parallel to `notes` — history belongs to the line it is a history of, not to a
 * user path. Each occurrence carries a `userId` field so the security rule enforces
 * ownership against the doc (no billed `get()` of the parent note) — see the
 * `lineHistory` rule in `firestore.rules`.
 *
 * Only save batches write history (with the branch advance, through `occurrenceToDoc`); reversing completion deletes the newest record in the same branch save. This class only reads.
 * Mirrors Android `LineHistoryRepository`.
 */
export class LineHistoryRepository {
  private db: Firestore | null = null

  attach(db: Firestore): void {
    this.db = db
  }

  detach(): void {
    this.db = null
  }

  /** Holds no account data; see firebase/bootstrap clearAccountData. */
  clearAccount(): void {
    this.detach()
  }

  private requireDb(): Firestore {
    if (!this.db) throw new Error('LineHistoryRepository not attached')
    return this.db
  }

  private occurrencesCollection(branchId: string) {
    return collection(this.requireDb(), 'lineHistory', branchId, 'occurrences')
  }

  /**
   * One page of a branch's history, ordered by anchor ascending. Pass the last
   * page's final `anchorMs` as `afterAnchorMs` to fetch the next page.
   */
  async readPage(branchId: string, pageSize: number, afterAnchorMs: number | null = null, newestFirst = false): Promise<LineHistoryEntry[]> {
    const col = this.occurrencesCollection(branchId)
    const constraints: QueryConstraint[] = [orderBy('anchorMs', newestFirst ? 'desc' : 'asc'), fsLimit(pageSize)]
    if (afterAnchorMs !== null) constraints.push(startAfter(afterAnchorMs))
    const snap = await getDocsRecorded('LineHistoryRepo.readPage', query(col, ...constraints))
    return snap.docs.map((d) => occurrenceFromDoc(d.data() as Partial<LineHistoryEntry>, branchId))
  }
}

/**
 * Singleton; `attach(db)` on Firestore-lifecycle bootstrap (wired in, alongside the writer).
 */
export const lineHistoryRepo = new LineHistoryRepository()
