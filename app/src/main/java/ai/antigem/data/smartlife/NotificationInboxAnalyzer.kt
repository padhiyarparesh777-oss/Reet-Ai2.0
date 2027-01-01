package ai.antigem.data.smartlife

import ai.antigem.data.andee.automation.NotifyPriority
import ai.antigem.data.andee.automation.NotifyRules
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Human-friendly triage priority used by the Smart Life inbox. */
enum class InboxPriority(val label: String, val rank: Int) {
    VIP("VIP", 3),
    IMPORTANT("Important", 2),
    NORMAL("Normal", 1),
    LOW("Low", 0)
}

/** A normalized notification stored in the local Smart Life inbox log. */
data class InboxNotification(
    val id: String = UUID.randomUUID().toString().take(8),
    val pkg: String = "",
    val appLabel: String = "",
    val sender: String = "",
    val text: String = "",
    val postedAtMs: Long = System.currentTimeMillis(),
    val matchedRule: String? = null,
    val priority: InboxPriority = InboxPriority.NORMAL,
    val score: Int = 0,
    val spamScore: Int = 0,
    val isSpam: Boolean = false,
    val quickReplies: List<String> = emptyList()
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("package", pkg)
        .put("app_label", appLabel)
        .put("sender", sender)
        .put("text", text)
        .put("posted_at_ms", postedAtMs)
        .put("matched_rule", matchedRule ?: JSONObject.NULL)
        .put("priority", priority.name)
        .put("score", score)
        .put("spam_score", spamScore)
        .put("is_spam", isSpam)
        .put("quick_replies", JSONArray().apply { quickReplies.forEach { put(it) } })

    companion object {
        fun fromJson(o: JSONObject): InboxNotification {
            val replies = o.optJSONArray("quick_replies") ?: JSONArray()
            return InboxNotification(
                id = o.optString("id").ifBlank { UUID.randomUUID().toString().take(8) },
                pkg = o.optString("package"),
                appLabel = o.optString("app_label"),
                sender = o.optString("sender"),
                text = o.optString("text"),
                postedAtMs = o.optLong("posted_at_ms", System.currentTimeMillis()),
                matchedRule = o.optString("matched_rule").takeIf { it.isNotBlank() && !o.isNull("matched_rule") },
                priority = runCatching { InboxPriority.valueOf(o.optString("priority", "NORMAL")) }
                    .getOrDefault(InboxPriority.NORMAL),
                score = o.optInt("score", 0),
                spamScore = o.optInt("spam_score", 0),
                isSpam = o.optBoolean("is_spam", false),
                quickReplies = (0 until replies.length()).map { replies.optString(it) }
            )
        }
    }
}

/** Notifications from the same app + sender, collapsed into one inbox row. */
data class NotificationGroup(
    val key: String,
    val pkg: String,
    val appLabel: String,
    val sender: String,
    val notifications: List<InboxNotification>,
    val priority: InboxPriority,
    val isSpam: Boolean,
    val maxScore: Int,
    val quickReplies: List<String>
) {
    val latest: InboxNotification = notifications.first()
    val count: Int = notifications.size
}

data class TriageResult(
    val priority: InboxPriority,
    val score: Int,
    val spamScore: Int,
    val isSpam: Boolean,
    val quickReplies: List<String>
)

/**
 * Smart Life Module 2: Notification Inbox Analyzer.
 *
 * Reads notifications from NotifyRules' in-memory history AND a persistent local inbox log at
 * filesDir/smartlife/inbox.json. Scores priority (VIP / Important / Normal / Low), detects promo / spam
 * patterns and generates quick-reply *suggestions only*.
 *
 * Quick replies are NEVER sent automatically. Nothing in this class replies to or clears system
 * notifications; the user must tap/copy a suggestion and send it themselves.
 */
object NotificationInboxAnalyzer {
    private const val MAX_ENTRIES = 200
    private const val INBOX_FILE = "smartlife/inbox.json"

    private val vipKeywords = listOf(
        "otp", "verification code", "login code", "one time password", "password",
        "bank", "upi", "debited", "credited", "transaction", "payment failed", "payment due",
        "urgent", "asap", "emergency", "deadline", "invoice", "refund", "declined",
        "interview", "appointment", "visa", "document", "security alert"
    )

    private val importantKeywords = listOf(
        "meeting", "call", "today", "tomorrow", "reminder", "due", "delivery",
        "out for delivery", "order", "confirmed", "cancelled", "canceled", "reschedule",
        "schedule", "joined", "request", "approval", "ticket", "boarding", "gate"
    )

    private val chatPackages = listOf(
        "whatsapp", "telegram", "instagram", "messenger", "signal", "sms", "mms",
        "messaging", "messages", "google.android.apps.messaging"
    )

    private val spamPatterns = listOf(
        Regex("""\b(\d{1,3}\s*%\s*off|flat\s*(₹|rs\.?)?\s*\d+|mega\s*sale|big\s*sale|limited\s*time\s*offer|special\s*offer|coupon|promo\s*code|discount|lowest\s*price|best\s*deal)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(win\s+(a\s+|an\s+)?(prize|iphone|cash|gift)|claim\s+your|lottery|free\s+gift|subscribe\s+now|click\s+here|act\s+now|last\s+chance|earn\s+money|work\s+from\s+home)\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(unsubscribe|opt[-\s]?out|sponsored|advertisement|promotional)\b""", RegexOption.IGNORE_CASE),
        Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    )

    private val otpPattern = Regex("""\b(otp|verification code|login code|one[-\s]?time\s+password)\b""", RegexOption.IGNORE_CASE)

    private fun storeFile(context: Context): File =
        File(context.filesDir, INBOX_FILE).apply { parentFile?.mkdirs() }

    fun appLabel(context: Context, pkg: String): String {
        val clean = pkg.trim()
        if (clean.isEmpty()) return "Unknown"
        val labeled = runCatching {
            val pm = context.packageManager
            @Suppress("DEPRECATION")
            val info = pm.getApplicationInfo(clean, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrNull()
        if (!labeled.isNullOrBlank()) return labeled
        return clean.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }

    private fun loadAll(context: Context): MutableList<InboxNotification> {
        val f = storeFile(context)
        if (!f.exists()) return mutableListOf()
        return runCatching {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).map { InboxNotification.fromJson(arr.getJSONObject(it)) }.toMutableList()
        }.getOrDefault(mutableListOf())
    }

    private fun saveAll(context: Context, list: List<InboxNotification>) {
        val arr = JSONArray()
        list.take(MAX_ENTRIES).forEach { arr.put(it.toJson()) }
        storeFile(context).writeText(arr.toString(2))
    }

    /** Evaluates priority, spam score and read-only quick-reply suggestions for one notification. */
    fun triage(
        sender: String,
        text: String,
        pkg: String,
        matchedPriority: NotifyPriority? = null
    ): TriageResult {
        val combined = "$sender $text".trim()
        val lower = combined.lowercase()

        val spamHits = spamPatterns.count { it.containsMatchIn(combined) }
        val slashCount = Regex("""[/\\|]""").findAll(text).count()
        val upperCount = text.count { it.isUpperCase() }
        val letterCount = text.count { it.isLetter() }
        val capsHeavy = letterCount >= 12 && upperCount.toFloat() / letterCount > 0.55f
        val emojiCount = text.count { it.code > 0x1F000 }
        val spamScore = (
            spamHits * 25 +
                (if (slashCount >= 3 && text.contains("http")) 10 else 0) +
                (if (capsHeavy) 15 else 0) +
                (if (emojiCount >= 4) 10 else 0) +
                (if (sender.isBlank() && pkg.isNotBlank() && text.contains("http")) 10 else 0)
            ).coerceIn(0, 100)

        val vipHits = vipKeywords.count { lower.contains(it) }
        val importantHits = importantKeywords.count { lower.contains(it) }

        var score = 40
        when (matchedPriority) {
            NotifyPriority.URGENT -> score += 30
            NotifyPriority.SILENT -> score -= 30
            NotifyPriority.NORMAL -> Unit
            null -> Unit
        }
        if (vipHits > 0) score += 25 + (vipHits - 1).coerceAtMost(3) * 8
        if (importantHits > 0) score += 12 + (importantHits - 1).coerceAtMost(2) * 5
        if (isChatPackage(pkg)) score += 5
        val hasUrgentSignal = matchedPriority == NotifyPriority.URGENT || lower.contains("otp") ||
            lower.contains("urgent") || lower.contains("asap") || lower.contains("emergency") ||
            lower.contains("payment failed") || lower.contains("security alert")
        val isSpam = spamScore >= 50 && !hasUrgentSignal && vipHits == 0
        if (isSpam) score -= 45 else score -= spamScore / 3
        if (matchedPriority == NotifyPriority.SILENT) score -= 15
        score = score.coerceIn(0, 100)

        val priority = when {
            isSpam && score < 55 -> InboxPriority.LOW
            score >= 75 -> InboxPriority.VIP
            score >= 55 -> InboxPriority.IMPORTANT
            score >= 25 -> InboxPriority.NORMAL
            else -> InboxPriority.LOW
        }
        return TriageResult(
            priority = priority,
            score = score,
            spamScore = spamScore,
            isSpam = isSpam,
            quickReplies = quickReplies(sender, text, pkg)
        )
    }

    private fun isChatPackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        return chatPackages.any { p.contains(it) }
    }

    /**
     * Generates read-only quick-reply suggestions. These are only labels the user can copy —
     * this analyzer never sends a reply or invokes any notification action.
     */
    fun quickReplies(sender: String, text: String, pkg: String): List<String> {
        val combined = "$sender $text".trim()
        val lower = combined.lowercase()
        // Never suggest replying to OTP / verification messages.
        if (otpPattern.containsMatchIn(combined)) return emptyList()

        val out = mutableListOf<String>()
        when {
            listOf("meeting", "call", "zoom", "meet.google", "teams", "interview", "reschedul").any { lower.contains(it) } ->
                out += listOf("I'll join in 5 minutes.", "Can we reschedule?", "On my way!")
            listOf("delivery", "courier", "parcel", "package", "order", "arriving", "driver").any { lower.contains(it) } ->
                out += listOf("Please leave it at the door.", "I'm coming down.", "Thanks, received!")
            listOf("hi ", "hello", "hey ", "good morning", "good evening", "namaste").any { lower.contains(it) } ->
                out += listOf("Hi! How are you?", "Hi, talk in a bit.")
            listOf("can you", "could you", "please", "need you", "share", "send me", "help").any { lower.contains(it) } ||
                lower.contains("?") ->
                out += listOf("Sure, I'll check and update you.", "On it — give me a few minutes.", "Can we do this later today?")
        }
        if (out.isEmpty() && isChatPackage(pkg)) {
            out += listOf("Got it, thanks!", "Will reply properly in a bit.", "Okay 👍")
        }
        if (out.isNotEmpty() && isChatPackage(pkg)) {
            out += "Call you in a bit."
        }
        return out.distinct().take(4)
    }

    private fun makeEntry(
        context: Context,
        pkg: String,
        sender: String,
        text: String,
        postedAtMs: Long,
        matchedRule: String?,
        sourcePriority: NotifyPriority?
    ): InboxNotification {
        val triage = triage(sender, text, pkg, sourcePriority)
        val id = "${postedAtMs}_${pkg.hashCode()}_${sender.hashCode()}_${text.hashCode()}"
        return InboxNotification(
            id = id,
            pkg = pkg,
            appLabel = appLabel(context, pkg),
            sender = sender.trim(),
            text = text.trim().take(400),
            postedAtMs = postedAtMs,
            matchedRule = matchedRule?.takeIf { it.isNotBlank() },
            priority = triage.priority,
            score = triage.score,
            spamScore = triage.spamScore,
            isSpam = triage.isSpam,
            quickReplies = triage.quickReplies
        )
    }

    /**
     * Integrator hook for PetNotificationListener.onNotificationPosted():
     * call this right after NotifyRules.evaluate(...) to persist & triage the notification locally.
     * It does not re-run NotifyRules and never sends replies.
     */
    @Synchronized
    fun onNotificationPosted(
        context: Context,
        pkg: String,
        sender: String,
        text: String,
        postedAtMs: Long = System.currentTimeMillis(),
        matchedRule: String? = null,
        sourcePriority: NotifyPriority? = null
    ): InboxNotification {
        val all = loadAll(context)
        val latest = all.firstOrNull()
        // If no priority/matchedRule was passed, borrow from NotifyRules' newest history item if it matches.
        var rule = matchedRule
        var prio = sourcePriority
        if (rule == null && prio == null) {
            NotifyRules.ensureLoaded(context)
            val top = NotifyRules.history.value.firstOrNull {
                it.pkg == pkg && it.sender == sender.trim() && it.text == text.trim().take(300)
            }
            if (top != null) {
                rule = top.matchedRule
                prio = top.priority
            }
        }
        val entry = makeEntry(context, pkg, sender, text, postedAtMs, rule, prio)
        if (all.any { it.id == entry.id }) return all.first { it.id == entry.id }
        if (latest != null && latest.pkg == entry.pkg && latest.sender == entry.sender &&
            latest.text == entry.text && kotlin.math.abs(latest.postedAtMs - entry.postedAtMs) < 2_000L
        ) {
            return latest
        }
        val next = (listOf(entry) + all).take(MAX_ENTRIES)
        saveAll(context, next)
        return entry
    }

    /** Pulls anything captured only in NotifyRules' in-memory history into the persistent local inbox. */
    @Synchronized
    fun ingestFromNotifyRules(context: Context): Int {
        NotifyRules.ensureLoaded(context)
        val history = NotifyRules.history.value
        if (history.isEmpty()) return 0
        val all = loadAll(context)
        val ids = all.map { it.id }.toMutableSet()
        var added = 0
        val incoming = mutableListOf<InboxNotification>()
        // history is newest-first; iterate oldest-first so prepending preserves order.
        for (n in history.reversed()) {
            val entry = makeEntry(context, n.pkg, n.sender, n.text, n.postedAtMs, n.matchedRule, n.priority)
            if (ids.add(entry.id)) {
                incoming.add(entry)
                added++
            }
        }
        if (added > 0) {
            val merged = (incoming.reversed() + all).sortedByDescending { it.postedAtMs }.take(MAX_ENTRIES)
            saveAll(context, merged)
        }
        return added
    }

    @Synchronized
    fun list(context: Context, limit: Int = MAX_ENTRIES): List<InboxNotification> =
        loadAll(context).sortedByDescending { it.postedAtMs }.take(limit.coerceIn(1, MAX_ENTRIES))

    /** Groups by app + sender, strongest priority first, then most recent. */
    @Synchronized
    fun grouped(context: Context): List<NotificationGroup> {
        val entries = list(context)
        return entries.groupBy { "${it.pkg}|${it.sender.lowercase()}" }.map { (key, items) ->
            val sorted = items.sortedByDescending { it.postedAtMs }
            val top = sorted.maxWithOrNull(compareBy<InboxNotification> { it.score }.thenBy { it.priority.rank }) ?: sorted.first()
            NotificationGroup(
                key = key,
                pkg = sorted.first().pkg,
                appLabel = sorted.first().appLabel,
                sender = sorted.first().sender,
                notifications = sorted,
                priority = top.priority,
                isSpam = sorted.any { it.isSpam } &&
                    top.priority != InboxPriority.VIP && top.priority != InboxPriority.IMPORTANT,
                maxScore = top.score,
                quickReplies = sorted.first().quickReplies
            )
        }.sortedWith(
            compareByDescending<NotificationGroup> { it.priority.rank }
                .thenByDescending { it.maxScore }
                .thenByDescending { it.latest.postedAtMs }
        )
    }

    @Synchronized
    fun deleteGroup(context: Context, groupKey: String): Boolean {
        val current = loadAll(context)
        val next = current.filterNot { "${it.pkg}|${it.sender.lowercase()}" == groupKey }
        if (next.size == current.size) return false
        saveAll(context, next)
        return true
    }

    @Synchronized
    fun clear(context: Context) {
        saveAll(context, emptyList())
    }

    fun summaryLine(context: Context): String {
        val groups = grouped(context)
        if (groups.isEmpty()) return "Inbox clear"
        val vip = groups.count { it.priority == InboxPriority.VIP }
        val spam = groups.count { it.isSpam }
        return "${groups.size} groups · $vip VIP · $spam spam"
    }
}
