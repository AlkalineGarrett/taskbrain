package org.alkaline.taskbrain.ui.admin

import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.alkaline.taskbrain.R
import org.alkaline.taskbrain.data.ContentGuardFailureStore
import org.alkaline.taskbrain.data.FirestoreUsage
import org.alkaline.taskbrain.data.StructuralCoverageStore
import org.alkaline.taskbrain.data.StructuralMismatchStore
import org.alkaline.taskbrain.data.StructuralWriteWhitelist
import org.alkaline.taskbrain.dsl.directives.ScheduleManager
import org.alkaline.taskbrain.ui.components.ActionButton

@Composable
fun AdminScreen() {
    var usageReport by remember { mutableStateOf<String?>(null) }
    var migrationResult by remember { mutableStateOf<String?>(null) }
    var migrationRunning by remember { mutableStateOf(false) }
    var mismatchReport by remember { mutableStateOf<String?>(null) }
    var coverageOpen by remember { mutableStateOf(false) }
    var guardReport by remember { mutableStateOf<String?>(null) }
    var canariesOpen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    if (canariesOpen) {
        CanaryWhitelistDialog(onClose = { canariesOpen = false })
    }

    mismatchReport?.let { report ->
        DiagnosticReportDialog(
            title = stringResource(R.string.structural_mismatches_title),
            report = report,
            onClose = { mismatchReport = null },
            onClear = {
                StructuralMismatchStore.clear()
                mismatchReport = StructuralMismatchStore.formatForClipboard()
            },
        )
    }

    if (coverageOpen) {
        CoverageReportDialog(onClose = { coverageOpen = false })
    }

    guardReport?.let { report ->
        DiagnosticReportDialog(
            title = stringResource(R.string.content_guard_failures_title),
            report = report,
            onClose = { guardReport = null },
            onClear = {
                ContentGuardFailureStore.clear()
                guardReport = ContentGuardFailureStore.formatForClipboard()
            },
        )
    }

    usageReport?.let { report ->
        FirestoreUsageDialog(
            report = report,
            onClose = { usageReport = null },
            onReset = {
                FirestoreUsage.reset()
                usageReport = FirestoreUsage.getReport()
            },
        )
    }

    migrationResult?.let { result ->
        TextReportDialog(
            title = stringResource(R.string.schedule_migration_title),
            report = result,
            onClose = { migrationResult = null },
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth().padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ActionButton(
            text = stringResource(R.string.action_firestore_usage),
            icon = Icons.Filled.Assessment,
            onClick = {
                val report = FirestoreUsage.getReport()
                Log.i("FirestoreUsage", "\n$report")
                usageReport = report
            },
            modifier = Modifier.fillMaxWidth(),
        )
        ActionButton(
            text = stringResource(R.string.action_migrate_schedules),
            icon = Icons.Filled.Schedule,
            onClick = {
                if (migrationRunning) return@ActionButton
                migrationRunning = true
                scope.launch {
                    try {
                        migrationResult = ScheduleManager.migrateSchedulesToBranchIds().summary()
                    } finally {
                        migrationRunning = false
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        ActionButton(
            text = stringResource(
                R.string.action_structural_mismatches,
                StructuralMismatchStore.distinctCount,
            ),
            icon = Icons.Filled.BugReport,
            onClick = { mismatchReport = StructuralMismatchStore.formatForClipboard() },
            modifier = Modifier.fillMaxWidth(),
        )
        ActionButton(
            text = stringResource(
                R.string.action_structural_coverage,
                StructuralCoverageStore.exercisedCount,
                StructuralCoverageStore.KNOWN_PATHS.size,
            ),
            icon = Icons.Filled.Checklist,
            onClick = { coverageOpen = true },
            modifier = Modifier.fillMaxWidth(),
        )
        ActionButton(
            text = stringResource(R.string.action_structural_canaries, StructuralWriteWhitelist.count),
            icon = Icons.Filled.BugReport,
            onClick = { canariesOpen = true },
            modifier = Modifier.fillMaxWidth(),
        )
        ActionButton(
            text = stringResource(
                R.string.action_content_guard_failures,
                ContentGuardFailureStore.count,
            ),
            icon = Icons.Filled.Warning,
            onClick = { guardReport = ContentGuardFailureStore.formatForClipboard() },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Phase 6 flip (F1) canary manager. Whitelisted notes persist their parents from
 * the structural pointer instead of tabs (cross-checked on every save). Add a
 * note id (its root branchId), soak, confirm the note reconstructs correctly.
 * Deleted with the flip.
 */
@Composable
private fun CanaryWhitelistDialog(onClose: () -> Unit) {
    var input by remember { mutableStateOf("") }
    val ids = StructuralWriteWhitelist.list()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.structural_canaries_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.structural_canaries_hint), fontSize = 12.sp)
                androidx.compose.material3.OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    singleLine = true,
                    label = { Text("note id") },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (ids.isEmpty()) {
                    Text(stringResource(R.string.structural_canaries_empty), fontSize = 12.sp)
                } else {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        ids.forEach { id ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(id, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                                TextButton(onClick = { StructuralWriteWhitelist.remove(id) }) { Text("✕") }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                StructuralWriteWhitelist.add(input.trim())
                input = ""
            }) { Text(stringResource(R.string.structural_canaries_add)) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { StructuralWriteWhitelist.clear() }) {
                    Text(stringResource(R.string.structural_mismatches_clear))
                }
                TextButton(onClick = onClose) {
                    Text(stringResource(R.string.firestore_usage_close))
                }
            }
        },
    )
}

/**
 * Generic copy/clear report dialog (title-parameterized) for the persisted
 * diagnostic stores (structural mismatches, coverage, content-guard failures):
 * full detail with a copy button that puts the whole report on the clipboard so
 * it can be pasted into a report or a file long after logcat has rotated it out.
 */
/**
 * Coverage report + interactive F1 manual checklist. The `[f1-manual]` items
 * can't be auto-detected, so they render as real checkboxes here (persisted via
 * the coverage store) while still appearing as `[x]`/`[ ]` in the copied text.
 */
@Composable
private fun CoverageReportDialog(onClose: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    // Read the observable manual-done state so toggling recomposes both the
    // checkboxes and the report text (which renders [x]/[ ]).
    val manualDone = StructuralCoverageStore.F1_MANUAL_CHECKS.indices.map { StructuralCoverageStore.isManualDone(it) }
    val report = StructuralCoverageStore.formatForClipboard()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.structural_coverage_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                SelectionContainer {
                    Text(text = report, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
                Text(
                    "Manual checks:",
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
                StructuralCoverageStore.F1_MANUAL_CHECKS.forEachIndexed { i, c ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { StructuralCoverageStore.setManualDone(i, !manualDone[i]) }
                            .padding(vertical = 2.dp),
                    ) {
                        Checkbox(
                            checked = manualDone[i],
                            onCheckedChange = { StructuralCoverageStore.setManualDone(i, it) },
                        )
                        Text(c, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { clipboard.setText(AnnotatedString(report)) }) {
                Text(stringResource(R.string.structural_mismatches_copy))
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { StructuralCoverageStore.clear() }) {
                    Text(stringResource(R.string.structural_mismatches_clear))
                }
                TextButton(onClick = onClose) {
                    Text(stringResource(R.string.firestore_usage_close))
                }
            }
        },
    )
}

@Composable
private fun DiagnosticReportDialog(
    title: String,
    report: String,
    onClose: () -> Unit,
    onClear: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            SelectionContainer {
                Text(
                    text = report,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { clipboard.setText(AnnotatedString(report)) }) {
                Text(stringResource(R.string.structural_mismatches_copy))
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onClear) {
                    Text(stringResource(R.string.structural_mismatches_clear))
                }
                TextButton(onClick = onClose) {
                    Text(stringResource(R.string.firestore_usage_close))
                }
            }
        },
    )
}

@Composable
private fun FirestoreUsageDialog(
    report: String,
    onClose: () -> Unit,
    onReset: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.firestore_usage_title)) },
        text = {
            SelectionContainer {
                Text(
                    text = report,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onClose) {
                Text(stringResource(R.string.firestore_usage_close))
            }
        },
        dismissButton = {
            TextButton(onClick = onReset) {
                Text(stringResource(R.string.firestore_usage_reset))
            }
        },
    )
}

@Composable
private fun TextReportDialog(
    title: String,
    report: String,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            SelectionContainer {
                Text(
                    text = report,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onClose) {
                Text(stringResource(R.string.schedule_migration_close))
            }
        },
    )
}
