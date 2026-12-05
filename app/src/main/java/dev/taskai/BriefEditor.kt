package dev.taskai

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.taskai.domain.Deadlines
import java.time.ZonedDateTime

@Composable
fun BriefEditor(vm: AssistantVM, raw: String, kind: String, busy: Boolean, saved: () -> Unit) {
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::readSheet) }
    val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
    val plans = remember(raw, kind) { lines.mapNotNull { Deadlines.parse(it, kind, ZonedDateTime.now()) } }
    AlertDialog(
        onDismissRequest = { if (!busy) vm.sheet.value = null },
        title = { Text("Review deadlines") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row {
                    Deadlines.kinds.forEach { k ->
                        TextButton(onClick = { vm.sheetKind.value = k }, contentPadding = PaddingValues(4.dp)) {
                            Text(if (kind == k) "✓ $k" else k)
                        }
                    }
                }
                Text(
                    if (kind == "Hackathon") {
                        "Enter the registration deadline first. After | add the event date, prize, venue or overnight format."
                    } else {
                        "One deadline per line. Dates use day/month/year. The default time is 9 AM."
                    }
                )
                OutlinedTextField(
                    raw,
                    { vm.sheet.value = it },
                    label = { Text("Dates and details") },
                    placeholder = {
                        Text(
                            if (kind == "Hackathon") "CodeFest 18/12/2026 5pm | Overnight · ₹50k"
                            else "DBMS exam 12/12/2026 10am"
                        )
                    },
                    maxLines = 7,
                )
                TextButton(enabled = !busy, onClick = { file.launch(arrayOf("application/pdf", "image/*", "text/*")) }) {
                    Text(if (busy) "Reading…" else "Scan photo (offline OCR) · import PDF/text")
                }
                if (lines.size > plans.size) {
                    Text(
                        "${lines.size - plans.size} lines without a valid future date will be skipped. Edit them above.",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (plans.isNotEmpty() && raw.contains("Photo", ignoreCase = true)) {
                    Text(
                        "Offline OCR extracted these dates. Check every subject, date and time before saving reminders.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                plans.forEach { p ->
                    Text(p.title + "\n" + timestamp(requireNotNull(p.due)), style = MaterialTheme.typography.bodySmall)
                }
                if (plans.isNotEmpty()) {
                    Text(
                        "Alerts at 9 AM on days 10, 5, 2 and 1 before, then at the deadline. Done stops future alerts.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = plans.isNotEmpty() && !busy, onClick = { vm.saveSheet(plans); saved() }) {
                Text("Save ${plans.size}")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = { vm.sheet.value = null }) { Text("Cancel") }
        },
    )
}
