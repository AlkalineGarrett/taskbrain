/**
 * Phase 6 coverage instrumentation. Counts how many times each `parentBranchId`
 * conversion path and each drift-check actually RUNS, so a real-data soak can
 * show which paths have been exercised — and, more importantly, which are still
 * at zero — before the irreversible reader flip (Increment C).
 *
 * Complements `StructuralMismatchStore`: that store records FAILURES (drift);
 * this one records EXECUTIONS (coverage). A clean mismatch store only proves
 * "no drift was seen"; it does not prove the drifting path ever ran. This store
 * closes that gap by enumerating ALL known paths — the report lists every path
 * in `KNOWN_PATHS`, including the ones with count 0, because the zeros are the
 * whole point.
 *
 * `distinctNotes` matters most for the two checks: `stored-check` running 200×
 * across 3 notes is far weaker soak coverage than 200× across 40 notes.
 *
 * Dev/debug only, same enablement gate as the mismatch store
 * (`isStructuralParentOracleLoggingEnabled`). Persisted so counts accumulate
 * across restarts over a multi-day soak.
 *
 * Cross-platform mirror: app/.../data/StructuralCoverageStore.kt — keep
 * `KNOWN_PATHS` and the clipboard format in sync (allowing for the documented
 * per-platform path differences, e.g. web-only `agent-rewrite`).
 */

/**
 * Every parentBranchId-maintaining path and check, in report order. Ordering
 * groups them by category so the report reads top-to-bottom as
 * "genuine-cross-check ops → tab-derived ops → checks".
 *
 * `kind`:
 * - `pointer-op`: a structural mutation where the pointer is computed from the
 *   pointer chain ± the op's delta, then cross-checked against tabs — the
 *   oracle has genuine teeth here, so coverage of these is load-bearing.
 * - `tab-op`: the pointer is assigned *from* the tab derivation, so the oracle
 *   can't fail here; coverage still tells us the path executed at all.
 * - `check`: a drift check (not a mutation). `distinctNotes` is the key metric.
 */
export interface CoveragePath {
  label: string
  kind: 'pointer-op' | 'tab-op' | 'check'
}

export const KNOWN_PATHS: CoveragePath[] = [
  // Genuine cross-check ops (oracle has teeth).
  { label: 'indent', kind: 'pointer-op' },
  { label: 'unindent', kind: 'pointer-op' },
  { label: 'move', kind: 'pointer-op' },
  { label: 'recycle', kind: 'pointer-op' },
  { label: 'sort-completed', kind: 'pointer-op' },
  { label: 'split', kind: 'pointer-op' },
  { label: 'merge', kind: 'pointer-op' },
  { label: 'surgical-edit', kind: 'pointer-op' },
  // Tab-derived ops (oracle compares tabs against themselves — weaker).
  { label: 'load-seed', kind: 'tab-op' },
  { label: 'paste', kind: 'tab-op' },
  { label: 'undo-restore', kind: 'tab-op' },
  { label: 'agent-rewrite', kind: 'tab-op' }, // web only (Android has no updateFromText)
  { label: 'directive-append', kind: 'tab-op' },
  // Checks.
  { label: 'pointer-check', kind: 'check' },
  { label: 'stored-check', kind: 'check' },
]

const KNOWN_LABELS = new Set(KNOWN_PATHS.map((p) => p.label))

interface CoverageRecord {
  label: string
  count: number
  firstSeen: number
  lastSeen: number
  notes: string[] // distinct noteIds seen for this path (capped, see MAX_NOTES)
}

const STORAGE_KEY = 'structuralParentCoverage'
// Cap the distinct-note list per path — for a soak we only need to know the
// breadth is "many", not retain every id forever.
const MAX_NOTES = 200

class StructuralCoverageStore {
  private records = new Map<string, CoverageRecord>()
  private listeners = new Set<() => void>()
  private loaded = false

  private ensureLoaded(): void {
    if (this.loaded) return
    this.loaded = true
    if (typeof localStorage === 'undefined') return
    try {
      const raw = localStorage.getItem(STORAGE_KEY)
      if (raw) {
        const arr = JSON.parse(raw) as CoverageRecord[]
        for (const r of arr) this.records.set(r.label, r)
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

  /**
   * Record one execution of `label`. `noteId` (when known) feeds the distinct-
   * note breadth for that path. Unknown labels are ignored rather than silently
   * accumulating — a typo shouldn't invent a path that hides a real zero.
   */
  record(label: string, noteId?: string): void {
    if (!KNOWN_LABELS.has(label)) {
      // eslint-disable-next-line no-console
      console.error(`[structural-coverage] unknown path label ${JSON.stringify(label)} — not counted`)
      return
    }
    this.ensureLoaded()
    const now = Date.now()
    let r = this.records.get(label)
    // Persist only on a STRUCTURAL change — a new label, or a new distinct note
    // for a label. `pointer-check` fires on every keystroke; re-serializing to
    // localStorage each time would jank the edit path (setItem is synchronous
    // main-thread I/O). The in-memory count still bumps live; only the exact
    // persisted count is approximate across restarts, which is fine for a soak —
    // the load-bearing signals (which paths ran, distinct-note breadth) persist
    // exactly. Mirrors StructuralMismatchStore's "bump in memory only" path.
    let structuralChange = false
    if (!r) {
      r = { label, count: 0, firstSeen: now, lastSeen: now, notes: [] }
      this.records.set(label, r)
      structuralChange = true
    }
    r.count++
    r.lastSeen = now
    if (noteId && !r.notes.includes(noteId) && r.notes.length < MAX_NOTES) {
      r.notes.push(noteId)
      structuralChange = true
    }
    if (structuralChange) {
      this.persist()
      this.notify()
    }
  }

  /** Total paths (of the known set) with at least one execution. */
  get exercisedCount(): number {
    this.ensureLoaded()
    return KNOWN_PATHS.filter((p) => (this.records.get(p.label)?.count ?? 0) > 0).length
  }

  clear(): void {
    this.ensureLoaded()
    this.records.clear()
    this.persist()
    this.notify()
  }

  /**
   * Full report over ALL known paths (zeros included — they are the point),
   * grouped by kind, with a ⚠ marker on unexercised paths.
   */
  formatForClipboard(): string {
    this.ensureLoaded()
    const lines: string[] = [
      `Structural coverage — ${this.exercisedCount}/${KNOWN_PATHS.length} paths exercised (platform: web)`,
      '='.repeat(56),
    ]
    let lastKind: string | null = null
    for (const p of KNOWN_PATHS) {
      if (p.kind !== lastKind) {
        lines.push('')
        lines.push(`[${p.kind}]`)
        lastKind = p.kind
      }
      const r = this.records.get(p.label)
      const count = r?.count ?? 0
      const mark = count === 0 ? '⚠ ' : '  '
      const notes = p.kind === 'check' ? `  notes=${r?.notes.length ?? 0}` : ''
      const last = r ? `  last=${new Date(r.lastSeen).toISOString()}` : ''
      lines.push(`${mark}${p.label.padEnd(18)} x${count}${notes}${last}`)
    }
    return lines.join('\n')
  }

  // --- reactive subscription (arrow props → stable identity for useSyncExternalStore) ---
  subscribe = (cb: () => void): (() => void) => {
    this.listeners.add(cb)
    return () => {
      this.listeners.delete(cb)
    }
  }

  getSnapshot = (): number => this.exercisedCount

  private notify(): void {
    for (const l of this.listeners) l()
  }
}

export const structuralCoverageStore = new StructuralCoverageStore()
