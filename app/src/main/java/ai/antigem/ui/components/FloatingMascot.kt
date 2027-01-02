package ai.antigem.ui.components

import ai.antigem.i18n.L
import ai.antigem.ui.components.pet.PetArt
import ai.antigem.ui.components.pet.PetKind
import ai.antigem.ui.components.pet.PetLines
import ai.antigem.ui.components.pet.PetLook
import ai.antigem.ui.components.pet.PetAttentionEffects
import ai.antigem.ui.components.pet.PetHandover
import ai.antigem.ui.components.pet.PetSettings
import ai.antigem.ui.components.pet.PetSim
import ai.antigem.ui.components.pet.PetTuning
import ai.antigem.ui.components.pet.Trick
import ai.antigem.ui.components.pet.createArtFor
import ai.antigem.ui.components.pet.createPackArt
import ai.antigem.ui.components.pet.createPetArt
import ai.antigem.ui.components.pet.linesFor
import ai.antigem.ui.components.pet.menuLabelsFor
import ai.antigem.ui.components.pet.packLines
import ai.antigem.ui.components.pet.PetMenuLabels
import ai.antigem.ui.components.pet.pack.PackLook
import ai.antigem.ui.components.pet.pack.PetPacks
import ai.antigem.ui.components.pet.pack.SpritePetArt
import ai.antigem.ui.components.pet.drawPet
import ai.antigem.ui.components.pet.petLoop
import ai.antigem.ui.components.pet.runPetLoop
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * The floating pet (Gemmy and friends, Settings → Pets): a small cartoon buddy over every screen of the app.
 *
 * Drawn entirely with a Compose Canvas: no images, no animation libraries (see ui/components/pet: PetSim is the
 * simulation and its power rules, PetArt and one file per pet the drawing). One frame loop advances it; only the draw
 * and placement phases read its per-frame state, so it animates without recomposing. When still it uses no CPU at all.
 *
 * Interactions: drag & fling it (it bounces off the screen edges; shake it and it gets dizzy), tap (random
 * reactions; poke it 5 times fast and it gets angry), double-tap (spin), long-press (menu: Dance / its signature move
 * / Treat / Nap / Settings / Hide). On its own it wanders, waves, hops, spins, yawns, shows off and falls asleep when
 * left alone. While the agent is working it thinks (each pet its own way) and celebrates when the turn finishes.
 */

private const val ID_BODY = "mascot_body"
private const val ID_BUBBLE = "mascot_bubble"
private const val ID_MENU = "mascot_menu"

private val MascotInk = Color(0xFF2E2A6B)
private val MascotText = Color(0xFF1B1840)

/** "Hide" on the pet's menu: gone until the app restarts or Settings → Pets shows it again. */
object PetSession {
    val hidden = MutableStateFlow(false)
}

/**
 * The app-wide overlay: shows the chosen pet only once the one-time intro was answered (so it never pops up during
 * setup) and while it is on in Settings → Pets.
 */
@Composable
fun PetOverlay(
    prefs: ai.antigem.data.preferences.AuthPreferences,
    agentWorking: StateFlow<Boolean>,
    onOpenSettings: () -> Unit
) {
    val enabled by prefs.isGemmyEnabled.collectAsState(initial = false)
    val introSeen by prefs.hasSeenGemmyIntro.collectAsState(initial = false)
    val hidden by PetSession.hidden.collectAsState()
    val json by prefs.petSettingsJson.collectAsState(initial = null)
    if (!enabled || !introSeen || hidden) return
    val raw = json ?: return // not loaded yet: don't flash the default pet first
    val settings = remember(raw) { PetSettings.fromJson(raw) }
    FloatingPet(settings, agentWorking, onOpenSettings)
}

@Composable
private fun FloatingPet(
    settings: PetSettings,
    agentWorking: StateFlow<Boolean>,
    onOpenSettings: () -> Unit
) {
    val densityObj = LocalDensity.current
    val d = densityObj.density * settings.size
    val kind = settings.kind
    val look = settings.look()
    val packsVersion by PetPacks.version.collectAsState()
    val packLook = settings.packLook()
    val sim = remember { PetSim(d) }
    val art = remember(kind, look.palette, look.option(kind), d, settings.packId, packLook, settings.workAnim, packsVersion) { createArtFor(settings, d) }
    val tuning = remember(settings) { settings.tuning() }
    val lines = remember(kind, look, settings.packId, packLook.nickname, packsVersion) { linesFor(settings) }
    val menuLabels = remember(kind, look, settings.packId, packsVersion) { menuLabelsFor(settings) }

    val haptic = LocalHapticFeedback.current
    val context = androidx.compose.ui.platform.LocalContext.current
    SideEffect {
        sim.d = d
        sim.art = art
        ai.antigem.ui.components.pet.PetVoiceChat.init(context)
        sim.tuning = tuning
        sim.lines = lines
        sim.hapticLight = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
        sim.hapticStrong = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
    }
    LaunchedEffect(art, tuning) { sim.poke() } // redraw now in the new look / pace

    // Over other apps (PetFloating, Settings → Pets → Outside AntiGem) the pet floats on from where it is here, and
    // back in the app this one takes over from where that one was, so it never jumps
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, sim) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_STOP) PetHandover.save(sim, overlay = false)
            else if (e == Lifecycle.Event.ON_START) PetHandover.backToApp(sim)
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    // optional: out of the way while the keyboard is open (only watched when that setting is on)
    if (settings.hideWithKeyboard) {
        val ime = WindowInsets.ime
        val imeOpen by remember(ime, densityObj) { derivedStateOf { ime.getBottom(densityObj) > 0 } }
        if (imeOpen) return
    }

    val working by agentWorking.collectAsState()
    LaunchedEffect(working, tuning.agentReact) { sim.setAgentWorking(working) }
    // other chats: a badge while some wait for the user, a reaction when one needs them, finishes or fails
    PetAttentionEffects(sim, tuning.agentReact)

    LaunchedEffect(sim) { runPetLoop(sim) }

    if (sim.hideRequested) {
        LaunchedEffect(Unit) {
            kotlinx.coroutines.delay(1100)
            sim.hideRequested = false
            PetSession.hidden.value = true
        }
    }

    val boxSize = (64f * settings.size).dp
    val opacity = settings.opacity
    val callState by ai.antigem.data.voice.AgyVoiceCall.state.collectAsState()
    val geminiState by ai.antigem.ui.components.pet.PetGeminiLive.state.collectAsState()
    val callCaptionsOn by ai.antigem.ui.components.pet.PetVoiceChat.callCaptionsVisible.collectAsState()
    val anyCallActive = geminiState.active || callState.active
    val anyCallMuted = if (geminiState.active) geminiState.muted else callState.muted
    val managers by ai.antigem.data.jarvis.JarvisManagers.managers.collectAsState()
    val autopilotOn = remember(managers) { managers.values.any { it.mission.autopilot } }
    val tapScope = rememberCoroutineScope()
    var tapCount by remember { mutableIntStateOf(0) }
    var tapJob by remember { mutableStateOf<Job?>(null) }
    val multiTapMs = remember(context) { android.view.ViewConfiguration.getDoubleTapTimeout().toLong().coerceAtLeast(280L) }
    DisposableEffect(Unit) { onDispose { tapJob?.cancel() } }
    Layout(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing),
        content = {
            Box(
                Modifier
                    .layoutId(ID_BODY)
                    .size(boxSize)
                    .then(if (opacity < 0.99f) Modifier.graphicsLayer { alpha = opacity } else Modifier)
            ) {
                Canvas(Modifier.matchParentSize()) {
                    sim.frame // redraw on every simulated frame
                    drawPet(sim, art)
                }
                Box(
                    Modifier
                        .matchParentSize()
                        .pointerInput(sim, settings) {
                            val openMainApp = {
                                runCatching {
                                    context.startActivity(
                                        android.content.Intent(context, ai.antigem.MainActivity::class.java).apply {
                                            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                        }
                                    )
                                }
                                Unit
                            }
                            val openFloatChat = {
                                runCatching {
                                    context.startActivity(
                                        android.content.Intent(context, ai.antigem.ui.bubble.FloatingChatActivity::class.java).apply {
                                            addFlags(
                                                android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                                                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                                    android.content.Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                                            )
                                        }
                                    )
                                }
                                Unit
                            }
                            val sayMsg: (String) -> Unit = { msg -> sim.say(msg, 1.5f, force = true) }
                            detectTapGestures(
                                onPress = { at ->
                                    sim.onPress(if (at.x < size.width / 2f) -1 else 1)
                                    tryAwaitRelease()
                                },
                                onTap = {
                                    tapJob?.cancel()
                                    tapCount += 1
                                    if (tapCount >= 3) {
                                        tapCount = 0
                                        if (tuning.haptics) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        ai.antigem.ui.components.pet.PetVoiceChat.onTripleTap(
                                            context = context,
                                            settings = settings,
                                            onSay = sayMsg,
                                            onMenu = { sim.onLongPress() },
                                            onReact = { sim.onDoubleTap() },
                                            onOpenApp = openMainApp,
                                            onOpenChat = openMainApp,
                                            onFloatChat = openFloatChat,
                                            onOpenSettings = onOpenSettings
                                        )
                                    } else {
                                        tapJob = tapScope.launch {
                                            delay(multiTapMs)
                                            val count = tapCount
                                            tapCount = 0
                                            if (count == 1) {
                                                ai.antigem.ui.components.pet.PetVoiceChat.onSingleTap(
                                                    context = context,
                                                    settings = settings,
                                                    onSay = sayMsg,
                                                    onNormalReact = { sim.onTap() },
                                                    onMenu = { sim.onLongPress() },
                                                    onOpenApp = openMainApp,
                                                    onOpenChat = openMainApp,
                                                    onFloatChat = openFloatChat,
                                                    onOpenSettings = onOpenSettings
                                                )
                                            } else if (count == 2) {
                                                if (tuning.haptics) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                ai.antigem.ui.components.pet.PetVoiceChat.onDoubleTap(
                                                    context = context,
                                                    settings = settings,
                                                    onSay = sayMsg,
                                                    onMenu = { sim.onLongPress() },
                                                    onReact = { sim.onDoubleTap() },
                                                    onOpenApp = openMainApp,
                                                    onOpenChat = openMainApp,
                                                    onFloatChat = openFloatChat,
                                                    onOpenSettings = onOpenSettings
                                                )
                                            }
                                        }
                                    }
                                },
                                onLongPress = {
                                    tapJob?.cancel()
                                    tapCount = 0
                                    if (tuning.haptics) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    ai.antigem.ui.components.pet.PetVoiceChat.onLongPress(
                                        context = context,
                                        settings = settings,
                                        onSay = sayMsg,
                                        onMenu = { sim.onLongPress() },
                                        onReact = { sim.onTap() },
                                        onOpenApp = openMainApp,
                                        onOpenChat = openMainApp,
                                        onFloatChat = openFloatChat,
                                        onOpenSettings = onOpenSettings
                                    )
                                }
                            )
                        }
                        .pointerInput(sim) {
                            val tracker = VelocityTracker()
                            detectDragGestures(
                                onDragStart = { _ ->
                                    tracker.resetTracking()
                                    sim.onDragStart()
                                },
                                onDragEnd = {
                                    val v = tracker.calculateVelocity()
                                    sim.onDragEnd(v.x, v.y)
                                },
                                onDragCancel = { sim.onDragEnd(0f, 0f) },
                                onDrag = { change, amount ->
                                    change.consume()
                                    sim.onDrag(amount.x, amount.y)
                                    tracker.addPosition(change.uptimeMillis, Offset(sim.x, sim.y))
                                }
                            )
                        }
                )
            }
            val voiceBubble by ai.antigem.ui.components.pet.PetVoiceChat.bubbleText.collectAsState()
            val callLine = when {
                geminiState.phase == ai.antigem.ui.components.pet.PetGeminiLive.Phase.FAILED ->
                    geminiState.error?.ifBlank { "Gemini Live failed" } ?: "Gemini Live failed"
                geminiState.inCall && callCaptionsOn && geminiState.captionText.isNotBlank() -> {
                    val who = if (geminiState.captionRole == ai.antigem.ui.components.pet.PetGeminiLive.Role.USER) "Tittu" else "Reet"
                    "$who: ${geminiState.captionText.take(140)}"
                }
                geminiState.phase == ai.antigem.ui.components.pet.PetGeminiLive.Phase.CONNECTING -> "Connecting Gemini Live…"
                callState.phase == ai.antigem.data.voice.AgyVoiceCall.Phase.FAILED ->
                    callState.error?.ifBlank { "Call failed" } ?: "Call failed"
                callState.inCall && callCaptionsOn ->
                    callState.lines.lastOrNull { it.text.isNotBlank() }?.let { ln ->
                        val who = if (ln.role == ai.antigem.data.voice.AgyVoiceCall.Role.USER) "Tittu" else "Reet"
                        "$who: ${ln.text.take(140)}"
                    }.orEmpty()
                else -> ""
            }
            val activeText = when {
                callLine.isNotEmpty() -> callLine
                voiceBubble.isNotEmpty() -> voiceBubble
                else -> sim.speechText
            }
            val showBubble = callLine.isNotEmpty() || voiceBubble.isNotEmpty() || sim.speechVisible
            AnimatedVisibility(
                visible = showBubble,
                modifier = Modifier.layoutId(ID_BUBBLE),
                enter = fadeIn() + scaleIn(initialScale = 0.6f, transformOrigin = TransformOrigin(0.5f, 1f)),
                exit = fadeOut() + scaleOut(targetScale = 0.8f, transformOrigin = TransformOrigin(0.5f, 1f))
            ) {
                MascotSpeechBubble(activeText)
            }
            AnimatedVisibility(
                visible = sim.menuOpen,
                modifier = Modifier.layoutId(ID_MENU),
                enter = fadeIn() + scaleIn(initialScale = 0.7f, transformOrigin = TransformOrigin(0.5f, 1f)),
                exit = fadeOut() + scaleOut(targetScale = 0.8f, transformOrigin = TransformOrigin(0.5f, 1f))
            ) {
                val liveSharing by ai.antigem.ui.components.pet.PetLiveScreenShare.isSharing.collectAsState()
                val audioChip = ai.antigem.ui.components.pet.PetVoiceChat.callAudioChip(callState.audioOutput)
                PetMenu(
                    labels = menuLabels,
                    onDance = sim::dance,
                    onSpecial = sim::special,
                    onTreat = sim::treat,
                    onNap = sim::nap,
                    onSettings = {
                        sim.menuOpen = false
                        onOpenSettings()
                    },
                    onHide = sim::hide,
                    onOpenChat = {
                        sim.menuOpen = false
                        runCatching {
                            context.startActivity(
                                android.content.Intent(context, ai.antigem.MainActivity::class.java).apply {
                                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                }
                            )
                        }
                    },
                    onFloat = {
                        sim.menuOpen = false
                        runCatching {
                            context.startActivity(
                                android.content.Intent(context, ai.antigem.ui.bubble.FloatingChatActivity::class.java).apply {
                                    addFlags(
                                        android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                                            android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                            android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                            android.content.Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                                    )
                                }
                            )
                        }
                    },
                    onTalk = {
                        sim.menuOpen = false
                        runCatching { ai.antigem.data.jarvis.JarvisLauncher.launch(context) }
                    },
                    onVoiceChat = {
                        sim.menuOpen = false
                        ai.antigem.ui.components.pet.PetVoiceChat.toggleListen(settings, onOpenSettings)
                    },
                    onTypeChat = {
                        sim.menuOpen = false
                        ai.antigem.ui.components.pet.PetVoiceChat.openTextInput()
                    },
                    onLiveCall = if (anyCallActive) null else ({
                        sim.menuOpen = false
                        ai.antigem.ui.components.pet.PetVoiceChat.startLiveCall(context, onOpenSettings)
                    }),
                    screenShareOn = liveSharing,
                    onToggleScreenShare = {
                        sim.menuOpen = false
                        if (liveSharing) {
                            ai.antigem.ui.components.pet.PetLiveScreenShare.stop()
                            sim.say("Live screen share off", 1.8f, force = true)
                        } else {
                            val ok = ai.antigem.ui.components.pet.PetLiveScreenShare.start(context, settings)
                            sim.say(if (ok) "Live screen share ON" else "Enable Accessibility first", 2.2f, force = true)
                        }
                    },
                    onAudit = {
                        sim.menuOpen = false
                        ai.antigem.ui.components.pet.PetChatAuditor.auditAll(
                            context,
                            ai.antigem.ui.components.pet.PetVoiceChat.currentVm(),
                            settings
                        )
                        sim.say("Auditing chats…", 1.8f, force = true)
                    },
                    callActive = anyCallActive,
                    callMuted = anyCallMuted,
                    callSpeakerEmoji = if (geminiState.inCall) ai.antigem.ui.components.pet.PetGeminiLive.audioChip().first else audioChip.first,
                    callSpeakerLabel = if (geminiState.inCall) ai.antigem.ui.components.pet.PetGeminiLive.audioChip().second else audioChip.second,
                    callCaptionsOn = callCaptionsOn,
                    onToggleCallMute = {
                        val muted = ai.antigem.ui.components.pet.PetVoiceChat.toggleAnyCallMute()
                        sim.say(if (muted) "Mic muted" else "Mic ON", 1.5f, force = true)
                    },
                    onCycleCallAudio = {
                        ai.antigem.ui.components.pet.PetVoiceChat.cycleCallAudioOutput()?.let { (_, label) ->
                            sim.say("Audio: $label", 1.5f, force = true)
                        }
                    },
                    onToggleCallCaptions = {
                        val on = ai.antigem.ui.components.pet.PetVoiceChat.toggleCallCaptions()
                        sim.say(if (on) "Captions ON" else "Captions OFF", 1.5f, force = true)
                    },
                    onEndCall = {
                        sim.menuOpen = false
                        ai.antigem.ui.components.pet.PetVoiceChat.endAnyCall()
                        sim.say("Call ended", 1.5f, force = true)
                    },
                    autopilotOn = autopilotOn,
                    onToggleAutopilot = {
                        sim.menuOpen = false
                        val (on, _) = ai.antigem.ui.components.pet.PetAppControl.toggleAutopilotAll()
                        sim.say(if (on) "⚡ Autopilot ON" else "Autopilot OFF", 2.0f, force = true)
                    },
                    onScanQr = {
                        sim.menuOpen = false
                        val r = ai.antigem.data.andee.hardware.ScanResultStore.launch(context)
                        if (!r.optBoolean("ok")) sim.say(r.optString("error", "Camera permission needed"), 2.2f, force = true)
                    },
                    flowRecording = ai.antigem.data.andee.automation.FlowEngine.isRecording,
                    onToggleFlow = {
                        sim.menuOpen = false
                        if (ai.antigem.data.andee.automation.FlowEngine.isRecording) {
                            val r = ai.antigem.data.andee.automation.FlowEngine.stopRecording(context, save = true)
                            sim.say("Flow saved (${r.optInt("step_count")} steps)", 2.2f, force = true)
                        } else {
                            ai.antigem.data.andee.automation.FlowEngine.startRecording("flow_${System.currentTimeMillis() % 1000}")
                            sim.say("Flow recording ON", 2.0f, force = true)
                        }
                    },
                    meetingRecording = ai.antigem.data.andee.voice.MeetingRecorder.isRecording,
                    onToggleMeeting = {
                        sim.menuOpen = false
                        if (ai.antigem.data.andee.voice.MeetingRecorder.isRecording) {
                            val r = ai.antigem.data.andee.voice.MeetingRecorder.stop(context)
                            val sec = r.optJSONObject("meeting")?.optLong("duration_sec") ?: 0L
                            sim.say("Meeting saved (${sec}s)", 2.2f, force = true)
                        } else {
                            val r = ai.antigem.data.andee.voice.MeetingRecorder.start(context)
                            sim.say(if (r.optBoolean("ok")) "Meeting recording ON" else r.optString("error", "Mic permission needed"), 2.2f, force = true)
                        }
                    }
                )
            }
        }
    ) { measurables, constraints ->
        val bw = constraints.maxWidth.toFloat()
        val bh = constraints.maxHeight.toFloat()
        if (bw != sim.boundsW || bh != sim.boundsH) {
            sim.boundsW = bw
            sim.boundsH = bh
            sim.poke() // e.g. keyboard opened: wake so it gets pushed back inside the new bounds
        }
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val body = measurables.first { it.layoutId == ID_BODY }.measure(loose)
        val bubble = measurables.firstOrNull { it.layoutId == ID_BUBBLE }
            ?.measure(loose.copy(maxWidth = min(loose.maxWidth, 240.dp.roundToPx())))
        val menu = measurables.firstOrNull { it.layoutId == ID_MENU }?.measure(loose)
        val pad = 6.dp.roundToPx()
        layout(constraints.maxWidth, constraints.maxHeight) {
            sim.frame // re-place (no re-measure) on every simulated frame
            if (sim.x < 0f) return@layout // position not chosen yet (first frame)
            body.place((sim.x - body.width / 2f).roundToInt(), (sim.y - body.height / 2f).roundToInt())
            if (bubble != null) bubble.place(anchorAboveHead(sim, bubble.width, bubble.height, constraints.maxWidth, pad))
            if (menu != null) menu.place(anchorAboveHead(sim, menu.width, menu.height, constraints.maxWidth, pad))
        }
    }
    val inputOpen by ai.antigem.ui.components.pet.PetVoiceChat.inputOpen.collectAsState()
    if (inputOpen) {
        Box(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 12.dp, vertical = 20.dp),
            contentAlignment = Alignment.BottomCenter
        ) {
            ai.antigem.ui.components.pet.PetQuickReplyBar(settings = settings)
        }
    }
}

/** Centers a popup above the pet's head, kept on screen; drops below it when there is no room above. */
internal fun anchorAboveHead(s: PetSim, w: Int, h: Int, boundsW: Int, pad: Int): IntOffset {
    val px = (s.x - w / 2f).roundToInt().coerceIn(pad, max(pad, boundsW - w - pad))
    var py = (s.y - s.r * 1.8f - h).roundToInt()
    if (py < pad) py = (s.y + s.r * 1.45f).roundToInt()
    return IntOffset(px, py)
}

/** Lets Settings make a preview pet do things ("Try it" buttons). */
class PetPreviewController {
    internal var sim: PetSim? = null
    fun sayName() { sim?.sayName() }
    fun tap() { sim?.let { it.onPress(); it.onTap() } }
    fun wave() { sim?.waveHello() }
    fun special() { sim?.special() }
    fun treat() { sim?.treat() }
    fun dance() { sim?.dance() }
    fun spin() { sim?.onDoubleTap() }
    fun nap() { sim?.nap() }
    fun dizzy() { sim?.dizzy() }
    fun angry() { sim?.angry() }
    fun celebrate() { sim?.celebrate() }
    /** Acts as if the agent were working (true) or stops and celebrates (false). */
    fun toggleThinking(): Boolean = sim?.toggleThinking() ?: false
    /** Picture pets: shows a state, reaction or animation by name for [ms]; false when this pet has none. */
    fun play(what: String, ms: Long = 5000L): Boolean = sim?.let { it.art?.onRemote(it, what, ms) } ?: false
    /** Picture pets: a tap on one half ([side] -1 left, 1 right). */
    fun tapSide(side: Int) { sim?.let { it.onPress(side); it.onTap() } }
}

@Composable
fun rememberPetPreviewController(): PetPreviewController = remember { PetPreviewController() }

/**
 * A pet in place (intro dialog and Settings): same drawing and behaviour, drawn [zoom]× bigger, stays put, with its
 * own speech bubble. Tap: says its name (then the usual tap reactions), double-tap: spin, long-press: its signature
 * move. [interactive] false: just plays (for color swatches inside a clickable).
 */
@Composable
fun PetPreview(
    kind: PetKind,
    look: PetLook = PetLook(),
    modifier: Modifier = Modifier,
    zoom: Float = 1f,
    controller: PetPreviewController? = null,
    interactive: Boolean = true,
    showBubble: Boolean = true,
    haptics: Boolean = true,
    /** A picture pet (with [kind] [PetKind.PACK]). */
    packId: String? = null,
    packLook: PackLook = PackLook(),
    workAnim: Int = 1,
    /** false: holds its current pose, no frames at all (a gallery card scrolled out of view). */
    live: Boolean = true,
    /** Waits this long before it starts moving (a page sliding in stays smooth). */
    startDelayMs: Long = 0L,
    previewSettings: ai.antigem.ui.components.pet.PetSettings? = null,
    /** Settings owns the pack version and drives trials only from its local controller. */
    localOnly: Boolean = false,
    /** A bounded Settings stage fits the largest choice once, keeping smaller sizes proportional. */
    stageMaxZoom: Float? = null,
    stageMaxLook: Float = packLook.size
) {
    val density = LocalDensity.current.density
    val sim = remember(density) {
        // A huge virtual area with the pet in the middle: it never hits an edge, and no greeting on the first frame.
        PetSim(density).apply {
            boundsW = 100_000f
            boundsH = 100_000f
            x = 50_000f
            y = 50_000f
            greet = false
            tuning = PetTuning(restAfterS = 4f, sleepAfterS = 45f, wander = false, haptics = haptics)
        }
    }
    val packsVersion = if (packId != null && !localOnly) PetPacks.version.collectAsState().value else 0
    val art: PetArt = remember(kind, look.palette, look.option(kind), density, packId, packLook, workAnim, packsVersion) {
        if (packId != null) createPackArt(packId, packLook, workAnim, density) ?: createPetArt(PetKind.GEMMY, PetLook(), density)
        else createPetArt(kind, look, density)
    }
    val lines = remember(kind, look, packId, packLook.nickname, packsVersion) {
        if (packId != null) packLines(packId, packLook.nickname.trim().ifEmpty { PetPacks.info(packId)?.name ?: kind.displayName })
        else PetLines(kind, look.name(kind), axe = look.option(kind) == 0)
    }
    val haptic = LocalHapticFeedback.current
    val lastNameAt = remember { longArrayOf(0L) }
    SideEffect {
        sim.art = art
        sim.lines = lines
        sim.hapticLight = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
        previewSettings?.let { sim.tuning = it.tuning() }
        controller?.sim = sim
    }
    LaunchedEffect(art) { sim.poke() }
    if (localOnly) DisposableEffect(sim) {
        onDispose { sim.art = null }
    }
    val started = remember { booleanArrayOf(false) }
    LaunchedEffect(sim, live, localOnly) {
        if (!live) return@LaunchedEffect
        // only the first start waits; scrolled back into view it moves again at once
        if (!started[0] && startDelayMs > 0L) kotlinx.coroutines.delay(startDelayMs)
        started[0] = true
        if (localOnly) petLoop(sim) else runPetLoop(sim)
    }

    val frame = if (localOnly && art is SpritePetArt) {
        remember(art.pack.index, density, stageMaxLook) { art.previewBounds(stageMaxLook) }
    } else null
    val stage = frame != null && stageMaxZoom != null
    Box(modifier, contentAlignment = Alignment.TopCenter) {
        // Taller than wide: antennas, ears and the ground shadow reach well past the 48dp body.
        Canvas(
            (if (stage) Modifier.fillMaxSize() else Modifier.size(width = 72.dp * zoom, height = 96.dp * zoom))
                .then(
                    if (!interactive) Modifier else Modifier.pointerInput(sim) {
                        detectTapGestures(
                            onPress = { at ->
                                sim.onPress(if (at.x < size.width / 2f) -1 else 1)
                                tryAwaitRelease()
                            },
                            onTap = {
                                val now = System.currentTimeMillis()
                                if (now - lastNameAt[0] > 5000L) {
                                    lastNameAt[0] = now
                                    sim.sayName()
                                } else {
                                    sim.onTap()
                                }
                            },
                            onDoubleTap = { sim.onDoubleTap() },
                            onLongPress = { if (sim.trick != Trick.SPECIAL) sim.special() }
                        )
                    }
                )
        ) {
            sim.frame // redraw on every simulated frame
            if (frame == null) scale(zoom, pivot = center) { drawPet(sim, art) }
            else {
                if (!frame.width.isFinite() || !frame.height.isFinite()) return@Canvas
                val limit = stageMaxZoom ?: zoom
                val fit = minOf(1f, size.width / (frame.width * limit), size.height / (frame.height * limit))
                val drawZoom = zoom * fit
                // Picture packs grow upward from their feet, not equally around the canvas center.
                translate(top = -frame.center.y * drawZoom) {
                    scale(drawZoom, pivot = center) { drawPet(sim, art) }
                }
            }
        }
        if (showBubble) {
            AnimatedVisibility(
                visible = sim.speechVisible,
                modifier = Modifier
                    .zIndex(1f)
                    .wrapContentSize(unbounded = !localOnly)
                    .offset(y = if (stage) 0.dp else (-6).dp),
                enter = fadeIn() + scaleIn(initialScale = 0.6f, transformOrigin = TransformOrigin(0.5f, 1f)),
                exit = fadeOut() + scaleOut(targetScale = 0.8f, transformOrigin = TransformOrigin(0.5f, 1f))
            ) {
                Box(Modifier.widthIn(max = 200.dp)) { MascotSpeechBubble(sim.speechText, small = zoom < 1.2f) }
            }
        }
    }
}

/** Gemmy in place, as before (the one-time "Meet Gemmy" dialog). */
@Composable
fun GemmyPreview(
    modifier: Modifier = Modifier,
    zoom: Float = 1f
) {
    PetPreview(PetKind.GEMMY, modifier = modifier, zoom = zoom, showBubble = false)
}

@Composable
internal fun MascotSpeechBubble(text: String, small: Boolean = false) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier
            .shadow(6.dp, shape)
            .background(Color.White, shape)
            .border(1.5.dp, MascotInk, shape)
            .padding(horizontal = if (small) 9.dp else 11.dp, vertical = if (small) 4.dp else 6.dp)
    ) {
        Text(
            text = text,
            color = MascotText,
            fontSize = if (small) 11.5.sp else 13.sp,
            lineHeight = if (small) 15.sp else 17.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
    }
}

/** The long-press menu: shows all internal pet options in compact rows (scrollable if needed). */
@Composable
internal fun PetMenu(
    labels: PetMenuLabels,
    onDance: () -> Unit,
    onSpecial: () -> Unit,
    onTreat: () -> Unit,
    onNap: () -> Unit,
    onSettings: () -> Unit,
    onHide: () -> Unit,
    /** Over other apps & in-app: open active chat, floating window, talk to Jarvis, voice chat, audit. */
    onOpenChat: (() -> Unit)? = null,
    onFloat: (() -> Unit)? = null,
    onTalk: (() -> Unit)? = null,
    onVoiceChat: (() -> Unit)? = null,
    onTypeChat: (() -> Unit)? = null,
    onLiveCall: (() -> Unit)? = null,
    screenShareOn: Boolean = false,
    onToggleScreenShare: (() -> Unit)? = null,
    onAudit: (() -> Unit)? = null,
    autopilotOn: Boolean = false,
    onToggleAutopilot: (() -> Unit)? = null,
    callActive: Boolean = false,
    callMuted: Boolean = false,
    callSpeakerEmoji: String = "🔊",
    callSpeakerLabel: String = "Speaker",
    callCaptionsOn: Boolean = true,
    onToggleCallMute: (() -> Unit)? = null,
    onCycleCallAudio: (() -> Unit)? = null,
    onToggleCallCaptions: (() -> Unit)? = null,
    onEndCall: (() -> Unit)? = null,
    onScanQr: (() -> Unit)? = null,
    flowRecording: Boolean = false,
    onToggleFlow: (() -> Unit)? = null,
    meetingRecording: Boolean = false,
    onToggleMeeting: (() -> Unit)? = null
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .clip(shape)
            .background(Color.White, shape)
            .border(1.5.dp, MascotInk, shape)
            .heightIn(max = 380.dp)
            .verticalScroll(rememberScrollState())
            .padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        if (callActive) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                onToggleCallMute?.let {
                    MascotMenuChip(if (callMuted) "🔇" else "🎤", if (callMuted) "Unmute" else "Mute", it, widthDp = 56)
                }
                onCycleCallAudio?.let {
                    MascotMenuChip(callSpeakerEmoji, callSpeakerLabel, it, widthDp = 56)
                }
                onToggleCallCaptions?.let {
                    MascotMenuChip("💬", if (callCaptionsOn) "CC ON" else "CC OFF", it, widthDp = 56)
                }
                onEndCall?.let {
                    MascotMenuChip("📵", "End", it, widthDp = 56)
                }
            }
        }
        if (onLiveCall != null || onVoiceChat != null || onTypeChat != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                onLiveCall?.let { MascotMenuChip("📞", "Call", it) }
                onVoiceChat?.let { MascotMenuChip("🎙️", "Voice", it) }
                onTypeChat?.let { MascotMenuChip("⌨️", "Ask", it) }
            }
        }
        if (onOpenChat != null || onFloat != null || onToggleScreenShare != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                onOpenChat?.let { MascotMenuChip("💬", L.attention.pet.openChat, it) }
                onFloat?.let { MascotMenuChip("🪟", L.attention.pet.float, it) }
                onToggleScreenShare?.let {
                    MascotMenuChip(if (screenShareOn) "🔴" else "🖥️", if (screenShareOn) "Stop" else "Live", it)
                }
            }
        }
        if (onTalk != null || onAudit != null || onToggleAutopilot != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                onTalk?.let { MascotMenuChip("🤖", L.attention.pet.talk, it) }
                onAudit?.let { MascotMenuChip("📋", "Audit", it) }
                onToggleAutopilot?.let {
                    MascotMenuChip(
                        if (autopilotOn) "⚡" else "🚀",
                        if (autopilotOn) "Auto ON" else "Autopilot",
                        it,
                        highlighted = autopilotOn
                    )
                }
            }
        }
        if (onScanQr != null || onToggleFlow != null || onToggleMeeting != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                onScanQr?.let { MascotMenuChip("📷", "Scan", it) }
                onToggleFlow?.let { MascotMenuChip(if (flowRecording) "⏹️" else "⏺️", if (flowRecording) "Stop Flow" else "Flow", it) }
                onToggleMeeting?.let { MascotMenuChip(if (meetingRecording) "⏹️" else "🎙️", if (meetingRecording) "Stop Meet" else "Meet", it) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            MascotMenuChip("💃", L.components.floatingMascot.dance, onDance)
            MascotMenuChip(labels.specialEmoji, labels.specialLabel, onSpecial)
            MascotMenuChip(labels.treatEmoji, L.pets.common.treat, onTreat)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            MascotMenuChip("😴", L.components.floatingMascot.nap, onNap)
            MascotMenuChip("⚙️", L.common.settings, onSettings)
            MascotMenuChip("👋", L.common.hide, onHide)
        }
    }
}

@Composable
private fun MascotMenuChip(
    emoji: String,
    label: String,
    onClick: () -> Unit,
    widthDp: Int = 74,
    highlighted: Boolean = false
) {
    Column(
        modifier = Modifier
            .size(width = widthDp.dp, height = 46.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (highlighted) Color(0xFFE0F7FA) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(emoji, fontSize = 15.sp, lineHeight = 17.sp)
        Text(
            label,
            color = if (highlighted) Color(0xFF006064) else MascotText,
            fontSize = 11.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}
