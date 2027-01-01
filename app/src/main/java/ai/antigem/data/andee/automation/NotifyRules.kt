package ai.antigem.data.andee.automation

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Phase 2: Persistent notification triage rules + recent notification history.
 * Evaluated directly inside PetNotificationListener.onNotificationPosted().
 */
enum class NotifyPriority { URGENT, NORMAL, SILENT }

data class NotifyRule(
    val id: String = UUID.randomUUID().toString().take(8),
    val name: String,
    val appFilter: String = "",
    val keywordRegex: String = "",
    val priority: NotifyPriority = NotifyPriority.URGENT,
    val speakAloud: Boolean = false,
    val enabled: Boolean = true,
    val cooldownSec: Int = 60
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("app_filter", appFilter)
        .put("keyword_regex", keywordRegex)
        .put("priority", priority.name)
        .put("speak_aloud", speakAloud)
        .put("enabled", enabled)
        .put("cooldown_sec", cooldownSec)

    companion object {
        fun fromJson(o: JSONObject): NotifyRule = NotifyRule(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString().take(8) },
            name = o.optString("name", "Rule"),
            appFilter = o.optString("app_filter"),
            keywordRegex = o.optString("keyword_regex"),
            priority = runCatching { NotifyPriority.valueOf(o.optString("priority", "URGENT")) }.getOrDefault(NotifyPriority.URGENT),
            speakAloud = o.optBoolean("speak_aloud", false),
            enabled = o.optBoolean("enabled", true),
            cooldownSec = o.optInt("cooldown_sec", 60).coerceIn(5, 86_400)
        )
    }
}

data class LoggedNotification(
    val pkg: String,
    val sender: String,
    val text: String,
    val postedAtMs: Long,
    val matchedRule: String? = null,
    val priority: NotifyPriority = NotifyPriority.NORMAL
) {
    fun toJson(): JSONObject = JSONObject()
        .put("package", pkg)
        .put("sender", sender)
        .put("text", text)
        .put("posted_at_ms", postedAtMs)
        .put("matched_rule", matchedRule ?: JSONObject.NULL)
        .put("priority", priority.name)
}

object NotifyRules {
    private const val MAX_HISTORY = 80
    private val lastFired = HashMap<String, Long>()
    private val _rules = MutableStateFlow<List<NotifyRule>>(emptyList())
    val rules: StateFlow<List<NotifyRule>> = _rules.asStateFlow()

    private val _history = MutableStateFlow<List<LoggedNotification>>(emptyList())
    val history: StateFlow<List<LoggedNotification>> = _history.asStateFlow()

    @Volatile private var loaded = false
    @Volatile var onUrgentMatch: ((NotifyRule, LoggedNotification) -> Unit)? = null

    private fun storeFile(context: Context): File = File(context.filesDir, "andee/notify_rules.json").apply {
        parentFile?.mkdirs()
    }

    @Synchronized
    fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        val f = storeFile(context)
        if (!f.exists()) return
        runCatching {
            val arr = JSONArray(f.readText())
            _rules.value = (0 until arr.length()).map { NotifyRule.fromJson(arr.getJSONObject(it)) }
        }
    }

    @Synchronized
    private fun save(context: Context) {
        val arr = JSONArray()
        _rules.value.forEach { arr.put(it.toJson()) }
        storeFile(context).writeText(arr.toString(2))
    }

    fun addRule(context: Context, rule: NotifyRule): NotifyRule {
        ensureLoaded(context)
        _rules.value = _rules.value + rule
        save(context)
        return rule
    }

    fun deleteRule(context: Context, idOrName: String): Boolean {
        ensureLoaded(context)
        val q = idOrName.trim().lowercase()
        val next = _rules.value.filterNot { it.id.equals(q, true) || it.name.equals(q, true) }
        if (next.size == _rules.value.size) return false
        _rules.value = next
        save(context)
        return true
    }

    fun listRulesJson(context: Context): JSONObject {
        ensureLoaded(context)
        val arr = JSONArray()
        _rules.value.forEach { arr.put(it.toJson()) }
        return JSONObject().put("count", arr.length()).put("rules", arr)
    }

    fun getHistoryJson(limit: Int = 20, appFilter: String? = null): JSONObject {
        val q = appFilter?.trim()?.lowercase().orEmpty()
        val filtered = _history.value.filter {
            q.isEmpty() || it.pkg.lowercase().contains(q) || it.sender.lowercase().contains(q)
        }.take(limit.coerceIn(1, MAX_HISTORY))
        val arr = JSONArray()
        filtered.forEach { arr.put(it.toJson()) }
        return JSONObject().put("count", arr.length()).put("notifications", arr)
    }

    fun evaluate(context: Context, pkg: String, sender: String, text: String, postedAtMs: Long) {
        ensureLoaded(context)
        val combined = "$sender $text".trim()
        val now = System.currentTimeMillis()
        var matched: NotifyRule? = null

        for (rule in _rules.value) {
            if (!rule.enabled) continue
            if (rule.appFilter.isNotBlank() && !pkg.contains(rule.appFilter, ignoreCase = true)) continue
            if (rule.keywordRegex.isNotBlank()) {
                val ok = runCatching { Regex(rule.keywordRegex, RegexOption.IGNORE_CASE).containsMatchIn(combined) }
                    .getOrElse { combined.contains(rule.keywordRegex, ignoreCase = true) }
                if (!ok) continue
            }
            matched = rule
            break
        }

        val entry = LoggedNotification(
            pkg = pkg,
            sender = sender,
            text = text.take(300),
            postedAtMs = postedAtMs,
            matchedRule = matched?.name,
            priority = matched?.priority ?: NotifyPriority.NORMAL
        )
        _history.value = (listOf(entry) + _history.value).take(MAX_HISTORY)

        if (matched != null && matched.priority == NotifyPriority.URGENT) {
            val prev = lastFired[matched.id] ?: 0L
            if (now - prev >= matched.cooldownSec * 1000L) {
                lastFired[matched.id] = now
                onUrgentMatch?.invoke(matched, entry)
            }
        }
    }
}
