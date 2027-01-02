package ai.antigem.ui.components.pet

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import ai.antigem.data.privatespace.PrivateSpace
import ai.antigem.data.voice.AgyVoiceCallService
import ai.antigem.data.voice.AgyVoicePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Direct Gemini Live API (BidiGenerateContent WebSocket) voice-call engine for the Floating Pet.
 *
 * Replaces Antigravity Live Call inside the Pet when [PetSettings.petLiveProvider] is
 * [PetSettings.LIVE_GEMINI] (default). Streams 16 kHz PCM mono microphone audio up and plays
 * 24 kHz PCM mono speech back with barge-in interruption, live captions, speaker routing, and
 * optional throttled JPEG frames from [PetLiveScreenShare].
 */
object PetGeminiLive {
    private const val TAG = "PetGeminiLive"
    private const val WS_BASE =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    private const val MIC_RATE = 16_000
    private const val MIC_CHUNK_SAMPLES = 640 // 40 ms
    private const val OUT_RATE = 24_000
    private const val MAX_CAPTION_CHARS = 180
    private const val MAX_RECONNECT_ATTEMPTS = 3
    private val RECONNECT_BACKOFF_MS = longArrayOf(1_500L, 3_000L, 6_000L)
    private const val SPEAKING_SETTLE_MS = 280L

    const val DEFAULT_MODEL = "gemini-2.5-flash-native-audio-preview-12-2025"
    const val DEFAULT_VOICE = "Aoede"

    val MODEL_PRESETS: List<Pair<String, String>> = listOf(
        "2.5 Native Audio" to "gemini-2.5-flash-native-audio-preview-12-2025",
        "2.5 Flash Live" to "gemini-live-2.5-flash-preview",
        "2.0 Flash Live" to "gemini-2.0-flash-live-001",
        "Gemini Live 1" to "gemini-live-1"
    )

    val VOICES: List<String> = listOf(
        "Aoede", "Kore", "Leda", "Zephyr", "Puck", "Charon", "Fenrir", "Orus"
    )

    enum class Phase { IDLE, CONNECTING, LIVE, FAILED }
    enum class Role { USER, AGENT }

    data class State(
        val phase: Phase = Phase.IDLE,
        val model: String = DEFAULT_MODEL,
        val voice: String = DEFAULT_VOICE,
        val muted: Boolean = false,
        val speakerOn: Boolean = true,
        val agentSpeaking: Boolean = false,
        val statusText: String = "",
        val error: String? = null,
        val captionRole: Role = Role.AGENT,
        val captionText: String = "",
        val lastCompletedUserText: String = "",
        val lastCompletedUserSeq: Long = 0L,
        val activeToolLabel: String = "",
        val toolCallCount: Int = 0,
        val reconnectAttempt: Int = 0
    ) {
        val active: Boolean get() = phase != Phase.IDLE
        val inCall: Boolean get() = phase == Phase.CONNECTING || phase == Phase.LIVE
    }

    private data class AudioChunk(val gen: Long, val pcm: ByteArray)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS) // WebSocket stays open
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private class Session(
        val context: Context,
        val model: String,
        val voice: String,
        val apiKey: String,
        val settings: PetSettings
    ) {
        @Volatile var ws: WebSocket? = null
        @Volatile var closed = false
        @Volatile var reconnecting = false
        @Volatile var resumptionHandle: String? = null
        @Volatile var reconnectAttempt = 0
        val setupComplete = AtomicBoolean(false)
        val muted = AtomicBoolean(false)
        val playbackLock = Any()
        val playbackGen = AtomicLong(0L)
        val lastAudioEnqueuedAtMs = AtomicLong(0L)
        val playbackQueue = LinkedBlockingQueue<AudioChunk>(400)
        val toolJobs = ConcurrentHashMap<String, Job>()
        val activeToolNames = ConcurrentHashMap<String, String>()
        var micJob: Job? = null
        var playThread: Thread? = null
        var screenJob: Job? = null
        var reconnectJob: Job? = null
        var settleJob: Job? = null
        var audioTrack: AudioTrack? = null
        var prevAudioMode: Int = AudioManager.MODE_NORMAL
        var prevSpeakerOn: Boolean = false
        val userBuf = StringBuilder()
        val agentBuf = StringBuilder()
        var userSeq = 0L
    }

    @Volatile private var current: Session? = null

    fun start(
        context: Context,
        settings: PetSettings,
        onNeedSetup: (() -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        AgyVoicePreferences.init(appCtx)

        if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            _state.value = State(
                phase = Phase.FAILED,
                error = "Mic permission required for Gemini Live"
            )
            PetVoiceChat.showBubble("Mic permission de do pehle! 🎙️", 3500L)
            onNeedSetup?.invoke()
            return
        }

        val apiKey = PetVoiceChat.getGeminiLiveKey(appCtx).trim()
        if (apiKey.isBlank()) {
            _state.value = State(
                phase = Phase.FAILED,
                error = "Set Gemini API Key in Settings → Pets"
            )
            PetVoiceChat.showBubble("Set Gemini API key in Settings → Pets", 4200L)
            onNeedSetup?.invoke()
            return
        }

        val model = settings.geminiLiveModel.trim().ifBlank { DEFAULT_MODEL }
            .removePrefix("models/")
        val voice = settings.geminiLiveVoice.trim().ifBlank { DEFAULT_VOICE }
        val speaker = AgyVoicePreferences.speaker.value

        end()

        val s = Session(appCtx, model, voice, apiKey, settings)
        current = s
        _state.value = State(
            phase = Phase.CONNECTING,
            model = model,
            voice = voice,
            muted = false,
            speakerOn = speaker,
            statusText = "Connecting Gemini Live…",
            captionRole = Role.AGENT,
            captionText = ""
        )

        runCatching { AgyVoiceCallService.startForGemini(appCtx) }
            .onFailure { Log.w(TAG, "foreground service start failed: ${it.message}") }

        applyAudioRouting(s, speaker)
        startPlaybackLoop(s)
        openSocket(s)
    }

    private fun openSocket(s: Session) {
        if (current !== s || s.closed) return
        s.setupComplete.set(false)
        val encodedKey = URLEncoder.encode(s.apiKey, "UTF-8")
        val url = "$WS_BASE?key=$encodedKey"
        val req = Request.Builder().url(url).build()
        s.ws = httpClient.newWebSocket(req, LiveListener(s))
    }

    /** Sends a typed/programmatic user turn into the active Gemini Live session. */
    fun sendUserText(text: String): Boolean {
        val clean = text.trim()
        val s = current ?: return false
        if (clean.isEmpty() || s.closed || !s.setupComplete.get()) return false
        val ws = s.ws ?: return false
        val payload = JSONObject().put(
            "clientContent",
            JSONObject()
                .put(
                    "turns",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", clean)))
                    )
                )
                .put("turnComplete", true)
        ).toString()
        return runCatching { ws.send(payload) }.getOrDefault(false)
    }

    fun end() {
        val s = current ?: run {
            if (_state.value.active) _state.value = State()
            return
        }
        current = null
        teardown(s)
        _state.value = State()
    }

    fun clearError() {
        if (_state.value.phase == Phase.FAILED) {
            _state.value = State()
        }
    }

    fun toggleMute(): Boolean {
        val s = current ?: return false
        val next = !s.muted.get()
        s.muted.set(next)
        _state.update { it.copy(muted = next) }
        return next
    }

    fun toggleSpeaker(): Boolean {
        val s = current
        val next = !_state.value.speakerOn
        AgyVoicePreferences.setSpeaker(next)
        _state.update { it.copy(speakerOn = next) }
        if (s != null) applySpeaker(s.context, next)
        return next
    }

    fun audioChip(): Pair<String, String> =
        if (_state.value.speakerOn) "🔊" to "Speaker" else "📱" to "Phone"

    private fun fail(s: Session, message: String) {
        if (current !== s) return
        current = null
        teardown(s)
        _state.value = State(
            phase = Phase.FAILED,
            model = s.model,
            voice = s.voice,
            error = message.take(180)
        )
    }

    private fun scheduleReconnect(s: Session, reason: String) {
        if (current !== s || s.closed || s.reconnecting) return
        if (s.reconnectAttempt >= MAX_RECONNECT_ATTEMPTS) {
            fail(s, reason)
            return
        }
        s.reconnecting = true
        s.reconnectAttempt += 1
        val attempt = s.reconnectAttempt
        val waitMs = RECONNECT_BACKOFF_MS[(attempt - 1).coerceIn(0, RECONNECT_BACKOFF_MS.lastIndex)]
        s.setupComplete.set(false)
        s.micJob?.cancel()
        s.micJob = null
        s.screenJob?.cancel()
        s.screenJob = null
        val oldWs = s.ws
        s.ws = null
        runCatching { oldWs?.close(1000, "Reconnecting") }

        _state.update {
            it.copy(
                phase = Phase.CONNECTING,
                reconnectAttempt = attempt,
                agentSpeaking = false,
                statusText = "Reconnecting ($attempt/$MAX_RECONNECT_ATTEMPTS)…"
            )
        }
        s.reconnectJob?.cancel()
        s.reconnectJob = scope.launch {
            delay(waitMs)
            if (current !== s || s.closed) return@launch
            s.reconnecting = false
            openSocket(s)
        }
    }

    private fun teardown(s: Session) {
        s.closed = true
        s.reconnecting = false
        s.reconnectJob?.cancel()
        s.reconnectJob = null
        s.settleJob?.cancel()
        s.settleJob = null
        s.micJob?.cancel()
        s.micJob = null
        s.screenJob?.cancel()
        s.screenJob = null
        s.toolJobs.values.forEach { it.cancel() }
        s.toolJobs.clear()
        s.activeToolNames.clear()
        s.playbackQueue.clear()
        val ws = s.ws
        s.ws = null
        runCatching { ws?.close(1000, "Call ended") }
        synchronized(s.playbackLock) {
            runCatching {
                s.audioTrack?.let { t ->
                    t.pause()
                    t.flush()
                    t.release()
                }
            }
            s.audioTrack = null
        }
        s.playThread?.interrupt()
        s.playThread = null
        restoreAudioRouting(s)
    }

    private fun buildSetupJson(s: Session): String {
        val systemText = PetGeminiLiveTools.buildSystemInstruction(s.context, s.settings)
        val resumption = JSONObject().apply {
            s.resumptionHandle?.takeIf { it.isNotBlank() }?.let { put("handle", it) }
        }
        return JSONObject().apply {
            put("setup", JSONObject().apply {
                put("model", "models/${s.model}")
                put("generationConfig", JSONObject().apply {
                    put("responseModalities", JSONArray().put("AUDIO"))
                    put("speechConfig", JSONObject().apply {
                        put("voiceConfig", JSONObject().apply {
                            put("prebuiltVoiceConfig", JSONObject().apply {
                                put("voiceName", s.voice)
                            })
                        })
                    })
                })
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemText)))
                })
                put("tools", PetGeminiLiveTools.toolsJson())
                put("sessionResumption", resumption)
                put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
                put("inputAudioTranscription", JSONObject())
                put("outputAudioTranscription", JSONObject())
            })
        }.toString()
    }

    private class LiveListener(private val s: Session) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (current !== s || s.closed || (s.ws != null && s.ws !== webSocket)) return
            val setup = buildSetupJson(s)
            val sent = webSocket.send(setup)
            if (!sent) {
                scheduleReconnect(s, "Failed to send Gemini Live setup")
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (current !== s || s.closed || s.ws !== webSocket) return
            handleServerJson(s, text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (current !== s || s.closed || s.ws !== webSocket) return
            handleServerJson(s, bytes.utf8())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, reason)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (current !== s || s.closed || (s.ws != null && s.ws !== webSocket)) return
            if (code == 1000 || reason.equals("Call ended", ignoreCase = true)) {
                end()
            } else {
                val msg = if (reason.isNotBlank()) "Closed ($code): $reason" else "Gemini Live closed ($code)"
                scheduleReconnect(s, msg)
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (current !== s || s.closed || (s.ws != null && s.ws !== webSocket)) return
            val code = response?.code
            val detail = t.message?.take(100) ?: t.javaClass.simpleName
            val msg = if (code != null) "Gemini Live HTTP $code: $detail" else "Gemini Live error: $detail"
            Log.w(TAG, msg, t)
            if (code == 401 || code == 403 || code == 400) {
                fail(s, msg)
            } else {
                scheduleReconnect(s, msg)
            }
        }
    }

    private fun refreshActiveToolLabel(s: Session) {
        val label = s.activeToolNames.values.firstOrNull().orEmpty()
        _state.update { it.copy(activeToolLabel = label) }
    }

    private fun scheduleSpeakingSettle(s: Session) {
        s.settleJob?.cancel()
        s.settleJob = scope.launch {
            delay(SPEAKING_SETTLE_MS)
            if (current !== s || s.closed) return@launch
            val quietMs = System.currentTimeMillis() - s.lastAudioEnqueuedAtMs.get()
            if (s.playbackQueue.isEmpty() && quietMs >= SPEAKING_SETTLE_MS - 30L) {
                _state.update { if (it.agentSpeaking) it.copy(agentSpeaking = false) else it }
            }
        }
    }

    private fun handleServerJson(s: Session, raw: String) {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return

        root.optJSONObject("error")?.let { err ->
            val msg = err.optString("message").ifBlank { err.toString() }
            fail(s, msg)
            return
        }

        if (root.has("setupComplete")) {
            if (s.setupComplete.compareAndSet(false, true)) {
                s.reconnectAttempt = 0
                s.reconnecting = false
                _state.update {
                    it.copy(
                        phase = Phase.LIVE,
                        reconnectAttempt = 0,
                        statusText = "Gemini Live · Listening",
                        error = null
                    )
                }
                startMicLoop(s)
                startScreenFrameLoop(s)
            }
            return
        }

        root.optJSONObject("sessionResumptionUpdate")?.let { upd ->
            if (upd.optBoolean("resumable", false)) {
                val handle = upd.optString("newHandle").trim()
                if (handle.isNotEmpty()) s.resumptionHandle = handle
            }
        }

        if (root.has("goAway")) {
            Log.i(TAG, "Received goAway from Gemini Live; attempting graceful reconnect")
            val reason = if (!s.resumptionHandle.isNullOrBlank()) {
                "Gemini Live session ended by server"
            } else {
                "Gemini Live session refreshed"
            }
            scheduleReconnect(s, reason)
            return
        }

        root.optJSONObject("toolCallCancellation")?.optJSONArray("ids")?.let { ids ->
            for (i in 0 until ids.length()) {
                val id = ids.optString(i)
                if (id.isNotEmpty()) {
                    s.toolJobs.remove(id)?.cancel()
                    s.activeToolNames.remove(id)
                }
            }
            refreshActiveToolLabel(s)
        }

        root.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            for (i in 0 until calls.length()) {
                val fc = calls.optJSONObject(i) ?: continue
                val name = fc.optString("name").trim()
                if (name.isEmpty()) continue
                val id = fc.optString("id").ifBlank { "call_${System.nanoTime()}" }
                val args = fc.optJSONObject("args") ?: JSONObject()

                s.toolJobs.remove(id)?.cancel()
                s.activeToolNames[id] = name
                _state.update {
                    it.copy(
                        activeToolLabel = name,
                        toolCallCount = it.toolCallCount + 1
                    )
                }

                val job = scope.launch {
                    try {
                        val resultObj = PetGeminiLiveTools.execute(s.context, name, args)
                        if (s.closed || current !== s) return@launch
                        val resp = JSONObject().put(
                            "toolResponse",
                            JSONObject().put(
                                "functionResponses",
                                JSONArray().put(
                                    JSONObject()
                                        .put("id", id)
                                        .put("name", name)
                                        .put("response", JSONObject().put("result", resultObj))
                                )
                            )
                        ).toString()
                        runCatching { s.ws?.send(resp) }
                    } finally {
                        s.toolJobs.remove(id)
                        s.activeToolNames.remove(id)
                        refreshActiveToolLabel(s)
                    }
                }
                s.toolJobs[id] = job
            }
            return
        }

        val sc = root.optJSONObject("serverContent") ?: return

        if (sc.optBoolean("interrupted", false)) {
            s.playbackGen.incrementAndGet()
            s.playbackQueue.clear()
            s.settleJob?.cancel()
            synchronized(s.playbackLock) {
                runCatching {
                    s.audioTrack?.let { t ->
                        t.pause()
                        t.flush()
                        t.play()
                    }
                }
            }
            s.agentBuf.clear()
            _state.update { it.copy(agentSpeaking = false) }
        }

        sc.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let { chunk ->
            s.userBuf.append(chunk)
            val txt = s.userBuf.toString().trim().takeLast(MAX_CAPTION_CHARS)
            _state.update { it.copy(captionRole = Role.USER, captionText = txt) }
        }

        sc.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotEmpty() }?.let { chunk ->
            s.agentBuf.append(chunk)
            val txt = s.agentBuf.toString().trim().takeLast(MAX_CAPTION_CHARS)
            _state.update { it.copy(captionRole = Role.AGENT, captionText = txt) }
        }

        sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
            val gen = s.playbackGen.get()
            for (i in 0 until parts.length()) {
                val p = parts.optJSONObject(i) ?: continue
                if (p.optBoolean("thought", false)) continue
                p.optJSONObject("inlineData")?.let { inline ->
                    val mime = inline.optString("mimeType")
                    val b64 = inline.optString("data")
                    if (b64.isNotEmpty() && (mime.isEmpty() || mime.startsWith("audio/"))) {
                        val pcm = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull()
                        if (pcm != null && pcm.isNotEmpty()) {
                            val chunk = AudioChunk(gen, pcm)
                            if (!s.playbackQueue.offer(chunk)) {
                                s.playbackQueue.poll()
                                s.playbackQueue.offer(chunk)
                            }
                            s.lastAudioEnqueuedAtMs.set(System.currentTimeMillis())
                            s.settleJob?.cancel()
                            _state.update { if (!it.agentSpeaking) it.copy(agentSpeaking = true) else it }
                        }
                    }
                }
                p.optString("text").takeIf { it.isNotBlank() && s.agentBuf.isEmpty() }?.let { txt ->
                    _state.update { it.copy(captionRole = Role.AGENT, captionText = txt.trim().takeLast(MAX_CAPTION_CHARS)) }
                }
            }
        }

        if (sc.optBoolean("turnComplete", false)) {
            val userDone = s.userBuf.toString().trim()
            if (userDone.isNotEmpty()) {
                s.userSeq++
                val seq = s.userSeq
                s.userBuf.clear()
                _state.update {
                    it.copy(
                        lastCompletedUserText = userDone,
                        lastCompletedUserSeq = seq
                    )
                }
            }
            s.agentBuf.clear()
            if (s.playbackQueue.isEmpty()) {
                scheduleSpeakingSettle(s)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startMicLoop(s: Session) {
        s.micJob?.cancel()
        s.micJob = scope.launch {
            val minBuf = AudioRecord.getMinBufferSize(
                MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(MIC_CHUNK_SAMPLES * 4)
            val rec = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    MIC_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            }.getOrNull()

            if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
                rec?.release()
                fail(s, "Could not initialize microphone")
                return@launch
            }

            val aec = if (AcousticEchoCanceler.isAvailable()) {
                runCatching { AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
            } else null
            val ns = if (NoiseSuppressor.isAvailable()) {
                runCatching { NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
            } else null

            val buf = ByteArray(MIC_CHUNK_SAMPLES * 2)
            try {
                while (isActive && !s.closed && current === s && !s.setupComplete.get()) {
                    delay(25)
                }
                if (!isActive || s.closed || current !== s) return@launch
                rec.startRecording()
                while (isActive && !s.closed && current === s) {
                    if (!s.setupComplete.get() || s.reconnecting) {
                        delay(30)
                        continue
                    }
                    val read = rec.read(buf, 0, buf.size)
                    if (read <= 0) {
                        delay(10)
                        continue
                    }
                    if (s.muted.get()) continue
                    val b64 = Base64.encodeToString(buf, 0, read, Base64.NO_WRAP)
                    val msg = JSONObject().put(
                        "realtimeInput",
                        JSONObject().put(
                            "audio",
                            JSONObject()
                                .put("mimeType", "audio/pcm;rate=16000")
                                .put("data", b64)
                        )
                    ).toString()
                    val ws = s.ws ?: break
                    val sent = runCatching { ws.send(msg) }.getOrDefault(false)
                    if (!sent) break
                }
            } catch (e: Exception) {
                if (!s.closed && current === s) {
                    fail(s, "Mic error: ${e.message ?: e.javaClass.simpleName}")
                }
            } finally {
                runCatching { rec.stop() }
                runCatching { rec.release() }
                runCatching { aec?.release() }
                runCatching { ns?.release() }
            }
        }
    }

    private fun startPlaybackLoop(s: Session) {
        val minBuf = AudioTrack.getMinBufferSize(
            OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(OUT_RATE / 5)
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(OUT_RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull()

        if (track == null || track.state != AudioTrack.STATE_INITIALIZED) {
            track?.release()
            fail(s, "Could not initialize audio output")
            return
        }
        synchronized(s.playbackLock) {
            s.audioTrack = track
            runCatching { track.play() }
        }

        s.playThread = Thread({
            while (!s.closed && current === s) {
                val chunk = try {
                    s.playbackQueue.take()
                } catch (_: InterruptedException) {
                    break
                }
                if (s.closed || current !== s) break
                if (chunk.gen != s.playbackGen.get()) continue
                synchronized(s.playbackLock) {
                    val activeTrack = s.audioTrack
                    if (!s.closed && activeTrack != null && chunk.gen == s.playbackGen.get()) {
                        runCatching { activeTrack.write(chunk.pcm, 0, chunk.pcm.size) }
                    }
                }
                if (s.playbackQueue.isEmpty()) {
                    scheduleSpeakingSettle(s)
                }
            }
        }, "PetGeminiLive-AudioOut").apply {
            isDaemon = true
            start()
        }
    }

    private fun startScreenFrameLoop(s: Session) {
        if (!s.settings.geminiLiveShareFrames) return
        s.screenJob?.cancel()
        s.screenJob = scope.launch {
            var lastSent = ""
            val interval = s.settings.screenShareIntervalMs.toLong().coerceAtLeast(1500L)
            while (isActive && !s.closed && current === s) {
                delay(interval)
                if (!PetLiveScreenShare.isSharing.value || PrivateSpace.pageOpen) continue
                val b64 = PetLiveScreenShare.latestJpegBase64.value
                if (b64.isEmpty() || b64 == lastSent) continue
                lastSent = b64
                val payload = JSONObject().put(
                    "realtimeInput",
                    JSONObject().put(
                        "video",
                        JSONObject()
                            .put("mimeType", "image/jpeg")
                            .put("data", b64)
                    )
                ).toString()
                runCatching { s.ws?.send(payload) }
            }
        }
    }

    private fun applyAudioRouting(s: Session, speaker: Boolean) {
        runCatching {
            val am = s.context.getSystemService(AudioManager::class.java) ?: return
            s.prevAudioMode = am.mode
            @Suppress("DEPRECATION")
            s.prevSpeakerOn = am.isSpeakerphoneOn
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            applySpeaker(s.context, speaker)
        }
    }

    private fun applySpeaker(ctx: Context, speaker: Boolean) {
        runCatching {
            val am = ctx.getSystemService(AudioManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= 31) {
                val targetType = if (speaker) AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                val dev = am.availableCommunicationDevices.firstOrNull { it.type == targetType }
                if (dev != null) {
                    am.setCommunicationDevice(dev)
                    return
                }
            }
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = speaker
        }
    }

    private fun restoreAudioRouting(s: Session) {
        runCatching {
            val am = s.context.getSystemService(AudioManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= 31) {
                runCatching { am.clearCommunicationDevice() }
            }
            @Suppress("DEPRECATION")
            am.isSpeakerphoneOn = s.prevSpeakerOn
            am.mode = s.prevAudioMode
        }
    }
}
