package ai.antigem.data.audio.tinyasr

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * On-demand downloader & storage manager for TinyASR offline models (Hugging Face `TelegramMessenger/TinyASR`).
 *
 * Models are kept unpacked inside `filesDir/tinyasr/` (never bundled inside the APK):
 * - `silero_vad.onnx` (~2 MiB): required speech detector
 * - `hi-mr-ur.tzf` (~30 MiB gz): Hindi / Hinglish, Marathi, Urdu (`version = 10`)
 * - `en.tzf` (~34 MiB gz): English (`en-US`, `en-CA`, `en-GB`, `en-AU`, `version = 11`)
 * - `en-ru-uk.tzf` (~32 MiB gz): English fallback when `tinyasr_version() == 10`
 */
object TinyAsrModelManager {
    private const val TAG = "TinyAsrModels"
    private const val BASE_URL = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models"
    private const val VAD_FILE = "silero_vad.onnx"
    private const val VAD_URL = "$BASE_URL/silero_vad.onnx.gz"

    data class PackSpec(
        val key: String,
        val displayName: String,
        val modelLang: String,
        val fileName: String,
        val url: String,
        val approxMb: Int,
        val minVersion: Int
    )

    sealed class DownloadState {
        data object Idle : DownloadState()
        data class Downloading(val packKey: String, val progress: Float, val status: String) : DownloadState()
        data class Error(val packKey: String, val message: String) : DownloadState()
    }

    private val _state = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val state: StateFlow<DownloadState> = _state.asStateFlow()

    private val _versionTick = MutableStateFlow(0)
    val versionTick: StateFlow<Int> = _versionTick.asStateFlow()

    private val downloadBusy = AtomicBoolean(false)

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, "tinyasr").apply { mkdirs() }

    fun vadFile(context: Context): File = File(dir(context), VAD_FILE)

    fun normalizePackKey(langTag: String): String {
        val clean = langTag.trim().lowercase(Locale.ROOT).replace('_', '-')
        return when {
            clean.startsWith("en") -> "en"
            clean.startsWith("mr") || clean.startsWith("ur") || clean.startsWith("hi") -> "hi"
            else -> "hi"
        }
    }

    fun packSpec(langTag: String, libVersion: Int = TinyAsrNative.safeVersion()): PackSpec {
        val key = normalizePackKey(langTag)
        val raw = langTag.trim().lowercase(Locale.ROOT).replace('_', '-')
        return when (key) {
            "en" -> if (libVersion in 1..10) {
                PackSpec(
                    key = "en",
                    displayName = "English",
                    modelLang = "en",
                    fileName = "en-ru-uk.tzf",
                    url = "$BASE_URL/en-ru-uk.tzf.gz",
                    approxMb = 32,
                    minVersion = 10
                )
            } else {
                PackSpec(
                    key = "en",
                    displayName = "English",
                    modelLang = when {
                        raw.startsWith("en-gb") -> "en-GB"
                        raw.startsWith("en-au") -> "en-AU"
                        raw.startsWith("en-ca") -> "en-CA"
                        else -> "en-US"
                    },
                    fileName = "en.tzf",
                    url = "$BASE_URL/en.tzf.gz",
                    approxMb = 34,
                    minVersion = 11
                )
            }
            else -> PackSpec(
                key = "hi",
                displayName = "Hindi / Hinglish",
                modelLang = when {
                    raw.startsWith("mr") -> "mr"
                    raw.startsWith("ur") -> "ur"
                    else -> "hi"
                },
                fileName = "hi-mr-ur.tzf",
                url = "$BASE_URL/hi-mr-ur.tzf.gz",
                approxMb = 30,
                minVersion = 10
            )
        }
    }

    fun modelFile(context: Context, pack: PackSpec): File = File(dir(context), pack.fileName)

    fun isPackReady(context: Context, langTag: String): Boolean {
        val vad = vadFile(context)
        if (!vad.exists() || vad.length() < 100_000L) return false
        val pack = packSpec(langTag)
        val file = modelFile(context, pack)
        return file.exists() && file.length() > 1_000_000L
    }

    fun isInstalled(context: Context, langTag: String): Boolean {
        val file = modelFile(context, packSpec(langTag))
        return file.exists() && file.length() > 1_000_000L
    }

    suspend fun downloadPack(context: Context, langTag: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (!downloadBusy.compareAndSet(false, true)) {
            return@withContext Result.failure(IllegalStateException("Another download is already running"))
        }
        try {
            val app = context.applicationContext
            val libVer = TinyAsrNative.safeVersion()
            val pack = packSpec(langTag, libVer)
            if (libVer in 1 until pack.minVersion) {
                val msg = "TinyASR library v$libVer is older than model v${pack.minVersion}"
                _state.value = DownloadState.Error(pack.key, msg)
                return@withContext Result.failure(IllegalStateException(msg))
            }
            _state.value = DownloadState.Downloading(pack.key, 0f, "Preparing ${pack.displayName}...")
            runCatching {
                val vad = vadFile(app)
                if (!vad.exists() || vad.length() < 100_000L) {
                    downloadAndGunzip(VAD_URL, vad, pack.key, "Downloading speech detector (silero-vad)...", 0f, 0.12f)
                }
                val dest = modelFile(app, pack)
                downloadAndGunzip(pack.url, dest, pack.key, "Downloading ${pack.displayName} (~${pack.approxMb} MB)...", 0.12f, 1f)
                _state.value = DownloadState.Idle
                _versionTick.value++
                Unit
            }.onFailure { err ->
                Log.w(TAG, "TinyASR download failed for ${pack.key}: ${err.message}", err)
                _state.value = DownloadState.Error(pack.key, err.message ?: "Download failed")
            }
        } finally {
            downloadBusy.set(false)
        }
    }

    private fun downloadAndGunzip(
        url: String,
        dest: File,
        packKey: String,
        label: String,
        rangeStart: Float,
        rangeEnd: Float
    ) {
        val gzTemp = File(dest.parentFile, "${dest.name}.gz.tmp")
        val rawTemp = File(dest.parentFile, "${dest.name}.tmp")
        try {
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("HTTP ${resp.code} downloading ${dest.name}")
                }
                val body = resp.body ?: error("Empty response body for ${dest.name}")
                val total = body.contentLength()
                var readTotal = 0L
                _state.value = DownloadState.Downloading(packKey, rangeStart, label)
                body.byteStream().use { input ->
                    FileOutputStream(gzTemp).use { out ->
                        val buf = ByteArray(32 * 1024)
                        var lastEmit = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            readTotal += n
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 120L) {
                                lastEmit = now
                                val frac = if (total > 0L) (readTotal.toFloat() / total).coerceIn(0f, 1f) else 0.5f
                                val overall = rangeStart + (rangeEnd - rangeStart) * frac * 0.9f
                                _state.value = DownloadState.Downloading(packKey, overall, label)
                            }
                        }
                    }
                }
            }
            _state.value = DownloadState.Downloading(packKey, rangeStart + (rangeEnd - rangeStart) * 0.94f, "Unpacking ${dest.name}...")
            GZIPInputStream(gzTemp.inputStream().buffered()).use { gz ->
                FileOutputStream(rawTemp).use { out ->
                    gz.copyTo(out, bufferSize = 32 * 1024)
                }
            }
            if (rawTemp.length() < 10_000L) {
                error("Unpacked model ${dest.name} is unexpectedly small")
            }
            if (dest.exists() && !dest.delete()) {
                error("Could not replace existing ${dest.name}")
            }
            if (!rawTemp.renameTo(dest)) {
                rawTemp.copyTo(dest, overwrite = true)
                rawTemp.delete()
            }
        } finally {
            gzTemp.delete()
            if (rawTemp.exists()) rawTemp.delete()
        }
    }

    fun deletePack(context: Context, langTag: String) {
        val app = context.applicationContext
        val pack = packSpec(langTag)
        TinyAsrSpeechTranscriber.releaseIfLoaded(pack.fileName)
        if (TinyAsrSpeechTranscriber.isModelInUse(pack.fileName)) {
            Log.w(TAG, "TinyASR model ${pack.fileName} is currently in use; deferred release scheduled, skipping delete")
            _state.value = DownloadState.Error(
                pack.key,
                "Model is currently in use. Deferred release is scheduled; stop voice input and delete again."
            )
            return
        }
        modelFile(app, pack).delete()
        // Remove shared VAD only when no language pack remains installed.
        val remaining = dir(app).listFiles()?.any { it.name.endsWith(".tzf") && it.length() > 1_000_000L } == true
        if (!remaining) vadFile(app).delete()
        _state.value = DownloadState.Idle
        _versionTick.value++
    }

    fun clearError() {
        if (_state.value is DownloadState.Error) _state.value = DownloadState.Idle
    }
}
