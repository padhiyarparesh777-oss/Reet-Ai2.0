package ai.antigem.ui.components.pet

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import ai.antigem.MainActivity
import ai.antigem.R
import ai.antigem.data.automation.AutomationAccessibilityService
import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.voice.VoiceCallLaunchActivity
import ai.antigem.data.voice.VoiceCallLauncher
import kotlinx.coroutines.flow.first
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Proactive 3-4 hour check-in ("Tittu! Kya kar rahe ho?") + live phone awareness snapshot.
 * Optionally triggers Reet's voice greeting and/or Live Voice Call.
 */
class PetCheckInWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val raw = runCatching { AuthPreferences(applicationContext).petSettingsJson.first() }.getOrDefault("")
        val settings = PetSettings.fromJson(raw)
        if (settings.checkInHours <= 0) return Result.success()

        // Respect quiet hours (23:00 - 07:00) so Reet doesn't disturb sleep.
        if (settings.checkInQuietHours) {
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            if (hour >= 23 || hour < 7) return Result.success()
        }

        triggerCheckInNow(applicationContext, settings)
        return Result.success()
    }

    companion object {
        private const val TAG = "PetCheckInWorker"
        private const val WORK_NAME = "reet_pet_checkin"
        private const val CHANNEL_ID = "reet_pet_checkin_channel"
        private const val NOTIF_ID = 4981

        fun schedule(context: Context, hours: Int) {
            val wm = WorkManager.getInstance(context.applicationContext)
            if (hours <= 0) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val safeHours = hours.coerceIn(1, 24).toLong()
            val req = PeriodicWorkRequestBuilder<PetCheckInWorker>(safeHours, TimeUnit.HOURS)
                .setInitialDelay(safeHours, TimeUnit.HOURS)
                .build()
            wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= 26) {
                val nm = context.getSystemService(NotificationManager::class.java) ?: return
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(CHANNEL_ID, "Reet Check-Ins", NotificationManager.IMPORTANCE_HIGH).apply {
                            description = "Periodic greetings and updates from Reet"
                        }
                    )
                }
            }
        }

        /** Fires a warm, context-aware check-in immediately (used by both timer and Test button). */
        fun triggerCheckInNow(context: Context, settings: PetSettings) {
            val app = context.applicationContext
            ensureChannel(app)
            val snap = PetPhoneContext.snapshot(app)
            val appPart = if (snap.foregroundApp.isNotBlank() && settings.liveScreenWatch) {
                " Abhi ${snap.foregroundApp} chal raha hai."
            } else ""
            val batPart = if (snap.batteryPct >= 0 && snap.batteryPct <= 25 && !snap.charging) {
                " Battery sirf ${snap.batteryPct}% hai, charge pe laga lena!"
            } else ""
            val msg = "Tittu! Kya kar rahe ho?$appPart$batPart"

            val openIntent = Intent(app, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            val openPi = PendingIntent.getActivity(
                app, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val callIntent = Intent(app, VoiceCallLaunchActivity::class.java).apply {
                action = VoiceCallLauncher.ACTION_CALL
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val callPi = PendingIntent.getActivity(
                app, 1, callIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            runCatching {
                val notif = NotificationCompat.Builder(app, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notif_antigem)
                    .setContentTitle("Reet")
                    .setContentText(msg)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
                    .setContentIntent(openPi)
                    .addAction(0, "Live Call", callPi)
                    .setAutoCancel(true)
                    .build()
                app.getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, notif)
            }.onFailure { Log.w(TAG, "Check-in notification failed: ${it.message}") }

            PetVoiceChat.init(app)
            if (settings.autoCallOnCheckIn) {
                PetVoiceChat.showExternalMessage(msg, speakIt = false, settings = settings)
                PetVoiceChat.startLiveCall(app)
            } else {
                PetVoiceChat.showExternalMessage(msg, speakIt = settings.voiceEnabled, settings = settings)
            }
        }
    }
}

/**
 * Safe daily background reflection & habit log.
 * Records phone context patterns and improvement ideas to local memory (~/.antigem/reet_learning_log.md)
 * WITHOUT blindly modifying app source code or pushing builds on its own.
 */
class PetDailyLearnWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val raw = runCatching { AuthPreferences(applicationContext).petSettingsJson.first() }.getOrDefault("")
        val settings = PetSettings.fromJson(raw)
        if (!settings.dailyLearnEnabled) return Result.success()
        runReflectionNow(applicationContext, settings)
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "reet_daily_learn"
        private const val PREFS = "pet_learning_log"
        private const val KEY_LATEST = "latest_entries"

        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context.applicationContext)
            if (!enabled) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val req = PeriodicWorkRequestBuilder<PetDailyLearnWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(12, TimeUnit.HOURS)
                .build()
            wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        fun latestEntries(context: Context): String {
            return context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_LATEST, "")
                .orEmpty()
        }

        fun runReflectionNow(context: Context, settings: PetSettings): String {
            val app = context.applicationContext
            val snap = PetPhoneContext.snapshot(app)
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
            val installedCount = snap.installedApps.size
            val profileNote = settings.tittuProfile.trim().take(120).ifBlank { "No custom notes saved yet" }
            val suggestion = when {
                snap.batteryPct in 1..30 && !snap.charging -> "Tip: Battery saver mode on kar sakta hoon jab battery < 30% ho."
                snap.foregroundApp.isNotBlank() -> "Noted: Tittu frequently uses ${snap.foregroundApp} around this hour."
                else -> "Ready to learn new shortcuts — tell Reet your favorite daily routines in About Tittu!"
            }
            val entry = "[$ts] App=${snap.foregroundApp.ifBlank { "Home" }} | Battery=${snap.batteryPct}% | WiFi=${if (snap.wifi) "ON" else "OFF"} | Apps=$installedCount | Memory=\"$profileNote\"\n  → $suggestion"

            runCatching {
                val home = LocalEnvironmentManager.getHomeDir(app)
                val logFile = File(home, ".antigem/reet_learning_log.md")
                logFile.parentFile?.mkdirs()
                logFile.appendText("- $entry\n")
            }

            val sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val prev = sp.getString(KEY_LATEST, "").orEmpty()
            val updated = (entry + "\n\n" + prev).lines().take(24).joinToString("\n")
            sp.edit().putString(KEY_LATEST, updated).apply()
            return entry
        }
    }
}

/**
 * Lightweight live phone awareness snapshot (battery, charging, Wi-Fi, active app, installed apps).
 */
object PetPhoneContext {
    data class Snapshot(
        val timeText: String,
        val batteryPct: Int,
        val charging: Boolean,
        val wifi: Boolean,
        val foregroundPackage: String,
        val foregroundApp: String,
        val installedApps: List<String>
    )

    fun snapshot(context: Context): Snapshot {
        val timeText = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
        val batIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = batIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPct = if (level >= 0 && scale > 0) (level * 100 / scale) else -1
        val status = batIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        val wifi = runCatching {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val net = cm?.activeNetwork
            val caps = cm?.getNetworkCapabilities(net)
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }.getOrDefault(false)

        val pkg = AutomationAccessibilityService.instance?.foregroundPackage.orEmpty()
        val pm = context.packageManager
        val appLabel = if (pkg.isNotBlank()) {
            runCatching {
                val ai = pm.getApplicationInfo(pkg, 0)
                pm.getApplicationLabel(ai).toString()
            }.getOrDefault(pkg.substringAfterLast('.'))
        } else ""

        val installed = runCatching {
            val q = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(q, 0)
                .mapNotNull { it.loadLabel(pm)?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
                .distinct()
                .sorted()
        }.getOrDefault(emptyList())

        return Snapshot(timeText, batteryPct, charging, wifi, pkg, appLabel, installed)
    }

    fun compactSummary(context: Context, settings: PetSettings): String {
        val s = snapshot(context)
        val parts = mutableListOf<String>()
        parts += "Time: ${s.timeText}"
        if (s.batteryPct >= 0) parts += "Battery: ${s.batteryPct}%${if (s.charging) " (charging)" else ""}"
        parts += "WiFi: ${if (s.wifi) "ON" else "OFF"}"
        if (s.foregroundApp.isNotBlank()) parts += "Current app: ${s.foregroundApp}"
        if (s.installedApps.isNotEmpty()) parts += "Installed apps (${s.installedApps.size}): ${s.installedApps.take(25).joinToString(", ")}"
        if (settings.tittuProfile.isNotBlank()) parts += "About Tittu: ${settings.tittuProfile.trim().take(500)}"
        return parts.joinToString(" | ")
    }
}
