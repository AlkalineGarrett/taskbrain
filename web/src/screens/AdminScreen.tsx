import { useState, useSyncExternalStore } from 'react'
import { firestoreUsage } from '@/data/FirestoreUsage'
import { flattenGuardStore } from '@/data/FlattenGuardStore'
import { AccountStorageStats } from '@/components/AccountStorageStats'
import { ActionButton } from '@/components/ActionButton'
import {
  FIRESTORE_USAGE, FIRESTORE_USAGE_TITLE, FIRESTORE_USAGE_CLOSE, FIRESTORE_USAGE_RESET,
} from '@/strings'
import styles from './AdminScreen.module.css'

const IC_ASSESSMENT = "M19 3H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V5c0-1.1-.9-2-2-2zM9 17H7v-7h2v7zm4 0h-2V7h2v10zm4 0h-2v-4h2v4z"
const IC_BUG = "M20 8h-2.81c-.45-.78-1.07-1.45-1.82-1.96L17 4.41 15.59 3l-2.17 2.17C12.96 5.06 12.49 5 12 5c-.49 0-.96.06-1.41.17L8.41 3 7 4.41l1.62 1.63C7.88 6.55 7.26 7.22 6.81 8H4v2h2.09c-.05.33-.09.66-.09 1v1H4v2h2v1c0 .34.04.67.09 1H4v2h2.81c1.04 1.79 2.97 3 5.19 3s4.15-1.21 5.19-3H20v-2h-2.09c.05-.33.09-.66.09-1v-1h2v-2h-2v-1c0-.34-.04-.67-.09-1H20V8zm-6 8h-4v-2h4v2zm0-4h-4v-2h4v2z"

export function AdminScreen() {
  const [usageReport, setUsageReport] = useState<string | null>(null)
  const [flattenReport, setFlattenReport] = useState<string | null>(null)
  const flattenCount = useSyncExternalStore(flattenGuardStore.subscribe, flattenGuardStore.getSnapshot)

  const openUsageReport = () => {
    const report = firestoreUsage.getReport()
    console.log(report)
    setUsageReport(report)
  }

  return (
    <div className={styles.container}>
      <AccountStorageStats />
      <div className={styles.actions}>
        <ActionButton icon={IC_ASSESSMENT} label={FIRESTORE_USAGE} onClick={openUsageReport} />
        <ActionButton
          icon={IC_BUG}
          label={`Flatten failures (${flattenCount})`}
          onClick={() => setFlattenReport(flattenGuardStore.formatForClipboard())}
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

      {flattenReport != null && (
        <FlattenReportDialog
          report={flattenReport}
          onClose={() => setFlattenReport(null)}
          onClear={() => {
            flattenGuardStore.clear()
            setFlattenReport(flattenGuardStore.formatForClipboard())
          }}
        />
      )}
    </div>
  )
}

function FlattenReportDialog({
  report,
  onClose,
  onClear,
}: {
  report: string
  onClose: () => void
  onClear: () => void
}) {
  return (
    <div className={styles.usageOverlay} role="dialog" aria-label="Flatten guard failures">
      <div className={styles.usageDialog}>
        <h3 className={styles.usageTitle}>Flatten guard failures</h3>
        <pre className={styles.usagePre}>{report}</pre>
        <div className={styles.usageActions}>
          <button className={styles.dialogButton} onClick={() => void navigator.clipboard?.writeText(report)}>
            Copy
          </button>
          <button className={styles.dialogButton} onClick={onClear}>
            Clear
          </button>
          <button className={styles.dialogButton} onClick={onClose}>
            Close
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
