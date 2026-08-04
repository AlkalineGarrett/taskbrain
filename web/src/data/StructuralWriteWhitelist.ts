/**
 * Phase 6 flip canary whitelist (TEMPORARY — deleted at the reader flip, F2).
 *
 * During F1 the save planner keeps writing each note's `parentId` from the tab
 * derivation (today's authoritative behavior — byte-identical) for every note
 * EXCEPT those on this whitelist. For a whitelisted note, `planSave` instead
 * writes the parent from the structural pointer (`NoteLine.parentIndex`, threaded
 * from the editor's `parentBranchId` chain). That makes the *persisted* tree
 * genuinely depend on the pointer for chosen canary notes, cross-checked against
 * the tabs on every real save — while every other note is untouched, so a bad
 * pointer can only ever corrupt a disposable canary.
 *
 * A whitelisted note that persists a wrong parent will *visibly reconstruct
 * wrong* on next load (reconstruction reads `parentId`), giving an observable
 * real-data signal with zero blast radius.
 *
 * Dev/debug builds only, gated by the same flag as the oracle logging (wired in
 * `main.tsx`). Persisted so the canary set survives reloads. Managed from
 * Admin → Structural canaries.
 */
const STORAGE_KEY = 'structuralWriteCanaries'

/**
 * Hardcoded canary notes — always treated as canaries in dev/debug, unioned with
 * any UI-added ones, so they survive a `clear()` and don't depend on persistence.
 * Keep in sync with the Android mirror. Removed with the whitelist at the flip.
 */
const DEFAULT_CANARIES: ReadonlySet<string> = new Set([
  'z37Ie8C9jVAnikk2KY99',
  'UkqmojmuQ9r0U4Ut321C',
  'KpF5UzovO1FVA8L8f1Xk',
  'hKWcax3QwimzTN8Stcgb',
  'qs92Wp7PLeF0toYZSm2C',
])

let enabled = false

export function setStructuralWriteWhitelistEnabled(value: boolean): void {
  enabled = value
}

export function isStructuralWriteWhitelistEnabled(): boolean {
  return enabled
}

class StructuralWriteWhitelist {
  private ids = new Set<string>()
  private listeners = new Set<() => void>()
  private loaded = false

  private ensureLoaded(): void {
    if (this.loaded) return
    this.loaded = true
    if (typeof localStorage === 'undefined') return
    try {
      const raw = localStorage.getItem(STORAGE_KEY)
      if (raw) for (const id of JSON.parse(raw) as string[]) this.ids.add(id)
    } catch {
      // Corrupt payload — start fresh; diagnostic scaffolding only.
    }
  }

  private persist(): void {
    if (typeof localStorage === 'undefined') return
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify([...this.ids]))
    } catch {
      // Quota/serialization failure — ignore.
    }
  }

  /**
   * Whether `planSave` should write this note's parents from the structural
   * pointer. Always false unless the flag is enabled, so production and any
   * non-dev build behave exactly as today regardless of persisted contents.
   */
  has(noteId: string): boolean {
    if (!enabled) return false
    if (DEFAULT_CANARIES.has(noteId)) return true
    this.ensureLoaded()
    return this.ids.has(noteId)
  }

  add(noteId: string): void {
    this.ensureLoaded()
    if (this.ids.has(noteId)) return
    this.ids.add(noteId)
    this.persist()
    this.notify()
  }

  remove(noteId: string): void {
    this.ensureLoaded()
    if (!this.ids.delete(noteId)) return
    this.persist()
    this.notify()
  }

  list(): string[] {
    this.ensureLoaded()
    // Hardcoded defaults first, then UI-added extras (deduped).
    return [...new Set([...DEFAULT_CANARIES, ...this.ids])]
  }

  clear(): void {
    this.ensureLoaded()
    if (this.ids.size === 0) return
    this.ids.clear()
    this.persist()
    this.notify()
  }

  subscribe(listener: () => void): () => void {
    this.listeners.add(listener)
    return () => this.listeners.delete(listener)
  }

  private notify(): void {
    for (const l of this.listeners) l()
  }
}

export const structuralWriteWhitelist = new StructuralWriteWhitelist()
