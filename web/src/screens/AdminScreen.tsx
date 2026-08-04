import { useState } from 'react'
import { firestoreUsage } from '@/data/FirestoreUsage'
import { structuralMismatchStore } from '@/data/StructuralMismatchStore'
import { structuralCoverageStore, KNOWN_PATHS, F1_MANUAL_CHECKS } from '@/data/StructuralCoverageStore'
import { structuralWriteWhitelist } from '@/data/StructuralWriteWhitelist'
import { contentGuardFailureStore } from '@/data/ContentGuardFailureStore'
import { ActionButton } from '@/components/ActionButton'
import {
  FIRESTORE_USAGE, FIRESTORE_USAGE_TITLE, FIRESTORE_USAGE_CLOSE, FIRESTORE_USAGE_RESET,
  STRUCTURAL_MISMATCHES, STRUCTURAL_MISMATCHES_TITLE, STRUCTURAL_MISMATCHES_COPY,
  STRUCTURAL_MISMATCHES_COPIED, STRUCTURAL_MISMATCHES_CLEAR,
  STRUCTURAL_COVERAGE, STRUCTURAL_COVERAGE_TITLE,
  STRUCTURAL_CANARIES, STRUCTURAL_CANARIES_TITLE, STRUCTURAL_CANARIES_HINT,
  STRUCTURAL_CANARIES_ADD, STRUCTURAL_CANARIES_EMPTY,
  CONTENT_GUARD_FAILURES, CONTENT_GUARD_FAILURES_TITLE,
} from '@/strings'
import styles from './AdminScreen.module.css'

const IC_ASSESSMENT = "M19 3H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2zM9 17H7v-7h2v7zm4 0h-2V7h2v10zm4 0h-2v-4h2v4z"
const IC_BUG = "M20 8h-2.81a5.985 5.985 0 0 0-1.82-1.96L17 4.41 15.59 3l-2.17 2.17a6.002 6.002 0 0 0-2.83 0L8.41 3 7 4.41l1.62 1.63C7.88 6.55 7.26 7.22 6.81 8H4v2h2.09c-.05.33-.09.66-.09 1v1H4v2h2v1c0 .34.04.67.09 1H4v2h2.81a5.99 5.99 0 0 0 10.38 0H20v-2h-2.09c.05-.33.09-.66.09-1v-1h2v-2h-2v-1c0-.34-.04-.67-.09-1H20V8zm-6 8h-4v-2h4v2zm0-4h-4v-2h4v2z"
const IC_WARNING = "M1 21h22L12 2 1 21zm12-3h-2v-2h2v2zm0-4h-2v-4h2v4z"

export function AdminScreen() {
  const [usageReport, setUsageReport] = useState<string | null>(null)
  const [mismatchReport, setMismatchReport] = useState<string | null>(null)
  const [coverageOpen, setCoverageOpen] = useState(false)
  const [guardReport, setGuardReport] = useState<string | null>(null)
  const [canariesOpen, setCanariesOpen] = useState(false)

  const openUsageReport = () => {
    const report = firestoreUsage.getReport()
    console.log(report)
    setUsageReport(report)
  }

  return (
    <div className={styles.container}>
      <div className={styles.actions}>
        <ActionButton icon={IC_ASSESSMENT} label={FIRESTORE_USAGE} onClick={openUsageReport} />
        <ActionButton
          icon={IC_BUG}
          label={`${STRUCTURAL_MISMATCHES} (${structuralMismatchStore.distinctCount})`}
          onClick={() => setMismatchReport(structuralMismatchStore.formatForClipboard())}
        />
        <ActionButton
          icon={IC_ASSESSMENT}
          label={`${STRUCTURAL_COVERAGE} (${structuralCoverageStore.exercisedCount}/${KNOWN_PATHS.length})`}
          onClick={() => setCoverageOpen(true)}
        />
        <ActionButton
          icon={IC_BUG}
          label={`${STRUCTURAL_CANARIES} (${structuralWriteWhitelist.list().length})`}
          onClick={() => setCanariesOpen(true)}
        />
        <ActionButton
          icon={IC_WARNING}
          label={`${CONTENT_GUARD_FAILURES} (${contentGuardFailureStore.count})`}
          onClick={() => setGuardReport(contentGuardFailureStore.formatForClipboard())}
        />
      </div>

      {usageReport != null && (
        <UsageReportDialog
          report={usageReport}
          onClose={() => setUsageReport(null)}
          onReset={() => {
            firestoreUsage.reset()
            setUsageReport(firestoreUsage.getReport())
          }}
        />
      )}

      {mismatchReport != null && (
        <DiagnosticReportDialog
          title={STRUCTURAL_MISMATCHES_TITLE}
          report={mismatchReport}
          onClose={() => setMismatchReport(null)}
          onClear={() => {
            structuralMismatchStore.clear()
            setMismatchReport(structuralMismatchStore.formatForClipboard())
          }}
        />
      )}

      {coverageOpen && <CoverageReportDialog onClose={() => setCoverageOpen(false)} />}

      {guardReport != null && (
        <DiagnosticReportDialog
          title={CONTENT_GUARD_FAILURES_TITLE}
          report={guardReport}
          onClose={() => setGuardReport(null)}
          onClear={() => {
            contentGuardFailureStore.clear()
            setGuardReport(contentGuardFailureStore.formatForClipboard())
          }}
        />
      )}

      {canariesOpen && <CanaryWhitelistDialog onClose={() => setCanariesOpen(false)} />}
    </div>
  )
}

/**
 * Coverage report + interactive F1 manual checklist. The `[f1-manual]` items
 * can't be auto-detected, so they render as real checkboxes here (persisted via
 * the coverage store) while still appearing as `[x]`/`[ ]` in the copied text.
 */
function CoverageReportDialog({ onClose }: { onClose: () => void }) {
  const [, force] = useState(0)
  const report = structuralCoverageStore.formatForClipboard()
  const [copied, setCopied] = useState(false)
  const copy = () => {
    void navigator.clipboard.writeText(report).then(
      () => { setCopied(true); setTimeout(() => setCopied(false), 1500) },
      (e: unknown) => { alert(`Copy failed: ${String(e)}`) },
    )
  }
  return (
    <div className={styles.usageOverlay} role="dialog" aria-label={STRUCTURAL_COVERAGE_TITLE}>
      <div className={styles.usageDialog}>
        <h3 className={styles.usageTitle}>{STRUCTURAL_COVERAGE_TITLE}</h3>
        <pre className={styles.usagePre}>{report}</pre>
        <div style={{ display: 'flex', flexDirection: 'column', gap: 6, margin: '8px 0' }}>
          <strong style={{ fontSize: 12 }}>Manual checks:</strong>
          {F1_MANUAL_CHECKS.map((c, i) => (
            <label key={i} style={{ display: 'flex', gap: 6, alignItems: 'flex-start', fontSize: 12 }}>
              <input
                type="checkbox"
                checked={structuralCoverageStore.isManualDone(i)}
                onChange={(e) => { structuralCoverageStore.setManualDone(i, e.target.checked); force((n) => n + 1) }}
              />
              <span>{c}</span>
            </label>
          ))}
        </div>
        <div className={styles.usageActions}>
          <button className={styles.dialogButton} onClick={copy}>
            {copied ? STRUCTURAL_MISMATCHES_COPIED : STRUCTURAL_MISMATCHES_COPY}
          </button>
          <button className={styles.dialogButton} onClick={() => { structuralCoverageStore.clear(); force((n) => n + 1) }}>
            {STRUCTURAL_MISMATCHES_CLEAR}
          </button>
          <button className={styles.dialogButton} onClick={onClose}>{FIRESTORE_USAGE_CLOSE}</button>
        </div>
      </div>
    </div>
  )
}

/**
 * Phase 6 flip (F1) canary manager. Whitelisted notes persist their parents from
 * the structural pointer instead of tabs (cross-checked on every save). Add a
 * note id (its root branchId — grab it from the URL or a copy-reference), soak,
 * confirm the note reconstructs correctly. Deleted with the flip.
 */
function CanaryWhitelistDialog({ onClose }: { onClose: () => void }) {
  const [ids, setIds] = useState<string[]>(() => structuralWriteWhitelist.list())
  const [input, setInput] = useState('')
  const add = () => {
    const id = input.trim()
    if (!id) return
    structuralWriteWhitelist.add(id)
    setIds(structuralWriteWhitelist.list())
    setInput('')
  }
  const remove = (id: string) => {
    structuralWriteWhitelist.remove(id)
    setIds(structuralWriteWhitelist.list())
  }
  return (
    <div className={styles.usageOverlay} role="dialog" aria-label={STRUCTURAL_CANARIES_TITLE}>
      <div className={styles.usageDialog}>
        <h3 className={styles.usageTitle}>{STRUCTURAL_CANARIES_TITLE}</h3>
        <p className={styles.usagePre}>{STRUCTURAL_CANARIES_HINT}</p>
        <div className={styles.usageActions}>
          <input
            value={input}
            onChange={(e) => setInput(e.target.value)}
            onKeyDown={(e) => { if (e.key === 'Enter') add() }}
            placeholder="note id"
            style={{ flex: 1, minWidth: 0 }}
          />
          <button className={styles.dialogButton} onClick={add}>{STRUCTURAL_CANARIES_ADD}</button>
        </div>
        <pre className={styles.usagePre}>
          {ids.length === 0
            ? STRUCTURAL_CANARIES_EMPTY
            : ids.map((id) => `• ${id}`).join('\n')}
        </pre>
        <div className={styles.usageActions}>
          {ids.map((id) => (
            <button key={id} className={styles.dialogButton} onClick={() => remove(id)}>
              ✕ {id.slice(0, 8)}
            </button>
          ))}
        </div>
        <div className={styles.usageActions}>
          <button className={styles.dialogButton} onClick={() => { structuralWriteWhitelist.clear(); setIds([]) }}>
            {STRUCTURAL_MISMATCHES_CLEAR}
          </button>
          <button className={styles.dialogButton} onClick={onClose}>
            {FIRESTORE_USAGE_CLOSE}
          </button>
        </div>
      </div>
    </div>
  )
}

/**
 * Full detail for a persisted diagnostic store (structural mismatches, content
 * guard failures), with a copy button that puts the whole report on the
 * clipboard (written in JS per `feedback_clipboard_keys_no_native`) so it can be
 * pasted into a report or a file.
 */
function DiagnosticReportDialog({
  title,
  report,
  onClose,
  onClear,
}: {
  title: string
  report: string
  onClose: () => void
  onClear: () => void
}) {
  const [copied, setCopied] = useState(false)
  const copy = () => {
    void navigator.clipboard.writeText(report).then(
      () => {
        setCopied(true)
        setTimeout(() => setCopied(false), 1500)
      },
      (e: unknown) => {
        // Surface rather than swallow (feedback_surface_errors) — the copy is
        // the whole point of this dialog.
        alert(`Copy failed: ${String(e)}`)
      },
    )
  }
  return (
    <div className={styles.usageOverlay} role="dialog" aria-label={title}>
      <div className={styles.usageDialog}>
        <h3 className={styles.usageTitle}>{title}</h3>
        <pre className={styles.usagePre}>{report}</pre>
        <div className={styles.usageActions}>
          <button className={styles.dialogButton} onClick={copy}>
            {copied ? STRUCTURAL_MISMATCHES_COPIED : STRUCTURAL_MISMATCHES_COPY}
          </button>
          <button className={styles.dialogButton} onClick={onClear}>
            {STRUCTURAL_MISMATCHES_CLEAR}
          </button>
          <button className={styles.dialogButton} onClick={onClose}>
            {FIRESTORE_USAGE_CLOSE}
          </button>
        </div>
      </div>
    </div>
  )
}

function UsageReportDialog({
  report,
  onClose,
  onReset,
}: {
  report: string
  onClose: () => void
  onReset: () => void
}) {
  return (
    <div className={styles.usageOverlay} role="dialog" aria-label={FIRESTORE_USAGE_TITLE}>
      <div className={styles.usageDialog}>
        <h3 className={styles.usageTitle}>{FIRESTORE_USAGE_TITLE}</h3>
        <pre className={styles.usagePre}>{report}</pre>
        <div className={styles.usageActions}>
          <button className={styles.dialogButton} onClick={onReset}>
            {FIRESTORE_USAGE_RESET}
          </button>
          <button className={styles.dialogButton} onClick={onClose}>
            {FIRESTORE_USAGE_CLOSE}
          </button>
        </div>
      </div>
    </div>
  )
}
