package ai.antigem.data.guardian

import ai.antigem.R
import ai.antigem.ui.components.PermissionUtils
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class GuardianPolicyConfig(
    val lowBatteryAlertEnabled: Boolean = true,
    val lowBatteryThreshold: Int = 20,
    val overheatAlertEnabled: Boolean = true,
    val overheatThresholdC: Float = 42.0f,
    val rapidDrainAlertEnabled: Boolean = true,
    val rapidDrainPercentPerHour: Float = 15.0f,
    val repeatedErrorAlertEnabled: Boolean = true,
    val repeatedErrorThreshold: Int = 3,
    val quotaWarningEnabled: Boolean = true,
    val quotaWarningPercent: Int = 80,
    val quietHoursEnabled: Boolean = true,
    val quietStartMinute: Int = 23 * 60,
    val quietEndMinute: Int = 7 * 60
)

@Serializable
enum class GuardianAlertType(val label: String) {
    LOW_BATTERY("Low Battery"),
    OVERHEAT("Overheating"),
    RAPID_DRAIN("Rapid Drain"),
    REPEATED_ERRORS("Repeated Errors"),
    QUOTA_WARNING("AI Quota Warning")
}

@Serializable
enum class GuardianAlertSeverity { INFO, WARNING, CRITICAL }

@Serializable
data class GuardianAlert(
    val id: String = UUID.randomUUID().toString().take(8),
    val type: GuardianAlertType,
    val severity: GuardianAlertSeverity,
    val title: String,
    val message: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val suppressedByQuietHours: Boolean = false
)

data class BatteryHealthSample(
    val levelPercent: Int,
    val temperatureC: Float,
    val isCharging: Boolean,
    val isPowerSaveMode: Boolean,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Evaluates Battery & AI Quota Guardian policies (low battery, overheating, rapid drain,
 * repeated errors, quota thresholds) while honoring user-configured quiet hours.
 */
class GuardianPolicyEvaluator(private val context: Context) {

    private val appContext = context.applicationContext
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val guardianDir = File(appContext.filesDir, "guardian").apply { mkdirs() }
    private val configFile = File(guardianDir, "policy.json")
    private val alertsFile = File(guardianDir, "alerts.json")

    private val sampleHistory = ArrayDeque<BatteryHealthSample>()
    private val lastAlertByType = HashMap<GuardianAlertType, Long>()

    private val _config = MutableStateFlow(GuardianPolicyConfig())
    val config: StateFlow<GuardianPolicyConfig> = _config.asStateFlow()

    private val _alerts = MutableStateFlow<List<GuardianAlert>>(emptyList())
    val alerts: StateFlow<List<GuardianAlert>> = _alerts.asStateFlow()

    private val _lastBatterySample = MutableStateFlow<BatteryHealthSample?>(null)
    val lastBatterySample: StateFlow<BatteryHealthSample?> = _lastBatterySample.asStateFlow()

    init {
        load()
        _lastBatterySample.value = readBatterySample(appContext)
    }

    fun load() {
        synchronized(lock) {
            _config.value = runCatching {
                if (configFile.isFile) {
                    json.decodeFromString<GuardianPolicyConfig>(configFile.readText(Charsets.UTF_8))
                } else {
                    GuardianPolicyConfig()
                }
            }.getOrDefault(GuardianPolicyConfig())

            _alerts.value = runCatching {
                if (alertsFile.isFile) {
                    json.decodeFromString<List<GuardianAlert>>(alertsFile.readText(Charsets.UTF_8))
                } else {
                    emptyList()
                }
            }.getOrDefault(emptyList())
        }
    }

    fun updateConfig(transform: (GuardianPolicyConfig) -> GuardianPolicyConfig) {
        synchronized(lock) {
            val raw = transform(_config.value)
            val normalized = raw.copy(
                lowBatteryThreshold = raw.lowBatteryThreshold.coerceIn(5, 50),
                overheatThresholdC = raw.overheatThresholdC.coerceIn(35f, 55f),
                rapidDrainPercentPerHour = raw.rapidDrainPercentPerHour.coerceIn(5f, 60f),
                repeatedErrorThreshold = raw.repeatedErrorThreshold.coerceIn(2, 20),
                quotaWarningPercent = raw.quotaWarningPercent.coerceIn(50, 99),
                quietStartMinute = raw.quietStartMinute.coerceIn(0, 1439),
                quietEndMinute = raw.quietEndMinute.coerceIn(0, 1439)
            )
            _config.value = normalized
            saveJsonLocked(configFile, json.encodeToString(normalized))
        }
    }

    fun clearAlerts() {
        synchronized(lock) {
            _alerts.value = emptyList()
            lastAlertByType.clear()
            saveJsonLocked(alertsFile, json.encodeToString(emptyList<GuardianAlert>()))
        }
    }

    fun isQuietHoursNow(
        cfg: GuardianPolicyConfig = _config.value,
        minuteOfDay: Int = DeviceTriggerEngine.currentMinuteOfDay()
    ): Boolean {
        if (!cfg.quietHoursEnabled) return false
        return DeviceTriggerEngine.isMinuteInWindow(minuteOfDay, cfg.quietStartMinute, cfg.quietEndMinute)
    }

    /**
     * Reads current battery health from Android's sticky `ACTION_BATTERY_CHANGED` broadcast
     * and evaluates battery policies. Never crashes if the broadcast is unavailable.
     */
    fun evaluateCurrentBattery(): List<GuardianAlert> {
        val sample = readBatterySample(appContext)
        return evaluateBattery(sample)
    }

    fun evaluateBattery(sample: BatteryHealthSample): List<GuardianAlert> {
        _lastBatterySample.value = sample
        val cfg = _config.value
        val now = sample.timestampMs
        val generated = ArrayList<GuardianAlert>()

        synchronized(lock) {
            sampleHistory.addLast(sample)
            // Keep 2 hours of samples for rapid-drain calculation.
            val cutoff = now - 2 * 3_600_000L
            while (sampleHistory.size > 1 && sampleHistory.first().timestampMs < cutoff) {
                sampleHistory.removeFirst()
            }
            while (sampleHistory.size > MAX_SAMPLES) {
                sampleHistory.removeFirst()
            }

            if (cfg.lowBatteryAlertEnabled && !sample.isCharging && sample.levelPercent <= cfg.lowBatteryThreshold) {
                maybeEmit(
                    type = GuardianAlertType.LOW_BATTERY,
                    severity = if (sample.levelPercent <= 10) GuardianAlertSeverity.CRITICAL else GuardianAlertSeverity.WARNING,
                    title = "Low battery (${sample.levelPercent}%)",
                    message = "Battery dropped to ${sample.levelPercent}% — adaptive power throttle is recommended.",
                    nowMs = now,
                    cfg = cfg
                )?.let(generated::add)
            }

            if (cfg.overheatAlertEnabled && sample.temperatureC >= cfg.overheatThresholdC) {
                maybeEmit(
                    type = GuardianAlertType.OVERHEAT,
                    severity = GuardianAlertSeverity.CRITICAL,
                    title = "Phone overheating (${"%.1f".format(sample.temperatureC)}°C)",
                    message = "Battery temperature reached ${"%.1f".format(sample.temperatureC)}°C (limit ${"%.1f".format(cfg.overheatThresholdC)}°C).",
                    nowMs = now,
                    cfg = cfg
                )?.let(generated::add)
            }

            if (cfg.rapidDrainAlertEnabled && !sample.isCharging) {
                computeDrainRatePercentPerHour()?.let { drainRate ->
                    if (drainRate >= cfg.rapidDrainPercentPerHour) {
                        maybeEmit(
                            type = GuardianAlertType.RAPID_DRAIN,
                            severity = GuardianAlertSeverity.WARNING,
                            title = "Rapid battery drain",
                            message = "Draining at ~${"%.1f".format(drainRate)}%/hr (limit ${"%.0f".format(cfg.rapidDrainPercentPerHour)}%/hr).",
                            nowMs = now,
                            cfg = cfg
                        )?.let(generated::add)
                    }
                }
            }
        }

        generated.forEach { notifyIfAllowed(it) }
        return generated
    }

    fun evaluateErrors(
        recentErrorCount: Int,
        windowMinutes: Int = 10,
        sourceLabel: String = "Reet"
    ): GuardianAlert? {
        val cfg = _config.value
        if (!cfg.repeatedErrorAlertEnabled || recentErrorCount < cfg.repeatedErrorThreshold) return null
        val alert = synchronized(lock) {
            maybeEmit(
                type = GuardianAlertType.REPEATED_ERRORS,
                severity = GuardianAlertSeverity.WARNING,
                title = "Repeated errors detected",
                message = "$sourceLabel logged $recentErrorCount errors in the last ${windowMinutes}m.",
                nowMs = System.currentTimeMillis(),
                cfg = cfg
            )
        } ?: return null
        notifyIfAllowed(alert)
        return alert
    }

    fun evaluateQuota(
        usedPercent: Int,
        providerLabel: String = "AI Quota"
    ): GuardianAlert? {
        val cfg = _config.value
        val pct = usedPercent.coerceIn(0, 100)
        if (!cfg.quotaWarningEnabled || pct < cfg.quotaWarningPercent) return null
        val alert = synchronized(lock) {
            maybeEmit(
                type = GuardianAlertType.QUOTA_WARNING,
                severity = if (pct >= 95) GuardianAlertSeverity.CRITICAL else GuardianAlertSeverity.WARNING,
                title = "$providerLabel at $pct%",
                message = "Usage reached $pct% of your configured ${cfg.quotaWarningPercent}% warning threshold.",
                nowMs = System.currentTimeMillis(),
                cfg = cfg
            )
        } ?: return null
        notifyIfAllowed(alert)
        return alert
    }

    private fun computeDrainRatePercentPerHour(): Float? {
        if (sampleHistory.size < 2) return null
        val oldest = sampleHistory.firstOrNull { !it.isCharging } ?: return null
        val newest = sampleHistory.last()
        if (newest.isCharging) return null
        val elapsedMs = newest.timestampMs - oldest.timestampMs
        // Require at least 5 minutes between samples to avoid noisy spikes.
        if (elapsedMs < 5 * 60_000L) return null
        val drop = oldest.levelPercent - newest.levelPercent
        if (drop <= 0) return null
        return drop.toFloat() / (elapsedMs.toFloat() / 3_600_000f)
    }

    private fun maybeEmit(
        type: GuardianAlertType,
        severity: GuardianAlertSeverity,
        title: String,
        message: String,
        nowMs: Long,
        cfg: GuardianPolicyConfig
    ): GuardianAlert? {
        val lastMs = lastAlertByType[type] ?: 0L
        if (lastMs > 0L && nowMs - lastMs < ALERT_COOLDOWN_MS) return null
        lastAlertByType[type] = nowMs
        val suppressed = isQuietHoursNow(cfg)
        val alert = GuardianAlert(
            type = type,
            severity = severity,
            title = title,
            message = message,
            timestampMs = nowMs,
            suppressedByQuietHours = suppressed
        )
        val updated = (listOf(alert) + _alerts.value).take(MAX_ALERTS)
        _alerts.value = updated
        saveJsonLocked(alertsFile, json.encodeToString(updated))
        return alert
    }

    private fun notifyIfAllowed(alert: GuardianAlert) {
        if (alert.suppressedByQuietHours) return
        if (!PermissionUtils.hasNotificationPermission(appContext)) return
        runCatching {
            ensureChannel()
            val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
            val priority = if (alert.severity == GuardianAlertSeverity.CRITICAL) {
                NotificationCompat.PRIORITY_HIGH
            } else {
                NotificationCompat.PRIORITY_DEFAULT
            }
            val notif = NotificationCompat.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notif_antigem)
                .setContentTitle(alert.title)
                .setContentText(alert.message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(alert.message))
                .setAutoCancel(true)
                .setPriority(priority)
                .build()
            nm.notify(NOTIF_BASE_ID + alert.type.ordinal, notif)
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Reet Guardian Alerts",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Battery, temperature, drain, error, and AI quota alerts"
                setShowBadge(true)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun saveJsonLocked(file: File, content: String) {
        runCatching {
            guardianDir.mkdirs()
            val tmp = File(guardianDir, "${file.name}.tmp")
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "reet_guardian_alerts"
        private const val NOTIF_BASE_ID = 4300
        private const val ALERT_COOLDOWN_MS = 30 * 60_000L
        private const val MAX_SAMPLES = 120
        private const val MAX_ALERTS = 80

        fun readBatterySample(context: Context): BatteryHealthSample {
            val intent = runCatching {
                context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            }.getOrNull()
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val pct = if (level >= 0 && scale > 0) ((level * 100) / scale).coerceIn(0, 100) else 100
            val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val saver = pm?.isPowerSaveMode == true
            return BatteryHealthSample(
                levelPercent = pct,
                temperatureC = tempTenths / 10f,
                isCharging = isCharging,
                isPowerSaveMode = saver
            )
        }
    }
}
