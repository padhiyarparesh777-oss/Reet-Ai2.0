package ai.antigem.ui.system

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddToHomeScreen
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Chat
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.HeadsetMic
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.jarvis.JarvisManagers
import ai.antigem.data.system.AgentAnalyticsCollector
import ai.antigem.data.system.BackupPreview
import ai.antigem.data.system.BackupResult
import ai.antigem.data.system.EncryptedBackupManager
import ai.antigem.data.system.GuardianActions
import ai.antigem.data.system.ReetHomeWidgetProvider
import ai.antigem.data.system.ReetTiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val TABS = listOf("Backup & Restore", "Widgets & Tiles", "Analytics")

/**
 * AntiGem System Hub: encrypted backup/restore, widgets & Quick Settings tiles, and on-device agent analytics.
 *
 * Host inside the app theme (e.g. [ai.antigem.theme.GeminiTheme]) — this screen uses [MaterialTheme] tokens and
 * does not add its own theme wrapper.
 */
@Composable
fun SystemHubScreen(
    modifier: Modifier = Modifier,
    initialTab: Int = 0
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(initialTab.coerceIn(0, TABS.lastIndex)) }
    Column(modifier = modifier.fillMaxSize()) {
        TabRow(
            selectedTabIndex = selectedTab,
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            TABS.forEachIndexed { index, title ->
                Tab(
                    selected = selectedTab == index,
                    onClick = { selectedTab = index },
                    text = {
                        Text(
                            text = title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 13.sp
                        )
                    }
                )
            }
        }
        when (selectedTab) {
            0 -> BackupRestoreTab()
            1 -> WidgetsTilesTab()
            else -> AnalyticsTab()
        }
    }
}

// ------------------------------------------------------------------------------------------------ Backup & Restore

private data class PendingRestore(val uri: Uri, val preview: BackupPreview)

@Composable
private fun BackupRestoreTab() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var passphrase by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var showPassphrase by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var lastResult by remember { mutableStateOf<BackupResult?>(null) }
    var pendingRestore by remember { mutableStateOf<PendingRestore?>(null) }

    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(EncryptedBackupManager.MIME_TYPE)
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val pass = passphrase
        busy = true
        error = null
        message = null
        lastResult = null
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { EncryptedBackupManager.createBackupToUri(context, pass, uri) }
            }
            busy = false
            outcome.onSuccess { result ->
                lastResult = result
                message = "Encrypted backup saved (${result.entryCount} files, ${formatBytes(result.encryptedBytes)})"
            }.onFailure { error = it.message ?: "Backup failed" }
        }
    }

    val openLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (passphrase.length < 4) {
            error = "Enter the backup passphrase first so the file can be decrypted and previewed."
            return@rememberLauncherForActivityResult
        }
        val pass = passphrase
        busy = true
        error = null
        message = null
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { EncryptedBackupManager.previewBackupFromUri(context, pass, uri) }
            }
            busy = false
            outcome.onSuccess { preview -> pendingRestore = PendingRestore(uri, preview) }
                .onFailure { error = it.message ?: "Could not open the selected backup" }
        }
    }

    val passphraseMatches = passphrase.isNotEmpty() && passphrase == confirm
    val canCreate = !busy && passphrase.length >= 6 && passphraseMatches
    val canPreview = !busy && passphrase.length >= 4

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        HubCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.Backup,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Encrypted Backup & Restore", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "AES-256-GCM zip of your Reet local state",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Includes smartlife, guardian, creator, companion, analytics folders, pet pack metadata and your .antigem/reet_learning_log.md. Keystore keys and raw private keys are never included.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        HubCard {
            Text("Passphrase", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = passphrase,
                onValueChange = { passphrase = it },
                label = { Text("Backup passphrase") },
                singleLine = true,
                enabled = !busy,
                visualTransformation = if (showPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = confirm,
                onValueChange = { confirm = it },
                label = { Text("Confirm passphrase") },
                singleLine = true,
                enabled = !busy,
                isError = confirm.isNotEmpty() && !passphraseMatches,
                visualTransformation = if (showPassphrase) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { showPassphrase = !showPassphrase }, enabled = !busy) {
                    Text(if (showPassphrase) "Hide passphrase" else "Show passphrase")
                }
                Spacer(Modifier.weight(1f))
                Text(
                    when {
                        confirm.isNotEmpty() && !passphraseMatches -> "Passphrases do not match"
                        passphrase.isNotEmpty() && passphrase.length < 6 -> "Use at least 6 characters"
                        else -> "Min 6 characters"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (confirm.isNotEmpty() && !passphraseMatches) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        BulkStatusCard(busy = busy, message = message, error = error, lastResult = lastResult)

        Button(
            onClick = { saveLauncher.launch(EncryptedBackupManager.defaultBackupFileName()) },
            enabled = canCreate,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Outlined.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Create encrypted backup")
        }

        OutlinedButton(
            onClick = { openLauncher.launch(arrayOf("*/*")) },
            enabled = canPreview,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Outlined.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Choose backup file & preview")
        }

        HubCard {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    Icons.Outlined.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "Preview shows the decrypted manifest before anything is written. Restore checks every path (zip-slip safe) and safely skips unsupported entries.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    pendingRestore?.let { pending ->
        val preview = pending.preview
        AlertDialog(
            onDismissRequest = { if (!busy) pendingRestore = null },
            icon = { Icon(Icons.Outlined.Restore, contentDescription = null) },
            title = { Text("Restore this backup?") },
            text = {
                Column {
                    Text(
                        "Created ${formatDateTime(preview.createdAt)}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "${preview.entries.size} files · ${formatBytes(preview.totalBytes)} · PBKDF2 ${preview.iterations} rounds",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Manifest",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(4.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        if (preview.entries.isEmpty()) {
                            Text(
                                "No restorable files in this backup.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            preview.entries.forEach { entry ->
                                Text(
                                    text = "${entry.path}  (${formatBytes(entry.sizeBytes)})",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(vertical = 1.dp)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Restoring overwrites matching files in these state folders.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        val uri = pending.uri
                        val pass = passphrase
                        busy = true
                        error = null
                        message = null
                        scope.launch {
                            val outcome = withContext(Dispatchers.IO) {
                                runCatching { EncryptedBackupManager.restoreBackupFromUri(context, pass, uri) }
                            }
                            busy = false
                            pendingRestore = null
                            outcome.onSuccess { result ->
                                val skipped = if (result.skippedFiles > 0) ", ${result.skippedFiles} skipped" else ""
                                message = "Restored ${result.restoredFiles} files$skipped"
                            }.onFailure { error = it.message ?: "Restore failed" }
                        }
                    }
                ) { Text("Restore") }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { pendingRestore = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun BulkStatusCard(
    busy: Boolean,
    message: String?,
    error: String?,
    lastResult: BackupResult?
) {
    if (busy || message != null || error != null) {
        HubCard {
            if (busy) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LinearProgressIndicator(Modifier.weight(1f))
                    Spacer(Modifier.width(10.dp))
                    Text("Working…", style = MaterialTheme.typography.bodySmall)
                }
            }
            message?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Medium
                )
                lastResult?.let { result ->
                    Text(
                        "${result.fileName} · ${formatBytes(result.encryptedBytes)} encrypted from ${formatBytes(result.plainBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            error?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

// ------------------------------------------------------------------------------------------------ Widgets & Tiles

@Composable
private fun WidgetsTilesTab() {
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }

    val widgetCount = remember(refreshTick) { ReetHomeWidgetProvider.installedCount(context) }
    val canPinWidget = remember { ReetHomeWidgetProvider.isPinSupported(context) }
    val canRequestTiles = remember { ReetTiles.canRequestTile() }
    val guardianOn = remember(refreshTick) { GuardianActions.isEnabled(context) }
    val autopilotOn = remember(refreshTick) {
        runCatching {
            JarvisManagers.init(context.applicationContext)
            JarvisManagers.isAnyAutopilotOn()
        }.getOrDefault(false)
    }

    val showToast: (String) -> Unit = { text ->
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        HubCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.Widgets,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Reet Hub home-screen widget", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (widgetCount > 0) "On your home screen: $widgetCount" else "Not added yet",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (widgetCount > 0) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "4×2 resizable dark glass widget with 6 one-tap actions: Call Reet, Quick Ask, Scan QR, Meet, Open App and Settings.",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = {
                    val pinned = ReetHomeWidgetProvider.requestPin(context)
                    showToast(
                        if (pinned) "Check your home screen for Reet Hub"
                        else if (canPinWidget) "Could not open the widget dialog"
                        else "Long-press home screen → Widgets → Reet Hub"
                    )
                    refreshTick++
                },
                enabled = canPinWidget,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.AddToHomeScreen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (widgetCount > 0) "Add another Reet Hub widget" else "Add Reet Hub widget")
            }
            if (!canPinWidget) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Your launcher doesn't support adding widgets from apps. Long-press the home screen → Widgets → Reet Hub.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        HubCard {
            Text("Quick Settings tiles", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(
                "Live status of the four tiles. Tap a tile in Quick Settings to act; use Add on Android 13+.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))

            TileRow(
                icon = Icons.Outlined.HeadsetMic,
                title = "Call Reet",
                subtitle = "Voice call from the lock screen or any app",
                statusText = "Ready",
                active = true,
                actionLabel = if (canRequestTiles) "Add" else null,
                onAction = {
                    if (ReetTiles.requestCallTile(context)) showToast("Call Reet tile requested")
                    else showToast("Could not request tile")
                }
            )
            TileRow(
                icon = Icons.Outlined.Chat,
                title = "Quick Ask",
                subtitle = "Quick actions: screen ask, presets, voice notes",
                statusText = "Ready",
                active = true,
                actionLabel = if (canRequestTiles) "Add" else null,
                onAction = {
                    if (ReetTiles.requestAskTile(context)) showToast("Quick Ask tile requested")
                    else showToast("Could not request tile")
                }
            )
            TileRow(
                icon = Icons.Outlined.Bolt,
                title = "Autopilot",
                subtitle = "Toggle mission autopilot across chats",
                statusText = if (autopilotOn) "ON" else "OFF",
                active = autopilotOn,
                actionLabel = if (canRequestTiles) "Add" else null,
                onAction = {
                    if (ReetTiles.requestAutopilotTile(context)) showToast("Autopilot tile requested")
                    else showToast("Could not request tile")
                }
            )
            TileRow(
                icon = Icons.Outlined.Shield,
                title = "24/7 Guardian",
                subtitle = "Toggle Guardian mode (event broadcast)",
                statusText = if (guardianOn) "ON" else "OFF",
                active = guardianOn,
                actionLabel = if (canRequestTiles) "Add" else null,
                onAction = {
                    if (ReetTiles.requestGuardianTile(context)) showToast("24/7 Guardian tile requested")
                    else showToast("Could not request tile")
                }
            )
        }

        HubCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text("Tile setup guide", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(8.dp))
            GuideLine("Android 13+: tap Add next to a tile above, or open Quick Settings → Edit → drag the Reet tiles into the active grid.")
            GuideLine("Android 12 and older: swipe down twice → Edit (pencil) → drag any Reet tile into your active tiles.")
            GuideLine("Tiles: Call Reet, Quick Ask, Autopilot, 24/7 Guardian. Android manages tile permission; no extra setup is needed.")
        }
    }
}

@Composable
private fun TileRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    statusText: String,
    active: Boolean,
    actionLabel: String?,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                statusText,
                style = MaterialTheme.typography.labelSmall,
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold
            )
            if (actionLabel != null) {
                TextButton(
                    onClick = onAction,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                ) {
                    Text(actionLabel, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun GuideLine(text: String) {
    Row(modifier = Modifier.padding(vertical = 2.dp)) {
        Text("•", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(6.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// ------------------------------------------------------------------------------------------------ Analytics

@Composable
private fun AnalyticsTab() {
    val context = LocalContext.current
    var snapshot by remember { mutableStateOf<AgentAnalyticsCollector.AnalyticsSnapshot?>(null) }
    var loading by remember { mutableStateOf(true) }
    var rangeWeek by rememberSaveable { mutableStateOf(false) }
    var refreshKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(refreshKey) {
        loading = true
        snapshot = withContext(Dispatchers.IO) { AgentAnalyticsCollector.snapshot(context) }
        loading = false
    }

    val snap = snapshot
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Agent & Dev Team Analytics",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "Local telemetry — stays on this phone",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = { refreshKey++ }, enabled = !loading) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Refresh analytics")
            }
        }

        if (snap == null) {
            HubCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LinearProgressIndicator(Modifier.weight(1f))
                    Spacer(Modifier.width(10.dp))
                    Text(if (loading) "Loading analytics…" else "No analytics loaded", style = MaterialTheme.typography.bodySmall)
                }
            }
        } else {
            val successRate = if (rangeWeek) snap.successRateWeek else snap.successRateToday
            val avgLatency = if (rangeWeek) snap.avgLatencyWeekMs else snap.avgLatencyTodayMs
            val tokens = if (rangeWeek) snap.tokensWeek else snap.tokensToday
            val turns = if (rangeWeek) snap.totalTurnsWeek else snap.totalTurnsToday

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatCard("Turns (${if (rangeWeek) "7 days" else "today"})", turns.toString())
                StatCard("Success rate", if (turns == 0) "—" else formatPercent(successRate))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatCard("Avg latency", formatMs(avgLatency))
                StatCard("Est. tokens", "~${formatTokens(tokens)}")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatCard("Recoveries (7d)", snap.totalRecoveriesWeek.toString())
                StatCard("Events logged", snap.totalEvents.toString())
            }

            if (loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Usage breakdown",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = !rangeWeek,
                    onClick = { rangeWeek = false },
                    label = { Text("Today") }
                )
                Spacer(Modifier.width(8.dp))
                FilterChip(
                    selected = rangeWeek,
                    onClick = { rangeWeek = true },
                    label = { Text("7 days") }
                )
            }

            val stats = if (rangeWeek) snap.week else snap.today
            val maxTurns = (stats.maxOfOrNull { it.turns } ?: 0).coerceAtLeast(1)

            HubCard {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    stats.forEach { st -> AgentBarRow(st, maxTurns) }
                }
            }

            if (snap.totalEvents == 0) {
                HubCard {
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(
                            Icons.Outlined.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "No agent telemetry yet. Turns and auto-recovery events recorded by AGY, Claude, OpenCode, Codex and DSH will appear here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            HubCard {
                Text("Daily rollup (last 7 days)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                snap.daily.reversed().forEach { day ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            day.day,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            modifier = Modifier.width(92.dp)
                        )
                        Text(
                            "${day.turns} turns" + if (day.recoveries > 0) " · ${day.recoveries} rec" else "",
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            if (day.turns == 0) "—" else formatPercent(day.successRate),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(40.dp),
                            textAlign = TextAlign.End
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            if (day.turns == 0) "—" else formatMs(day.avgLatencyMs),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.width(58.dp),
                            textAlign = TextAlign.End
                        )
                    }
                }
            }

            HubCard {
                Text("Auto-recovery history", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                if (snap.recentRecoveries.isEmpty()) {
                    Text(
                        "No auto-recovery events recorded yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    snap.recentRecoveries.take(10).forEach { recovery ->
                        RecoveryRow(recovery)
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentBarRow(stats: AgentAnalyticsCollector.AgentStats, maxTurns: Int) {
    val color = agentColor(stats.agent)
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                stats.displayName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            Text(
                "${stats.turns} turns",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(5.dp))
        LinearProgressIndicator(
            progress = { (stats.turns.toFloat() / maxTurns.toFloat()).coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp)),
            color = color,
            trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
        )
        Spacer(Modifier.height(4.dp))
        Text(
            if (stats.turns == 0) {
                "No turns yet"
            } else {
                val errors = if (stats.errors > 0) " (${stats.errors} err)" else ""
                val recovery = if (stats.recoveries > 0) " · ${stats.recoverySuccesses}/${stats.recoveries} recovered" else ""
                "${formatPercent(stats.successRate)} success$errors · ${formatMs(stats.avgLatencyMs)} avg · ~${formatTokens(stats.estimatedTokens)} tokens$recovery"
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun RecoveryRow(recovery: AgentAnalyticsCollector.RecoveryInfo) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            if (recovery.success) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
            contentDescription = if (recovery.success) "Recovered" else "Recovery failed",
            tint = if (recovery.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${recovery.displayName} · ${if (recovery.success) "recovered" else "recovery failed"}",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium
            )
            if (recovery.note.isNotBlank()) {
                Text(
                    recovery.note,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            formatShortTime(recovery.timestamp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// ------------------------------------------------------------------------------------------------ shared UI

@Composable
private fun HubCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        )
    ) {
        Column(modifier = Modifier.padding(14.dp), content = content)
    }
}

@Composable
private fun RowScope.StatCard(label: String, value: String) {
    Card(
        modifier = Modifier.weight(1f),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        )
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(
                value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun agentColor(agent: String): Color = when (agent.lowercase(Locale.US)) {
    "agy" -> Color(0xFF4F7DF3)
    "claude" -> Color(0xFFD97757)
    "opencode" -> Color(0xFF10B981)
    "codex" -> Color(0xFF8B5CF6)
    "dsh" -> Color(0xFF4D6BFE)
    else -> Color(0xFF64748B)
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

private fun formatDateTime(ms: Long): String =
    if (ms <= 0L) "unknown time"
    else SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()).format(Date(ms))

private fun formatShortTime(ms: Long): String =
    if (ms <= 0L) ""
    else SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()).format(Date(ms))

private fun formatPercent(rate: Float): String =
    String.format(Locale.US, "%.0f%%", rate.coerceIn(0f, 1f) * 100f)

private fun formatMs(ms: Long): String = when {
    ms <= 0L -> "—"
    ms >= 60_000L -> "${ms / 60_000L}m ${(ms % 60_000L) / 1000L}s"
    ms >= 1000L -> String.format(Locale.US, "%.1fs", ms / 1000.0)
    else -> "${ms} ms"
}

private fun formatTokens(tokens: Long): String = when {
    tokens >= 1_000_000L -> String.format(Locale.US, "%.1fM", tokens / 1_000_000.0)
    tokens >= 1000L -> String.format(Locale.US, "%.1fK", tokens / 1000.0)
    else -> tokens.toString()
}
