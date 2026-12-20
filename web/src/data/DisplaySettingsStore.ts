import { onAuthStateChanged, type Auth } from 'firebase/auth'
import { deleteField, doc, type Firestore } from 'firebase/firestore'
import { onSnapshotRecorded, runTransactionRecorded, setDocRecorded } from './firestoreIo'

export const DEFAULT_DEVICE = 'default'
export const DISPLAY_DEFAULT = '_defaults'
export function currentDeviceId(): string { return DEFAULT_DEVICE }
export type CollapsibleBand = 'future' | 'hidden' | 'completed'
export type BandState = 'expanded' | 'collapsed'
export type DisplaySettings = Record<string, Partial<Record<CollapsibleBand, BandState>>>

/** Ancestors are ordered nearest first, including the parent that owns the band. */
export function resolveBand(
  device: DisplaySettings, baseline: DisplaySettings, ancestors: readonly string[],
  band: CollapsibleBand, legacyShowCompleted = true,
): BandState {
  for (const id of [...ancestors, DISPLAY_DEFAULT]) {
    const value = device[id]?.[band] ?? baseline[id]?.[band]
    if (value === 'expanded' || value === 'collapsed') return value
  }
  return band === 'hidden' || (band === 'completed' && !legacyShowCompleted) ? 'collapsed' : 'expanded'
}

/** One listener per open context/device. Entries are never pruned by the rendered tree. */
export class DisplaySettingsStore {
  constructor(private deviceId: () => string = currentDeviceId) {}
  private authUnsubscribe: (() => void) | null = null
  private authAttachment: object | null = null
  private epoch = 0
  private tokens = new Map<string, object>()
  private db: Firestore | null = null
  private uid: string | null = null
  /** The account the cached settings belong to; survives detach, unlike [uid]. */
  private dataUid: string | null = null
  private slices = new Map<string, DisplaySettings>()
  private pending = new Map<string, DisplaySettings>()
  private listeners = new Map<string, () => void>()
  private subscribers = new Map<string, Set<() => void>>()
  private version = 0
  private seeding = new Set<string>()
  error: string | null = null
  snapshot = () => this.version
  attach(db: Firestore, auth: Auth) {
    this.detach()
    this.db = db
    this.uid = auth.currentUser?.uid ?? null
    // Settings kept across a detach belong to [dataUid]; a different account must not see them.
    if (this.uid != null && this.dataUid != null && this.uid !== this.dataUid) this.clearAccount()
    if (this.uid != null) this.dataUid = this.uid
    const attachment = {}
    this.authAttachment = attachment
    for (const context of this.subscribers.keys()) this.listen(context)
    // Bootstrap can precede persisted sign-in restoration. Keep observing so
    // existing views also reconnect safely after sign-in, sign-out, or account changes.
    this.authUnsubscribe = onAuthStateChanged(auth, user => {
      if (this.authAttachment !== attachment) return
      const uid = user?.uid ?? null
      if (uid === this.uid) return
      this.clearAccount()
      this.uid = uid
      this.dataUid = uid
      for (const context of this.subscribers.keys()) this.listen(context)
      this.emit()
    })
    this.emit()
  }
  /**
   * Lifecycle stop (tab idle): stop listening but keep the settings, so collapse state doesn't
   * revert to defaults while the editor keeps rendering. [clearAccount] drops them.
   */
  detach() {
    this.authAttachment = null
    this.authUnsubscribe?.(); this.authUnsubscribe = null
    this.stopListeners()
    this.db = null; this.uid = null
    this.emit()
  }
  /** Drop the account's settings (sign-out / account change; firebase/bootstrap). */
  clearAccount() {
    this.epoch++; this.tokens.clear(); this.error = null
    this.stopListeners()
    this.slices.clear(); this.pending.clear(); this.seeding.clear()
    this.dataUid = null
    this.emit()
  }
  private stopListeners() {
    for (const stop of this.listeners.values()) stop()
    this.listeners.clear()
  }
  private key(context: string, device: string) { return `${device}/${context}` }
  private ref(context: string, device: string) {
    return doc(this.db!, 'users', this.uid!, 'displaySettings', device, 'contexts', context)
  }
  private emit() { this.version++; for (const callbacks of this.subscribers.values()) for (const cb of callbacks) cb() }
  subscribe(context: string, callback: () => void) {
    const callbacks = this.subscribers.get(context) ?? new Set()
    callbacks.add(callback); this.subscribers.set(context, callbacks); this.listen(context)
    return () => {
      callbacks.delete(callback)
      if (!callbacks.size) {
        this.subscribers.delete(context)
        for (const device of new Set([this.deviceId(), DEFAULT_DEVICE])) {
          const key = this.key(context, device)
          this.listeners.get(key)?.(); this.listeners.delete(key)
        }
      }
    }
  }
  private listen(context: string) {
    if (!context || !this.db || !this.uid) return
    for (const device of new Set([this.deviceId(), DEFAULT_DEVICE])) {
      const key = this.key(context, device)
      if (this.listeners.has(key)) continue
      const epoch = this.epoch
      this.listeners.set(key, onSnapshotRecorded('displaySettings.listen', this.ref(context, device), { includeMetadataChanges: true }, snapshot => {
        if (snapshot.metadata.hasPendingWrites || epoch !== this.epoch) return
        this.slices.set(key, (snapshot.data() ?? {}) as DisplaySettings); this.emit()
      }, error => { if (epoch === this.epoch) { this.error = error.message; this.emit() } }))
    }
  }
  private slice(context: string, device: string): DisplaySettings {
    const key = this.key(context, device)
    const result = { ...this.slices.get(key) }
    for (const [id, fields] of Object.entries(this.pending.get(key) ?? {})) result[id] = { ...result[id], ...fields }
    return result
  }
  resolve(context: string, ancestors: readonly string[], band: CollapsibleBand, legacy = true): BandState {
    return resolveBand(this.slice(context, this.deviceId()), this.slice(context, DEFAULT_DEVICE), ancestors, band, legacy)
  }
  async set(context: string, parent: string, band: CollapsibleBand, value: BandState) {
    if (!this.db || !this.uid) throw new Error('Display settings are unavailable while signed out')
    const epoch = this.epoch
    const token = {}, tokenKey = `${context}/${parent}/${band}`
    this.tokens.set(tokenKey, token)
    const device = this.deviceId(), key = this.key(context, device)
    const overlay = this.pending.get(key) ?? {}
    const fields = { ...overlay[parent], [band]: value }
    this.pending.set(key, { ...overlay, [parent]: fields }); this.error = null; this.emit()
    try {
      await setDocRecorded('displaySettings.set', this.ref(context, device), { [parent]: { [band]: value } }, { merge: true })
      if (epoch !== this.epoch) return
      const cached = this.slices.get(key) ?? {}
      this.slices.set(key, { ...cached, [parent]: { ...cached[parent], [band]: value } })
    } catch (error) {
      if (epoch === this.epoch) this.error = error instanceof Error ? error.message : String(error)
      throw error
    } finally {
      const pending = this.pending.get(key)
      if (epoch === this.epoch && this.tokens.get(tokenKey) === token) {
        if (pending?.[parent]) delete pending[parent]![band]
        this.tokens.delete(tokenKey); this.emit()
      }
    }
  }
  /**
   * The note menu: clear every parent's setting for [band] in this context, then set the context
   * default. Without the clear, a chevron setting on the note itself (a top-level band) or on any
   * parent outranks the default and the menu appears to do nothing (docs/band-collapse-settings.md).
   */
  async resetBand(context: string, band: CollapsibleBand, value: BandState) {
    if (!this.db || !this.uid) throw new Error('Display settings are unavailable while signed out')
    const epoch = this.epoch
    for (const device of new Set([this.deviceId(), DEFAULT_DEVICE])) {
      const key = this.key(context, device)
      const before = this.slices.get(key) ?? {}
      const parents = [...new Set([...Object.keys(before), ...Object.keys(this.pending.get(key) ?? {})])]
        .filter((id) => id !== DISPLAY_DEFAULT && (before[id]?.[band] != null || this.pending.get(key)?.[id]?.[band] != null))
      if (parents.length === 0) continue
      const without = (settings: DisplaySettings) => Object.fromEntries(Object.entries(settings).map(([id, fields]) => {
        if (!parents.includes(id)) return [id, fields]
        const rest = { ...fields }; delete rest[band]; return [id, rest]
      })) as DisplaySettings
      this.slices.set(key, without(before))
      const pending = this.pending.get(key)
      if (pending) this.pending.set(key, without(pending))
      this.emit()
      try {
        await setDocRecorded('displaySettings.resetBand', this.ref(context, device),
          Object.fromEntries(parents.map((id) => [id, { [band]: deleteField() }])), { merge: true })
      } catch (error) {
        if (epoch === this.epoch) { this.slices.set(key, before); this.error = error instanceof Error ? error.message : String(error); this.emit() }
        throw error
      }
    }
    await this.set(context, DISPLAY_DEFAULT, band, value)
  }
  async seed(context: string, legacy: boolean) {
    if (!this.db || !this.uid || !context || this.seeding.has(context) || this.slice(context, DEFAULT_DEVICE)[DISPLAY_DEFAULT]?.completed) return
    this.seeding.add(context)
    const epoch = this.epoch
    const ref = this.ref(context, DEFAULT_DEVICE)
    try {
      const seeded = await runTransactionRecorded('displaySettings.seed', this.db, async transaction => {
        const snapshot = await transaction.get(ref)
        const data = (snapshot.data() ?? {}) as DisplaySettings
        if (!data[DISPLAY_DEFAULT]?.completed) {
          const completed = legacy ? 'expanded' : 'collapsed'
          transaction.set(ref, { [DISPLAY_DEFAULT]: { completed } }, { merge: true })
          return completed
        }
        return data[DISPLAY_DEFAULT]!.completed!
      })
      if (epoch === this.epoch) {
        const key = this.key(context, DEFAULT_DEVICE), cached = this.slices.get(key) ?? {}
        this.slices.set(key, { ...cached, [DISPLAY_DEFAULT]: { ...cached[DISPLAY_DEFAULT], completed: seeded } }); this.emit()
      }
    } catch (error) { if (epoch === this.epoch) this.error = error instanceof Error ? error.message : String(error) }
    finally { if (epoch === this.epoch) this.seeding.delete(context) }
  }
}
export const displaySettingsStore = new DisplaySettingsStore()
