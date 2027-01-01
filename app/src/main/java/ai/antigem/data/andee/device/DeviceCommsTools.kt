package ai.antigem.data.andee.device

import ai.antigem.ui.components.pet.PetContactResolver
import ai.antigem.ui.components.pet.PetContactResult
import ai.antigem.ui.components.pet.PetDeepLinks
import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CallLog
import android.provider.Telephony
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Phase 1: Personal device communication & productivity tools:
 * - read_sms, send_sms (safe composer fallback when direct SEND_SMS isn't granted or confirm=false)
 * - get_call_log
 * - search_contacts (reuses Reet2.0's PetContactResolver)
 * - get_calendar, add_calendar_event
 * - open_url, launch_app
 */
object DeviceCommsTools {

    private fun hasPerm(context: Context, perm: String): Boolean =
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED

    private fun fmtTime(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

    fun readSms(context: Context, limit: Int = 15, filter: String? = null): JSONObject {
        if (!hasPerm(context, Manifest.permission.READ_SMS)) {
            return JSONObject().put("ok", false).put("error", "READ_SMS permission not granted")
        }
        val cap = limit.coerceIn(1, 50)
        val q = filter?.trim()?.lowercase().orEmpty()
        val arr = JSONArray()
        return runCatching {
            val cols = arrayOf(
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE,
                Telephony.Sms.TYPE
            )
            context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                cols,
                null,
                null,
                "${Telephony.Sms.DATE} DESC"
            )?.use { c ->
                val iAddr = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
                val iBody = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
                val iDate = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
                val iType = c.getColumnIndexOrThrow(Telephony.Sms.TYPE)
                while (c.moveToNext() && arr.length() < cap) {
                    val addr = c.getString(iAddr).orEmpty()
                    val body = c.getString(iBody).orEmpty()
                    if (q.isNotEmpty() && !addr.lowercase().contains(q) && !body.lowercase().contains(q)) continue
                    val date = c.getLong(iDate)
                    val type = when (c.getInt(iType)) {
                        Telephony.Sms.MESSAGE_TYPE_INBOX -> "received"
                        Telephony.Sms.MESSAGE_TYPE_SENT -> "sent"
                        Telephony.Sms.MESSAGE_TYPE_DRAFT -> "draft"
                        else -> "other"
                    }
                    arr.put(
                        JSONObject()
                            .put("address", addr)
                            .put("body", body.take(400))
                            .put("type", type)
                            .put("date_ms", date)
                            .put("time", fmtTime(date))
                    )
                }
            }
            JSONObject().put("ok", true).put("count", arr.length()).put("messages", arr)
        }.getOrElse { e ->
            JSONObject().put("ok", false).put("error", e.message ?: "Failed to read SMS")
        }
    }

    /**
     * Sends an SMS directly ONLY when [confirmDirect] is true and SEND_SMS permission is granted;
     * otherwise safely opens the prefilled system SMS composer for user approval.
     */
    fun sendSms(context: Context, recipient: String, body: String, confirmDirect: Boolean = false): JSONObject {
        val text = body.trim()
        val target = recipient.trim()
        if (target.isEmpty() || text.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "Both recipient and body are required")
        }
        val phone = resolvePhone(context, target)
            ?: return JSONObject().put("ok", false).put("error", "Could not resolve phone number for '$target'")

        if (confirmDirect && hasPerm(context, Manifest.permission.SEND_SMS)) {
            return runCatching {
                @Suppress("DEPRECATION")
                val mgr = context.getSystemService(SmsManager::class.java) ?: SmsManager.getDefault()
                val parts = mgr.divideMessage(text)
                if (parts.size > 1) mgr.sendMultipartTextMessage(phone, null, parts, null, null)
                else mgr.sendTextMessage(phone, null, text, null, null)
                JSONObject().put("ok", true).put("mode", "direct").put("to", phone).put("body", text)
            }.getOrElse { e ->
                JSONObject().put("ok", false).put("error", e.message ?: "SMS send failed")
            }
        }

        return runCatching {
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse(PetDeepLinks.sms(phone, text))).apply {
                putExtra("sms_body", text)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            JSONObject().put("ok", true).put("mode", "composer").put("to", phone).put("body", text)
        }.getOrElse { e ->
            JSONObject().put("ok", false).put("error", e.message ?: "SMS composer failed")
        }
    }

    private fun resolvePhone(context: Context, query: String): String? {
        val digits = query.filter { it.isDigit() || it == '+' }
        if (digits.length >= 6 && query.all { it.isDigit() || it in "+ -()" }) return digits
        return when (val r = PetContactResolver.resolve(context, query)) {
            is PetContactResult.Unique -> r.candidate.primaryPhoneE164
            else -> null
        }
    }

    fun getCallLog(context: Context, limit: Int = 20): JSONObject {
        if (!hasPerm(context, Manifest.permission.READ_CALL_LOG)) {
            return JSONObject().put("ok", false).put("error", "READ_CALL_LOG permission not granted")
        }
        val cap = limit.coerceIn(1, 50)
        val arr = JSONArray()
        return runCatching {
            val cols = arrayOf(
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.NUMBER,
                CallLog.Calls.TYPE,
                CallLog.Calls.DATE,
                CallLog.Calls.DURATION
            )
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                cols,
                null,
                null,
                "${CallLog.Calls.DATE} DESC"
            )?.use { c ->
                val iName = c.getColumnIndexOrThrow(CallLog.Calls.CACHED_NAME)
                val iNum = c.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
                val iType = c.getColumnIndexOrThrow(CallLog.Calls.TYPE)
                val iDate = c.getColumnIndexOrThrow(CallLog.Calls.DATE)
                val iDur = c.getColumnIndexOrThrow(CallLog.Calls.DURATION)
                while (c.moveToNext() && arr.length() < cap) {
                    val type = when (c.getInt(iType)) {
                        CallLog.Calls.INCOMING_TYPE -> "incoming"
                        CallLog.Calls.OUTGOING_TYPE -> "outgoing"
                        CallLog.Calls.MISSED_TYPE -> "missed"
                        CallLog.Calls.REJECTED_TYPE -> "rejected"
                        CallLog.Calls.BLOCKED_TYPE -> "blocked"
                        else -> "other"
                    }
                    val dt = c.getLong(iDate)
                    arr.put(
                        JSONObject()
                            .put("name", c.getString(iName).orEmpty())
                            .put("number", c.getString(iNum).orEmpty())
                            .put("type", type)
                            .put("duration_sec", c.getLong(iDur))
                            .put("date_ms", dt)
                            .put("time", fmtTime(dt))
                    )
                }
            }
            JSONObject().put("ok", true).put("count", arr.length()).put("calls", arr)
        }.getOrElse { e ->
            JSONObject().put("ok", false).put("error", e.message ?: "Call log read failed")
        }
    }

    fun searchContacts(context: Context, query: String): JSONObject {
        if (!hasPerm(context, Manifest.permission.READ_CONTACTS)) {
            return JSONObject().put("ok", false).put("error", "READ_CONTACTS permission not granted")
        }
        val arr = JSONArray()
        when (val res = PetContactResolver.resolve(context, query)) {
            is PetContactResult.Unique -> {
                val c = res.candidate
                arr.put(JSONObject().put("name", c.displayName).put("phones", JSONArray(c.normalizedPhones)).put("emails", JSONArray(c.emails)))
            }
            is PetContactResult.Ambiguous -> {
                res.candidates.forEach { c ->
                    arr.put(JSONObject().put("name", c.displayName).put("phones", JSONArray(c.normalizedPhones)).put("emails", JSONArray(c.emails)))
                }
            }
            PetContactResult.NoMatch -> {}
        }
        return JSONObject().put("ok", true).put("count", arr.length()).put("contacts", arr)
    }

    fun getCalendar(context: Context, daysAhead: Int = 7, limit: Int = 30): JSONObject {
        if (!hasPerm(context, Manifest.permission.READ_CALENDAR)) {
            return JSONObject().put("ok", false).put("error", "READ_CALENDAR permission not granted")
        }
        val now = System.currentTimeMillis()
        val end = now + daysAhead.coerceIn(1, 90) * 86_400_000L
        val cap = limit.coerceIn(1, 60)
        val arr = JSONArray()
        return runCatching {
            val cols = arrayOf(
                CalendarContract.Events._ID,
                CalendarContract.Events.TITLE,
                CalendarContract.Events.DTSTART,
                CalendarContract.Events.DTEND,
                CalendarContract.Events.EVENT_LOCATION,
                CalendarContract.Events.DESCRIPTION
            )
            val sel = "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} <= ?"
            val args = arrayOf(now.toString(), end.toString())
            context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                cols,
                sel,
                args,
                "${CalendarContract.Events.DTSTART} ASC"
            )?.use { c ->
                val iId = c.getColumnIndexOrThrow(CalendarContract.Events._ID)
                val iTitle = c.getColumnIndexOrThrow(CalendarContract.Events.TITLE)
                val iStart = c.getColumnIndexOrThrow(CalendarContract.Events.DTSTART)
                val iEnd = c.getColumnIndexOrThrow(CalendarContract.Events.DTEND)
                val iLoc = c.getColumnIndexOrThrow(CalendarContract.Events.EVENT_LOCATION)
                val iDesc = c.getColumnIndexOrThrow(CalendarContract.Events.DESCRIPTION)
                while (c.moveToNext() && arr.length() < cap) {
                    val s = c.getLong(iStart)
                    val e = c.getLong(iEnd)
                    arr.put(
                        JSONObject()
                            .put("id", c.getLong(iId))
                            .put("title", c.getString(iTitle).orEmpty())
                            .put("start_ms", s)
                            .put("end_ms", e)
                            .put("start_time", fmtTime(s))
                            .put("location", c.getString(iLoc).orEmpty())
                            .put("description", c.getString(iDesc).orEmpty().take(200))
                    )
                }
            }
            JSONObject().put("ok", true).put("count", arr.length()).put("events", arr)
        }.getOrElse { e ->
            JSONObject().put("ok", false).put("error", e.message ?: "Calendar read failed")
        }
    }

    fun addCalendarEvent(
        context: Context,
        title: String,
        beginMs: Long,
        endMs: Long,
        description: String = "",
        location: String = ""
    ): JSONObject {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return JSONObject().put("ok", false).put("error", "Event title required")
        val end = if (endMs > beginMs) endMs else beginMs + 3_600_000L

        if (hasPerm(context, Manifest.permission.WRITE_CALENDAR)) {
            val calId = findPrimaryCalendarId(context)
            if (calId != null) {
                return runCatching {
                    val values = ContentValues().apply {
                        put(CalendarContract.Events.CALENDAR_ID, calId)
                        put(CalendarContract.Events.TITLE, cleanTitle)
                        put(CalendarContract.Events.DESCRIPTION, description)
                        put(CalendarContract.Events.EVENT_LOCATION, location)
                        put(CalendarContract.Events.DTSTART, beginMs)
                        put(CalendarContract.Events.DTEND, end)
                        put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                    }
                    val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
                    JSONObject()
                        .put("ok", uri != null)
                        .put("mode", "direct")
                        .put("title", cleanTitle)
                        .put("start_time", fmtTime(beginMs))
                        .put("uri", uri?.toString() ?: "")
                }.getOrElse { e ->
                    JSONObject().put("ok", false).put("error", e.message ?: "Calendar insert failed")
                }
            }
        }

        // Safe intent fallback that opens the Calendar app prefilled
        return runCatching {
            val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
                putExtra(CalendarContract.Events.TITLE, cleanTitle)
                putExtra(CalendarContract.Events.DESCRIPTION, description)
                putExtra(CalendarContract.Events.EVENT_LOCATION, location)
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, beginMs)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            JSONObject().put("ok", true).put("mode", "intent").put("title", cleanTitle).put("start_time", fmtTime(beginMs))
        }.getOrElse { e ->
            JSONObject().put("ok", false).put("error", e.message ?: "Calendar intent failed")
        }
    }

    private fun findPrimaryCalendarId(context: Context): Long? = runCatching {
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY),
            "${CalendarContract.Calendars.VISIBLE} = 1",
            null,
            "${CalendarContract.Calendars.IS_PRIMARY} DESC"
        )?.use { c ->
            if (c.moveToFirst()) c.getLong(0) else null
        }
    }.getOrNull()

    fun openUrl(context: Context, url: String): JSONObject {
        val raw = url.trim()
        if (raw.isEmpty()) return JSONObject().put("ok", false).put("error", "URL required")
        val normalized = if ("://" in raw || raw.startsWith("tel:") || raw.startsWith("mailto:") || raw.startsWith("sms:")) raw else "https://$raw"
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(normalized)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            JSONObject().put("ok", true).put("url", normalized)
        }.getOrElse { e ->
            JSONObject().put("ok", false).put("error", e.message ?: "Failed to open URL")
        }
    }

    fun launchApp(context: Context, queryOrPackage: String): JSONObject {
        val q = queryOrPackage.trim()
        if (q.isEmpty()) return JSONObject().put("ok", false).put("error", "App name or package required")
        val pm = context.packageManager
        pm.getLaunchIntentForPackage(q)?.let { intent ->
            return runCatching {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                JSONObject().put("ok", true).put("package", q)
            }.getOrElse { e ->
                JSONObject().put("ok", false).put("error", e.message ?: "Launch failed")
            }
        }
        val apps = DeviceInfoTools.listInstalledApps(context, q, 5).optJSONArray("apps")
        val pkg = apps?.optJSONObject(0)?.optString("package")?.takeIf { it.isNotBlank() }
            ?: return JSONObject().put("ok", false).put("error", "App '$q' not found")
        val label = apps.optJSONObject(0)?.optString("label") ?: pkg
        val intent = pm.getLaunchIntentForPackage(pkg)
            ?: return JSONObject().put("ok", false).put("error", "No launcher intent for $pkg")
        return runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            JSONObject().put("ok", true).put("package", pkg).put("label", label)
        }.getOrElse { e ->
            JSONObject().put("ok", false).put("error", e.message ?: "Launch failed")
        }
    }
}
