import { useEffect, useState, useCallback } from 'react'
import { collection, query, where, getDocs } from 'firebase/firestore'
import { getDb, auth } from '@/firebase/config'
import { type NoteBranch, noteFromFirestore } from '@/data/NoteBranch'
import { NoteRepository } from '@/data/NoteRepository'
import { noteStore } from '@/data/NoteStore'
import { firestoreUsage } from '@/data/FirestoreUsage'
import { NoteState } from '@/data/NoteState'
import { newSentinelBranchId } from '@/data/BranchIdSentinel'
import styles from './RecoverScreen.module.css'

/** Max gap between consecutive timestamps to be considered the same batch. */
const BATCH_WINDOW_MS = 5000

// --- Unified recovery group ---

type GroupLabel = 'self-parent' | 'missing-parent' | 'cycle' | 'batch-deleted' | 'parked-cuts'

interface RecoverGroup {
  label: GroupLabel
  notes: NoteBranch[]
  timestamp: Date
  rootId: string | null
  /** First line of the root note, used to prepopulate the "Create new note" title. */
  rootNoteTitle: string
}

// --- Detection ---

type OrphanReason = 'self-parent' | 'missing-parent' | 'cycle'

function detectOrphanedNotes(allNotes: NoteBranch[]): { note: NoteBranch; reason: OrphanReason }[] {
  const noteMap = new Map(allNotes.map(n => [n.id, n]))
  const orphans: { note: NoteBranch; reason: OrphanReason }[] = []

  for (const note of allNotes) {
    if (!note.parentId) continue
    if (note.state === NoteState.DELETED) continue

    if (note.parentId === note.id) {
      orphans.push({ note, reason: 'self-parent' })
      continue
    }

    if (!noteMap.has(note.parentId)) {
      orphans.push({ note, reason: 'missing-parent' })
      continue
    }

    const visited = new Set<string>()
    let current: string | null = note.id
    while (current) {
      if (visited.has(current)) {
        orphans.push({ note, reason: 'cycle' })
        break
      }
      visited.add(current)
      current = noteMap.get(current)?.parentId ?? null
    }
  }

  return orphans
}

// --- Shared time-clustering ---

/**
 * Cluster items into temporal batches. Items within BATCH_WINDOW_MS of each
 * other (by updatedAt) are grouped together.
 */
function clusterByTime<T>(items: T[], getTime: (item: T) => number, minSize = 1): T[][] {
  if (items.length === 0) return []

  const sorted = [...items].sort((a, b) => getTime(a) - getTime(b))
  const clusters: T[][] = []
  let current: T[] = [sorted[0]!]

  for (let i = 1; i < sorted.length; i++) {
    if (getTime(sorted[i]!) - getTime(sorted[i - 1]!) <= BATCH_WINDOW_MS) {
      current.push(sorted[i]!)
    } else {
      if (current.length >= minSize) clusters.push(current)
      current = [sorted[i]!]
    }
  }
  if (current.length >= minSize) clusters.push(current)

  return clusters
}

function noteUpdatedTime(note: NoteBranch): number {
  return note.updatedAt?.toMillis() ?? 0
}

// --- Build all recovery groups ---

function buildRecoverGroups(allNotes: NoteBranch[]): RecoverGroup[] {
  const noteMap = new Map(allNotes.map(n => [n.id, n]))
  const orphans = detectOrphanedNotes(allNotes)
  const orphanIds = new Set(orphans.map(o => o.note.id))

  // Group orphans by (reason, rootId), then cluster each bucket by time
  const orphanBuckets = new Map<string, { reason: OrphanReason; rootId: string; notes: NoteBranch[] }>()
  for (const { note, reason } of orphans) {
    const rootId = note.rootId ?? note.id
    const key = `${reason}:${rootId}`
    const bucket = orphanBuckets.get(key)
    if (bucket) bucket.notes.push(note)
    else orphanBuckets.set(key, { reason, rootId: rootId, notes: [note] })
  }

  const groups: RecoverGroup[] = []

  for (const { reason, rootId, notes } of orphanBuckets.values()) {
    for (const cluster of clusterByTime(notes, noteUpdatedTime)) {
      const sharedRoot = cluster.every(n => (n.rootId ?? n.id) === rootId) ? rootId : null
      const rootTitle = sharedRoot ? (noteMap.get(sharedRoot)?.selfLine.split('\n')[0] ?? '') : ''
      groups.push({
        label: reason,
        notes: cluster.sort((a, b) => a.selfLine.localeCompare(b.selfLine)),
        timestamp: cluster[0]!.updatedAt?.toDate() ?? new Date(),
        rootId: sharedRoot,
        rootNoteTitle: rootTitle,
      })
    }
  }

  // Batch-deleted: exclude notes already in orphan groups
  const deleted = allNotes.filter(n => n.state === NoteState.DELETED && !orphanIds.has(n.id))
  for (const cluster of clusterByTime(deleted, noteUpdatedTime, 3)) {
    const rootIds = new Set(cluster.map(n => n.rootId ?? n.id))
    const sharedRoot = rootIds.size === 1 ? [...rootIds][0]! : null
    const rootTitle = sharedRoot ? (noteMap.get(sharedRoot)?.selfLine.split('\n')[0] ?? '') : ''
    groups.push({
      label: 'batch-deleted',
      notes: cluster.sort((a, b) => a.selfLine.localeCompare(b.selfLine)),
      timestamp: cluster[0]!.updatedAt?.toDate() ?? new Date(),
      rootId: sharedRoot,
      rootNoteTitle: rootTitle,
    })
  }

  // Parked cuts: lines cut but never pasted, parked via cut-delete state.
  // One group per source root so the user can decide which tree to fold
  // them back into. Restore flips state=null; reconstruction re-attaches
  // as stray children of the source.
  const cutDeleted = allNotes.filter(n => n.state === NoteState.CUT_DELETE)
  const cutByRoot = new Map<string, NoteBranch[]>()
  for (const note of cutDeleted) {
    const rootId = note.rootId ?? note.id
    const list = cutByRoot.get(rootId)
    if (list) list.push(note)
    else cutByRoot.set(rootId, [note])
  }
  for (const [rootId, notes] of cutByRoot) {
    const latestMs = notes.reduce((max, n) => Math.max(max, noteUpdatedTime(n)), 0)
    const rootTitle = noteMap.get(rootId)?.selfLine.split('\n')[0] ?? ''
    groups.push({
      label: 'parked-cuts',
      notes: notes.sort((a, b) => a.selfLine.localeCompare(b.selfLine)),
      timestamp: new Date(latestMs),
      rootId: rootId,
      rootNoteTitle: rootTitle,
    })
  }

  // Most recent first
  groups.sort((a, b) => b.timestamp.getTime() - a.timestamp.getTime())
  return groups
}

// --- Component ---

export function RecoverScreen() {
  const [groups, setGroups] = useState<RecoverGroup[]>([])
  const [titles, setTitles] = useState<Map<number, string>>(new Map())
  const [loading, setLoading] = useState(true)
  const [busyIndex, setBusyIndex] = useState<number | null>(null)
  const [errorMessage, setErrorMessage] = useState<string | null>(null)

  useEffect(() => {
    void loadNotes()
  }, [])

  async function loadNotes() {
    setLoading(true)
    const userId = auth.currentUser?.uid
    if (!userId) return

    const notesRef = collection(getDb(), 'notes')
    const snapshot = await getDocs(query(notesRef, where('userId', '==', userId)))
    firestoreUsage.recordRead('RecoverScreen.loadNotes', 'GET_DOCS', snapshot.size)
    const allNotes = snapshot.docs.map(d => noteFromFirestore(d.id, d.data()))

    const built = buildRecoverGroups(allNotes)
    setGroups(built)
    setTitles(new Map(built.map((g, i) => [i, g.rootNoteTitle])))
    setLoading(false)
  }

  const handleCreateNote = useCallback(async (index: number) => {
    const group = groups[index]
    if (!group) return
    setBusyIndex(index)
    setErrorMessage(null)
    try {
      const title = titles.get(index) ?? ''
      const repo = new NoteRepository(getDb(), auth)
      const noteId = await repo.createNote()
      const trackedLines = [
        { content: title, branchId: noteId },
        ...group.notes.map(n => ({ content: n.selfLine, branchId: newSentinelBranchId('recover') })),
      ]
      // Fresh note — no pre-existing edit-session anchor.
      await noteStore.enqueueSave(() => repo.saveNoteWithChildren(noteId, trackedLines, null))
      setGroups(prev => prev.filter((_, i) => i !== index))
    } catch (e) {
      console.error('Create note failed:', e)
      setErrorMessage('Create note failed: ' + (e instanceof Error ? e.message : String(e)))
    } finally {
      setBusyIndex(null)
    }
  }, [groups, titles])

  const handleRestoreParkedCuts = useCallback(async (index: number) => {
    const group = groups[index]
    if (!group) return
    setBusyIndex(index)
    setErrorMessage(null)
    try {
      await noteStore.enqueueSave(() => new NoteRepository(getDb(), auth).restoreCutDeletedNotes(group.notes.map(n => n.id)))
      setGroups(prev => prev.filter((_, i) => i !== index))
    } catch (e) {
      console.error('Restore parked cuts failed:', e)
      setErrorMessage('Restore failed: ' + (e instanceof Error ? e.message : String(e)))
    } finally {
      setBusyIndex(null)
    }
  }, [groups])

  if (loading) {
    return <div className={styles.loading}>Loading notes...</div>
  }

  return (
    <div className={styles.container}>
      <h2 className={styles.title}>Recoverable Notes</h2>
      <p className={styles.subtitle}>
        Orphaned notes (broken parent chains), batch-deleted notes, and parked cuts (lines cut but never pasted), sorted by most recent.
      </p>

      {errorMessage && (
        <div className={styles.errorBanner}>
          <span>{errorMessage}</span>
          <button className={styles.errorDismiss} onClick={() => setErrorMessage(null)}>Dismiss</button>
        </div>
      )}

      {groups.length === 0 && <p>No recoverable notes found.</p>}

      {groups.map((group, i) => {
        const isBusy = busyIndex === i
        const isParkedCuts = group.label === 'parked-cuts'
        return (
          <div key={i} className={styles.batch}>
            <div className={styles.batchHeader}>
              <div className={styles.batchMeta}>
                <span className={styles.groupLabel}>{group.label}</span> &middot; {group.notes.length} notes &middot; {group.timestamp.toLocaleString()}
                {group.rootId && <> &middot; root: {group.rootId}</>}
              </div>
            </div>
            {isParkedCuts ? (
              <div className={styles.createRow}>
                <button
                  className={styles.restoreButton}
                  onClick={() => void handleRestoreParkedCuts(i)}
                  disabled={isBusy}
                >
                  {isBusy ? 'Restoring...' : 'Restore to source note'}
                </button>
              </div>
            ) : (
              <div className={styles.createRow}>
                <input
                  className={styles.titleInput}
                  type="text"
                  placeholder="Title for new note"
                  value={titles.get(i) ?? ''}
                  onChange={e => setTitles(prev => new Map(prev).set(i, e.target.value))}
                />
                <button
                  className={styles.restoreButton}
                  onClick={() => void handleCreateNote(i)}
                  disabled={isBusy}
                >
                  {isBusy ? 'Creating...' : 'Create new note'}
                </button>
              </div>
            )}
            <div className={styles.noteList}>
              {group.notes.map(n => (
                <div
                  key={n.id}
                  className={`${styles.noteItem} ${n.parentId ? styles.child : ''}`}
                >
                  <span className={styles.noteIdCell} title={n.id}>{n.id}</span>
                  <span className={styles.noteContent}>{n.selfLine || '(empty)'}</span>
                </div>
              ))}
            </div>
          </div>
        )
      })}
    </div>
  )
}
