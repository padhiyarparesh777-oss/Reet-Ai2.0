package ai.antigem.data.audio.tinyasr

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import ai.antigem.data.audio.SpeechTranscriber
import ai.antigem.i18n.L
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Offline streaming [SpeechTranscriber] backed by TinyASR (`libtinyasr_jni.so`).
 *
 * Captures mono 16 kHz PCM from [AudioRecord], converts to float `[-1, 1]`, and streams
 * ~100 ms chunks into a TinyASR session. Models are cached in memory across dictations (~120 MB RAM)
 * so repeated presses start immediately.
 */
class TinyAsrSpeechTranscriber(
    context: Context,
    private val language: () -> String = { "hi" }
) : SpeechTranscriber {

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val _amp = MutableStateFlow(0.08f)
    override val latestAmplitude: StateFlow<Float> = _amp.asStateFlow()

    @Volatile private var activeSession: ActiveSession? = null

    private inner class ActiveSession(
        val scope: CoroutineScope,
        val onPartial: (String) -> Unit,
        val onFinal: (String) -> Unit,
        val onError: (String) -> Unit
    ) {
        val stopFlag = AtomicBoolean(false)
        val cancelFlag = AtomicBoolean(false)
        val paused = AtomicBoolean(false)
        val finishLock = Any()
        @Volatile var sessionHandle = 0L
        @Volatile var lastPartial = ""
        @Volatile var job: Job? = null
        @Volatile var onDoneCallback: ((String) -> Unit)? = null
        @Volatile var released = false
    }

    override fun startTranscriptionSession(
        scope: CoroutineScope,
        cascadeId: String,
        preCursorText: String,
        postCursorText: String,
        onPartialText: (String) -> Unit,
        onFinalText: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        cancelTranscriptionSession()
        if (!TinyAsrNative.isLoaded) {
            onError("TinyASR native library unavailable (${TinyAsrNative.loadError ?: "missing"})")
            return
        }
        val langTag = language()
        if (!TinyAsrModelManager.isPackReady(app, langTag)) {
            onError("TinyASR model not downloaded yet (Settings → Recognition)")
            return
        }
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onError(L.components.chatInputBar.microphonePermissionRequiredForSpeech)
            return
        }

        val session = ActiveSession(scope, onPartialText, onFinalText, onError)
        activeSession = session
        session.job = scope.launch(Dispatchers.IO) { runLoop(session, langTag) }
    }

    private fun runLoop(s: ActiveSession, langTag: String) {
        var recorder: AudioRecord? = null
        var modelsHandle = 0L
        try {
            val pack = TinyAsrModelManager.packSpec(langTag)
            modelsHandle = obtainModels(app, pack)
            val nativeSession = TinyAsrNative.nativeSessionNew(modelsHandle, pack.modelLang, 0, false)
            if (nativeSession == 0L) {
                fail(s, "Could not start TinyASR session")
                return
            }
            s.sessionHandle = nativeSession

            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) {
                fail(s, L.components.chatInputBar.speechAudio)
                return
            }
            val bufBytes = maxOf(minBuf, CHUNK_SAMPLES * 2 * 4)
            val rec = createRecorder(bufBytes) ?: run {
                fail(s, L.components.chatInputBar.speechAudio)
                return
            }
            recorder = rec
            rec.startRecording()

            val shortBuf = ShortArray(CHUNK_SAMPLES)
            val floatBuf = FloatArray(CHUNK_SAMPLES)

            while (!s.stopFlag.get() && !s.cancelFlag.get() && s.scope.isActive) {
                if (s.paused.get()) {
                    _amp.value = 0.08f
                    Thread.sleep(40)
                    continue
                }
                val read = rec.read(shortBuf, 0, CHUNK_SAMPLES)
                if (read <= 0) continue

                var sumSq = 0.0
                for (i in 0 until read) {
                    val v = shortBuf[i] / 32768f
                    floatBuf[i] = v
                    sumSq += v * v
                }
                val rms = sqrt(sumSq / read).toFloat()
                _amp.value = (0.08f + rms * 5.2f).coerceIn(0.08f, 1f)

                val json = synchronized(s.finishLock) {
                    if (s.sessionHandle == 0L || s.cancelFlag.get()) "[]"
                    else TinyAsrNative.nativeSessionPush(s.sessionHandle, floatBuf, read)
                }
                handleEvents(s, json)
            }

            if (!s.cancelFlag.get()) {
                val tailJson = synchronized(s.finishLock) {
                    if (s.sessionHandle == 0L) "[]"
                    else TinyAsrNative.nativeSessionFinish(s.sessionHandle)
                }
                val finalFromFinish = handleEvents(s, tailJson)
                val leftover = finalFromFinish.ifBlank { s.lastPartial }
                s.lastPartial = ""
                val doneCb = s.onDoneCallback
                if (doneCb != null) {
                    main.post { doneCb(leftover) }
                }
            }
        } catch (t: Throwable) {
            if (!s.cancelFlag.get()) {
                Log.w(TAG, "TinyASR error: ${t.message}", t)
                fail(s, t.message ?: L.components.chatInputBar.speechServiceUnavailable)
            }
        } finally {
            runCatching { recorder?.stop() }
            runCatching { recorder?.release() }
            if (activeSession === s) _amp.value = 0.08f
            synchronized(s.finishLock) {
                if (s.sessionHandle != 0L) {
                    runCatching { TinyAsrNative.nativeSessionFree(s.sessionHandle) }
                    s.sessionHandle = 0L
                }
                s.released = true
            }
            if (modelsHandle != 0L) releaseModelUse(modelsHandle)
            if (activeSession === s) activeSession = null
        }
    }

    private fun handleEvents(s: ActiveSession, rawJson: String): String {
        if (rawJson.isBlank() || rawJson == "[]") return ""
        val committed = StringBuilder()
        var partialText: String? = null
        runCatching {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                when (obj.optString("type")) {
                    "commit" -> {
                        val line = joinWords(obj.optJSONArray("words"))
                        if (line.isNotBlank()) {
                            if (committed.isNotEmpty()) committed.append(' ')
                            committed.append(line)
                            s.lastPartial = ""
                            if (s.onDoneCallback == null) {
                                main.post { if (!s.cancelFlag.get()) s.onFinal(line) }
                            }
                        }
                    }
                    "partial" -> {
                        val open = joinWords(obj.optJSONArray("open"))
                        val tail = joinWords(obj.optJSONArray("tail"))
                        partialText = listOf(open, tail).filter { it.isNotBlank() }.joinToString(" ")
                    }
                }
            }
        }.onFailure {
            Log.w(TAG, "Failed to parse TinyASR JSON: ${it.message}")
        }
        if (partialText != null && !s.cancelFlag.get() && !s.paused.get()) {
            val p = partialText.orEmpty()
            s.lastPartial = p
            if (p.isNotBlank()) {
                main.post { if (!s.cancelFlag.get() && !s.paused.get()) s.onPartial(p) }
            }
        }
        return committed.toString().trim()
    }

    private fun joinWords(words: JSONArray?): String {
        if (words == null || words.length() == 0) return ""
        val sb = StringBuilder()
        for (i in 0 until words.length()) {
            val w: JSONObject = words.optJSONObject(i) ?: continue
            val text = w.optString("text")
            if (text.isEmpty()) continue
            val join = w.optBoolean("join", false)
            if (sb.isNotEmpty() && !join) sb.append(' ')
            sb.append(text)
        }
        return sb.toString().trim()
    }

    private fun createRecorder(bufBytes: Int): AudioRecord? {
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )
        for (src in sources) {
            val rec = runCatching {
                AudioRecord(
                    src,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufBytes
                )
            }.getOrNull()
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) return rec
            runCatching { rec?.release() }
        }
        return null
    }

    private fun fail(s: ActiveSession, message: String) {
        if (activeSession === s) activeSession = null
        main.post { s.onError(message) }
    }

    override fun stopTranscriptionSession(onDone: ((String) -> Unit)?) {
        val s = activeSession ?: run {
            onDone?.invoke("")
            return
        }
        s.onDoneCallback = onDone
        s.stopFlag.set(true)
    }

    override fun cancelTranscriptionSession() {
        val s = activeSession ?: return
        activeSession = null
        s.cancelFlag.set(true)
        s.stopFlag.set(true)
        s.job?.cancel()
    }

    override fun pauseTranscriptionSession() {
        val s = activeSession ?: return
        s.paused.set(true)
        val rest = s.lastPartial
        s.lastPartial = ""
        if (rest.isNotBlank()) main.post { s.onFinal(rest) }
    }

    override fun resumeTranscriptionSession() {
        activeSession?.paused?.set(false)
    }

    companion object {
        private const val TAG = "TinyAsrStt"
        private const val SAMPLE_RATE = 16_000
        private const val CHUNK_SAMPLES = 1_600 // 100 ms

        private val modelLock = Any()
        private var loadedFileName: String? = null
        private var loadedHandle: Long = 0L
        private var activeSessionsCount: Int = 0
        private var pendingReleaseFileName: String? = null

        fun isReady(context: Context, langTag: String): Boolean =
            TinyAsrNative.isLoaded && TinyAsrModelManager.isPackReady(context, langTag)

        fun isModelInUse(fileName: String): Boolean = synchronized(modelLock) {
            loadedHandle != 0L && loadedFileName == fileName && activeSessionsCount > 0
        }

        private fun obtainModels(context: Context, pack: TinyAsrModelManager.PackSpec): Long = synchronized(modelLock) {
            if (loadedHandle != 0L && loadedFileName == pack.fileName) {
                check(pendingReleaseFileName != pack.fileName) {
                    "TinyASR model ${pack.fileName} is pending release"
                }
                activeSessionsCount++
                return loadedHandle
            }
            if (loadedHandle != 0L) {
                check(activeSessionsCount == 0) {
                    "TinyASR model $loadedFileName is currently in use by $activeSessionsCount active session(s)"
                }
                runCatching { TinyAsrNative.nativeFreeModels(loadedHandle) }
                loadedHandle = 0L
                loadedFileName = null
                pendingReleaseFileName = null
            }
            val modelPath = TinyAsrModelManager.modelFile(context, pack).absolutePath
            val vadPath = TinyAsrModelManager.vadFile(context).absolutePath
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            val handle = TinyAsrNative.nativeLoadFile(modelPath, vadPath, threads)
            check(handle != 0L) { "Failed to load TinyASR model ${pack.fileName}" }
            loadedHandle = handle
            loadedFileName = pack.fileName
            pendingReleaseFileName = null
            activeSessionsCount = 1
            handle
        }

        private fun releaseModelUse(handle: Long) = synchronized(modelLock) {
            if (handle == 0L || loadedHandle != handle) return@synchronized
            if (activeSessionsCount > 0) activeSessionsCount--
            if (activeSessionsCount == 0 && pendingReleaseFileName == loadedFileName) {
                runCatching { TinyAsrNative.nativeFreeModels(loadedHandle) }
                loadedHandle = 0L
                loadedFileName = null
                pendingReleaseFileName = null
            }
        }

        fun releaseIfLoaded(fileName: String) = synchronized(modelLock) {
            if (loadedHandle != 0L && loadedFileName == fileName) {
                if (activeSessionsCount > 0) {
                    pendingReleaseFileName = fileName
                } else {
                    runCatching { TinyAsrNative.nativeFreeModels(loadedHandle) }
                    loadedHandle = 0L
                    loadedFileName = null
                    pendingReleaseFileName = null
                }
            }
        }

        fun releaseCachedModels() = synchronized(modelLock) {
            if (loadedHandle != 0L) {
                if (activeSessionsCount > 0) {
                    pendingReleaseFileName = loadedFileName
                } else {
                    runCatching { TinyAsrNative.nativeFreeModels(loadedHandle) }
                    loadedHandle = 0L
                    loadedFileName = null
                    pendingReleaseFileName = null
                }
            }
        }
    }
}
