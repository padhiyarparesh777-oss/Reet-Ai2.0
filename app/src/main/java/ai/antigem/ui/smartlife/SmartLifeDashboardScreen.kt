@file:OptIn(ExperimentalLayoutApi::class)

package ai.antigem.ui.smartlife

import ai.antigem.data.andee.brain.SceneStore
import ai.antigem.data.smartlife.ActionItem
import ai.antigem.data.smartlife.BrainCategory
import ai.antigem.data.smartlife.BrainHit
import ai.antigem.data.smartlife.InboxPriority
import ai.antigem.data.smartlife.MeetingRecording
import ai.antigem.data.smartlife.MeetingSummary
import ai.antigem.data.smartlife.MeetingSummaryBuilder
import ai.antigem.data.smartlife.NotificationGroup
import ai.antigem.data.smartlife.NotificationInboxAnalyzer
import ai.antigem.data.smartlife.RoutineAction
import ai.antigem.data.smartlife.RoutineActionType
import ai.antigem.data.smartlife.RoutineAutomationStore
import ai.antigem.data.smartlife.RoutineTrigger
import ai.antigem.data.smartlife.RoutineTriggerType
import ai.antigem.data.smartlife.SecondBrainIndex
import ai.antigem.data.smartlife.SmartRoutine
import ai.antigem.ui.components.pet.PetNotificationListener
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private val CardShape = RoundedCornerShape(18.dp)

/**
 * Smart Life Module 2 dashboard: 4 Material 3 tabs for Routines & Scenes, Notification Inbox,
 * Meetings & Actions, and Second Brain / Wiki Explorer.
 *
 * Public entry point for the app integrator:
 *   SmartLifeDashboardScreen(onBack = { ... })
 */
@Composable
fun SmartLifeDashboardScreen(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null
) {
    val context = LocalContext.current
    var tab by rememberSaveable { mutableStateOf(0) }

    if (onBack != null) {
        BackHandler(onBack = onBack)
    }

    val tabs = listOf(
        "Routines" to Icons.Outlined.Bolt,
        "Inbox" to Icons.Outlined.Notifications,
        "Meetings" to Icons.Outlined.Mic,
        "Second Brain" to Icons.Outlined.Psychology
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Outlined.ArrowBack, contentDescription = "Back")
                }
            } else {
                Spacer(Modifier.width(8.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    "Smart Life",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "Routines · Inbox · Meetings · Second Brain",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                Icons.Outlined.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 12.dp)
            )
        }

        TabRow(selectedTabIndex = tab) {
            tabs.forEachIndexed { index, (label, icon) ->
                Tab(
                    selected = tab == index,
                    onClick = { tab = index },
                    icon = { Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp)) },
                    text = { Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium) }
                )
            }
        }

        when (tab) {
            0 -> RoutinesTab()
            1 -> InboxTab()
            2 -> MeetingsTab()
            else -> SecondBrainTab()
        }
    }
}

// ---------------------------------------------------------------------------
// Tab 1: Routines & Scenes
// ---------------------------------------------------------------------------

@Composable
private fun RoutinesTab() {
    val context = LocalContext.current
    val activeScene by SceneStore.activeScene.collectAsState()
    var routines by remember { mutableStateOf(RoutineAutomationStore.list(context)) }
    var status by remember { mutableStateOf<String?>(null) }
    var editorTarget by remember { mutableStateOf<SmartRoutine?>(null) }
    var editorOpen by remember { mutableStateOf(false) }

    fun refresh() {
        routines = RoutineAutomationStore.list(context)
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            shape = CardShape,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f))
        ) {
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Bolt, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    ArcTextTitle("IFTTT-style Routines")
                    Spacer(Modifier.weight(1f))
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Text(
                            text = "Scene: ${activeScene ?: "none"}",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Triggers: ${RoutineTriggerType.values().joinToString(", ") { it.label }}. Tap any routine to run it now.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = {
                    editorTarget = null
                    editorOpen = true
                },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("New Routine")
            }
            OutlinedButton(onClick = {
                RoutineAutomationStore.resetPresets(context)
                refresh()
                status = "Built-in presets restored."
            }) {
                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Presets")
            }
        }

        status?.let { msg ->
            StatusBanner(msg)
        }

        if (routines.isEmpty()) {
            EmptyState("No routines yet. Tap New Routine to create your first automation.")
        }

        routines.forEach { routine ->
            RoutineCard(
                routine = routine,
                onToggle = { enabled ->
                    RoutineAutomationStore.setEnabled(context, routine.id, enabled)
                    refresh()
                },
                onRun = {
                    status = RoutineAutomationStore.runRoutine(context, routine.id)
                    refresh()
                },
                onEdit = {
                    editorTarget = routine
                    editorOpen = true
                },
                onDelete = {
                    if (RoutineAutomationStore.delete(context, routine.id)) {
                        status = "Deleted routine '${routine.name}'."
                        refresh()
                    }
                }
            )
        }
        Spacer(Modifier.height(12.dp))
    }

    if (editorOpen) {
        RoutineEditorDialog(
            initial = editorTarget,
            onDismiss = { editorOpen = false },
            onSave = { saved ->
                RoutineAutomationStore.save(context, saved)
                editorOpen = false
                status = "Saved routine '${saved.name}'."
                refresh()
            }
        )
    }
}

@Composable
private fun ArcTextTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun RoutineCard(
    routine: SmartRoutine,
    onToggle: (Boolean) -> Unit,
    onRun: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            routine.name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (routine.builtIn) {
                            Spacer(Modifier.width(6.dp))
                            SmallTag("PRESET", MaterialTheme.colorScheme.primary)
                        }
                    }
                    if (routine.description.isNotBlank()) {
                        Text(
                            routine.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(checked = routine.enabled, onCheckedChange = onToggle)
            }

            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SmallTag("Trigger · ${routine.trigger.describe()}", MaterialTheme.colorScheme.primary)
                routine.actions.forEach { action ->
                    SmallTag(action.describe(), MaterialTheme.colorScheme.tertiary)
                }
            }

            if (routine.runCount > 0 && routine.lastRunAtMs > 0L) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Ran ${routine.runCount}× · last ${formatTime(routine.lastRunAtMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(onClick = onRun, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Run Now")
                }
                OutlinedButton(onClick = onEdit) {
                    Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Edit")
                }
                if (!routine.builtIn) {
                    TextButton(onClick = onDelete) {
                        Icon(Icons.Outlined.Delete, contentDescription = "Delete", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun RoutineEditorDialog(
    initial: SmartRoutine?,
    onDismiss: () -> Unit,
    onSave: (SmartRoutine) -> Unit
) {
    val key = initial?.id ?: "new"
    var name by remember(key) { mutableStateOf(initial?.name.orEmpty()) }
    var description by remember(key) { mutableStateOf(initial?.description.orEmpty()) }
    var triggerType by remember(key) { mutableStateOf(initial?.trigger?.type ?: RoutineTriggerType.MANUAL) }
    var triggerParam by remember(key) { mutableStateOf(initial?.trigger?.param.orEmpty()) }
    var actionType by remember(key) {
        mutableStateOf(initial?.actions?.firstOrNull()?.type ?: RoutineActionType.RUN_SCENE)
    }
    var actionParam by remember(key) {
        mutableStateOf(initial?.actions?.firstOrNull()?.param.orEmpty())
    }
    var enabled by remember(key) { mutableStateOf(initial?.enabled ?: true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "New Routine" else "Edit Routine") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Routine name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description (optional)") },
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Trigger", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    RoutineTriggerType.values().forEach { type ->
                        FilterChip(
                            selected = triggerType == type,
                            onClick = { triggerType = type },
                            label = { Text(type.label, fontSize = 12.sp) }
                        )
                    }
                }
                if (triggerType != RoutineTriggerType.MANUAL) {
                    OutlinedTextField(
                        value = triggerParam,
                        onValueChange = { triggerParam = it },
                        label = { Text(triggerParamLabel(triggerType)) },
                        placeholder = { Text(triggerParamHint(triggerType)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                HorizontalDivider()
                Text("Action", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    RoutineActionType.values().forEach { type ->
                        FilterChip(
                            selected = actionType == type,
                            onClick = { actionType = type },
                            label = { Text(type.label, fontSize = 12.sp) }
                        )
                    }
                }
                OutlinedTextField(
                    value = actionParam,
                    onValueChange = { actionParam = it },
                    label = { Text(actionParamLabel(actionType)) },
                    placeholder = { Text(actionParamHint(actionType)) },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Enabled", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    SmartRoutine(
                        id = initial?.id ?: UUID.randomUUID().toString().take(8),
                        name = name.trim().ifBlank { "My Routine" },
                        description = description.trim(),
                        trigger = RoutineTrigger(triggerType, triggerParam.trim()),
                        actions = listOf(RoutineAction(actionType, actionParam.trim())),
                        enabled = enabled,
                        builtIn = initial?.builtIn ?: false,
                        lastRunAtMs = initial?.lastRunAtMs ?: 0L,
                        runCount = initial?.runCount ?: 0
                    )
                )
            }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

private fun triggerParamLabel(type: RoutineTriggerType): String = when (type) {
    RoutineTriggerType.MANUAL -> "Not needed"
    RoutineTriggerType.TIME -> "Time (HH:mm)"
    RoutineTriggerType.CHARGING -> "Charging state"
    RoutineTriggerType.HEADPHONES -> "Headphone state"
    RoutineTriggerType.APP_OPEN -> "App package / name"
    RoutineTriggerType.LOW_BATTERY -> "Battery threshold %"
}

private fun triggerParamHint(type: RoutineTriggerType): String = when (type) {
    RoutineTriggerType.MANUAL -> ""
    RoutineTriggerType.TIME -> "07:00"
    RoutineTriggerType.CHARGING -> "on or off (blank = on)"
    RoutineTriggerType.HEADPHONES -> "connected or disconnected"
    RoutineTriggerType.APP_OPEN -> "com.whatsapp"
    RoutineTriggerType.LOW_BATTERY -> "20"
}

private fun actionParamLabel(type: RoutineActionType): String = when (type) {
    RoutineActionType.RUN_SCENE -> "Scene name"
    RoutineActionType.TOGGLE_DND_HINT -> "Hint text"
    RoutineActionType.SEND_NOTIFICATION -> "Notification message"
    RoutineActionType.ADD_NOTE -> "Note title | content"
    RoutineActionType.RUN_CALLBACK -> "Callback name"
}

private fun actionParamHint(type: RoutineActionType): String = when (type) {
    RoutineActionType.RUN_SCENE -> "focus, coding, driving, meeting, sleep"
    RoutineActionType.TOGGLE_DND_HINT -> "Focus time — quiet notifications"
    RoutineActionType.SEND_NOTIFICATION -> "Routine completed!"
    RoutineActionType.ADD_NOTE -> "Idea | Write it down"
    RoutineActionType.RUN_CALLBACK -> "registered callback name"
}

// ---------------------------------------------------------------------------
// Tab 2: Notification Inbox
// ---------------------------------------------------------------------------

@Composable
private fun InboxTab() {
    val context = LocalContext.current
    var tick by remember { mutableStateOf(0) }
    var groups by remember { mutableStateOf<List<NotificationGroup>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf<String?>(null) }
    var expandedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    val listenerOn = remember(tick) { PetNotificationListener.isAccessEnabled(context) }

    LaunchedEffect(tick) {
        loading = true
        val result = withContext(Dispatchers.IO) {
            val added = NotificationInboxAnalyzer.ingestFromNotifyRules(context)
            added to NotificationInboxAnalyzer.grouped(context)
        }
        groups = result.second
        if (result.first > 0) {
            status = "Pulled ${result.first} notification(s) from NotifyRules history."
        }
        loading = false
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!listenerOn) {
            Card(
                shape = CardShape,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f))
            ) {
                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                    Text(
                        "Notification access is off",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Enable Reet2.0 notification access so new notifications can be saved & triaged locally.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = {
                        runCatching { PetNotificationListener.openSettings(context) }
                    }) {
                        Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Open Notification Access")
                    }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (groups.isEmpty()) "Inbox clear" else "${groups.size} groups · ${groups.sumOf { it.count }} notifications",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(onClick = { tick++ }) {
                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Sync")
            }
            TextButton(onClick = {
                NotificationInboxAnalyzer.clear(context)
                status = "Local inbox cleared."
                tick++
            }) { Text("Clear") }
        }

        status?.let { StatusBanner(it) }

        if (loading && groups.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp)
            }
        } else if (groups.isEmpty()) {
            EmptyState(
                "No notifications logged yet. Send a test notification or tap Sync to pull from NotifyRules history."
            )
        }

        groups.forEach { group ->
            val expanded = group.key in expandedKeys
            InboxGroupCard(
                group = group,
                expanded = expanded,
                onToggleExpand = {
                    expandedKeys = if (expanded) expandedKeys - group.key else expandedKeys + group.key
                },
                onDeleteGroup = {
                    if (NotificationInboxAnalyzer.deleteGroup(context, group.key)) {
                        status = "Cleared ${group.appLabel} · ${group.sender.ifBlank { "notifications" }}."
                        tick++
                    }
                },
                onCopySuggestion = { suggestion -> copySuggestion(context, suggestion) }
            )
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun InboxGroupCard(
    group: NotificationGroup,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onDeleteGroup: () -> Unit,
    onCopySuggestion: (String) -> Unit
) {
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PriorityBadge(group.priority)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        group.sender.ifBlank { group.appLabel },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${group.appLabel} · ${formatTime(group.latest.postedAtMs)}" +
                            if (group.count > 1) " · ${group.count} msgs" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (group.isSpam) {
                    SmallTag("SPAM", Color(0xFFB91C1C))
                    Spacer(Modifier.width(4.dp))
                }
                IconButton(onClick = onDeleteGroup, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.Delete, contentDescription = "Clear group", modifier = Modifier.size(18.dp))
                }
            }

            Spacer(Modifier.height(6.dp))
            Text(
                group.latest.text.ifBlank { "(empty notification)" },
                style = MaterialTheme.typography.bodyMedium
            )
            if (group.latest.matchedRule != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Matched rule: ${group.latest.matchedRule} · score ${group.latest.score}/100",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (group.count > 1) {
                TextButton(onClick = onToggleExpand, contentPadding = PaddingValues(0.dp)) {
                    Text(if (expanded) "Hide older messages" else "Show all ${group.count} messages")
                }
                if (expanded) {
                    group.notifications.drop(1).take(8).forEach { n ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Text(
                                "•",
                                modifier = Modifier.padding(end = 6.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Column(Modifier.weight(1f)) {
                                Text(n.text.ifBlank { "(empty)" }, style = MaterialTheme.typography.bodySmall)
                                Text(
                                    "${formatTime(n.postedAtMs)} · ${n.priority.label}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            if (group.quickReplies.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Quick reply suggestions · tap to copy (never auto-sent)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    group.quickReplies.forEach { suggestion ->
                        FilterChip(
                            selected = false,
                            onClick = { onCopySuggestion(suggestion) },
                            label = { Text(suggestion, fontSize = 12.sp) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PriorityBadge(priority: InboxPriority) {
    val color = when (priority) {
        InboxPriority.VIP -> Color(0xFFE11D48)
        InboxPriority.IMPORTANT -> Color(0xFFD97706)
        InboxPriority.NORMAL -> MaterialTheme.colorScheme.primary
        InboxPriority.LOW -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(shape = RoundedCornerShape(50), color = color.copy(alpha = 0.15f)) {
        Text(
            priority.label,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.SemiBold
        )
    }
}

private fun copySuggestion(context: Context, suggestion: String) {
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("smartlife_reply", suggestion))
    }
    Toast.makeText(context, "Copied — paste & send manually", Toast.LENGTH_SHORT).show()
}

// ---------------------------------------------------------------------------
// Tab 3: Meetings & Actions
// ---------------------------------------------------------------------------

@Composable
private fun MeetingsTab() {
    val context = LocalContext.current
    var recordings by remember { mutableStateOf(MeetingSummaryBuilder.listRecordings(context)) }
    var selectedIndex by remember { mutableStateOf(0) }
    var transcript by remember { mutableStateOf("") }
    var summary by remember { mutableStateOf<MeetingSummary?>(null) }
    var status by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selectedIndex, recordings) {
        recordings.getOrNull(selectedIndex)?.let { rec ->
            if (transcript.isBlank() && summary == null) transcript = rec.note
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Meeting recordings",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(onClick = {
                recordings = MeetingSummaryBuilder.listRecordings(context)
                if (selectedIndex >= recordings.size) selectedIndex = 0
                status = if (recordings.isEmpty()) "No recordings found yet." else "Reloaded ${recordings.size} recording(s)."
            }) {
                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Refresh")
            }
        }

        status?.let { StatusBanner(it) }

        if (recordings.isEmpty()) {
            EmptyState(
                "No meeting recordings yet. Start a meeting from Andee Meetings (Pet settings) and stop it to save a recording here."
            )
            return@Column
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            recordings.take(8).forEachIndexed { index, rec ->
                RecordingRow(
                    recording = rec,
                    selected = index == selectedIndex,
                    onClick = {
                        selectedIndex = index
                        transcript = rec.note
                        summary = null
                        status = null
                    }
                )
            }
        }

        val rec = recordings.getOrNull(selectedIndex)
        if (rec != null) {
            Card(
                shape = CardShape,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            ) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Transcript (optional)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Paste or type meeting notes / transcript. Lines like \"TODO: send report by Friday\" are extracted as action items.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = transcript,
                        onValueChange = { transcript = it },
                        placeholder = { Text("e.g. Rahul: We need to share the design by tomorrow. TODO: book demo call on Friday 3pm.") },
                        minLines = 4,
                        maxLines = 10,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                summary = MeetingSummaryBuilder.buildSummary(rec, transcript)
                                status = "Summary built for '${rec.title}'."
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Build Summary")
                        }
                        OutlinedButton(onClick = {
                            transcript = rec.note
                            summary = null
                        }) { Text("Reset") }
                    }
                }
            }
        }

        summary?.let { s ->
            MeetingSummaryCard(
                summary = s,
                onSaveToNotes = {
                    val entry = MeetingSummaryBuilder.saveToNotebook(context, s)
                    status = "Saved summary note [${entry.id}]" +
                        if (s.actionItems.isNotEmpty()) " + ${s.actionItems.size} todo(s)." else "."
                    Toast.makeText(context, "Saved to Notebook", Toast.LENGTH_SHORT).show()
                },
                onSaveActionToNotes = { item ->
                    val entry = MeetingSummaryBuilder.saveActionItemToNotebook(context, s.recording.title, item)
                    status = "Saved todo [${entry.id}]: ${entry.title}"
                    Toast.makeText(context, "Action saved as todo", Toast.LENGTH_SHORT).show()
                },
                onAddToCalendar = { item ->
                    val ok = MeetingSummaryBuilder.openCalendarForAction(context, item, s.recording.title)
                    status = if (ok) "Opened Calendar for: ${item.text.take(60)}"
                    else "No Calendar app found to handle the event."
                }
            )
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun RecordingRow(
    recording: MeetingRecording,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = CardShape,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Outlined.Mic,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    recording.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${recording.durationLabel()} · ${recording.dateLabel()}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (selected) {
                Icon(Icons.Outlined.CheckCircle, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun MeetingSummaryCard(
    summary: MeetingSummary,
    onSaveToNotes: () -> Unit,
    onSaveActionToNotes: (ActionItem) -> Unit,
    onAddToCalendar: (ActionItem) -> Unit
) {
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f))
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(
                    "Meeting Summary",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                SmallTag(summary.recording.durationLabel(), MaterialTheme.colorScheme.primary)
            }
            Text(summary.summary, style = MaterialTheme.typography.bodyMedium)

            if (summary.participants.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    summary.participants.forEach { p ->
                        SmallTag(p, MaterialTheme.colorScheme.tertiary)
                    }
                }
            }

            HorizontalDivider()
            Text("Key Points", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (summary.keyPoints.isEmpty()) {
                Text(
                    "No key points yet — add a transcript above and rebuild.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                summary.keyPoints.forEach { point ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        Text("•", modifier = Modifier.padding(end = 6.dp), color = MaterialTheme.colorScheme.primary)
                        Text(point, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    }
                }
            }

            HorizontalDivider()
            Text(
                "Action Items (${summary.actionItems.size})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            if (summary.actionItems.isEmpty()) {
                Text(
                    "No TODO / deadline phrases detected.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                summary.actionItems.forEach { item ->
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(Modifier.fillMaxWidth().padding(10.dp)) {
                            Text(item.text, style = MaterialTheme.typography.bodyMedium)
                            val meta = buildList {
                                if (item.owner.isNotBlank()) add("Owner: ${item.owner}")
                                if (item.dueHint.isNotBlank()) add("Due: ${item.dueHint}")
                            }.joinToString(" · ")
                            if (meta.isNotBlank()) {
                                Text(
                                    meta,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { onSaveActionToNotes(item) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Text("Save Todo", fontSize = 12.sp)
                                }
                                OutlinedButton(
                                    onClick = { onAddToCalendar(item) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Icon(
                                        Icons.Outlined.CalendarToday,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("Calendar", fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(2.dp))
            Button(onClick = onSaveToNotes, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Save Summary to Notebook")
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Tab 4: Second Brain / Wiki Explorer
// ---------------------------------------------------------------------------

@Composable
private fun SecondBrainTab() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf<BrainCategory?>(null) }
    var hits by remember { mutableStateOf<List<BrainHit>>(emptyList()) }
    var counts by remember { mutableStateOf<Map<BrainCategory, Int>>(emptyMap()) }
    var loading by remember { mutableStateOf(true) }
    var composer by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableStateOf(0) }

    LaunchedEffect(query, filter, tick) {
        if (query.isNotEmpty()) delay(160)
        loading = true
        val result = withContext(Dispatchers.IO) {
            val found = SecondBrainIndex.search(
                context = context,
                query = query,
                limit = 40,
                categories = filter?.let { setOf(it) }
            )
            found to SecondBrainIndex.counts(context)
        }
        hits = result.first
        counts = result.second
        loading = false
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Search notes, wiki, memories & learning log") },
            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            FilterChip(
                selected = filter == null,
                onClick = { filter = null },
                label = { Text("All", fontSize = 12.sp) }
            )
            BrainCategory.values().forEach { cat ->
                FilterChip(
                    selected = filter == cat,
                    onClick = { filter = if (filter == cat) null else cat },
                    label = { Text("${cat.label} (${counts[cat] ?: 0})", fontSize = 12.sp) }
                )
            }
        }

        Card(
            shape = CardShape,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
        ) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Quick add", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = composer,
                    onValueChange = { composer = it },
                    placeholder = { Text("Type a memory or note...") },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val text = composer.trim()
                            if (text.isEmpty()) {
                                status = "Type something first to add it."
                            } else {
                                scope.launch {
                                    withContext(Dispatchers.IO) { SecondBrainIndex.addMemory(context, text) }
                                    composer = ""
                                    status = "Memory saved locally."
                                    tick++
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Add Memory") }
                    OutlinedButton(
                        onClick = {
                            val text = composer.trim()
                            if (text.isEmpty()) {
                                status = "Type something first to add it."
                            } else {
                                scope.launch {
                                    val lines = text.lines()
                                    val title = lines.first().take(60)
                                    val body = lines.drop(1).joinToString("\n").trim()
                                    withContext(Dispatchers.IO) {
                                        SecondBrainIndex.quickAddNote(context, title, body, "note", listOf("quick"))
                                    }
                                    composer = ""
                                    status = "Note added to Notebook."
                                    tick++
                                }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Add Note") }
                }
            }
        }

        status?.let { StatusBanner(it) }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    query.isBlank() -> "Recent across all sources"
                    else -> "${hits.size} result(s) for \"$query\""
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            if (loading) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
        }

        if (!loading && hits.isEmpty()) {
            EmptyState(
                if (query.isBlank()) "Nothing indexed yet. Add a memory or note above, or save notes/wiki entries."
                else "No matches. Try another keyword or add it as a memory above."
            )
        }

        hits.forEach { hit ->
            BrainHitCard(hit)
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun BrainHitCard(hit: BrainHit) {
    Card(
        shape = CardShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SmallTag(hit.category.label, MaterialTheme.colorScheme.primary)
                Spacer(Modifier.weight(1f))
                Text(
                    "score ${hit.score}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                hit.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (hit.snippet.isNotBlank()) {
                Text(
                    hit.snippet,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (hit.updatedAtMs > 0L) {
                Text(
                    formatTime(hit.updatedAtMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Shared small UI helpers
// ---------------------------------------------------------------------------

@Composable
private fun SmallTag(text: String, color: Color) {
    Surface(shape = RoundedCornerShape(50), color = color.copy(alpha = 0.14f)) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun StatusBanner(message: String) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            message,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer
        )
    }
}

@Composable
private fun EmptyState(message: String) {
    Surface(
        shape = CardShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            message,
            modifier = Modifier.padding(18.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun formatTime(ms: Long): String {
    if (ms <= 0L) return ""
    return SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(Date(ms))
}
