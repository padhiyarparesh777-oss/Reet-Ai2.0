package ai.antigem.ui.components.pet

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.Base64
import android.util.Log
import ai.antigem.data.automation.AndroidAutomation
import ai.antigem.data.automation.AutomationAccessibilityService
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.privatespace.PrivateSpace
import ai.antigem.data.voice.AgyVoiceCall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Live screen-share capture loop for the Pet section.
 *
 * Uses Android's already-granted Accessibility Service (Android 11+ takeScreenshot) + live UI tree
 * so no extra MediaProjection dialog is required. Continuously refreshes:
 *  - latest preview [Bitmap] (scaled to configured maxWidth)
 *  - latest base64 JPEG frame for vision/agent inspection
 *  - latest compact UI tree summary for fast voice & AI screen control
 *  - live foreground app name, frame count, and timestamp
 *
 * Respects [PrivateSpace.pageOpen]: while Private Space is visible, screen frames & UI tree are paused.
 */
object PetLiveScreenShare {
    private const val TAG = "PetLiveScreenShare"
    private const val MIN_INTERVAL_MS = 900L
    private const val MAX_UI_SUMMARY_CHARS = 1800

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var captureJob: Job? = null
    private var callObserverStarted = false
    private var startedByCall = false

    private val _isSharing = MutableStateFlow(false)
    val isSharing: StateFlow<Boolean> = _isSharing.asStateFlow()

    private val _latestBitmap = MutableStateFlow<Bitmap?>(null)
    val latestBitmap: StateFlow<Bitmap?> = _latestBitmap.asStateFlow()

    private val _latestJpegBase64 = MutableStateFlow("")
    val latestJpegBase64: StateFlow<String> = _latestJpegBase64.asStateFlow()

    private val _latestUiSummary = MutableStateFlow("")
    val latestUiSummary: StateFlow<String> = _latestUiSummary.asStateFlow()

    private val _lastForegroundApp = MutableStateFlow("")
    val lastForegroundApp: StateFlow<String> = _lastForegroundApp.asStateFlow()

    private val _frameSizeText = MutableStateFlow("")
    val frameSizeText: StateFlow<String> = _frameSizeText.asStateFlow()

    private val _frameCount = MutableStateFlow(0)
    val frameCount: StateFlow<Int> = _frameCount.asStateFlow()

    private val _lastUpdatedText = MutableStateFlow("")
    val lastUpdatedText: StateFlow<String> = _lastUpdatedText.asStateFlow()

    private val _statusText = MutableStateFlow("Off")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    /** Auto-starts/stops live screen share with Antigravity Live Voice Calls when enabled in Pet settings. */
    fun observeLiveCall(context: Context) {
        if (callObserverStarted) return
        callObserverStarted = true
        val appCtx = context.applicationContext
        scope.launch {
            var wasInCall = false
            kotlinx.coroutines.flow.combine(AgyVoiceCall.state, PetGeminiLive.state) { agy, gem ->
                agy.inCall || gem.inCall
            }.collect { nowInCall ->
                if (nowInCall && !wasInCall) {
                    val raw = runCatching { AuthPreferences(appCtx).petSettingsJson.first() }.getOrDefault("")
                    val st = PetSettings.fromJson(raw)
                    if (st.autoShareOnCall && AndroidAutomation.isServiceRunning() && !_isSharing.value) {
                        startedByCall = true
                        start(appCtx, st)
                    }
                } else if (!nowInCall && wasInCall && startedByCall) {
                    startedByCall = false
                    stop()
                }
                wasInCall = nowInCall
            }
        }
    }

    /** Starts continuous live screen capture & UI tree streaming. Returns false if Accessibility isn't ready. */
    fun start(context: Context, settings: PetSettings): Boolean {
        val appCtx = context.applicationContext
        if (!AndroidAutomation.isServiceRunning()) {
            val msg = "Enable Accessibility Service first"
            _lastError.value = msg
            _statusText.value = msg
            return false
        }
        if (_isSharing.value && captureJob?.isActive == true) {
            return true
        }
        captureJob?.cancel()
        _lastError.value = null
        _isSharing.value = true
        _frameCount.value = 0
        _statusText.value = "Starting live screen share…"

        captureJob = scope.launch {
            val timeFmt = SimpleDateFormat("hh:mm:ss a", Locale.getDefault())
            while (isActive && _isSharing.value) {
                val loopStart = System.currentTimeMillis()
                val raw = runCatching { AuthPreferences(appCtx).petSettingsJson.first() }.getOrDefault("")
                val liveSettings = if (raw.isBlank()) settings else PetSettings.fromJson(raw)
                val intervalMs = liveSettings.screenShareIntervalMs.toLong().coerceIn(MIN_INTERVAL_MS, 10_000L)
                val maxWidth = liveSettings.screenShareMaxWidth.coerceIn(360, 1440)
                val quality = liveSettings.screenShareQuality.coerceIn(30, 95)

                if (!AndroidAutomation.isServiceRunning()) {
                    _lastError.value = "Accessibility service stopped"
                    _statusText.value = "Stopped (Accessibility off)"
                    _isSharing.value = false
                    break
                }

                if (PrivateSpace.pageOpen) {
                    _statusText.value = "Paused (Private Space open)"
                    delay(intervalMs)
                    continue
                }

                captureOnce(appCtx, maxWidth, quality, timeFmt)

                val elapsed = System.currentTimeMillis() - loopStart
                val waitMs = (intervalMs - elapsed).coerceAtLeast(350L)
                delay(waitMs)
            }
        }
        return true
    }

    /** Stops live screen capture immediately and releases the latest cached JPEG frame. */
    fun stop() {
        startedByCall = false
        _isSharing.value = false
        captureJob?.cancel()
        captureJob = null
        _latestBitmap.value = null
        _latestJpegBase64.value = ""
        _statusText.value = "Off"
    }

    /** Captures one fresh frame + UI tree immediately (useful for manual refresh or testing). */
    fun captureNow(context: Context, settings: PetSettings) {
        val appCtx = context.applicationContext
        if (!AndroidAutomation.isServiceRunning()) {
            _lastError.value = "Enable Accessibility Service first"
            _statusText.value = "Accessibility off"
            return
        }
        if (PrivateSpace.pageOpen) {
            _statusText.value = "Paused (Private Space open)"
            return
        }
        scope.launch {
            val timeFmt = SimpleDateFormat("hh:mm:ss a", Locale.getDefault())
            captureOnce(
                appCtx,
                settings.screenShareMaxWidth.coerceIn(360, 1440),
                settings.screenShareQuality.coerceIn(30, 95),
                timeFmt
            )
        }
    }

    /** Compact prompt context summarizing the latest live shared screen (returns blank when off). */
    fun promptContext(): String {
        if (!_isSharing.value) return ""
        val parts = mutableListOf<String>()
        val appLabel = _lastForegroundApp.value
        if (appLabel.isNotBlank()) parts += "Live app: $appLabel"
        if (_lastUpdatedText.value.isNotBlank()) parts += "Updated: ${_lastUpdatedText.value}"
        val ui = _latestUiSummary.value
        if (ui.isNotBlank()) parts += "Live UI:\n$ui"
        return parts.joinToString(" | ")
    }

    private suspend fun captureOnce(
        ctx: Context,
        maxWidth: Int,
        quality: Int,
        timeFmt: SimpleDateFormat
    ) {
        val svc = AutomationAccessibilityService.instance ?: run {
            _lastError.value = "Accessibility service not running"
            _statusText.value = "Waiting for Accessibility"
            return
        }

        // 1) Refresh foreground app label + compact UI tree
        val pkg = svc.foregroundPackage.orEmpty()
        val appLabel = if (pkg.isNotBlank()) {
            runCatching {
                val pm = ctx.packageManager
                val ai = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(ai).toString()
            }.getOrDefault(pkg.substringAfterLast('.'))
        } else ""
        if (appLabel.isNotBlank()) {
            _lastForegroundApp.value = appLabel
        }

        runCatching {
            val args = JSONObject()
                .put("max_elements", 40)
                .put("screen", "main")
            val res = AndroidAutomation.call(ctx, "android_get_ui_tree", args)
            val txt = extractToolText(res).take(MAX_UI_SUMMARY_CHARS)
            if (txt.isNotBlank()) {
                _latestUiSummary.value = txt
            }
        }.onFailure {
            Log.w(TAG, "Live UI tree capture failed: ${it.message}")
        }

        // 2) Capture scaled screen bitmap via AccessibilityService (Android 11+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && AndroidAutomation.canTakeScreenshots()) {
            val shot = runCatching { svc.screenshot() }.getOrNull()
            val bmp = shot?.getOrNull()
            if (bmp != null) {
                val scaled = if (bmp.width > maxWidth) {
                    val h = (bmp.height.toLong() * maxWidth / bmp.width).toInt().coerceAtLeast(1)
                    val out = Bitmap.createScaledBitmap(bmp, maxWidth, h, true)
                    if (out !== bmp) bmp.recycle()
                    out
                } else {
                    bmp
                }
                val jpegBytes = withContext(Dispatchers.Default) {
                    ByteArrayOutputStream().use { bos ->
                        scaled.compress(Bitmap.CompressFormat.JPEG, quality, bos)
                        bos.toByteArray()
                    }
                }
                _latestBitmap.value = scaled
                _latestJpegBase64.value = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
                _frameSizeText.value = "${scaled.width}×${scaled.height} (${jpegBytes.size / 1024} KB)"
                _frameCount.value += 1
                _lastUpdatedText.value = timeFmt.format(Date())
                _lastError.value = null
                _statusText.value = buildString {
                    append(if (_isSharing.value) "LIVE" else "Snapshot")
                    if (appLabel.isNotBlank()) append(" • ").append(appLabel)
                    append(" • ").append(_frameCount.value).append(" frames")
                }
            } else {
                val err = shot?.exceptionOrNull()?.message ?: "Screenshot unavailable"
                _lastError.value = err
                _statusText.value = if (_isSharing.value) "LIVE (UI only)" else "Snapshot (UI only)"
                _lastUpdatedText.value = timeFmt.format(Date())
            }
        } else {
            _lastUpdatedText.value = timeFmt.format(Date())
            _statusText.value = if (_isSharing.value) "LIVE (UI only • Android 11+ for images)" else "UI only"
        }
    }

    private fun extractToolText(obj: JSONObject): String {
        val content = obj.optJSONArray("content")
        if (content != null && content.length() > 0) {
            val first = content.optJSONObject(0)
            val txt = first?.optString("text").orEmpty()
            if (txt.isNotBlank()) return txt
        }
        return obj.optString("text", "")
    }
}
