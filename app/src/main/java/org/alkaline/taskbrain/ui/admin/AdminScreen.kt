package org.alkaline.taskbrain.ui.admin

import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.alkaline.taskbrain.R
import org.alkaline.taskbrain.data.FirestoreUsage
import org.alkaline.taskbrain.data.FlattenGuardStore
import org.alkaline.taskbrain.dsl.directives.ScheduleManager
import org.alkaline.taskbrain.ui.components.ActionButton

@Composable
fun AdminScreen() {
    var usageReport by remember { mutableStateOf<String?>(null) }
    var flattenReport by remember { mutableStateOf<String?>(null) }
    var migrationResult by remember { mutableStateOf<String?>(null) }
    var migrationRunning by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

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

    flattenReport?.let { report ->
        FlattenGuardReportDialog(
            report = report,
            onClose = { flattenReport = null },
            onClear = {
                FlattenGuardStore.clear()
                flattenReport = FlattenGuardStore.formatForClipboard()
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
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AccountStorageStats()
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
            text = "Flatten failures (${FlattenGuardStore.count})",
            icon = Icons.Filled.BugReport,
            onClick = { flattenReport = FlattenGuardStore.formatForClipboard() },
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
    }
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
private fun FlattenGuardReportDialog(
    report: String,
    onClose: () -> Unit,
    onClear: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Flatten guard failures") },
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
                Text("Copy")
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onClear) { Text("Clear") }
                TextButton(onClick = onClose) { Text("Close") }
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
