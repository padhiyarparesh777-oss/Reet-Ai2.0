package ai.antigem.ui.monitor

import ai.antigem.data.monitor.AiAnalysisStatus
import ai.antigem.data.monitor.MonitorAiFinding
import ai.antigem.data.monitor.MonitorCategory
import ai.antigem.data.monitor.MonitorEvent
import ai.antigem.data.monitor.MonitorHealthLevel
import ai.antigem.data.monitor.MonitorSeverity
import ai.antigem.data.monitor.MonitorTime
import ai.antigem.data.monitor.ReetMonitorController
import ai.antigem.theme.AppColors
import ai.antigem.ui.settings.components.SettingsCardRow
import ai.antigem.ui.settings.components.SettingsChoice
import ai.antigem.ui.settings.components.SettingsGap
import ai.antigem.ui.settings.components.SettingsGroupLabel
import ai.antigem.ui.settings.components.SettingsRule
import ai.antigem.ui.settings.components.SettingsSwitch
import ai.antigem.ui.settings.components.settingsScroll
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReetMonitorScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val enabled by ReetMonitorController.enabled.collectAsState()
    val paused by ReetMonitorController.paused.collectAsState()
    val health by ReetMonitorController.health.collectAsState()
    val events by ReetMonitorController.events.collectAsState()
    val findings by ReetMonitorController.findings.collectAsState()
    val aiConsent by ReetMonitorController.aiConsent.collectAsState()
    val aiModelLabel by ReetMonitorController.aiModelLabel.collectAsState()
    val statusMessage by ReetMonitorController.lastStatusMessage.collectAsState()
    val maxEvents by ReetMonitorController.maxEvents.collectAsState()
    val maxDays by ReetMonitorController.maxDays.collectAsState()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedSeverity by rememberSaveable { mutableStateOf<MonitorSeverity?>(null) }
    var selectedCategory by rememberSaveable { mutableStateOf<MonitorCategory?>(null) }
    var selectedEvent by remember { mutableStateOf<MonitorEvent?>(null) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }

    val filteredEvents = remember(events, searchQuery, selectedSeverity, selectedCategory) {
        val q = searchQuery.trim().lowercase(Locale.US)
        events.asReversed().filter { ev ->
            val sevOk = selectedSeverity == null || ev.severity == selectedSeverity
            val catOk = selectedCategory == null || ev.category == selectedCategory
            val qOk = q.isEmpty() ||
                ev.message.lowercase(Locale.US).contains(q) ||
                ev.source.lowercase(Locale.US).contains(q) ||
                ev.exceptionType.orEmpty().lowercase(Locale.US).contains(q) ||
                ev.category.label.lowercase(Locale.US).contains(q) ||
                ev.id.lowercase(Locale.US).contains(q)
            sevOk && catOk && qOk
        }
    }

    val healthColor = when (health.level) {
        MonitorHealthLevel.HEALTHY -> Color(0xFF22C55E)
        MonitorHealthLevel.DEGRADED -> AppColors.warning
        MonitorHealthLevel.CRITICAL -> AppColors.danger
        MonitorHealthLevel.PAUSED, MonitorHealthLevel.DISABLED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Column(
        Modifier
            .fillMaxSize()
            .settingsScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(SettingsGap)
    ) {
        // 1. Control & Health Summary
        SettingsCardRow {
            SettingsGroupLabel("Application Health")
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(healthColor))
                Column(Modifier.weight(1f)) {
                    Text(
                        "${health.level.label} · ${health.score}/100",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = healthColor
                    )
                    Text(
                        health.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatChip("Total", health.totalEvents.toString(), MaterialTheme.colorScheme.onSurface, Modifier.weight(1f))
                StatChip("Critical", health.criticalCount.toString(), AppColors.danger, Modifier.weight(1f))
                StatChip("Warnings", health.warningCount.toString(), AppColors.warning, Modifier.weight(1f))
                StatChip("Errors", health.errorCount.toString(), Color(0xFFF97316), Modifier.weight(1f))
            }
            Text(
                buildString {
                    append("Uptime: ${formatDuration(health.uptimeMs)}")
                    if (health.lastSuccessfulCheckMs > 0) {
                        append("  •  Last check: ${MonitorTime.formatCompact(health.lastSuccessfulCheckMs)}")
                    }
                    val sizeKb = ReetMonitorController.storageSizeBytes() / 1024
                    append("  •  Store: ${sizeKb} KB")
                },
                Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (health.topCategories.isNotEmpty()) {
                Text(
                    "Top issues (24h): ${health.topCategories.joinToString(", ")}",
                    Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            SettingsRule()
            SettingsSwitch(
                "Monitoring Active",
                enabled,
                { ReetMonitorController.setEnabled(it) },
                hint = "Tracks crashes, ANRs, API/voice/automation failures, IO lag and memory pressure"
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { ReetMonitorController.setPaused(!paused) },
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(if (paused) "Resume" else "Pause")
                }
                Button(
                    onClick = { ReetMonitorController.runHealthCheckNow() },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Check Now")
                }
            }
            Text(
                statusMessage,
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        // 2. AI Analysis & Consent
        SettingsCardRow {
            SettingsGroupLabel("Intelligent Analysis")
            SettingsSwitch(
                "Allow External AI Diagnostics",
                aiConsent,
                { ReetMonitorController.setAiConsent(it) },
                hint = "Sends ONLY scrubbed error summaries to your configured model ($aiModelLabel). Never sends chat contents, keys or credentials."
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { ReetMonitorController.analyzePendingNow(force = true) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(if (aiConsent) "Analyze with AI" else "Run Local Analysis")
                }
            }
            if (findings.isNotEmpty()) {
                SettingsRule()
                findings.take(10).forEachIndexed { idx, finding ->
                    if (idx > 0) SettingsRule()
                    FindingRow(finding)
                }
            } else {
                Text(
                    "No analysis findings yet. Rule-based diagnosis runs automatically offline when issues are detected.",
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 3. Actions (Copy / Export / Clear)
        SettingsCardRow {
            SettingsGroupLabel("Logs & Export")
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                OutlinedButton(
                    enabled = events.isNotEmpty(),
                    onClick = {
                        copyText(context, "Reet Monitor Logs", ReetMonitorController.exportTxt())
                    },
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Copy All") }
                OutlinedButton(
                    enabled = events.isNotEmpty(),
                    onClick = {
                        scope.launch {
                            shareExport(context, "txt", ReetMonitorController.exportTxt())
                        }
                    },
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Export TXT") }
                OutlinedButton(
                    enabled = events.isNotEmpty(),
                    onClick = {
                        scope.launch {
                            shareExport(context, "json", ReetMonitorController.exportJson())
                        }
                    },
                    shape = RoundedCornerShape(10.dp)
                ) { Text("Export JSON") }
                TextButton(
                    enabled = events.isNotEmpty() || findings.isNotEmpty(),
                    onClick = { confirmClear = true }
                ) { Text("Clear History", color = AppColors.danger) }
            }
        }

        // 4. Retention Policy
        SettingsCardRow {
            SettingsGroupLabel("Retention Policy")
            SettingsChoice(
                "Maximum Events",
                maxEvents,
                listOf(200 to "200 events", 500 to "500 events", 1000 to "1,000 events", 2000 to "2,000 events")
            ) { ReetMonitorController.setRetention(it, maxDays) }
            SettingsRule()
            SettingsChoice(
                "Keep History For",
                maxDays,
                listOf(7 to "7 days", 14 to "14 days", 30 to "30 days", 90 to "90 days")
            ) { ReetMonitorController.setRetention(maxEvents, it) }
        }

        // 5. Search & Filters + Event List
        SettingsCardRow {
            SettingsGroupLabel("Detected Events (${filteredEvents.size})")
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text("Search message, source, exception or ID") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = selectedSeverity == null,
                    onClick = { selectedSeverity = null },
                    label = { Text("All Severities") }
                )
                MonitorSeverity.entries.forEach { sev ->
                    FilterChip(
                        selected = selectedSeverity == sev,
                        onClick = { selectedSeverity = if (selectedSeverity == sev) null else sev },
                        label = { Text(sev.label) }
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = selectedCategory == null,
                    onClick = { selectedCategory = null },
                    label = { Text("All Categories") }
                )
                MonitorCategory.entries.forEach { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = if (selectedCategory == cat) null else cat },
                        label = { Text(cat.label) }
                    )
                }
            }
            SettingsRule()
            if (filteredEvents.isEmpty()) {
                Text(
                    if (events.isEmpty()) "No monitoring events recorded yet. Real crashes, errors and warnings will appear here automatically."
                    else "No events match your current search/filters.",
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                filteredEvents.take(150).forEachIndexed { idx, ev ->
                    if (idx > 0) SettingsRule()
                    EventRow(ev) { selectedEvent = ev }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }

    selectedEvent?.let { ev ->
        EventDetailDialog(
            event = ev,
            onCopy = { copyText(context, "Monitor Event ${ev.id}", formatSingleEvent(ev)) },
            onDismiss = { selectedEvent = null }
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear monitor history?") },
            text = { Text("This deletes all stored monitor events and analysis findings from this device. Original Android crash file in Crash screen stays intact.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmClear = false
                        ReetMonitorController.clearHistory()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.danger)
                ) { Text("Clear") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun StatChip(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(
            Modifier.padding(vertical = 8.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = color)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun FindingRow(f: MonitorAiFinding) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(f.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Text(
                "${(f.confidence * 100).toInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Text("Root cause: ${f.rootCause}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
        Text(f.explanation, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Solution: ${f.suggestedSolution}", style = MaterialTheme.typography.bodySmall, color = Color(0xFF22C55E))
        Text(
            "${f.providerLabel} • ${f.supportingEventIds.size} event(s)",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun EventRow(ev: MonitorEvent, onClick: () -> Unit) {
    val sevColor = severityColor(ev.severity)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(Modifier.padding(top = 5.dp).size(9.dp).clip(CircleShape).background(sevColor))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${ev.category.label} · ${ev.source}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = sevColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (ev.occurrences > 1) {
                    Text(
                        "×${ev.occurrences}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Text(
                ev.message,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                buildString {
                    append(MonitorTime.formatCompact(ev.lastSeenMs))
                    append(" • ")
                    append(ev.severity.label)
                    if (ev.aiStatus != AiAnalysisStatus.NONE) {
                        append(" • ")
                        append(ev.aiStatus.label)
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun EventDetailDialog(event: MonitorEvent, onCopy: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${event.severity.label}: ${event.category.label}") },
        text = {
            SelectionContainer {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DetailLine("ID", event.id)
                    DetailLine("Timestamp", "${event.timestampIso} (${event.timezoneId})")
                    DetailLine("Source", event.source)
                    DetailLine("App version", event.appVersion)
                    DetailLine("Occurrences", event.occurrences.toString())
                    DetailLine("AI status", event.aiStatus.label)
                    event.exceptionType?.let { DetailLine("Exception", it) }
                    Text("Message", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    Text(event.message, style = MaterialTheme.typography.bodySmall)
                    if (event.context.isNotEmpty()) {
                        Text("Context", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        event.context.forEach { (k, v) ->
                            Text("$k: $v", fontSize = 11.5.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                    event.stackTrace?.takeIf { it.isNotBlank() }?.let { trace ->
                        Text("Stack trace", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        Text(trace, fontSize = 10.5.sp, lineHeight = 14.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onCopy) { Text("Copy Error") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("$label:", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
        Text(value, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun severityColor(s: MonitorSeverity): Color = when (s) {
    MonitorSeverity.CRITICAL -> AppColors.danger
    MonitorSeverity.ERROR -> Color(0xFFF97316)
    MonitorSeverity.WARNING -> AppColors.warning
    MonitorSeverity.INFO -> MaterialTheme.colorScheme.primary
    MonitorSeverity.DEBUG -> MaterialTheme.colorScheme.onSurfaceVariant
}

private fun formatDuration(ms: Long): String {
    val s = (ms / 1000L).coerceAtLeast(0L)
    return when {
        s < 60 -> "${s}s"
        s < 3600 -> "${s / 60}m ${s % 60}s"
        else -> "${s / 3600}h ${(s % 3600) / 60}m"
    }
}

private fun formatSingleEvent(e: MonitorEvent): String = buildString {
    appendLine("ID: ${e.id}")
    appendLine("Time: ${e.timestampIso} (${e.timezoneId})")
    appendLine("Severity: ${e.severity.name}")
    appendLine("Category: ${e.category.name}")
    appendLine("Source: ${e.source}")
    appendLine("Occurrences: ${e.occurrences}")
    appendLine("App version: ${e.appVersion}")
    e.exceptionType?.let { appendLine("Exception: $it") }
    appendLine("Message: ${e.message}")
    if (e.context.isNotEmpty()) {
        appendLine("Context:")
        e.context.forEach { (k, v) -> appendLine("  $k=$v") }
    }
    e.stackTrace?.takeIf { it.isNotBlank() }?.let {
        appendLine("Stack trace:")
        appendLine(it)
    }
}

private fun copyText(context: Context, label: String, text: String) {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
}

private suspend fun shareExport(context: Context, ext: String, content: String) {
    val result = runCatching {
        val file = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "monitor_export").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            File(dir, "reet-monitor-$stamp.$ext").apply { writeText(content) }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val mime = if (ext == "json") "application/json" else "text/plain"
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Export Monitor Report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    result.onFailure {
        Toast.makeText(context, "Export failed: ${it.message}", Toast.LENGTH_LONG).show()
    }
}
