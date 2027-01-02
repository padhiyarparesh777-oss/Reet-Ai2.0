package ai.antigem.ui.components.pet

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.content.ContextCompat
import ai.antigem.data.agent.ChatCompletionMonitor
import ai.antigem.data.agent.ChatSessionStore
import ai.antigem.data.agent.claude.ClaudeBridgeClient
import ai.antigem.data.agent.claude.ClaudeChatBackend
import ai.antigem.data.agent.codex.CodexChatBackend
import ai.antigem.data.agent.codex.androidCodexBackend
import ai.antigem.data.agent.codex.androidCodexBridgeClient
import ai.antigem.data.agent.dsh.DshBridgeClient
import ai.antigem.data.agent.dsh.DshChatBackend
import ai.antigem.data.agent.opencode.OpenCodeBridgeClient
import ai.antigem.data.agent.opencode.OpenCodeChatBackend
import ai.antigem.data.andee.AndeeHub
import ai.antigem.data.andee.automation.NotifyRules
import ai.antigem.data.andee.hardware.ScanResultStore
import ai.antigem.data.andee.voice.WakeWordEngine
import ai.antigem.data.audio.SpeechTranscriber
import ai.antigem.data.audio.speech.SpeechApi
import ai.antigem.data.audio.tinyasr.TinyAsrSpeechTranscriber
import ai.antigem.data.audio.speech.VoiceProfiles
import ai.antigem.data.audio.speech.VoiceProvider
import ai.antigem.data.automation.AndroidAutomation
import ai.antigem.data.daemon.IdeDaemonManager
import ai.antigem.data.jarvis.AndroidSpeechTranscriber
import ai.antigem.data.jarvis.JarvisController
import ai.antigem.data.jarvis.JarvisLauncher
import ai.antigem.data.jarvis.JarvisPreferences
import ai.antigem.data.jarvis.JarvisText
import ai.antigem.data.jarvis.JarvisVoice
import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.AgyAccounts
import ai.antigem.data.remote.AgyHubClient
import ai.antigem.data.remote.PromptExpansion
import ai.antigem.data.voice.AgyVoiceCall
import ai.antigem.data.voice.AgyVoicePreferences
import ai.antigem.data.voice.VoiceCallLaunchActivity
import ai.antigem.data.voice.VoiceCallLauncher
import ai.antigem.domain.chat.TrajectoryEngine
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.MessageRole
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Gives the floating pet:
 *  1) Free natural voice replies (Google Natural TTS MP3 stream with pitch/speed control on USAGE_MEDIA,
 *     with fixed Android TTS offline fallback so it never goes silent).
 *  2) Connected AI Agent chat (reuses active/Jarvis agent with short, fast, playful Hinglish replies).
 *  3) Live screen control via Accessibility Service (instant voice commands for tap/scroll/back/home/open app
 *     + AI-guided screen reading & actions over any app).
 *  4) One-tap launcher for the app's built-in Live Voice Call (AgyVoiceCall).
 */
object PetVoiceChat {
    private const val TAG = "PetVoiceChat"
    private const val PREFS_NAME = "pet_voice_chat"
    private const val KEY_CHAT_ID = "chat_id"
    private const val KEY_CHAT_AGENT = "chat_agent"
    private const val KEY_CUSTOM_TTS_KEY = "custom_tts_api_key"
    private const val KEY_CUSTOM_AI_KEY = "custom_ai_api_key"
    private const val KEY_GEMINI_LIVE_KEY = "gemini_live_api_key"
    private const val REPLY_TIMEOUT_MS = 40_000L
    private const val TTS_CHUNK_CHARS = 165
    private const val REPORT_HIDE_MS = 12_000L
    private const val MAX_CUSTOM_HISTORY = 16
    private const val AUTO_SWITCH_COOLDOWN_MS = 90_000L

    const val VOICE_READ_ALOUD = "read_aloud"
    const val VOICE_HINDI = "hi"
    const val VOICE_EN_IN = "en-IN"
    const val VOICE_CUSTOM_OPENAI = "openai_custom"
    const val VOICE_JARVIS = "jarvis"
    const val VOICE_DEVICE = "device"

    const val AI_AUTO = "auto"
    const val AI_AGY = "agy"
    const val AI_CLAUDE = "claude"
    const val AI_OPENCODE = "opencode"
    const val AI_CODEX = "codex"
    const val AI_DSH = "dsh"
    const val AI_CUSTOM_OPENAI = "openai_custom"

    enum class Phase { IDLE, LISTENING, THINKING, SPEAKING }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var app: Context? = null
    private var prefs: SharedPreferences? = null
    private var vmRef: ChatViewModel? = null

    private val _phase = MutableStateFlow(Phase.IDLE)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    private val _bubbleText = MutableStateFlow("")
    val bubbleText: StateFlow<String> = _bubbleText.asStateFlow()

    private val _inputOpen = MutableStateFlow(false)
    val inputOpen: StateFlow<Boolean> = _inputOpen.asStateFlow()

    private val _needsMic = MutableStateFlow(false)
    val needsMic: StateFlow<Boolean> = _needsMic.asStateFlow()

    /** Latest main chat that finished a task (chatId to display title), so typed replies can go straight back to it. */
    private val _lastDoneChat = MutableStateFlow<Pair<String, String>?>(null)
    val lastDoneChat: StateFlow<Pair<String, String>?> = _lastDoneChat.asStateFlow()

    /** Live captions visibility on the pet during an active Antigravity Voice Call (double-tap toggles). */
    private val _callCaptionsVisible = MutableStateFlow(true)
    val callCaptionsVisible: StateFlow<Boolean> = _callCaptionsVisible.asStateFlow()

    /** Set by dual wake words: "Hey Reet" -> false (female), "Hey Jarvis" -> true (male). */
    @Volatile private var wakeMaleMode = false
    private var completionsWatching = false
    private var liveCallWatching = false
    private var andeeBound = false
    private var jarvisBridging = false
    private var quotaWatchJob: Job? = null
    private val triedExhaustedEmails = mutableSetOf<String>()
    private var notifiedAllExhausted = false
    private var lastAutoSwitchAtMs = 0L
    private var lastHandledCallLineKey = -1L

    private var transcriber: SpeechTranscriber? = null
    private var activeJob: Job? = null
    private var bubbleClearJob: Job? = null
    @Volatile private var sentAppToolPromptChatId: String? = null

    // Free natural TTS HTTP client + active MediaPlayer (guaranteed USAGE_MEDIA loudness!)
    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
    @Volatile private var activePlayer: MediaPlayer? = null
    private var tempAudioFile: File? = null
    private var tts: TextToSpeech? = null
    private var ttsReady: CompletableDeferred<Boolean>? = null
    private val ttsWaiters = HashMap<String, CompletableDeferred<Unit>>()
    private var focusRequest: AudioFocusRequest? = null

    // Dedicated silent backends for the pet's own conversation (never hijacks visible chat screen)
    private val hub by lazy { AgyHubClient() }
    private var claude: ClaudeChatBackend? = null
    private var openCode: OpenCodeChatBackend? = null
    private var codex: CodexChatBackend? = null
    private var dsh: DshChatBackend? = null
    private val customHistory = mutableListOf<Pair<String, String>>()

    fun currentVm(): ChatViewModel? = vmRef

    fun init(context: Context, vm: ChatViewModel? = null) {
        app = context.applicationContext
        if (prefs == null) {
            prefs = app!!.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
        if (vm != null) vmRef = vm
        if (!completionsWatching) {
            completionsWatching = true
            startCompletionWatcher(app!!)
            scope.launch {
                val raw = runCatching { AuthPreferences(app!!).petSettingsJson.first() }.getOrDefault("")
                val st = PetSettings.fromJson(raw)
                PetCheckInWorker.schedule(app!!, st.checkInHours)
                PetDailyLearnWorker.schedule(app!!, st.dailyLearnEnabled)
            }
        }
        if (!liveCallWatching) {
            liveCallWatching = true
            startLiveCallCommandWatcher(app!!)
            PetLiveScreenShare.observeLiveCall(app!!)
        }
        if (!andeeBound) {
            andeeBound = true
            NotifyRules.onUrgentMatch = { rule, entry ->
                scope.launch {
                    val msg = "Urgent (${rule.name}): ${entry.sender} — ${entry.text.take(80)}"
                    if (rule.speakAloud) {
                        val raw = runCatching { AuthPreferences(app!!).petSettingsJson.first() }.getOrDefault("")
                        replyAndSpeak(msg, PetSettings.fromJson(raw))
                    } else {
                        showBubble(msg, 8_000L)
                    }
                }
            }
            ScanResultStore.onScanned = { scanned ->
                scope.launch {
                    showBubble("Scanned: ${scanned.take(120)}", 10_000L)
                }
            }
            WakeWordEngine.onWakeDetected = {
                scope.launch {
                    val raw = runCatching { AuthPreferences(app!!).petSettingsJson.first() }.getOrDefault("")
                    toggleListen(PetSettings.fromJson(raw))
                }
            }
        }
        if (!jarvisBridging) {
            jarvisBridging = true
            startJarvisBridge(app!!)
        }
        if (vm != null) {
            startQuotaAutoSwitchWatcher(app!!, vm)
        }
    }

    /**
     * Ensures Jarvis has a valid enabled agent selected and never spawns a separate floating orb.
     * Returns the resolved AgentKind, or null if no non-LOCAL agent is enabled.
     */
    fun ensureJarvisAgent(context: Context): AgentKind? {
        JarvisPreferences.init(context.applicationContext)
        JarvisPreferences.floating.set(false)
        val vm = vmRef
        val enabled = vm?.enabledAgents?.value.orEmpty().filter { it != AgentKind.LOCAL }
        val current = JarvisPreferences.agentKind
        if (current != null && current != AgentKind.LOCAL && (enabled.isEmpty() || current in enabled)) {
            return current
        }
        val preferred = vm?.newChatAgent?.value?.takeIf { it != AgentKind.LOCAL && it in enabled }
            ?: enabled.firstOrNull()
        if (preferred != null) {
            JarvisPreferences.agent.set(preferred.name)
            JarvisPreferences.modelId.set("")
            Log.i(TAG, "Auto-selected Jarvis agent: ${preferred.name}")
        }
        return preferred
    }

    /** Sends a quick health-check prompt through the unified Pet→Jarvis pipeline. */
    fun testJarvis(context: Context, onResult: (String) -> Unit) {
        val ctx = context.applicationContext
        init(ctx)
        if (!JarvisController.isAttached) {
            onResult("Jarvis controller abhi attach nahi hua — app restart karke try karo.")
            return
        }
        val agent = ensureJarvisAgent(ctx)
        if (agent == null) {
            onResult("Pehle Settings → Agents mein koi ek agent (Antigravity/Claude/OpenCode/Codex/DSH) enable karo.")
            return
        }
        JarvisPreferences.floating.set(false)
        if (!JarvisPreferences.enabled.value) JarvisController.setEnabled(true)
        if (!JarvisPreferences.voiceAssistant.value) JarvisController.setVoiceAssistant(true)
        JarvisVoice.init(ctx)
        showBubble("Reet test kar rahi hoon (${agent.name})... ✨", 4500L)
        runCatching {
            JarvisController.submitText("Say hi to Tittu in one short sweet Hinglish sentence as Reet (a female AI assistant) confirming you are working inside the Pet.")
        }.onSuccess {
            onResult("Ping bhej diya ($agent) — bubble aur voice dekho!")
        }.onFailure { err ->
            onResult("Reet test fail: ${err.message ?: "unknown"}")
        }
    }

    /**
     * Bridges JarvisController's full state directly into the Pet so there is NO separate Jarvis orbit:
     * the Pet animates, shows live transcript, tool steps, replies, and warnings/errors itself.
     */
    private fun startJarvisBridge(ctx: Context) {
        scope.launch {
            JarvisController.phase.collect { jp ->
                if (!JarvisPreferences.enabled.value) return@collect
                if (activeJob?.isActive == true) return@collect
                val mapped = when (jp) {
                    JarvisController.Phase.LISTENING -> Phase.LISTENING
                    JarvisController.Phase.THINKING -> Phase.THINKING
                    JarvisController.Phase.SPEAKING -> Phase.SPEAKING
                    JarvisController.Phase.IDLE, JarvisController.Phase.OFF -> Phase.IDLE
                }
                if (_phase.value != mapped) _phase.value = mapped
                if (jp == JarvisController.Phase.LISTENING && _bubbleText.value.isBlank()) {
                    showBubble("Reet sun rahi hoon... 🎧")
                }
            }
        }
        scope.launch {
            JarvisController.heard.collect { text ->
                if (JarvisPreferences.enabled.value &&
                    JarvisController.phase.value == JarvisController.Phase.LISTENING &&
                    text.isNotBlank()
                ) {
                    _bubbleText.value = "🎧 $text"
                }
            }
        }
        scope.launch {
            JarvisController.steps.collect { steps ->
                val last = steps.lastOrNull() ?: return@collect
                if (JarvisPreferences.enabled.value &&
                    JarvisController.phase.value == JarvisController.Phase.THINKING &&
                    activeJob?.isActive != true
                ) {
                    showBubble("⚙️ ${last.text}")
                }
            }
        }
        scope.launch {
            JarvisController.said.collect { text ->
                val clean = text.trim()
                if (clean.isNotEmpty() && JarvisPreferences.enabled.value) {
                    showBubble(clean.take(220), 6500L)
                }
            }
        }
        scope.launch {
            JarvisController.notice.collect { notice ->
                if (notice != null && JarvisPreferences.enabled.value) {
                    showBubble("⚠️ ${notice.text}", 7000L)
                }
            }
        }
    }

    /** Resets exhausted-account tracking so auto-switching can cycle through saved accounts again. */
    fun resetQuotaSwitchCycle() {
        triedExhaustedEmails.clear()
        notifiedAllExhausted = false
        lastAutoSwitchAtMs = 0L
    }

    /**
     * Watches Antigravity model quota and safely switches to another saved account when quota hits the user's
     * threshold (never interrupts an active reply, cools down 90s between switches, and stops if all are exhausted).
     */
    private fun startQuotaAutoSwitchWatcher(ctx: Context, vm: ChatViewModel) {
        quotaWatchJob?.cancel()
        quotaWatchJob = scope.launch {
            combine(
                vm.agyBackend.quotas,
                vm.agyBackend.selectedModelId,
                AgyAccounts.state
            ) { quotas, modelId, accState -> Triple(quotas, modelId, accState) }
                .collect { (quotas, modelId, accState) ->
                    val raw = runCatching { AuthPreferences(ctx).petSettingsJson.first() }.getOrDefault("")
                    val settings = PetSettings.fromJson(raw)
                    if (!settings.autoSwitchAccountOnQuota) return@collect

                    val q = quotas.firstOrNull { it.modelId == modelId } ?: return@collect
                    val rem = q.pillRemaining ?: q.remainingFraction ?: return@collect
                    val remPct = (rem * 100f).coerceIn(0f, 100f)

                    val st = accState ?: run {
                        AgyAccounts.refresh()
                        return@collect
                    }
                    val currentEmail = st.current.email.trim()
                    if (!st.current.signedIn || currentEmail.isEmpty()) return@collect

                    // Quota recovered (e.g. window reset) — allow this account to be used again.
                    if (remPct > settings.autoSwitchThresholdPct + 10f) {
                        triedExhaustedEmails.remove(currentEmail.lowercase(Locale.ROOT))
                        notifiedAllExhausted = false
                        return@collect
                    }

                    if (remPct > settings.autoSwitchThresholdPct) return@collect
                    if (AgyAccounts.busy.value || AgyAccounts.replyRunning()) return@collect
                    val now = System.currentTimeMillis()
                    if (now - lastAutoSwitchAtMs < AUTO_SWITCH_COOLDOWN_MS) return@collect
                    if (st.accounts.size < 2) return@collect

                    triedExhaustedEmails.add(currentEmail.lowercase(Locale.ROOT))
                    val eligible = st.accounts.filter {
                        val em = it.email.trim().lowercase(Locale.ROOT)
                        em.isNotEmpty() && em != currentEmail.lowercase(Locale.ROOT) && em !in triedExhaustedEmails
                    }
                    if (eligible.isEmpty()) {
                        if (!notifiedAllExhausted) {
                            notifiedAllExhausted = true
                            val msg = "Saare saved accounts ka quota kam ho gaya hai Tittu!"
                            showExternalMessage(msg, speakIt = settings.voiceEnabled && !isAnyCallActive(), settings = settings)
                        }
                        return@collect
                    }

                    val preferred = eligible.firstOrNull {
                        it.email.equals(settings.petAgyAccount, ignoreCase = true) ||
                            it.email.equals(settings.defaultAgyAccount, ignoreCase = true)
                    }
                    val next = preferred ?: eligible.minByOrNull { it.usedAt } ?: return@collect

                    lastAutoSwitchAtMs = now
                    notifiedAllExhausted = false
                    AgyAccounts.switchTo(next.email, saveCurrent = true) { err ->
                        if (err == null) {
                            resetPetChat()
                            val msg = "Quota ${remPct.toInt()}% tha — ${next.email} pe auto-switch kar diya!"
                            showExternalMessage(msg, speakIt = settings.voiceEnabled && !isAnyCallActive(), settings = settings)
                        } else {
                            Log.w(TAG, "Auto account switch failed: ${err.message}")
                            showBubble("Auto switch fail: ${err.message ?: "unknown"}", 4000L)
                        }
                    }
                }
        }
    }

    /** Shows a report/message on the pet bubble, optionally speaks it aloud, then auto-hides after [bubbleMs] (12s). */
    fun showExternalMessage(msg: String, speakIt: Boolean, settings: PetSettings, bubbleMs: Long = REPORT_HIDE_MS) {
        scope.launch {
            if (speakIt) {
                _phase.value = Phase.SPEAKING
                showBubble(msg)
                try {
                    speak(msg, settings.copy(voiceEnabled = true), setPhase = false)
                } finally {
                    _phase.value = Phase.IDLE
                    showBubble(msg, bubbleMs)
                }
            } else {
                showBubble(msg, bubbleMs)
            }
        }
    }

    /** Watches completed user lines during an active Live Call (Gemini Live or Antigravity) so spoken commands control the phone live! */
    private fun startLiveCallCommandWatcher(ctx: Context) {
        scope.launch {
            AgyVoiceCall.state.collect { callState ->
                if (!callState.inCall) {
                    lastHandledCallLineKey = -1L
                    return@collect
                }
                val lastUser = callState.lines.lastOrNull {
                    it.role == AgyVoiceCall.Role.USER && !it.interim && it.text.isNotBlank()
                } ?: return@collect
                if (lastUser.key == lastHandledCallLineKey) return@collect
                lastHandledCallLineKey = lastUser.key

                val raw = runCatching { AuthPreferences(ctx).petSettingsJson.first() }.getOrDefault("")
                val settings = PetSettings.fromJson(raw)
                if (!settings.liveCallControl) return@collect

                val done = withContext(Dispatchers.IO) {
                    runCatching {
                        (if (AndroidAutomation.isServiceRunning()) tryQuickAccessibilityCommand(ctx, lastUser.text) else null)
                            ?: PetSystemActions.tryHandle(ctx, lastUser.text)
                            ?: PetVoiceRouter.tryHandle(ctx, lastUser.text)
                            ?: PetAppControl.tryHandle(ctx, lastUser.text, settings)
                    }.getOrNull()
                }
                if (done != null) {
                    showBubble("✓ $done", 2800L)
                }
            }
        }
        scope.launch {
            var lastGeminiSeq = 0L
            PetGeminiLive.state.collect { g ->
                if (!g.inCall) {
                    lastGeminiSeq = 0L
                    return@collect
                }
                if (g.lastCompletedUserSeq == 0L || g.lastCompletedUserSeq == lastGeminiSeq) return@collect
                lastGeminiSeq = g.lastCompletedUserSeq
                val text = g.lastCompletedUserText
                if (text.isBlank()) return@collect

                val raw = runCatching { AuthPreferences(ctx).petSettingsJson.first() }.getOrDefault("")
                val settings = PetSettings.fromJson(raw)
                if (!settings.liveCallControl || !AndroidAutomation.isServiceRunning()) return@collect

                val done = runCatching { tryQuickAccessibilityCommand(ctx, text) }.getOrNull()
                if (done != null) {
                    showBubble("✓ $done", 2800L)
                }
            }
        }
    }

    /** Called by dual wake words ("Hey Reet" female / "Hey Jarvis" male). */
    fun setWakePersona(isMale: Boolean) {
        wakeMaleMode = isMale
        showBubble(
            if (isMale) "Haan Tittu! Jarvis sun raha hai." else "Haan Tittu! Reet sun rahi hai.",
            2800L
        )
    }

    /** Toggles live captions ON/OFF inside the Pet and keeps AgyVoicePreferences in sync. */
    fun toggleCallCaptions(): Boolean {
        val next = !_callCaptionsVisible.value
        _callCaptionsVisible.value = next
        AgyVoicePreferences.setCaptions(next)
        return next
    }

    /** Returns (emoji, shortLabel) for the given Live Call audio output. */
    fun callAudioChip(output: AgyVoiceCall.AudioOutput?): Pair<String, String> = when (output) {
        AgyVoiceCall.AudioOutput.SPEAKER -> "🔊" to "Speaker"
        AgyVoiceCall.AudioOutput.BLUETOOTH -> "🎧" to "BT"
        AgyVoiceCall.AudioOutput.HEADPHONES -> "🎧" to "Phones"
        AgyVoiceCall.AudioOutput.EARPIECE -> "📱" to "Phone"
        null -> "🔊" to "Audio"
    }

    /** Cycles through available Live Call audio outputs (Speaker / Earpiece / Bluetooth / Headphones). */
    fun cycleCallAudioOutput(): Pair<String, String>? {
        if (PetGeminiLive.state.value.inCall) {
            PetGeminiLive.toggleSpeaker()
            return PetGeminiLive.audioChip()
        }
        val st = AgyVoiceCall.state.value
        if (!st.inCall || st.audioOutputs.isEmpty()) return null
        val curIdx = st.audioOutputs.indexOf(st.audioOutput)
        val next = st.audioOutputs[(curIdx + 1) % st.audioOutputs.size]
        return if (AgyVoiceCall.selectAudioOutput(next)) callAudioChip(next) else null
    }

    /** True when either Gemini Live or legacy Antigravity Live Call is active (including failure banner). */
    fun isAnyCallActive(): Boolean =
        PetGeminiLive.state.value.active || AgyVoiceCall.state.value.active

    fun toggleAnyCallMute(): Boolean {
        return if (PetGeminiLive.state.value.active) {
            PetGeminiLive.toggleMute()
        } else {
            AgyVoiceCall.toggleMute()
            AgyVoiceCall.state.value.muted
        }
    }

    fun endAnyCall() {
        if (PetGeminiLive.state.value.active) PetGeminiLive.end()
        if (AgyVoiceCall.state.value.active) AgyVoiceCall.end()
    }

    /** Unified gesture runner for single-tap, double-tap, triple-tap, and long-press. */
    fun runGestureAction(
        action: Int,
        context: Context,
        settings: PetSettings,
        onSay: (String) -> Unit,
        onMenu: () -> Unit,
        onReact: () -> Unit,
        onOpenApp: () -> Unit,
        onOpenChat: (() -> Unit)? = null,
        onFloatChat: (() -> Unit)? = null,
        onOpenSettings: (() -> Unit)? = null
    ) {
        when (action) {
            PetSettings.GESTURE_MENU -> onMenu()
            PetSettings.GESTURE_LIVE_CALL -> {
                val g = PetGeminiLive.state.value
                val st = AgyVoiceCall.state.value
                if (g.active) {
                    if (g.phase == PetGeminiLive.Phase.LIVE) {
                        val muted = PetGeminiLive.toggleMute()
                        onSay(if (muted) "Mic muted" else "Mic ON")
                    } else if (g.phase == PetGeminiLive.Phase.FAILED) {
                        PetGeminiLive.clearError()
                        onSay("Connecting Gemini Live…")
                        startLiveCall(context, onOpenSettings)
                    } else {
                        onSay("Connecting Gemini Live…")
                    }
                } else if (st.active) {
                    if (st.phase == AgyVoiceCall.Phase.LIVE) {
                        AgyVoiceCall.toggleMute()
                        onSay(if (!st.muted) "Mic muted" else "Mic ON")
                    } else {
                        onSay(if (st.phase == AgyVoiceCall.Phase.FAILED) "Double-tap to close" else "Calling…")
                    }
                } else {
                    onSay(if (settings.petLiveProvider == PetSettings.LIVE_GEMINI) "Gemini Live…" else "Calling…")
                    startLiveCall(context, onOpenSettings)
                }
            }
            PetSettings.GESTURE_END_CALL -> {
                if (isAnyCallActive()) {
                    endAnyCall()
                    onSay("Call ended")
                } else {
                    onMenu()
                }
            }
            PetSettings.GESTURE_VOICE_CHAT -> toggleListen(settings, onOpenSettings)
            PetSettings.GESTURE_TYPE_CHAT -> openTextInput()
            PetSettings.GESTURE_OPEN_APP -> onOpenApp()
            PetSettings.GESTURE_OPEN_CHAT -> (onOpenChat ?: onOpenApp).invoke()
            PetSettings.GESTURE_FLOAT_CHAT -> (onFloatChat ?: onOpenApp).invoke()
            PetSettings.GESTURE_JARVIS -> runCatching { JarvisLauncher.launch(context) }.onFailure { onReact() }
            PetSettings.GESTURE_AUTOPILOT -> {
                val (on, _) = PetAppControl.toggleAutopilotAll()
                onSay(if (on) "⚡ Autopilot ON" else "Autopilot OFF")
            }
            PetSettings.GESTURE_SCREEN_SHARE -> {
                if (PetLiveScreenShare.isSharing.value) {
                    PetLiveScreenShare.stop()
                    onSay("Live screen share off")
                } else {
                    val ok = PetLiveScreenShare.start(context, settings)
                    onSay(if (ok) "Live screen share ON" else "Enable Accessibility first")
                }
            }
            PetSettings.GESTURE_SCAN_QR -> {
                val r = ScanResultStore.launch(context)
                if (!r.optBoolean("ok")) onSay(r.optString("error", "Camera permission needed"))
            }
            else -> onReact()
        }
    }

    /** Shared single-tap handler: mute during active call (when liveCallPetControls is ON), else runs [PetSettings.singleTapGesture]. */
    fun onSingleTap(
        context: Context,
        settings: PetSettings,
        onSay: (String) -> Unit,
        onNormalReact: () -> Unit,
        onMenu: () -> Unit = onNormalReact,
        onOpenApp: () -> Unit = onNormalReact,
        onOpenChat: (() -> Unit)? = null,
        onFloatChat: (() -> Unit)? = null,
        onOpenSettings: (() -> Unit)? = null
    ) {
        if (settings.liveCallPetControls && isAnyCallActive()) {
            val g = PetGeminiLive.state.value
            if (g.active) {
                if (g.phase == PetGeminiLive.Phase.LIVE) {
                    val muted = PetGeminiLive.toggleMute()
                    onSay(if (muted) "Mic muted" else "Mic ON")
                } else {
                    onSay(if (g.phase == PetGeminiLive.Phase.FAILED) "Double-tap to close" else "Connecting Gemini Live…")
                }
                return
            }
            val st = AgyVoiceCall.state.value
            if (st.phase == AgyVoiceCall.Phase.LIVE) {
                AgyVoiceCall.toggleMute()
                onSay(if (!st.muted) "Mic muted" else "Mic ON")
            } else {
                onSay(if (st.phase == AgyVoiceCall.Phase.FAILED) "Double-tap to close" else "Calling…")
            }
            return
        }
        runGestureAction(
            action = settings.singleTapGesture,
            context = context,
            settings = settings,
            onSay = onSay,
            onMenu = onMenu,
            onReact = onNormalReact,
            onOpenApp = onOpenApp,
            onOpenChat = onOpenChat,
            onFloatChat = onFloatChat,
            onOpenSettings = onOpenSettings
        )
    }

    /** Shared double-tap handler: end active call (when liveCallPetControls is ON), else runs [PetSettings.doubleTapGesture]. */
    fun onDoubleTap(
        context: Context,
        settings: PetSettings,
        onSay: (String) -> Unit,
        onMenu: () -> Unit,
        onReact: () -> Unit,
        onOpenApp: () -> Unit,
        onOpenChat: (() -> Unit)? = null,
        onFloatChat: (() -> Unit)? = null,
        onOpenSettings: (() -> Unit)? = null
    ) {
        if (settings.liveCallPetControls && isAnyCallActive()) {
            endAnyCall()
            onSay("Call ended")
            return
        }
        runGestureAction(
            action = settings.doubleTapGesture,
            context = context,
            settings = settings,
            onSay = onSay,
            onMenu = onMenu,
            onReact = onReact,
            onOpenApp = onOpenApp,
            onOpenChat = onOpenChat,
            onFloatChat = onFloatChat,
            onOpenSettings = onOpenSettings
        )
    }

    /** Shared triple-tap handler: runs [PetSettings.tripleTapGesture]. */
    fun onTripleTap(
        context: Context,
        settings: PetSettings,
        onSay: (String) -> Unit,
        onMenu: () -> Unit,
        onReact: () -> Unit,
        onOpenApp: () -> Unit,
        onOpenChat: (() -> Unit)? = null,
        onFloatChat: (() -> Unit)? = null,
        onOpenSettings: (() -> Unit)? = null
    ) {
        runGestureAction(
            action = settings.tripleTapGesture,
            context = context,
            settings = settings,
            onSay = onSay,
            onMenu = onMenu,
            onReact = onReact,
            onOpenApp = onOpenApp,
            onOpenChat = onOpenChat,
            onFloatChat = onFloatChat,
            onOpenSettings = onOpenSettings
        )
    }

    /** Shared long-press handler: runs [PetSettings.longPressGesture] (default: show all Pet options menu). */
    fun onLongPress(
        context: Context,
        settings: PetSettings,
        onSay: (String) -> Unit,
        onMenu: () -> Unit,
        onReact: () -> Unit,
        onOpenApp: () -> Unit,
        onOpenChat: (() -> Unit)? = null,
        onFloatChat: (() -> Unit)? = null,
        onOpenSettings: (() -> Unit)? = null
    ) {
        runGestureAction(
            action = settings.longPressGesture,
            context = context,
            settings = settings,
            onSay = onSay,
            onMenu = onMenu,
            onReact = onReact,
            onOpenApp = onOpenApp,
            onOpenChat = onOpenChat,
            onFloatChat = onFloatChat,
            onOpenSettings = onOpenSettings
        )
    }

    /** Turns on/off Reet's wake word ("Hey Reet") using the voice listener. */
    fun setDualWakeWords(context: Context, enabled: Boolean) {
        JarvisPreferences.init(context.applicationContext)
        if (enabled) {
            JarvisPreferences.enabled.set(true)
            JarvisPreferences.voiceAssistant.set(true)
            JarvisPreferences.handsFree.set(true)
            JarvisPreferences.hotword.set("phrase")
            JarvisPreferences.wakeMatch.set("name")
            JarvisPreferences.persona.set("female")
            if (!JarvisPreferences.wakePhrase.value.contains("reet", ignoreCase = true) ||
                JarvisPreferences.wakePhrase.value.contains("jarvis", ignoreCase = true)
            ) {
                JarvisPreferences.wakePhrase.set("hey reet")
            }
        } else {
            JarvisPreferences.hotword.set("push")
        }
    }

    /** Switches Antigravity's active hub login to the chosen saved account (e.g. Pet vs Default App). */
    fun switchToAccount(email: String, onDone: (String?) -> Unit = {}) {
        val clean = email.trim()
        if (clean.isEmpty()) { onDone("Select an account first"); return }
        AgyAccounts.switchTo(clean, saveCurrent = true) { err ->
            if (err == null) {
                resetPetChat()
                onDone(null)
            } else {
                onDone(err.message ?: "Account switch failed")
            }
        }
    }

    /** Checks if Reet2.0 is currently set as the phone's Default Digital Assistant App. */
    fun isDefaultAssistant(context: Context): Boolean = runCatching {
        val cur = android.provider.Settings.Secure.getString(context.contentResolver, "assistant").orEmpty()
        cur.contains(context.packageName, ignoreCase = true)
    }.getOrDefault(false)

    /** Listens for completed Antigravity / agent tasks: shows reply text + speaks using Pet TTS (Fish Audio S3 Pro / Read Aloud when selected). */
    private fun startCompletionWatcher(ctx: Context) {
        scope.launch {
            ChatCompletionMonitor.events.collect { conv ->
                val rawJson = runCatching { AuthPreferences(ctx).petSettingsJson.first() }.getOrDefault("")
                val settings = PetSettings.fromJson(rawJson)
                val label = conv.title.takeIf { it.isNotBlank() && it != "New Chat" } ?: "Task"
                _lastDoneChat.value = conv.id to label
                if (settings.autoAuditOnFinish) {
                    PetChatAuditor.auditSingle(ctx, vmRef, conv, settings) { finding ->
                        val alert = "Tittu! $label mein issue mila (${finding.severity.name}). Approve karke fix bhej do!"
                        showExternalMessage(alert, speakIt = false, settings = settings, bubbleMs = REPORT_HIDE_MS)
                    }
                }
                if (settings.autoAnnounceDone) {
                    val snippet = runCatching {
                        val vm = vmRef
                        val msgs = if (vm?.currentConversation?.value?.id == conv.id) {
                            vm.messages.value
                        } else {
                            JarvisController.readChat(conv.id)
                        }
                        msgs.asReversed().firstNotNullOfOrNull { m ->
                            if (m.role == MessageRole.ASSISTANT) JarvisText.readable(m)?.trim()?.takeIf { it.isNotBlank() } else null
                        }.orEmpty()
                    }.getOrDefault("")
                    val cleanSnippet = cleanForSpeech(snippet).take(160)
                    val msg = if (cleanSnippet.isNotBlank()) "$label: $cleanSnippet" else "Tittu! $label wala kaam pura ho gaya!"
                    showExternalMessage(
                        msg = msg,
                        speakIt = settings.voiceEnabled && !isAnyCallActive(),
                        settings = settings,
                        bubbleMs = REPORT_HIDE_MS
                    )
                }
            }
        }
    }

    /** Sends a typed reply directly into the specified main chat. */
    fun replyToChat(chatId: String, text: String, settings: PetSettings) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        _inputOpen.value = false
        showBubble("Main chat me bhej rahi hoon…", 2500L)
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { JarvisController.sendToChat(chatId, clean) }
            }.onSuccess {
                showBubble("Bhej diya ✓", 3000L)
            }.onFailure { err ->
                Log.w(TAG, "replyToChat failed: ${err.message}")
                showBubble("Send fail: ${err.message?.take(80) ?: "error"}", 4500L)
            }
        }
    }

    fun updateVm(vm: ChatViewModel?) {
        if (vm != null) {
            val changed = vmRef !== vm
            vmRef = vm
            val ctx = app
            if (ctx != null && (changed || quotaWatchJob == null)) {
                startQuotaAutoSwitchWatcher(ctx, vm)
            }
        }
    }

    fun hasMicPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Securely stores the optional custom OpenAI-compatible TTS API key outside petSettingsJson. */
    fun getCustomTtsKey(context: Context): String {
        val p = prefs ?: context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also { prefs = it }
        return p.getString(KEY_CUSTOM_TTS_KEY, "").orEmpty()
    }

    fun setCustomTtsKey(context: Context, key: String) {
        val p = prefs ?: context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also { prefs = it }
        p.edit().putString(KEY_CUSTOM_TTS_KEY, key.trim()).apply()
    }

    /** Securely stores the optional custom OpenAI-compatible chat AI API key outside petSettingsJson. */
    fun getCustomAiKey(context: Context): String {
        val p = prefs ?: context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also { prefs = it }
        return p.getString(KEY_CUSTOM_AI_KEY, "").orEmpty()
    }

    fun setCustomAiKey(context: Context, key: String) {
        val p = prefs ?: context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also { prefs = it }
        p.edit().putString(KEY_CUSTOM_AI_KEY, key.trim()).apply()
    }

    /** Dedicated Gemini Live API key; falls back to [getCustomAiKey] so the Pet shares the same API key seamlessly. */
    fun getGeminiLiveKey(context: Context): String {
        val p = prefs ?: context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also { prefs = it }
        val dedicated = p.getString(KEY_GEMINI_LIVE_KEY, "").orEmpty().trim()
        return dedicated.ifBlank { p.getString(KEY_CUSTOM_AI_KEY, "").orEmpty().trim() }
    }

    fun getDedicatedGeminiLiveKey(context: Context): String {
        val p = prefs ?: context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also { prefs = it }
        return p.getString(KEY_GEMINI_LIVE_KEY, "").orEmpty()
    }

    fun setGeminiLiveKey(context: Context, key: String) {
        val p = prefs ?: context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also { prefs = it }
        p.edit().putString(KEY_GEMINI_LIVE_KEY, key.trim()).apply()
    }

    /** Clears saved pet chat id and custom AI history so the next message starts fresh with the Reet / Tittu persona. */
    fun resetPetChat() {
        prefs?.edit()?.remove(KEY_CHAT_ID)?.remove(KEY_CHAT_AGENT)?.apply()
        sentAppToolPromptChatId = null
        synchronized(customHistory) { customHistory.clear() }
    }

    fun isAccessibilityReady(): Boolean = AndroidAutomation.isServiceRunning()

    fun openAccessibilitySettings(context: Context) {
        AndroidAutomation.openAccessibilitySettings(context)
    }

    /** Launches the Pet's Live Call: Gemini Live (default, replaces Antigravity in Pet) or legacy Antigravity Live Call. */
    fun startLiveCall(context: Context, onNeedSetup: (() -> Unit)? = null) {
        stopAll(clearBubble = true)
        val appCtx = context.applicationContext
        scope.launch {
            val raw = runCatching { AuthPreferences(appCtx).petSettingsJson.first() }.getOrDefault("")
            val settings = PetSettings.fromJson(raw)
            if (settings.petLiveProvider != PetSettings.LIVE_AGY) {
                PetGeminiLive.start(appCtx, settings, onNeedSetup)
                return@launch
            }
            startLegacyAgyLiveCall(context, onNeedSetup)
        }
    }

    /** Legacy Antigravity Live Call launcher (only used when user explicitly switches Pet Call Engine to Antigravity). */
    private fun startLegacyAgyLiveCall(context: Context, onNeedSetup: (() -> Unit)? = null) {
        AgyVoicePreferences.init(context.applicationContext)
        // Make sure voice is marked picked if user already chose one (default Fola works immediately).
        if (!AgyVoicePreferences.picked.value) {
            AgyVoicePreferences.setVoice(AgyVoicePreferences.voice.value)
            AgyVoicePreferences.setPicked()
        }
        val vm = vmRef
        if (VoiceCallLauncher.appVisible.value && vm != null && hasMicPermission(context)) {
            val activeTitle = vm.currentConversation.value?.title
                ?.takeIf { it.isNotBlank() && it != "New Chat" } ?: "Live Call"
            runCatching {
                AgyVoiceCall.start(context, activeTitle) {
                    if (vm.currentConversation.value?.agent == AgentKind.AGY) {
                        vm.agyBackend.prepareVoiceCall()
                    } else {
                        vm.prepareVoiceCallInLastCallChat()
                    }
                }
                return
            }.onFailure { Log.w(TAG, "In-app live call failed, falling back to launcher: ${it.message}") }
        }
        runCatching {
            val intent = Intent(context, VoiceCallLaunchActivity::class.java).apply {
                action = VoiceCallLauncher.ACTION_CALL
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            context.startActivity(intent)
        }.onFailure {
            Log.w(TAG, "Failed to start live call: ${it.message}")
            onNeedSetup?.invoke()
        }
    }

    /** Shared single-tap router for both the in-app pet and the floating outside pet. */
    fun performTapAction(
        context: Context,
        settings: PetSettings,
        onNormalReact: () -> Unit,
        onOpenChat: (() -> Unit)? = null,
        onOpenSettings: (() -> Unit)? = null
    ) {
        // Legacy compatibility: if voiceTapTalk is off and user chose VOICE_CHAT, just do normal reaction.
        when (settings.tapAction) {
            PetSettings.TAP_ACTION_LIVE_CALL -> startLiveCall(context, onOpenSettings)
            PetSettings.TAP_ACTION_VOICE_CHAT -> {
                if (settings.voiceTapTalk) toggleListen(settings, onOpenSettings) else onNormalReact()
            }
            PetSettings.TAP_ACTION_TYPE_CHAT -> openTextInput()
            PetSettings.TAP_ACTION_OPEN_CHAT -> onOpenChat?.invoke() ?: onNormalReact()
            PetSettings.TAP_ACTION_JARVIS -> runCatching { JarvisLauncher.launch(context) }.onFailure { onNormalReact() }
            else -> onNormalReact()
        }
    }

    fun openTextInput() {
        stopAll(clearBubble = false)
        _inputOpen.value = true
    }

    fun closeTextInput() {
        _inputOpen.value = false
    }

    /** Tap handler: starts mic listening, or stops if already listening/thinking/speaking. */
    fun toggleListen(settings: PetSettings, onNeedMicApp: (() -> Unit)? = null) {
        val ctx = app ?: return
        if (_phase.value == Phase.LISTENING || _phase.value == Phase.SPEAKING || _phase.value == Phase.THINKING) {
            stopAll(clearBubble = true)
            return
        }
        if (!hasMicPermission(ctx)) {
            _needsMic.value = true
            val msg = "Mic permission de do pehle!"
            showBubble("$msg 🎙️", 3500L)
            if (settings.voiceEnabled) {
                scope.launch { speak(msg, settings, setPhase = false) }
            }
            onNeedMicApp?.invoke()
            return
        }
        _needsMic.value = false
        startListening(settings)
    }

    /** Sends a typed message from the compact floating input box. */
    fun askText(text: String, settings: PetSettings) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        _inputOpen.value = false
        stopAll(clearBubble = false)
        activeJob = scope.launch { handleUserRequest(clean, settings) }
    }

    /** Speaks a short sample line from Settings → Pets so the user can preview voice, pitch & speed. */
    fun testVoice(settings: PetSettings) {
        stopAll(clearBubble = false)
        activeJob = scope.launch {
            val line = "Hey Tittu! Main Reet hoon, batao kya help karun?"
            showBubble(line, 4500L)
            _phase.value = Phase.SPEAKING
            speak(line, settings.copy(voiceEnabled = true), setPhase = false)
            if (_phase.value == Phase.SPEAKING) _phase.value = Phase.IDLE
        }
    }

    /** Sends a quick test prompt to whichever AI backend is selected for the Pet. */
    fun testAi(settings: PetSettings, onResult: (String) -> Unit) {
        activeJob?.cancel()
        activeJob = scope.launch {
            _phase.value = Phase.THINKING
            showBubble("AI test kar rahi hoon... 💭")
            val ctx = app
            val reply = if (ctx == null) {
                "Pet not initialized yet"
            } else {
                runCatching {
                    withContext(Dispatchers.IO) {
                        askRawText(ctx, "Say hi to Tittu in one cute short Hinglish sentence (under 15 words) and mention you are ready.", settings)
                    }
                }.getOrElse { "Error: ${it.message ?: "connection failed"}" }
            }
            _phase.value = Phase.IDLE
            showBubble(reply.take(200), 5000L)
            onResult(reply)
        }
    }

    fun stopAll(clearBubble: Boolean = true) {
        activeJob?.cancel()
        activeJob = null
        runCatching { transcriber?.stopTranscriptionSession() }
        transcriber = null
        runCatching { JarvisVoice.stop() }
        stopPlayback()
        _phase.value = Phase.IDLE
        if (clearBubble) {
            bubbleClearJob?.cancel()
            _bubbleText.value = ""
        }
    }

    private fun stopPlayback() {
        runCatching {
            activePlayer?.let { p ->
                if (p.isPlaying) p.stop()
                p.release()
            }
        }
        activePlayer = null
        runCatching { tempAudioFile?.delete() }
        tempAudioFile = null
        runCatching { tts?.stop() }
        abandonFocus()
    }

    internal fun showBubble(text: String, autoClearMs: Long = 0L) {
        bubbleClearJob?.cancel()
        _bubbleText.value = text
        if (autoClearMs > 0L) {
            bubbleClearJob = scope.launch {
                delay(autoClearMs)
                if (_bubbleText.value == text && _phase.value == Phase.IDLE) {
                    _bubbleText.value = ""
                }
            }
        }
    }

    // ------------------------------------------------------------------ speech-to-text

    private fun startListening(settings: PetSettings) {
        val ctx = app ?: return
        _phase.value = Phase.LISTENING
        showBubble("Sun rahi hoon... 🎧")
        val useTinyAsr = JarvisPreferences.sttEngine.value == "tinyasr" &&
            TinyAsrSpeechTranscriber.isReady(ctx, JarvisPreferences.tinyAsrLang.value)
        val stt: SpeechTranscriber = if (useTinyAsr) {
            TinyAsrSpeechTranscriber(ctx) { JarvisPreferences.tinyAsrLang.value }
        } else {
            AndroidSpeechTranscriber(ctx, AndroidSpeechTranscriber.Mode.DICTATION) { "hi-IN" }
        }
        transcriber = stt
        stt.startTranscriptionSession(
            scope = scope,
            cascadeId = "pet-voice",
            preCursorText = "",
            postCursorText = "",
            onPartialText = { partial ->
                if (_phase.value == Phase.LISTENING && partial.isNotBlank()) {
                    _bubbleText.value = "🎧 $partial"
                }
            },
            onFinalText = { spoken ->
                transcriber = null
                val clean = spoken.trim()
                if (clean.isEmpty()) {
                    _phase.value = Phase.IDLE
                    showBubble("Kuch sunai nahi diya 😊", 2600L)
                } else {
                    activeJob = scope.launch { handleUserRequest(clean, settings) }
                }
            },
            onError = { err ->
                transcriber = null
                Log.w(TAG, "STT error: $err")
                _phase.value = Phase.IDLE
                showBubble("Dobara bolo na 🥺", 2800L)
            }
        )
    }

    // ------------------------------------------------------------------ fast accessibility voice commands

    private suspend fun handleUserRequest(userText: String, settings: PetSettings) {
        val ctx = app
        val lower = userText.lowercase(Locale.ROOT).trim()
        // Built-in Chat Auditor voice commands (safe confirm mode: never auto-sends fixes!)
        if (ctx != null && Regex("""\b(audit\s+chats?|saari?\s+chat\s+check|chat\s+audit|audit\s+karo|check\s+all\s+chats?)\b""").containsMatchIn(lower)) {
            showBubble("Saari chats audit kar rahi hoon... 🔍")
            PetChatAuditor.auditAll(ctx, vmRef, settings) { summary ->
                scope.launch { replyAndSpeak(summary, settings) }
            }
            return
        }
        if (Regex("""\b(audit\s+report|pending\s+fix(?:es)?|kya\s+issue\s+mila)\b""").containsMatchIn(lower)) {
            replyAndSpeak(PetChatAuditor.compactVoiceSummary(), settings)
            return
        }
        // Direct in-process app control via MCP/Kotlin (NO Accessibility, works from background with 0 LLM latency)
        if (ctx != null && settings.directAppControl) {
            val directReply = PetAppControl.tryHandle(ctx, userText, settings)
            if (directReply != null) {
                replyAndSpeak(directReply, settings)
                return
            }
        }
        // System-level Android controls (real Clock alarm/timer, torch, volume, brightness, Wi-Fi/BT panels, dialer)
        // Work directly through the Pet even without Accessibility permission!
        if (ctx != null) {
            val sysReply = PetSystemActions.tryHandle(ctx, userText)
            if (sysReply != null) {
                replyAndSpeak(sysReply, settings)
                return
            }
            // Hinglish/Devanagari/English command router (WhatsApp/SMS/Telegram/Email/Call/Notification direct reply/App aliases)
            val routeReply = PetVoiceRouter.tryHandle(ctx, userText)
            if (routeReply != null) {
                replyAndSpeak(routeReply, settings)
                return
            }
            // Andee Phases 1-5 (device telemetry/comms, flows/notify rules/A11y IME, wake word/meeting,
            // notebook/wiki/scenes/reminders/stage cards, QR scan/camera look/DogLink)
            val andeeReply = AndeeHub.tryHandle(ctx, userText)
            if (andeeReply != null) {
                replyAndSpeak(andeeReply, settings)
                return
            }
        }
        if (ctx != null && settings.voiceControl && AndroidAutomation.isServiceRunning()) {
            val quickReply = tryQuickAccessibilityCommand(ctx, userText)
            if (quickReply != null) {
                replyAndSpeak(quickReply, settings)
                return
            }
        }
        // If user asks about app logs/errors/settings/status/notes/chats while directAppControl is ON,
        // run our direct in-process MCP tool loop so it works even if Jarvis is off or allowSettingChanges is false.
        val directAppIntent = settings.directAppControl &&
            Regex("""\b(setting|settings|log|logs|error|errors|issue|issues|problem|solution|fix|theme|font|bubble|chat|chats|audit|quota|usage|model|models|agent|note|notes|todo|project|file|approval|approvals|permission|permissions|status|health|screen)\b""")
                .containsMatchIn(lower)
        // If dual-agent mode is enabled in the Pet, dispatch Antigravity + OpenCode parallel review together!
        if (PetDualAgentCoordinator.enabled.value) {
            showBubble("AGY + OpenCode dono start ho rahe hain... ⚡", 3500L)
            val dualReply = PetDualAgentCoordinator.dispatch(userText)
            replyAndSpeak(dualReply, settings)
            return
        }
        // If user explicitly picked a dedicated Pet AI backend (not AUTO), honor it directly instead of Jarvis hijacking.
        if (!directAppIntent && settings.petAiBackend == AI_AUTO && settings.useJarvisBrain && JarvisController.isAttached && JarvisPreferences.enabled.value) {
            val agentReady = ctx != null && ensureJarvisAgent(ctx) != null
            if (agentReady) {
                if (ctx != null) JarvisVoice.init(ctx)
                JarvisPreferences.floating.set(false)
                showBubble("Jarvis soch raha hai... ✨", 3500L)
                runCatching { JarvisController.submitText(userText) }
                    .onSuccess { return }
                    .onFailure { Log.w(TAG, "Jarvis handoff failed, using pet brain: ${it.message}") }
            } else {
                Log.w(TAG, "Jarvis has no enabled agent yet; falling back to Pet brain")
            }
        }
        askAgentAndReply(userText, settings)
    }

    private suspend fun tryQuickAccessibilityCommand(ctx: Context, raw: String): String? {
        val t = raw.lowercase(Locale.ROOT).trim()

        // Scroll
        if (t.matches(Regex(".*(scroll down|neeche scroll|niche scroll|scroll neeche|scroll niche|neeche jao|niche jao).*"))) {
            AndroidAutomation.call(ctx, "android_scroll", JSONObject().put("direction", "down"))
            return "Neeche scroll kar diya!"
        }
        if (t.matches(Regex(".*(scroll up|upar scroll|scroll upar|upar jao).*"))) {
            AndroidAutomation.call(ctx, "android_scroll", JSONObject().put("direction", "up"))
            return "Upar scroll kar diya!"
        }
        // Global navigation
        if (t in setOf("back", "go back", "peeche", "piche", "peeche jao", "piche jao", "wapas jao")) {
            AndroidAutomation.call(ctx, "android_global_action", JSONObject().put("action", "back"))
            return "Back aa gaya!"
        }
        if (t in setOf("home", "go home", "home screen", "home jao", "home par jao")) {
            AndroidAutomation.call(ctx, "android_global_action", JSONObject().put("action", "home"))
            return "Home screen!"
        }
        if (t.contains("recent app") || t == "recents") {
            AndroidAutomation.call(ctx, "android_global_action", JSONObject().put("action", "recents"))
            return "Recent apps khol diye!"
        }
        if (t.contains("notification")) {
            AndroidAutomation.call(ctx, "android_global_action", JSONObject().put("action", "notifications"))
            return "Notifications khol diye!"
        }
        // Live Screen Share voice commands
        if (t.matches(Regex(".*(stop screen share|screen share band|live screen off|live share off|share band).*"))) {
            PetLiveScreenShare.stop()
            return "Live screen share band kar diya!"
        }
        if (t.matches(Regex(".*(start screen share|share screen|screen share chalu|live screen on|live share on|screen share on).*"))) {
            val raw = runCatching { AuthPreferences(ctx).petSettingsJson.first() }.getOrDefault("")
            val ok = PetLiveScreenShare.start(ctx, PetSettings.fromJson(raw))
            return if (ok) "Live screen share chalu ho gaya!" else "Pehle Accessibility ON karo."
        }
        // Open app: "open youtube" / "youtube kholo"
        val openMatch = Regex("^(?:open|launch)\\s+(.+)$").find(t)
            ?: Regex("^(.+?)\\s+(?:kholo|khol do|open karo|chalu karo)$").find(t)
        if (openMatch != null) {
            val appName = openMatch.groupValues[1].trim()
            if (appName.isNotEmpty() && appName.length < 30 && !appName.contains("screen")) {
                val res = AndroidAutomation.call(ctx, "android_launch_app", JSONObject().put("name", appName))
                return if (!res.optBoolean("isError", false) && res.optString("error").isBlank()) {
                    "$appName khol diya!"
                } else {
                    "$appName nahi mila."
                }
            }
        }
        // Tap text on screen: "tap login" / "click send" / "send par click"
        val tapMatch = Regex("^(?:tap|click|press)\\s+(?:on\\s+)?(.+)$").find(t)
            ?: Regex("^(.+?)\\s+(?:par click|par tap|dabao|click karo|tap karo)$").find(t)
        if (tapMatch != null) {
            val target = tapMatch.groupValues[1].trim()
            if (target.isNotEmpty() && target.length < 40) {
                val id = findElementIdByText(ctx, target)
                return if (id != null) {
                    AndroidAutomation.call(ctx, "android_tap", JSONObject().put("element_id", id))
                    "$target tap kar diya!"
                } else {
                    "Screen par $target nahi mila."
                }
            }
        }
        // Type text: "type hello" / "likho hello"
        val typeMatch = Regex("^(?:type|likho)\\s+(.+)$").find(raw.trim())
        if (typeMatch != null) {
            val content = typeMatch.groupValues[1].trim()
            if (content.isNotEmpty()) {
                AndroidAutomation.call(ctx, "android_type_text", JSONObject().put("text", content))
                return "Likh diya!"
            }
        }
        return null
    }

    private suspend fun findElementIdByText(ctx: Context, query: String): String? {
        val tree = AndroidAutomation.call(
            ctx,
            "android_get_ui_tree",
            JSONObject().put("filter", query).put("max_elements", 20)
        )
        val txt = tree.optString("text", tree.toString())
        val m = Regex("""\b(e\d+)\b""").find(txt)
        return m?.groupValues?.get(1)
    }

    private suspend fun compactScreenSummary(ctx: Context): String {
        return runCatching {
            val res = AndroidAutomation.call(ctx, "android_get_ui_tree", JSONObject().put("max_elements", 35))
            res.toString().take(1800)
        }.getOrDefault("")
    }

    private suspend fun replyAndSpeak(reply: String, settings: PetSettings) {
        val bubbleDisplay = reply.trim().take(200)
        if (settings.voiceEnabled) {
            _phase.value = Phase.SPEAKING
            showBubble(bubbleDisplay)
            try {
                speak(bubbleDisplay, settings, setPhase = false)
            } finally {
                _phase.value = Phase.IDLE
                showBubble(bubbleDisplay, REPORT_HIDE_MS)
            }
        } else {
            _phase.value = Phase.IDLE
            showBubble(bubbleDisplay, REPORT_HIDE_MS)
        }
    }

    // ------------------------------------------------------------------ connected AI agent

    private fun pickAgent(settings: PetSettings): AgentKind? {
        val vm = vmRef ?: return null
        val enabled = vm.enabledAgents.value
        val explicit = when (settings.petAiBackend) {
            AI_AGY -> AgentKind.AGY
            AI_CLAUDE -> AgentKind.CLAUDE
            AI_OPENCODE -> AgentKind.OPENCODE
            AI_CODEX -> AgentKind.CODEX
            AI_DSH -> AgentKind.DSH
            else -> null
        }
        if (explicit != null) {
            return explicit.takeIf { it in enabled } ?: explicit
        }
        val candidates = listOfNotNull(
            JarvisPreferences.agentKind,
            vm.newChatAgent.value,
            AgentKind.AGY,
            AgentKind.CLAUDE,
            AgentKind.OPENCODE,
            AgentKind.CODEX,
            AgentKind.DSH
        )
        return candidates.firstOrNull { it != AgentKind.LOCAL && it in enabled }
    }

    /** Calls the selected Pet AI backend once for arbitrary text (used by Test AI and Chat Auditor). */
    suspend fun askRawText(ctx: Context, prompt: String, settings: PetSettings): String {
        if (settings.petAiBackend == AI_CUSTOM_OPENAI) {
            return callCustomOpenAi(ctx, prompt, settings, useHistory = false, systemOverride = null)
        }
        val vm = vmRef ?: error("Open main chat once so Reet can connect to an agent.")
        val agent = pickAgent(settings) ?: error("Enable at least one AI agent or pick Custom OpenAI API.")
        return sendAndAwaitReply(ctx, vm, agent, settings.displayName(), prompt, allowActions = false)
    }

    /** Calls any OpenAI-compatible /chat/completions endpoint (OpenAI, Gemini compat, Groq, OpenRouter, Ollama). */
    private suspend fun callCustomOpenAi(
        ctx: Context,
        userText: String,
        settings: PetSettings,
        useHistory: Boolean,
        systemOverride: String?
    ): String {
        val baseUrl = settings.customAiUrl.trim().trimEnd('/')
        if (baseUrl.isBlank()) error("Set Custom AI Base URL in Settings → Pets")
        val model = settings.customAiModel.trim()
        if (model.isBlank()) error("Set Custom AI Model in Settings → Pets")
        val endpoint = if (baseUrl.endsWith("/chat/completions")) baseUrl else "$baseUrl/chat/completions"
        val apiKey = getCustomAiKey(ctx)
        val systemText = buildString {
            append(systemOverride ?: personaHeader(settings.displayName(), allowActions = settings.voiceControl))
            if (settings.customAiSystemPrompt.isNotBlank()) {
                append("\n")
                append(settings.customAiSystemPrompt.trim())
            }
        }
        val msgs = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", systemText))
            if (useHistory) {
                synchronized(customHistory) {
                    customHistory.takeLast(MAX_CUSTOM_HISTORY).forEach { (r, c) ->
                        put(JSONObject().put("role", r).put("content", c))
                    }
                }
            }
            put(JSONObject().put("role", "user").put("content", userText))
        }
        val payload = JSONObject().apply {
            put("model", model)
            put("messages", msgs)
            put("temperature", 0.5)
        }.toString()
        val reply = withContext(Dispatchers.IO) {
            val rb = Request.Builder()
                .url(endpoint)
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            if (apiKey.isNotBlank()) rb.header("Authorization", "Bearer $apiKey")
            val client = httpClient.newBuilder()
                .readTimeout(35, TimeUnit.SECONDS)
                .build()
            client.newCall(rb.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("Custom AI HTTP ${resp.code}: ${body.take(120)}")
                }
                val root = JSONObject(body)
                val choice = root.optJSONArray("choices")?.optJSONObject(0)
                val content = choice?.optJSONObject("message")?.optString("content")
                    ?: choice?.optString("text")
                    ?: ""
                content.trim().ifBlank { error("Custom AI returned empty reply") }
            }
        }
        if (useHistory) {
            synchronized(customHistory) {
                customHistory.add("user" to userText.take(600))
                customHistory.add("assistant" to reply.take(600))
                while (customHistory.size > MAX_CUSTOM_HISTORY) customHistory.removeAt(0)
            }
        }
        return reply
    }

    private fun shouldAttachScreen(userText: String): Boolean {
        val t = userText.lowercase(Locale.ROOT)
        return Regex("(screen|dikh|padho|read|tap|click|scroll|button|ye kya|kya hai|open|dabao|type|likho)").containsMatchIn(t)
    }

    private fun personaHeader(name: String, allowActions: Boolean, allowAppControl: Boolean = false): String {
        val base = "Your name is Reet (also known as $name), a cute, warm, playful AI pet buddy living on the user's Android screen. " +
            "Always warmly call the user 'Tittu'. " +
            "Reply INSTANTLY in natural sweet Hinglish (Roman Hindi + English) in ONLY 1-2 crisp short sentences (no filler). " +
            "No markdown, no code blocks, no emojis overload, because your reply will be spoken out loud."
        return buildString {
            append(base)
            if (allowAppControl) {
                append("\n\n")
                append(PetAppControl.toolPrompt())
            }
            if (allowActions) {
                append("\nIf Tittu asks to control an external phone screen (tap/scroll/back/home/open external app/type), append ONE action tag at the end like: ")
                append("[[ACTION:{\"name\":\"android_tap\",\"args\":{\"element_id\":\"e5\"}}]] or android_scroll / android_global_action / android_launch_app / android_type_text.")
            }
        }
    }

    private val appToolRegex = Regex("""\[\[APP_TOOL:(\{.*?\})\]\]""", RegexOption.DOT_MATCHES_ALL)
    private val screenActionRegex = Regex("""\[\[ACTION:(\{.*?\})\]\]""", RegexOption.DOT_MATCHES_ALL)

    private fun stripControlTags(raw: String): String = raw
        .replace(appToolRegex, "")
        .replace(screenActionRegex, "")
        .trim()

    private suspend fun askAgentAndReply(userText: String, settings: PetSettings) {
        val name = settings.displayName()
        _phase.value = Phase.THINKING
        showBubble("Soch raha hoon... 💭")

        val ctx = app
        if (ctx == null) {
            replyAndSpeak("Abhi ready nahi hoon, ek second ruk jao!", settings)
            return
        }
        val useCustom = settings.petAiBackend == AI_CUSTOM_OPENAI
        val agent = if (useCustom) null else pickAgent(settings)
        val vm = vmRef
        if (!useCustom && (agent == null || vm == null)) {
            replyAndSpeak("Pehle Settings mein ek AI agent enable karo ya Custom AI set karo!", settings)
            return
        }

        val canControl = settings.voiceControl && AndroidAutomation.isServiceRunning()
        val canDirectApp = settings.directAppControl && JarvisController.isAttached
        val appContext = if (canDirectApp) {
            "\nLive app state: ${PetAppControl.liveContext(ctx)}"
        } else ""
        val phoneAwareness = if (settings.liveScreenWatch) {
            "\nPhone context: ${PetPhoneContext.compactSummary(ctx, settings)}"
        } else if (settings.tittuProfile.isNotBlank()) {
            "\nAbout Tittu: ${settings.tittuProfile.trim().take(500)}"
        } else ""
        val screenNote = when {
            PetLiveScreenShare.isSharing.value -> {
                val live = PetLiveScreenShare.promptContext()
                if (live.isNotBlank()) "\n$live" else ""
            }
            canControl && shouldAttachScreen(userText) -> {
                val summary = withContext(Dispatchers.IO) { compactScreenSummary(ctx) }
                if (summary.isNotBlank()) "\nCurrent screen UI: $summary" else ""
            }
            else -> ""
        }

        var outgoingPrompt = userText + appContext + phoneAwareness + screenNote
        var rawReply = ""
        val maxRounds = if (canDirectApp) 4 else 1

        for (round in 0 until maxRounds) {
            if (round > 0) showBubble("App check/update kar rahi hoon... ⚙️")
            rawReply = runCatching {
                withContext(Dispatchers.IO) {
                    if (useCustom) {
                        callCustomOpenAi(
                            ctx,
                            outgoingPrompt,
                            settings,
                            useHistory = true,
                            systemOverride = personaHeader(name, canControl, canDirectApp)
                        )
                    } else {
                        sendAndAwaitReply(ctx, vm!!, agent!!, name, outgoingPrompt, canControl, canDirectApp)
                    }
                }
            }.getOrElse { e ->
                Log.w(TAG, "Pet AI error: ${e.message}")
                "Oops, abhi connect nahi ho paya! Settings mein AI check karo."
            }

            if (!canDirectApp) break
            val toolMatches = appToolRegex.findAll(rawReply).toList()
            if (toolMatches.isEmpty() || round == maxRounds - 1) break

            val results = mutableListOf<String>()
            for (m in toolMatches.take(5)) {
                val callJson = runCatching { JSONObject(m.groupValues[1]) }.getOrNull() ?: continue
                val toolName = callJson.optString("name").trim()
                if (toolName.isEmpty()) continue
                val toolArgs = callJson.optJSONObject("args") ?: JSONObject()
                showBubble("⚙️ $toolName")
                val res = withContext(Dispatchers.IO) { PetAppControl.executeTool(ctx, toolName, toolArgs) }
                results.add("[$toolName] => ${res.take(2200)}")
            }
            if (results.isEmpty()) break
            outgoingPrompt = buildString {
                append("Tool results from Reet2.0 background MCP:\n")
                append(results.joinToString("\n\n"))
                append("\n\nNow either call another [[APP_TOOL:...]] if needed to finish the task, OR give Tittu a crisp 1-2 sentence sweet Hinglish answer with the exact solution/confirmation (no tool tags, no markdown).")
            }
        }

        // Parse & run optional [[ACTION:{...}]] returned by AI (external phone screen Accessibility)
        val actionMatch = screenActionRegex.find(rawReply)
        val cleanReply = stripControlTags(rawReply)
        if (canControl && actionMatch != null) {
            runCatching {
                val obj = JSONObject(actionMatch.groupValues[1])
                val actName = obj.optString("name")
                val actArgs = obj.optJSONObject("args") ?: JSONObject()
                if (actName.startsWith("android_")) {
                    withContext(Dispatchers.IO) { AndroidAutomation.call(ctx, actName, actArgs) }
                }
            }.onFailure { Log.w(TAG, "Pet action failed: ${it.message}") }
        }

        replyAndSpeak(cleanReply.ifBlank { "Ho gaya!" }, settings)
    }

    private suspend fun sendAndAwaitReply(
        ctx: Context,
        vm: ChatViewModel,
        agent: AgentKind,
        name: String,
        userText: String,
        allowActions: Boolean,
        allowAppControl: Boolean = false
    ): String {
        val appCtx = ctx.applicationContext as Application
        val sp = prefs
        val savedAgent = sp?.getString(KEY_CHAT_AGENT, null)
        var chatId = if (savedAgent == agent.name) sp.getString(KEY_CHAT_ID, null).orEmpty() else ""
        val isNewChat = chatId.isBlank()
        val needsToolPrompt = allowAppControl && !isNewChat && sentAppToolPromptChatId != chatId
        val outgoing = when {
            isNewChat -> PromptExpansion.hidden(personaHeader(name, allowActions, allowAppControl)) + PromptExpansion.expand(userText)
            needsToolPrompt -> PromptExpansion.hidden(PetAppControl.toolPrompt()) + PromptExpansion.expand(userText)
            else -> PromptExpansion.expand(userText)
        }
        if (allowAppControl && !isNewChat && chatId.isNotBlank()) {
            sentAppToolPromptChatId = chatId
        }

        when (agent) {
            AgentKind.AGY -> {
                val chosen = JarvisPreferences.modelId.value.takeIf {
                    JarvisPreferences.agentKind == AgentKind.AGY && it.isNotBlank()
                } ?: vm.agyBackend.selectedModelId.value
                val enum = AgyHubClient.resolveModelEnum(chosen)
                val ws = IdeDaemonManager.activeProject.value?.path
                    ?: LocalEnvironmentManager.getHomeDir(ctx).absolutePath
                val prevCount = if (isNewChat) {
                    chatId = UUID.randomUUID().toString()
                    hub.startCascade(chatId, enum, if (ws.startsWith("file://")) ws else "file://$ws").getOrThrow()
                    vm.agyBackend.rememberChatModel(chatId, chosen)
                    sp?.edit()?.putString(KEY_CHAT_ID, chatId)?.putString(KEY_CHAT_AGENT, agent.name)?.apply()
                    if (allowAppControl) sentAppToolPromptChatId = chatId
                    0
                } else {
                    countAssistantMsgsAgy(chatId)
                }
                hub.sendUserPrompt(chatId, outgoing, enum).getOrThrow()
                return pollAgyReply(chatId, prevCount)
            }
            AgentKind.CLAUDE -> {
                val b = claude ?: ClaudeChatBackend(appCtx, scope, ChatSessionStore(), vm.claudePrefs, ClaudeBridgeClient()).also { claude = it }
                if (isNewChat) {
                    b.startNewChat()
                    delay(180)
                    chatId = b.currentConversation.value?.id ?: error("Could not create chat")
                    JarvisPreferences.modelId.value.takeIf { JarvisPreferences.agentKind == AgentKind.CLAUDE && it.isNotBlank() }
                        ?.let { b.selectModel(it) }
                    sp?.edit()?.putString(KEY_CHAT_ID, chatId)?.putString(KEY_CHAT_AGENT, agent.name)?.apply()
                    if (allowAppControl) sentAppToolPromptChatId = chatId
                } else if (b.currentConversation.value?.id != chatId) {
                    b.selectConversation(chatId)
                    delay(500)
                }
                val prevCount = b.messages.value.count { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() }
                b.sendMessage(outgoing)
                return pollBackendReply({ b.isCurrentChatActivelyRunning.value }, {
                    b.messages.value.filter { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() }
                }, prevCount)
            }
            AgentKind.OPENCODE -> {
                val b = openCode ?: OpenCodeChatBackend(appCtx, scope, ChatSessionStore(), vm.openCodePrefs, OpenCodeBridgeClient(), rememberChoices = false)
                    .also { it.start(); openCode = it }
                if (b.state.value.isBlocking) b.refreshStatus()
                if (b.state.value.isBlocking) error("OpenCode not ready")
                if (isNewChat) {
                    b.startNewChat()
                    delay(180)
                    chatId = b.currentConversation.value?.id ?: error("Could not create chat")
                    JarvisPreferences.modelId.value.takeIf { JarvisPreferences.agentKind == AgentKind.OPENCODE && it.isNotBlank() }
                        ?.let { b.selectModel(it) }
                    sp?.edit()?.putString(KEY_CHAT_ID, chatId)?.putString(KEY_CHAT_AGENT, agent.name)?.apply()
                    if (allowAppControl) sentAppToolPromptChatId = chatId
                } else if (b.currentConversation.value?.id != chatId) {
                    b.selectConversation(chatId)
                    delay(500)
                }
                val prevCount = b.messages.value.count { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() }
                b.sendMessage(outgoing)
                return pollBackendReply({ b.isCurrentChatActivelyRunning.value }, {
                    b.messages.value.filter { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() }
                }, prevCount)
            }
            AgentKind.CODEX -> {
                val b = codex ?: androidCodexBackend(appCtx, scope, ChatSessionStore(), vm.codexPrefs, androidCodexBridgeClient(), rememberChoices = false)
                    .also { it.start(); codex = it }
                if (b.state.value.isBlocking) b.refreshStatus()
                if (b.state.value.isBlocking) error("Codex not ready")
                if (isNewChat) {
                    val model = JarvisPreferences.modelId.value.takeIf { JarvisPreferences.agentKind == AgentKind.CODEX && it.isNotBlank() }
                    chatId = b.createChatNow(null, model)
                    sp?.edit()?.putString(KEY_CHAT_ID, chatId)?.putString(KEY_CHAT_AGENT, agent.name)?.apply()
                    if (allowAppControl) sentAppToolPromptChatId = chatId
                } else if (b.currentConversation.value?.id != chatId) {
                    b.selectConversation(chatId)
                    delay(500)
                }
                val prevCount = b.messages.value.count { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() }
                b.sendMessage(outgoing)
                return pollBackendReply({ b.isCurrentChatActivelyRunning.value }, {
                    b.messages.value.filter { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() }
                }, prevCount)
            }
            AgentKind.DSH -> {
                val b = dsh ?: DshChatBackend(appCtx, scope, ChatSessionStore(), vm.dshPrefs, DshBridgeClient(), rememberChoices = false)
                    .also { it.start(); dsh = it }
                if (b.state.value.isBlocking) b.refreshStatus()
                if (b.state.value.isBlocking) error("DeepSeek Harness not ready")
                if (isNewChat) {
                    val model = JarvisPreferences.modelId.value.takeIf { JarvisPreferences.agentKind == AgentKind.DSH && it.isNotBlank() }
                    chatId = b.createChatNow(null, model)
                    sp?.edit()?.putString(KEY_CHAT_ID, chatId)?.putString(KEY_CHAT_AGENT, agent.name)?.apply()
                    if (allowAppControl) sentAppToolPromptChatId = chatId
                } else if (b.currentConversation.value?.id != chatId) {
                    b.selectConversation(chatId)
                    delay(500)
                }
                val prevCount = b.messages.value.count { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() }
                b.sendMessage(outgoing)
                return pollBackendReply({ b.isCurrentChatActivelyRunning.value }, {
                    b.messages.value.filter { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() }
                }, prevCount)
            }
            AgentKind.LOCAL -> error("Local agent not used for pet")
        }
    }

    private suspend fun countAssistantMsgsAgy(chatId: String): Int {
        val steps = hub.getCascadeTrajectorySteps(chatId).getOrNull().orEmpty()
        if (steps.isEmpty()) return 0
        return TrajectoryEngine().ingestStepsDirect(steps, chatId)
            .count { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() }
    }

    private suspend fun pollAgyReply(chatId: String, prevCount: Int): String {
        val deadline = System.currentTimeMillis() + REPLY_TIMEOUT_MS
        var lastText = ""
        var stableTicks = 0
        while (System.currentTimeMillis() < deadline) {
            delay(160)
            val steps = hub.getCascadeTrajectorySteps(chatId).getOrNull().orEmpty()
            val msgs = if (steps.isNotEmpty()) TrajectoryEngine().ingestStepsDirect(steps, chatId) else emptyList()
            val asst = msgs.filter { it.role == MessageRole.ASSISTANT && it.content.isNotBlank() }
            if (asst.size > prevCount) {
                val cur = JarvisText.reply(asst.last().content).text.trim()
                if (cur.isNotBlank() && cur == lastText) {
                    stableTicks++
                    if (stableTicks >= 2) return cur
                } else {
                    lastText = cur
                    stableTicks = 0
                }
            }
        }
        return lastText.ifBlank { error("Timed out waiting for reply") }
    }

    private suspend fun pollBackendReply(
        isRunning: () -> Boolean,
        assistantMsgs: () -> List<ai.antigem.domain.model.ChatMessage>,
        prevCount: Int
    ): String {
        val deadline = System.currentTimeMillis() + REPLY_TIMEOUT_MS
        var sawRunning = false
        var lastText = ""
        var stableTicks = 0
        while (System.currentTimeMillis() < deadline) {
            delay(140)
            val running = isRunning()
            if (running) sawRunning = true
            val list = assistantMsgs()
            if (list.size > prevCount) {
                val cur = JarvisText.reply(list.last().content).text.trim()
                if (!running && cur.isNotBlank()) return cur
                if (cur.isNotBlank() && cur == lastText) {
                    stableTicks++
                    if (!running || stableTicks >= 2) return cur
                } else {
                    lastText = cur
                    stableTicks = 0
                }
            } else if (sawRunning && !running) {
                break
            }
        }
        return lastText.ifBlank { error("Timed out waiting for reply") }
    }

    // ------------------------------------------------------------------ FREE natural voice (Google TTS MP3) + offline fallback

    private fun cleanForSpeech(raw: String): String = raw
        .replace(Regex("```[\\s\\S]*?```"), " ")
        .replace(Regex("[*_`#>~\\[\\]]+"), "")
        .replace(Regex("https?://\\S+"), " ")
        // Drop emoji / symbol surrogates so TTS doesn't pronounce emoji descriptions
        .replace(Regex("[\\x{1F300}-\\x{1FAFF}\\x{2600}-\\x{27BF}]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun splitChunks(text: String): List<String> {
        if (text.length <= TTS_CHUNK_CHARS) return listOf(text)
        val out = mutableListOf<String>()
        var idx = 0
        while (idx < text.length) {
            var end = minOf(idx + TTS_CHUNK_CHARS, text.length)
            if (end < text.length) {
                val punct = text.lastIndexOfAny(charArrayOf('.', '!', '?', '।', ','), end - 1)
                val space = text.lastIndexOf(' ', end)
                if (punct > idx + TTS_CHUNK_CHARS / 2) end = punct + 1
                else if (space > idx + TTS_CHUNK_CHARS / 2) end = space
            }
            val part = text.substring(idx, end).trim()
            if (part.isNotEmpty()) out.add(part)
            idx = end
        }
        return out
    }

    private suspend fun speak(rawText: String, settings: PetSettings, setPhase: Boolean) {
        val clean = cleanForSpeech(rawText)
        if (clean.isBlank()) return
        if (setPhase) _phase.value = Phase.SPEAKING
        requestFocus()
        try {
            val effectivePitch = if (wakeMaleMode) 0.88f else settings.voicePitch
            val engine = settings.voiceEngine
            val preferHindi = engine != VOICE_EN_IN
            if (engine == VOICE_READ_ALOUD) {
                val ok = speakReadAloud(clean, settings.copy(voicePitch = effectivePitch))
                if (ok) return
                Log.w(TAG, "Read Aloud TTS (S3 Pro / active) failed; falling back to free natural voice")
            } else if (engine == VOICE_JARVIS) {
                val ctx = app
                if (ctx != null) {
                    JarvisPreferences.init(ctx)
                    JarvisVoice.init(ctx)
                    JarvisVoice.speak(clean, wait = true)
                    if (JarvisVoice.lastError.value == null) return
                    Log.w(TAG, "JarvisVoice error (${JarvisVoice.lastError.value}); falling back to offline TTS")
                }
            } else if (engine == VOICE_CUSTOM_OPENAI) {
                val ok = speakCustomOpenAi(clean, settings.copy(voicePitch = effectivePitch))
                if (ok) return
                Log.w(TAG, "Custom OpenAI-compatible TTS failed; falling back to free natural voice")
            }
            if (engine != VOICE_DEVICE) {
                val lang = if (engine == VOICE_EN_IN) "en-IN" else "hi"
                val ok = speakOnlineNatural(clean, lang, effectivePitch, settings.voiceRate)
                if (ok) return
                Log.w(TAG, "Online TTS failed; falling back to offline Android TTS")
            }
            speakDeviceFallback(clean, effectivePitch, settings.voiceRate, preferHindi)
        } finally {
            abandonFocus()
            if (setPhase && _phase.value == Phase.SPEAKING) _phase.value = Phase.IDLE
        }
    }

    private suspend fun speakReadAloud(text: String, settings: PetSettings): Boolean {
        val ctx = app ?: return false
        val profiles = VoiceProfiles.chat(ctx)
        val profile = profiles.current.value
        if (profile.provider == VoiceProvider.DEVICE) return false
        for (chunk in splitChunks(text)) {
            val mp3 = runCatching {
                SpeechApi.synthesize(
                    profiles = profiles,
                    p = profile,
                    text = chunk,
                    rate = settings.voiceRate.coerceIn(0.5f, 2.0f),
                    pitch = settings.voicePitch
                )
            }.onFailure {
                Log.w(TAG, "Read Aloud TTS (${profile.provider.id}/${profile.modelId}) failed: ${it.message}")
            }.getOrNull() ?: return false
            if (mp3.size < 256) return false
            val played = playMp3Bytes(ctx, mp3, 1.0f, 1.0f)
            if (!played) return false
        }
        return true
    }

    private suspend fun speakCustomOpenAi(text: String, settings: PetSettings): Boolean {
        val ctx = app ?: return false
        val baseUrl = settings.customTtsUrl.trim().trimEnd('/')
        if (baseUrl.isBlank()) return false
        val endpoint = if (baseUrl.endsWith("/audio/speech")) baseUrl else "$baseUrl/audio/speech"
        val apiKey = getCustomTtsKey(ctx)
        val mp3 = withContext(Dispatchers.IO) {
            runCatching {
                val payload = JSONObject().apply {
                    put("model", settings.customTtsModel.ifBlank { "tts-1" })
                    put("input", text)
                    put("voice", settings.customTtsVoice.ifBlank { "nova" })
                    put("speed", settings.voiceRate.coerceIn(0.5f, 2.0f).toDouble())
                    put("response_format", "mp3")
                }.toString()
                val reqBuilder = Request.Builder()
                    .url(endpoint)
                    .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                if (apiKey.isNotBlank()) reqBuilder.header("Authorization", "Bearer $apiKey")
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        Log.w(TAG, "Custom TTS HTTP ${resp.code}")
                        return@runCatching null
                    }
                    val bytes = resp.body?.bytes() ?: return@runCatching null
                    if (bytes.size < 256) null else bytes
                }
            }.onFailure { Log.w(TAG, "Custom TTS failed: ${it.message}") }.getOrNull()
        } ?: return false
        return playMp3Bytes(ctx, mp3, settings.voicePitch, 1.0f)
    }

    private suspend fun speakOnlineNatural(text: String, lang: String, pitch: Float, rate: Float): Boolean {
        val ctx = app ?: return false
        for (chunk in splitChunks(text)) {
            val mp3 = withContext(Dispatchers.IO) { fetchGoogleTtsMp3(chunk, lang) } ?: return false
            val played = playMp3Bytes(ctx, mp3, pitch, rate)
            if (!played) return false
        }
        return true
    }

    private fun fetchGoogleTtsMp3(text: String, lang: String): ByteArray? {
        return runCatching {
            val q = URLEncoder.encode(text, "UTF-8")
            val url = "https://translate.googleapis.com/translate_tts?ie=UTF-8&client=tw-ob&tl=$lang&q=$q"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bytes = resp.body?.bytes() ?: return null
                if (bytes.size < 256) return null
                bytes
            }
        }.onFailure { Log.w(TAG, "Google TTS fetch failed: ${it.message}") }.getOrNull()
    }

    private suspend fun playMp3Bytes(ctx: Context, bytes: ByteArray, pitch: Float, rate: Float): Boolean {
        val f = withContext(Dispatchers.IO) {
            File.createTempFile("pet_tts_", ".mp3", ctx.cacheDir).apply { writeBytes(bytes) }
        }
        tempAudioFile = f
        val done = CompletableDeferred<Boolean>()
        return try {
            withContext(Dispatchers.Main) {
                val player = MediaPlayer()
                activePlayer = player
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                player.setOnCompletionListener { done.complete(true) }
                player.setOnErrorListener { _, what, extra ->
                    Log.w(TAG, "MediaPlayer error: what=$what extra=$extra")
                    done.complete(false)
                    true
                }
                player.setDataSource(f.absolutePath)
                player.prepare()
                runCatching {
                    if (Build.VERSION.SDK_INT >= 23) {
                        val params = player.playbackParams
                        params.pitch = pitch.coerceIn(0.7f, 1.8f)
                        params.speed = rate.coerceIn(0.7f, 1.6f)
                        player.playbackParams = params
                    }
                }
                player.start()
            }
            withTimeoutOrNull(25_000L) { done.await() } ?: false
        } catch (e: Exception) {
            Log.w(TAG, "playMp3Bytes failed: ${e.message}")
            false
        } finally {
            runCatching { activePlayer?.release() }
            activePlayer = null
            runCatching { f.delete() }
            tempAudioFile = null
        }
    }

    // ------------------------------------------------------------------ reliable offline Android TTS engine & fallback

    private suspend fun ensureTts(): TextToSpeech? {
        val ctx = app ?: return null
        tts?.let { if (ttsReady?.isCompleted == true) return it }
        val ready = ttsReady ?: CompletableDeferred<Boolean>().also { d ->
            ttsReady = d
            withContext(Dispatchers.Main) {
                tts = TextToSpeech(ctx) { status -> d.complete(status == TextToSpeech.SUCCESS) }
            }
        }
        val ok = withTimeoutOrNull(6_000L) { ready.await() } ?: false
        val engine = tts
        if (!ok || engine == null) {
            runCatching { engine?.shutdown() }
            ttsReady = null
            tts = null
            return null
        }
        withContext(Dispatchers.Main) {
            runCatching {
                engine.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
            }
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { finishUtterance(utteranceId) }
                @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) { finishUtterance(utteranceId) }
                override fun onError(utteranceId: String?, errorCode: Int) { finishUtterance(utteranceId) }
                override fun onStop(utteranceId: String?, interrupted: Boolean) { finishUtterance(utteranceId) }
            })
        }
        return engine
    }

    private fun finishUtterance(id: String?) {
        val done = synchronized(ttsWaiters) { ttsWaiters.remove(id) }
        done?.complete(Unit)
    }

    private suspend fun speakDeviceFallback(text: String, pitch: Float, rate: Float, preferHindi: Boolean): Boolean {
        val engine = ensureTts() ?: return false
        withContext(Dispatchers.Main) {
            runCatching {
                engine.setPitch(pitch.coerceIn(0.6f, 1.8f))
                engine.setSpeechRate(rate.coerceIn(0.5f, 2.0f))
                val primary = Locale.forLanguageTag(if (preferHindi) "hi-IN" else "en-IN")
                val r1 = engine.setLanguage(primary)
                if (r1 == TextToSpeech.LANG_MISSING_DATA || r1 == TextToSpeech.LANG_NOT_SUPPORTED) {
                    val r2 = engine.setLanguage(Locale.forLanguageTag("en-IN"))
                    if (r2 == TextToSpeech.LANG_MISSING_DATA || r2 == TextToSpeech.LANG_NOT_SUPPORTED) {
                        engine.setLanguage(Locale.getDefault())
                    }
                }
            }
        }
        for (chunk in splitChunks(text)) {
            val id = "pet_${System.nanoTime()}"
            val done = CompletableDeferred<Unit>()
            synchronized(ttsWaiters) { ttsWaiters[id] = done }
            try {
                val res = withContext(Dispatchers.Main) {
                    engine.speak(chunk, TextToSpeech.QUEUE_FLUSH, null, id)
                }
                if (res != TextToSpeech.SUCCESS) {
                    withContext(Dispatchers.Main) { runCatching { engine.shutdown() } }
                    tts = null
                    ttsReady = null
                    return false
                }
                val started = System.currentTimeMillis()
                val cap = 15_000L + (chunk.length * 140L / rate.coerceIn(0.5f, 2.0f)).toLong()
                var silentFor = 0
                while (true) {
                    if (withTimeoutOrNull(800L) { done.await() } != null) break
                    val talking = runCatching { engine.isSpeaking }.getOrDefault(false)
                    silentFor = if (talking) 0 else silentFor + 1
                    val elapsed = System.currentTimeMillis() - started
                    if (silentFor >= 3 && elapsed > 3000L) break
                    if (elapsed > cap) {
                        runCatching { engine.stop() }
                        break
                    }
                }
            } finally {
                synchronized(ttsWaiters) { ttsWaiters.remove(id) }
            }
        }
        return true
    }

    private fun requestFocus() {
        val am = app?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= 26) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    ).build()
                focusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            }
        }
    }

    private fun abandonFocus() {
        val am = app?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= 26) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
                focusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
        }
    }
}
