package ai.antigem.data.guardian

import ai.antigem.data.automation.AndroidAutomation
import ai.antigem.data.power.BatteryAccess
import ai.antigem.data.system.GuardianActions
import ai.antigem.data.system.ReetGuardianTileService
import ai.antigem.ui.components.PermissionUtils
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class GuardianRuntimeState(
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val adaptiveThrottled: Boolean = false,
    val currentIntervalMs: Long = 60_000L,
    val lastTickMs: Long = 0L,
    val lastForegroundPackage: String? = null,
    val statusText: String = "Stopped"
)

data class GuardianPermissionItem(
    val key: String,
    val title: String,
    val description: String,
    val granted: Boolean,
    val requiredFor: String
)

/**
 * Shared application-scoped hub for Module 1 (Phone Guardian & Habit Monitor).
 * Keeps references to [PhoneHabitMonitor], [DeviceTriggerEngine], and [GuardianPolicyEvaluator],
 * persists the user's "Run 24/7" preference, and provides live permission checks + Settings intents.
 */
object GuardianHub {
    private const val PREFS_NAME = "reet_guardian_prefs"
    private const val KEY_RUN_24_7 = "run_24_7_enabled"

    @Volatile private var initialized = false
    @Volatile private var habitMonitorRef: PhoneHabitMonitor? = null
    @Volatile private var triggerEngineRef: DeviceTriggerEngine? = null
    @Volatile private var policyEvaluatorRef: GuardianPolicyEvaluator? = null

    private val _run247Enabled = MutableStateFlow(false)
    val run247Enabled: StateFlow<Boolean> = _run247Enabled.asStateFlow()

    private val _runtimeState = MutableStateFlow(GuardianRuntimeState())
    val runtimeState: StateFlow<GuardianRuntimeState> = _runtimeState.asStateFlow()

    @Synchronized
    fun ensureInit(context: Context) {
        val app = context.applicationContext
        if (initialized) return
        habitMonitorRef = PhoneHabitMonitor(app)
        triggerEngineRef = DeviceTriggerEngine(app)
        policyEvaluatorRef = GuardianPolicyEvaluator(app)
        AppLockManager.init(app)
        _run247Enabled.value = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_RUN_24_7, false)
        runCatching { GuardianActions.setEnabled(app, _run247Enabled.value) }
        initialized = true
    }

    fun habitMonitor(context: Context): PhoneHabitMonitor {
        ensureInit(context)
        return checkNotNull(habitMonitorRef)
    }

    fun triggerEngine(context: Context): DeviceTriggerEngine {
        ensureInit(context)
        return checkNotNull(triggerEngineRef)
    }

    fun policyEvaluator(context: Context): GuardianPolicyEvaluator {
        ensureInit(context)
        return checkNotNull(policyEvaluatorRef)
    }

    fun isRun247Enabled(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_RUN_24_7, false)
    }

    fun setRun247Enabled(context: Context, enabled: Boolean) {
        setRun247FlagOnly(context, enabled)
        val app = context.applicationContext
        if (enabled) {
            ReetGuardianService.start(app)
        } else {
            ReetGuardianService.stop(app)
        }
    }

    internal fun setRun247FlagOnly(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_RUN_24_7, enabled)
            .apply()
        _run247Enabled.value = enabled
        runCatching {
            GuardianActions.setEnabled(app, enabled)
            ReetGuardianTileService.refresh(app)
        }
    }

    internal fun updateRuntimeState(transform: (GuardianRuntimeState) -> GuardianRuntimeState) {
        _runtimeState.value = transform(_runtimeState.value)
    }

    /** Optional integrator helper to connect scene hooks (e.g. Pet/Jarvis/MiniApps) in Step 6. */
    fun registerSceneHook(context: Context, listener: (sceneKey: String, rule: DeviceTriggerRule) -> Unit) {
        triggerEngine(context).registerSceneHook(listener)
    }

    /** Optional integrator helper to forward AI quota usage into Guardian alert policies. */
    fun reportQuotaUsage(context: Context, usedPercent: Int, providerLabel: String = "AI Quota"): GuardianAlert? {
        return policyEvaluator(context).evaluateQuota(usedPercent, providerLabel)
    }

    /** Optional integrator helper to forward repeated error counts into Guardian alert policies. */
    fun reportErrorBurst(context: Context, errorCount: Int, windowMinutes: Int = 10, source: String = "Reet"): GuardianAlert? {
        return policyEvaluator(context).evaluateErrors(errorCount, windowMinutes, source)
    }

    // ------------------------------------------------------------------------------------------------ Permissions

    fun hasOverlayPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

    fun hasAccessibilityPermission(): Boolean = runCatching {
        AndroidAutomation.isServiceRunning()
    }.getOrDefault(false)

    fun checkPermissions(context: Context): List<GuardianPermissionItem> {
        return listOf(
            GuardianPermissionItem(
                key = "usage_access",
                title = "Usage Access",
                description = "Read daily screen time, top apps, and foreground app triggers",
                granted = PhoneHabitMonitor.hasUsageAccess(context),
                requiredFor = "Phone Habits & App Triggers"
            ),
            GuardianPermissionItem(
                key = "overlay",
                title = "Display Over Other Apps",
                description = "Allow optional Guardian/Pet overlay indicators on top of apps",
                granted = hasOverlayPermission(context),
                requiredFor = "Floating Reminders"
            ),
            GuardianPermissionItem(
                key = "notifications",
                title = "Notifications",
                description = "Show the 24/7 persistent status notification and policy alerts",
                granted = PermissionUtils.hasNotificationPermission(context),
                requiredFor = "Foreground Service & Alerts"
            ),
            GuardianPermissionItem(
                key = "battery",
                title = "Unrestricted Battery",
                description = "Prevent Android from stopping Guardian during Doze mode",
                granted = BatteryAccess.unrestricted(context),
                requiredFor = "Reliable 24/7 Operation"
            ),
            GuardianPermissionItem(
                key = "accessibility",
                title = "Accessibility Service",
                description = "Optional screen automation integration for user-approved actions",
                granted = hasAccessibilityPermission(),
                requiredFor = "Automation Integration"
            )
        )
    }

    fun openPermissionSettings(context: Context, key: String) {
        val pkgUri = Uri.fromParts("package", context.packageName, null)
        when (key) {
            "usage_access" -> PhoneHabitMonitor.openUsageAccessSettings(context)
            "overlay" -> startSafe(
                context,
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri),
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
            )
            "notifications" -> {
                val primary = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    }
                } else {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
                }
                startSafe(context, primary, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri))
            }
            "battery" -> BatteryAccess.open(context)
            "accessibility" -> startSafe(
                context,
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                Intent(Settings.ACTION_SETTINGS)
            )
        }
    }

    private fun startSafe(context: Context, vararg intents: Intent) {
        for (intent in intents) {
            val copy = Intent(intent).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            if (runCatching { context.startActivity(copy) }.isSuccess) return
        }
    }
}
