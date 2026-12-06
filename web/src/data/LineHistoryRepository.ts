import {
  collection,
  doc,
  getDocs,
  setDoc,
  query,
  orderBy,
  limit as fsLimit,
  startAfter,
  type Firestore,
  type QueryConstraint,
} from 'firebase/firestore'
import type { Auth } from 'firebase/auth'
import { firestoreUsage } from './FirestoreUsage'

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
 * Out-of-tree, per-`branchId`, line-occurrence history. **Never
 * hydrated with the note** — fetched only branch-by-branch, paged. Stored at the
 * TOP LEVEL, keyed by branchId (`lineHistory/{branchId}/occurrences/{occurrenceId}`),
 * parallel to `notes` — history belongs to the line it is a history of, not to a
 * user path. Each occurrence carries a `userId` field so the security rule enforces
 * ownership against the doc (no billed `get()` of the parent note) — see the
 * `lineHistory` rule in `firestore.rules`.
 *
 * Save batches append history with the branch advance; reversing completion deletes the newest record in the same branch save.
 * Mirrors Android `LineHistoryRepository`.
 */
export class LineHistoryRepository {
  private db: Firestore | null = null
  private auth: Auth | null = null

  attach(db: Firestore, auth: Auth): void {
    this.db = db
    this.auth = auth
  }

  detach(): void {
    this.db = null
    this.auth = null
  }

  private requireDb(): Firestore {
    if (!this.db) throw new Error('LineHistoryRepository not attached')
    return this.db
  }

  private requireUserId(): string {
    const uid = this.auth?.currentUser?.uid
    if (!uid) throw new Error('User not signed in')
    return uid
  }

  private occurrencesCollection(branchId: string) {
    return collection(this.requireDb(), 'lineHistory', branchId, 'occurrences')
  }

  /** Idempotent append — re-appending the same `(branchId, anchor)` overwrites the same doc. */
  async append(entry: LineHistoryEntry): Promise<void> {
    const ref = doc(this.occurrencesCollection(entry.branchId), occurrenceId(entry.anchorMs))
    // `userId` is a security field (ownership check in the rule), not part of the domain entry.
    const data: Record<string, unknown> = { userId: this.requireUserId(), branchId: entry.branchId, anchorMs: entry.anchorMs }
    if (entry.glyph !== null) data.glyph = entry.glyph
    if (entry.due !== null) data.due = entry.due
    if (entry.resolvedAt !== null) data.resolvedAt = entry.resolvedAt
    await setDoc(ref, data)
    firestoreUsage.recordWrite('LineHistoryRepo.append', 'SET', 1)
  }

  /**
   * One page of a branch's history, ordered by anchor ascending. Pass the last
   * page's final `anchorMs` as `afterAnchorMs` to fetch the next page.
   */
  async readPage(branchId: string, pageSize: number, afterAnchorMs: number | null = null, newestFirst = false): Promise<LineHistoryEntry[]> {
    const col = this.occurrencesCollection(branchId)
    const constraints: QueryConstraint[] = [orderBy('anchorMs', newestFirst ? 'desc' : 'asc'), fsLimit(pageSize)]
    if (afterAnchorMs !== null) constraints.push(startAfter(afterAnchorMs))
    const snap = await getDocs(query(col, ...constraints))
    firestoreUsage.recordRead('LineHistoryRepo.readPage', 'GET_DOCS', snap.size)
    return snap.docs.map((d) => {
      const x = d.data() as Partial<LineHistoryEntry>
      return {
        branchId: x.branchId ?? branchId,
        anchorMs: x.anchorMs ?? 0,
        glyph: x.glyph ?? null,
        due: x.due ?? null,
        resolvedAt: x.resolvedAt ?? null,
      }
    })
  }
}

/**
 * Singleton; `attach(db, auth)` on Firestore-lifecycle bootstrap (wired in, alongside the writer).
 */
export const lineHistoryRepo = new LineHistoryRepository()
