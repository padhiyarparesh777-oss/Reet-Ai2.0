package ai.antigem.ui.companion

import ai.antigem.data.andee.device.DeviceCommsTools
import ai.antigem.data.clipboard.SafeClipboard
import ai.antigem.data.companion.BriefingSchedule
import ai.antigem.data.companion.BriefingTime
import ai.antigem.data.companion.ClipboardAction
import ai.antigem.data.companion.ClipboardContentKind
import ai.antigem.data.companion.ClipboardHistoryItem
import ai.antigem.data.companion.ClipboardSmartHelper
import ai.antigem.data.companion.DailyBriefingBuilder
import ai.antigem.data.companion.MacroActionType
import ai.antigem.data.companion.SmartClipboardCard
import ai.antigem.data.companion.VoiceMacro
import ai.antigem.data.companion.VoiceMacroStore
import android.speech.tts.TextToSpeech
import android.widget.Toast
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BrightnessAuto
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Summarize
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

/**
 * Companion Tools screen with three tabs:
 * 1. Daily Briefing (morning/night preview, schedule controls, Speak/Copy)
 * 2. Smart Clipboard (enable toggle, live clipboard analysis, action history)
 * 3. Voice Macros (list, test match/run, add/edit/delete macros)
 *
 * [onAiPrompt] lets the hosting app forward Summarize / Fix Error / Translate / custom macro
 * prompts to the chat AI. When null, the screen copies the prepared prompt to the clipboard.
 */
@Composable
fun CompanionToolsScreen(
    modifier: Modifier = Modifier,
    initialTab: Int = 0,
    onAiPrompt: ((String) -> Unit)? = null
) {
    var selectedTab by rememberSaveable { mutableStateOf(initialTab.coerceIn(0, 2)) }

    Column(modifier.fillMaxSize()) {
        Text(
            text = "Companion Tools",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp)
        )
        Text(
            text = "Tittu ke liye briefing, smart clipboard aur voice macros",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
        TabRow(
            selectedTabIndex = selectedTab,
            modifier = Modifier.padding(top = 8.dp),
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            listOf("Daily Briefing", "Smart Clipboard", "Voice Macros").forEachIndexed { index, title ->
                Tab(
                    selected = selectedTab == index,
                    onClick = { selectedTab = index },
                    text = { Text(title, maxLines = 1) }
                )
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when (selectedTab) {
                0 -> DailyBriefingTab()
                1 -> SmartClipboardTab(onAiPrompt = onAiPrompt)
                else -> VoiceMacrosTab(onAiPrompt = onAiPrompt)
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Daily Briefing tab
// ---------------------------------------------------------------------------------------------

@Composable
private fun DailyBriefingTab() {
    val context = LocalContext.current
    val speak = rememberTtsSpeaker()
    var schedule by remember { mutableStateOf(DailyBriefingBuilder.loadSchedule(context)) }
    var mode by remember {
        mutableStateOf(
            if (Calendar.getInstance().get(Calendar.HOUR_OF_DAY) < 18) BriefingTime.MORNING
            else BriefingTime.NIGHT
        )
    }
    var preview by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var refreshTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(mode, refreshTick) {
        loading = true
        preview = withContext(Dispatchers.IO) { DailyBriefingBuilder.build(context, mode) }
        loading = false
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BriefingTime.entries.forEach { option ->
                    FilterChip(
                        selected = mode == option,
                        onClick = { mode = option },
                        label = { Text(option.label) },
                        leadingIcon = {
                            Icon(
                                imageVector = if (option == BriefingTime.MORNING) Icons.Outlined.BrightnessAuto
                                else Icons.Outlined.DarkMode,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    )
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { refreshTick += 1 }) {
                    Icon(Icons.Outlined.Refresh, contentDescription = "Refresh briefing")
                }
            }
        }
        item {
            BriefingPreviewCard(text = preview, loading = loading, mode = mode)
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { speak(preview) },
                    enabled = preview.isNotBlank() && !loading,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.VolumeUp, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Speak")
                }
                OutlinedButton(
                    onClick = {
                        if (SafeClipboard.copy(context, "Daily Briefing", preview)) {
                            Toast.makeText(context, "Briefing copy ho gaya", Toast.LENGTH_SHORT).show()
                        }
                    },
                    enabled = preview.isNotBlank() && !loading,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy")
                }
            }
        }
        item {
            BriefingScheduleCard(
                schedule = schedule,
                onScheduleChange = { updated ->
                    schedule = DailyBriefingBuilder.saveSchedule(context, updated)
                }
            )
        }
    }
}

@Composable
private fun BriefingPreviewCard(text: String, loading: Boolean, mode: BriefingTime) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        )
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (mode == BriefingTime.MORNING) Icons.Outlined.BrightnessAuto
                    else Icons.Outlined.DarkMode,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (mode == BriefingTime.MORNING) "Morning Briefing" else "Night Briefing",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
            if (loading) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(120.dp),
                    contentAlignment = Alignment.Center
                ) {
                    androidx.compose.material3.CircularProgressIndicator()
                }
            } else {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    lineHeight = 21.sp
                )
            }
        }
    }
}

@Composable
private fun BriefingScheduleCard(
    schedule: BriefingSchedule,
    onScheduleChange: (BriefingSchedule) -> Unit
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Briefing Schedule",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            ScheduleTimeRow(
                title = "Morning briefing",
                subtitle = "Subah ka update",
                enabled = schedule.morningEnabled,
                hour = schedule.morningHour,
                minute = schedule.morningMinute,
                onEnabledChange = { onScheduleChange(schedule.copy(morningEnabled = it)) },
                onHourStep = { delta ->
                    onScheduleChange(
                        schedule.copy(
                            morningHour = (schedule.morningHour + delta + 24) % 24,
                            morningMinute = 0
                        )
                    )
                }
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f))
            ScheduleTimeRow(
                title = "Night briefing",
                subtitle = "Raat ka summary",
                enabled = schedule.nightEnabled,
                hour = schedule.nightHour,
                minute = schedule.nightMinute,
                onEnabledChange = { onScheduleChange(schedule.copy(nightEnabled = it)) },
                onHourStep = { delta ->
                    onScheduleChange(
                        schedule.copy(
                            nightHour = (schedule.nightHour + delta + 24) % 24,
                            nightMinute = 0
                        )
                    )
                }
            )
            Text(
                text = buildString {
                    append("Morning ")
                    append(DailyBriefingBuilder.formatTimeLabel(schedule.morningHour, schedule.morningMinute))
                    append(" · Night ")
                    append(DailyBriefingBuilder.formatTimeLabel(schedule.nightHour, schedule.nightMinute))
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun ScheduleTimeRow(
    title: String,
    subtitle: String,
    enabled: Boolean,
    hour: Int,
    minute: Int,
    onEnabledChange: (Boolean) -> Unit,
    onHourStep: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "$subtitle · ${DailyBriefingBuilder.formatTimeLabel(hour, minute)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        IconButton(onClick = { onHourStep(-1) }, enabled = enabled) {
            Icon(Icons.Outlined.Remove, contentDescription = "Ek ghanta pehle")
        }
        IconButton(onClick = { onHourStep(1) }, enabled = enabled) {
            Icon(Icons.Outlined.Add, contentDescription = "Ek ghanta baad")
        }
        Switch(checked = enabled, onCheckedChange = onEnabledChange)
    }
}

// ---------------------------------------------------------------------------------------------
// Smart Clipboard tab
// ---------------------------------------------------------------------------------------------

@Composable
private fun SmartClipboardTab(onAiPrompt: ((String) -> Unit)?) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(ClipboardSmartHelper.isSmartEnabled(context)) }
    var card by remember { mutableStateOf<SmartClipboardCard?>(null) }
    var status by remember { mutableStateOf("empty") }
    var history by remember { mutableStateOf<List<ClipboardHistoryItem>>(emptyList()) }
    var scanTick by remember { mutableIntStateOf(0) }

    fun refreshHistory() {
        history = ClipboardSmartHelper.history(context)
    }

    fun sendPrompt(prompt: String) {
        val callback = onAiPrompt
        if (callback != null) {
            callback(prompt)
        } else {
            SafeClipboard.copy(context, "Prompt", prompt)
            Toast.makeText(context, "Prompt copy ho gaya — chat mein paste karo", Toast.LENGTH_SHORT).show()
        }
    }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) scanTick += 1
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(enabled, scanTick) {
        refreshHistory()
        if (!enabled) {
            card = null
            status = "disabled"
        } else {
            val text = ClipboardSmartHelper.readClipboardText(context)
            when {
                text == null -> {
                    card = null
                    status = if (ClipboardSmartHelper.currentClipboardSensitive(context)) "sensitive" else "empty"
                }
                else -> {
                    val analyzed = ClipboardSmartHelper.analyzeText(text)
                    card = analyzed
                    status = if (analyzed != null) "ok" else "empty"
                }
            }
        }
    }

    val handleAction: (ClipboardAction) -> Unit = { action ->
        val current = card
        if (current == null) {
            Toast.makeText(context, "Pehle clipboard scan karo, Tittu", Toast.LENGTH_SHORT).show()
        } else {
            val text = current.text
            when (action) {
                ClipboardAction.SUMMARIZE -> {
                    sendPrompt("Is text ko 2-3 lines mein simple Hinglish mein summarize karo:\n\n${text.take(4000)}")
                }
                ClipboardAction.FIX_ERROR -> {
                    sendPrompt("Is error ya stack trace ka reason aur fix short Hinglish mein batao:\n\n${text.take(4000)}")
                }
                ClipboardAction.TRANSLATE -> {
                    val hasDevanagari = text.any { it in '\u0900'..'\u097F' }
                    val prompt = if (hasDevanagari) {
                        "Is Hindi text ko simple English mein translate karo:\n\n${text.take(4000)}"
                    } else {
                        "Is text ko simple Hindi mein translate karo:\n\n${text.take(4000)}"
                    }
                    sendPrompt(prompt)
                }
                ClipboardAction.SAVE_TO_NOTE -> {
                    val entry = ClipboardSmartHelper.saveToNote(context, current)
                    Toast.makeText(context, "Note save ho gaya: ${entry.title.take(36)}", Toast.LENGTH_SHORT).show()
                }
                ClipboardAction.CREATE_TASK -> {
                    val entry = ClipboardSmartHelper.createTask(context, current)
                    Toast.makeText(context, "Task add ho gaya: ${entry.title.take(36)}", Toast.LENGTH_SHORT).show()
                }
                ClipboardAction.OPEN_URL -> {
                    val result = DeviceCommsTools.openUrl(context, text)
                    val message = if (result.optBoolean("ok")) "Link khol rahi hoon"
                    else result.optString("error", "URL open nahi hua")
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                }
                ClipboardAction.CALL -> {
                    val ok = ClipboardSmartHelper.dial(context, text)
                    Toast.makeText(
                        context,
                        if (ok) "Dialer khol rahi hoon" else "Number dial nahi hua",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            ClipboardSmartHelper.recordAction(context, current, action)
            refreshHistory()
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "Smart Clipboard",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Copy kiya hua text samajh kar useful actions deta hai",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = { checked ->
                            enabled = checked
                            ClipboardSmartHelper.setSmartEnabled(context, checked)
                        }
                    )
                }
            }
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Current Clipboard",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { scanTick += 1 }) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Scan Now")
                }
            }
        }
        item {
            when (status) {
                "disabled" -> InfoCard("Smart clipboard off hai. Toggle on karke current clipboard analyze karo.")
                "sensitive" -> InfoCard("Sensitive content (password / OTP jaisa) mila — safety ke liye hidden rakha hai.")
                "empty" -> InfoCard("Clipboard khali hai ya koi readable text nahi mila.")
                "ok" -> {
                    val current = card
                    if (current != null) {
                        ClipboardCard(card = current, onAction = handleAction)
                    } else {
                        InfoCard("Clipboard analyze nahi ho paya.")
                    }
                }
                else -> InfoCard("Clipboard check ho raha hai...")
            }
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Recent Smart Actions",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (history.isNotEmpty()) {
                    TextButton(onClick = {
                        ClipboardSmartHelper.clearHistory(context)
                        refreshHistory()
                    }) {
                        Text("Clear")
                    }
                }
            }
        }
        if (history.isEmpty()) {
            item { InfoCard("Abhi tak koi smart action nahi kiya.") }
        } else {
            items(history, key = { it.id }) { item ->
                ClipboardHistoryRow(item)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClipboardCard(card: SmartClipboardCard, onAction: (ClipboardAction) -> Unit) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = iconForClipboardKind(card.kind),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = card.kind.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest
            ) {
                Text(
                    text = card.preview,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                card.suggestedActions.forEach { action ->
                    FilledTonalButton(
                        onClick = { onAction(action) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            imageVector = iconForClipboardAction(action),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(action.label, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ClipboardHistoryRow(item: ClipboardHistoryItem) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "${item.action} · ${item.kind}",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = item.preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = formatRelativeTime(item.timestampMs),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Voice Macros tab
// ---------------------------------------------------------------------------------------------

@Composable
private fun VoiceMacrosTab(onAiPrompt: ((String) -> Unit)?) {
    val context = LocalContext.current
    val speak = rememberTtsSpeaker()
    var macros by remember { mutableStateOf(VoiceMacroStore.list(context)) }
    var testText by remember { mutableStateOf("") }
    var testResult by remember { mutableStateOf<String?>(null) }
    var matchedMacro by remember { mutableStateOf<VoiceMacro?>(null) }
    var editing by remember { mutableStateOf<VoiceMacro?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<VoiceMacro?>(null) }

    fun reload() {
        macros = VoiceMacroStore.list(context)
    }

    fun runPrompt(prompt: String) {
        val callback = onAiPrompt
        if (callback != null) {
            callback(prompt)
        } else {
            SafeClipboard.copy(context, "Macro Prompt", prompt)
            Toast.makeText(context, "Prompt copy ho gaya — chat mein paste karo", Toast.LENGTH_SHORT).show()
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Voice Macros",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Bolo phrase, macro turant chal jayega",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilledTonalButton(onClick = {
                    editing = null
                    showEditor = true
                }) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add")
                }
            }
        }
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Test a Macro",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    OutlinedTextField(
                        value = testText,
                        onValueChange = { testText = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("e.g. editing shuru") },
                        singleLine = true
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                val found = VoiceMacroStore.matchMacro(context, testText)
                                matchedMacro = found
                                testResult = when {
                                    testText.isBlank() -> "Pehle kuch likho, Tittu"
                                    found == null -> "Koi macro match nahi hua"
                                    else -> buildString {
                                        append("Matched: '${found.phrase}' → ${found.actionType.label}")
                                        if (found.actionValue.isNotBlank()) append(" (${found.actionValue})")
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Test Match")
                        }
                        Button(
                            onClick = {
                                val found = VoiceMacroStore.matchMacro(context, testText)
                                matchedMacro = found
                                if (found == null) {
                                    testResult = if (testText.isBlank()) "Pehle kuch likho, Tittu"
                                    else "Koi macro match nahi hua"
                                } else {
                                    val result = VoiceMacroStore.executeMacro(context, found)
                                    testResult = "Matched '${found.phrase}': ${result.message}"
                                    result.speakText?.let { speak(it) }
                                    result.prompt?.let { prompt -> runPrompt(prompt) }
                                    reload()
                                }
                            },
                            enabled = testText.isNotBlank(),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Run")
                        }
                    }
                    testResult?.let { message ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Your Macros (${macros.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = {
                    VoiceMacroStore.resetDefaults(context)
                    reload()
                    testResult = null
                    matchedMacro = null
                }) {
                    Text("Reset defaults")
                }
            }
        }
        if (macros.isEmpty()) {
            item { InfoCard("Koi macro nahi hai. Add button se naya banao.") }
        } else {
            items(macros) { macro ->
                MacroRow(
                    macro = macro,
                    onToggle = { checked ->
                        val updated = VoiceMacroStore.save(context, macro.copy(enabled = checked))
                        reload()
                        if (matchedMacro?.id == updated.id) matchedMacro = updated
                    },
                    onEdit = {
                        editing = macro
                        showEditor = true
                    },
                    onDelete = { pendingDelete = macro }
                )
            }
        }
    }

    if (showEditor) {
        MacroEditorDialog(
            initial = editing,
            onDismiss = {
                showEditor = false
                editing = null
            },
            onSave = { macro ->
                VoiceMacroStore.save(context, macro)
                showEditor = false
                editing = null
                reload()
                testResult = null
                matchedMacro = null
            }
        )
    }

    pendingDelete?.let { macro ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Macro delete karna hai?") },
            text = { Text("'${macro.phrase}' macro hat jayega.") },
            confirmButton = {
                TextButton(onClick = {
                    VoiceMacroStore.delete(context, macro.id)
                    pendingDelete = null
                    if (matchedMacro?.id == macro.id) {
                        matchedMacro = null
                        testResult = null
                    }
                    reload()
                }) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun MacroRow(
    macro: VoiceMacro,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = macro.phrase,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = buildString {
                            append(macro.actionType.label)
                            if (macro.actionValue.isNotBlank()) append(" · ${macro.actionValue}")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Switch(checked = macro.enabled, onCheckedChange = onToggle)
                IconButton(onClick = onEdit) {
                    Icon(Icons.Outlined.Edit, contentDescription = "Edit macro")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Outlined.Delete, contentDescription = "Delete macro")
                }
            }
            if (macro.aliases.isNotEmpty()) {
                Text(
                    text = "Aliases: ${macro.aliases.joinToString(", ")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (macro.description.isNotBlank()) {
                Text(
                    text = macro.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MacroEditorDialog(
    initial: VoiceMacro?,
    onDismiss: () -> Unit,
    onSave: (VoiceMacro) -> Unit
) {
    var phrase by remember(initial) { mutableStateOf(initial?.phrase.orEmpty()) }
    var aliases by remember(initial) { mutableStateOf(initial?.aliases?.joinToString(", ").orEmpty()) }
    var actionType by remember(initial) { mutableStateOf(initial?.actionType ?: MacroActionType.RUN_SCENE) }
    var actionValue by remember(initial) { mutableStateOf(initial?.actionValue.orEmpty()) }
    var description by remember(initial) { mutableStateOf(initial?.description.orEmpty()) }
    var enabled by remember(initial) { mutableStateOf(initial?.enabled ?: true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "New Macro" else "Edit Macro") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = phrase,
                    onValueChange = { phrase = it },
                    label = { Text("Phrase") },
                    placeholder = { Text("editing shuru") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = aliases,
                    onValueChange = { aliases = it },
                    label = { Text("Aliases (comma separated)") },
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Action", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    MacroActionType.entries.forEach { type ->
                        FilterChip(
                            selected = actionType == type,
                            onClick = { actionType = type },
                            label = { Text(type.label, fontSize = 12.sp) }
                        )
                    }
                }
                OutlinedTextField(
                    value = actionValue,
                    onValueChange = { actionValue = it },
                    label = { Text("Action value") },
                    placeholder = { Text(actionValueHint(actionType)) },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = actionValueHint(actionType),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description (optional)") },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Enabled",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (phrase.isNotBlank()) {
                        val base = initial ?: VoiceMacro(phrase = phrase.trim(), actionType = actionType)
                        val macro = base.copy(
                            phrase = phrase.trim(),
                            aliases = aliases.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                            actionType = actionType,
                            actionValue = actionValue.trim(),
                            description = description.trim(),
                            enabled = enabled
                        )
                        onSave(macro)
                    }
                },
                enabled = phrase.isNotBlank()
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

// ---------------------------------------------------------------------------------------------
// Shared helpers
// ---------------------------------------------------------------------------------------------

@Composable
private fun rememberTtsSpeaker(): (String) -> Unit {
    val context = LocalContext.current
    val holder = remember { arrayOfNulls<TextToSpeech>(1) }
    val ready = remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        val engine = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val tts = holder[0]
                if (tts != null) {
                    val result = tts.setLanguage(Locale("hi", "IN"))
                    if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                        tts.language = Locale.getDefault()
                    }
                }
                ready.value = true
            }
        }
        holder[0] = engine
        onDispose {
            holder[0] = null
            runCatching { engine.stop() }
            runCatching { engine.shutdown() }
        }
    }
    return { text ->
        val engine = holder[0]
        if (engine != null && ready.value) {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "companion_tts")
        } else {
            Toast.makeText(context, "Voice abhi ready nahi hai, Tittu", Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
private fun InfoCard(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(14.dp)
        )
    }
}

private fun iconForClipboardKind(kind: ClipboardContentKind): ImageVector = when (kind) {
    ClipboardContentKind.URL -> Icons.Outlined.Public
    ClipboardContentKind.STACK_TRACE -> Icons.Outlined.BugReport
    ClipboardContentKind.CODE -> Icons.Outlined.Code
    ClipboardContentKind.JSON -> Icons.Outlined.DataObject
    ClipboardContentKind.EMAIL -> Icons.Outlined.Email
    ClipboardContentKind.PHONE -> Icons.Outlined.Call
    ClipboardContentKind.HINDI_TEXT, ClipboardContentKind.ENGLISH_TEXT -> Icons.Outlined.TextFields
}

private fun iconForClipboardAction(action: ClipboardAction): ImageVector = when (action) {
    ClipboardAction.SUMMARIZE -> Icons.Outlined.Summarize
    ClipboardAction.FIX_ERROR -> Icons.Outlined.Build
    ClipboardAction.TRANSLATE -> Icons.Outlined.Translate
    ClipboardAction.SAVE_TO_NOTE -> Icons.Outlined.EditNote
    ClipboardAction.CREATE_TASK -> Icons.Outlined.Checklist
    ClipboardAction.OPEN_URL -> Icons.Outlined.TravelExplore
    ClipboardAction.CALL -> Icons.Outlined.Call
}

private fun actionValueHint(type: MacroActionType): String = when (type) {
    MacroActionType.RUN_SCENE -> "Scene name (jaise coding, sleep, focus)"
    MacroActionType.OPEN_URL -> "https://example.com"
    MacroActionType.LAUNCH_APP -> "App name ya package"
    MacroActionType.SPEAK_BRIEFING -> "morning ya night"
    MacroActionType.SAVE_NOTE -> "Note ka text"
    MacroActionType.CUSTOM_PROMPT -> "AI ko bhejne wala prompt"
    MacroActionType.SHOW_TOAST -> "Toast message"
}

private fun formatRelativeTime(timestampMs: Long): String {
    val diff = (System.currentTimeMillis() - timestampMs).coerceAtLeast(0L)
    val minutes = diff / 60_000L
    val hours = minutes / 60L
    val days = hours / 24L
    return when {
        minutes < 1L -> "abhi"
        minutes < 60L -> "${minutes}m"
        hours < 24L -> "${hours}h"
        else -> "${days}d"
    }
}
