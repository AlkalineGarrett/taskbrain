package org.alkaline.taskbrain.ui.admin

import android.util.Log
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.alkaline.taskbrain.data.AccountStats
import org.alkaline.taskbrain.data.FirestoreAccountStats
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

@Composable
fun AccountStorageStats() {
    val auth = remember { FirebaseAuth.getInstance() }
    var uid by remember { mutableStateOf(auth.currentUser?.uid) }
    DisposableEffect(auth) {
        val listener = FirebaseAuth.AuthStateListener { uid = it.currentUser?.uid }
        auth.addAuthStateListener(listener)
        onDispose { auth.removeAuthStateListener(listener) }
    }
    key(uid) { AccountStorageStatsForUser(uid, auth) }
}

@Composable
private fun AccountStorageStatsForUser(uid: String?, auth: FirebaseAuth) {
    var stats by remember { mutableStateOf<AccountStats?>(null) }
    var progress by remember { mutableStateOf("") }
    var calculation by remember { mutableStateOf<Job?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val numbers = remember { NumberFormat.getNumberInstance() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Account Firestore data")
        Text("Saved data for your account, including deleted notes and history. Size excludes indexes and backups.")
        SelectionContainer {
            Column {
                Text("Documents: ${stats?.let { numbers.format(it.documentCount) } ?: "Not measured"}")
                Text("Document data size (estimated): ${stats?.let { formatBytes(it.documentBytes) } ?: "Not measured"}")
            }
        }
        stats?.let {
            Text("Measured ${DateFormat.getDateTimeInstance().format(Date(it.measuredAt))}. Changes during calculation may affect totals.")
        }
        TextButton(enabled = !busy && uid != null, onClick = {
            if (busy || uid == null) return@TextButton
            busy = true
            stats = null
            error = null
            calculation = scope.launch {
                try {
                    val checkAccount = {
                        check(auth.currentUser?.uid == uid) { "Account storage calculation canceled." }
                    }
                    val result = FirestoreAccountStats.measure(
                        FirestoreAccountStats.reader(FirebaseFirestore.getInstance(), checkAccount), uid,
                        onProgress = { progress = it },
                    )
                    checkAccount()
                    stats = result
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e("AccountStorageStats", "Account storage calculation failed", e)
                    error = "Account: $uid\n${e.message ?: e.toString()}"
                } finally {
                    busy = false
                }
            }
        }) { Text(if (busy) "Calculating…" else "Calculate") }
        if (busy) {
            Text(progress)
            TextButton(onClick = { calculation?.cancel() }) { Text("Cancel") }
        }
        Text("Reads all account documents; Firestore read charges apply.")
    }
    error?.let { message ->
        AlertDialog(
            onDismissRequest = { error = null },
            title = { Text("Account storage calculation failed") },
            text = { SelectionContainer { Text(message, modifier = Modifier.verticalScroll(rememberScrollState())) } },
            confirmButton = { TextButton(onClick = { error = null }) { Text("Close") } },
        )
    }
}

private fun formatBytes(bytes: Long): String {
    val numbers = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }
    if (bytes < 1024) return "${numbers.format(bytes)} B"
    val units = listOf("KiB", "MiB", "GiB", "TiB")
    var value = bytes / 1024.0
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) { value /= 1024; unit++ }
    return "${numbers.format(value)} ${units[unit]} (${numbers.format(bytes)} bytes)"
}
