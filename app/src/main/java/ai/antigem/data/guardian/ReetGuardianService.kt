package ai.antigem.data.guardian

import ai.antigem.MainActivity
import ai.antigem.R
import ai.antigem.data.smartlife.RoutineAutomationStore
import ai.antigem.ui.components.PermissionUtils
import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 24/7 user-consented foreground service for Phone Guardian & Habit Monitor.
 *
 * - Returns `START_STICKY` while running so Android can recover it if killed under memory pressure.
 * - Uses a low-importance persistent notification with Pause / Resume / Stop actions.
 * - Compatible with Android 14+ foregroundServiceType (`FOREGROUND_SERVICE_TYPE_SPECIAL_USE`).
 * - Applies adaptive polling throttle when battery < 20% or battery saver mode is active.
 * - Safely checks `POST_NOTIFICATIONS` before updating alerts.
 */
class ReetGuardianService : Service() {

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var loopJob: Job? = null
    private var receiverRegistered = false
    private var isPaused = false
    private var lastChargingState: Boolean? = null
    private var lastBatteryLevel: Int? = null
    private var lastForegroundPkg: String? = null
    private var lastTimeTickHhmm: String? = null
    private var lastHabitRefreshMs = 0L

    private val deviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (isPaused) return
            val engine = GuardianHub.triggerEngine(context)
            val policy = GuardianHub.policyEvaluator(context)

            when (intent.action) {
                Intent.ACTION_POWER_CONNECTED -> {
                    val changed = lastChargingState != true
                    lastChargingState = true
                    engine.evaluate(DeviceSignal.ChargingChanged(true))
                    if (changed) {
                        dispatchRoutineTrigger(context, "charging_on") {
                            RoutineAutomationStore.onChargingChanged(it, true)
                        }
                    }
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    val changed = lastChargingState != false
                    lastChargingState = false
                    engine.evaluate(DeviceSignal.ChargingChanged(false))
                    if (changed) {
                        dispatchRoutineTrigger(context, "charging_off") {
                            RoutineAutomationStore.onChargingChanged(it, false)
                        }
                    }
                }
                Intent.ACTION_BATTERY_CHANGED -> {
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                    val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                        status == BatteryManager.BATTERY_STATUS_FULL
                    if (level >= 0 && scale > 0) {
                        val pct = ((level * 100) / scale).coerceIn(0, 100)
                        if (lastChargingState != null && lastChargingState != isCharging) {
                            engine.evaluate(DeviceSignal.ChargingChanged(isCharging))
                            dispatchRoutineTrigger(context, "charging_changed") {
                                RoutineAutomationStore.onChargingChanged(it, isCharging)
                            }
                        }
                        lastChargingState = isCharging
                        engine.evaluate(DeviceSignal.BatteryLevel(pct, isCharging))
                        if (lastBatteryLevel != pct) {
                            lastBatteryLevel = pct
                            dispatchRoutineTrigger(context, "battery_level") {
                                RoutineAutomationStore.onBatteryLevelChanged(it, pct, isCharging)
                            }
                        }
                    }
                    policy.evaluateCurrentBattery()
                }
                Intent.ACTION_HEADSET_PLUG -> {
                    val state = intent.getIntExtra("state", -1)
                    if (state == 0 || state == 1) {
                        val connected = state == 1
                        engine.evaluate(DeviceSignal.HeadsetChanged(connected = connected, kind = "Wired"))
                        dispatchRoutineTrigger(context, "headset_plug") {
                            RoutineAutomationStore.onHeadphonesChanged(it, connected)
                        }
                    }
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val label = safeBluetoothName(context, intent)
                    engine.evaluate(DeviceSignal.HeadsetChanged(connected = true, kind = label))
                    dispatchRoutineTrigger(context, "bt_connected") {
                        RoutineAutomationStore.onHeadphonesChanged(it, true)
                    }
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val label = safeBluetoothName(context, intent)
                    engine.evaluate(DeviceSignal.HeadsetChanged(connected = false, kind = label))
                    dispatchRoutineTrigger(context, "bt_disconnected") {
                        RoutineAutomationStore.onHeadphonesChanged(it, false)
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    engine.evaluate(DeviceSignal.ScreenChanged(true))
                }
                Intent.ACTION_SCREEN_OFF -> {
                    engine.evaluate(DeviceSignal.ScreenChanged(false))
                }
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                    updateNotification()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        GuardianHub.ensureInit(this)
        if (!enterForegroundSafely()) {
            stopSelf()
            return
        }
        registerDeviceReceiver()
        GuardianHub.updateRuntimeState {
            it.copy(isRunning = true, isPaused = false, statusText = "Active")
        }
        startPollingLoop()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        GuardianHub.ensureInit(this)
        when (intent?.action) {
            ACTION_STOP -> {
                GuardianHub.setRun247FlagOnly(this, false)
                stopGuardianSafely()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                isPaused = true
                GuardianHub.updateRuntimeState {
                    it.copy(isRunning = true, isPaused = true, statusText = "Paused")
                }
                updateNotification()
                return START_STICKY
            }
            ACTION_RESUME -> {
                isPaused = false
                GuardianHub.updateRuntimeState {
                    it.copy(isRunning = true, isPaused = false, statusText = "Active")
                }
                updateNotification()
                return START_STICKY
            }
            ACTION_REFRESH_NOW -> {
                if (!isPaused) {
                    scope.launch { runMonitoringTick(forceHabitRefresh = true) }
                }
            }
            else -> {
                if (!enterForegroundSafely()) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        loopJob?.cancel()
        scope.cancel()
        unregisterDeviceReceiver()
        GuardianHub.updateRuntimeState {
            it.copy(isRunning = false, isPaused = false, adaptiveThrottled = false, statusText = "Stopped")
        }
        removeForeground()
        super.onDestroy()
    }

    private fun startPollingLoop() {
        loopJob?.cancel()
        loopJob = scope.launch {
            // Immediate initial snapshot refresh (non-blocking for onCreate).
            runMonitoringTick(forceHabitRefresh = true)
            while (isActive) {
                val intervalMs = computeAdaptiveIntervalMs()
                delay(intervalMs)
                if (!isPaused) {
                    runMonitoringTick(forceHabitRefresh = false)
                }
            }
        }
    }

    private suspend fun runMonitoringTick(forceHabitRefresh: Boolean) {
        val now = System.currentTimeMillis()
        val habitMonitor = GuardianHub.habitMonitor(this)
        val engine = GuardianHub.triggerEngine(this)
        val policy = GuardianHub.policyEvaluator(this)

        val battery = policy.evaluateCurrentBattery()
        val sample = policy.lastBatterySample.value
        val throttled = sample != null && (!sample.isCharging && sample.levelPercent < LOW_BATTERY_THROTTLE_PERCENT || sample.isPowerSaveMode)
        val intervalMs = computeAdaptiveIntervalMs()

        // Evaluate time-window trigger rules.
        engine.evaluate(DeviceSignal.TimeTick(DeviceTriggerEngine.currentMinuteOfDay(now)), now)
        if (!isPaused) {
            val hhmm = SimpleDateFormat("HH:mm", Locale.US).format(Date(now))
            if (hhmm != lastTimeTickHhmm) {
                lastTimeTickHhmm = hhmm
                dispatchRoutineTrigger(this, "time_tick") {
                    RoutineAutomationStore.onTimeTick(it, hhmm)
                }
            }
        }

        // Check foreground app trigger safely (only if Usage Access is already granted).
        val fgPkg = habitMonitor.getForegroundPackageNow()
        if (!fgPkg.isNullOrBlank() && fgPkg != lastForegroundPkg) {
            lastForegroundPkg = fgPkg
            engine.evaluate(DeviceSignal.ForegroundApp(fgPkg), now)
            if (!isPaused) {
                dispatchRoutineTrigger(this, "app_opened") {
                    RoutineAutomationStore.onAppOpened(it, fgPkg)
                }
            }
        }

        // Refresh full daily habit snapshot every 5 min (or 15 min when throttled) to save battery.
        val habitMinGapMs = if (throttled) 15 * 60_000L else 5 * 60_000L
        if (forceHabitRefresh || (now - lastHabitRefreshMs) >= habitMinGapMs) {
            lastHabitRefreshMs = now
            runCatching { habitMonitor.refreshToday() }
        }

        val status = when {
            isPaused -> "Paused"
            battery.isNotEmpty() -> "Alert: ${battery.first().title}"
            throttled -> "Active (Power-Saver Throttle)"
            else -> "Active"
        }

        GuardianHub.updateRuntimeState {
            it.copy(
                isRunning = true,
                isPaused = isPaused,
                adaptiveThrottled = throttled,
                currentIntervalMs = intervalMs,
                lastTickMs = now,
                lastForegroundPackage = fgPkg ?: it.lastForegroundPackage,
                statusText = status
            )
        }
        updateNotification()
    }

    private fun computeAdaptiveIntervalMs(): Long {
        val policy = GuardianHub.policyEvaluator(this)
        val engine = GuardianHub.triggerEngine(this)
        val sample = policy.lastBatterySample.value
        val lowBatOrSaver = sample != null && (
            (!sample.isCharging && sample.levelPercent < LOW_BATTERY_THROTTLE_PERCENT) ||
                sample.isPowerSaveMode
            )
        val base = BASE_INTERVAL_MS
        val saverFactor = if (lowBatOrSaver) 3.0f else 1.0f
        val triggerFactor = engine.activeThrottleMultiplier.value.coerceIn(1.0f, 6.0f)
        return (base * saverFactor * triggerFactor).toLong().coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)
    }

    private fun dispatchRoutineTrigger(context: Context, label: String, block: (Context) -> Unit) {
        val appCtx = context.applicationContext
        scope.launch {
            runCatching { block(appCtx) }
                .onFailure { Log.w(TAG, "SmartLife trigger '$label' failed: ${it.message}") }
        }
    }

    private fun enterForegroundSafely(): Boolean {
        return try {
            ensureChannel()
            val notif = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notif)
            }
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Cannot start Guardian foreground service (security): ${e.message}")
            false
        } catch (e: IllegalStateException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                Log.w(TAG, "Guardian foreground service start not allowed in background: ${e.message}")
            } else {
                Log.w(TAG, "Cannot start Guardian foreground service (state): ${e.message}")
            }
            false
        } catch (e: RuntimeException) {
            Log.w(TAG, "Cannot start Guardian foreground service: ${e.message}")
            false
        }
    }

    private fun updateNotification() {
        if (!PermissionUtils.hasNotificationPermission(this)) return
        runCatching {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            nm.notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun buildNotification(): Notification {
        val state = GuardianHub.runtimeState.value
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPending = PendingIntent.getActivity(
            this, 0, launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleAction = if (isPaused) ACTION_RESUME else ACTION_PAUSE
        val toggleLabel = if (isPaused) "Resume" else "Pause"
        val toggleIcon = if (isPaused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause
        val togglePending = PendingIntent.getService(
            this, 1,
            Intent(this, ReetGuardianService::class.java).setAction(toggleAction),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopPending = PendingIntent.getService(
            this, 2,
            Intent(this, ReetGuardianService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val intervalMin = (state.currentIntervalMs / 60_000L).coerceAtLeast(1L)
        val body = when {
            isPaused -> "Paused · Tap Resume to continue monitoring"
            state.adaptiveThrottled -> "Power-saver throttle active · every ${intervalMin}m"
            else -> "Monitoring habits & device triggers · every ${intervalMin}m"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_antigem)
            .setContentTitle("Reet Guardian")
            .setContentText(body)
            .setContentIntent(contentPending)
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(toggleIcon, toggleLabel, togglePending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Reet Guardian 24/7",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Persistent low-priority status notification for Reet Phone Guardian"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun registerDeviceReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_HEADSET_PLUG)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(deviceReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(deviceReceiver, filter)
            }
            receiverRegistered = true
        }.onFailure {
            Log.w(TAG, "Could not register Guardian device receiver: ${it.message}")
        }
    }

    private fun unregisterDeviceReceiver() {
        if (!receiverRegistered) return
        runCatching { unregisterReceiver(deviceReceiver) }
        receiverRegistered = false
    }

    private fun stopGuardianSafely() {
        loopJob?.cancel()
        unregisterDeviceReceiver()
        removeForeground()
        stopSelf()
    }

    private fun removeForeground() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun safeBluetoothName(context: Context, intent: Intent): String {
        val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        } ?: return "Bluetooth"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return "Bluetooth"
        }
        return runCatching { device.name?.takeIf { it.isNotBlank() } }.getOrNull() ?: "Bluetooth"
    }

    companion object {
        private const val TAG = "ReetGuardianService"
        private const val CHANNEL_ID = "reet_guardian_channel"
        private const val NOTIFICATION_ID = 4101

        private const val BASE_INTERVAL_MS = 60_000L
        private const val MIN_INTERVAL_MS = 30_000L
        private const val MAX_INTERVAL_MS = 600_000L
        private const val LOW_BATTERY_THROTTLE_PERCENT = 20

        const val ACTION_START = "ai.antigem.guardian.ACTION_START"
        const val ACTION_PAUSE = "ai.antigem.guardian.ACTION_PAUSE"
        const val ACTION_RESUME = "ai.antigem.guardian.ACTION_RESUME"
        const val ACTION_STOP = "ai.antigem.guardian.ACTION_STOP"
        const val ACTION_REFRESH_NOW = "ai.antigem.guardian.ACTION_REFRESH_NOW"

        private fun startServiceSafely(context: Context, action: String, foreground: Boolean = false) {
            val app = context.applicationContext
            val intent = Intent(app, ReetGuardianService::class.java).setAction(action)
            try {
                if (foreground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    app.startForegroundService(intent)
                } else {
                    app.startService(intent)
                }
            } catch (e: IllegalStateException) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                    Log.w(TAG, "Foreground service start not allowed for $action: ${e.message}")
                } else {
                    Log.w(TAG, "Unable to send $action to ReetGuardianService (state): ${e.message}")
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "Unable to send $action to ReetGuardianService (security): ${e.message}")
            } catch (e: RuntimeException) {
                Log.w(TAG, "Unable to send $action to ReetGuardianService: ${e.message}")
            }
        }

        fun start(context: Context) {
            startServiceSafely(context, ACTION_START, foreground = true)
        }

        fun pause(context: Context) {
            startServiceSafely(context, ACTION_PAUSE)
        }

        fun resume(context: Context) {
            startServiceSafely(context, ACTION_RESUME)
        }

        fun stop(context: Context) {
            startServiceSafely(context, ACTION_STOP)
        }

        fun refreshNow(context: Context) {
            startServiceSafely(context, ACTION_REFRESH_NOW)
        }
    }
}
