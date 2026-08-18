/**
 * Persistent diagnostic store for flatten-guard occurrences. Successor to the
 * deleted `ContentGuardFailureStore`; unlike that (debug-only diagnostics) this is a
 * LIVE user-facing guard, so it records in all builds and drives a status-bar
 * counter + user dialog.
 *
 * Detections for the same note within `DEDUP_WINDOW_MS` collapse into one record with
 * an occurrence count (one user action fires the guard several times — live op, then
 * save + echo). Bounded to `MAX_RECORDS`; oldest dropped first. localStorage-backed so
 * records survive reloads and can be copied from the Admin page later.
 *
 * Cross-platform mirror: app/.../data/FlattenGuardStore.kt — keep the record model
 * and clipboard format in sync.
 */
import type { FlattenDetection } from './flattenGuard'
import { detectionDetail, detectionSummary } from './flattenGuard'

export interface FlattenGuardRecord {
  id: string
  timestamp: number
  noteId: string
  context: string
  summary: string
  detail: string
  occurrences: number
  lastSeen: number
}

const STORAGE_KEY = 'flattenGuardFailures'
const MAX_RECORDS = 200
// One user action (an unindent, then its save + echo) fires the guard several times
// for the same note within a moment. Collapse detections for the same note seen
// within this window into one record + an occurrence count.
const DEDUP_WINDOW_MS = 5000

class FlattenGuardStore {
  private records: FlattenGuardRecord[] = []
  private listeners = new Set<() => void>()
  private loaded = false
  private seq = 0

  private ensureLoaded(): void {
    if (this.loaded) return
    this.loaded = true
    if (typeof localStorage === 'undefined') return
    try {
      const raw = localStorage.getItem(STORAGE_KEY)
      if (raw) {
        const arr = JSON.parse(raw) as FlattenGuardRecord[]
        this.records = arr.map((r) => ({ ...r, occurrences: r.occurrences ?? 1, lastSeen: r.lastSeen ?? r.timestamp }))
      }
    } catch {
      // Corrupt payload — start fresh; diagnostic data only.
    }
  }

  private persist(): void {
    if (typeof localStorage === 'undefined') return
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify(this.records))
    } catch {
      // Quota or serialization failure — ignore; diagnostic only.
    }
  }

  /** Record a detected flatten. */
  recordDetection(detection: FlattenDetection): void {
    this.record(detection.noteId, detection.context, detectionSummary(detection), detectionDetail(detection))
  }

  record(noteId: string, context: string, summary: string, detail: string): void {
    this.ensureLoaded()
    const now = Date.now()
    // Same-trigger dedup: a recent record for the same note bumps its occurrence
    // count instead of adding a duplicate (see DEDUP_WINDOW_MS).
    for (let i = this.records.length - 1; i >= 0; i--) {
      const r = this.records[i]!
      if (r.noteId === noteId && now - r.lastSeen <= DEDUP_WINDOW_MS) {
        r.occurrences++
        r.lastSeen = now
        this.persist()
        return
      }
    }
    const id = `${now}-${this.seq++}`
    if (this.records.length >= MAX_RECORDS) this.records.shift()
    this.records.push({ id, timestamp: now, noteId, context, summary, detail, occurrences: 1, lastSeen: now })
    // eslint-disable-next-line no-console
    console.error(
      `[flatten-guard] flatten guard fired (note ${noteId || '(unsaved)'}, ${context}): ${summary} — see Admin → Flatten failures`,
    )
    this.persist()
    this.notify()
  }

  get count(): number {
    this.ensureLoaded()
    return this.records.length
  }

  /** Newest first. */
  getAll(): FlattenGuardRecord[] {
    this.ensureLoaded()
    return [...this.records].reverse()
  }

  clear(): void {
    this.ensureLoaded()
    this.records = []
    this.persist()
    this.notify()
  }

  formatForClipboard(): string {
    const all = this.getAll()
    if (all.length === 0) return 'No flatten guard failures recorded.'
    const lines: string[] = [`Flatten guard failures — ${all.length} recorded (platform: web)`, '='.repeat(56)]
    all.forEach((r, i) => {
      lines.push('')
      const occ = r.occurrences > 1 ? `  x${r.occurrences} (last ${new Date(r.lastSeen).toISOString()})` : ''
      lines.push(`[${i + 1}] ${new Date(r.timestamp).toISOString()}  [${r.context}]  noteId=${r.noteId || '(unsaved)'}${occ}`)
      lines.push(r.summary)
      lines.push(r.detail)
    })
    return lines.join('\n')
  }

  // --- reactive subscription (stable arrow identity for useSyncExternalStore) ---
  subscribe = (cb: () => void): (() => void) => {
    this.listeners.add(cb)
    return () => {
      this.listeners.delete(cb)
    }
  }

  getSnapshot = (): number => this.count

  private notify(): void {
    for (const l of this.listeners) l()
  }
}

export const flattenGuardStore = new FlattenGuardStore()
