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
import { structuralWriteWhitelist } from './StructuralWriteWhitelist'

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
  kind: 'pointer-op' | 'tab-op' | 'check' | 'f1-save'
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
  // F1 flip: save-path shapes exercised on a CANARY write (planSave wrote the
  // parent from the pointer). These are the moving parts the per-mutation oracle
  // above never saw — recorded only on a whitelisted note's save. `notes=` is the
  // distinct-canary breadth. See F1_MANUAL_CHECKS for what must be verified by eye.
  { label: 'f1-canary-save', kind: 'f1-save' },
  { label: 'f1-nested', kind: 'f1-save' },
  { label: 'f1-new-parent-alloc', kind: 'f1-save' },
  { label: 'f1-concurrent-merge', kind: 'f1-save' },
  { label: 'f1-skip-resave', kind: 'f1-save' },
  { label: 'f1-child-delete', kind: 'f1-save' },
]

/**
 * F1 cases code can't assert — the primary one (reload round-trip) needs a human
 * eye. Printed at the foot of the coverage report as a standing checklist; NOT
 * counted in exercised/total (they'd always read ⚠ and mislead the ratio).
 */
export const F1_MANUAL_CHECKS: string[] = [
  'Reload round-trip: after any canary edit, reopen the note (or view it on the ' +
    'other platform) and confirm the tree is identical. THE primary F1 signal.',
  'Cross-parent move: move a line across a parent boundary on a canary → save → ' +
    'reload → confirm it reparented correctly.',
  'Copy-reference a NEW (unsaved) parent line, then save its children → reload → ' +
    'confirm children resolve to the parent’s real id (out-of-band sentinel remap).',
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
const MANUAL_STORAGE_KEY = 'structuralParentCoverageManual'
// Cap the distinct-note list per path — for a soak we only need to know the
// breadth is "many", not retain every id forever.
const MAX_NOTES = 200

class StructuralCoverageStore {
  private records = new Map<string, CoverageRecord>()
  private manualDone = new Set<number>() // indices into F1_MANUAL_CHECKS the user has ticked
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
    try {
      const raw = localStorage.getItem(MANUAL_STORAGE_KEY)
      if (raw) for (const i of JSON.parse(raw) as number[]) this.manualDone.add(i)
    } catch {
      // ignore
    }
  }

  /** Canaries (by noteId) that have had at least one canary save recorded. */
  exercisedCanaries(): string[] {
    this.ensureLoaded()
    return this.records.get('f1-canary-save')?.notes ?? []
  }

  isManualDone(index: number): boolean {
    this.ensureLoaded()
    return this.manualDone.has(index)
  }

  setManualDone(index: number, done: boolean): void {
    this.ensureLoaded()
    if (done) this.manualDone.add(index)
    else this.manualDone.delete(index)
    if (typeof localStorage !== 'undefined') {
      try {
        localStorage.setItem(MANUAL_STORAGE_KEY, JSON.stringify([...this.manualDone]))
      } catch {
        // ignore
      }
    }
    this.notify()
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
    this.manualDone.clear()
    this.persist()
    if (typeof localStorage !== 'undefined') {
      try {
        localStorage.removeItem(MANUAL_STORAGE_KEY)
      } catch {
        // ignore
      }
    }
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
      // Distinct-note breadth matters for checks AND F1 (which of the canaries hit
      // this shape), so show `notes=` for both.
      const notes = p.kind === 'check' || p.kind === 'f1-save' ? `  notes=${r?.notes.length ?? 0}` : ''
      const last = r ? `  last=${new Date(r.lastSeen).toISOString()}` : ''
      lines.push(`${mark}${p.label.padEnd(20)} x${count}${notes}${last}`)
    }
    // Canary exercise summary: which whitelisted notes have had a canary save.
    const canaries = structuralWriteWhitelist.list()
    const exercised = new Set(this.exercisedCanaries())
    lines.push('')
    lines.push(`[canaries] ${canaries.filter((c) => exercised.has(c)).length}/${canaries.length} exercised`)
    for (const c of canaries) lines.push(`  ${exercised.has(c) ? '✓' : '⚠'} ${c}`)

    lines.push('')
    lines.push('[f1-manual] (verify by hand — not counted)')
    F1_MANUAL_CHECKS.forEach((c, i) => lines.push(`  [${this.manualDone.has(i) ? 'x' : ' '}] ${c}`))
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
