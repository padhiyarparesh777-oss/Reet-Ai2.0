package ai.antigem.data.monitor

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persistent preferences for the Reet AI Monitor Agent.
 */
class MonitorPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _paused = MutableStateFlow(prefs.getBoolean(KEY_PAUSED, false))
    val paused: StateFlow<Boolean> = _paused.asStateFlow()

    private val _aiConsentGiven = MutableStateFlow(prefs.getBoolean(KEY_AI_CONSENT, false))
    val aiConsentGiven: StateFlow<Boolean> = _aiConsentGiven.asStateFlow()

    private val _aiModelSource = MutableStateFlow(prefs.getString(KEY_AI_MODEL_SOURCE, SOURCE_PET_CUSTOM) ?: SOURCE_PET_CUSTOM)
    val aiModelSource: StateFlow<String> = _aiModelSource.asStateFlow()

    private val _maxEvents = MutableStateFlow(prefs.getInt(KEY_MAX_EVENTS, MonitorRetentionPolicy.DEFAULT_MAX_EVENTS))
    val maxEvents: StateFlow<Int> = _maxEvents.asStateFlow()

    private val _maxDays = MutableStateFlow(prefs.getInt(KEY_MAX_DAYS, MonitorRetentionPolicy.DEFAULT_MAX_DAYS))
    val maxDays: StateFlow<Int> = _maxDays.asStateFlow()

    fun setEnabled(value: Boolean) {
        _enabled.value = value
        prefs.edit().putBoolean(KEY_ENABLED, value).apply()
    }

    fun setPaused(value: Boolean) {
        _paused.value = value
        prefs.edit().putBoolean(KEY_PAUSED, value).apply()
    }

    fun setAiConsentGiven(value: Boolean) {
        _aiConsentGiven.value = value
        prefs.edit().putBoolean(KEY_AI_CONSENT, value).apply()
    }

    fun setAiModelSource(value: String) {
        _aiModelSource.value = value
        prefs.edit().putString(KEY_AI_MODEL_SOURCE, value).apply()
    }

    fun setRetention(maxEvents: Int, maxDays: Int) {
        val safeEvents = maxEvents.coerceIn(50, 5_000)
        val safeDays = maxDays.coerceIn(1, 365)
        _maxEvents.value = safeEvents
        _maxDays.value = safeDays
        prefs.edit()
            .putInt(KEY_MAX_EVENTS, safeEvents)
            .putInt(KEY_MAX_DAYS, safeDays)
            .apply()
    }

    fun retentionPolicy(): MonitorRetentionPolicy = MonitorRetentionPolicy(
        maxEvents = _maxEvents.value,
        maxDays = _maxDays.value,
        maxBytes = MonitorRetentionPolicy.DEFAULT_MAX_BYTES,
        minPreservedCrashes = MonitorRetentionPolicy.DEFAULT_MIN_PRESERVED_CRASHES
    )

    var lastExitCheckMs: Long
        get() = prefs.getLong(KEY_LAST_EXIT_CHECK, 0L)
        set(value) { prefs.edit().putLong(KEY_LAST_EXIT_CHECK, value).apply() }

    var lastSuccessfulCheckMs: Long
        get() = prefs.getLong(KEY_LAST_OK_CHECK, 0L)
        set(value) { prefs.edit().putLong(KEY_LAST_OK_CHECK, value).apply() }

    var lastAiRequestMs: Long
        get() = prefs.getLong(KEY_LAST_AI_REQUEST, 0L)
        set(value) { prefs.edit().putLong(KEY_LAST_AI_REQUEST, value).apply() }

    var lastImportedCrashSignature: String
        get() = prefs.getString(KEY_LAST_CRASH_SIG, "").orEmpty()
        set(value) { prefs.edit().putString(KEY_LAST_CRASH_SIG, value).apply() }

    companion object {
        const val PREFS_NAME = "reet_monitor_prefs"
        const val SOURCE_PET_CUSTOM = "pet_custom_openai"
        const val SOURCE_RULE_ONLY = "rule_only"

        private const val KEY_ENABLED = "enabled"
        private const val KEY_PAUSED = "paused"
        private const val KEY_AI_CONSENT = "ai_consent_given"
        private const val KEY_AI_MODEL_SOURCE = "ai_model_source"
        private const val KEY_MAX_EVENTS = "max_events"
        private const val KEY_MAX_DAYS = "max_days"
        private const val KEY_LAST_EXIT_CHECK = "last_exit_check_ms"
        private const val KEY_LAST_OK_CHECK = "last_ok_check_ms"
        private const val KEY_LAST_AI_REQUEST = "last_ai_request_ms"
        private const val KEY_LAST_CRASH_SIG = "last_imported_crash_sig"
    }
}
