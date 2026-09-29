import { useEffect, useRef, useState } from 'react'
import { useAuth } from '@/hooks/useAuth'
import { auth, getDbAsync } from '@/firebase/config'
import { waitForInventoryRequest, firestoreInventoryReader, formatDocumentBytes, measureAccount, type AccountStats } from '@/data/FirestoreAccountStats'

export function AccountStorageStats() {
  const { user } = useAuth()
  return <AccountStorageStatsForUser key={user?.uid ?? ''} uid={user?.uid} />
}

function AccountStorageStatsForUser({ uid }: { uid?: string }) {
  const [stats, setStats] = useState<AccountStats | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [progress, setProgress] = useState('')
  const abortController = useRef<AbortController | null>(null)
  const running = useRef(false)
  const mounted = useRef(false)
  useEffect(() => { mounted.current = true; return () => { mounted.current = false; abortController.current?.abort() } }, [])
  const calculate = async () => {
    if (!uid || running.current) return
    running.current = true
    const cancellation = new AbortController()
    abortController.current = cancellation
    setProgress('Connecting…')
    setBusy(true); setError(null); setStats(null)
    try {
      const checkAccount = () => {
        if (cancellation.signal.aborted || !mounted.current || auth.currentUser?.uid !== uid) throw new Error('Account storage calculation canceled.')
      }
      const db = await waitForInventoryRequest(getDbAsync(), cancellation.signal)
      const result = await measureAccount(firestoreInventoryReader(db, checkAccount, cancellation.signal), uid, message => {
        if (mounted.current && !cancellation.signal.aborted) setProgress(message)
      })
      checkAccount()
      setStats(result)
    } catch (e) {
      if (mounted.current && !cancellation.signal.aborted) {
        console.error('Account storage calculation failed', e)
        setError(`Account: ${uid}\n${e instanceof Error ? e.message : String(e)}`)
      }
    } finally {
      running.current = false
      if (mounted.current) setBusy(false)
    }
  }
  return <section aria-label="Account Firestore data">
    <h3>Account Firestore data</h3>
    <p>Saved data for your account, including deleted notes and history. Size excludes indexes and backups.</p>
    <dl aria-live="polite">
      <dt>Documents</dt><dd>{stats ? stats.documentCount.toLocaleString() : 'Not measured'}</dd>
      <dt>Document data size (estimated)</dt><dd>{stats ? formatDocumentBytes(stats.documentBytes) : 'Not measured'}</dd>
    </dl>
    {stats && <p>Measured {new Date(stats.measuredAt).toLocaleString()}. Changes during calculation may affect totals.</p>}
    <button disabled={busy || !uid} onClick={() => void calculate()}>{busy ? 'Calculating…' : 'Calculate'}</button>
    {busy && <><p role="status">{progress}</p><button onClick={() => abortController.current?.abort()}>Cancel</button></>}
    <p>Reads all account documents; Firestore read charges apply.</p>
    {error && <div role="alertdialog" aria-label="Account storage calculation failed">
      <p>Could not calculate account storage:</p>
      <pre style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere', userSelect: 'text' }}>{error}</pre>
      <button onClick={() => setError(null)}>Close</button>
    </div>}
  </section>
}
