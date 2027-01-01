package ai.antigem.data.guardian

import ai.antigem.R
import ai.antigem.ui.components.PermissionUtils
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Calendar
import java.util.UUID

@Serializable
enum class TriggerConditionType(val label: String) {
    CHARGING_STARTED("Charging started"),
    CHARGING_STOPPED("Charging stopped"),
    BATTERY_BELOW("Battery below %"),
    HEADSET_CONNECTED("Headset connected"),
    HEADSET_DISCONNECTED("Headset disconnected"),
    SCREEN_ON("Screen turned on"),
    SCREEN_OFF("Screen turned off"),
    TIME_WINDOW("Time window"),
    FOREGROUND_APP_OPENED("App opened")
}

@Serializable
enum class TriggerActionType(val label: String) {
    SHOW_NOTIFICATION("Show reminder notification"),
    LOG_EVENT("Log event"),
    ADJUST_THROTTLE("Adjust adaptive throttle"),
    SCENE_HOOK("Trigger scene hook"),
    SHOW_TOAST("Show status toast")
}

@Serializable
data class DeviceTriggerRule(
    val id: String = UUID.randomUUID().toString().take(8),
    val name: String,
    val enabled: Boolean = true,
    val conditionType: TriggerConditionType,
    val thresholdPercent: Int = 20,
    val startMinuteOfDay: Int = 23 * 60,
    val endMinuteOfDay: Int = 7 * 60,
    val targetPackage: String = "",
    val actionType: TriggerActionType = TriggerActionType.SHOW_NOTIFICATION,
    val actionMessage: String = "",
    val throttleMultiplier: Float = 2.0f,
    val sceneHookKey: String = "",
    val cooldownMinutes: Int = 15,
    val lastTriggeredAtMs: Long = 0L,
    val triggerCount: Int = 0
)

@Serializable
data class TriggerEvent(
    val ruleId: String,
    val ruleName: String,
    val conditionType: TriggerConditionType,
    val actionType: TriggerActionType,
    val detail: String,
    val timestampMs: Long = System.currentTimeMillis()
)

sealed class DeviceSignal {
    data class ChargingChanged(val isCharging: Boolean) : DeviceSignal()
    data class BatteryLevel(val percent: Int, val isCharging: Boolean) : DeviceSignal()
    data class HeadsetChanged(val connected: Boolean, val kind: String = "audio") : DeviceSignal()
    data class ScreenChanged(val screenOn: Boolean) : DeviceSignal()
    data class TimeTick(val minuteOfDay: Int) : DeviceSignal()
    data class ForegroundApp(val packageName: String) : DeviceSignal()
}

/**
 * Rule engine for user-configurable device triggers.
 * Persists rules in `filesDir/guardian/triggers.json` and exposes live [StateFlow]s.
 * Only performs safe, user-consented actions (reminder notification, event log,
 * adaptive polling throttle, pluggable scene hook callback, or toast).
 */
class DeviceTriggerEngine(private val context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val guardianDir = File(appContext.filesDir, "guardian").apply { mkdirs() }
    private val rulesFile = File(guardianDir, "triggers.json")
    private val logFile = File(guardianDir, "trigger_log.json")

    private val _rules = MutableStateFlow<List<DeviceTriggerRule>>(emptyList())
    val rules: StateFlow<List<DeviceTriggerRule>> = _rules.asStateFlow()

    private val _recentEvents = MutableStateFlow<List<TriggerEvent>>(emptyList())
    val recentEvents: StateFlow<List<TriggerEvent>> = _recentEvents.asStateFlow()

    private val _activeThrottleMultiplier = MutableStateFlow(1.0f)
    val activeThrottleMultiplier: StateFlow<Float> = _activeThrottleMultiplier.asStateFlow()

    /** Optional integrator callback invoked by [TriggerActionType.SCENE_HOOK]. */
    @Volatile
    var onSceneHook: ((sceneKey: String, rule: DeviceTriggerRule) -> Unit)? = null

    /** Optional integrator callback invoked whenever any trigger fires. */
    @Volatile
    var onEventLogged: ((TriggerEvent) -> Unit)? = null

    init {
        load()
    }

    fun load() {
        synchronized(lock) {
            val loadedRules = runCatching {
                if (rulesFile.isFile) {
                    json.decodeFromString<List<DeviceTriggerRule>>(rulesFile.readText(Charsets.UTF_8))
                } else {
                    null
                }
            }.getOrNull()

            if (loadedRules == null) {
                val defaults = defaultRules()
                _rules.value = defaults
                saveRulesLocked(defaults)
            } else {
                _rules.value = loadedRules
            }

            val loadedLog = runCatching {
                if (logFile.isFile) {
                    json.decodeFromString<List<TriggerEvent>>(logFile.readText(Charsets.UTF_8))
                } else {
                    emptyList()
                }
            }.getOrDefault(emptyList())
            _recentEvents.value = loadedLog
        }
    }

    fun addRule(rule: DeviceTriggerRule) {
        synchronized(lock) {
            val normalized = rule.copy(
                id = rule.id.ifBlank { UUID.randomUUID().toString().take(8) },
                thresholdPercent = rule.thresholdPercent.coerceIn(1, 100),
                throttleMultiplier = rule.throttleMultiplier.coerceIn(1.0f, 6.0f),
                cooldownMinutes = rule.cooldownMinutes.coerceIn(1, 1440)
            )
            val updated = _rules.value + normalized
            _rules.value = updated
            saveRulesLocked(updated)
        }
    }

    fun updateRule(rule: DeviceTriggerRule) {
        synchronized(lock) {
            val normalized = rule.copy(
                thresholdPercent = rule.thresholdPercent.coerceIn(1, 100),
                throttleMultiplier = rule.throttleMultiplier.coerceIn(1.0f, 6.0f),
                cooldownMinutes = rule.cooldownMinutes.coerceIn(1, 1440)
            )
            val updated = _rules.value.map { if (it.id == normalized.id) normalized else it }
            _rules.value = updated
            saveRulesLocked(updated)
        }
    }

    fun deleteRule(ruleId: String) {
        synchronized(lock) {
            val updated = _rules.value.filterNot { it.id == ruleId }
            _rules.value = updated
            saveRulesLocked(updated)
        }
    }

    fun setRuleEnabled(ruleId: String, enabled: Boolean) {
        synchronized(lock) {
            val updated = _rules.value.map {
                if (it.id == ruleId) it.copy(enabled = enabled) else it
            }
            _rules.value = updated
            saveRulesLocked(updated)
        }
    }

    fun clearEvents() {
        synchronized(lock) {
            _recentEvents.value = emptyList()
            saveLogLocked(emptyList())
        }
    }

    fun resetThrottleMultiplier() {
        _activeThrottleMultiplier.value = 1.0f
    }

    fun resetToDefaults() {
        synchronized(lock) {
            val defaults = defaultRules()
            _rules.value = defaults
            saveRulesLocked(defaults)
        }
    }

    fun registerSceneHook(listener: (sceneKey: String, rule: DeviceTriggerRule) -> Unit) {
        onSceneHook = listener
    }

    /**
     * Evaluates all enabled rules against [signal], respecting each rule's cooldown window.
     * Returns the list of newly fired [TriggerEvent]s.
     */
    fun evaluate(signal: DeviceSignal, nowMs: Long = System.currentTimeMillis()): List<TriggerEvent> {
        val fired = ArrayList<TriggerEvent>()
        val updatedRules: List<DeviceTriggerRule>
        val toExecute = ArrayList<Pair<DeviceTriggerRule, String>>()

        synchronized(lock) {
            val current = _rules.value
            var changed = false
            updatedRules = current.map { rule ->
                if (!rule.enabled) return@map rule
                val cooldownMs = rule.cooldownMinutes.coerceAtLeast(1) * 60_000L
                if (rule.lastTriggeredAtMs > 0L && nowMs - rule.lastTriggeredAtMs < cooldownMs) {
                    return@map rule
                }
                val matchDetail = matches(rule, signal) ?: return@map rule
                changed = true
                toExecute += rule to matchDetail
                rule.copy(
                    lastTriggeredAtMs = nowMs,
                    triggerCount = rule.triggerCount + 1
                )
            }
            if (changed) {
                _rules.value = updatedRules
                saveRulesLocked(updatedRules)
            }
        }

        for ((rule, detail) in toExecute) {
            val event = executeAction(rule, detail, nowMs)
            fired += event
        }
        return fired
    }

    private fun matches(rule: DeviceTriggerRule, signal: DeviceSignal): String? {
        return when (rule.conditionType) {
            TriggerConditionType.CHARGING_STARTED ->
                if (signal is DeviceSignal.ChargingChanged && signal.isCharging) "Charger connected" else null
            TriggerConditionType.CHARGING_STOPPED ->
                if (signal is DeviceSignal.ChargingChanged && !signal.isCharging) "Charger disconnected" else null
            TriggerConditionType.BATTERY_BELOW ->
                if (signal is DeviceSignal.BatteryLevel && !signal.isCharging && signal.percent <= rule.thresholdPercent) {
                    "Battery at ${signal.percent}% (threshold ${rule.thresholdPercent}%)"
                } else null
            TriggerConditionType.HEADSET_CONNECTED ->
                if (signal is DeviceSignal.HeadsetChanged && signal.connected) "${signal.kind} headset connected" else null
            TriggerConditionType.HEADSET_DISCONNECTED ->
                if (signal is DeviceSignal.HeadsetChanged && !signal.connected) "${signal.kind} headset disconnected" else null
            TriggerConditionType.SCREEN_ON ->
                if (signal is DeviceSignal.ScreenChanged && signal.screenOn) "Screen turned on" else null
            TriggerConditionType.SCREEN_OFF ->
                if (signal is DeviceSignal.ScreenChanged && !signal.screenOn) "Screen turned off" else null
            TriggerConditionType.TIME_WINDOW ->
                if (signal is DeviceSignal.TimeTick && isMinuteInWindow(signal.minuteOfDay, rule.startMinuteOfDay, rule.endMinuteOfDay)) {
                    "Inside window ${formatMinute(rule.startMinuteOfDay)}–${formatMinute(rule.endMinuteOfDay)}"
                } else null
            TriggerConditionType.FOREGROUND_APP_OPENED ->
                if (signal is DeviceSignal.ForegroundApp &&
                    rule.targetPackage.isNotBlank() &&
                    signal.packageName.equals(rule.targetPackage.trim(), ignoreCase = true)
                ) {
                    "Opened ${signal.packageName}"
                } else null
        }
    }

    private fun executeAction(rule: DeviceTriggerRule, matchDetail: String, nowMs: Long): TriggerEvent {
        val message = rule.actionMessage.ifBlank { "${rule.name}: $matchDetail" }
        val event = TriggerEvent(
            ruleId = rule.id,
            ruleName = rule.name,
            conditionType = rule.conditionType,
            actionType = rule.actionType,
            detail = message,
            timestampMs = nowMs
        )

        recordEvent(event)

        when (rule.actionType) {
            TriggerActionType.SHOW_NOTIFICATION -> postNotification(rule, message)
            TriggerActionType.LOG_EVENT -> Unit // already recorded above
            TriggerActionType.ADJUST_THROTTLE -> {
                _activeThrottleMultiplier.value = rule.throttleMultiplier.coerceIn(1.0f, 6.0f)
            }
            TriggerActionType.SCENE_HOOK -> {
                val key = rule.sceneHookKey.ifBlank { rule.id }
                runCatching { onSceneHook?.invoke(key, rule) }
            }
            TriggerActionType.SHOW_TOAST -> {
                mainHandler.post {
                    runCatching { Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show() }
                }
            }
        }

        runCatching { onEventLogged?.invoke(event) }
        return event
    }

    private fun recordEvent(event: TriggerEvent) {
        synchronized(lock) {
            val updated = (listOf(event) + _recentEvents.value).take(MAX_LOG_ENTRIES)
            _recentEvents.value = updated
            saveLogLocked(updated)
        }
    }

    private fun postNotification(rule: DeviceTriggerRule, message: String) {
        if (!PermissionUtils.hasNotificationPermission(appContext)) return
        runCatching {
            ensureNotificationChannel()
            val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
            val notif = NotificationCompat.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notif_antigem)
                .setContentTitle(rule.name)
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            nm.notify(NOTIF_BASE_ID + (rule.id.hashCode() and 0x7FFF), notif)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Reet Guardian Triggers",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Reminder notifications triggered by your configured device rules"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun saveRulesLocked(rules: List<DeviceTriggerRule>) {
        runCatching {
            guardianDir.mkdirs()
            val tmp = File(guardianDir, "triggers.json.tmp")
            tmp.writeText(json.encodeToString(rules), Charsets.UTF_8)
            if (!tmp.renameTo(rulesFile)) {
                rulesFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun saveLogLocked(events: List<TriggerEvent>) {
        runCatching {
            guardianDir.mkdirs()
            val tmp = File(guardianDir, "trigger_log.json.tmp")
            tmp.writeText(json.encodeToString(events), Charsets.UTF_8)
            if (!tmp.renameTo(logFile)) {
                logFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun defaultRules(): List<DeviceTriggerRule> = listOf(
        DeviceTriggerRule(
            id = "starter_low_bat",
            name = "Low Battery Reminder",
            enabled = false,
            conditionType = TriggerConditionType.BATTERY_BELOW,
            thresholdPercent = 20,
            actionType = TriggerActionType.SHOW_NOTIFICATION,
            actionMessage = "Battery dropped below 20% — consider plugging in or enabling power saver.",
            cooldownMinutes = 30
        ),
        DeviceTriggerRule(
            id = "starter_night_throttle",
            name = "Night Battery Saver Throttle",
            enabled = false,
            conditionType = TriggerConditionType.TIME_WINDOW,
            startMinuteOfDay = 23 * 60,
            endMinuteOfDay = 7 * 60,
            actionType = TriggerActionType.ADJUST_THROTTLE,
            actionMessage = "Reduced background polling rate during night hours.",
            throttleMultiplier = 3.0f,
            cooldownMinutes = 60
        ),
        DeviceTriggerRule(
            id = "starter_headset_scene",
            name = "Headset Connected Hook",
            enabled = false,
            conditionType = TriggerConditionType.HEADSET_CONNECTED,
            actionType = TriggerActionType.LOG_EVENT,
            actionMessage = "Audio headset connected — ready for voice or music.",
            sceneHookKey = "headset_connected",
            cooldownMinutes = 10
        )
    )

    companion object {
        private const val CHANNEL_ID = "reet_guardian_triggers"
        private const val NOTIF_BASE_ID = 4200
        private const val MAX_LOG_ENTRIES = 100

        fun isMinuteInWindow(minuteOfDay: Int, startMinute: Int, endMinute: Int): Boolean {
            val m = minuteOfDay.coerceIn(0, 1439)
            val s = startMinute.coerceIn(0, 1439)
            val e = endMinute.coerceIn(0, 1439)
            return if (s <= e) m in s..e else m >= s || m <= e
        }

        fun formatMinute(minuteOfDay: Int): String {
            val clamped = minuteOfDay.coerceIn(0, 1439)
            return "%02d:%02d".format(clamped / 60, clamped % 60)
        }

        fun currentMinuteOfDay(nowMs: Long = System.currentTimeMillis()): Int {
            val cal = Calendar.getInstance()
            cal.timeInMillis = nowMs
            return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        }
    }
}
