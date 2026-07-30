/**
 * Persistent diagnostic store for content-drop guard aborts (dev/debug only).
 *
 * The guard (`NoteRepository.planSave`) runs in every build, but its
 * diagnostics currently go only to the devtools console, which is gone by the
 * time the failure can be investigated. This store keeps each failure in
 * localStorage so it survives reloads and can be read / copied from the Admin
 * page an indefinite amount of time later.
 *
 * Unlike `StructuralMismatchStore`, failures are NOT deduped: each abort is a
 * distinct, timestamped record (these are rare events worth inspecting
 * individually). The store is bounded to `MAX_RECORDS`; the oldest is dropped
 * first.
 *
 * Cross-platform mirror: app/.../data/ContentGuardFailureStore.kt — keep the
 * record model and clipboard format in sync.
 */

export interface ContentGuardFailureRecord {
  id: string
  timestamp: number
  noteId: string
  summary: string // one-line human description (e.g. "would delete 4 of 6 child notes")
  detail: string // full buildContentDropDiagnostics output
}

const STORAGE_KEY = 'contentGuardFailures'
// Bound the store so a pathological, always-failing build can't grow it without
// limit; the oldest record is dropped first.
const MAX_RECORDS = 200

class ContentGuardFailureStore {
  private records: ContentGuardFailureRecord[] = []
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
        const arr = JSON.parse(raw) as ContentGuardFailureRecord[]
        this.records = arr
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

  record(noteId: string, summary: string, detail: string): void {
    this.ensureLoaded()
    const now = Date.now()
    const id = `${now}-${this.seq++}`
    if (this.records.length >= MAX_RECORDS) this.records.shift()
    this.records.push({ id, timestamp: now, noteId, summary, detail })
    // eslint-disable-next-line no-console
    console.error(
      `[content-guard] content-drop guard failure recorded (note ${noteId || '(unsaved)'}): ` +
        `${summary} — see Admin → Guard failures`,
    )
    this.persist()
    this.notify()
  }

  get count(): number {
    this.ensureLoaded()
    return this.records.length
  }

  /** Newest first. Records are appended chronologically, so reverse insertion
   * order is correct even when two failures land in the same millisecond. */
  getAll(): ContentGuardFailureRecord[] {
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
    if (all.length === 0) return 'No content guard failures recorded.'
    const lines: string[] = [
      `Content guard failures — ${all.length} recorded (platform: web)`,
      '='.repeat(56),
    ]
    all.forEach((r, i) => {
      lines.push('')
      lines.push(`[${i + 1}] ${new Date(r.timestamp).toISOString()}  noteId=${r.noteId || '(unsaved)'}`)
      lines.push(r.summary)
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

  getSnapshot = (): number => this.count

  private notify(): void {
    for (const l of this.listeners) l()
  }
}

export const contentGuardFailureStore = new ContentGuardFailureStore()
