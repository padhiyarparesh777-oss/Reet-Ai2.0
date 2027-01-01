package ai.antigem.data.andee.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.sqrt

/**
 * Phase 3: On-device custom wake word enrollment & detector (MFCC + DTW templates).
 * Saves up to 5 templates per device; no cloud upload required.
 */
object WakeWordEngine {
    private const val MAX_TEMPLATES = 5
    private const val DEFAULT_THRESHOLD = 4.2f
    private const val COOLDOWN_MS = 2_500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var listenJob: Job? = null
    @Volatile private var lastWakeMs = 0L
    @Volatile var threshold: Float = DEFAULT_THRESHOLD
    @Volatile var onWakeDetected: ((score: Float) -> Unit)? = null

    private val _listening = MutableStateFlow(false)
    val listening: StateFlow<Boolean> = _listening.asStateFlow()

    private val _templateCount = MutableStateFlow(0)
    val templateCount: StateFlow<Int> = _templateCount.asStateFlow()

    private fun storeFile(context: Context): File = File(context.filesDir, "andee/wake_templates.json").apply {
        parentFile?.mkdirs()
    }

    private fun hasMicPerm(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun loadTemplates(context: Context): List<Array<FloatArray>> {
        val f = storeFile(context)
        if (!f.exists()) return emptyList()
        return runCatching {
            val root = JSONObject(f.readText())
            val list = root.optJSONArray("templates") ?: JSONArray()
            (0 until list.length()).map { ti ->
                val frames = list.getJSONArray(ti)
                Array(frames.length()) { fi ->
                    val coefs = frames.getJSONArray(fi)
                    FloatArray(coefs.length()) { ci -> coefs.getDouble(ci).toFloat() }
                }
            }
        }.getOrDefault(emptyList()).also { _templateCount.value = it.size }
    }

    private fun saveTemplates(context: Context, templates: List<Array<FloatArray>>) {
        val arr = JSONArray()
        for (tpl in templates.takeLast(MAX_TEMPLATES)) {
            val fArr = JSONArray()
            for (fr in tpl) {
                val cArr = JSONArray()
                for (v in fr) cArr.put(v.toDouble())
                fArr.put(cArr)
            }
            arr.put(fArr)
        }
        storeFile(context).writeText(JSONObject().put("templates", arr).toString())
        _templateCount.value = templates.takeLast(MAX_TEMPLATES).size
    }

    fun clearTemplates(context: Context) {
        storeFile(context).delete()
        _templateCount.value = 0
    }

    /** Records a short (~2.2s) wake word sample and stores its MFCC template. */
    @SuppressLint("MissingPermission")
    suspend fun enrollOnce(context: Context, durationMs: Long = 2200L): JSONObject {
        if (!hasMicPerm(context)) return JSONObject().put("ok", false).put("error", "RECORD_AUDIO permission missing")
        val minBuf = AudioRecord.getMinBufferSize(
            MfccDtw.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val rec = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                MfccDtw.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        }.getOrElse { e ->
            return JSONObject().put("ok", false).put("error", e.message ?: "Mic init failed")
        }

        val totalSamples = ((MfccDtw.SAMPLE_RATE * durationMs) / 1000L).toInt()
        val buf = ShortArray(totalSamples)
        var read = 0
        try {
            rec.startRecording()
            while (read < totalSamples) {
                val chunk = rec.read(buf, read, (totalSamples - read).coerceAtMost(1600))
                if (chunk <= 0) break
                read += chunk
            }
        } finally {
            runCatching { rec.stop() }
            runCatching { rec.release() }
        }

        val trimmed = MfccDtw.trimSilence(buf.copyOf(read))
        if (trimmed.size < MfccDtw.SAMPLE_RATE / 4) {
            return JSONObject().put("ok", false).put("error", "No clear speech detected — speak closer and retry")
        }
        val mfcc = MfccDtw.extract(trimmed)
        if (mfcc.size < 10) {
            return JSONObject().put("ok", false).put("error", "Utterance too short")
        }
        val current = loadTemplates(context) + listOf(mfcc)
        saveTemplates(context, current)
        return JSONObject()
            .put("ok", true)
            .put("templates", current.size.coerceAtMost(MAX_TEMPLATES))
            .put("frames", mfcc.size)
    }

    @SuppressLint("MissingPermission")
    fun startListening(context: Context): JSONObject {
        if (!hasMicPerm(context)) return JSONObject().put("ok", false).put("error", "RECORD_AUDIO permission missing")
        val templates = loadTemplates(context)
        if (templates.isEmpty()) return JSONObject().put("ok", false).put("error", "No wake word enrolled yet")
        if (_listening.value) return JSONObject().put("ok", true).put("already_running", true)

        val appCtx = context.applicationContext
        _listening.value = true
        listenJob = scope.launch {
            val minBuf = AudioRecord.getMinBufferSize(
                MfccDtw.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
            val rec = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    MfccDtw.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            }.getOrNull() ?: run {
                _listening.value = false
                return@launch
            }

            val chunk = ShortArray(1600) // 100 ms
            val utt = ArrayList<Short>(MfccDtw.SAMPLE_RATE * 2)
            var silentChunks = 0
            var active = false

            try {
                rec.startRecording()
                while (isActive && _listening.value) {
                    val n = rec.read(chunk, 0, chunk.size)
                    if (n <= 0) continue
                    var sum = 0.0
                    for (i in 0 until n) { val v = chunk[i].toDouble(); sum += v * v }
                    val rms = sqrt(sum / n).toFloat()

                    if (rms > 500f) {
                        active = true
                        silentChunks = 0
                        for (i in 0 until n) utt.add(chunk[i])
                        if (utt.size > MfccDtw.SAMPLE_RATE * 3) {
                            utt.clear(); active = false
                        }
                    } else if (active) {
                        silentChunks++
                        for (i in 0 until n) utt.add(chunk[i])
                        if (silentChunks >= 4) { // 400 ms trailing silence
                            val pcm = MfccDtw.trimSilence(utt.toShortArray())
                            utt.clear()
                            active = false
                            silentChunks = 0
                            if (pcm.size >= MfccDtw.SAMPLE_RATE / 4) {
                                val cand = MfccDtw.extract(pcm)
                                val currentTpls = loadTemplates(appCtx)
                                val best = currentTpls.minOfOrNull { MfccDtw.dtwDistance(cand, it) } ?: Float.POSITIVE_INFINITY
                                val now = System.currentTimeMillis()
                                if (best <= threshold && now - lastWakeMs >= COOLDOWN_MS) {
                                    lastWakeMs = now
                                    onWakeDetected?.invoke(best)
                                }
                            }
                        }
                    }
                }
            } finally {
                runCatching { rec.stop() }
                runCatching { rec.release() }
                _listening.value = false
            }
        }
        return JSONObject().put("ok", true).put("listening", true).put("templates", templates.size)
    }

    fun stopListening(): JSONObject {
        _listening.value = false
        listenJob?.cancel()
        listenJob = null
        return JSONObject().put("ok", true).put("listening", false)
    }

    fun statusJson(context: Context): JSONObject {
        val count = loadTemplates(context).size
        return JSONObject()
            .put("listening", _listening.value)
            .put("templates", count)
            .put("threshold", threshold.toDouble())
    }
}
