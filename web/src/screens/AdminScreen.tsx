import { useState } from 'react'
import { firestoreUsage } from '@/data/FirestoreUsage'
import { contentGuardFailureStore } from '@/data/ContentGuardFailureStore'
import { ActionButton } from '@/components/ActionButton'
import {
  FIRESTORE_USAGE, FIRESTORE_USAGE_TITLE, FIRESTORE_USAGE_CLOSE, FIRESTORE_USAGE_RESET,
  STRUCTURAL_MISMATCHES_COPY, STRUCTURAL_MISMATCHES_COPIED, STRUCTURAL_MISMATCHES_CLEAR,
  CONTENT_GUARD_FAILURES, CONTENT_GUARD_FAILURES_TITLE,
} from '@/strings'
import styles from './AdminScreen.module.css'

const IC_ASSESSMENT = "M19 3H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2zM9 17H7v-7h2v7zm4 0h-2V7h2v10zm4 0h-2v-4h2v4z"
const IC_WARNING = "M1 21h22L12 2 1 21zm12-3h-2v-2h2v2zm0-4h-2v-4h2v4z"

export function AdminScreen() {
  const [usageReport, setUsageReport] = useState<string | null>(null)
  const [guardReport, setGuardReport] = useState<string | null>(null)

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
    </div>
  )
}

/**
 * Full detail for a persisted diagnostic store (content guard failures), with a
 * copy button that puts the whole report on the clipboard (written in JS per
 * `feedback_clipboard_keys_no_native`) so it can be pasted into a report or a
 * file.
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
