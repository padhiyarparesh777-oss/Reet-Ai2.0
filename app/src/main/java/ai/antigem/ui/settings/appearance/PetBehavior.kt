package ai.antigem.ui.settings.appearance

import ai.antigem.i18n.L
import ai.antigem.ui.components.pet.PetPower
import ai.antigem.ui.components.pet.PetSettings
import ai.antigem.ui.components.pet.pack.PackPower
import ai.antigem.ui.settings.*
import ai.antigem.ui.settings.components.*
import ai.antigem.ui.settings.search.SearchableSetting
import ai.antigem.ui.settings.search.searchDependency
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.Check
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.roundToInt

@Composable
internal fun PetBehavior(s: PetSettings, update: PetUpdate) {
    var reset by rememberSaveable { mutableStateOf(false) }
    searchDependency(!s.speech, "pets.settings.speech", L.pets.settings.speech) { it == "pets.settings.bubbleTime" }
    val target = ai.antigem.ui.settings.search.LocalSettingsSearchNav.current?.target?.row
    var tab by rememberSaveable { mutableIntStateOf(when (target?.substringAfterLast('.')) {
        "activity", "wander", "sleepAfter", "agentReact" -> 1
        "speech", "bubbleTime", "effects", "haptics" -> 2
        else -> 0
    }) }
    var size by remember(s.size) { mutableFloatStateOf(s.size) }
    var opacity by remember(s.opacity) { mutableFloatStateOf(s.opacity) }
    val activityLabels = listOf(L.common.off, L.pets.settings.activityRare, L.pets.settings.activityNormal, L.pets.settings.activityOften)
    SettingsForm {
        part("area", "selector") {
            SettingsCardRow {
                TargetGrid(tab, listOf(0 to L.pets.settings.sizeLook, 1 to L.pets.settings.activityGroup, 2 to L.pets.settings.feedback)) { tab = it }
            }
        }
        part("stage", "preview") {
            val state = when (tab) {
                1 -> "${L.pets.settings.activity} · ${activityLabels[s.activity]} · ${L.pets.settings.sleepAfter} · ${secondsLabel(s.sleepAfterS)}"
                2 -> "${L.pets.settings.speech} · ${if (s.speech) L.common.on else L.common.off} · " +
                    "${L.pets.settings.effects} · ${if (s.effects) L.common.on else L.common.off}"
                else -> "${L.pets.settings.size} · ${L.pets.settings.multiplier("%.1f".format(size))} · ${L.pets.settings.opacity} · ${percent(opacity)}"
            }
            SettingsPreview("${s.displayName()} · $state") {
                // Reserve the largest canvas only when adjusting size. Other tabs use the chosen size.
                val maxZoom = if (tab == 0) PetSettings.SIZES.endInclusive else size
                val height = 96.dp * maxZoom
                Box(Modifier.fillMaxWidth().height(height + if (tab == 2) 20.dp else 0.dp)
                    .clipToBounds().alpha(opacity), contentAlignment = Alignment.Center) {
                    SettingsPetSample(s.kind, s.look(), zoom = size, stageMaxZoom = maxZoom,
                        packId = s.packId.takeIf { s.usesPack }, packLook = s.packLook(), workAnim = s.workAnim,
                        settings = s, live = tab != 1 || s.activity != 0 || s.agentReact,
                        attempt = when (tab) {
                            1 -> s.agentReact
                            2 -> Triple(s.speech, s.effects, s.bubbleTime)
                            else -> Unit
                        }) { controller ->
                        when {
                            tab == 1 && s.agentReact -> controller.toggleThinking()
                            tab == 2 && s.speech -> controller.sayName()
                            tab == 2 && s.effects -> controller.tap()
                            else -> Unit
                        }
                    }
                }
            }
        }
        if (tab == 0) part("visibility", "sliders", "pets.settings.size", "pets.settings.opacity", "pets.settings.hideKeyboard") {
            SettingsCardRow {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    SearchableSetting(SettingsSection.PET_BEHAVIOR, L.pets.settings.size, keywords = "pet bigger smaller scale") {
                        SettingsSlider(L.pets.settings.size, size, PetSettings.SIZES, 9, { L.pets.settings.multiplier("%.1f".format(it)) },
                            { size = (it * 10).roundToInt() / 10f }, onFinished = { update { it.copy(size = size) } },
                            adjustment = .1f, numericButtons = true)
                    }
                    SettingsRule(0.dp)
                    SearchableSetting(SettingsSection.PET_BEHAVIOR, L.pets.settings.opacity, keywords = "pet transparent fade") {
                        SettingsSlider(L.pets.settings.opacity, opacity, PetSettings.OPACITIES, 12, ::percent,
                            { opacity = (it * 20).roundToInt() / 20f }, onFinished = { update { it.copy(opacity = opacity) } },
                            adjustment = .05f, numericButtons = true)
                    }
                }
                SettingsRule()
                SearchableSetting(SettingsSection.PET_BEHAVIOR, L.pets.settings.hideKeyboard, hint = L.pets.settings.hideKeyboardSub,
                    keywords = "pet keyboard input") {
                    SettingsSwitch(L.pets.settings.hideKeyboard, s.hideWithKeyboard,
                        { v -> update { it.copy(hideWithKeyboard = v) } }, hint = L.pets.settings.hideKeyboardSub)
                }
            }
        }
        if (tab == 1) part("activity", "choices", "pets.settings.activity", "pets.settings.wander", "pets.settings.sleepAfter", "pets.settings.agentReact") {
            SettingsCardRow {
                SearchableSetting(SettingsSection.PET_BEHAVIOR, L.pets.settings.activity, keywords = "pet activity idle animations") {
                    SettingsChoice(L.pets.settings.activity, s.activity, activityLabels.mapIndexed { i, label -> i to label }) { v ->
                        update { it.copy(activity = v) }
                    }
                }
                SettingsRule()
                SearchableSetting(SettingsSection.PET_BEHAVIOR, L.pets.settings.wander, hint = L.pets.settings.wanderSub, keywords = "pet walk move roam") {
                    SettingsSwitch(L.pets.settings.wander, s.wander, { v -> update { it.copy(wander = v) } }, hint = L.pets.settings.wanderSub)
                }
                SettingsRule()
                SearchableSetting(SettingsSection.PET_BEHAVIOR, L.pets.settings.sleepAfter, keywords = "pet idle nap timeout") {
                    SettingsChoice(L.pets.settings.sleepAfter, s.sleepAfterS, PetSettings.SLEEP_AFTER.map { it to secondsLabel(it) }) { v ->
                        update { it.copy(sleepAfterS = v) }
                    }
                }
                SettingsRule()
                SearchableSetting(SettingsSection.PET_BEHAVIOR, L.pets.settings.agentReact, hint = L.pets.settings.agentReactSub, keywords = "pet working celebrate") {
                    SettingsSwitch(L.pets.settings.agentReact, s.agentReact, { v -> update { it.copy(agentReact = v) } }, hint = L.pets.settings.agentReactSub)
                }
            }
        }
        if (tab == 2) part("feedback", "switches", "pets.settings.speech", "pets.settings.bubbleTime", "pets.settings.effects", "pets.settings.haptics") {
            SettingsCardRow {
                SearchableSetting(SettingsSection.PET_BEHAVIOR, L.pets.settings.speech, keywords = "pet talk text lines") {
                    SettingsSwitch(L.pets.settings.speech, s.speech, { v -> update { it.copy(speech = v) } })
                }
                if (s.speech) SearchableSetting(SettingsSection.PET_BEHAVIOR, L.pets.settings.bubbleTime, keywords = "pet speech duration seconds") {
                    Box(Modifier.padding(horizontal = 16.dp)) {
                        SliderRow(L.pets.settings.bubbleTime, s.bubbleTime, .5f..2.5f, 7,
                            { L.pets.settings.multiplier("%.2f".format(it)) }) { v -> update { it.copy(bubbleTime = (v * 4).roundToInt() / 4f) } }
                    }
                }
                SettingsRule()
                SearchableSetting(SettingsSection.PET_BEHAVIOR, L.pets.settings.effects, hint = L.pets.settings.effectsSub, keywords = "pet particles hearts sparkles") {
                    SettingsSwitch(L.pets.settings.effects, s.effects, { v -> update { it.copy(effects = v) } }, hint = L.pets.settings.effectsSub)
                }
                SettingsRule()
                SearchableSetting(SettingsSection.PET_BEHAVIOR, L.pets.settings.haptics, keywords = "pet buzz haptic") {
                    SettingsSwitch(L.pets.settings.haptics, s.haptics, { v -> update { it.copy(haptics = v) } })
                }
            }
        }
        part("reset", "action", "pets.settings.restoreDefaults") {
            SearchableSetting(SettingsSection.PET_BEHAVIOR, L.pets.settings.restoreDefaults, keywords = "reset pet settings") {
                SettingsCardRow { TextButton({ reset = true }, Modifier.fillMaxWidth()) { Text(L.pets.settings.restoreDefaults) } }
            }
        }
    }
    if (reset && LocalSettingsPresented.current) AlertDialog(
        onDismissRequest = { reset = false }, title = { Text(L.pets.settings.restoreDefaults) },
        text = { Text(L.pets.settings.resetScope, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { Button(onClick = {
            update { PetSettings(kind = it.kind, looks = it.looks, packId = it.packId, packLooks = it.packLooks) }
            reset = false
        }) { Text(L.settings.dialog.reset) } },
        dismissButton = { TextButton({ reset = false }) { Text(L.common.cancel) } }
    )
}

@Composable
internal fun PetOutside(s: PetSettings, enabled: Boolean, update: PetUpdate) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(android.provider.Settings.canDrawOverlays(context)) }
    var failed by rememberSaveable { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    if (LocalSettingsReady.current) DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) allowed = android.provider.Settings.canDrawOverlays(context)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    searchDependency(!s.outside, "pets.settings.showOutside", L.pets.settings.showOutside) {
        it == "pets.settings.showOutsideWhen" || it == "pets.settings.outsideDoubleTap"
    }
    searchDependency(!s.outside || allowed, "pets.settings.showOutside", L.pets.settings.showOutside) { it == "common.allow" }
    Column(Modifier.fillMaxSize().settingsScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) {
        SettingsCardRow {
            SearchableSetting(SettingsSection.PET_OUTSIDE, L.pets.settings.showOutside, hint = L.pets.settings.showOutsideSub, keywords = "pet overlay home screen") {
                SettingsSwitch(L.pets.settings.showOutside, s.outside, { v -> update { it.copy(outside = v) } },
                    hint = when {
                        !enabled -> L.pets.settings.disabled
                        !s.outside -> L.pets.settings.showOutsideSub
                        !allowed -> L.pets.settings.needsOverlay
                        else -> null
                    })
            }
            if (s.outside && !allowed) {
                Text(L.pets.settings.overlayHint, Modifier.padding(horizontal = 16.dp))
                SearchableSetting(SettingsSection.PET_OUTSIDE, L.common.allow, keywords = "pet overlay permission") {
                    TextButton(onClick = {
                        failed = runCatching {
                            context.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                android.net.Uri.parse("package:${context.packageName}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                        }.isFailure
                    }, modifier = Modifier.padding(horizontal = 8.dp)) { Text(L.common.allow) }
                }
                if (failed) Text(L.pets.settings.overlayError, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
            }
        }
        if (s.outside && enabled && allowed) {
            Spacer(Modifier.height(SettingsGap))
            val status = if (s.outsideWhen == PetSettings.OUTSIDE_WORKING) L.pets.settings.whileAgentWorksSub
                else L.pets.settings.alwaysOutsideSub
            SettingsPreview("${s.displayName()} · $status") {
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(L.settings.alpha.outside, style = MaterialTheme.typography.labelMedium)
                        repeat(2) { Spacer(Modifier.padding(top = 8.dp).fillMaxWidth(if (it == 0) .86f else .58f).height(6.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(4.dp))) }
                    }
                    SettingsPetSample(s.kind, s.look(), Modifier.alpha(s.opacity),
                        zoom = .85f * s.size, packId = s.packId.takeIf { s.usesPack }, packLook = s.packLook(),
                        workAnim = s.workAnim, live = false)
                }
                Text(status, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (s.outside) {
            Spacer(Modifier.height(SettingsGap))
            SettingsCardRow {
                SearchableSetting(SettingsSection.PET_OUTSIDE, L.pets.settings.showOutsideWhen, keywords = "pet overlay agent") {
                    SettingsChoice(L.pets.settings.showOutsideWhen, s.outsideWhen,
                        listOf(PetSettings.OUTSIDE_ALWAYS to L.common.always, PetSettings.OUTSIDE_WORKING to L.pets.settings.whileAgentWorks)) { v ->
                        update { it.copy(outsideWhen = v) }
                    }
                }
                SettingsRule()
                SearchableSetting(SettingsSection.PET_OUTSIDE, L.pets.settings.outsideDoubleTap, keywords = "pet outside action gesture jarvis voice talk") {
                    SettingsChoice(L.pets.settings.outsideDoubleTap, s.outsideDoubleTap,
                        listOf(PetSettings.TAP_NOTHING to L.pets.settings.tapNothing, PetSettings.TAP_FLOAT to L.pets.settings.tapFloat,
                            PetSettings.TAP_APP to L.pets.settings.tapApp, PetSettings.TAP_JARVIS to L.pets.settings.tapJarvis)) { v ->
                        update { it.copy(outsideDoubleTap = v, doubleTapGesture = PetSettings.fromLegacyDoubleTap(v)) }
                    }
                }
                Text(when (s.outsideDoubleTap) {
                    PetSettings.TAP_NOTHING -> L.pets.settings.tapNothingSub
                    PetSettings.TAP_JARVIS -> L.pets.settings.tapJarvisSub
                    else -> L.pets.settings.tapChatSub
                },
                    Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
internal fun PetJarvisPage(s: PetSettings, open: (SettingsSection) -> Unit, update: PetUpdate) {
    Column(
        Modifier.fillMaxSize().settingsScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(SettingsGap)
    ) {
        PetUnifiedJarvisCard(open)
        PetAccountsAndJarvisCard(s, update)
    }
}

@Composable
internal fun PetVoiceCallPage(s: PetSettings, update: PetUpdate) {
    Column(
        Modifier.fillMaxSize().settingsScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(SettingsGap)
    ) {
        PetLiveCallCard(s, update)
        PetVoiceCard(s, update)
    }
}

@Composable
internal fun PetAiAuditPage(s: PetSettings, update: PetUpdate) {
    Column(
        Modifier.fillMaxSize().settingsScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(SettingsGap)
    ) {
        PetAiBackendCard(s, update)
        PetChatAuditorCard(s, update)
    }
}

@Composable
internal fun PetScreenControlPage(s: PetSettings, update: PetUpdate) {
    Column(
        Modifier.fillMaxSize().settingsScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(SettingsGap)
    ) {
        PetLiveScreenShareCard(s, update)
        PetLiveAwarenessCard(s, update)
        PetQuickCommandsCard(s)
        AndeeFeaturesControlCard(s)
    }
}

@Composable
internal fun PetMemoryCheckInPage(s: PetSettings, update: PetUpdate) {
    Column(
        Modifier.fillMaxSize().settingsScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(SettingsGap)
    ) {
        PetCheckInCard(s, update)
        PetMemoryAndLearnCard(s, update)
    }
}

@Composable
internal fun PetConnectionsPage(open: (SettingsSection) -> Unit) {
    Column(
        Modifier.fillMaxSize().settingsScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(SettingsGap)
    ) {
        PetPermissionsCard(open)
        AndeePermissionsCard()
    }
}

/**
 * Multi-AI backend picker for the Pet: lets Tittu switch from Antigravity to Claude Code, OpenCode, Codex,
 * DeepSeek Harness, or any Custom OpenAI-compatible API (Gemini, Groq, OpenRouter, Ollama, etc.).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PetAiBackendCard(s: PetSettings, update: PetUpdate) {
    val context = LocalContext.current
    var aiUrl by remember(s.customAiUrl) { mutableStateOf(s.customAiUrl) }
    var aiModel by remember(s.customAiModel) { mutableStateOf(s.customAiModel) }
    var aiSys by remember(s.customAiSystemPrompt) { mutableStateOf(s.customAiSystemPrompt) }
    var aiKey by remember { mutableStateOf(ai.antigem.ui.components.pet.PetVoiceChat.getCustomAiKey(context)) }
    var testStatus by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }

    val backendOptions = listOf(
        ai.antigem.ui.components.pet.PetVoiceChat.AI_AUTO to "Auto (Active / Jarvis)",
        ai.antigem.ui.components.pet.PetVoiceChat.AI_AGY to "Antigravity",
        ai.antigem.ui.components.pet.PetVoiceChat.AI_CLAUDE to "Claude Code",
        ai.antigem.ui.components.pet.PetVoiceChat.AI_OPENCODE to "OpenCode",
        ai.antigem.ui.components.pet.PetVoiceChat.AI_CODEX to "Codex",
        ai.antigem.ui.components.pet.PetVoiceChat.AI_DSH to "DeepSeek Harness",
        ai.antigem.ui.components.pet.PetVoiceChat.AI_CUSTOM_OPENAI to "Custom OpenAI-Compatible API"
    )

    SettingsCardRow {
        SettingsGroupLabel("Pet AI Backend (Use Any AI)")
        Text(
            "Choose which AI powers Reet's replies & chat audits instead of only Antigravity.",
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        SettingsChoice("Pet AI Provider", s.petAiBackend, backendOptions) { v ->
            update { it.copy(petAiBackend = v) }
            ai.antigem.ui.components.pet.PetVoiceChat.resetPetChat()
            testStatus = null
        }
        if (s.petAiBackend == ai.antigem.ui.components.pet.PetVoiceChat.AI_CUSTOM_OPENAI) {
            Spacer(Modifier.height(4.dp))
            Text(
                "Quick presets",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val presets = listOf(
                Triple("Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash"),
                Triple("Groq", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile"),
                Triple("OpenRouter", "https://openrouter.ai/api/v1", "google/gemini-2.5-flash"),
                Triple("Ollama", "http://localhost:11434/v1", "qwen2.5:7b")
            )
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                presets.forEach { (label, url, model) ->
                    FilterChip(
                        selected = aiUrl.trim().equals(url, ignoreCase = true),
                        onClick = {
                            aiUrl = url
                            aiModel = model
                            update { it.copy(customAiUrl = url, customAiModel = model) }
                            ai.antigem.ui.components.pet.PetVoiceChat.resetPetChat()
                        },
                        label = { Text(label, maxLines = 1) }
                    )
                }
            }
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = aiUrl,
                    onValueChange = {
                        aiUrl = it
                        update { st -> st.copy(customAiUrl = it) }
                    },
                    label = { Text("Base URL (OpenAI-compatible)") },
                    placeholder = { Text("https://api.openai.com/v1") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = aiKey,
                    onValueChange = {
                        aiKey = it
                        ai.antigem.ui.components.pet.PetVoiceChat.setCustomAiKey(context, it)
                    },
                    label = { Text("API Key (stored locally, optional for Ollama)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = aiModel,
                    onValueChange = {
                        aiModel = it
                        update { st -> st.copy(customAiModel = it) }
                    },
                    label = { Text("Model Name") },
                    placeholder = { Text("gpt-4o-mini / gemini-2.5-flash") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = aiSys,
                    onValueChange = {
                        aiSys = it.take(800)
                        update { st -> st.copy(customAiSystemPrompt = it.take(800)) }
                    },
                    label = { Text("Extra System Instructions (Optional)") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    testing = true
                    testStatus = "Testing..."
                    ai.antigem.ui.components.pet.PetVoiceChat.init(context)
                    ai.antigem.ui.components.pet.PetVoiceChat.testAi(
                        s.copy(
                            customAiUrl = aiUrl,
                            customAiModel = aiModel,
                            customAiSystemPrompt = aiSys
                        )
                    ) { res ->
                        testing = false
                        testStatus = res
                    }
                },
                enabled = !testing,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(if (testing) "Testing..." else "Test AI Reply")
            }
            OutlinedButton(
                onClick = {
                    ai.antigem.ui.components.pet.PetVoiceChat.resetPetChat()
                    testStatus = "Pet chat memory reset."
                },
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Reset Chat")
            }
        }
        testStatus?.let {
            Text(
                it.take(240),
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                style = MaterialTheme.typography.bodySmall,
                color = if (it.startsWith("Error", ignoreCase = true)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * Safe Chat Auditor & Agent Delegator: scans recent chats for errors/unfinished turns,
 * drafts editable fix prompts, and ALWAYS waits for Tittu's explicit approval before sending.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PetChatAuditorCard(s: PetSettings, update: PetUpdate) {
    val context = LocalContext.current
    val findings by ai.antigem.ui.components.pet.PetChatAuditor.findings.collectAsState()
    val auditing by ai.antigem.ui.components.pet.PetChatAuditor.auditing.collectAsState()
    val status by ai.antigem.ui.components.pet.PetChatAuditor.statusText.collectAsState()
    val lastTime by ai.antigem.ui.components.pet.PetChatAuditor.lastAuditTime.collectAsState()
    var delegateGoal by remember { mutableStateOf("") }
    var delegateAgent by remember { mutableStateOf(ai.antigem.domain.model.AgentKind.AGY) }
    var delegateStatus by remember { mutableStateOf<String?>(null) }

    val pendingFindings = findings.filter { it.status == ai.antigem.ui.components.pet.PetChatAuditor.Status.PENDING }
    val resolvedCount = findings.size - pendingFindings.size
    val agentChoices = listOf(
        ai.antigem.domain.model.AgentKind.AGY,
        ai.antigem.domain.model.AgentKind.CLAUDE,
        ai.antigem.domain.model.AgentKind.OPENCODE,
        ai.antigem.domain.model.AgentKind.CODEX,
        ai.antigem.domain.model.AgentKind.DSH
    )

    SettingsCardRow {
        SettingsGroupLabel("Chat Auditor & Agent Control (Safe Mode)")
        Text(
            "Audits chats on demand or when a task finishes, drafts fix prompts, and asks your approval before sending anything to an agent.",
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            buildString {
                append(status)
                if (lastTime.isNotBlank()) append(" • Last: $lastTime")
            },
            Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary
        )
        SettingsSwitch(
            "Auto-Audit on Chat Finish / Error",
            s.autoAuditOnFinish,
            { v -> update { it.copy(autoAuditOnFinish = v) } },
            hint = "Automatically checks finished chats and queues issues here for your approval"
        )
        SettingsRule()
        SettingsSwitch(
            "AI Deep Audit (Smarter Fix Prompts)",
            s.aiDeepAudit,
            { v -> update { it.copy(aiDeepAudit = v) } },
            hint = "Uses your selected Pet AI Backend to refine detected issues & prompts"
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    ai.antigem.ui.components.pet.PetChatAuditor.auditAll(
                        context,
                        ai.antigem.ui.components.pet.PetVoiceChat.currentVm(),
                        s
                    )
                },
                enabled = !auditing,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(if (auditing) "Auditing..." else "Run Full Audit")
            }
            if (resolvedCount > 0) {
                OutlinedButton(
                    onClick = { ai.antigem.ui.components.pet.PetChatAuditor.clearResolved() },
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Clear ($resolvedCount)")
                }
            }
        }
        if (pendingFindings.isNotEmpty()) {
            SettingsRule()
            Text(
                "Pending Fixes (${pendingFindings.size})",
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            pendingFindings.forEach { f ->
                var promptText by remember(f.id) { mutableStateOf(f.suggestedPrompt) }
                val sevColor = when (f.severity) {
                    ai.antigem.ui.components.pet.PetChatAuditor.Severity.ERROR -> Color(0xFFEF4444)
                    ai.antigem.ui.components.pet.PetChatAuditor.Severity.WARN -> Color(0xFFF59E0B)
                    ai.antigem.ui.components.pet.PetChatAuditor.Severity.INFO -> Color(0xFF3B82F6)
                }
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f),
                    border = BorderStroke(1.dp, sevColor.copy(alpha = 0.45f))
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(sevColor))
                            Text(
                                f.chatTitle,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                f.agent.name,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            f.problem,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = promptText,
                            onValueChange = {
                                promptText = it
                                ai.antigem.ui.components.pet.PetChatAuditor.updatePrompt(f.id, it)
                            },
                            label = { Text("Fix prompt (edit before sending)") },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth()
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            agentChoices.forEach { ag ->
                                FilterChip(
                                    selected = f.targetAgent == ag,
                                    onClick = { ai.antigem.ui.components.pet.PetChatAuditor.updateTargetAgent(f.id, ag) },
                                    label = { Text(ag.name, maxLines = 1) }
                                )
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { ai.antigem.ui.components.pet.PetChatAuditor.approveAndSend(f.id) },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("Approve & Send")
                            }
                            OutlinedButton(
                                onClick = { ai.antigem.ui.components.pet.PetChatAuditor.dismiss(f.id) },
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("Dismiss")
                            }
                        }
                    }
                }
            }
        }
        SettingsRule()
        Text(
            "Delegate New Task to Agent",
            Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 2.dp),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            agentChoices.forEach { ag ->
                FilterChip(
                    selected = delegateAgent == ag,
                    onClick = { delegateAgent = ag },
                    label = { Text(ag.name, maxLines = 1) }
                )
            }
        }
        OutlinedTextField(
            value = delegateGoal,
            onValueChange = { delegateGoal = it },
            label = { Text("Task prompt for ${delegateAgent.name}") },
            placeholder = { Text("e.g. Check build errors and fix missing imports...") },
            minLines = 2,
            maxLines = 4,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.End
        ) {
            Button(
                onClick = {
                    val goal = delegateGoal.trim()
                    if (goal.isEmpty()) {
                        delegateStatus = "Write a prompt first."
                        return@Button
                    }
                    ai.antigem.ui.components.pet.PetChatAuditor.delegateNewTask(delegateAgent, goal) { ok, msg ->
                        delegateStatus = msg
                        if (ok) delegateGoal = ""
                    }
                },
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Send Task to ${delegateAgent.name}")
            }
        }
        delegateStatus?.let {
            Text(
                it,
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            "Voice commands: say \"audit chats\" or \"audit report\". Nothing is ever sent without your tap on Approve & Send.",
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Brings Jarvis & Pet together in one place: live status + direct 1-tap links to every Jarvis section.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PetUnifiedJarvisCard(open: (SettingsSection) -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        ai.antigem.data.jarvis.JarvisPreferences.init(context.applicationContext)
        ai.antigem.data.jarvis.JarvisVoice.init(context.applicationContext)
        ai.antigem.ui.components.pet.PetVoiceChat.init(context.applicationContext)
        ai.antigem.data.jarvis.JarvisPreferences.floating.set(false)
    }
    val jarvisOn by ai.antigem.data.jarvis.JarvisPreferences.enabled.state.collectAsState()
    val voiceAssistantOn by ai.antigem.data.jarvis.JarvisPreferences.voiceAssistant.state.collectAsState()
    val handsFree by ai.antigem.data.jarvis.JarvisPreferences.handsFree.state.collectAsState()
    val hotword by ai.antigem.data.jarvis.JarvisPreferences.hotword.state.collectAsState()
    val jarvisAgent by ai.antigem.data.jarvis.JarvisPreferences.agent.state.collectAsState()
    val jarvisVoice by ai.antigem.data.jarvis.JarvisPreferences.voices.current.collectAsState()
    val jarvisNotice by ai.antigem.data.jarvis.JarvisController.notice.collectAsState()
    val jarvisVoiceError by ai.antigem.data.jarvis.JarvisVoice.lastError.collectAsState()
    val a11yOk = ai.antigem.ui.components.pet.PetVoiceChat.isAccessibilityReady()
    var testStatus by remember { mutableStateOf<String?>(null) }

    SettingsCardRow {
        SettingsGroupLabel("Unified Pet = Jarvis Control Center")
        Text(
            "Jarvis ka separate Settings option & floating orb ab Pet ke andar merge ho gaya hai. Voice, wake words, agent, tasks, approvals & TTS yahin se control karo.",
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        SettingsSwitch(
            "Jarvis Engine (Master ON/OFF)",
            jarvisOn,
            { on ->
                ai.antigem.data.jarvis.JarvisPreferences.floating.set(false)
                if (on) {
                    ai.antigem.ui.components.pet.PetVoiceChat.ensureJarvisAgent(context)
                    ai.antigem.data.jarvis.JarvisVoice.init(context.applicationContext)
                }
                if (ai.antigem.data.jarvis.JarvisController.isAttached) {
                    ai.antigem.data.jarvis.JarvisController.setEnabled(on)
                } else {
                    ai.antigem.data.jarvis.JarvisPreferences.enabled.set(on)
                }
            },
            hint = "Runs completely inside the Pet — no separate Jarvis orb/overlay"
        )
        SettingsRule()
        SettingsSwitch(
            "Voice Assistant",
            voiceAssistantOn,
            { on ->
                if (ai.antigem.data.jarvis.JarvisController.isAttached) {
                    ai.antigem.data.jarvis.JarvisController.setVoiceAssistant(on)
                } else {
                    ai.antigem.data.jarvis.JarvisPreferences.voiceAssistant.set(on)
                }
            },
            hint = "Allow spoken commands, replies & wake word activation"
        )
        SettingsRule()
        SettingsSwitch(
            "Hands-Free Listening",
            handsFree,
            { on ->
                if (ai.antigem.data.jarvis.JarvisController.isAttached) {
                    ai.antigem.data.jarvis.JarvisController.setHandsFree(on)
                } else {
                    ai.antigem.data.jarvis.JarvisPreferences.handsFree.set(on)
                }
            },
            hint = "Keep listening in background (${if (hotword == "phrase") "Wake word ON" else "Tap to talk"})"
        )
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                if (jarvisOn) "Engine: ON" else "Engine: OFF",
                style = MaterialTheme.typography.labelMedium,
                color = if (jarvisOn) Color(0xFF22C55E) else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold
            )
            Text("•", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                "Agent: ${jarvisAgent.ifBlank { "AUTO/NOT SET" }}",
                style = MaterialTheme.typography.labelMedium,
                color = if (jarvisAgent.isNotBlank()) Color(0xFF22C55E) else MaterialTheme.colorScheme.error
            )
            Text("•", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                "TTS: ${jarvisVoice.provider.name}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Text("•", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                if (a11yOk) "Screen: ON" else "Screen: OFF",
                style = MaterialTheme.typography.labelMedium,
                color = if (a11yOk) Color(0xFF22C55E) else MaterialTheme.colorScheme.error
            )
        }
        jarvisNotice?.let { n ->
            Text(
                "Status: ${n.text}",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        jarvisVoiceError?.let { err ->
            Text(
                "TTS Error: $err (offline Android TTS fallback active)",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        testStatus?.let { st ->
            Text(
                st,
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    ai.antigem.ui.components.pet.PetVoiceChat.testJarvis(context) { msg -> testStatus = msg }
                },
                modifier = Modifier.weight(1f)
            ) { Text("Test Jarvis") }
            OutlinedButton(
                onClick = {
                    ai.antigem.ui.components.pet.PetVoiceChat.init(context)
                    ai.antigem.data.jarvis.JarvisVoice.init(context.applicationContext)
                    ai.antigem.ui.components.pet.PetVoiceChat.testVoice(
                        PetSettings(voiceEnabled = true, voiceEngine = ai.antigem.ui.components.pet.PetVoiceChat.VOICE_JARVIS)
                    )
                    testStatus = "Jarvis TTS voice test chal raha hai..."
                },
                modifier = Modifier.weight(1f)
            ) { Text("Test TTS Voice") }
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            OutlinedButton(onClick = { open(SettingsSection.JARVIS) }) { Text("Jarvis Home") }
            OutlinedButton(onClick = { open(SettingsSection.JARVIS_WAKE) }) { Text("Wake Words") }
            OutlinedButton(onClick = { open(SettingsSection.JARVIS_VOICE) }) { Text("Voice Output") }
            OutlinedButton(onClick = { open(SettingsSection.JARVIS_ENGINE) }) { Text("TTS Engine") }
            OutlinedButton(onClick = { open(SettingsSection.JARVIS_LISTEN) }) { Text("Listening") }
            OutlinedButton(onClick = { open(SettingsSection.JARVIS_PERSONALITY) }) { Text("Personality") }
            OutlinedButton(onClick = { open(SettingsSection.JARVIS_AGENT) }) { Text("Agent") }
            OutlinedButton(onClick = { open(SettingsSection.JARVIS_TASKS) }) { Text("Tasks") }
            OutlinedButton(onClick = { open(SettingsSection.JARVIS_APPROVALS) }) { Text("Approvals") }
            OutlinedButton(onClick = { open(SettingsSection.JARVIS_CHAT) }) { Text("Chat") }
            OutlinedButton(onClick = { open(SettingsSection.JARVIS_SETUP) }) { Text("Setup") }
        }
    }
}

/**
 * Live Screen Share & Control card for the Pet section.
 * Uses Accessibility Service (Android 11+) to stream live scaled snapshots + UI tree context
 * without needing a separate MediaProjection prompt.
 */
@Composable
internal fun PetLiveScreenShareCard(s: PetSettings, update: PetUpdate) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var tick by remember { mutableIntStateOf(0) }
    if (LocalSettingsReady.current) DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick++
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val a11yOk = remember(tick) { ai.antigem.ui.components.pet.PetVoiceChat.isAccessibilityReady() }
    val isSharing by ai.antigem.ui.components.pet.PetLiveScreenShare.isSharing.collectAsState()
    val statusText by ai.antigem.ui.components.pet.PetLiveScreenShare.statusText.collectAsState()
    val frameSize by ai.antigem.ui.components.pet.PetLiveScreenShare.frameSizeText.collectAsState()
    val lastUpdated by ai.antigem.ui.components.pet.PetLiveScreenShare.lastUpdatedText.collectAsState()
    val lastError by ai.antigem.ui.components.pet.PetLiveScreenShare.lastError.collectAsState()
    val previewBmp by ai.antigem.ui.components.pet.PetLiveScreenShare.latestBitmap.collectAsState()

    SettingsCardRow {
        SettingsGroupLabel("Live Screen Share & Control")
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                Modifier.size(10.dp).clip(CircleShape).background(
                    if (isSharing) Color(0xFFEF4444) else MaterialTheme.colorScheme.outlineVariant
                )
            )
            Text(
                statusText,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (isSharing) Color(0xFFEF4444) else MaterialTheme.colorScheme.onSurface
            )
        }
        val meta = buildList {
            if (frameSize.isNotBlank()) add(frameSize)
            if (lastUpdated.isNotBlank()) add("Updated $lastUpdated")
        }.joinToString(" • ")
        if (meta.isNotBlank()) {
            Text(
                meta,
                Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (!a11yOk) {
            Text(
                "Enable Accessibility Service so the pet can capture live screen frames and tap/scroll/open apps.",
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
            TextButton(
                onClick = { ai.antigem.ui.components.pet.PetVoiceChat.openAccessibilitySettings(context) },
                modifier = Modifier.padding(horizontal = 8.dp)
            ) { Text("Allow Accessibility") }
        }
        if (!lastError.isNullOrBlank()) {
            Text(
                lastError.orEmpty(),
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        previewBmp?.let { bmp ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(200.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF101014)),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Live screen share preview",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    if (isSharing) {
                        ai.antigem.ui.components.pet.PetLiveScreenShare.stop()
                    } else {
                        ai.antigem.ui.components.pet.PetLiveScreenShare.start(context, s)
                    }
                },
                enabled = isSharing || a11yOk,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(if (isSharing) "⏹  Stop Live Share" else "▶  Start Live Share")
            }
            OutlinedButton(
                onClick = { ai.antigem.ui.components.pet.PetLiveScreenShare.captureNow(context, s) },
                enabled = a11yOk,
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Snapshot")
            }
        }
        SettingsRule()
        SettingsSwitch(
            "Auto-Start on Live Call",
            s.autoShareOnCall,
            { v -> update { it.copy(autoShareOnCall = v) } },
            hint = "Automatically shares live screen snapshots + UI tree during Live Voice Calls and stops when the call ends"
        )
        SettingsRule()
        SettingsChoice(
            "Capture Interval",
            s.screenShareIntervalMs,
            listOf(1000 to "1s", 2000 to "2s", 3000 to "3s", 5000 to "5s")
        ) { v -> update { it.copy(screenShareIntervalMs = v) } }
        SettingsRule()
        SettingsChoice(
            "Frame Size",
            s.screenShareMaxWidth,
            listOf(540 to "Low (540px)", 720 to "Balanced (720px)", 1080 to "Sharp (1080px)")
        ) { v -> update { it.copy(screenShareMaxWidth = v) } }
        Text(
            "Voice commands: say \"start screen share\" or \"stop screen share\", or toggle Live from the floating pet menu. Pauses automatically while Private Space is open.",
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Live phone awareness snapshot + Live Call screen-control toggles.
 */
@Composable
internal fun PetLiveAwarenessCard(s: PetSettings, update: PetUpdate) {
    val context = LocalContext.current
    val snap = remember(s.liveScreenWatch) { ai.antigem.ui.components.pet.PetPhoneContext.snapshot(context) }
    SettingsCardRow {
        SettingsGroupLabel("Live Screen Watch & Call Phone Control")
        Text(
            "Now: ${snap.timeText} • Battery ${if (snap.batteryPct >= 0) "${snap.batteryPct}%" else "?"}${if (snap.charging) " ⚡" else ""} • WiFi ${if (snap.wifi) "ON" else "OFF"} • Apps: ${snap.installedApps.size}${if (snap.foregroundApp.isNotBlank()) " • Front: ${snap.foregroundApp}" else ""}",
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        SettingsRule()
        SettingsSwitch(
            "Live Call Voice Control",
            s.liveCallControl,
            { v -> update { it.copy(liveCallControl = v) } },
            hint = "During an active Live Call, saying 'scroll down', 'open YouTube', 'tap Send', 'back', 'home' runs live on screen!"
        )
        SettingsRule()
        SettingsSwitch(
            "Live Screen Watch",
            s.liveScreenWatch,
            { v -> update { it.copy(liveScreenWatch = v) } },
            hint = "Lets Reet know your active app, battery, Wi-Fi & screen context while talking or checking in"
        )
    }
}

/**
 * Proactive 3-4 hour check-in ("Tittu! Kya kar rahe ho?") with quiet hours & optional auto Live Call.
 */
@Composable
internal fun PetCheckInCard(s: PetSettings, update: PetUpdate) {
    val context = LocalContext.current
    SettingsCardRow {
        SettingsGroupLabel("Proactive Check-In (\"Tittu! Kya kar rahe ho?\")")
        SettingsChoice(
            "Check-In Interval",
            s.checkInHours,
            listOf(
                0 to "Off",
                2 to "Every 2 hours",
                3 to "Every 3 hours",
                4 to "Every 4 hours",
                6 to "Every 6 hours"
            )
        ) { hrs ->
            update { it.copy(checkInHours = hrs) }
            ai.antigem.ui.components.pet.PetCheckInWorker.schedule(context, hrs)
        }
        SettingsRule()
        SettingsSwitch(
            "Quiet Hours (11 PM – 7 AM)",
            s.checkInQuietHours,
            { v -> update { it.copy(checkInQuietHours = v) } },
            hint = "Skips check-ins at night while you sleep"
        )
        SettingsRule()
        Text(
            "Check-ins send a quiet notification only — Live Call starts only when you tap or speak.",
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        SettingsRule()
        TextButton(
            onClick = { ai.antigem.ui.components.pet.PetCheckInWorker.triggerCheckInNow(context, s) },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Test Check-In Now (\"Tittu! Kya kar rahe ho?\")") }
    }
}

/**
 * Tittu's persistent personal memory + safe daily learning reflection journal.
 */
@Composable
internal fun PetMemoryAndLearnCard(s: PetSettings, update: PetUpdate) {
    val context = LocalContext.current
    var profile by remember(s.tittuProfile) { mutableStateOf(s.tittuProfile) }
    var learnLog by remember { mutableStateOf(ai.antigem.ui.components.pet.PetDailyLearnWorker.latestEntries(context)) }
    SettingsCardRow {
        SettingsGroupLabel("About Tittu & Daily Self-Learning")
        Text(
            "Write anything Reet should always remember about you (routine, likes, projects, favorite apps). She reads this whenever you talk.",
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = profile,
            onValueChange = { profile = it.take(1000) },
            label = { Text("About Tittu (Reet's Memory)") },
            placeholder = { Text("e.g. Call me Tittu. I love coding on Reet2.0, night owl, speak sweet Hinglish...") },
            minLines = 3,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = { update { it.copy(tittuProfile = profile) } }) { Text("Save Memory") }
        }
        SettingsRule()
        SettingsSwitch(
            "Daily Learning Log (Safe Background)",
            s.dailyLearnEnabled,
            { v ->
                update { it.copy(dailyLearnEnabled = v) }
                ai.antigem.ui.components.pet.PetDailyLearnWorker.schedule(context, v)
            },
            hint = "Saves daily habit insights & tips to ~/.antigem/reet_learning_log.md (never silently edits app code without your approval)"
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = {
                ai.antigem.ui.components.pet.PetDailyLearnWorker.runReflectionNow(context, s.copy(tittuProfile = profile))
                learnLog = ai.antigem.ui.components.pet.PetDailyLearnWorker.latestEntries(context)
            }) { Text("Learn & Reflect Now") }
        }
        if (learnLog.isNotBlank()) {
            Text(
                learnLog.take(700),
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * All permissions needed for full phone control, floating overlay, wake words, and Default Digital Assistant App.
 */
@Composable
internal fun PetPermissionsCard(open: ((SettingsSection) -> Unit)? = null) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var tick by remember { mutableIntStateOf(0) }
    if (LocalSettingsReady.current) DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick++
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val overlayOk = remember(tick) { android.provider.Settings.canDrawOverlays(context) }
    val micOk = remember(tick) { ai.antigem.ui.components.pet.PetVoiceChat.hasMicPermission(context) }
    val a11yOk = remember(tick) { ai.antigem.ui.components.pet.PetVoiceChat.isAccessibilityReady() }
    val notifOk = remember(tick) {
        android.os.Build.VERSION.SDK_INT < 33 ||
            androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    val assistantOk = remember(tick) { ai.antigem.ui.components.pet.PetVoiceChat.isDefaultAssistant(context) }
    val batteryOk = remember(tick) {
        val pm = context.getSystemService(android.os.PowerManager::class.java)
        pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    }

    val writeSettingsOk = remember(tick) { ai.antigem.ui.components.pet.PetSystemActions.canWriteSystemSettings(context) }
    val contactsOk = remember(tick) { ai.antigem.ui.components.pet.PetContactResolver.hasPermission(context) }
    val notifListenerOk = remember(tick) { ai.antigem.ui.components.pet.PetNotificationListener.isAccessEnabled(context) }
    val adbState by ai.antigem.data.adb.AdbConnectManager.state.collectAsState()
    val adbOk = adbState.connectedDevice != null
    val termuxApiAppOk = remember(tick) { ai.antigem.data.local.LocalEnvironmentManager.isTermuxApiAppInstalled(context) }
    val termuxApiPkgOk = remember(tick) { ai.antigem.data.local.LocalEnvironmentManager.isTermuxApiPackageInstalled(context) }
    val termuxApiOk = termuxApiAppOk && termuxApiPkgOk
    val readyCount = listOf(overlayOk, micOk, a11yOk, notifOk, assistantOk, batteryOk, writeSettingsOk, contactsOk, notifListenerOk, adbOk, termuxApiOk).count { it }
    val totalCount = 11

    @Composable
    fun PermRow(title: String, ok: Boolean, hint: String, actionLabel: String = "Allow", onGrant: () -> Unit) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (ok) {
                Text("✓ ON", style = MaterialTheme.typography.labelMedium, color = Color(0xFF22C55E), fontWeight = FontWeight.SemiBold)
            } else {
                TextButton(onClick = onGrant) { Text(actionLabel) }
            }
        }
    }

    SettingsCardRow {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.weight(1f)) {
                Text("Full Phone Connection Hub", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    if (readyCount == totalCount) "Sab connected hai! Full phone control ready."
                    else "$readyCount / $totalCount bridges active — tap Allow/Open to finish setup",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = { tick++ }) { Text("Refresh") }
        }
        LinearProgressIndicator(
            progress = { readyCount.toFloat() / totalCount.toFloat() },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).height(6.dp),
            color = if (readyCount >= 6) Color(0xFF22C55E) else MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant
        )
        PermRow("Display over other apps", overlayOk, "Float unified Pet + Jarvis over all apps") {
            runCatching {
                context.startActivity(
                    android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:${context.packageName}")
                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        SettingsRule()
        PermRow("Microphone", micOk, "Talk to Reet / Jarvis & wake words") {
            runCatching {
                context.startActivity(
                    android.content.Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:${context.packageName}")
                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        SettingsRule()
        PermRow("Accessibility (Screen Control)", a11yOk, "Read screen, tap, scroll & open apps") {
            ai.antigem.ui.components.pet.PetVoiceChat.openAccessibilitySettings(context)
        }
        SettingsRule()
        PermRow("Notifications", notifOk, "Task completion alerts & background service") {
            runCatching {
                val intent = if (android.os.Build.VERSION.SDK_INT >= 26) {
                    android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                } else {
                    android.content.Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:${context.packageName}")
                    )
                }.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }
        }
        SettingsRule()
        PermRow("Default Assistant App", assistantOk, "Set Reet2.0 as your phone's assistant") {
            runCatching {
                context.startActivity(
                    android.content.Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        SettingsRule()
        PermRow("Battery Unrestricted", batteryOk, "Keep pet & wake word alive in background") {
            runCatching {
                context.startActivity(
                    android.content.Intent(
                        android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        android.net.Uri.parse("package:${context.packageName}")
                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        SettingsRule()
        PermRow("Modify System Settings", writeSettingsOk, "Lets Pet control screen brightness directly") {
            ai.antigem.ui.components.pet.PetSystemActions.openWriteSettingsPermission(context)
        }
        SettingsRule()
        PermRow("Contacts Access", contactsOk, "Look up names for WhatsApp, SMS, Email & calls") {
            runCatching {
                context.startActivity(
                    android.content.Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:${context.packageName}")
                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        SettingsRule()
        PermRow("Notification Direct Reply", notifListenerOk, "Reply to last WhatsApp / Telegram / SMS hands-free") {
            ai.antigem.ui.components.pet.PetNotificationListener.openSettings(context)
        }
        if (open != null) {
            SettingsRule()
            PermRow(
                "Wireless ADB Connect",
                adbOk,
                adbState.connectedDevice?.let { "Connected: ${it.serial}" }
                    ?: "Optional shell-level control without root",
                actionLabel = "Open"
            ) { open(SettingsSection.ADB_CONNECT) }
            SettingsRule()
            PermRow(
                "Termux:API Hardware Tools",
                termuxApiOk,
                when {
                    termuxApiOk -> "App + package ready (battery, camera, SMS, clipboard)"
                    termuxApiAppOk -> "App installed — install termux-api package"
                    else -> "Optional battery, camera, SMS & clipboard APIs"
                },
                actionLabel = "Open"
            ) { open(SettingsSection.TERMUX_API) }
        }
    }
}

/**
 * Interactive quick-action dashboard for testing unified Pet + Jarvis + Phone Control in 1 tap.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PetQuickCommandsCard(s: PetSettings) {
    val context = LocalContext.current
    var lastActionStatus by remember { mutableStateOf<String?>(null) }

    fun runVoiceCmd(cmd: String) {
        ai.antigem.ui.components.pet.PetVoiceChat.init(context)
        ai.antigem.ui.components.pet.PetVoiceChat.askText(cmd, s)
        lastActionStatus = "Ran: \"$cmd\""
    }

    SettingsCardRow {
        SettingsGroupLabel("Quick Actions & Voice Commands")
        Text(
            "1-tap buttons to test live phone control, Jarvis, voice & status right from the Pets UI.",
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Button(onClick = {
                val snap = ai.antigem.ui.components.pet.PetPhoneContext.snapshot(context)
                val msg = "Tittu! Battery ${if (snap.batteryPct >= 0) "${snap.batteryPct}%" else "unknown"}${if (snap.charging) " charging" else ""}, WiFi ${if (snap.wifi) "ON" else "OFF"}, ${snap.installedApps.size} apps."
                ai.antigem.ui.components.pet.PetVoiceChat.init(context)
                ai.antigem.ui.components.pet.PetVoiceChat.showExternalMessage(msg, speakIt = s.voiceEnabled, settings = s)
                lastActionStatus = msg
            }) { Text("Battery & Status") }
            OutlinedButton(onClick = { runVoiceCmd("torch toggle") }) { Text("Torch") }
            OutlinedButton(onClick = { runVoiceCmd("volume up") }) { Text("Vol +") }
            OutlinedButton(onClick = { runVoiceCmd("volume down") }) { Text("Vol -") }
            OutlinedButton(onClick = { runVoiceCmd("saturday 7 am alarm lagao") }) { Text("Sat 7 AM Alarm") }
            OutlinedButton(onClick = { runVoiceCmd("wifi settings") }) { Text("Wi-Fi Panel") }
            OutlinedButton(onClick = { runVoiceCmd("scroll down") }) { Text("Scroll Down") }
            OutlinedButton(onClick = { runVoiceCmd("home screen") }) { Text("Home") }
            OutlinedButton(onClick = { runVoiceCmd("notifications") }) { Text("Notifications") }
            OutlinedButton(onClick = { runVoiceCmd("open YouTube") }) { Text("Open YouTube") }
            OutlinedButton(onClick = {
                ai.antigem.ui.components.pet.PetVoiceChat.init(context)
                ai.antigem.ui.components.pet.PetVoiceChat.openTextInput()
                lastActionStatus = "Opened floating text box"
            }) { Text("Type to Pet") }
            OutlinedButton(onClick = {
                ai.antigem.ui.components.pet.PetVoiceChat.init(context)
                ai.antigem.ui.components.pet.PetVoiceChat.startLiveCall(context)
                lastActionStatus = "Launching Live Call..."
            }) { Text("Live Call") }
        }
        lastActionStatus?.let { st ->
            Text(
                st,
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

/**
 * Antigravity Account switcher (Pet vs Default App), Jarvis brain connection, Dual Wake Words
 * ("Hey Reet" female / "Hey Jarvis" male), and task-completion auto announce / live call.
 */
@Composable
internal fun PetAccountsAndJarvisCard(s: PetSettings, update: PetUpdate) {
    val context = LocalContext.current
    val accState by ai.antigem.data.remote.AgyAccounts.state.collectAsState()
    val accBusy by ai.antigem.data.remote.AgyAccounts.busy.collectAsState()
    val wakeOn by ai.antigem.data.jarvis.JarvisPreferences.hotword.state.collectAsState()
    val wakePhrase by ai.antigem.data.jarvis.JarvisPreferences.wakePhrase.state.collectAsState()
    val callCaptions by ai.antigem.ui.components.pet.PetVoiceChat.callCaptionsVisible.collectAsState()
    val recentDirectActions by ai.antigem.ui.components.pet.PetAppControl.recentActions.collectAsState()
    var switchStatus by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        ai.antigem.data.jarvis.JarvisPreferences.init(context.applicationContext)
        ai.antigem.data.remote.AgyAccounts.refresh()
    }

    val savedAccounts = accState?.accounts.orEmpty()
    val activeEmail = accState?.current?.email.orEmpty()
    val accountOptions = listOf("" to "Keep active") + savedAccounts.map { it.email to it.email }

    SettingsCardRow {
        SettingsGroupLabel("Jarvis Brain, Dual Wake Words & Task Alerts")
        SettingsSwitch(
            "Direct App Control (In-Process MCP)",
            s.directAppControl,
            { v -> update { it.copy(directAppControl = v) } },
            hint = "NO Accessibility needed: Pet reads chat logs, diagnoses errors, changes settings, switches screens/themes/notes & controls the app from background"
        )
        if (s.directAppControl && recentDirectActions.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Recent background actions",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton(onClick = { ai.antigem.ui.components.pet.PetAppControl.clearHistory() }) {
                        Text("Clear")
                    }
                }
                recentDirectActions.take(5).forEach { act ->
                    Text(
                        "${if (act.ok) "✓" else "✗"} ${act.time} • ${act.tool}: ${act.summary}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (act.ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                        maxLines = 2
                    )
                }
            }
        }
        SettingsRule()
        SettingsSwitch(
            "Connect All Jarvis Functions to Pet",
            s.useJarvisBrain,
            { v -> update { it.copy(useJarvisBrain = v) } },
            hint = "Pet uses Jarvis's full tools, chats, commands & automation when Jarvis is ON"
        )
        SettingsRule()
        SettingsSwitch(
            "Wake Word (Hey Reet — Female)",
            wakeOn == "phrase",
            { on -> ai.antigem.ui.components.pet.PetVoiceChat.setDualWakeWords(context, on) },
            hint = "\"Hey Reet\" → Female voice & persona (Reet) | Active: $wakePhrase"
        )
        SettingsRule()
        SettingsSwitch(
            "Show Live Call Text Bubble on Pet",
            callCaptions,
            { ai.antigem.ui.components.pet.PetVoiceChat.toggleCallCaptions() },
            hint = "Double-tap the pet during a Live Call to turn captions ON/OFF"
        )
        SettingsRule()
        SettingsSwitch(
            "Announce Task Done (Text + S3 Pro TTS)",
            s.autoAnnounceDone,
            { v -> update { it.copy(autoAnnounceDone = v) } },
            hint = "Shows the reply text bubble, speaks it with S3 Pro / Pet TTS, then auto-hides the text in 12s"
        )
        SettingsRule()
        Text(
            "Live Call is manual only — it starts only when you tap or call it.",
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        SettingsRule()
        SettingsGroupLabel("Antigravity Accounts (Pet vs Default App)")
        if (savedAccounts.isEmpty()) {
            Text(
                "No saved Antigravity accounts found yet. Active: ${activeEmail.ifBlank { "not signed in" }}. Add both accounts in Settings → Antigravity → Accounts.",
                Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Text(
                "Active now: ${activeEmail.ifBlank { "none" }} • Antigravity runs one hub login at a time, so use 1-tap switch below.",
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SettingsChoice("Pet Account", s.petAgyAccount, accountOptions) { v ->
                update { it.copy(petAgyAccount = v) }
            }
            SettingsRule()
            SettingsChoice("Default App Account", s.defaultAgyAccount, accountOptions) { v ->
                update { it.copy(defaultAgyAccount = v) }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                TextButton(
                    enabled = !accBusy && s.petAgyAccount.isNotBlank(),
                    onClick = {
                        switchStatus = "Switching to Pet account..."
                        ai.antigem.ui.components.pet.PetVoiceChat.switchToAccount(s.petAgyAccount) { err ->
                            switchStatus = err ?: "Switched to Pet account: ${s.petAgyAccount}"
                        }
                    }
                ) { Text("Use Pet Acc") }
                TextButton(
                    enabled = !accBusy && s.defaultAgyAccount.isNotBlank(),
                    onClick = {
                        switchStatus = "Switching to Default App account..."
                        ai.antigem.ui.components.pet.PetVoiceChat.switchToAccount(s.defaultAgyAccount) { err ->
                            switchStatus = err ?: "Switched to Default App: ${s.defaultAgyAccount}"
                        }
                    }
                ) { Text("Use Default Acc") }
            }
            switchStatus?.let {
                Text(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
            }
            SettingsRule()
            SettingsSwitch(
                "Auto-Switch Account on Low Quota",
                s.autoSwitchAccountOnQuota,
                { v ->
                    update { it.copy(autoSwitchAccountOnQuota = v) }
                    if (v) ai.antigem.ui.components.pet.PetVoiceChat.resetQuotaSwitchCycle()
                },
                hint = "When active model quota drops to threshold (and no reply is running), switches to the next saved account automatically"
            )
            if (s.autoSwitchAccountOnQuota) {
                SettingsRule()
                SettingsChoice(
                    "Switch When Quota ≤",
                    s.autoSwitchThresholdPct,
                    listOf(0 to "0% (Exhausted)", 5 to "5%", 10 to "10%", 15 to "15%")
                ) { v ->
                    update { it.copy(autoSwitchThresholdPct = v) }
                    ai.antigem.ui.components.pet.PetVoiceChat.resetQuotaSwitchCycle()
                }
                Text(
                    "Safe mode: 90s cooldown between switches, never cuts off an active reply, and stops once all saved accounts are tried.",
                    Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Antigravity Live Call Voice Picker + Pet Single-Tap Live Chat Mode Selector
 * (matches the native Voice sheet: 9 orb voice cards, Language chips, Speed chips, and 1-tap call).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PetLiveCallCard(s: PetSettings, update: PetUpdate) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { ai.antigem.data.voice.AgyVoicePreferences.init(context.applicationContext) }
    val selectedVoice by ai.antigem.data.voice.AgyVoicePreferences.voice.collectAsState()
    val selectedLang by ai.antigem.data.voice.AgyVoicePreferences.language.collectAsState()
    val selectedSpeed by ai.antigem.data.voice.AgyVoicePreferences.speed.collectAsState()
    val speakerOn by ai.antigem.data.voice.AgyVoicePreferences.speaker.collectAsState()
    val captionsOn by ai.antigem.ui.components.pet.PetVoiceChat.callCaptionsVisible.collectAsState()
    val geminiState by ai.antigem.ui.components.pet.PetGeminiLive.state.collectAsState()
    var geminiKey by remember(context, s.petLiveProvider, s.geminiLiveModel, s.geminiLiveVoice) {
        mutableStateOf(ai.antigem.ui.components.pet.PetVoiceChat.getDedicatedGeminiLiveKey(context))
    }
    var showGeminiKey by remember { mutableStateOf(false) }
    var geminiModel by remember(s.geminiLiveModel) { mutableStateOf(s.geminiLiveModel) }
    var showLegacyVoices by remember(s.petLiveProvider) { mutableStateOf(s.petLiveProvider != PetSettings.LIVE_GEMINI) }
    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            ai.antigem.ui.components.pet.PetGeminiLive.start(context, s)
        } else {
            ai.antigem.ui.components.pet.PetVoiceChat.showBubble("Mic permission de do pehle! 🎙️", 3500L)
        }
    }
    val previewPlaying by ai.antigem.data.voice.AgyVoicePreview.playing.collectAsState()
    val voices = ai.antigem.data.voice.AgyVoicePreferences.voices
    val speeds = ai.antigem.data.voice.AgyVoicePreferences.speeds

    SettingsCardRow {
        SettingsGroupLabel("Gemini Live (Pet Call Engine)")
        Text(
            "Replaces Antigravity Live Call inside the Pet with direct Gemini Live WebSocket audio (16kHz in / 24kHz out).",
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        SettingsChoice(
            "Call Engine",
            s.petLiveProvider,
            listOf(
                PetSettings.LIVE_GEMINI to "Gemini Live (Default)",
                PetSettings.LIVE_AGY to "Antigravity Live Call (Legacy)"
            )
        ) { v -> update { it.copy(petLiveProvider = v) } }
        if (s.petLiveProvider == PetSettings.LIVE_GEMINI) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                ) {
                    Text(
                        "Full Control · Tools + Skills + Multi-Agent + Phone",
                        Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                if (geminiState.activeToolLabel.isNotBlank()) {
                    Text(
                        "⚡ Running: ${geminiState.activeToolLabel}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedTextField(
                    value = geminiKey,
                    onValueChange = {
                        geminiKey = it
                        ai.antigem.ui.components.pet.PetVoiceChat.setGeminiLiveKey(context, it)
                    },
                    label = { Text("Gemini API Key (blank = reuse Pet Custom AI key)") },
                    visualTransformation = if (showGeminiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showGeminiKey = !showGeminiKey }) {
                            Icon(
                                imageVector = if (showGeminiKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = if (showGeminiKey) "Hide API key" else "Show API key"
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "Model presets",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ai.antigem.ui.components.pet.PetGeminiLive.MODEL_PRESETS.forEach { (label, id) ->
                        FilterChip(
                            selected = geminiModel.trim().equals(id, ignoreCase = true),
                            onClick = {
                                geminiModel = id
                                update { st -> st.copy(geminiLiveModel = id) }
                            },
                            label = { Text(label, maxLines = 1) }
                        )
                    }
                }
                OutlinedTextField(
                    value = geminiModel,
                    onValueChange = {
                        geminiModel = it
                        update { st -> st.copy(geminiLiveModel = it) }
                    },
                    label = { Text("Gemini Live Model ID") },
                    placeholder = { Text(ai.antigem.ui.components.pet.PetGeminiLive.DEFAULT_MODEL) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "Voice",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ai.antigem.ui.components.pet.PetGeminiLive.VOICES.forEach { vName ->
                        FilterChip(
                            selected = s.geminiLiveVoice.equals(vName, ignoreCase = true),
                            onClick = { update { st -> st.copy(geminiLiveVoice = vName) } },
                            label = { Text(vName, maxLines = 1) }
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
                            if (geminiState.inCall) {
                                ai.antigem.ui.components.pet.PetGeminiLive.end()
                            } else if (!ai.antigem.ui.components.pet.PetVoiceChat.hasMicPermission(context)) {
                                micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            } else {
                                ai.antigem.ui.components.pet.PetGeminiLive.start(context, s)
                            }
                        }
                    ) {
                        Text(if (geminiState.inCall) "End Gemini Live" else "Start Gemini Live")
                    }
                    val statusMsg = geminiState.error ?: geminiState.statusText
                    if (statusMsg.isNotBlank()) {
                        Text(
                            statusMsg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (geminiState.error != null) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            SettingsSwitch(
                "Send Live Screen Frames to Gemini Live",
                s.geminiLiveShareFrames,
                { v -> update { it.copy(geminiLiveShareFrames = v) } },
                hint = "Streams throttled JPEG frames while Live Screen Share is ON (pauses automatically in Private Space)"
            )
            SettingsRule()
        }
        SettingsGroupLabel("Unified Pet Live Call Controls")
        SettingsSwitch(
            "In-Call Quick Controls (1=Mute · 2=End)",
            s.liveCallPetControls,
            { v -> update { it.copy(liveCallPetControls = v) } },
            hint = "While a Live Call is active: 1 tap = Mute/Unmute · 2 taps = End call · Long-press still follows your Long-Press Action (default: full menu with Speaker, Mic, Captions, End + all options)."
        )
        SettingsRule()
        SettingsSwitch(
            "Start Calls on Speaker",
            speakerOn,
            { on -> ai.antigem.data.voice.AgyVoicePreferences.setSpeaker(on) },
            hint = "Switch Speaker / Earpiece / Bluetooth anytime from the Pet's long-press menu"
        )
        SettingsRule()
        SettingsSwitch(
            "Show Live Call Captions on Pet",
            captionsOn,
            { ai.antigem.ui.components.pet.PetVoiceChat.toggleCallCaptions() },
            hint = "Shows live call transcript in the Pet's speech bubble"
        )
        SettingsRule()
        SettingsGroupLabel("Pet Tap & Press Gestures")
        Text(
            "Assign a different action to Single Tap, Double Tap, Triple Tap, and Long Press (works inside the app & floating outside).",
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        SettingsChoice(
            "Single-Tap Action",
            s.singleTapGesture,
            PetSettings.GESTURE_CHOICES
        ) { v -> update { it.copy(singleTapGesture = v) } }
        SettingsRule()
        SettingsChoice(
            "Double-Tap Action",
            s.doubleTapGesture,
            PetSettings.GESTURE_CHOICES
        ) { v -> update { it.copy(doubleTapGesture = v) } }
        SettingsRule()
        SettingsChoice(
            "Triple-Tap Action",
            s.tripleTapGesture,
            PetSettings.GESTURE_CHOICES
        ) { v -> update { it.copy(tripleTapGesture = v) } }
        SettingsRule()
        SettingsChoice(
            "Long-Press Action",
            s.longPressGesture,
            PetSettings.GESTURE_CHOICES
        ) { v ->
            update {
                it.copy(
                    longPressGesture = v,
                    longPressAutopilot = v == PetSettings.GESTURE_AUTOPILOT,
                    longPressOpenApp = v == PetSettings.GESTURE_OPEN_APP
                )
            }
        }
        Text(
            "Tip: Keep Long-Press on \"Show All Options Menu\" to access Call, Voice, Ask, Chat, Float, Live Screen, Jarvis, Audit, Autopilot, Scan QR, Flow, Meet, Dance, Special, Treat, Nap, Settings & Hide in one press.",
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp, top = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        SettingsRule()
        if (s.petLiveProvider == PetSettings.LIVE_GEMINI) {
            TextButton(
                onClick = { showLegacyVoices = !showLegacyVoices },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
            ) {
                Text(
                    if (showLegacyVoices) "Hide Legacy Antigravity Voices"
                    else "Legacy Antigravity Voices (Optional)"
                )
            }
        }
        if (s.petLiveProvider != PetSettings.LIVE_GEMINI || showLegacyVoices) {
            Text(
                "Live Call Voice (Default Antigravity — untouched)",
                Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 2.dp),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                "Tap a voice to preview and select it. Reet will call you Tittu on calls.",
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            // 3x3 orb voice grid (matching Antigravity's native voice sheet)
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                voices.chunked(3).forEach { rowVoices ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        rowVoices.forEach { v ->
                            val active = v.name == selectedVoice
                            val borderCol = if (active) Color(v.core) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                            val bgCol = if (active) Color(v.deep).copy(alpha = 0.28f) else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f)
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable {
                                        ai.antigem.data.voice.AgyVoicePreferences.setVoice(v.name)
                                        ai.antigem.data.voice.AgyVoicePreferences.setPicked()
                                        ai.antigem.data.voice.AgyVoicePreview.play(context, v.name)
                                    },
                                shape = RoundedCornerShape(14.dp),
                                color = bgCol,
                                border = BorderStroke(if (active) 1.5.dp else 1.dp, borderCol)
                            ) {
                                Column(Modifier.padding(horizontal = 9.dp, vertical = 8.dp)) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Box(
                                                Modifier.size(16.dp).clip(CircleShape).background(
                                                    Brush.radialGradient(
                                                        listOf(Color(v.glint), Color(v.core), Color(v.deep))
                                                    )
                                                )
                                            )
                                            Text(
                                                v.name,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (active) {
                                            Icon(
                                                Icons.Filled.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                                tint = Color(v.glint)
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        when {
                                            previewPlaying == v.name -> "Playing..."
                                            active -> "Selected"
                                            else -> v.tone
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "Language",
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(6.dp))
            val langOptions = listOf(
                ai.antigem.data.voice.AgyVoicePreferences.LANGUAGE_AUTO to "Phone language",
                "en-US" to "English",
                "hi-IN" to "हिन्दी · Hindi",
                "ne-NP" to "नेपाली · Nepali",
                "gu-IN" to "ગુજરાતી · Gujarati",
                "bn-IN" to "বাংলা · Bangla"
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                langOptions.forEach { (tag, label) ->
                    val isSel = selectedLang == tag
                    FilterChip(
                        selected = isSel,
                        onClick = { ai.antigem.data.voice.AgyVoicePreferences.setLanguage(tag) },
                        label = { Text(label, maxLines = 1) }
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Speed",
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                speeds.forEach { sp ->
                    val label = if (sp == 1.0) "1×" else if (sp == 2.0) "2×" else "${sp}×"
                    val isSel = kotlin.math.abs(selectedSpeed - sp) < 0.01
                    FilterChip(
                        selected = isSel,
                        onClick = { ai.antigem.data.voice.AgyVoicePreferences.setSpeed(sp) },
                        label = { Text(label, maxLines = 1) }
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = { ai.antigem.ui.components.pet.PetVoiceChat.startLiveCall(context) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text("📞  Start Live Call ($selectedVoice)")
            }
        }
    }
}

@Composable
private fun PetVoiceCard(s: PetSettings, update: PetUpdate) {
    val context = LocalContext.current
    var micAllowed by remember { mutableStateOf(ai.antigem.ui.components.pet.PetVoiceChat.hasMicPermission(context)) }
    var a11yReady by remember { mutableStateOf(ai.antigem.ui.components.pet.PetVoiceChat.isAccessibilityReady()) }
    val owner = LocalLifecycleOwner.current
    if (LocalSettingsReady.current) DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                micAllowed = ai.antigem.ui.components.pet.PetVoiceChat.hasMicPermission(context)
                a11yReady = ai.antigem.ui.components.pet.PetVoiceChat.isAccessibilityReady()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    var pitch by remember(s.voicePitch) { mutableFloatStateOf(s.voicePitch) }
    var rate by remember(s.voiceRate) { mutableFloatStateOf(s.voiceRate) }
    var customUrl by remember(s.customTtsUrl) { mutableStateOf(s.customTtsUrl) }
    var customModel by remember(s.customTtsModel) { mutableStateOf(s.customTtsModel) }
    var customVoice by remember(s.customTtsVoice) { mutableStateOf(s.customTtsVoice) }
    var customKey by remember { mutableStateOf(ai.antigem.ui.components.pet.PetVoiceChat.getCustomTtsKey(context)) }
    SettingsCardRow {
        SettingsGroupLabel("Secondary / Custom TTS Engine (Pet Voice)")
        SettingsSwitch(
            "Natural Voice Replies",
            s.voiceEnabled,
            { v -> update { it.copy(voiceEnabled = v) } },
            hint = "Used for Pet voice chat only — Antigravity Live Call default voices are untouched"
        )
        SettingsRule()
        SettingsChoice(
            "Voice / TTS Engine",
            s.voiceEngine,
            listOf(
                ai.antigem.ui.components.pet.PetVoiceChat.VOICE_READ_ALOUD to "Read Aloud TTS (Fish Audio S3 Pro / Active)",
                ai.antigem.ui.components.pet.PetVoiceChat.VOICE_HINDI to "Hindi / Hinglish (Free Natural + Offline Fallback)",
                ai.antigem.ui.components.pet.PetVoiceChat.VOICE_EN_IN to "English India (Free Natural + Offline Fallback)",
                ai.antigem.ui.components.pet.PetVoiceChat.VOICE_JARVIS to "Jarvis TTS Engine (Shared Profile + Fallback)",
                ai.antigem.ui.components.pet.PetVoiceChat.VOICE_CUSTOM_OPENAI to "Custom OpenAI-Compatible TTS",
                ai.antigem.ui.components.pet.PetVoiceChat.VOICE_DEVICE to "Offline Android Device TTS"
            )
        ) { v -> update { it.copy(voiceEngine = v) } }
        if (s.voiceEngine == ai.antigem.ui.components.pet.PetVoiceChat.VOICE_READ_ALOUD) {
            val activeProfile by remember(context) { ai.antigem.data.audio.speech.VoiceProfiles.chat(context) }.current.collectAsState()
            val detail = buildString {
                append("Active: ")
                append(activeProfile.provider.id.uppercase())
                if (activeProfile.modelId.isNotBlank()) append(" · ${activeProfile.modelId}")
                val vName = activeProfile.voiceLabel.ifBlank { activeProfile.voice.take(10) }
                if (vName.isNotBlank()) append(" · $vName")
                if (activeProfile.language.isNotBlank()) append(" (${activeProfile.language})")
            }
            Text(
                "$detail — uses the API key saved in Settings → Read Aloud with auto fallback.",
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (s.voiceEngine == ai.antigem.ui.components.pet.PetVoiceChat.VOICE_CUSTOM_OPENAI) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = customUrl,
                    onValueChange = { customUrl = it; update { st -> st.copy(customTtsUrl = it) } },
                    label = { Text("Base URL (e.g. https://api.openai.com/v1)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = customKey,
                    onValueChange = { customKey = it; ai.antigem.ui.components.pet.PetVoiceChat.setCustomTtsKey(context, it) },
                    label = { Text("API Key (stored locally)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = customModel,
                        onValueChange = { customModel = it; update { st -> st.copy(customTtsModel = it) } },
                        label = { Text("Model (tts-1)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = customVoice,
                        onValueChange = { customVoice = it; update { st -> st.copy(customTtsVoice = it) } },
                        label = { Text("Voice (nova)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        SettingsRule()
        SettingsSwitch(
            "Tap floating pet to talk",
            s.voiceTapTalk,
            { v -> update { it.copy(voiceTapTalk = v) } },
            hint = "Single-tap = Mic ON/OFF • Double-tap = Mini Window • Long-press = Open Reet2.0"
        )
        if (!micAllowed && s.voiceTapTalk) {
            Text(
                "Microphone permission is needed to talk to the pet.",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
            TextButton(
                onClick = {
                    runCatching {
                        context.startActivity(
                            android.content.Intent(
                                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.parse("package:${context.packageName}")
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                },
                modifier = Modifier.padding(horizontal = 8.dp)
            ) { Text("Grant Microphone") }
        }
        SettingsRule()
        SettingsSwitch(
            "Screen Control (Accessibility)",
            s.voiceControl,
            { v -> update { it.copy(voiceControl = v) } },
            hint = if (a11yReady) "ON — say 'scroll down', 'open YouTube', 'tap Send', 'back'"
            else "Turn on Accessibility so the pet can read, tap & scroll your screen"
        )
        if (!a11yReady && s.voiceControl) {
            TextButton(
                onClick = { ai.antigem.ui.components.pet.PetVoiceChat.openAccessibilitySettings(context) },
                modifier = Modifier.padding(horizontal = 8.dp)
            ) { Text("Enable Accessibility Permission") }
        }
        SettingsRule()
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            SettingsSlider(
                "Voice pitch",
                pitch,
                0.8f..1.8f,
                10,
                { "%.2fx".format(it) },
                { pitch = (it * 20).roundToInt() / 20f },
                onFinished = { update { it.copy(voicePitch = pitch) } },
                adjustment = 0.05f,
                numericButtons = true
            )
            SettingsRule(0.dp)
            SettingsSlider(
                "Voice speed",
                rate,
                0.7f..1.6f,
                9,
                { "%.2fx".format(it) },
                { rate = (it * 20).roundToInt() / 20f },
                onFinished = { update { it.copy(voiceRate = rate) } },
                adjustment = 0.05f,
                numericButtons = true
            )
        }
        SettingsRule()
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(
                onClick = {
                    ai.antigem.ui.components.pet.PetVoiceChat.init(context)
                    ai.antigem.ui.components.pet.PetVoiceChat.testVoice(
                        s.copy(
                            voicePitch = pitch,
                            voiceRate = rate,
                            customTtsUrl = customUrl,
                            customTtsModel = customModel,
                            customTtsVoice = customVoice
                        )
                    )
                }
            ) { Text("Test Voice") }
            TextButton(
                onClick = { ai.antigem.ui.components.pet.PetVoiceChat.startLiveCall(context) }
            ) { Text("Start Live Call") }
        }
    }
}

@Composable
internal fun PetPowerPage(s: PetSettings, update: PetUpdate) {
    Column(Modifier.fillMaxSize().settingsScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(SettingsGap)) {
        val stages = listOf(
            L.settings.alpha.powerIdle to L.pets.settings.fps(s.idleFps),
            L.settings.alpha.powerMove to if (s.moveFps == 0) L.pets.settings.screenRate else L.pets.settings.fps(s.moveFps),
            L.settings.alpha.powerStop to secondsLabel(s.restAfterS)
        )
        SettingsPreview(stages.joinToString(". ") { (label, value) -> "$label · $value" }) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth < 220.dp * LocalDensity.current.fontScale) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        stages.forEach { (label, value) -> SettingsDetailRow(label, value) }
                    }
                } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    stages.forEachIndexed { index, (label, value) ->
                        if (index > 0) Icon(Icons.AutoMirrored.Outlined.ArrowForward, null, Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(value, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
        SearchableSetting(SettingsSection.PET_POWER, L.pets.settings.power, hint = L.pets.settings.powerSub, keywords = "fps frame rate cpu saver") {
            SettingsCardRow {
                SettingsGroupLabel(L.pets.settings.power)
                Column(Modifier.selectableGroup()) {
                    PetPower.entries.forEach { p ->
                        val (name, hint) = when (p) {
                            PetPower.SAVER -> L.pets.settings.saver to L.pets.settings.saverSub
                            PetPower.BALANCED -> L.pets.settings.balanced to L.pets.settings.balancedSub
                            PetPower.LIVELY -> L.pets.settings.lively to L.pets.settings.livelySub
                            PetPower.ALWAYS -> L.pets.settings.always to L.pets.settings.alwaysSub
                        }
                        if (p.ordinal > 0) SettingsRule()
                        CheckedSetting(name, s.power == p) { update { it.withPower(p) } }
                        if (s.power == p) Text(hint, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (s.power == null) Text(L.pets.settings.customSub, Modifier.padding(16.dp))
                if (s.restAfterS == 0) Text(L.pets.settings.alwaysWarning(s.idleFps), Modifier.padding(16.dp),
                    color = ai.antigem.theme.AppColors.warning)
            }
        }
        SettingsCardRow {
            SearchableSetting(SettingsSection.PET_POWER, L.pets.settings.goStill, keywords = "pet stop moving") {
                SettingsChoice(L.pets.settings.goStill, s.restAfterS, PetSettings.REST_AFTER.map { it to secondsLabel(it) }) { v ->
                    update { it.copy(restAfterS = v) }
                }
            }
            SettingsRule()
            SearchableSetting(SettingsSection.PET_POWER, L.pets.settings.idleFps, keywords = "pet idle fps") {
                SettingsChoice(L.pets.settings.idleFps, s.idleFps, PetSettings.IDLE_FPS.map { it to L.pets.settings.fps(it) }) { v ->
                    update { it.copy(idleFps = v) }
                }
            }
            SettingsRule()
            SearchableSetting(SettingsSection.PET_POWER, L.pets.settings.moveFps, keywords = "pet motion fps") {
                SettingsChoice(L.pets.settings.moveFps, s.moveFps, PetSettings.MOVE_FPS.map {
                    it to if (it == 0) L.pets.settings.screenRate else L.pets.settings.fps(it)
                }) { v -> update { it.copy(moveFps = v) } }
            }
        }
        SettingsCardRow {
            SearchableSetting(SettingsSection.PET_POWER, L.pets.packs.workAnim, keywords = "pet working calm still") {
                WorkAnimation(s, update)
            }
        }
    }
}

@Composable
internal fun WorkAnimation(s: PetSettings, update: PetUpdate) {
    var reason by remember { mutableStateOf(PackPower.reason()) }
    val owner = LocalLifecycleOwner.current
    if (LocalSettingsReady.current) DisposableEffect(owner) {
        val refresh = { PackPower.still(); reason = PackPower.reason() }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) refresh() }
        owner.lifecycle.addObserver(observer)
        PackPower.listen(refresh)
        onDispose { PackPower.unlisten(refresh); owner.lifecycle.removeObserver(observer) }
    }
    Column {
        SettingsChoice(L.pets.packs.workAnim, s.workAnim, listOf(0 to L.pets.packs.workFull, 1 to L.pets.packs.workCalm,
            2 to L.pets.packs.workStill)) { v -> update { it.copy(workAnim = v) } }
        Text(when (s.workAnim) {
            0 -> L.pets.packs.workFullSub
            2 -> L.pets.packs.workStillSub
            else -> L.pets.packs.workCalmSub
        }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
        reason?.let {
            Text(L.pets.packs.stillNow(when (it) {
                "saver" -> L.pets.packs.reasonSaver
                "animations" -> L.pets.packs.reasonAnimations
                else -> L.pets.packs.reasonHot
            }), Modifier.padding(16.dp), color = ai.antigem.theme.AppColors.warning)
        }
    }
}

private fun secondsLabel(s: Int): String = when {
    s <= 0 -> L.common.never
    s < 60 -> L.pets.settings.secondsShort(s)
    else -> L.pets.settings.minutesShort(s / 60)
}
