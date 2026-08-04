/**
 * Phase 6 real-data diagnostic store. Persists distinct `parentBranchId` drift
 * events (from `findParentBranchIdViolations`, recorded in `EditorState.notifyChange`
 * on dev/debug builds) so they survive across app restarts, drives the
 * command-bar counter, and feeds the Admin page's detail + copy view.
 *
 * Dedup key = noteId + the violation signature, so the same drift on the same
 * note collapses into one record with an occurrence count (rather than one per
 * keystroke); the same drift on a different note is a distinct record. The
 * command-bar counter shows the number of DISTINCT records.
 *
 * Tabs are still authoritative (dual-write), so a recorded drift is a signal
 * that some mutation failed to maintain the pointer — not data loss.
 *
 * Cross-platform mirror: app/.../data/StructuralMismatchStore.kt — keep the
 * record model and clipboard format in sync.
 */

export interface StructuralMismatchRecord {
  key: string
  source: MismatchSource
  noteId: string
  firstSeen: number
  lastSeen: number
  occurrences: number
  detail: string // one formatted line per violating editor line
}

interface Violation {
  index: number
  text: string
  expected: string | null
  actual: string | null
}

/**
 * Which representation the drift was found in.
 * - `pointer`: the maintained `parentBranchId` disagrees with the tab layout.
 * - `stored`:  Firestore's `NoteBranch.parentId` disagrees with the tab layout.
 *   This is the only independent check at the six sites where the pointer is
 *   *derived from* tabs and so can never disagree with them.
 */
export type MismatchSource = 'pointer' | 'stored' | 'save-boundary'

const STORAGE_KEY = 'structuralParentMismatches'
// Bound the store so a pathological, always-drifting build can't grow it without
// limit; the oldest record is dropped first (log() below reports drops).
const MAX_RECORDS = 500

function formatViolation(v: Violation, source: MismatchSource): string {
  const lhs =
    source === 'stored'
      ? 'Firestore parentId'
      : source === 'save-boundary'
        ? 'save-time parentIndex parent'
        : 'parentBranchId'
  return (
    `  line ${v.index} ${JSON.stringify(v.text)}: ` +
    `${lhs}=${JSON.stringify(v.actual)} but tab layout implies ${JSON.stringify(v.expected)}`
  )
}

class StructuralMismatchStore {
  private records = new Map<string, StructuralMismatchRecord>()
  private listeners = new Set<() => void>()
  private loaded = false

  private ensureLoaded(): void {
    if (this.loaded) return
    this.loaded = true
    if (typeof localStorage === 'undefined') return
    try {
      const raw = localStorage.getItem(STORAGE_KEY)
      if (raw) {
        const arr = JSON.parse(raw) as StructuralMismatchRecord[]
        for (const r of arr) this.records.set(r.key, r)
      }
    } catch {
      // Corrupt payload — start fresh; diagnostic data only.
    }
  }

  private persist(): void {
    if (typeof localStorage === 'undefined') return
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify([...this.records.values()]))
    } catch {
      // Quota or serialization failure — ignore; diagnostic only.
    }
  }

  record(noteId: string, violations: Violation[], source: MismatchSource): void {
    if (violations.length === 0) return
    this.ensureLoaded()
    // NOTE: text is deliberately NOT part of the identity — otherwise typing on a
    // drifting line mints a new record per keystroke. The text is kept in `detail`.
    const signature = violations.map((v) => `${v.index}|${v.expected}|${v.actual}`).join(';')
    const key = `${source}::${noteId}::${signature}`
    const now = Date.now()
    const existing = this.records.get(key)
    if (existing) {
      // Already recorded and persisted; bump in memory only. Re-serializing the
      // whole store here would run on every keystroke for as long as the drift
      // lasts — which is exactly when this code is active.
      existing.occurrences++
      existing.lastSeen = now
      this.notify()
      return
    }

    if (this.records.size >= MAX_RECORDS) {
      const oldestKey = this.records.keys().next().value
      if (oldestKey !== undefined) this.records.delete(oldestKey)
    }
    const detail = violations.map((v) => formatViolation(v, source)).join('\n')
    this.records.set(key, { key, source, noteId, firstSeen: now, lastSeen: now, occurrences: 1, detail })
    // eslint-disable-next-line no-console
    console.error(
      `[structural-parent-oracle] ${source} drift recorded (note ${noteId || '(unsaved)'}). ` +
        `Tabs are still authoritative — see Admin → Mismatches:\n${detail}`,
    )
    this.persist()
    this.notify()
  }

  get distinctCount(): number {
    this.ensureLoaded()
    return this.records.size
  }

  getAll(): StructuralMismatchRecord[] {
    this.ensureLoaded()
    return [...this.records.values()].sort((a, b) => b.lastSeen - a.lastSeen)
  }

  clear(): void {
    this.ensureLoaded()
    this.records.clear()
    this.persist()
    this.notify()
  }

  formatForClipboard(): string {
    const all = this.getAll()
    if (all.length === 0) return 'No structural parent mismatches recorded.'
    const lines: string[] = [
      `Structural parent mismatches — ${all.length} distinct (platform: web)`,
      '='.repeat(56),
    ]
    all.forEach((r, i) => {
      lines.push('')
      lines.push(
        `[${i + 1}] ${(r.source ?? 'pointer').toUpperCase()}  noteId=${r.noteId || '(unsaved)'}  x${r.occurrences}  ` +
          `first=${new Date(r.firstSeen).toISOString()}  last=${new Date(r.lastSeen).toISOString()}`,
      )
      lines.push(r.detail)
    })
    return lines.join('\n')
  }

  // --- reactive subscription (arrow props → stable identity for useSyncExternalStore) ---
  subscribe = (cb: () => void): (() => void) => {
    this.listeners.add(cb)
    return () => {
      this.listeners.delete(cb)
    }
  }

  getSnapshot = (): number => this.distinctCount

  private notify(): void {
    for (const l of this.listeners) l()
  }
}

export const structuralMismatchStore = new StructuralMismatchStore()
