package ai.antigem.ui.components.pet

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.content.ContextCompat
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
import ai.antigem.data.daemon.IdeDaemonManager
import ai.antigem.data.jarvis.AndroidSpeechTranscriber
import ai.antigem.data.jarvis.JarvisController
import ai.antigem.data.jarvis.JarvisPreferences
import ai.antigem.data.jarvis.JarvisText
import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.data.remote.AgyHubClient
import ai.antigem.data.remote.PromptExpansion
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID

/**
 * Gives the floating pet a cute voice and connects it to one of the app's already-configured AI agents
 * (reusing the Jarvis/active agent with zero extra RAM and short, playful Hinglish replies).
 */
object PetVoiceChat {
    private const val TAG = "PetVoiceChat"
    private const val PREFS_NAME = "pet_voice_chat"
    private const val KEY_CHAT_ID = "chat_id"
    private const val KEY_CHAT_AGENT = "chat_agent"
    private const val REPLY_TIMEOUT_MS = 45_000L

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

    private var transcriber: AndroidSpeechTranscriber? = null
    private var activeJob: Job? = null
    private var bubbleClearJob: Job? = null

    // Dedicated lightweight TTS instance (separate from Jarvis so cute pitch/speed never clashes)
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
    }

    fun updateVm(vm: ChatViewModel?) {
        if (vm != null) vmRef = vm
    }

    fun hasMicPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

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
            showBubble("Mic permission de do pehle! 🎙️", 3500L)
            if (settings.voiceEnabled) {
                scope.launch { speakInternal("Mic permission de do pehle!", settings.voicePitch, settings.voiceRate, setPhase = false) }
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
        activeJob = scope.launch { askAgentAndReply(clean, settings) }
    }

    /** Speaks a short sample line from Settings → Pets so the user can preview pitch & speed. */
    fun testVoice(name: String, pitch: Float, rate: Float) {
        stopAll(clearBubble = false)
        activeJob = scope.launch {
            val line = "Hey! Main $name hoon, bolo kya help karun?"
            showBubble(line, 4000L)
            _phase.value = Phase.SPEAKING
            speakInternal(line, pitch, rate, setPhase = false)
            if (_phase.value == Phase.SPEAKING) _phase.value = Phase.IDLE
        }
    }

    fun stopAll(clearBubble: Boolean = true) {
        activeJob?.cancel()
        activeJob = null
        runCatching { transcriber?.stopTranscriptionSession() }
        transcriber = null
        runCatching { tts?.stop() }
        abandonFocus()
        _phase.value = Phase.IDLE
        if (clearBubble) {
            bubbleClearJob?.cancel()
            _bubbleText.value = ""
        }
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
                    activeJob = scope.launch { askAgentAndReply(clean, settings) }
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

    private fun personaPrompt(name: String, userText: String): String {
        val instr = "You are $name, a cute, warm, playful tiny floating AI pet buddy living on the user's Android screen. " +
            "Reply in natural, sweet Hinglish (Roman Hindi + English) in ONLY 1 to 2 short cute sentences (under 30 words total). " +
            "No markdown, no code blocks, no bullet lists, because your reply will be spoken out loud in a cute voice."
        return PromptExpansion.hidden(instr) + PromptExpansion.expand(userText)
    }

    private suspend fun askAgentAndReply(userText: String, settings: PetSettings) {
        val name = settings.displayName()
        _phase.value = Phase.THINKING
        showBubble("Soch raha hoon... 💭")

        val agent = pickAgent()
        val vm = vmRef
        val ctx = app
        if (agent == null || vm == null || ctx == null) {
            val msg = "Pehle app mein ek AI agent enable karo! ✨"
            _phase.value = Phase.IDLE
            showBubble(msg, 4500L)
            if (settings.voiceEnabled) speakInternal(msg, settings.voicePitch, settings.voiceRate, setPhase = true)
            return
        }

        val reply = runCatching {
            withContext(Dispatchers.IO) {
                sendAndAwaitReply(ctx, vm, agent, name, userText)
            }
        }.getOrElse { e ->
            Log.w(TAG, "Pet AI error: ${e.message}")
            "Oops, abhi connect nahi ho paya! Phir se try karo 🥺"
        }

        val spoken = cleanForSpeech(reply).ifBlank { "Hmm, samajh gaya! 😊" }
        val bubbleDisplay = reply.trim().take(200).ifBlank { spoken }

        if (settings.voiceEnabled) {
            _phase.value = Phase.SPEAKING
            showBubble(bubbleDisplay)
            speakInternal(spoken, settings.voicePitch, settings.voiceRate, setPhase = false)
            _phase.value = Phase.IDLE
            showBubble(bubbleDisplay, 4200L)
        } else {
            _phase.value = Phase.IDLE
            showBubble(bubbleDisplay, 6000L)
        }
    }

    private suspend fun sendAndAwaitReply(
        ctx: Context,
        vm: ChatViewModel,
        agent: AgentKind,
        name: String,
        userText: String
    ): String {
        val appCtx = ctx.applicationContext as android.app.Application
        val sp = prefs
        val savedAgent = sp?.getString(KEY_CHAT_AGENT, null)
        var chatId = if (savedAgent == agent.name) sp.getString(KEY_CHAT_ID, null).orEmpty() else ""
        val isNewChat = chatId.isBlank()
        val outgoing = if (isNewChat) personaPrompt(name, userText) else PromptExpansion.expand(userText)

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
                    delay(200)
                    chatId = b.currentConversation.value?.id ?: error("Could not create chat")
                    JarvisPreferences.modelId.value.takeIf { JarvisPreferences.agentKind == AgentKind.CLAUDE && it.isNotBlank() }
                        ?.let { b.selectModel(it) }
                    sp?.edit()?.putString(KEY_CHAT_ID, chatId)?.putString(KEY_CHAT_AGENT, agent.name)?.apply()
                } else if (b.currentConversation.value?.id != chatId) {
                    b.selectConversation(chatId)
                    delay(700)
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
                    delay(200)
                    chatId = b.currentConversation.value?.id ?: error("Could not create chat")
                    JarvisPreferences.modelId.value.takeIf { JarvisPreferences.agentKind == AgentKind.OPENCODE && it.isNotBlank() }
                        ?.let { b.selectModel(it) }
                    sp?.edit()?.putString(KEY_CHAT_ID, chatId)?.putString(KEY_CHAT_AGENT, agent.name)?.apply()
                } else if (b.currentConversation.value?.id != chatId) {
                    b.selectConversation(chatId)
                    delay(700)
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
                    delay(700)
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
                    delay(700)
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
            delay(750)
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
            delay(450)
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

    // ------------------------------------------------------------------ cute TTS

    private fun cleanForSpeech(raw: String): String = raw
        .replace(Regex("```[\\s\\S]*?```"), " ")
        .replace(Regex("[*_`#>~]+"), "")
        .replace(Regex("https?://\\S+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    private suspend fun ensureTts(): TextToSpeech? {
        val ctx = app ?: return null
        tts?.let { if (ttsReady?.isCompleted == true) return it }
        val ready = ttsReady ?: CompletableDeferred<Boolean>().also { d ->
            ttsReady = d
            withContext(Dispatchers.Main) {
                tts = TextToSpeech(ctx) { status -> d.complete(status == TextToSpeech.SUCCESS) }
            }
        }
        val ok = ready.await()
        val engine = tts
        if (!ok || engine == null) {
            ttsReady = null
            tts = null
            return null
        }
        // Prefer an Indian/Hindi or English-India voice for natural Hinglish pronunciation
        runCatching {
            val voices = engine.voices.orEmpty()
            val chosen = voices.firstOrNull {
                val l = it.locale
                l.country.equals("IN", ignoreCase = true) && it.name.contains("female", ignoreCase = true)
            } ?: voices.firstOrNull {
                it.locale.language.equals("hi", ignoreCase = true) && it.locale.country.equals("IN", ignoreCase = true)
            } ?: voices.firstOrNull {
                it.locale.language.equals("en", ignoreCase = true) && it.locale.country.equals("IN", ignoreCase = true)
            }
            if (chosen != null) engine.voice = chosen
            else engine.language = Locale.forLanguageTag("en-IN")
        }
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { finishUtterance(utteranceId) }
            @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) { finishUtterance(utteranceId) }
            override fun onError(utteranceId: String?, errorCode: Int) { finishUtterance(utteranceId) }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { finishUtterance(utteranceId) }
        })
        return engine
    }

    private fun finishUtterance(id: String?) {
        synchronized(ttsWaiters) { ttsWaiters.remove(id) }?.complete(Unit)
    }

    private suspend fun speakInternal(text: String, pitch: Float, rate: Float, setPhase: Boolean) {
        val clean = cleanForSpeech(text)
        if (clean.isBlank()) return
        val engine = ensureTts() ?: return
        requestFocus()
        if (setPhase) _phase.value = Phase.SPEAKING
        withContext(Dispatchers.Main) {
            engine.setPitch(pitch.coerceIn(0.8f, 1.8f))
            engine.setSpeechRate(rate.coerceIn(0.7f, 1.6f))
        }
        val id = "pet-" + System.nanoTime()
        val done = CompletableDeferred<Unit>()
        synchronized(ttsWaiters) { ttsWaiters[id] = done }
        try {
            val queued = withContext(Dispatchers.Main) { engine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, id) }
            if (queued != TextToSpeech.SUCCESS) {
                withContext(Dispatchers.Main) { runCatching { engine.shutdown() } }
                tts = null; ttsReady = null
                return
            }
            withTimeoutOrNull(25_000L) { done.await() }
        } finally {
            synchronized(ttsWaiters) { ttsWaiters.remove(id) }
            abandonFocus()
            if (setPhase && _phase.value == Phase.SPEAKING) _phase.value = Phase.IDLE
        }
    }

    private fun requestFocus() {
        val am = app?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= 26) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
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
