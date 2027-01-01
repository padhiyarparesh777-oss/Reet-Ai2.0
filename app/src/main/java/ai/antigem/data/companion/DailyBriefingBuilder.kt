package ai.antigem.data.companion

import ai.antigem.data.andee.brain.NotebookEntry
import ai.antigem.data.andee.brain.NotebookStore
import ai.antigem.data.andee.device.DeviceCommsTools
import ai.antigem.data.andee.device.DeviceInfoTools
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Which daily briefing to build. */
enum class BriefingTime(val label: String) {
    MORNING("Morning"),
    NIGHT("Night")
}

/** User-tunable briefing schedule stored in `companion/briefing.json`. */
data class BriefingSchedule(
    val morningEnabled: Boolean = true,
    val morningHour: Int = 8,
    val morningMinute: Int = 0,
    val nightEnabled: Boolean = true,
    val nightHour: Int = 22,
    val nightMinute: Int = 0
) {
    fun toJson(): JSONObject = JSONObject()
        .put("morning_enabled", morningEnabled)
        .put("morning_hour", morningHour)
        .put("morning_minute", morningMinute)
        .put("night_enabled", nightEnabled)
        .put("night_hour", nightHour)
        .put("night_minute", nightMinute)

    companion object {
        fun fromJson(o: JSONObject): BriefingSchedule = BriefingSchedule(
            morningEnabled = o.optBoolean("morning_enabled", true),
            morningHour = o.optInt("morning_hour", 8).coerceIn(0, 23),
            morningMinute = o.optInt("morning_minute", 0).coerceIn(0, 59),
            nightEnabled = o.optBoolean("night_enabled", true),
            nightHour = o.optInt("night_hour", 22).coerceIn(0, 23),
            nightMinute = o.optInt("night_minute", 0).coerceIn(0, 59)
        )
    }
}

/**
 * Builds sweet feminine Hinglish Morning & Night briefings for Tittu.
 * Device telemetry and personal data are read defensively: missing permissions or unavailable
 * sensors just soften the briefing instead of throwing.
 */
object DailyBriefingBuilder {

    private fun scheduleFile(context: Context): File =
        File(context.filesDir, "companion/briefing.json").apply { parentFile?.mkdirs() }

    fun loadSchedule(context: Context): BriefingSchedule {
        val file = scheduleFile(context)
        if (!file.exists()) return BriefingSchedule()
        return runCatching { BriefingSchedule.fromJson(JSONObject(file.readText())) }
            .getOrDefault(BriefingSchedule())
    }

    fun saveSchedule(context: Context, schedule: BriefingSchedule): BriefingSchedule {
        val clean = schedule.copy(
            morningHour = schedule.morningHour.coerceIn(0, 23),
            morningMinute = schedule.morningMinute.coerceIn(0, 59),
            nightHour = schedule.nightHour.coerceIn(0, 23),
            nightMinute = schedule.nightMinute.coerceIn(0, 59)
        )
        runCatching { scheduleFile(context).writeText(clean.toJson().toString(2)) }
        return clean
    }

    fun formatTimeLabel(hour: Int, minute: Int): String {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return SimpleDateFormat("hh:mm a", Locale.getDefault()).format(cal.time)
    }

    fun build(context: Context, time: BriefingTime): String = when (time) {
        BriefingTime.MORNING -> buildMorning(context)
        BriefingTime.NIGHT -> buildNight(context)
    }

    fun buildMorning(context: Context): String = buildBriefing(context, BriefingTime.MORNING)

    fun buildNight(context: Context): String = buildBriefing(context, BriefingTime.NIGHT)

    private fun buildBriefing(context: Context, time: BriefingTime): String {
        val isMorning = time == BriefingTime.MORNING

        val batteryInfo = runCatching { DeviceInfoTools.getBattery(context) }.getOrNull()
        val status = runCatching { DeviceInfoTools.getDeviceStatus(context) }.getOrNull()

        val batteryPct = batteryInfo?.optInt("percent", -1) ?: -1
        val charging = batteryInfo?.optBoolean("charging", false) ?: false
        val network = status?.optString("network").orEmpty().ifBlank { "unknown" }
        val freeMb = status?.optLong("storage_free_mb", -1L) ?: -1L
        val totalMb = status?.optLong("storage_total_mb", -1L) ?: -1L

        val batteryLine = when {
            batteryPct < 0 -> "Battery ka status abhi nahi mil raha."
            charging -> "Battery $batteryPct% hai aur charging chal rahi hai."
            batteryPct <= 15 -> "Battery sirf $batteryPct% bachi hai, Tittu — charger laga dena."
            !isMorning && batteryPct <= 30 -> "Battery $batteryPct% hai, raat ko charge par laga dena."
            batteryPct <= 30 -> "Battery $batteryPct% hai, thoda kam hai."
            else -> "Battery $batteryPct% hai."
        }

        val storageLine = when {
            freeMb < 0 -> "Storage ka pata nahi chal raha."
            freeMb < 1024 -> "Storage thodi kam hai — sirf ${formatGb(freeMb)} GB free hai."
            totalMb > 0 -> "Storage mein ${formatGb(freeMb)} GB free hai (total ${formatGb(totalMb)} GB)."
            else -> "Storage mein ${formatGb(freeMb)} GB free hai."
        }

        val networkText = when (network.lowercase(Locale.ROOT)) {
            "wifi" -> "wifi se connected ho"
            "cellular" -> "mobile data par ho"
            "ethernet" -> "ethernet se connected ho"
            "offline" -> "abhi offline ho, Tittu"
            else -> "network status '$network' hai"
        }
        val networkLine = if (isMorning) "Aaj $networkText." else "Abhi $networkText."

        val calendarLine = buildCalendarLine(context, isMorning)
        val commsLine = buildCommsLine(context)
        val taskLine = buildTaskLine(context, isMorning)

        return if (isMorning) {
            buildString {
                append("Shubh subah, Tittu! ☀️ Main bata rahi hoon aaj ka quick update.\n")
                append(batteryLine).append('\n')
                append(storageLine).append('\n')
                append(networkLine).append('\n')
                append(calendarLine).append('\n')
                append(commsLine).append('\n')
                append(taskLine).append('\n')
                append("Aaj ka din shubh ho, Tittu! Kuch bhi chahiye toh main yahin hoon.")
            }
        } else {
            buildString {
                append("Shubh raat, Tittu! 🌙 Din khatam hua, main ek chhota summary de rahi hoon.\n")
                append(batteryLine).append('\n')
                append(storageLine).append('\n')
                append(networkLine).append('\n')
                append(calendarLine).append('\n')
                append(commsLine).append('\n')
                append(taskLine).append('\n')
                append("Ab phone side rakho aur aaram karo, Tittu. Kal subah main phir bataungi.")
            }
        }
    }

    private fun buildCalendarLine(context: Context, isMorning: Boolean): String {
        val cal = runCatching { DeviceCommsTools.getCalendar(context, daysAhead = 1, limit = 6) }.getOrNull()
        val events: JSONArray? = if (cal?.optBoolean("ok") == true) cal.optJSONArray("events") else null
        if (events == null) {
            return if (isMorning) "Calendar permission nahi hai, isliye main aaj ke events nahi bata sakti."
            else "Calendar permission nahi hai, isliye main kal ke events nahi bata sakti."
        }
        if (events.length() == 0) {
            return if (isMorning) "Aaj calendar khaali hai." else "Kal ke calendar mein abhi koi event nahi hai."
        }
        val shown = (0 until minOf(events.length(), 3)).mapNotNull { i ->
            val o = events.optJSONObject(i) ?: return@mapNotNull null
            val title = o.optString("title").trim().ifBlank { "Untitled event" }
            val startMs = o.optLong("start_ms", 0L)
            if (startMs > 0L) "$title (${formatEventTime(startMs)})" else title
        }
        if (shown.isEmpty()) {
            return if (isMorning) "Aaj calendar khaali hai." else "Kal ke calendar mein abhi koi event nahi hai."
        }
        val count = events.length()
        val noun = if (count == 1) "1 event hai" else "$count events hain"
        val head = if (isMorning) "Aaj calendar mein $noun" else "Aane wale kal ke calendar mein $noun"
        val tail = if (events.length() > shown.size) " aur bhi hain." else "."
        return "$head: ${shown.joinToString(", ")}$tail"
    }

    private fun buildCommsLine(context: Context): String {
        val callLog = runCatching { DeviceCommsTools.getCallLog(context, limit = 20) }.getOrNull()
        val missedCount: Int? = if (callLog?.optBoolean("ok") == true) {
            val calls = callLog.optJSONArray("calls")
            if (calls != null) (0 until calls.length()).count { i ->
                calls.optJSONObject(i)?.optString("type") == "missed"
            } else 0
        } else null

        val sms = runCatching { DeviceCommsTools.readSms(context, limit = 20) }.getOrNull()
        val smsCount: Int? = if (sms?.optBoolean("ok") == true) {
            val messages = sms.optJSONArray("messages")
            if (messages != null) {
                val now = System.currentTimeMillis()
                val dayMs = 24L * 60L * 60L * 1000L
                (0 until messages.length()).count { i ->
                    val o = messages.optJSONObject(i) ?: return@count false
                    val type = o.optString("type")
                    val date = o.optLong("date_ms", 0L)
                    type != "sent" && (date == 0L || now - date <= dayMs)
                }
            } else 0
        } else null

        if (missedCount == null && smsCount == null) {
            return "Call log aur SMS permission nahi hai, isliye main missed calls aur messages nahi bata sakti."
        }
        if (missedCount == 0 && smsCount == 0) {
            return "Koi missed call ya naya SMS pending nahi hai."
        }
        val missedPart = when {
            missedCount == null -> null
            missedCount == 0 -> "koi missed call nahi"
            missedCount == 1 -> "1 missed call"
            else -> "$missedCount missed calls"
        }
        val smsPart = when {
            smsCount == null -> null
            smsCount == 0 -> "koi naya SMS nahi"
            smsCount == 1 -> "1 naya SMS"
            else -> "$smsCount naye SMS"
        }
        return buildString {
            append("Pichle 24 ghante mein ")
            append(listOfNotNull(missedPart, smsPart).joinToString(" aur "))
            append(" aaya hai.")
            if (missedCount == null) append(" Call log permission nahi hai.")
            if (smsCount == null) append(" SMS permission nahi hai.")
        }
    }

    private fun buildTaskLine(context: Context, isMorning: Boolean): String {
        val pending: List<NotebookEntry> = runCatching {
            NotebookStore.list(context, category = "todo", limit = 100).filter { !it.done }
        }.getOrDefault(emptyList())
        val notes: List<NotebookEntry> = runCatching {
            NotebookStore.list(context, category = "note", limit = 100)
        }.getOrDefault(emptyList())

        val taskText = when {
            pending.isEmpty() -> {
                if (isMorning) "Koi pending task nahi hai, badhiya!"
                else "Saare tasks complete hain, badhiya!"
            }
            pending.size == 1 -> "1 pending task hai: ${pending.first().title.ifBlank { "untitled" }}."
            else -> {
                val firstFew = pending.take(3).joinToString(", ") { it.title.ifBlank { "untitled" } }
                val more = if (pending.size > 3) " aur bhi" else ""
                "${pending.size} pending tasks hain: $firstFew$more."
            }
        }
        val notesText = if (notes.isNotEmpty()) " ${notes.size} saved note${if (notes.size == 1) "" else "s"} bhi hain." else ""
        return taskText + notesText
    }

    private fun formatGb(mb: Long): String =
        String.format(Locale.US, "%.1f", mb / 1024.0)

    private fun formatEventTime(ms: Long): String {
        val eventCal = Calendar.getInstance().apply { timeInMillis = ms }
        val now = Calendar.getInstance()
        val sameDay = eventCal.get(Calendar.YEAR) == now.get(Calendar.YEAR) &&
            eventCal.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR)
        val time = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(ms))
        if (sameDay) return time
        val day = SimpleDateFormat("EEE, dd MMM", Locale.getDefault()).format(Date(ms))
        return "$day $time"
    }
}
