package ai.antigem.data.andee.brain

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.UUID

/**
 * Phase 4: Persistent scheduled reminders & lightweight interval/cron scheduler backed by AlarmManager.
 */
data class ScheduledReminder(
    val id: String = UUID.randomUUID().toString().take(8),
    val text: String,
    val triggerAtMs: Long,
    val intervalMinutes: Long = 0L, // 0 = one-shot
    val enabled: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("text", text)
        .put("trigger_at_ms", triggerAtMs)
        .put("interval_minutes", intervalMinutes)
        .put("enabled", enabled)

    companion object {
        fun fromJson(o: JSONObject): ScheduledReminder = ScheduledReminder(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString().take(8) },
            text = o.optString("text"),
            triggerAtMs = o.optLong("trigger_at_ms"),
            intervalMinutes = o.optLong("interval_minutes", 0L),
            enabled = o.optBoolean("enabled", true)
        )
    }
}

object CronScheduler {
    private const val ACTION_REMINDER = "ai.antigem.andee.REMINDER"
    private const val EXTRA_ID = "reminder_id"
    private const val EXTRA_TEXT = "reminder_text"

    private fun storeFile(context: Context): File = File(context.filesDir, "andee/reminders.json").apply {
        parentFile?.mkdirs()
    }

    @Synchronized
    fun list(context: Context): MutableList<ScheduledReminder> {
        val f = storeFile(context)
        if (!f.exists()) return mutableListOf()
        return runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { ScheduledReminder.fromJson(arr.getJSONObject(it)) }.toMutableList()
        }.getOrDefault(mutableListOf())
    }

    @Synchronized
    private fun save(context: Context, list: List<ScheduledReminder>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        storeFile(context).writeText(arr.toString(2))
    }

    fun scheduleInMinutes(context: Context, text: String, delayMinutes: Long, repeatMinutes: Long = 0L): ScheduledReminder {
        val triggerAt = System.currentTimeMillis() + delayMinutes.coerceAtLeast(1L) * 60_000L
        val r = ScheduledReminder(text = text.trim(), triggerAtMs = triggerAt, intervalMinutes = repeatMinutes.coerceAtLeast(0L))
        val all = list(context)
        all.add(r)
        save(context, all)
        armAlarm(context, r)
        return r
    }

    fun cancel(context: Context, id: String): Boolean {
        val all = list(context)
        val next = all.filterNot { it.id == id }
        if (next.size == all.size) return false
        save(context, next)
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        am?.cancel(pendingIntent(context, id, ""))
        return true
    }

    @Synchronized
    internal fun updateTriggerAt(context: Context, id: String, triggerAtMs: Long): ScheduledReminder? {
        val all = list(context)
        val idx = all.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val updated = all[idx].copy(triggerAtMs = triggerAtMs)
        all[idx] = updated
        save(context, all)
        return updated
    }

    fun restoreAll(context: Context) {
        val now = System.currentTimeMillis()
        list(context).filter { it.enabled }.forEach { r ->
            if (r.triggerAtMs > now) armAlarm(context, r)
            else if (r.intervalMinutes > 0L) {
                armAlarm(context, r.copy(triggerAtMs = now + r.intervalMinutes * 60_000L))
            }
        }
    }

    private fun pendingIntent(context: Context, id: String, text: String): PendingIntent {
        val intent = Intent(context, AndeeAlarmReceiver::class.java).apply {
            action = ACTION_REMINDER
            putExtra(EXTRA_ID, id)
            putExtra(EXTRA_TEXT, text)
        }
        return PendingIntent.getBroadcast(
            context,
            id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    internal fun armAlarm(context: Context, r: ScheduledReminder) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = pendingIntent(context, r.id, r.text)
        runCatching {
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.triggerAtMs, pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.triggerAtMs, pi)
            }
        }.onFailure {
            am.set(AlarmManager.RTC_WAKEUP, r.triggerAtMs, pi)
        }
    }

    /** Minimal helper: compute next trigger millis for daily HH:mm. */
    fun nextDailyMillis(hour: Int, minute: Int): Long {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= System.currentTimeMillis()) cal.add(Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis
    }

    fun listJson(context: Context): JSONObject {
        val arr = JSONArray()
        list(context).forEach { arr.put(it.toJson()) }
        return JSONObject().put("count", arr.length()).put("reminders", arr)
    }
}

class AndeeAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> {
                CronScheduler.restoreAll(context)
                return
            }
        }
        val id = intent.getStringExtra("reminder_id") ?: return
        val text = intent.getStringExtra("reminder_text").orEmpty().ifBlank { "Scheduled reminder" }

        val canNotify = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (canNotify) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            val channelId = "andee_reminders"
            if (Build.VERSION.SDK_INT >= 26 && nm != null) {
                nm.createNotificationChannel(
                    NotificationChannel(channelId, "Reet2.0 Reminders", NotificationManager.IMPORTANCE_HIGH)
                )
            }
            val notif = NotificationCompat.Builder(context, channelId)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle("Reet2.0 Reminder")
                .setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .build()
            runCatching { nm?.notify(id.hashCode(), notif) }
        }

        // Reschedule recurring reminders, remove one-shot
        val all = CronScheduler.list(context)
        val match = all.firstOrNull { it.id == id } ?: return
        if (match.intervalMinutes > 0L) {
            val nextAt = System.currentTimeMillis() + match.intervalMinutes * 60_000L
            val next = CronScheduler.updateTriggerAt(context, id, nextAt) ?: return
            CronScheduler.armAlarm(context, next)
        } else {
            CronScheduler.cancel(context, id)
        }
    }
}
