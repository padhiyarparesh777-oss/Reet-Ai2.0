package ai.antigem.data.andee.voice

import android.content.Context
import java.util.Locale

/**
 * Phase 3 voice/text command router: local wake word enrollment/control + meeting recorder.
 */
object Phase3CommandRouter {

    suspend fun tryHandle(context: Context, raw: String): String? {
        val text = raw.trim()
        val t = text.lowercase(Locale.ROOT)
        if (t.isEmpty()) return null

        // Wake word
        if (Regex("""^(?:wake\s*word\s+enroll|enroll\s+wake\s*word)$""").matches(t)) {
            val r = WakeWordEngine.enrollOnce(context)
            return if (r.optBoolean("ok")) "Wake word sample save kar diya (${r.optInt("templates")} template ready)."
            else "Wake word enroll fail: ${r.optString("error")}"
        }
        if (Regex("""^(?:wake\s*word\s+start|start\s+wake\s*word)$""").matches(t)) {
            val r = WakeWordEngine.startListening(context)
            return if (r.optBoolean("ok")) "Local wake word listening ON hai!"
            else "Wake word start fail: ${r.optString("error")}"
        }
        if (Regex("""^(?:wake\s*word\s+stop|stop\s+wake\s*word)$""").matches(t)) {
            WakeWordEngine.stopListening()
            return "Local wake word listening OFF kar diya."
        }
        if (Regex("""^(?:wake\s*word\s+clear|clear\s+wake\s*word)$""").matches(t)) {
            WakeWordEngine.clearTemplates(context)
            return "Saare wake word templates delete kar diye."
        }
        if (Regex("""^(?:wake\s*word\s+status)$""").matches(t)) {
            val s = WakeWordEngine.statusJson(context)
            return "Wake word: listening=${s.optBoolean("listening")}, templates=${s.optInt("templates")}"
        }

        // Meeting recorder
        Regex("""^(?:start\s+meeting|meeting\s+start|record\s+meeting)\s*(.*)$""", RegexOption.IGNORE_CASE).find(text)?.let { m ->
            val r = MeetingRecorder.start(context, m.groupValues[1])
            return if (r.optBoolean("ok")) "Meeting recording start kar di: ${r.optString("title")}"
            else "Meeting start fail: ${r.optString("error")}"
        }
        if (Regex("""^(?:stop\s+meeting|meeting\s+stop|meeting\s+band\s+karo)$""").matches(t)) {
            val r = MeetingRecorder.stop(context)
            val m = r.optJSONObject("meeting")
            return if (r.optBoolean("ok") && m != null) "Meeting save kar di: ${m.optString("title")} (${m.optLong("duration_sec")}s)"
            else "Meeting stop fail: ${r.optString("error")}"
        }
        if (Regex("""^(?:meeting\s+status)$""").matches(t)) {
            val s = MeetingRecorder.statusJson()
            return if (s.optBoolean("recording")) "Meeting record ho rahi hai: ${s.optString("title")} (${s.optLong("elapsed_sec")}s)"
            else "Abhi koi meeting record nahi ho rahi."
        }
        if (Regex("""^(?:list\s+meetings?|meeting\s+list)$""").matches(t)) {
            val arr = MeetingRecorder.listJson(context, 5).optJSONArray("meetings")
            if (arr == null || arr.length() == 0) return "Abhi koi saved meeting nahi hai."
            val lines = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                "${o.optString("title")} (${o.optLong("duration_sec")}s)"
            }
            return "Recent meetings:\n" + lines.joinToString("\n")
        }

        return null
    }
}
