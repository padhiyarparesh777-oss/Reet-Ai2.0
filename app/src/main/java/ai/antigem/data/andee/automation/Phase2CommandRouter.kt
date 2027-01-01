package ai.antigem.data.andee.automation

import android.content.Context
import java.util.Locale

/**
 * Phase 2 voice/text command router: Flow record/stop/list/run/delete,
 * NotifyRule management & history, and A11y IME direct typing.
 */
object Phase2CommandRouter {

    suspend fun tryHandle(context: Context, raw: String): String? {
        val text = raw.trim()
        val t = text.lowercase(Locale.ROOT)
        if (t.isEmpty()) return null

        // Flow record / stop / list / run / delete
        Regex("""^(?:flow\s+record|record\s+flow)\s*(.*)$""", RegexOption.IGNORE_CASE).find(text)?.let { m ->
            val name = m.groupValues[1].trim().ifEmpty { "flow_${System.currentTimeMillis() % 1000}" }
            FlowEngine.startRecording(name)
            return "Flow '$name' record karna start kar diya! Kaam karo aur fir 'flow stop' bolo."
        }
        if (Regex("""^(?:flow\s+stop|stop\s+flow(?:\s+recording)?|record\s+stop)$""").matches(t)) {
            val r = FlowEngine.stopRecording(context, save = true)
            val n = r.optInt("step_count")
            return if (n > 0) "Flow '${r.optString("name")}' save kar diya ($n steps)." else "Koi step record nahi hua tha."
        }
        if (Regex("""^(?:list\s+flows?|flow\s+list|saved\s+flows?)$""").matches(t)) {
            val flows = FlowStore.list(context)
            return if (flows.isEmpty()) "Abhi koi saved flow nahi hai."
            else "Saved flows (${flows.size}): " + flows.joinToString(", ") { "${it.name} (${it.steps.size})" }
        }
        Regex("""^(?:run\s+flow|flow\s+run)\s+(.+)$""", RegexOption.IGNORE_CASE).find(text)?.let { m ->
            val name = m.groupValues[1].trim()
            val r = FlowEngine.runFlow(context, name)
            return if (r.optBoolean("ok")) "Flow '$name' chala diya (${r.optInt("executed")} steps)."
            else "Flow run fail: ${r.optString("error")}"
        }
        Regex("""^(?:delete\s+flow|flow\s+delete)\s+(.+)$""", RegexOption.IGNORE_CASE).find(text)?.let { m ->
            val name = m.groupValues[1].trim()
            return if (FlowStore.delete(context, name)) "Flow '$name' delete kar diya." else "Flow '$name' nahi mila."
        }

        // Notify rules
        Regex("""^(?:notify\s+rule\s+add|alert\s+on)\s+(.+)$""", RegexOption.IGNORE_CASE).find(text)?.let { m ->
            val kw = m.groupValues[1].trim()
            if (kw.isNotEmpty()) {
                val rule = NotifyRules.addRule(context, NotifyRule(name = kw, keywordRegex = Regex.escape(kw), priority = NotifyPriority.URGENT, speakAloud = true))
                return "Notify rule '${rule.name}' add kar di (urgent alert + speak)."
            }
        }
        if (Regex("""^(?:notify\s+rules?|list\s+notify\s+rules?)$""").matches(t)) {
            NotifyRules.ensureLoaded(context)
            val rules = NotifyRules.rules.value
            return if (rules.isEmpty()) "Koi notify rule set nahi hai."
            else "Notify rules (${rules.size}): " + rules.joinToString(", ") { "${it.name} [${it.priority}]" }
        }
        Regex("""^(?:notify\s+rule\s+delete|delete\s+notify\s+rule)\s+(.+)$""", RegexOption.IGNORE_CASE).find(text)?.let { m ->
            val name = m.groupValues[1].trim()
            return if (NotifyRules.deleteRule(context, name)) "Rule '$name' delete kar di." else "Rule '$name' nahi mili."
        }
        if (Regex("""\b(recent\s+notifications?|notification\s+history|unread\s+notifications?|kya\s+notification\s+aaya)\b""").containsMatchIn(t)) {
            val r = NotifyRules.getHistoryJson(limit = 5)
            val arr = r.optJSONArray("notifications") ?: return "Abhi koi logged notification nahi hai."
            if (arr.length() == 0) return "Abhi koi logged notification nahi hai."
            val lines = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                "${o.optString("sender")}: ${o.optString("text").take(70)}"
            }
            return "Recent notifications:\n" + lines.joinToString("\n")
        }

        // Direct A11y IME typing
        Regex("""^(?:a11y\s+type|type\s+text|yahan\s+likho)\s+(.+)$""", RegexOption.IGNORE_CASE).find(text)?.let { m ->
            val payload = m.groupValues[1].trim()
            val ok = A11yImeHelper.typeText(context, payload, submit = false)
            return if (ok) "Type kar diya: \"$payload\"" else "Active text field nahi mila ya Accessibility OFF hai."
        }

        return null
    }
}
