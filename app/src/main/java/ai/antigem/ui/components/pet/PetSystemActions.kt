package ai.antigem.ui.components.pet

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import android.util.Log
import java.util.Calendar
import java.util.Locale

/**
 * Official Android system-level actions controlled directly by the unified Pet + Jarvis brain.
 * Zero hidden APIs or root required: works even when Accessibility permission is OFF.
 *
 * Supports:
 * - Real Android Clock alarms (with optional day-of-week, e.g. "Saturday 7 am alarm lagao")
 * - Real Android Clock timers ("5 minute timer lagao")
 * - Flashlight / torch toggle ("torch on", "flashlight band karo")
 * - Media volume up/down/set %/mute/unmute
 * - Screen brightness % (when WRITE_SETTINGS is granted; opens official permission screen otherwise)
 * - Connectivity & system panels (Wi-Fi, Internet, Bluetooth, Volume, Display, Location, Battery Saver)
 * - Dialer / SMS composer handoff for spoken phone numbers
 */
object PetSystemActions {
    private const val TAG = "PetSystemActions"

    @Volatile
    private var torchOn: Boolean = false

    fun canWriteSystemSettings(context: Context): Boolean {
        return runCatching { Settings.System.canWrite(context) }.getOrDefault(false)
    }

    fun openWriteSettingsPermission(context: Context) {
        runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }.onFailure { Log.w(TAG, "openWriteSettings failed: ${it.message}") }
    }

    /**
     * Parses and executes a system-level voice/text command.
     * Returns a short Hinglish reply if handled, or null if not a system command.
     */
    fun tryHandle(context: Context, raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val t = text.lowercase(Locale.ROOT)

        // 1. Real Android Clock Alarm
        if (t.contains("alarm")) {
            return handleAlarm(context, t)
        }

        // 2. Real Android Clock Timer
        if (t.contains("timer")) {
            return handleTimer(context, t)
        }

        // 3. Flashlight / Torch
        if (Regex("""\b(torch|flashlight|flash\s*light)\b""").containsMatchIn(t)) {
            val turnOn = when {
                Regex("""\b(off|band|close|stop|disable)\b""").containsMatchIn(t) -> false
                Regex("""\b(on|chalu|jalao|start|enable)\b""").containsMatchIn(t) -> true
                else -> !torchOn
            }
            return setTorch(context, turnOn)
        }

        // 4. Volume control
        if (t.contains("volume") || t.contains("awaaz") || t.contains("awaz") || t.contains("sound") ||
            Regex("""\b(mute|unmute)\b""").containsMatchIn(t)
        ) {
            handleVolume(context, t)?.let { return it }
        }

        // 5. Screen Brightness
        if (t.contains("brightness") || t.contains("roshni") || t.contains("light")) {
            handleBrightness(context, t)?.let { return it }
        }

        // 6. System Settings & Connectivity Panels
        handleSettingsPanel(context, t)?.let { return it }

        // 7. Direct phone call / dialer handoff for spoken number (supports optional speaker mode)
        val speakerReq = t.contains("speaker") || t.contains("loudspeaker")
        val cleaned = t.replace(Regex("""\b(?:on|with|pe|par)\s+(?:speaker|loudspeaker)\b"""), "").replace(Regex("""\bdirect\b"""), "").replace(Regex("""\s+"""), " ").trim()
        val callNum = Regex("""^(?:call|dial|phone)\s+(\+?[0-9][0-9\s-]{6,15})$""").find(cleaned)
            ?: Regex("""^(\+?[0-9][0-9\s-]{6,15})\s+(?:ko\s+)?(?:call|dial|phone)\s*(?:karo|lagao)?$""").find(cleaned)
        if (callNum != null) {
            val digits = callNum.groupValues[1].filter { it.isDigit() || it == '+' }
            if (digits.length >= 7) {
                return PetVoiceRouter.dialOrCall(context, digits, speaker = speakerReq, label = digits)
            }
        }

        return null
    }

    fun setAlarm(
        context: Context,
        hour24: Int,
        minute: Int,
        label: String = "Reet2.0 Alarm",
        days: ArrayList<Int>? = null
    ): Boolean {
        return runCatching {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour24.coerceIn(0, 23))
                putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                if (!days.isNullOrEmpty()) {
                    putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, days)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.onFailure { Log.w(TAG, "setAlarm failed: ${it.message}") }.getOrDefault(false)
    }

    private fun handleAlarm(context: Context, t: String): String {
        val timeMatch = Regex("""\b(\d{1,2})(?::(\d{2}))?\s*(a\.?m\.?|p\.?m\.?|baje)?\b""").find(t)
            ?: return run {
                runCatching {
                    context.startActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                "Clock alarms khol diye — time batao toh seedha alarm laga doon!"
            }

        var hour = timeMatch.groupValues[1].toIntOrNull() ?: return "Time samajh nahi aaya, jaise '7 am alarm' bolo."
        val minute = timeMatch.groupValues[2].toIntOrNull() ?: 0
        val meridiem = timeMatch.groupValues[3].replace(".", "").lowercase(Locale.ROOT)
        val isMorning = t.contains("subah") || t.contains("morning") || meridiem == "am"
        val isEvening = t.contains("shaam") || t.contains("sham") || t.contains("raat") || t.contains("night") ||
            t.contains("dopahar") || meridiem == "pm"

        if (isEvening && hour in 1..11) hour += 12
        if (isMorning && hour == 12) hour = 0
        if (hour !in 0..23 || minute !in 0..59) return "Valid time batao Tittu (0–23 ghante)."

        val dayMap = listOf(
            listOf("sunday", "ravivar", "itwar") to Calendar.SUNDAY,
            listOf("monday", "somvar") to Calendar.MONDAY,
            listOf("tuesday", "mangalvar") to Calendar.TUESDAY,
            listOf("wednesday", "budhvar") to Calendar.WEDNESDAY,
            listOf("thursday", "guruvar") to Calendar.THURSDAY,
            listOf("friday", "shukravar") to Calendar.FRIDAY,
            listOf("saturday", "shanivar") to Calendar.SATURDAY
        )
        val days = ArrayList<Int>()
        var dayLabel = ""
        for ((words, calDay) in dayMap) {
            if (words.any { t.contains(it) }) {
                days.add(calDay)
                dayLabel = words.first().replaceFirstChar(Char::uppercase)
            }
        }
        if (days.isEmpty() && (t.contains("tomorrow") || t.contains("kal"))) {
            val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, 1) }
            dayLabel = "Tomorrow"
            days.add(cal.get(Calendar.DAY_OF_WEEK))
        }

        val ok = setAlarm(
            context = context,
            hour24 = hour,
            minute = minute,
            label = if (dayLabel.isNotBlank()) "Reet2.0 ($dayLabel)" else "Reet2.0 Alarm",
            days = days.takeIf { it.isNotEmpty() }
        )
        val formatted = "%02d:%02d".format(hour, minute)
        return if (ok) {
            val prefix = if (dayLabel.isNotBlank()) "$dayLabel " else ""
            "$prefix$formatted ka alarm Clock app mein set kar rahi hoon!"
        } else {
            "Clock app alarm intent handle nahi kar paya."
        }
    }

    private fun handleTimer(context: Context, t: String): String {
        val m = Regex("""\b(\d+)\s*(hour|hr|hrs|ghanta|ghante|minute|min|mins|sec|second|seconds)\b""").find(t)
            ?: return "Timer ka duration batao, jaise '5 minute timer'."
        val value = m.groupValues[1].toIntOrNull() ?: return "Timer duration invalid hai."
        val unit = m.groupValues[2]
        val seconds = when {
            unit.startsWith("h") || unit.startsWith("ghant") -> value * 3600
            unit.startsWith("m") -> value * 60
            else -> value
        }.coerceIn(1, 86400)

        val ok = runCatching {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                putExtra(AlarmClock.EXTRA_MESSAGE, "Reet2.0 Timer")
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        return if (ok) "$value $unit ka timer set kar diya!" else "Clock app timer start nahi ho paya."
    }

    fun setTorch(context: Context, enable: Boolean): String {
        return runCatching {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                ?: return "CameraManager unavailable hai."
            val camId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return "Is phone pe flashlight available nahi mili."
            cm.setTorchMode(camId, enable)
            torchOn = enable
            if (enable) "Flashlight ON kar di Tittu!" else "Flashlight OFF kar di!"
        }.getOrElse { e ->
            Log.w(TAG, "Torch failed: ${e.message}")
            "Flashlight toggle fail hua: ${e.message ?: "error"}"
        }
    }

    fun adjustVolume(context: Context, up: Boolean): String {
        return runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return "AudioManager unavailable hai."
            val dir = if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            "Media volume ${(cur * 100) / max}% kar diya!"
        }.getOrElse { "Volume change nahi ho paya." }
    }

    private fun handleVolume(context: Context, t: String): String? {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
        val pctMatch = Regex("""\b(\d{1,3})\s*%?""").find(t.substringAfter("volume", t))
        return when {
            t.contains("unmute") -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                "Volume unmute kar diya!"
            }
            t.contains("mute") || t.contains("silent") -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                "Volume mute kar diya!"
            }
            t.contains("full") || t.contains("max") -> {
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, max, AudioManager.FLAG_SHOW_UI)
                "Media volume 100% kar diya!"
            }
            Regex("""\b(up|badha|badhao|increase|zyada|high|louder)\b""").containsMatchIn(t) -> adjustVolume(context, up = true)
            Regex("""\b(down|kam|decrease|low|lower|dheere)\b""").containsMatchIn(t) -> adjustVolume(context, up = false)
            pctMatch != null && t.contains("volume") -> {
                val pct = pctMatch.groupValues[1].toInt().coerceIn(0, 100)
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val level = (pct * max) / 100
                am.setStreamVolume(AudioManager.STREAM_MUSIC, level, AudioManager.FLAG_SHOW_UI)
                "Media volume $pct% set kar diya!"
            }
            t.contains("volume") -> {
                openPanel(context, if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_VOLUME else Settings.ACTION_SOUND_SETTINGS)
                "Volume panel khol diya!"
            }
            else -> null
        }
    }

    private fun handleBrightness(context: Context, t: String): String? {
        if (!t.contains("brightness") && !t.contains("roshni")) return null
        val pctMatch = Regex("""\b(\d{1,3})\s*%?""").find(t)
        val targetPct = when {
            t.contains("full") || t.contains("max") -> 100
            t.contains("low") || t.contains("min") || t.contains("kam") -> 15
            t.contains("medium") || t.contains("half") -> 50
            pctMatch != null -> pctMatch.groupValues[1].toInt().coerceIn(5, 100)
            else -> null
        } ?: run {
            openPanel(context, Settings.ACTION_DISPLAY_SETTINGS)
            return "Display / brightness settings khol di!"
        }

        if (!canWriteSystemSettings(context)) {
            openWriteSettingsPermission(context)
            return "Brightness change karne ke liye 'Modify system settings' allow karo Tittu!"
        }

        return runCatching {
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            val value = ((targetPct / 100f) * 255f).toInt().coerceIn(10, 255)
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
            "Brightness $targetPct% set kar di!"
        }.getOrElse { "Brightness set nahi ho payi." }
    }

    fun openPanel(context: Context, action: String): Boolean {
        return runCatching {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }

    private fun handleSettingsPanel(context: Context, t: String): String? {
        val hasIntentWord = Regex("""\b(wifi|wi-fi|internet|bluetooth|hotspot|location|gps|battery\s*saver|display\s*settings|sound\s*settings|airplane|flight\s*mode)\b""").containsMatchIn(t)
        if (!hasIntentWord) return null
        return when {
            t.contains("wifi") || t.contains("wi-fi") -> {
                openPanel(context, if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS)
                "Wi-Fi panel khol diya!"
            }
            t.contains("internet") -> {
                openPanel(context, if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIRELESS_SETTINGS)
                "Internet panel khol diya!"
            }
            t.contains("bluetooth") -> {
                openPanel(context, Settings.ACTION_BLUETOOTH_SETTINGS)
                "Bluetooth settings khol di!"
            }
            t.contains("location") || t.contains("gps") -> {
                openPanel(context, Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                "Location settings khol di!"
            }
            t.contains("battery saver") -> {
                openPanel(context, Settings.ACTION_BATTERY_SAVER_SETTINGS)
                "Battery Saver settings khol di!"
            }
            t.contains("airplane") || t.contains("flight mode") -> {
                openPanel(context, Settings.ACTION_AIRPLANE_MODE_SETTINGS)
                "Airplane mode settings khol di!"
            }
            t.contains("display settings") -> {
                openPanel(context, Settings.ACTION_DISPLAY_SETTINGS)
                "Display settings khol di!"
            }
            t.contains("sound settings") -> {
                openPanel(context, Settings.ACTION_SOUND_SETTINGS)
                "Sound settings khol di!"
            }
            else -> null
        }
    }
}
