package ai.antigem.data.andee.device

import android.content.Context
import java.util.Calendar
import java.util.Locale

/**
 * Phase 1 voice/text command router for device status, battery, storage, location,
 * sensors/steps, SMS, call log, calendar, and URL launching.
 */
object Phase1CommandRouter {

    suspend fun tryHandle(context: Context, raw: String): String? {
        val t = raw.trim().lowercase(Locale.ROOT)
        if (t.isEmpty()) return null

        // Battery
        if (Regex("""\b(battery|charge|charging)\b""").containsMatchIn(t) &&
            Regex("""\b(status|level|kitni|check|percent|percentage|batao|show|info|temp|temperature)\b""").containsMatchIn(t) ||
            t == "battery"
        ) {
            return DeviceInfoTools.getBattery(context).optString("summary")
        }

        // Device status (RAM, storage, network, battery)
        if (Regex("""\b(device\s+status|phone\s+status|system\s+status|ram\s+check|storage\s+check|kitna\s+space)\b""").containsMatchIn(t)) {
            val s = DeviceInfoTools.getDeviceStatus(context)
            val bat = s.optJSONObject("battery")?.optInt("percent", -1) ?: -1
            return "Phone: ${s.optString("model")} | Net: ${s.optString("network")} | Bat: $bat% | RAM free: ${s.optLong("ram_free_mb")} MB | Storage free: ${s.optLong("storage_free_mb")} MB"
        }

        // Location
        if (Regex("""\b(my\s+location|where\s+am\s+i|gps\s+location|meri\s+location|current\s+location|location\s+batao)\b""").containsMatchIn(t)) {
            val loc = DeviceInfoTools.getLocation(context)
            return if (loc.optBoolean("ok")) {
                "Location: %.5f, %.5f (±%.0fm, %s)".format(
                    Locale.US,
                    loc.optDouble("latitude"),
                    loc.optDouble("longitude"),
                    loc.optDouble("accuracy_m"),
                    loc.optString("provider")
                )
            } else {
                "Location nahi mili: ${loc.optString("error")}"
            }
        }

        // Step counter
        if (Regex("""\b(step\s+count|steps\s+today|kitne\s+steps|mera\s+step|steps\s+batao)\b""").containsMatchIn(t)) {
            val st = DeviceInfoTools.getStepCount(context)
            return if (st.optBoolean("ok")) "Steps (boot se ab tak): ${st.optLong("steps_since_boot")}"
            else "Steps nahi mile: ${st.optString("error")}"
        }

        // Read SMS
        if (Regex("""\b(read\s+sms|last\s+sms|latest\s+sms|sms\s+padho|sms\s+dikhao|recent\s+sms|new\s+sms|mere\s+sms)\b""").containsMatchIn(t)) {
            val r = DeviceCommsTools.readSms(context, limit = 5)
            if (!r.optBoolean("ok")) return "SMS nahi padh paya: ${r.optString("error")}"
            val arr = r.optJSONArray("messages") ?: return "Koi SMS nahi mila."
            if (arr.length() == 0) return "Koi SMS nahi mila."
            val lines = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                "${o.optString("address")}: ${o.optString("body").take(80)}"
            }
            return "Last ${lines.size} SMS:\n" + lines.joinToString("\n")
        }

        // Recent call log summary (when user asks to read/check calls, not just open call log app)
        if (Regex("""\b(read\s+call\s*log|last\s+calls?|recent\s+calls?\s+batao|missed\s+calls?\s+batao|kiska\s+call\s+aaya)\b""").containsMatchIn(t)) {
            val r = DeviceCommsTools.getCallLog(context, limit = 5)
            if (!r.optBoolean("ok")) return "Call log nahi padh paya: ${r.optString("error")}"
            val arr = r.optJSONArray("calls") ?: return "Koi recent call nahi mila."
            if (arr.length() == 0) return "Koi recent call nahi mila."
            val lines = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val who = o.optString("name").ifBlank { o.optString("number") }
                "$who (${o.optString("type")}, ${o.optLong("duration_sec")}s)"
            }
            return "Last ${lines.size} calls:\n" + lines.joinToString("\n")
        }

        // Read Calendar
        if (Regex("""\b(calendar\s+check|today'?s?\s+events?|upcoming\s+events?|aaj\s+ka\s+calendar|mera\s+calendar|events?\s+batao)\b""").containsMatchIn(t)) {
            val r = DeviceCommsTools.getCalendar(context, daysAhead = 7, limit = 5)
            if (!r.optBoolean("ok")) return "Calendar nahi padh paya: ${r.optString("error")}"
            val arr = r.optJSONArray("events") ?: return "Agle 7 din mein koi event nahi hai."
            if (arr.length() == 0) return "Agle 7 din mein koi event nahi hai."
            val lines = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                "${o.optString("start_time")} — ${o.optString("title")}"
            }
            return "Upcoming events:\n" + lines.joinToString("\n")
        }

        // Quick add calendar event: "add event <title>"
        Regex("""^(?:add\s+(?:calendar\s+)?event|calendar\s+mein\s+add\s+karo)\s+(.+)$""").find(raw.trim())?.let { m ->
            val title = m.groupValues[1].trim()
            if (title.isNotEmpty()) {
                val start = Calendar.getInstance().apply { add(Calendar.HOUR_OF_DAY, 1); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0) }.timeInMillis
                val r = DeviceCommsTools.addCalendarEvent(context, title, start, start + 3_600_000L)
                return if (r.optBoolean("ok")) {
                    if (r.optString("mode") == "direct") "Calendar event add kar diya: $title (${r.optString("start_time")})"
                    else "Calendar app mein '$title' prefill kar diya — save kar do!"
                } else "Calendar event add fail: ${r.optString("error")}"
            }
        }

        // Installed apps count/search
        if (Regex("""\b(list\s+apps|installed\s+apps|kitni\s+apps)\b""").containsMatchIn(t)) {
            val r = DeviceInfoTools.listInstalledApps(context, limit = 250)
            return "Total ${r.optInt("count")} launcher apps installed hain."
        }

        // Open explicit URL
        Regex("""^(?:open\s+url|open\s+site|open\s+website)\s+(\S+)$""", RegexOption.IGNORE_CASE).find(raw.trim())?.let { m ->
            val r = DeviceCommsTools.openUrl(context, m.groupValues[1])
            return if (r.optBoolean("ok")) "URL khol diya: ${r.optString("url")}" else "URL open nahi hua: ${r.optString("error")}"
        }

        return null
    }
}
