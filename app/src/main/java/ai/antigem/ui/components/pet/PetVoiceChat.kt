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
import ai.antigem.data.automation.AndroidAutomation
import ai.antigem.data.daemon.IdeDaemonManager
import ai.antigem.data.jarvis.AndroidSpeechTranscriber
import ai.antigem.data.jarvis.JarvisController
import ai.antigem.data.jarvis.JarvisLauncher
import ai.antigem.data.jarvis.JarvisPreferences
import ai.antigem.data.jarvis.JarvisText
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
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
    private const val REPLY_TIMEOUT_MS = 40_000L
    private const val TTS_CHUNK_CHARS = 165

    const val VOICE_HINDI = "hi"
    const val VOICE_EN_IN = "en-IN"
    const val VOICE_CUSTOM_OPENAI = "openai_custom"
    const val VOICE_DEVICE = "device"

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

    /** Live captions visibility on the pet during an active Antigravity Voice Call (double-tap toggles). */
    private val _callCaptionsVisible = MutableStateFlow(true)
    val callCaptionsVisible: StateFlow<Boolean> = _callCaptionsVisible.asStateFlow()

    /** Set by dual wake words: "Hey Reet" -> false (female), "Hey Jarvis" -> true (male). */
    @Volatile private var wakeMaleMode = false
    private var completionsWatching = false
    private var liveCallWatching = false
    private var lastHandledCallLineKey = -1L

    private var transcriber: AndroidSpeechTranscriber? = null
    private var activeJob: Job? = null
    private var bubbleClearJob: Job? = null

    // Free natural TTS HTTP client + active MediaPlayer (guaranteed USAGE_MEDIA loudness!)
    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
    @Volatile private var activePlayer: MediaPlayer? = null
    private var tempAudioFile: File? = null

    // Offline fallback Android TTS (fixed: USAGE_MEDIA + Main thread config)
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
        }
    }

    /** Shows a proactive greeting/message on the pet bubble and optionally speaks it aloud. */
    fun showExternalMessage(msg: String, speakIt: Boolean, settings: PetSettings) {
        scope.launch {
            if (speakIt) {
                _phase.value = Phase.SPEAKING
                showBubble(msg)
                speak(msg, settings.copy(voiceEnabled = true), setPhase = false)
                _phase.value = Phase.IDLE
                showBubble(msg, 5500L)
            } else {
                showBubble(msg, 6000L)
            }
        }
    }

    /** Watches completed user lines during an active Live Call so spoken commands control the phone live! */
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
                if (!settings.liveCallControl || !AndroidAutomation.isServiceRunning()) return@collect

                val done = runCatching { tryQuickAccessibilityCommand(ctx, lastUser.text) }.getOrNull()
                if (done != null) {
                    showBubble("✓ $done", 2800L)
                }
            }
        }
    }

    /** Called by dual wake words ("Hey Reet" female / "Hey Jarvis" male). */
    fun setWakePersona(isMale: Boolean) {
        wakeMaleMode = isMale
        showBubble(if (isMale) "Jarvis ready! Bolo sir." else "Haan Tittu! Reet sun rahi hai.", 2800L)
    }

    /** Double-tap during an active Live Call toggles live captions ON/OFF. */
    fun toggleCallCaptions(): Boolean {
        val next = !_callCaptionsVisible.value
        _callCaptionsVisible.value = next
        return next
    }

    /** Turns on/off dual wake words ("Hey Reet" female + "Hey Jarvis" male) using Jarvis's listener. */
    fun setDualWakeWords(context: Context, enabled: Boolean) {
        JarvisPreferences.init(context.applicationContext)
        if (enabled) {
            JarvisPreferences.enabled.set(true)
            JarvisPreferences.voiceAssistant.set(true)
            JarvisPreferences.handsFree.set(true)
            JarvisPreferences.hotword.set("phrase")
            JarvisPreferences.wakeMatch.set("name")
            if (!JarvisPreferences.wakePhrase.value.contains("reet", ignoreCase = true)) {
                JarvisPreferences.wakePhrase.set("hey reet, hey jarvis")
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

    /** Listens for completed Antigravity / agent tasks: announces aloud and optionally starts a Live Call. */
    private fun startCompletionWatcher(ctx: Context) {
        scope.launch {
            ChatCompletionMonitor.events.collect { conv ->
                val rawJson = runCatching { AuthPreferences(ctx).petSettingsJson.first() }.getOrDefault("")
                val settings = PetSettings.fromJson(rawJson)
                if (!settings.autoAnnounceDone && !settings.autoCallOnDone) return@collect
                val label = conv.title.takeIf { it.isNotBlank() && it != "New Chat" } ?: "Task"
                if (settings.autoCallOnDone && !AgyVoiceCall.state.value.inCall) {
                    showBubble("Tittu! $label complete! Call laga rahi hoon...", 3500L)
                    startLiveCall(ctx)
                } else if (settings.autoAnnounceDone) {
                    val msg = "Tittu! $label wala kaam pura ho gaya!"
                    if (settings.voiceEnabled) {
                        _phase.value = Phase.SPEAKING
                        showBubble(msg)
                        speak(msg, settings, setPhase = false)
                        _phase.value = Phase.IDLE
                        showBubble(msg, 4500L)
                    } else {
                        showBubble(msg, 5000L)
                    }
                }
            }
        }
    }

    fun updateVm(vm: ChatViewModel?) {
        if (vm != null) vmRef = vm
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

    /** Clears saved pet chat id so the next message starts fresh with the Reet / Tittu persona. */
    fun resetPetChat() {
        prefs?.edit()?.remove(KEY_CHAT_ID)?.remove(KEY_CHAT_AGENT)?.apply()
    }

    fun isAccessibilityReady(): Boolean = AndroidAutomation.isServiceRunning()

    fun openAccessibilitySettings(context: Context) {
        AndroidAutomation.openAccessibilitySettings(context)
    }

    /** Launches the app's built-in Antigravity Live two-way Voice Call right away (in-app or over other apps). */
    fun startLiveCall(context: Context, onNeedSetup: (() -> Unit)? = null) {
        stopAll(clearBubble = true)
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

    fun stopAll(clearBubble: Boolean = true) {
        activeJob?.cancel()
        activeJob = null
        runCatching { transcriber?.stopTranscriptionSession() }
        transcriber = null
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

    private fun showBubble(text: String, autoClearMs: Long = 0L) {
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
        showBubble("Sun raha hoon... 🎧")
        val stt = AndroidSpeechTranscriber(ctx, AndroidSpeechTranscriber.Mode.DICTATION) { "hi-IN" }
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
        if (ctx != null && settings.voiceControl && AndroidAutomation.isServiceRunning()) {
            val quickReply = tryQuickAccessibilityCommand(ctx, userText)
            if (quickReply != null) {
                replyAndSpeak(quickReply, settings)
                return
            }
        }
        // Connect ALL Jarvis tools/functions when Jarvis Brain is enabled & attached
        if (settings.useJarvisBrain && JarvisController.isAttached && JarvisPreferences.enabled.value) {
            showBubble("Jarvis se karwa rahi hoon... ✨", 3000L)
            runCatching { JarvisController.submitText(userText) }
                .onSuccess { return }
                .onFailure { Log.w(TAG, "Jarvis handoff failed, using pet brain: ${it.message}") }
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
            speak(bubbleDisplay, settings, setPhase = false)
            _phase.value = Phase.IDLE
            showBubble(bubbleDisplay, 4200L)
        } else {
            _phase.value = Phase.IDLE
            showBubble(bubbleDisplay, 5500L)
        }
    }

    // ------------------------------------------------------------------ connected AI agent

    private fun pickAgent(): AgentKind? {
        val vm = vmRef ?: return null
        val enabled = vm.enabledAgents.value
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

    private fun shouldAttachScreen(userText: String): Boolean {
        val t = userText.lowercase(Locale.ROOT)
        return Regex("(screen|dikh|padho|read|tap|click|scroll|button|ye kya|kya hai|open|dabao|type|likho)").containsMatchIn(t)
    }

    private fun personaHeader(name: String, allowActions: Boolean): String {
        val base = "Your name is Reet (also known as $name), a cute, warm, playful AI pet buddy living on the user's Android screen. " +
            "Always warmly call the user 'Tittu'. " +
            "Reply FAST in natural sweet Hinglish (Roman Hindi + English) in ONLY 1 short cute sentence (under 20 words). " +
            "No markdown, no code blocks, no emojis overload, because your reply will be spoken out loud."
        return if (!allowActions) base else {
            "$base If Tittu asks to control the screen (tap/scroll/back/home/open app/type), append ONE action tag at the very end like: " +
                "[[ACTION:{\"name\":\"android_tap\",\"args\":{\"element_id\":\"e5\"}}]] or android_scroll / android_global_action / android_launch_app / android_type_text."
        }
    }

    private suspend fun askAgentAndReply(userText: String, settings: PetSettings) {
        val name = settings.displayName()
        _phase.value = Phase.THINKING
        showBubble("Soch raha hoon... 💭")

        val agent = pickAgent()
        val vm = vmRef
        val ctx = app
        if (agent == null || vm == null || ctx == null) {
            replyAndSpeak("Pehle app mein ek AI agent enable karo!", settings)
            return
        }

        val canControl = settings.voiceControl && AndroidAutomation.isServiceRunning()
        val phoneAwareness = if (settings.liveScreenWatch) {
            "\nPhone context: ${PetPhoneContext.compactSummary(ctx, settings)}"
        } else if (settings.tittuProfile.isNotBlank()) {
            "\nAbout Tittu: ${settings.tittuProfile.trim().take(500)}"
        } else ""
        val screenNote = if (canControl && shouldAttachScreen(userText)) {
            val summary = withContext(Dispatchers.IO) { compactScreenSummary(ctx) }
            if (summary.isNotBlank()) "\nCurrent screen UI: $summary" else ""
        } else ""

        val rawReply = runCatching {
            withContext(Dispatchers.IO) {
                sendAndAwaitReply(ctx, vm, agent, name, userText + phoneAwareness + screenNote, canControl)
            }
        }.getOrElse { e ->
            Log.w(TAG, "Pet AI error: ${e.message}")
            "Oops, abhi connect nahi ho paya! Phir se try karo."
        }

        // Parse & run optional [[ACTION:{...}]] returned by AI
        val actionMatch = Regex("""\[\[ACTION:(\{.*?\})\]\]""", RegexOption.DOT_MATCHES_ALL).find(rawReply)
        val cleanReply = rawReply.replace(Regex("""\[\[ACTION:\{.*?\}\]\]""", RegexOption.DOT_MATCHES_ALL), "").trim()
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
        allowActions: Boolean
    ): String {
        val appCtx = ctx.applicationContext as Application
        val sp = prefs
        val savedAgent = sp?.getString(KEY_CHAT_AGENT, null)
        var chatId = if (savedAgent == agent.name) sp.getString(KEY_CHAT_ID, null).orEmpty() else ""
        val isNewChat = chatId.isBlank()
        val outgoing = if (isNewChat) {
            PromptExpansion.hidden(personaHeader(name, allowActions)) + PromptExpansion.expand(userText)
        } else {
            PromptExpansion.expand(userText)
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
            delay(350)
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
            delay(250)
            val running = isRunning()
            if (running) sawRunning = true
            val list = assistantMsgs()
            if (list.size > prevCount) {
                val cur = JarvisText.reply(list.last().content).text.trim()
                if (!running && cur.isNotBlank()) return cur
                if (cur.isNotBlank() && cur == lastText) {
                    stableTicks++
                    if (!running || stableTicks >= 4) return cur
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
            if (engine == VOICE_CUSTOM_OPENAI) {
                val ok = speakCustomOpenAi(clean, settings.copy(voicePitch = effectivePitch))
                if (ok) return
                Log.w(TAG, "Custom OpenAI-compatible TTS failed; falling back to free natural TTS")
            }
            if (engine != VOICE_DEVICE) {
                val lang = if (engine == VOICE_EN_IN) "en-IN" else "hi"
                val ok = speakOnlineNatural(clean, lang, effectivePitch, settings.voiceRate)
                if (ok) return
                Log.w(TAG, "Online TTS failed; falling back to device TTS")
            }
            speakDeviceFallback(clean, effectivePitch, settings.voiceRate)
        } finally {
            abandonFocus()
            if (setPhase && _phase.value == Phase.SPEAKING) _phase.value = Phase.IDLE
        }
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

    // ------------------------------------------------------------------ fixed offline Android TTS fallback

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
        synchronized(ttsWaiters) { ttsWaiters.remove(id) }?.complete(Unit)
    }

    private suspend fun speakDeviceFallback(text: String, pitch: Float, rate: Float) {
        val engine = ensureTts() ?: return
        val id = "pet-" + System.nanoTime()
        val done = CompletableDeferred<Unit>()
        synchronized(ttsWaiters) { ttsWaiters[id] = done }
        try {
            val queued = withContext(Dispatchers.Main) {
                engine.setPitch(pitch.coerceIn(0.8f, 1.8f))
                engine.setSpeechRate(rate.coerceIn(0.7f, 1.6f))
                engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
            }
            if (queued != TextToSpeech.SUCCESS) {
                Log.w(TAG, "Device TTS speak failed: $queued")
                withContext(Dispatchers.Main) { runCatching { engine.shutdown() } }
                tts = null; ttsReady = null
                return
            }
            withTimeoutOrNull(20_000L) { done.await() }
        } finally {
            synchronized(ttsWaiters) { ttsWaiters.remove(id) }
        }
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
