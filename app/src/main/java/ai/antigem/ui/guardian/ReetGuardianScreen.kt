package ai.antigem.ui.guardian

import ai.antigem.data.guardian.AppLockManager
import ai.antigem.data.guardian.AuthCapability
import ai.antigem.data.guardian.BatteryHealthSample
import ai.antigem.data.guardian.DailyHabitSnapshot
import ai.antigem.data.guardian.DeviceTriggerEngine
import ai.antigem.data.guardian.DeviceTriggerRule
import ai.antigem.data.guardian.GuardianAlert
import ai.antigem.data.guardian.GuardianAlertSeverity
import ai.antigem.data.guardian.GuardianHub
import ai.antigem.data.guardian.GuardianPermissionItem
import ai.antigem.data.guardian.GuardianPolicyConfig
import ai.antigem.data.guardian.GuardianRuntimeState
import ai.antigem.data.guardian.PhoneHabitMonitor
import ai.antigem.data.guardian.ProtectedSection
import ai.antigem.data.guardian.ReetGuardianService
import ai.antigem.data.guardian.TriggerActionType
import ai.antigem.data.guardian.TriggerConditionType
import ai.antigem.data.guardian.TriggerEvent
import ai.antigem.theme.AppColors
import ai.antigem.ui.settings.components.SettingsCardRow
import ai.antigem.ui.settings.components.SettingsGap
import ai.antigem.ui.settings.components.SettingsGroupLabel
import ai.antigem.ui.settings.components.SettingsRule
import ai.antigem.ui.settings.components.SettingsSwitch
import ai.antigem.ui.settings.components.settingsScroll
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class GuardianTab(val label: String) {
    OVERVIEW("Overview"),
    HABITS("Habits"),
    TRIGGERS("Triggers"),
    PERMISSIONS("Permissions"),
    POLICIES("Policies"),
    APP_LOCK("App Lock")
}

/**
 * Polished Material 3 dashboard for Module 1: 24/7 User-Consented Phone Guardian & Habit Monitor.
 */
@Composable
fun ReetGuardianScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()

    remember(context) {
        GuardianHub.ensureInit(context)
        true
    }
    val habitMonitor = remember(context) { GuardianHub.habitMonitor(context) }
    val triggerEngine = remember(context) { GuardianHub.triggerEngine(context) }
    val policyEvaluator = remember(context) { GuardianHub.policyEvaluator(context) }

    val run247 by GuardianHub.run247Enabled.collectAsState()
    val runtime by GuardianHub.runtimeState.collectAsState()
    val snapshot by habitMonitor.snapshot.collectAsState()
    val rules by triggerEngine.rules.collectAsState()
    val triggerEvents by triggerEngine.recentEvents.collectAsState()
    val policyConfig by policyEvaluator.config.collectAsState()
    val alerts by policyEvaluator.alerts.collectAsState()
    val batterySample by policyEvaluator.lastBatterySample.collectAsState()
    val appLockConfig by AppLockManager.config.collectAsState()

    var selectedTab by rememberSaveable { mutableStateOf(GuardianTab.OVERVIEW) }
    var permTick by remember { mutableIntStateOf(0) }
    var editingRule by remember { mutableStateOf<DeviceTriggerRule?>(null) }
    var showCreateRule by remember { mutableStateOf(false) }

    val permissions = remember(permTick) { GuardianHub.checkPermissions(context) }
    val authCapability = remember(permTick) { AppLockManager.capability(context) }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        permTick++
        if (!granted) {
            GuardianHub.openPermissionSettings(context, "notifications")
        }
    }

    val legacyCredentialLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val ok = result.resultCode == Activity.RESULT_OK
        AppLockManager.handleDeviceCredentialResult(ProtectedSection.GUARDIAN_SETTINGS, ok)
        Toast.makeText(
            context,
            if (ok) "Device lock verified" else "Authentication cancelled",
            Toast.LENGTH_SHORT
        ).show()
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permTick++
                scope.launch { habitMonitor.refreshToday() }
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        habitMonitor.refreshToday()
        policyEvaluator.evaluateCurrentBattery()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .settingsScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(SettingsGap)
    ) {
        // Horizontal section selector
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GuardianTab.entries.forEach { tab ->
                FilterChip(
                    selected = selectedTab == tab,
                    onClick = { selectedTab = tab },
                    label = { Text(tab.label, maxLines = 1) }
                )
            }
        }

        when (selectedTab) {
            GuardianTab.OVERVIEW -> OverviewSection(
                run247 = run247,
                runtime = runtime,
                snapshot = snapshot,
                activeRules = rules.count { it.enabled },
                totalRules = rules.size,
                permissions = permissions,
                alerts = alerts,
                battery = batterySample,
                onToggle247 = { enabled ->
                    GuardianHub.setRun247Enabled(context, enabled)
                },
                onPauseToggle = {
                    if (runtime.isPaused) ReetGuardianService.resume(context)
                    else ReetGuardianService.pause(context)
                },
                onStop = {
                    GuardianHub.setRun247Enabled(context, false)
                },
                onRefresh = {
                    ReetGuardianService.refreshNow(context)
                    scope.launch {
                        habitMonitor.refreshToday()
                        policyEvaluator.evaluateCurrentBattery()
                    }
                    permTick++
                },
                onNavigate = { selectedTab = it }
            )

            GuardianTab.HABITS -> HabitsSection(
                snapshot = snapshot,
                onRefresh = {
                    scope.launch { habitMonitor.refreshToday() }
                    permTick++
                },
                onOpenUsageAccess = {
                    GuardianHub.openPermissionSettings(context, "usage_access")
                }
            )

            GuardianTab.TRIGGERS -> TriggersSection(
                rules = rules,
                recentEvents = triggerEvents,
                onAddRule = { showCreateRule = true },
                onEditRule = { editingRule = it },
                onToggleRule = { id, enabled -> triggerEngine.setRuleEnabled(id, enabled) },
                onDeleteRule = { id -> triggerEngine.deleteRule(id) },
                onResetDefaults = { triggerEngine.resetToDefaults() },
                onClearEvents = { triggerEngine.clearEvents() }
            )

            GuardianTab.PERMISSIONS -> PermissionsSection(
                permissions = permissions,
                onRequest = { item ->
                    if (item.key == "notifications" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !item.granted) {
                        notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        GuardianHub.openPermissionSettings(context, item.key)
                    }
                },
                onRefresh = { permTick++ }
            )

            GuardianTab.POLICIES -> PoliciesSection(
                config = policyConfig,
                battery = batterySample,
                alerts = alerts,
                isQuietNow = policyEvaluator.isQuietHoursNow(policyConfig),
                onUpdate = { transform -> policyEvaluator.updateConfig(transform) },
                onEvaluateNow = {
                    val created = policyEvaluator.evaluateCurrentBattery()
                    Toast.makeText(
                        context,
                        if (created.isEmpty()) "All battery checks look good" else "${created.size} alert(s) triggered",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                onClearAlerts = { policyEvaluator.clearAlerts() }
            )

            GuardianTab.APP_LOCK -> AppLockSection(
                config = appLockConfig,
                capability = authCapability,
                onToggleEnabled = { enabled ->
                    AppLockManager.updateConfig(context) { it.copy(enabled = enabled) }
                },
                onToggleCredentialFallback = { allow ->
                    AppLockManager.updateConfig(context) { it.copy(allowDeviceCredential = allow) }
                },
                onSelectTimeout = { mins ->
                    AppLockManager.updateConfig(context) { it.copy(relockTimeoutMinutes = mins) }
                },
                onToggleSection = { section, locked ->
                    AppLockManager.setSectionLocked(context, section, locked)
                },
                onTestAuth = {
                    val activity = context.findActivity()
                    if (activity == null) {
                        Toast.makeText(context, "Open from an activity to authenticate", Toast.LENGTH_SHORT).show()
                    } else {
                        AppLockManager.authenticate(
                            activity = activity,
                            section = ProtectedSection.GUARDIAN_SETTINGS,
                            title = "Verify Reet App Lock",
                            subtitle = "Confirm your biometric or device screen lock",
                            requirePrompt = true,
                            onNeedsLegacyCredential = { intent -> legacyCredentialLauncher.launch(intent) },
                            onSuccess = {
                                Toast.makeText(context, "Verified successfully", Toast.LENGTH_SHORT).show()
                            },
                            onFailure = { msg ->
                                if (!msg.isNullOrBlank()) {
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                }
                            }
                        )
                    }
                },
                onLockAllNow = {
                    AppLockManager.lockAll()
                    Toast.makeText(context, "All protected sections locked", Toast.LENGTH_SHORT).show()
                },
                onOpenSecuritySettings = {
                    runCatching { context.startActivity(AppLockManager.openSecuritySettingsIntent()) }
                }
            )
        }

        Spacer(Modifier.height(24.dp))
    }

    if (showCreateRule || editingRule != null) {
        TriggerRuleDialog(
            initial = editingRule,
            onDismiss = {
                showCreateRule = false
                editingRule = null
            },
            onSave = { saved ->
                if (editingRule == null) triggerEngine.addRule(saved)
                else triggerEngine.updateRule(saved)
                showCreateRule = false
                editingRule = null
            }
        )
    }
}

// ================================================================================================ Overview

@Composable
private fun OverviewSection(
    run247: Boolean,
    runtime: GuardianRuntimeState,
    snapshot: DailyHabitSnapshot,
    activeRules: Int,
    totalRules: Int,
    permissions: List<GuardianPermissionItem>,
    alerts: List<GuardianAlert>,
    battery: BatteryHealthSample?,
    onToggle247: (Boolean) -> Unit,
    onPauseToggle: () -> Unit,
    onStop: () -> Unit,
    onRefresh: () -> Unit,
    onNavigate: (GuardianTab) -> Unit
) {
    val statusColor = when {
        runtime.isRunning && runtime.isPaused -> AppColors.warning
        runtime.isRunning && runtime.adaptiveThrottled -> AppColors.warning
        runtime.isRunning -> Color(0xFF22C55E)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    SettingsCardRow {
        SettingsGroupLabel("24/7 Phone Guardian")
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(statusColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Outlined.Shield, null, tint = statusColor)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    runtime.statusText,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = statusColor
                )
                val intervalMin = (runtime.currentIntervalMs / 60_000L).coerceAtLeast(1L)
                Text(
                    buildString {
                        append(if (runtime.isRunning) "Interval: ${intervalMin}m" else "Foreground service off")
                        if (runtime.lastTickMs > 0L) append(" · Last tick ${formatTime(runtime.lastTickMs)}")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        SettingsRule()
        SettingsSwitch(
            title = "Run 24/7 in Background",
            checked = run247,
            onChange = onToggle247,
            hint = "Keeps a low-priority notification and restarts after reboot when enabled"
        )
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onPauseToggle,
                enabled = runtime.isRunning,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    if (runtime.isPaused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                    null,
                    Modifier.size(18.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(if (runtime.isPaused) "Resume" else "Pause")
            }
            OutlinedButton(
                onClick = onStop,
                enabled = runtime.isRunning || run247,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Outlined.Stop, null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Stop")
            }
            OutlinedButton(onClick = onRefresh) {
                Icon(Icons.Outlined.Refresh, "Refresh", Modifier.size(18.dp))
            }
        }
    }

    // Quick metrics grid
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MetricTile(
            label = "Screen Time",
            value = if (snapshot.hasPermission) PhoneHabitMonitor.formatDuration(snapshot.totalScreenTimeMs) else "Off",
            accent = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
            onClick = { onNavigate(GuardianTab.HABITS) }
        )
        MetricTile(
            label = "Triggers",
            value = "$activeRules / $totalRules",
            accent = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.weight(1f),
            onClick = { onNavigate(GuardianTab.TRIGGERS) }
        )
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val granted = permissions.count { it.granted }
        MetricTile(
            label = "Permissions",
            value = "$granted / ${permissions.size}",
            accent = if (granted == permissions.size) Color(0xFF22C55E) else AppColors.warning,
            modifier = Modifier.weight(1f),
            onClick = { onNavigate(GuardianTab.PERMISSIONS) }
        )
        MetricTile(
            label = "Alerts",
            value = alerts.size.toString(),
            accent = if (alerts.any { it.severity == GuardianAlertSeverity.CRITICAL }) AppColors.danger else MaterialTheme.colorScheme.secondary,
            modifier = Modifier.weight(1f),
            onClick = { onNavigate(GuardianTab.POLICIES) }
        )
    }

    if (battery != null) {
        SettingsCardRow {
            SettingsGroupLabel("Device Telemetry")
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.BatterySaver, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text(
                        "${battery.levelPercent}% · ${"%.1f".format(battery.temperatureC)}°C",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        buildString {
                            append(if (battery.isCharging) "Charging" else "On battery")
                            if (battery.isPowerSaveMode) append(" · Battery Saver ON")
                            if (runtime.adaptiveThrottled) append(" · Polling throttled")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun MetricTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = accent)
        }
    }
}

// ================================================================================================ Habits

@Composable
private fun HabitsSection(
    snapshot: DailyHabitSnapshot,
    onRefresh: () -> Unit,
    onOpenUsageAccess: () -> Unit
) {
    if (!snapshot.hasPermission) {
        SettingsCardRow {
            SettingsGroupLabel("Usage Access Needed")
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "Grant official Usage Access so Guardian can measure daily screen time, top apps, categories, and unlock counts locally on your device.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(onClick = onOpenUsageAccess) {
                    Text("Open Usage Access Settings")
                }
            }
        }
        return
    }

    SettingsCardRow {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(end = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SettingsGroupLabel("Today's Habits (${snapshot.dateKey})")
            IconButton(onClick = onRefresh) {
                Icon(Icons.Outlined.Refresh, "Refresh habits")
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    PhoneHabitMonitor.formatDuration(snapshot.totalScreenTimeMs),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    "Total screen time today",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${snapshot.unlockCount} unlocks", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text("${snapshot.sessionCount} sessions", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        // 24-hour bar chart
        Spacer(Modifier.height(6.dp))
        Text(
            "Hourly Activity (0–23h)",
            Modifier.padding(horizontal = 16.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        HourlyUsageChart(
            minutes = snapshot.hourlyUsageMinutes,
            modifier = Modifier
                .fillMaxWidth()
                .height(92.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }

    if (snapshot.categoryBreakdown.isNotEmpty()) {
        SettingsCardRow {
            SettingsGroupLabel("Category Breakdown")
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                snapshot.categoryBreakdown.forEach { cat ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(cat.category, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                "${PhoneHabitMonitor.formatDuration(cat.totalTimeMs)} (${cat.sharePercent}%)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        LinearProgressIndicator(
                            progress = { (cat.sharePercent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                        )
                    }
                }
            }
        }
    }

    SettingsCardRow {
        SettingsGroupLabel("Top Apps")
        if (snapshot.topApps.isEmpty()) {
            Text(
                "No app usage recorded yet today.",
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            val maxTime = snapshot.topApps.maxOf { it.totalTimeMs }.coerceAtLeast(1L)
            snapshot.topApps.forEachIndexed { idx, app ->
                if (idx > 0) SettingsRule()
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                app.appLabel,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "${app.category} · ${app.launchCount} opens",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            PhoneHabitMonitor.formatDuration(app.totalTimeMs),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    LinearProgressIndicator(
                        progress = { (app.totalTimeMs.toFloat() / maxTime.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp))
                    )
                }
            }
        }
    }
}

@Composable
private fun HourlyUsageChart(minutes: List<Int>, modifier: Modifier = Modifier) {
    val barColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val safe = if (minutes.size == 24) minutes else List(24) { minutes.getOrElse(it) { 0 } }
    val peak = (safe.maxOrNull() ?: 1).coerceAtLeast(10)

    Column(modifier) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            val count = 24
            val gap = 3.dp.toPx()
            val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(2f)
            for (i in 0 until count) {
                val x = i * (barWidth + gap)
                drawRoundRect(
                    color = trackColor,
                    topLeft = Offset(x, 0f),
                    size = Size(barWidth, size.height),
                    cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                )
                val frac = (safe[i].toFloat() / peak.toFloat()).coerceIn(0f, 1f)
                if (frac > 0f) {
                    val h = (size.height * frac).coerceAtLeast(4.dp.toPx())
                    drawRoundRect(
                        color = barColor,
                        topLeft = Offset(x, size.height - h),
                        size = Size(barWidth, h),
                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("0h", "6h", "12h", "18h", "23h").forEach { lbl ->
                Text(lbl, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

// ================================================================================================ Triggers

@Composable
private fun TriggersSection(
    rules: List<DeviceTriggerRule>,
    recentEvents: List<TriggerEvent>,
    onAddRule: () -> Unit,
    onEditRule: (DeviceTriggerRule) -> Unit,
    onToggleRule: (String, Boolean) -> Unit,
    onDeleteRule: (String) -> Unit,
    onResetDefaults: () -> Unit,
    onClearEvents: () -> Unit
) {
    SettingsCardRow {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 0.dp, end = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SettingsGroupLabel("Device Trigger Rules (${rules.size})")
            Row {
                TextButton(onClick = onResetDefaults) { Text("Defaults") }
                Button(onClick = onAddRule, modifier = Modifier.padding(end = 4.dp)) {
                    Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add")
                }
            }
        }
        if (rules.isEmpty()) {
            Text(
                "No rules yet. Tap Add to create a charging, battery, headset, screen, time window, or app trigger.",
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            rules.forEachIndexed { idx, rule ->
                if (idx > 0) SettingsRule()
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(rule.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                            Text(
                                describeRule(rule),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "Action: ${rule.actionType.label} · Cooldown ${rule.cooldownMinutes}m · Fired ${rule.triggerCount}×",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = rule.enabled,
                            onCheckedChange = { onToggleRule(rule.id, it) }
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { onEditRule(rule) }) {
                            Icon(Icons.Outlined.Edit, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Edit")
                        }
                        TextButton(onClick = { onDeleteRule(rule.id) }) {
                            Icon(Icons.Outlined.Delete, null, Modifier.size(16.dp), tint = AppColors.danger)
                            Spacer(Modifier.width(4.dp))
                            Text("Delete", color = AppColors.danger)
                        }
                    }
                }
            }
        }
    }

    SettingsCardRow {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(end = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SettingsGroupLabel("Recent Trigger Events")
            if (recentEvents.isNotEmpty()) {
                TextButton(onClick = onClearEvents) { Text("Clear") }
            }
        }
        if (recentEvents.isEmpty()) {
            Text(
                "No triggers have fired yet.",
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            recentEvents.take(15).forEachIndexed { idx, ev ->
                if (idx > 0) SettingsRule()
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(ev.ruleName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(formatTime(ev.timestampMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(ev.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private fun describeRule(rule: DeviceTriggerRule): String = when (rule.conditionType) {
    TriggerConditionType.BATTERY_BELOW -> "When battery ≤ ${rule.thresholdPercent}%"
    TriggerConditionType.TIME_WINDOW ->
        "Between ${DeviceTriggerEngine.formatMinute(rule.startMinuteOfDay)} and ${DeviceTriggerEngine.formatMinute(rule.endMinuteOfDay)}"
    TriggerConditionType.FOREGROUND_APP_OPENED ->
        "When app opens: ${rule.targetPackage.ifBlank { "(not set)" }}"
    else -> "When ${rule.conditionType.label.lowercase(Locale.US)}"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TriggerRuleDialog(
    initial: DeviceTriggerRule?,
    onDismiss: () -> Unit,
    onSave: (DeviceTriggerRule) -> Unit
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var condition by remember { mutableStateOf(initial?.conditionType ?: TriggerConditionType.BATTERY_BELOW) }
    var thresholdText by remember { mutableStateOf((initial?.thresholdPercent ?: 20).toString()) }
    var startHourText by remember { mutableStateOf(((initial?.startMinuteOfDay ?: 23 * 60) / 60).toString()) }
    var endHourText by remember { mutableStateOf(((initial?.endMinuteOfDay ?: 7 * 60) / 60).toString()) }
    var targetPkg by remember { mutableStateOf(initial?.targetPackage ?: "") }
    var action by remember { mutableStateOf(initial?.actionType ?: TriggerActionType.SHOW_NOTIFICATION) }
    var actionMessage by remember { mutableStateOf(initial?.actionMessage ?: "") }
    var throttleText by remember { mutableStateOf((initial?.throttleMultiplier ?: 2.0f).toString()) }
    var sceneKey by remember { mutableStateOf(initial?.sceneHookKey ?: "") }
    var cooldownText by remember { mutableStateOf((initial?.cooldownMinutes ?: 15).toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "New Trigger Rule" else "Edit Trigger Rule") },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Rule name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Condition", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TriggerConditionType.entries.forEach { c ->
                        FilterChip(
                            selected = condition == c,
                            onClick = { condition = c },
                            label = { Text(c.label, fontSize = 12.sp) }
                        )
                    }
                }
                when (condition) {
                    TriggerConditionType.BATTERY_BELOW -> OutlinedTextField(
                        value = thresholdText,
                        onValueChange = { thresholdText = it.filter(Char::isDigit) },
                        label = { Text("Battery threshold (%)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    TriggerConditionType.TIME_WINDOW -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = startHourText,
                            onValueChange = { startHourText = it.filter(Char::isDigit) },
                            label = { Text("Start hour (0–23)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = endHourText,
                            onValueChange = { endHourText = it.filter(Char::isDigit) },
                            label = { Text("End hour (0–23)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    TriggerConditionType.FOREGROUND_APP_OPENED -> OutlinedTextField(
                        value = targetPkg,
                        onValueChange = { targetPkg = it },
                        label = { Text("Package name (e.g. com.instagram.android)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    else -> Unit
                }

                Text("Action", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TriggerActionType.entries.forEach { a ->
                        FilterChip(
                            selected = action == a,
                            onClick = { action = a },
                            label = { Text(a.label, fontSize = 12.sp) }
                        )
                    }
                }
                OutlinedTextField(
                    value = actionMessage,
                    onValueChange = { actionMessage = it },
                    label = { Text("Message / note (optional)") },
                    modifier = Modifier.fillMaxWidth()
                )
                if (action == TriggerActionType.ADJUST_THROTTLE) {
                    OutlinedTextField(
                        value = throttleText,
                        onValueChange = { throttleText = it },
                        label = { Text("Polling multiplier (1.0–6.0)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (action == TriggerActionType.SCENE_HOOK) {
                    OutlinedTextField(
                        value = sceneKey,
                        onValueChange = { sceneKey = it },
                        label = { Text("Scene hook key") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(
                    value = cooldownText,
                    onValueChange = { cooldownText = it.filter(Char::isDigit) },
                    label = { Text("Cooldown (minutes)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val rule = (initial ?: DeviceTriggerRule(name = "", conditionType = condition)).copy(
                        name = name.trim().ifBlank { condition.label },
                        conditionType = condition,
                        thresholdPercent = (thresholdText.toIntOrNull() ?: 20).coerceIn(1, 100),
                        startMinuteOfDay = (startHourText.toIntOrNull() ?: 23).coerceIn(0, 23) * 60,
                        endMinuteOfDay = (endHourText.toIntOrNull() ?: 7).coerceIn(0, 23) * 60,
                        targetPackage = targetPkg.trim(),
                        actionType = action,
                        actionMessage = actionMessage.trim(),
                        throttleMultiplier = (throttleText.toFloatOrNull() ?: 2.0f).coerceIn(1.0f, 6.0f),
                        sceneHookKey = sceneKey.trim(),
                        cooldownMinutes = (cooldownText.toIntOrNull() ?: 15).coerceIn(1, 1440)
                    )
                    onSave(rule)
                }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

// ================================================================================================ Permissions

@Composable
private fun PermissionsSection(
    permissions: List<GuardianPermissionItem>,
    onRequest: (GuardianPermissionItem) -> Unit,
    onRefresh: () -> Unit
) {
    SettingsCardRow {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(end = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SettingsGroupLabel("Permissions Checklist (${permissions.count { it.granted }}/${permissions.size})")
            IconButton(onClick = onRefresh) {
                Icon(Icons.Outlined.Refresh, "Refresh permissions")
            }
        }
        permissions.forEachIndexed { idx, item ->
            if (idx > 0) SettingsRule()
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    if (item.granted) Icons.Outlined.CheckCircle else Icons.Outlined.WarningAmber,
                    null,
                    tint = if (item.granted) Color(0xFF22C55E) else AppColors.warning
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(item.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text(item.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "${if (item.granted) "Granted" else "Missing"} · ${item.requiredFor}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (item.granted) Color(0xFF22C55E) else AppColors.warning
                    )
                }
                OutlinedButton(onClick = { onRequest(item) }) {
                    Text(if (item.granted) "Manage" else "Grant")
                }
            }
        }
    }
}

// ================================================================================================ Policies

@Composable
private fun PoliciesSection(
    config: GuardianPolicyConfig,
    battery: BatteryHealthSample?,
    alerts: List<GuardianAlert>,
    isQuietNow: Boolean,
    onUpdate: ((GuardianPolicyConfig) -> GuardianPolicyConfig) -> Unit,
    onEvaluateNow: () -> Unit,
    onClearAlerts: () -> Unit
) {
    SettingsCardRow {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(end = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SettingsGroupLabel("Battery & AI Quota Guardian")
            TextButton(onClick = onEvaluateNow) { Text("Check now") }
        }
        if (battery != null) {
            Text(
                "Current: ${battery.levelPercent}% · ${"%.1f".format(battery.temperatureC)}°C · " +
                    "${if (battery.isCharging) "Charging" else "Discharging"}" +
                    if (isQuietNow) " · Quiet Hours active" else "",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        SettingsRule()
        SettingsSwitch(
            title = "Low Battery Alert",
            checked = config.lowBatteryAlertEnabled,
            onChange = { on -> onUpdate { it.copy(lowBatteryAlertEnabled = on) } },
            hint = "Alert below ${config.lowBatteryThreshold}%"
        )
        if (config.lowBatteryAlertEnabled) {
            PolicySliderRow(
                label = "Low battery threshold",
                value = config.lowBatteryThreshold.toFloat(),
                range = 5f..40f,
                valueLabel = "${config.lowBatteryThreshold}%",
                onChange = { v -> onUpdate { it.copy(lowBatteryThreshold = v.toInt()) } }
            )
        }
        SettingsRule()
        SettingsSwitch(
            title = "Overheating Alert",
            checked = config.overheatAlertEnabled,
            onChange = { on -> onUpdate { it.copy(overheatAlertEnabled = on) } },
            hint = "Alert above ${"%.1f".format(config.overheatThresholdC)}°C"
        )
        if (config.overheatAlertEnabled) {
            PolicySliderRow(
                label = "Temperature limit",
                value = config.overheatThresholdC,
                range = 36f..50f,
                valueLabel = "${"%.0f".format(config.overheatThresholdC)}°C",
                onChange = { v -> onUpdate { it.copy(overheatThresholdC = v) } }
            )
        }
        SettingsRule()
        SettingsSwitch(
            title = "Rapid Drain Alert",
            checked = config.rapidDrainAlertEnabled,
            onChange = { on -> onUpdate { it.copy(rapidDrainAlertEnabled = on) } },
            hint = "Alert above ${"%.0f".format(config.rapidDrainPercentPerHour)}%/hr"
        )
        SettingsRule()
        SettingsSwitch(
            title = "Repeated Error Alert",
            checked = config.repeatedErrorAlertEnabled,
            onChange = { on -> onUpdate { it.copy(repeatedErrorAlertEnabled = on) } },
            hint = "Alert after ${config.repeatedErrorThreshold} errors in a short window"
        )
        SettingsRule()
        SettingsSwitch(
            title = "AI Quota Warning",
            checked = config.quotaWarningEnabled,
            onChange = { on -> onUpdate { it.copy(quotaWarningEnabled = on) } },
            hint = "Warn at ${config.quotaWarningPercent}% usage"
        )
        if (config.quotaWarningEnabled) {
            PolicySliderRow(
                label = "Quota warning threshold",
                value = config.quotaWarningPercent.toFloat(),
                range = 50f..95f,
                valueLabel = "${config.quotaWarningPercent}%",
                onChange = { v -> onUpdate { it.copy(quotaWarningPercent = v.toInt()) } }
            )
        }
        SettingsRule()
        SettingsSwitch(
            title = "Quiet Hours",
            checked = config.quietHoursEnabled,
            onChange = { on -> onUpdate { it.copy(quietHoursEnabled = on) } },
            hint = "Suppress alert notifications from ${DeviceTriggerEngine.formatMinute(config.quietStartMinute)} to ${DeviceTriggerEngine.formatMinute(config.quietEndMinute)}"
        )
        if (config.quietHoursEnabled) {
            PolicySliderRow(
                label = "Quiet start hour",
                value = (config.quietStartMinute / 60).toFloat(),
                range = 0f..23f,
                valueLabel = DeviceTriggerEngine.formatMinute(config.quietStartMinute),
                onChange = { v -> onUpdate { it.copy(quietStartMinute = v.toInt() * 60) } }
            )
            PolicySliderRow(
                label = "Quiet end hour",
                value = (config.quietEndMinute / 60).toFloat(),
                range = 0f..23f,
                valueLabel = DeviceTriggerEngine.formatMinute(config.quietEndMinute),
                onChange = { v -> onUpdate { it.copy(quietEndMinute = v.toInt() * 60) } }
            )
        }
    }

    SettingsCardRow {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(end = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SettingsGroupLabel("Policy Alerts (${alerts.size})")
            if (alerts.isNotEmpty()) {
                TextButton(onClick = onClearAlerts) { Text("Clear") }
            }
        }
        if (alerts.isEmpty()) {
            Text(
                "No Guardian policy alerts recorded.",
                Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            alerts.take(20).forEachIndexed { idx, alert ->
                if (idx > 0) SettingsRule()
                val sevColor = when (alert.severity) {
                    GuardianAlertSeverity.CRITICAL -> AppColors.danger
                    GuardianAlertSeverity.WARNING -> AppColors.warning
                    GuardianAlertSeverity.INFO -> MaterialTheme.colorScheme.primary
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(alert.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = sevColor)
                        Text(formatTime(alert.timestampMs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(alert.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (alert.suppressedByQuietHours) {
                        Text("Silenced by Quiet Hours", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun PolicySliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    valueLabel: String,
    onChange: (Float) -> Unit
) {
    var local by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(valueLabel, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = local,
            onValueChange = { local = it },
            onValueChangeFinished = { onChange(local) },
            valueRange = range
        )
    }
}

// ================================================================================================ App Lock

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppLockSection(
    config: ai.antigem.data.guardian.AppLockConfig,
    capability: AuthCapability,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleCredentialFallback: (Boolean) -> Unit,
    onSelectTimeout: (Int) -> Unit,
    onToggleSection: (ProtectedSection, Boolean) -> Unit,
    onTestAuth: () -> Unit,
    onLockAllNow: () -> Unit,
    onOpenSecuritySettings: () -> Unit
) {
    val available = capability != AuthCapability.UNAVAILABLE

    SettingsCardRow {
        SettingsGroupLabel("Biometric & Device App Lock")
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                if (available) Icons.Outlined.Lock else Icons.Outlined.LockOpen,
                null,
                tint = if (available) Color(0xFF22C55E) else AppColors.warning
            )
            Column(Modifier.weight(1f)) {
                Text(capability.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    if (available) "Uses official Android BiometricPrompt / KeyguardManager"
                    else "Enroll a PIN, pattern, or fingerprint in Android Security settings",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        SettingsRule()
        SettingsSwitch(
            title = "Enable App Lock",
            checked = config.enabled,
            enabled = available,
            onChange = onToggleEnabled,
            hint = "Require OS authentication before opening selected sensitive sections"
        )
        SettingsSwitch(
            title = "Allow PIN / Pattern Fallback",
            checked = config.allowDeviceCredential,
            enabled = available && config.enabled,
            onChange = onToggleCredentialFallback,
            hint = "Fall back to device screen lock when biometric isn't used"
        )
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Auto re-lock timeout", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0 to "Always", 1 to "1m", 5 to "5m", 15 to "15m", 30 to "30m").forEach { (mins, label) ->
                    FilterChip(
                        selected = config.relockTimeoutMinutes == mins,
                        onClick = { onSelectTimeout(mins) },
                        label = { Text(label) }
                    )
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(onClick = onTestAuth, enabled = available, modifier = Modifier.weight(1f)) {
                Text("Test Unlock")
            }
            OutlinedButton(onClick = onLockAllNow, modifier = Modifier.weight(1f)) {
                Text("Lock All Now")
            }
        }
        if (!available) {
            TextButton(onClick = onOpenSecuritySettings, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                Text("Open Android Security Settings")
            }
        }
    }

    SettingsCardRow {
        SettingsGroupLabel("Protected Sections")
        ProtectedSection.entries.forEachIndexed { idx, section ->
            if (idx > 0) SettingsRule()
            SettingsSwitch(
                title = section.label,
                checked = section.name in config.lockedSections,
                enabled = config.enabled && available,
                onChange = { locked -> onToggleSection(section, locked) },
                hint = section.description
            )
        }
    }
}

private fun formatTime(ms: Long): String =
    SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}
