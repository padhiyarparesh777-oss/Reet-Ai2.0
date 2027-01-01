package ai.antigem.ui.settings.appearance

import ai.antigem.data.andee.AndeeHub
import ai.antigem.data.andee.automation.FlowEngine
import ai.antigem.data.andee.automation.FlowStore
import ai.antigem.data.andee.automation.NotifyPriority
import ai.antigem.data.andee.automation.NotifyRule
import ai.antigem.data.andee.automation.NotifyRules
import ai.antigem.data.andee.brain.CronScheduler
import ai.antigem.data.andee.brain.NotebookStore
import ai.antigem.data.andee.brain.SceneStore
import ai.antigem.data.andee.brain.StageCardStore
import ai.antigem.data.andee.hardware.DogLink
import ai.antigem.data.andee.hardware.ScanResultStore
import ai.antigem.data.andee.voice.MeetingRecorder
import ai.antigem.data.andee.voice.WakeWordEngine
import ai.antigem.ui.components.pet.PetSettings
import ai.antigem.ui.components.pet.PetVoiceChat
import ai.antigem.ui.settings.components.SettingsCardRow
import ai.antigem.ui.settings.components.SettingsGroupLabel
import ai.antigem.ui.settings.components.SettingsRule
import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class RuntimePermSpec(
    val permission: String,
    val label: String,
    val hint: String
)

private fun andeeRuntimePerms(): List<RuntimePermSpec> = buildList {
    add(RuntimePermSpec(Manifest.permission.CAMERA, "Camera (Scan / Look)", "QR/barcode scanner and camera look snapshots"))
    add(RuntimePermSpec(Manifest.permission.RECORD_AUDIO, "Microphone (Wake / Meeting)", "Local wake word & meeting recorder"))
    add(RuntimePermSpec(Manifest.permission.READ_CONTACTS, "Contacts", "Name lookup for calls, SMS & WhatsApp"))
    add(RuntimePermSpec(Manifest.permission.CALL_PHONE, "Direct Phone Call", "Place voice calls hands-free"))
    add(RuntimePermSpec(Manifest.permission.READ_CALL_LOG, "Call Log", "Read recent & missed calls"))
    add(RuntimePermSpec(Manifest.permission.READ_SMS, "Read SMS", "Summarize & search recent SMS"))
    add(RuntimePermSpec(Manifest.permission.SEND_SMS, "Send SMS", "Direct send when confirmed (composer fallback otherwise)"))
    add(RuntimePermSpec(Manifest.permission.READ_CALENDAR, "Read Calendar", "Check upcoming events"))
    add(RuntimePermSpec(Manifest.permission.WRITE_CALENDAR, "Write Calendar", "Create calendar events directly"))
    add(RuntimePermSpec(Manifest.permission.ACCESS_FINE_LOCATION, "Precise Location", "Read current GPS/network location"))
    if (Build.VERSION.SDK_INT >= 29) {
        add(RuntimePermSpec(Manifest.permission.ACTIVITY_RECOGNITION, "Step Counter / Activity", "Read on-device step count"))
    }
    if (Build.VERSION.SDK_INT >= 33) {
        add(RuntimePermSpec(Manifest.permission.POST_NOTIFICATIONS, "Notifications", "Show scheduled reminders & urgent alerts"))
    }
}

private fun hasUsageAccess(context: Context): Boolean = runCatching {
    val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
    val mode = if (Build.VERSION.SDK_INT >= 29) {
        appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
    } else {
        @Suppress("DEPRECATION")
        appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
    }
    mode == AppOpsManager.MODE_ALLOWED
}.getOrDefault(false)

/**
 * Interactive runtime permission request sheet for all Andee Phases 1–5 features.
 * Uses Android's official ActivityResultContracts.RequestMultiplePermissions launcher
 * so the user can grant individual permissions or tap "Allow All" in one go.
 */
@Composable
internal fun AndeePermissionsCard() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var tick by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        tick++
    }

    val specs = remember { andeeRuntimePerms() }
    val statusMap = remember(tick) {
        specs.associate { spec ->
            spec.permission to (ContextCompat.checkSelfPermission(context, spec.permission) == PackageManager.PERMISSION_GRANTED)
        }
    }
    val usageOk = remember(tick) { hasUsageAccess(context) }
    val missing = specs.filter { statusMap[it.permission] != true }.map { it.permission }
    val grantedCount = statusMap.values.count { it } + if (usageOk) 1 else 0
    val totalCount = specs.size + 1

    SettingsCardRow {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.weight(1f)) {
                Text("Andee Tools Runtime Permissions", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "$grantedCount / $totalCount granted · Phases 1–5 permissions",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (missing.isNotEmpty()) {
                Button(onClick = { permLauncher.launch(missing.toTypedArray()) }) {
                    Text("Allow All")
                }
            } else {
                Text("All Set ✓", style = MaterialTheme.typography.labelMedium, color = Color(0xFF22C55E), fontWeight = FontWeight.SemiBold)
            }
        }
        LinearProgressIndicator(
            progress = { grantedCount.toFloat() / totalCount.toFloat().coerceAtLeast(1f) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).height(6.dp),
            color = if (grantedCount == totalCount) Color(0xFF22C55E) else MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant
        )

        specs.forEach { spec ->
            val ok = statusMap[spec.permission] == true
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(spec.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(spec.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (ok) {
                    Text("✓ ON", style = MaterialTheme.typography.labelMedium, color = Color(0xFF22C55E), fontWeight = FontWeight.SemiBold)
                } else {
                    TextButton(onClick = { permLauncher.launch(arrayOf(spec.permission)) }) { Text("Allow") }
                }
            }
            SettingsRule()
        }

        // Special permission: Usage Access (foreground app detection)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text("Usage Access (Optional)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text("Detect active foreground app for Device Status", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (usageOk) {
                Text("✓ ON", style = MaterialTheme.typography.labelMedium, color = Color(0xFF22C55E), fontWeight = FontWeight.SemiBold)
            } else {
                TextButton(onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }.onFailure {
                        runCatching {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                }) { Text("Open") }
            }
        }
    }
}

/**
 * Unified Settings control card for Andee Phases 1–5 integrated with the default Pet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AndeeFeaturesControlCard(s: PetSettings) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val wakeListening by WakeWordEngine.listening.collectAsState()
    val wakeTemplates by WakeWordEngine.templateCount.collectAsState()
    val activeScene by SceneStore.activeScene.collectAsState()
    val lastScan by ScanResultStore.lastResult.collectAsState()

    var flowRecording by remember { mutableStateOf(FlowEngine.isRecording) }
    var meetingActive by remember { mutableStateOf(MeetingRecorder.isRecording) }
    var quickInput by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf<String?>(null) }

    fun speakStatus(msg: String) {
        statusText = msg
        PetVoiceChat.init(context)
        PetVoiceChat.showExternalMessage(msg, speakIt = s.voiceEnabled, settings = s)
    }

    SettingsCardRow {
        SettingsGroupLabel("Andee Superpowers (Phases 1–5)")
        Text(
            "All 5 integrated modules hooked to your default Pet, Accessibility Service, and Notification Listener.",
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Phase 1: Device & Comms quick checks
        Text(
            "Phase 1 · Device & Comms",
            Modifier.padding(start = 16.dp, top = 8.dp, bottom = 2.dp),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(onClick = { scope.launch { speakStatus(AndeeHub.tryHandle(context, "device status") ?: "Status unavailable") } }) { Text("Status") }
            OutlinedButton(onClick = { scope.launch { speakStatus(AndeeHub.tryHandle(context, "read sms") ?: "No SMS") } }) { Text("SMS") }
            OutlinedButton(onClick = { scope.launch { speakStatus(AndeeHub.tryHandle(context, "read call log") ?: "No calls") } }) { Text("Call Log") }
            OutlinedButton(onClick = { scope.launch { speakStatus(AndeeHub.tryHandle(context, "calendar check") ?: "No events") } }) { Text("Calendar") }
            OutlinedButton(onClick = { scope.launch { speakStatus(AndeeHub.tryHandle(context, "my location") ?: "No location") } }) { Text("Location") }
            OutlinedButton(onClick = { scope.launch { speakStatus(AndeeHub.tryHandle(context, "step count") ?: "No steps") } }) { Text("Steps") }
        }

        SettingsRule()

        // Phase 2: Flows & Notify Rules
        Text(
            "Phase 2 · Flows & Smart Alerts",
            Modifier.padding(start = 16.dp, top = 8.dp, bottom = 2.dp),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Button(onClick = {
                if (flowRecording) {
                    val res = FlowEngine.stopRecording(context, save = true)
                    flowRecording = false
                    speakStatus("Flow '${res.optString("name")}' saved (${res.optInt("step_count")} steps)")
                } else {
                    val name = "flow_${System.currentTimeMillis() % 1000}"
                    FlowEngine.startRecording(name)
                    flowRecording = true
                    speakStatus("Recording flow '$name'... stop when done")
                }
            }) {
                Text(if (flowRecording) "Stop Flow Rec" else "Record Flow")
            }
            OutlinedButton(onClick = {
                val list = FlowStore.list(context)
                speakStatus(if (list.isEmpty()) "No saved flows yet." else "Flows: " + list.joinToString(", ") { "${it.name}(${it.steps.size})" })
            }) { Text("List Flows") }
            OutlinedButton(onClick = {
                scope.launch { speakStatus(AndeeHub.tryHandle(context, "recent notifications") ?: "No notifications") }
            }) { Text("Notifications") }
            OutlinedButton(onClick = {
                val kw = quickInput.trim()
                if (kw.isEmpty()) {
                    statusText = "Type a keyword in the box below, then tap Add Alert Rule."
                } else {
                    val rule = NotifyRules.addRule(context, NotifyRule(name = kw, keywordRegex = Regex.escape(kw), priority = NotifyPriority.URGENT, speakAloud = true))
                    quickInput = ""
                    speakStatus("Urgent alert rule added for '${rule.name}'")
                }
            }) { Text("Add Alert Rule") }
        }

        SettingsRule()

        // Phase 3: Local Wake Word & Meeting Recorder
        Text(
            "Phase 3 · Wake Word ($wakeTemplates/5) & Meetings",
            Modifier.padding(start = 16.dp, top = 8.dp, bottom = 2.dp),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(onClick = {
                statusText = "Listening 2.2s — say your custom wake phrase now..."
                scope.launch {
                    val r = withContext(Dispatchers.IO) { WakeWordEngine.enrollOnce(context) }
                    speakStatus(if (r.optBoolean("ok")) "Wake template saved (${r.optInt("templates")}/5)" else "Enroll failed: ${r.optString("error")}")
                }
            }) { Text("Enroll Wake") }
            Button(onClick = {
                if (wakeListening) {
                    WakeWordEngine.stopListening()
                    speakStatus("Local wake word stopped")
                } else {
                    val r = WakeWordEngine.startListening(context)
                    speakStatus(if (r.optBoolean("ok")) "Local wake word ON" else "Wake failed: ${r.optString("error")}")
                }
            }) { Text(if (wakeListening) "Stop Wake" else "Start Wake") }
            OutlinedButton(onClick = {
                WakeWordEngine.clearTemplates(context)
                speakStatus("Wake templates cleared")
            }) { Text("Clear Wake") }
            Button(onClick = {
                if (meetingActive) {
                    val r = MeetingRecorder.stop(context)
                    meetingActive = false
                    val m = r.optJSONObject("meeting")
                    speakStatus(if (r.optBoolean("ok") && m != null) "Meeting saved (${m.optLong("duration_sec")}s)" else "Meeting stop failed")
                } else {
                    val r = MeetingRecorder.start(context, quickInput.trim())
                    meetingActive = r.optBoolean("ok")
                    if (meetingActive) quickInput = ""
                    speakStatus(if (meetingActive) "Meeting recording started" else "Meeting failed: ${r.optString("error")}")
                }
            }) { Text(if (meetingActive) "Stop Meeting" else "Start Meeting") }
        }

        SettingsRule()

        // Phase 4: Scenes, Notebook, Reminders, Stage Card preview
        Text(
            "Phase 4 · Scenes (active: ${activeScene ?: "none"}), Notes & Cards",
            Modifier.padding(start = 16.dp, top = 8.dp, bottom = 2.dp),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf("focus", "coding", "driving", "meeting", "sleep").forEach { name ->
                FilterChip(
                    selected = activeScene.equals(name, ignoreCase = true),
                    onClick = {
                        if (activeScene.equals(name, ignoreCase = true)) {
                            SceneStore.exit()
                            speakStatus("Exited '$name' scene")
                        } else {
                            val r = SceneStore.enter(context, name)
                            speakStatus(if (r.optBoolean("ok")) "Scene '$name' active" else r.optString("error"))
                        }
                    },
                    label = { Text(name.replaceFirstChar { it.uppercase() }) }
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = quickInput,
                onValueChange = { quickInput = it },
                placeholder = { Text("Note, rule keyword, or meeting title...") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedButton(onClick = {
                val txt = quickInput.trim()
                if (txt.isEmpty()) statusText = "Enter a note in the box first."
                else {
                    val e = NotebookStore.add(context, "note", txt)
                    quickInput = ""
                    speakStatus("Saved note [${e.id}]: ${e.title}")
                }
            }) { Text("Save Note") }
            OutlinedButton(onClick = {
                val txt = quickInput.trim().ifEmpty { "Take a quick break" }
                val rem = CronScheduler.scheduleInMinutes(context, txt, 15L)
                quickInput = ""
                speakStatus("Reminder set for 15 min [${rem.id}]")
            }) { Text("Remind +15m") }
            OutlinedButton(onClick = {
                val demoHtml = """
                    <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
                    <style>body{font-family:sans-serif;background:#111318;color:#fff;padding:24px;text-align:center}
                    .card{background:#1b1f2a;border-radius:16px;padding:24px;max-width:360px;margin:0 auto}
                    button{padding:12px 24px;border:0;border-radius:12px;background:#4f8cff;color:#fff;font-size:16px}</style>
                    </head><body><div class="card"><h2>Focus Timer</h2><h1 id="t">25:00</h1>
                    <button onclick="go()">Start / Pause</button></div>
                    <script>let s=1500,r=null;function go(){if(r){clearInterval(r);r=null;return}
                    r=setInterval(()=>{if(--s<0){clearInterval(r);return}
                    document.getElementById('t').textContent=Math.floor(s/60)+':'+String(s%60).padStart(2,'0')},1000)}</script>
                    </body></html>
                """.trimIndent()
                StageCardStore.openCard(context, "Focus Timer Card", demoHtml)
            }) { Text("Stage Card Demo") }
        }

        SettingsRule()

        // Phase 5: Scan QR/Barcode, Camera Look & DogLink
        Text(
            "Phase 5 · QR Scan, Camera Look & DogLink",
            Modifier.padding(start = 16.dp, top = 8.dp, bottom = 2.dp),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Button(onClick = {
                val r = ScanResultStore.launch(context)
                if (!r.optBoolean("ok")) speakStatus("Scan failed: ${r.optString("error")}")
            }) { Text("Scan QR/Barcode") }
            OutlinedButton(onClick = {
                val sJson = DogLink.statusJson(context)
                val n = sJson.optJSONArray("usb_devices")?.length() ?: 0
                speakStatus("DogLink: connected=${sJson.optBoolean("connected")}, usb_devices=$n")
            }) { Text("Dog Status") }
            OutlinedButton(onClick = {
                val r = DogLink.stop(context)
                speakStatus(if (r.optBoolean("ok")) "Dog STOP sent" else "DogLink: ${r.optString("error")}")
            }) { Text("Dog Stop") }
        }
        lastScan?.let { scanned ->
            Text(
                "Last scan: $scanned",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary
            )
        }

        statusText?.let { st ->
            Text(
                st,
                Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}
