package org.alkaline.taskbrain.ui.admin

import android.util.Log
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.alkaline.taskbrain.R
import org.alkaline.taskbrain.data.ContentGuardFailureStore
import org.alkaline.taskbrain.data.FirestoreUsage
import org.alkaline.taskbrain.data.StructuralMismatchStore
import org.alkaline.taskbrain.dsl.directives.ScheduleManager
import org.alkaline.taskbrain.ui.components.ActionButton
import org.alkaline.taskbrain.ui.components.ActionButtonBar

@Composable
fun AdminScreen() {
    var usageReport by remember { mutableStateOf<String?>(null) }
    var migrationResult by remember { mutableStateOf<String?>(null) }
    var migrationRunning by remember { mutableStateOf(false) }
    var mismatchReport by remember { mutableStateOf<String?>(null) }
    var guardReport by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    mismatchReport?.let { report ->
        StructuralMismatchDialog(
            report = report,
            onClose = { mismatchReport = null },
            onClear = {
                StructuralMismatchStore.clear()
                mismatchReport = StructuralMismatchStore.formatForClipboard()
            },
        )
    }

    guardReport?.let { report ->
        ContentGuardFailureDialog(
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

    ActionButtonBar {
        ActionButton(
            text = stringResource(R.string.action_firestore_usage),
            icon = Icons.Filled.Assessment,
            onClick = {
                val report = FirestoreUsage.getReport()
                Log.i("FirestoreUsage", "\n$report")
                usageReport = report
            },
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
        )
        ActionButton(
            text = stringResource(
                R.string.action_structural_mismatches,
                StructuralMismatchStore.distinctCount,
            ),
            icon = Icons.Filled.BugReport,
            onClick = { mismatchReport = StructuralMismatchStore.formatForClipboard() },
        )
        ActionButton(
            text = stringResource(
                R.string.action_content_guard_failures,
                ContentGuardFailureStore.count,
            ),
            icon = Icons.Filled.Warning,
            onClick = { guardReport = ContentGuardFailureStore.formatForClipboard() },
        )
    }
}

/**
 * Phase 6 real-data diagnostic: full detail for every recorded `parentBranchId`
 * drift, with a copy button that puts the whole report on the clipboard so it can
 * be pasted into a report or a file.
 */
@Composable
private fun StructuralMismatchDialog(
    report: String,
    onClose: () -> Unit,
    onClear: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.structural_mismatches_title)) },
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

/**
 * Content-drop guard failures: full detail for every recorded save the guard
 * refused, with a copy button that puts the whole report on the clipboard so it
 * can be pasted into a report or a file long after logcat has rotated it out.
 */
@Composable
private fun ContentGuardFailureDialog(
    report: String,
    onClose: () -> Unit,
    onClear: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.content_guard_failures_title)) },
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
